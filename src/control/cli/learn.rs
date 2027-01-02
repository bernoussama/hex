//! `hex vocabulary learn`: teaches Vocabulary from a dictation the person
//! corrected, wherever they corrected it. The corrected text is compared with
//! the latest dictations in History, so it works in apps whose fields Hex
//! can't read, such as terminals.

use std::io::Read;

use crate::dictation::correction_pairs::is_safe_confusion_pair;
use crate::dictation::correction_terms::{learned_confusion_pairs, learned_terms};
use crate::dictation::vocabulary::VocabularyEntry;

/// How many of the latest dictations the text may be a correction of.
const RECENT: usize = 10;
/// A shorter dictation could match any text.
const MIN_WORDS: usize = 4;

/// The corrected text: the argument, or standard input.
pub(super) fn corrected(text: Option<String>) -> std::io::Result<String> {
    if let Some(text) = text {
        return Ok(text);
    }
    let mut input = String::new();
    std::io::stdin().read_to_string(&mut input)?;
    Ok(input)
}

/// The latest dictations' inserted text, newest first.
pub(super) fn recent_dictations() -> color_eyre::Result<Vec<String>> {
    let path = crate::app_paths::support_dir()?.join("history.json");
    let mut entries = crate::history::read_snapshot(&path)?;
    entries.sort_by_key(|entry| std::cmp::Reverse(entry.timestamp_ms));
    Ok(entries
        .into_iter()
        .filter(|entry| !entry.cancelled)
        .take(RECENT)
        .map(|entry| entry.final_text)
        .collect())
}

/// What `corrected` teaches: each new term, with what it was heard as. Unlike
/// the watch, which waits for a second identical fix, this was asked for, so
/// a safe misheard spelling is taken at once.
pub(super) fn taught(
    dictations: &[String],
    corrected: &str,
    known: &[VocabularyEntry],
) -> Vec<(String, Option<String>)> {
    let corrected = corrected.trim();
    let mut taught: Vec<(String, Option<String>)> = Vec::new();
    for dictation in dictations {
        if dictation.split_whitespace().count() < MIN_WORDS {
            continue;
        }
        let pairs = learned_confusion_pairs(dictation, dictation, corrected, known);
        for pair in pairs {
            if !taught.iter().any(|(term, _)| *term == pair.term)
                && is_safe_confusion_pair(&pair.term, &pair.misheard)
            {
                taught.push((pair.term, Some(pair.misheard)));
            }
        }
        for term in learned_terms(dictation, dictation, corrected, known) {
            if !taught.iter().any(|(kept, _)| *kept == term) {
                taught.push((term, None));
            }
        }
    }
    taught
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_corrected_dictation_teaches_the_name_and_how_it_was_heard() {
        let dictations = [
            "Thanks.".to_owned(),
            "Test the widget on Hyperland, then push it.".to_owned(),
            "I went to the market with my father.".to_owned(),
        ];
        let corrected = "Hi! Test the widget on Hyprland, then push it. Bye.";
        assert_eq!(
            taught(&dictations, corrected, &[]),
            [("Hyprland".to_owned(), Some("Hyperland".to_owned()))]
        );
        assert!(taught(&dictations, &dictations[1], &[]).is_empty());
    }
}
