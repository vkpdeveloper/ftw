//! The notes folder on the phone, newest first. A note opens to be edited or deleted.

use std::borrow::Cow;

use calm_logic::time::local;
use calm_types::Millis;
use calm_types::protocol::{SyncItem, SyncKind};
use calm_ui::icons::*;
use calm_ui::kit::Parts;
use calm_ui::{Look, Toast, Ui, motion};
use rune::{Align, El, TextEdit, Tx, col, el, memo, row};
use serde_json::json;

use super::common::{change, delete, fail, fields, num, sheet_action, sort_by_num, str, upsert};
use super::{Tab, page};

const NOTES: SyncKind = SyncKind::Notes;

#[derive(Default)]
pub(super) struct Notes {
    draft: TextEdit,
    open: Option<Note>,
}

/// The note that is open.
#[derive(Default)]
struct Note {
    id: String,
    /// Its words as it was opened.
    was: String,
    text: TextEdit,
}

impl Note {
    fn changed(&self) -> bool {
        !self.text.text.trim().is_empty() && self.text.text.trim_end() != self.was
    }
}

fn mine(ui: &mut Ui) -> &mut Notes {
    &mut page(ui).open.notes
}

pub(super) fn view(tab: Tab, items: &[SyncItem]) -> Vec<El> {
    let look = tab.look;
    let state = &tab.lists.open.notes;
    let changes = tab.lists.changes.get(&NOTES);
    let mut notes = changes.map_or_else(|| items.iter().map(Cow::Borrowed).collect(), |changes| changes.over(items));
    notes.retain(|note| changes.is_none_or(|changes| !changes.leaves(&note.id)));
    notes.reverse();
    sort_by_num(&mut notes, "updated");
    notes.reverse();

    let mut body = Vec::new();
    if tab.editable {
        let button = if state.draft.text.trim().is_empty() { Look::round_button } else { Look::round_button_on };
        let field = look
            .pill_field("note-draft", "Write a note", &state.draft, |ui| &mut mine(ui).draft)
            .prose()
            .on_submit(add)
            .trailing(button(look, &ADD_01, "Add", 36.0).key("note-add").on_press(add));
        body.push(motion::section(el().key("note-field").w_full().pt(8.0).child(field.el()), 0));
    }
    if notes.is_empty() {
        body.push(look.empty("No notes yet", "", None));
    } else {
        let rows: Vec<_> = notes
            .iter()
            .map(|note| {
                let when = num(note, "updated").filter(|at| *at != 0.0).map(|at| local().day_month_time(at as Millis));
                (note.id.as_str(), str(note, "text").unwrap_or_default(), when)
            })
            .collect();
        body.push(memo("notes", (&rows, tab.editable, tab.lists.open.settled, format!("{look:?}")), || {
            let rows = rows.iter().enumerate();
            look.group("", rows.map(|(i, (id, text, when))| motion::row(note_row(tab, id, text, when.as_deref()), tab.wave(i))))
        }));
    }
    body.extend(state.open.as_ref().map(|note| sheet(look, note)));
    body
}

/// Two lines of the note, so its title wraps where the kit's rows have one line.
fn note_row(tab: Tab, id: &str, text: &str, when: Option<&str>) -> El {
    let look = tab.look;
    let line = col()
        .key(format!("note-{id}"))
        .w_full()
        .min_h(54.0)
        .justify_center()
        .px(18.0)
        .py(10.0)
        .gap(2.0)
        .child(look.words(15.0, text).max_lines(2).w_full())
        .maybe(when.map(|when| look.text(12.5, when).color(look.muted)));
    if !tab.editable {
        return line;
    }
    let (id, text) = (id.to_owned(), text.to_owned());
    line.role("button").hover_fill(look.ink_at(0.04)).press_fill(look.ink_at(0.07)).on_press(move |ui: &mut Ui| {
        mine(ui).open = Some(Note { id: id.clone(), was: text.clone(), text: TextEdit::new(text.clone()) });
    })
}

fn add(ui: &mut Ui, _: &mut Tx) {
    let text = mine(ui).draft.text.trim().to_owned();
    if text.is_empty() {
        return;
    }
    mine(ui).draft.clear();
    upsert(ui, NOTES, fields(json!({ "text": text })), |ui, tx, answer| {
        if let Err(why) = answer {
            mine(ui).draft.replace_text(text);
            fail(ui, tx, NOTES, &why);
        }
    });
}

fn save(ui: &mut Ui, _: &mut Tx) {
    if let Some(note) = mine(ui).open.take()
        && note.changed()
    {
        change(ui, NOTES, &note.id, None, fields(json!({ "text": note.text.text.trim_end() })));
    }
}

fn del(ui: &mut Ui, _: &mut Tx) {
    let Some(note) = mine(ui).open.take() else { return };
    delete(ui, NOTES, &note.id, None, move |ui, tx| {
        let undo = move |ui: &mut Ui, _: &mut Tx| {
            upsert(ui, NOTES, fields(json!({ "text": note.was })), |ui, tx, answer| {
                if let Err(why) = answer {
                    fail(ui, tx, NOTES, &why);
                }
            });
        };
        ui.show_toast(tx, Toast::new("Note deleted").action("Undo", undo));
    });
}

fn sheet(look: Look, note: &Note) -> El {
    let line = look.style(15.0).lh(24.375);
    let words = look
        .field_input(&note.text, line, "note-text", "Note", |ui| &mut mine(ui).open.get_or_insert_default().text)
        .placeholder("", look.ink_at(0.45))
        .align_y(Align::Start)
        .return_inserts_newline(true)
        .spellcheck(true)
        .on_submit(save)
        .autofocus()
        .w_full()
        // Six lines, as many as show before it scrolls.
        .h(6.0 * 24.375 + 32.0)
        .px(20.0)
        .py(16.0);
    let words = look.field_box(el().w_full().radius(20.0).clip_rounded(20.0), note.text.focused).child(words);
    let button = if note.changed() { Look::round_button_on } else { Look::round_button };
    let actions = row()
        .w_full()
        .center_y()
        .justify_between()
        .child(el().w(224.0).child(sheet_action(look, &DELETE_02, "Delete".into()).key("note-delete").on_press(del)))
        .child(button(look, &TICK_02, "Save", 44.0).key("note-save").on_press(save));
    look.sheet("note-sheet", |ui, _| mine(ui).open = None).el([col().w_full().gap(8.0).pb(8.0).child(words).child(actions)])
}
