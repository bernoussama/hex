//! Learn from corrections on Linux: after a dictation lands in a field the
//! accessibility bus can read, one watch follows that field while the person
//! fixes it, then teaches Vocabulary what the fix showed
//! (`crate::dictation::correction_watch`).
//!
//! It covers `hex dictation stop --print` too, whose caller does the paste:
//! the field is found by the text that lands in it.

use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{Duration, Instant};

use crate::dictation::correction_watch::{Stop, ending, finish, reading};
use crate::linux::focused_field::FocusedField;

/// How often the field is read, and looked for before that.
const POLL: Duration = Duration::from_millis(500);
/// How long the text may take to land: a `--print` caller pastes it itself.
const LANDING: Duration = Duration::from_secs(4);
const WATCH: Duration = Duration::from_secs(5 * 60);

/// Counts dictations, so a newer one ends the watch before it.
static GENERATION: AtomicU64 = AtomicU64::new(0);

/// Follows the field `inserted` is landing in, while Learn from corrections
/// is on.
pub(crate) fn watch(inserted: &str) {
    let generation = GENERATION.fetch_add(1, Ordering::AcqRel) + 1;
    let inserted = inserted.trim().to_owned();
    if inserted.is_empty() || !crate::app_settings::learn_from_corrections() {
        return;
    }
    let spawned = std::thread::Builder::new()
        .name("correction-watch".into())
        .spawn(move || follow(&inserted, generation));
    if let Err(error) = spawned {
        tracing::warn!(%error, "could not start the correction watch");
    }
}

fn current(generation: u64) -> bool {
    GENERATION.load(Ordering::Acquire) == generation
}

fn follow(inserted: &str, generation: u64) {
    let started = Instant::now();
    let (field, baseline) = loop {
        std::thread::sleep(POLL);
        if !current(generation) {
            return;
        }
        if let Some(found) = FocusedField::holding(inserted) {
            break found;
        }
        if started.elapsed() >= LANDING {
            tracing::debug!("no readable field holds the dictation; not watching corrections");
            return;
        }
    };
    let mut latest = baseline.clone();
    loop {
        std::thread::sleep(POLL);
        match tick(&field, generation, started) {
            Ok(text) => latest = text,
            Err(stop) => {
                let learned = finish(stop, &baseline, inserted, &latest);
                tracing::info!(terms = learned, "correction watch ended");
                return;
            }
        }
    }
}

fn tick(field: &FocusedField, generation: u64, started: Instant) -> Result<String, Stop> {
    if let Some(stop) = ending(
        current(generation),
        crate::app_settings::learn_from_corrections(),
        started.elapsed() >= WATCH,
    ) {
        return Err(stop);
    }
    let text = field.text();
    reading(current(generation), text)
}
