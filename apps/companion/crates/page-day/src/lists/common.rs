//! What the lists share: changes shown before the phone confirms them, and small parts of the phone's look.

use std::borrow::Cow;
use std::collections::{HashMap, HashSet};
use std::f32::consts::PI;

use calm_types::bridge::Refused;
use calm_types::protocol::{SyncItem, SyncKind};
use calm_types::requests::{SyncDelete, SyncUpsert};
use calm_ui::icons::ARROW_DOWN_01;
use calm_ui::{Look, Ui, motion};
use rune::el::IntoPressHandler;
use rune::{El, Icon, Tx, col, row};
use serde_json::{Map, Value};

use super::page;

pub(super) type Fields = Map<String, Value>;

/// An object's fields, without those that are null: the phone keeps what a change leaves out.
pub(super) fn fields(object: Value) -> Fields {
    let Value::Object(mut fields) = object else { return Fields::new() };
    fields.retain(|_, value| !value.is_null());
    fields
}

// The items are the phone's own models: only the documented fields are read, and none is taken for granted.
pub(super) fn str<'a>(item: &'a SyncItem, key: &str) -> Option<&'a str> {
    item.fields.get(key).and_then(Value::as_str)
}

pub(super) fn num(item: &SyncItem, key: &str) -> Option<f64> {
    item.fields.get(key).and_then(Value::as_f64)
}

pub(super) fn is(item: &SyncItem, key: &str) -> bool {
    item.fields.get(key) == Some(&Value::Bool(true))
}

/// Items by a number of theirs, a missing one as 0.
pub(super) fn sort_by_num<'a>(items: &mut [Cow<'a, SyncItem>], key: &str) {
    items.sort_by(|a, b| num(a, key).unwrap_or(0.0).total_cmp(&num(b, key).unwrap_or(0.0)));
}

/// Changes made here that the phone's list does not have yet, so a tick or a fill plays the moment it is clicked.
/// Each goes once the list agrees, or the item is gone, or the phone refuses it.
#[derive(Default)]
pub(super) struct Overlay {
    patches: HashMap<String, Fields>,
    /// Rows on their way out.
    leaving: HashSet<String>,
}

impl Overlay {
    /// The phone's items as they are after the changes. Rows on their way out are still in it.
    pub(super) fn over<'a>(&self, items: &'a [SyncItem]) -> Vec<Cow<'a, SyncItem>> {
        items
            .iter()
            .map(|item| match self.patches.get(&item.id) {
                Some(patch) => {
                    let mut item = item.clone();
                    item.fields.extend(patch.clone());
                    Cow::Owned(item)
                }
                None => Cow::Borrowed(item),
            })
            .collect()
    }

    pub(super) fn leaves(&self, id: &str) -> bool {
        self.leaving.contains(id)
    }

    /// The phone sent its list again.
    pub(super) fn settle(&mut self, items: &[SyncItem]) {
        let find = |id: &String| items.iter().find(|item| item.id == *id);
        self.leaving.retain(|id| find(id).is_some());
        self.patches.retain(|id, patch| find(id).is_some_and(|item| patch.iter().any(|(key, value)| item.fields.get(key) != Some(value))));
    }

    /// The phone took `sent` and made `kept` of it, or refused it (none). What was changed again since then stays.
    fn answered(&mut self, id: &str, sent: &Fields, kept: Option<&SyncItem>) {
        let Some(patch) = self.patches.get_mut(id) else { return };
        for (key, value) in sent {
            if patch.get(key) != Some(value) {
                continue;
            }
            match kept {
                Some(item) => item.fields.get(key).and_then(|kept| patch.insert(key.clone(), kept.clone())),
                None => patch.remove(key),
            };
        }
        if patch.is_empty() {
            self.patches.remove(id);
        }
    }
}

fn changes(ui: &mut Ui, kind: SyncKind) -> &mut Overlay {
    page(ui).changes.entry(kind).or_default()
}

/// Runs the phone's list past the changes again, for an answer that came after the list did.
fn settle(ui: &mut Ui, kind: SyncKind) {
    let list = ui.phone().and_then(|phone| phone.sync.get(&kind)).cloned();
    changes(ui, kind).settle(list.as_ref().map_or(&[], |list| &list.items));
}

pub(super) fn upsert(
    ui: &mut Ui,
    kind: SyncKind,
    item: Fields,
    then: impl FnOnce(&mut Ui, &mut Tx, Result<SyncItem, Refused>) + Send + 'static,
) {
    ui.request(SyncUpsert { kind, item }, move |ui, tx, answer| {
        tx.animated();
        then(ui, tx, answer.map(|one| one.item));
    });
}

pub(super) fn remove(
    ui: &mut Ui,
    kind: SyncKind,
    id: &str,
    date: Option<String>,
    then: impl FnOnce(&mut Ui, &mut Tx, Result<(), Refused>) + Send + 'static,
) {
    ui.request(SyncDelete { kind, item_id: id.to_owned(), date }, move |ui, tx, answer| {
        tx.animated();
        then(ui, tx, answer.map(|_| ()));
    });
}

/// Changes `patch` of an item, on screen at once. `date` says which day's list a task is on.
pub(super) fn change(ui: &mut Ui, kind: SyncKind, id: &str, date: Option<&str>, patch: Fields) {
    changes(ui, kind).patches.entry(id.to_owned()).or_default().extend(patch.clone());
    let mut item = patch.clone();
    item.insert("id".into(), id.into());
    if let Some(date) = date {
        item.insert("date".into(), date.into());
    }
    let id = id.to_owned();
    upsert(ui, kind, item, move |ui, tx, answer| {
        changes(ui, kind).answered(&id, &patch, answer.as_ref().ok());
        match answer {
            Ok(_) => settle(ui, kind),
            Err(why) => fail(ui, tx, kind, &why),
        }
    });
}

/// The row folds away now. [`stay`] brings it back when the phone refuses.
pub(super) fn leave(ui: &mut Ui, kind: SyncKind, id: &str) {
    changes(ui, kind).leaving.insert(id.to_owned());
}

pub(super) fn stay(ui: &mut Ui, kind: SyncKind, id: &str) {
    changes(ui, kind).leaving.remove(id);
}

/// Takes an item off its list, on screen at once; `then` runs when the phone did it.
pub(super) fn delete(ui: &mut Ui, kind: SyncKind, id: &str, date: Option<String>, then: impl FnOnce(&mut Ui, &mut Tx) + Send + 'static) {
    leave(ui, kind, id);
    let gone = id.to_owned();
    remove(ui, kind, id, date, move |ui, tx, answer| match answer {
        Ok(()) => then(ui, tx),
        Err(why) => {
            stay(ui, kind, &gone);
            fail(ui, tx, kind, &why);
        }
    });
}

/// A refusal in the phone's words.
pub(super) fn fail(ui: &mut Ui, tx: &mut Tx, kind: SyncKind, why: &Refused) {
    let words = if why.code == "unsupported" { format!("The phone does not share {} yet", kind.as_str()) } else { why.msg.clone() };
    ui.toast(tx, words);
}

/// "Done 3" or "Later 2": a row of the list's card, with a chevron that turns as the fold opens and closes.
pub(super) fn fold_toggle<M>(look: Look, label: String, open: bool, toggle: impl IntoPressHandler<M>) -> El {
    row()
        .w_full()
        .h(44.0)
        .px(12.0)
        .center_y()
        .justify_between()
        .radius(16.0)
        .hover_fill(look.ink_at(0.04))
        .press_fill(look.ink_at(0.07))
        .role("button")
        .expanded(open)
        .hover_group()
        .on_press(toggle)
        .child(look.text(13.0, label).font(look.weight(13.0, 600.0)).color(look.muted).group_color(look.ink_at(0.7)))
        .child(
            look.icon(&ARROW_DOWN_01, 16.0)
                .color(look.muted)
                .group_color(look.ink_at(0.7))
                .rotate(if open { PI } else { 0.0 })
                .rotate_motion(motion::quick()),
        )
}

/// A fold's body: it grows open from the top and folds back up.
pub(super) fn fold(open: bool, rows: impl IntoIterator<Item = El>) -> El {
    let body = col().w_full().animated_height_auto(open, motion::soft()).children(rows);
    if open { body } else { body.inert().a11y_hidden() }
}

/// A small, faint section label over its block: "Habits", "Tasks".
pub(super) fn list_label(look: Look, words: &'static str) -> El {
    look.text(13.0, words).font(look.weight(13.0, 600.0)).color(look.muted).px(6.0).role("heading").level(2)
}

/// One action in an options sheet, like the phone's.
pub(super) fn sheet_action(look: Look, glyph: &'static Icon, label: String) -> El {
    row()
        .w_full()
        .h(54.0)
        .px(12.0)
        .gap(16.0)
        .center_y()
        .radius(16.0)
        .role("button")
        .hover_fill(look.ink_at(0.06))
        .press_fill(look.ink_at(0.1))
        .child(look.icon(glyph, 21.0).color(look.ink_at(0.7)))
        .child(look.text(15.5, label))
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;

    fn item(object: Value) -> SyncItem {
        serde_json::from_value(object).expect("an item")
    }

    #[test]
    fn a_change_shows_until_the_phone_says_the_same() {
        let old = [item(json!({ "id": "a", "text": "Tea", "done": false }))];
        let mut overlay = Overlay::default();
        overlay.patches.insert("a".into(), fields(json!({ "done": true, "time": null })));
        assert_eq!(overlay.over(&old)[0].fields, fields(json!({ "text": "Tea", "done": true })));
        overlay.settle(&old);
        assert!(is(&overlay.over(&old)[0], "done"), "another change on the phone leaves it");
        overlay.settle(&[item(json!({ "id": "a", "text": "Tea", "done": true }))]);
        assert!(overlay.patches.is_empty());
    }

    #[test]
    fn an_answer_only_settles_what_it_was_about() {
        let sent = fields(json!({ "text": " Tea " }));
        let kept = item(json!({ "id": "a", "text": "Tea" }));
        for (patch, answer, left) in [
            (json!({ "text": " Tea " }), Some(&kept), Some(json!({ "text": "Tea" }))),
            (json!({ "text": " Tea " }), None, None),
            (json!({ "text": "Coffee" }), None, Some(json!({ "text": "Coffee" }))),
            (json!({ "text": " Tea ", "done": true }), None, Some(json!({ "done": true }))),
        ] {
            let mut overlay = Overlay::default();
            overlay.patches.insert("a".into(), fields(patch));
            overlay.answered("a", &sent, answer);
            assert_eq!(overlay.patches.remove("a"), left.map(fields));
        }
    }

    #[test]
    fn a_leaving_row_is_forgotten_once_the_phone_dropped_it() {
        let mut overlay = Overlay::default();
        overlay.leaving.extend(["a".to_owned(), "b".to_owned()]);
        overlay.settle(&[item(json!({ "id": "a" }))]);
        assert!(overlay.leaves("a") && !overlay.leaves("b"));
    }
}
