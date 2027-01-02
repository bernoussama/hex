//! Cohere Transcribe 2 on the processor through blood-stt
//! (https://github.com/forktheseguys/blood-stt), which hears the vocabulary:
//! where its text sounds like a listed term, it checks that term against the
//! same audio. transcribe.cpp has no vocabulary for this model.
//!
//! The library is inside the executable, so an update replaces both at once;
//! any failure leaves the run to transcribe.cpp. `HEX_BLOOD_STT` names
//! another file, or `0` to leave it out.

use std::ffi::{CString, c_char, c_void};
use std::io::Write;
use std::os::fd::{FromRawFd, IntoRawFd};
use std::os::unix::ffi::OsStrExt;
use std::path::{Path, PathBuf};

use color_eyre::eyre::{Result, bail, eyre};

/// `resources/blood/README.md` says how it is built.
#[cfg(target_arch = "x86_64")]
const LIBRARY: &[u8] = include_bytes!("../../resources/blood/libblood_stt-x86_64.so");
#[cfg(not(target_arch = "x86_64"))]
const LIBRARY: &[u8] = &[];
/// More text than a 35 s window can hold.
const MAX_TEXT_BYTES: usize = 32 * 1024;

type Open = unsafe extern "C" fn(*const u8, usize, u32, *mut u8, usize) -> u64;
type Hear = unsafe extern "C" fn(
    u64,
    *const f32,
    usize,
    *const u8,
    usize,
    *const u8,
    usize,
    *mut u8,
    usize,
) -> i64;
type Close = unsafe extern "C" fn(u64);

pub(crate) struct BloodEar {
    ear: u64,
    hear: Hear,
    close: Close,
}

impl BloodEar {
    /// The model at `path`, or `None` without a usable library.
    pub(crate) fn load(path: &Path) -> Option<Self> {
        let library = library()?;
        match Self::open(&library, path) {
            Ok(ear) => {
                tracing::info!("hearing Cohere Transcribe through blood-stt");
                Some(ear)
            }
            Err(error) => {
                tracing::warn!(%error, "could not use blood-stt; staying with transcribe.cpp");
                None
            }
        }
    }

    fn open(library: &Path, model: &Path) -> Result<Self> {
        let name = CString::new(library.as_os_str().as_bytes())?;
        // SAFETY: `name` is NUL-terminated. The library is never closed, so
        // its functions outlive every `BloodEar`.
        let handle = unsafe { libc::dlopen(name.as_ptr(), libc::RTLD_NOW | libc::RTLD_LOCAL) };
        if handle.is_null() {
            bail!("{} could not be loaded", library.display());
        }
        // SAFETY: the types match the header blood-stt's `lib` package emits.
        let (open, hear, close) = unsafe {
            (
                std::mem::transmute::<*mut c_void, Open>(symbol(handle, c"bs_open".as_ptr())?),
                std::mem::transmute::<*mut c_void, Hear>(symbol(handle, c"bs_hear".as_ptr())?),
                std::mem::transmute::<*mut c_void, Close>(symbol(handle, c"bs_close".as_ptr())?),
            )
        };
        let model = model.as_os_str().as_bytes();
        let mut why = [0u8; 512];
        // SAFETY: every pointer comes with its own length.
        let ear = unsafe {
            open(
                model.as_ptr(),
                model.len(),
                threads(),
                why.as_mut_ptr(),
                why.len(),
            )
        };
        if ear == 0 {
            let end = why.iter().position(|&byte| byte == 0).unwrap_or(why.len());
            bail!("{}", String::from_utf8_lossy(&why[..end]));
        }
        Ok(Self { ear, hear, close })
    }

    /// What `samples` (one window, 35 s at most) say, listening for `terms`.
    pub(crate) fn hear(
        &self,
        samples: &[f32],
        options: &transcribe_cpp::RunOptions,
        terms: &[String],
    ) -> Result<transcribe_cpp::Transcript> {
        let languages = languages(options);
        let terms = terms.join("\n");
        let mut out = vec![0u8; MAX_TEXT_BYTES];
        // SAFETY: `ear` is open until `self` drops, and every pointer comes
        // with its own length.
        let length = unsafe {
            (self.hear)(
                self.ear,
                samples.as_ptr(),
                samples.len(),
                languages.as_ptr(),
                languages.len(),
                terms.as_ptr(),
                terms.len(),
                out.as_mut_ptr(),
                out.len(),
            )
        };
        // 0 is a crash the library caught: an answer has at least a line feed.
        let out = usize::try_from(length)
            .ok()
            .filter(|&length| length > 0)
            .and_then(|length| out.get(..length))
            .ok_or_else(|| eyre!("blood-stt gave up on this clip"))?;
        let (language, text) = answer(&String::from_utf8_lossy(out))
            .ok_or_else(|| eyre!("blood-stt answered in an unknown shape"))?;
        Ok(transcribe_cpp::Transcript {
            raw_text: text.clone(),
            text,
            language,
            ..Default::default()
        })
    }
}

impl Drop for BloodEar {
    fn drop(&mut self) {
        // SAFETY: `ear` was opened by this library and is closed once.
        unsafe { (self.close)(self.ear) }
    }
}

unsafe fn symbol(handle: *mut c_void, name: *const c_char) -> Result<*mut c_void> {
    // SAFETY: the caller's handle is open and `name` is NUL-terminated.
    let symbol = unsafe { libc::dlsym(handle, name) };
    if symbol.is_null() {
        bail!("the blood-stt library is missing a function");
    }
    Ok(symbol)
}

fn library() -> Option<PathBuf> {
    match std::env::var_os("HEX_BLOOD_STT") {
        Some(value) if value == "0" => None,
        Some(value) => Some(PathBuf::from(value)),
        None => embedded(),
    }
}

/// The embedded library as a file in memory, which `dlopen` can read. Kept
/// open for the life of the process.
fn embedded() -> Option<PathBuf> {
    static FILE: std::sync::OnceLock<Option<PathBuf>> = std::sync::OnceLock::new();
    FILE.get_or_init(|| {
        if LIBRARY.is_empty() {
            return None;
        }
        // SAFETY: the name is NUL-terminated.
        let file = unsafe { libc::memfd_create(c"blood-stt".as_ptr(), libc::MFD_CLOEXEC) };
        if file < 0 {
            return None;
        }
        // SAFETY: `file` was just opened and nothing else owns it.
        let mut file = unsafe { std::fs::File::from_raw_fd(file) };
        file.write_all(LIBRARY).ok()?;
        Some(PathBuf::from(format!(
            "/proc/self/fd/{}",
            file.into_raw_fd()
        )))
    })
    .clone()
}

/// One thread for each core: a second on the same core slows these loops.
fn threads() -> u32 {
    let logical = std::thread::available_parallelism().map_or(2, usize::from);
    u32::try_from((logical / 2).clamp(1, 8)).unwrap_or(1)
}

/// The language codes a run may hear, its fallback first; empty for any.
fn languages(options: &transcribe_cpp::RunOptions) -> String {
    let primary = |code: &String| {
        let code = code.split(['-', '_']).next().unwrap_or(code);
        code.to_ascii_lowercase()
    };
    if let Some(language) = &options.language {
        return primary(language);
    }
    let mut codes: Vec<String> = Vec::new();
    let allowed = options.allowed_languages.iter().flatten();
    for code in options.fallback_language.iter().chain(allowed) {
        let code = primary(code);
        if !codes.contains(&code) {
            codes.push(code);
        }
    }
    codes.join(",")
}

/// The terms as blood-stt reads them: each with its "sounds like" spellings
/// after it, a tab before each, so a term said unlike it is written is still
/// found in the audio.
pub(crate) fn lines(mut terms: Vec<String>, sounds_like: &[(usize, String)]) -> Vec<String> {
    for (index, spelling) in sounds_like {
        if let Some(term) = terms.get_mut(*index) {
            term.push('\t');
            term.push_str(spelling);
        }
    }
    terms
}

/// The language's code on the first line, the text after it.
fn answer(out: &str) -> Option<(Option<String>, String)> {
    let (language, text) = out.split_once('\n')?;
    let language = (!language.is_empty()).then(|| language.to_owned());
    Some((language, text.to_owned()))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_run_hears_its_language_or_the_allowed_ones_with_the_fallback_first() {
        let mut options = transcribe_cpp::RunOptions::default();
        assert_eq!(languages(&options), "");
        options.allowed_languages = Some(vec!["ar".into(), "en-US".into(), "fr".into()]);
        options.fallback_language = Some("en".into());
        assert_eq!(languages(&options), "en,ar,fr");
        options.language = Some("fr-FR".into());
        assert_eq!(languages(&options), "fr");
    }

    #[cfg(target_arch = "x86_64")]
    #[test]
    fn the_embedded_library_loads_and_refuses_a_missing_model() {
        let error = BloodEar::open(&embedded().unwrap(), Path::new("/missing.gguf"))
            .err()
            .unwrap();
        assert!(error.to_string().contains("cannot be read"), "{error}");
    }

    #[test]
    fn a_term_carries_its_spellings() {
        let terms = vec!["Hex".to_owned(), "Omarchy".to_owned()];
        let spellings = [(1, "Omarshi".to_owned()), (1, "Omachi".to_owned())];
        assert_eq!(lines(terms, &spellings), ["Hex", "Omarchy\tOmarshi\tOmachi"]);
    }

    #[test]
    fn an_answer_is_a_language_line_then_the_text() {
        assert_eq!(
            answer("en\nHello.\nAgain."),
            Some((Some("en".into()), "Hello.\nAgain.".into()))
        );
        assert_eq!(answer("\n"), Some((None, String::new())));
        assert_eq!(answer("cut"), None);
    }
}
