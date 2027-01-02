//! The editable field with the keyboard focus, read through AT-SPI, for
//! learning vocabulary from corrections. Only a field that holds text Hex
//! just dictated is ever followed, and a password field is never read.
//!
//! Firefox and GTK and Qt apps expose their fields; Chromium and Electron
//! only with `--force-renderer-accessibility`, and most terminals not at all.

use std::collections::HashMap;
use std::time::Duration;

use tokio::runtime::Runtime;
use zbus::Connection;

use super::atspi::{
    ACCESSIBLE, COLLECTION, MATCH_ALL, MatchRule, NULL, REGISTRY, ROOT, Reference, SORT_CANONICAL,
    STATE_ACTIVE, accessibility_bus, bitset, call, has_state,
};

const TEXT: &str = "org.a11y.atspi.Text";
const STATE_EDITABLE: u32 = 7;
const STATE_FOCUSED: u32 = 12;
const ROLE_PASSWORD_TEXT: u32 = 40;
/// Stands for a child in its parent's text.
const EMBEDDED: char = '\u{fffc}';
/// How deep a rich editor's paragraphs are followed, and how many of each.
const MAX_DEPTH: usize = 4;
const MAX_CHILDREN: usize = 200;
const READ_DEADLINE: Duration = Duration::from_secs(1);

pub(crate) struct FocusedField {
    runtime: Runtime,
    bus: Connection,
    field: Reference,
}

impl FocusedField {
    /// The focused field whose text contains `text`, and its whole text.
    pub(crate) fn holding(text: &str) -> Option<(Self, String)> {
        let runtime = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .ok()?;
        let (bus, field, held) = runtime.block_on(async {
            tokio::time::timeout(READ_DEADLINE, find(text))
                .await
                .ok()
                .flatten()
        })?;
        Some((
            Self {
                runtime,
                bus,
                field,
            },
            held,
        ))
    }

    /// The field's text while it keeps the focus.
    pub(crate) fn text(&self) -> Option<String> {
        self.runtime.block_on(async {
            tokio::time::timeout(READ_DEADLINE, async {
                let states = states(&self.bus, &self.field).await?;
                if !has_state(&states, STATE_FOCUSED) {
                    return None;
                }
                field_text(&self.bus, &self.field, 0).await
            })
            .await
            .ok()
            .flatten()
        })
    }
}

async fn find(text: &str) -> Option<(Connection, Reference, String)> {
    let bus = accessibility_bus().await?;
    let applications: Vec<Reference> =
        call(&bus, REGISTRY, ROOT, ACCESSIBLE, "GetChildren", &()).await?;
    let mut windows = Vec::new();
    for (name, root) in applications {
        let children: Vec<Reference> =
            call(&bus, &name, root.as_str(), ACCESSIBLE, "GetChildren", &())
                .await
                .unwrap_or_default();
        for window in children {
            if window.1.as_str() != NULL
                && let Some(states) = states(&bus, &window).await
            {
                windows.push((!has_state(&states, STATE_ACTIVE), window));
            }
        }
    }
    // Active windows first, but no more than that: Electron can leave a
    // focused window unmarked, and others stay marked after the focus left.
    // The dictated text in a focused field is what tells.
    windows.sort_by_key(|(inactive, _)| *inactive);
    for (_, window) in windows {
        if let Some(field) = focused_field(&bus, &window).await
            && let Some(held) = field_text(&bus, &field, 0).await
            && held.contains(text)
        {
            return Some((bus, field, held));
        }
    }
    None
}

async fn focused_field(bus: &Connection, (name, window): &Reference) -> Option<Reference> {
    let found: Vec<Reference> = call(
        bus,
        name,
        window.as_str(),
        COLLECTION,
        "GetMatches",
        &(focused_rule(), SORT_CANONICAL, 1_i32, true),
    )
    .await?;
    let field = found.into_iter().next()?;
    let role: u32 = call(bus, &field.0, field.1.as_str(), ACCESSIBLE, "GetRole", &()).await?;
    (role != ROLE_PASSWORD_TEXT).then_some(field)
}

async fn states(bus: &Connection, (name, path): &Reference) -> Option<Vec<u32>> {
    call(bus, name, path.as_str(), ACCESSIBLE, "GetState", &()).await
}

/// A field's own text; a rich editor, whose text only stands for its
/// paragraphs, is read one paragraph a line.
async fn field_text(bus: &Connection, field: &Reference, depth: usize) -> Option<String> {
    let (name, path) = field;
    let text: String = call(bus, name, path.as_str(), TEXT, "GetText", &(0_i32, -1_i32)).await?;
    if !only_embedded(&text) || depth == MAX_DEPTH {
        return Some(text.replace(EMBEDDED, ""));
    }
    let children: Vec<Reference> =
        call(bus, name, path.as_str(), ACCESSIBLE, "GetChildren", &()).await?;
    let mut lines = Vec::new();
    for child in children.iter().take(MAX_CHILDREN) {
        if let Some(line) = Box::pin(field_text(bus, child, depth + 1)).await {
            lines.push(line);
        }
    }
    Some(lines.join("\n"))
}

fn only_embedded(text: &str) -> bool {
    text.contains(EMBEDDED)
        && text
            .chars()
            .all(|character| character == EMBEDDED || character.is_whitespace())
}

fn focused_rule() -> MatchRule {
    let mut states = bitset::<2>(STATE_FOCUSED);
    states[0] |= bitset::<2>(STATE_EDITABLE)[0];
    (
        states,
        MATCH_ALL,
        HashMap::new(),
        MATCH_ALL,
        vec![0; 4],
        MATCH_ALL,
        Vec::new(),
        MATCH_ALL,
        false,
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_rich_editor_stands_for_its_paragraphs_and_a_mention_does_not() {
        assert!(only_embedded("\u{fffc}\u{fffc}"));
        assert!(only_embedded("\u{fffc}\n"));
        assert!(!only_embedded("ask \u{fffc} about it"));
        assert!(!only_embedded(""));
    }
}
