//! Keys given to bar rows (Cmd or Ctrl+K, Set shortcut): which row, the key, and what the row did
//! when the key was set, for when the row can't be made again from the bar's data. Kept with the
//! bar's memory in `bar.json` and cleared with it.

use calm_types::action::BarKeyRow;
use calm_types::bar::BarAction;
use serde::Serialize;
use serde_json::Value;

use crate::memory::remembered;
use crate::row::{Enter, PaletteRow};
use crate::run::{allowed, clean_bar_action};
use crate::textmatch::clip;

/// At most this many rows have keys.
pub const MAX_BAR_KEYS: usize = 40;
const MAX_ID: usize = 300;
const MAX_TITLE: usize = 200;
const MAX_ACCELERATOR: usize = 100;

#[derive(Clone, Debug, PartialEq, Serialize)]
pub struct BarKey {
    pub id: String,
    pub title: String,
    pub accelerator: String,
    /// What the row ran when the key was set; the row as it is now wins when it is still there.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub action: Option<BarAction>,
    /// For a row that types into the bar (Set an alarm): what it types.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub fill: Option<String>,
}

/// A row can have a key when the bar remembers it by id: not a row made from the typed text.
pub fn keyable(id: &str) -> bool {
    remembered(id) && id.chars().count() <= MAX_ID
}

impl BarKey {
    /// A key for a row, with only what it may hold; None when the row can't have one.
    pub fn new(id: &str, accelerator: &str, row: BarKeyRow) -> Option<Self> {
        let (title, accelerator) = (row.title.trim(), accelerator.trim());
        if !keyable(id) || title.is_empty() || accelerator.is_empty() || accelerator.len() > MAX_ACCELERATOR {
            return None;
        }
        let action = row.action.and_then(allowed);
        let fill = row.fill.filter(|f| !f.trim().is_empty()).map(|f| clip(&f, MAX_TITLE).to_owned());
        (action.is_some() || fill.is_some()).then(|| Self {
            id: id.to_owned(),
            title: clip(title, MAX_TITLE).to_owned(),
            accelerator: accelerator.to_owned(),
            action,
            fill,
        })
    }
}

/// The keys kept on disk: the ones that read, a row once, at most [`MAX_BAR_KEYS`].
pub fn clean_bar_keys(raw: &Value) -> Vec<BarKey> {
    let mut out: Vec<BarKey> = Vec::new();
    for item in raw.as_array().into_iter().flatten() {
        let text = |key: &str| item[key].as_str().unwrap_or_default();
        let row = BarKeyRow {
            title: text("title").to_owned(),
            action: clean_bar_action(&item["action"]),
            fill: item["fill"].as_str().map(str::to_owned),
        };
        if out.len() < MAX_BAR_KEYS
            && let Some(key) = BarKey::new(text("id"), text("accelerator"), row)
            && !key.id.is_empty()
            && !out.iter().any(|k| k.id == key.id)
        {
            out.push(key);
        }
    }
    out
}

/// `list` with `key` in its row's place, or added last; None when a new row would pass the cap.
pub fn with_bar_key(list: &[BarKey], key: BarKey) -> Option<Vec<BarKey>> {
    let mut out = list.to_vec();
    match out.iter().position(|k| k.id == key.id) {
        Some(at) => out[at] = key,
        None if out.len() >= MAX_BAR_KEYS => return None,
        None => out.push(key),
    }
    Some(out)
}

pub fn without_bar_key(list: &[BarKey], id: &str) -> Vec<BarKey> {
    list.iter().filter(|k| k.id != id).cloned().collect()
}

#[derive(Clone, Debug, PartialEq)]
pub enum KeyPress {
    Run(BarAction),
    /// Open the bar with these words typed.
    Open(String),
}

/// What pressing a row's key does: run the row as it is `now` ([`crate::bar::find_row`]), or, when
/// the bar's data no longer makes that row, what it ran when the key was set; a row that types into
/// the bar opens the bar with its words.
pub fn key_press(key: &BarKey, now: Option<&PaletteRow>) -> KeyPress {
    let words = || key.fill.as_ref().unwrap_or(&key.title).clone();
    match now.map(|row| (&row.enter, row)) {
        Some((Enter::Fill, row)) => KeyPress::Open(row.fill.clone().unwrap_or_else(words)),
        Some((Enter::Run(run), _)) => KeyPress::Run(run.action.clone()),
        _ => key.action.clone().map_or_else(|| KeyPress::Open(words()), KeyPress::Run),
    }
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;
    use crate::row::{Glyph, RowKind};
    use crate::rows::act;

    fn ring() -> BarKey {
        BarKey {
            id: "cmd:ring".into(),
            title: "Ring my phone".into(),
            accelerator: "CommandOrControl+Alt+R".into(),
            action: Some(BarAction::Ring { on: true }),
            fill: None,
        }
    }

    fn alarm() -> BarKey {
        BarKey {
            id: "cmd:alarm".into(),
            title: "Set an alarm".into(),
            accelerator: "CommandOrControl+Alt+A".into(),
            action: None,
            fill: Some("alarm ".into()),
        }
    }

    fn many(count: usize) -> Vec<BarKey> {
        (0..count).map(|i| BarKey { id: format!("app:{i}"), ..ring() }).collect()
    }

    #[test]
    fn only_rows_kept_by_id_can_have_one() {
        assert!(keyable("cmd:ring") && keyable("contact:12"));
        assert!(!keyable("q:text:1:2222:0") && !keyable("q:ponshi"));
    }

    #[test]
    fn read_back_from_disk_with_only_what_they_may_hold() {
        let raw = json!([
            { "id": "cmd:ring", "title": "Ring my phone", "accelerator": "CommandOrControl+Alt+R", "action": { "do": "ring", "on": true }, "extra": 1 },
            { "id": "cmd:ring", "title": "Ring my phone", "accelerator": "CommandOrControl+Alt+X", "action": { "do": "ring", "on": true } },
            alarm(),
            { "id": "q:text:1", "title": "Text", "accelerator": "Alt+T", "action": { "do": "sms", "address": "1", "body": "hi" } },
            { "id": "cmd:bad", "title": "Bad", "accelerator": "Alt+B", "action": { "do": "nope" } },
            { "id": "cmd:none", "title": "", "accelerator": "Alt+N", "action": { "do": "ring", "on": true } },
            "junk",
        ]);
        assert_eq!(clean_bar_keys(&raw), [ring(), alarm()]);
        assert_eq!(clean_bar_keys(&json!("junk")), []);
        assert_eq!(clean_bar_keys(&json!(many(MAX_BAR_KEYS + 5))).len(), MAX_BAR_KEYS);
    }

    #[test]
    fn a_new_key_replaces_its_rows_old_one_and_others_go_last_up_to_the_cap() {
        let list = with_bar_key(&[ring()], alarm()).unwrap();
        let changed = with_bar_key(&list, BarKey { accelerator: "F6".into(), ..ring() }).unwrap();
        let shown: Vec<_> = changed.iter().map(|k| (k.id.as_str(), k.accelerator.as_str())).collect();
        assert_eq!(shown, [("cmd:ring", "F6"), ("cmd:alarm", "CommandOrControl+Alt+A")]);
        let full = many(MAX_BAR_KEYS);
        assert_eq!(with_bar_key(&full, alarm()), None);
        assert_eq!(with_bar_key(&full, full[3].clone()).map(|k| k.len()), Some(MAX_BAR_KEYS));
        assert_eq!(without_bar_key(&list, "cmd:ring"), [alarm()]);
    }

    #[test]
    fn a_key_runs_the_row_as_it_is_now_else_as_it_was() {
        let row = |enter, fill: Option<&str>| PaletteRow {
            enter,
            fill: fill.map(str::to_owned),
            ..PaletteRow::new("x", RowKind::Command, "X", Glyph::Ring)
        };
        let stop = row(Enter::Run(act("Stop", BarAction::Ring { on: false })), None);
        assert_eq!(key_press(&ring(), Some(&stop)), KeyPress::Run(BarAction::Ring { on: false }));
        assert_eq!(key_press(&ring(), None), KeyPress::Run(BarAction::Ring { on: true }));
        assert_eq!(key_press(&alarm(), Some(&row(Enter::Fill, Some("alarm ")))), KeyPress::Open("alarm ".into()));
        assert_eq!(key_press(&alarm(), None), KeyPress::Open("alarm ".into()));
    }
}
