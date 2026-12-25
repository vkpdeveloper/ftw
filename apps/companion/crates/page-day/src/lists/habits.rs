//! The phone's Habits page: habits on home, then the ones switched off, then a row to add one.

use std::borrow::Cow;

use calm_types::protocol::{SyncItem, SyncKind};
use calm_ui::icons::*;
use calm_ui::{Look, Ui, motion};
use rune::{El, Key, TextEdit, Tx, col, el, row};
use serde_json::{Value, json};

use super::common::{change, delete, fail, fields, num, sort_by_num, str, upsert};
use super::{Tab, page};

const HABITS: SyncKind = SyncKind::Habits;
/// The phone's HabitDefinition.MAX_ENABLED.
const MAX_ON_HOME: usize = 5;

#[derive(Default)]
pub(super) struct Habits {
    adding: bool,
    name: TextEdit,
    sheet: Option<Sheet>,
}

/// One habit's own page.
struct Sheet {
    id: String,
    /// Its name as it was opened.
    was: String,
    name: TextEdit,
    /// Delete was pressed, and asks first.
    confirming: bool,
}

fn mine(ui: &mut Ui) -> &mut Habits {
    &mut page(ui).open.habits
}

/// The phone's HabitLine.daysLabel.
fn days_label(days: &[i64]) -> String {
    const SHORT: [&str; 7] = ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"];
    let named = |on: bool| (1..=7).zip(SHORT).filter(move |(day, _)| days.contains(day) == on).map(|(_, name)| name);
    let on: Vec<&str> = named(true).collect();
    match on.as_slice() {
        all if all.len() == 7 => "Every day".into(),
        ["Mon", "Tue", "Wed", "Thu", "Fri"] => "Weekdays".into(),
        ["Sat", "Sun"] => "Weekends".into(),
        six if six.len() == 6 => format!("Every day but {}", named(false).collect::<String>()),
        few => few.join(", "),
    }
}

fn subtitle(habit: &SyncItem) -> String {
    let days: Vec<i64> = habit.fields.get("daysOfWeek").and_then(Value::as_array).into_iter().flatten().filter_map(Value::as_i64).collect();
    let count = num(habit, "doneDays").unwrap_or(0.0);
    let base = if count == 1.0 { "1 day".to_owned() } else { format!("{count} days") };
    if days.is_empty() || days.len() == 7 { base } else { format!("{base} · {}", days_label(&days).to_lowercase()) }
}

pub(super) fn view(tab: Tab, items: &[SyncItem]) -> Vec<El> {
    let look = tab.look;
    let state = &tab.lists.open.habits;
    let changes = tab.lists.changes.get(&HABITS);
    let mut shown = changes.map_or_else(|| items.iter().map(Cow::Borrowed).collect(), |changes| changes.over(items));
    shown.retain(|habit| changes.is_none_or(|changes| !changes.leaves(&habit.id)));
    sort_by_num(&mut shown, "order");
    let none = shown.is_empty();
    let (on, off): (Vec<_>, Vec<_>) = shown.into_iter().partition(|habit| habit.fields.get("enabled") != Some(&Value::Bool(false)));
    let group = |label: &str, habits: &[Cow<SyncItem>], dim: bool| {
        let rows = habits.iter().enumerate().map(|(i, habit)| motion::row(habit_row(tab, habit, dim), tab.wave(i)));
        (!habits.is_empty()).then(|| motion::row(look.group(label, rows).key(format!("habits-{label}")), 0))
    };

    let mut body = Vec::new();
    if none && !state.adding {
        body.push(look.empty("No habits yet", "", None));
    }
    body.extend(group("On home", &on, false));
    body.extend(group("Off", &off, true));
    if tab.editable {
        body.push(look.group("", [if state.adding { add_field(look, state) } else { add_row(look) }]));
    }
    if !none {
        let words = if on.len() >= MAX_ON_HOME {
            format!("{} of {MAX_ON_HOME} on home. New ones start off.", on.len())
        } else {
            format!("Up to {MAX_ON_HOME} can be on home.")
        };
        body.push(el().w_full().px(6.0).pt(12.0).child(look.words(13.0, words).color(look.muted)));
    }
    body.extend(state.sheet.as_ref().map(|open| sheet(look, open)));
    body
}

fn habit_row(tab: Tab, habit: &SyncItem, dim: bool) -> El {
    let look = tab.look;
    let (id, name) = (habit.id.clone(), str(habit, "name").unwrap_or_default().to_owned());
    let row = look.row(name.clone()).detail(subtitle(habit)).dim(dim);
    let row = if tab.editable {
        row.trailing(look.icon(&ARROW_RIGHT_01, 18.0).color(look.ink_at(0.4))).on_press(move |ui: &mut Ui| {
            let (id, was) = (id.clone(), name.clone());
            mine(ui).sheet = Some(Sheet { id, name: TextEdit::new(was.clone()), was, confirming: false });
        })
    } else {
        row
    };
    row.el().key(format!("habit-{}", habit.id))
}

fn add_row(look: Look) -> El {
    look.row("+  New habit").on_press(open_form).el().key("habit-new")
}

fn open_form(ui: &mut Ui, tx: &mut Tx) {
    mine(ui).adding = true;
    tx.focus_when_shown("habit-name", false);
}

fn add_field(look: Look, state: &Habits) -> El {
    let button = if state.name.text.trim().is_empty() { Look::round_button } else { Look::round_button_on };
    let field = look
        .pill_field("habit-name", "Habit name", &state.name, |ui| &mut mine(ui).name)
        .on_submit(add)
        .trailing(button(look, &TICK_02, "Add", 36.0).key("habit-add").on_press(add));
    let form = el().key("habit-form").w_full().padding(6.0).child(field.el()).on_key_preview(|ui: &mut Ui, event, tx| {
        let escaped = event.key == Key::Escape;
        if escaped {
            mine(ui).adding = false;
            tx.focus_when_shown("habit-new", false);
        }
        escaped
    });
    motion::fade(form)
}

fn add(ui: &mut Ui, tx: &mut Tx) {
    let state = mine(ui);
    let name = state.name.text.trim().to_owned();
    if name.is_empty() {
        return;
    }
    state.name.clear();
    state.adding = false;
    tx.focus_when_shown("habit-new", false);
    upsert(ui, HABITS, fields(json!({ "name": name })), |ui, tx, answer| {
        if let Err(why) = answer {
            let state = mine(ui);
            state.name.replace_text(name);
            open_form(ui, tx);
            fail(ui, tx, HABITS, &why);
        }
    });
}

/// Name and delete for one habit, like the phone's habit page; deleting asks first.
fn sheet(look: Look, open: &Sheet) -> El {
    let sheet = look.sheet("habit-sheet", |ui, _| mine(ui).sheet = None);
    if open.confirming {
        let cancel = look.ghost_button("Cancel").key("habit-keep").on_press(|ui: &mut Ui| {
            if let Some(sheet) = &mut mine(ui).sheet {
                sheet.confirming = false;
            }
        });
        let delete = look.solid_button("Delete").key("habit-delete").on_press(|ui: &mut Ui| {
            if let Some(sheet) = mine(ui).sheet.take() {
                delete(ui, HABITS, &sheet.id, None, |_, _| {});
            }
        });
        let buttons = row().key("habit-asks").w_full().justify_end().gap(8.0).pb(8.0).child(cancel).child(delete);
        return sheet.title(format!("Delete {}?", open.was)).el([buttons]);
    }
    let name = open.name.text.trim();
    let button = if name.is_empty() || name == open.was { Look::round_button } else { Look::round_button_on };
    let field = look
        .pill_field("habit-rename", "Name", &open.name, |ui| &mut mine(ui).sheet.get_or_insert_with(Sheet::gone).name)
        .on_submit(rename)
        .trailing(button(look, &TICK_02, "Save", 36.0).key("habit-save").on_press(rename));
    let delete = row()
        .key("habit-ask")
        .w_full()
        .h(48.0)
        .px(20.0)
        .center_y()
        .radius(24.0)
        .role("button")
        .hover_fill(look.ink_at(0.06))
        .press_fill(look.ink_at(0.1))
        .on_press(|ui: &mut Ui| {
            if let Some(sheet) = &mut mine(ui).sheet {
                sheet.confirming = true;
            }
        })
        .child(look.text(15.0, "Delete habit").color(look.muted));
    sheet.title(open.was.clone()).el([col().key("habit-fields").w_full().gap(12.0).pb(8.0).child(field.el()).child(delete)])
}

impl Sheet {
    /// Where words go that are still on their way to a sheet that has just closed.
    fn gone() -> Self {
        Self { id: String::new(), was: String::new(), name: TextEdit::default(), confirming: false }
    }
}

fn rename(ui: &mut Ui, _: &mut Tx) {
    let Some(sheet) = mine(ui).sheet.take() else { return };
    let name = sheet.name.text.trim();
    if !name.is_empty() && name != sheet.was {
        change(ui, HABITS, &sheet.id, None, fields(json!({ "name": name })));
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn days_in_words() {
        for (days, words) in [
            (&[1, 2, 3, 4, 5, 6, 7][..], "Every day"),
            (&[5, 4, 3, 2, 1], "Weekdays"),
            (&[6, 7], "Weekends"),
            (&[1, 2, 4, 5, 6, 7], "Every day but Wed"),
            (&[4, 1], "Mon, Thu"),
        ] {
            assert_eq!(days_label(days), words);
        }
    }
}
