//! Today's tasks the way the phone lays them out: the date, today's habits as pills, open tasks with the current one
//! lifted, then a "Done N" fold and a "Later N" fold grouped by day, all in one card.

use std::borrow::Cow;
use std::collections::{HashMap, HashSet};
use std::time::Duration;

use calm_logic::locale::system_locale;
use calm_logic::time::local;
use calm_logic_bar::here::{Here, Locale};
use calm_logic_bar::task_line::{day_words, heading, parse_task_line, task_day, time_words, where_words};
use calm_types::bridge::Refused;
use calm_types::protocol::{SyncItem, SyncKind};
use calm_types::{Millis, WindowKind};
use calm_ui::icons::*;
use calm_ui::kit::Parts;
use calm_ui::{Look, MenuItem, Toast, Ui, motion};
use jiff::civil::Date;
use rune::{Cx, El, Icon, Key, PointerEvent, TextEdit, Tx, col, el, row};
use serde_json::{Value, json};

use super::common::{
    change, delete, fail, fields, fold, fold_toggle, is, leave, list_label, num, remove, sheet_action, sort_by_num, stay, str, upsert,
};
use super::{Tab, page};
use crate::parts::press_when;

const TASKS: SyncKind = SyncKind::Tasks;
/// The phone's TasksRepository.MAX_TASKS_PER_DAY.
const MAX_PER_DAY: usize = 8;
/// A task just checked stays put this long, so its tick and strike play out before it folds into Done.
const DONE_LINGER: Duration = Duration::from_millis(650);
const STRIKE_MS: Millis = 340;
const HOLD: Duration = Duration::from_millis(450);
const FIELD: &str = "task-field";
const LATER: &str = "tasks-later";

static TICK: Icon = Icon {
    name: "task-tick",
    view: 24.0,
    body: r#"<path d="M6.96 12.48L10.56 15.84L17.28 8.88" stroke="currentColor" stroke-linecap="round" stroke-linejoin="round" stroke-width="2" fill="none"/>"#,
};

#[derive(Default)]
pub(super) struct Tasks {
    draft: TextEdit,
    /// The task being edited, and what the field held before.
    edit: Option<(Task, String)>,
    /// The task whose options are open.
    held: Option<Task>,
    done_open: bool,
    later_open: bool,
    lingering: HashSet<String>,
    /// Which way a strike runs, and since when.
    strikes: HashMap<String, (bool, Millis)>,
}

#[derive(Clone)]
struct Task {
    id: String,
    text: String,
    done: bool,
    time: Option<String>,
    date: String,
    order: f64,
}

impl Task {
    fn read(item: &SyncItem, today: &str) -> Option<Self> {
        let full = |key| str(item, key).filter(|words| !words.is_empty());
        // Rows rolled over to a later day are history on the phone and never shown.
        if full("rolledTo").is_some() {
            return None;
        }
        Some(Self {
            id: item.id.clone(),
            text: full("text")?.to_owned(),
            done: is(item, "done"),
            time: full("time").map(str::to_owned),
            date: str(item, "date").filter(|date| date.len() == 10 && date.parse::<Date>().is_ok()).unwrap_or(today).to_owned(),
            order: num(item, "order").unwrap_or(0.0),
        })
    }
}

fn mine(ui: &mut Ui) -> &mut Tasks {
    &mut page(ui).open.tasks
}

/// This computer's zone and region, for days and hours in words.
fn here() -> Here {
    Here { zone: local().zone().clone(), locale: Locale::parse(&system_locale().unwrap_or_default()) }
}

/// Habits on today's list, like the phone's home: switched on, started, and due on this weekday.
fn due_today<'a>(mut habits: Vec<Cow<'a, SyncItem>>, today: Date) -> Vec<Cow<'a, SyncItem>> {
    let (weekday, date) = (json!(today.weekday().to_monday_one_offset()), today.to_string());
    habits.retain(|habit| {
        habit.fields.get("enabled") != Some(&Value::Bool(false))
            && str(habit, "startDate").unwrap_or_default() <= date.as_str()
            && habit.fields.get("daysOfWeek").and_then(Value::as_array).is_none_or(|days| days.contains(&weekday))
    });
    sort_by_num(&mut habits, "order");
    habits
}

fn by_day(mut tasks: Vec<Task>) -> Vec<(String, Vec<Task>)> {
    tasks.sort_by(|a, b| a.date.cmp(&b.date).then(a.order.total_cmp(&b.order)));
    let mut days: Vec<(String, Vec<Task>)> = Vec::new();
    for task in tasks {
        match days.last_mut().filter(|(date, _)| *date == task.date) {
            Some((_, day)) => day.push(task),
            None => days.push((task.date.clone(), vec![task])),
        }
    }
    days
}

pub(super) fn view(tab: Tab, cx: &mut Cx<Ui>, items: &[SyncItem], habits: &[SyncItem]) -> Vec<El> {
    let look = tab.look;
    let state = &tab.lists.open.tasks;
    let (here, now) = (here(), cx.unix_ms());
    let day = task_day(&here, now);
    let today = day.to_string();
    let changes = tab.lists.changes.get(&TASKS);
    let leaves = |task: &Task| changes.is_some_and(|changes| changes.leaves(&task.id));
    let items = changes.map_or_else(|| items.iter().map(Cow::Borrowed).collect(), |changes| changes.over(items));
    let habits = match tab.lists.changes.get(&SyncKind::Habits) {
        Some(changes) => changes.over(habits),
        None => habits.iter().map(Cow::Borrowed).collect(),
    };

    let tasks = items.iter().filter_map(|item| Task::read(item, &today));
    let (mut todays, later): (Vec<Task>, Vec<Task>) = tasks.partition(|task| task.date <= today);
    todays.sort_by(|a, b| a.order.total_cmp(&b.order));
    let any_today = !todays.is_empty();
    let full = todays.len() >= MAX_PER_DAY;
    let shown = todays.into_iter().filter(|task| !leaves(task));
    let (open, done): (Vec<Task>, Vec<Task>) = shown.partition(|task| !task.done || state.lingering.contains(&task.id));
    let current = open.iter().find(|task| !task.done).map(|task| task.id.clone());
    let later: Vec<Task> = later.into_iter().filter(|task| !leaves(task)).collect();
    let (done_count, later_count) = (done.len(), later.len());

    let mut body = Vec::new();
    if tab.editable {
        body.push(motion::section(field(tab, full).key("task-new"), 0));
    }
    let date = look.text(15.0, heading(&today)).color(look.ink_at(0.7));
    body.push(motion::section(el().key("task-date").w_full().px(6.0).pt(20.0).child(date), 1));
    let habits = due_today(habits, day);
    if !habits.is_empty() {
        let pills = habits.iter().map(|habit| habit_pill(tab, habit));
        let block = col().key("task-habits").w_full().pt(20.0).gap(8.0).child(list_label(look, "Habits"));
        body.push(motion::section(block.child(row().w_full().flex_wrap().gap(8.0).children(pills)), 2));
    }
    if !any_today && later_count == 0 {
        body.push(look.empty("No tasks yet", "", None));
    } else {
        let mut row = |task: &Task, index| {
            let now_on = current.as_ref() == Some(&task.id);
            motion::row(el().key(format!("task-row-{}", task.id)).w_full().child(task_row(tab, cx, &here, task, now_on)), index)
        };
        let open_rows: Vec<El> = open.iter().enumerate().map(|(i, task)| row(task, tab.wave(i))).collect();
        let done_rows: Vec<El> = done.iter().map(|task| row(task, 0)).collect();
        let days = by_day(later).into_iter().map(|(date, tasks)| {
            let name = look.text(12.0, day_words(&date, &here, now)).font(look.weight(12.0, 600.0)).color(look.muted);
            let rows: Vec<El> = tasks.iter().map(|task| row(task, 0)).collect();
            let day = col().key(format!("day-{date}")).w_full().child(el().px(12.0).pt(12.0).pb(4.0).child(name)).children(rows);
            motion::row(day, 0)
        });
        // Dimmer than today's: in view, but not today's work.
        let days: Vec<El> = days.map(|day| day.dim(0.75)).collect();
        let toggle = |key: &str, words: &str, count: usize, open: bool, flip: fn(&mut Tasks)| {
            let button =
                fold_toggle(look, format!("{words} {count}"), open, move |ui: &mut Ui| flip(mine(ui))).key(format!("{key}-toggle"));
            motion::row(rune::row().key(key.to_owned()).w_full().child(button), 0)
        };
        let done_toggle =
            (done_count > 0).then(|| toggle("tasks-done", "Done", done_count, state.done_open, |tasks| tasks.done_open = !tasks.done_open));
        let later_toggle =
            (later_count > 0).then(|| toggle(LATER, "Later", later_count, state.later_open, |tasks| tasks.later_open = !tasks.later_open));
        let card = look
            .card(col().w_full().radius(22.0).padding(6.0))
            .children(open_rows)
            .maybe(done_toggle)
            .child(fold(state.done_open && done_count > 0, done_rows).key("done-fold"))
            .maybe(later_toggle)
            .child(fold(state.later_open && later_count > 0, days).key("later-fold"));
        let block = col().key("task-list").w_full().pt(20.0).gap(8.0).maybe(any_today.then(|| list_label(look, "Tasks")));
        body.push(motion::section(block.child(card), 3));
    }
    body.extend(state.held.as_ref().map(|task| options(tab, task, &today)));
    body
}

fn field(tab: Tab, full: bool) -> El {
    let look = tab.look;
    let state = &tab.lists.open.tasks;
    let editing = state.edit.is_some();
    let (glyph, label) = if editing { (&TICK_02, "Save") } else { (&ADD_01, "Add") };
    let button = if state.draft.text.trim().is_empty() { Look::round_button } else { Look::round_button_on };
    let words = if full && !editing { "Finish a task to add more" } else { "Type your task" };
    let field = look
        .pill_field(FIELD, words, &state.draft, |ui| &mut mine(ui).draft)
        .prose()
        .on_submit(submit)
        .trailing(button(look, glyph, label, 36.0).key("task-submit").on_press(submit));
    el().w_full().pt(8.0).child(field.el()).on_key_preview(|ui: &mut Ui, event, _| {
        let editing = event.key == Key::Escape && mine(ui).edit.is_some();
        if editing && let Some((_, before)) = mine(ui).edit.take() {
            mine(ui).draft.replace_text(before);
        }
        editing
    })
}

/// The day a task goes to from the menu, and what the menu calls it.
fn other_day(task: &Task, today: &str) -> (String, &'static str) {
    let tomorrow = today.parse::<Date>().ok().and_then(|day| day.tomorrow().ok()).map(|day| day.to_string());
    match tomorrow.filter(|_| task.date.as_str() <= today) {
        Some(tomorrow) => (tomorrow, "Move to tomorrow"),
        None => (today.to_owned(), "Move to today"),
    }
}

fn move_over(ui: &mut Ui, tx: &mut Tx, task: Task) {
    let today = task_day(&here(), tx.unix_ms()).to_string();
    let (to, _) = other_day(&task, &today);
    let time = task.time.clone();
    move_to(ui, task, to, time);
}

fn menu(task: &Task, today: &str) -> Vec<MenuItem> {
    let (edit, moved, gone) = (task.clone(), task.clone(), task.clone());
    vec![
        MenuItem::new("Edit").on_press(move |ui, tx| start_edit(ui, tx, edit.clone())),
        MenuItem::new(other_day(task, today).1).on_press(move |ui, tx| move_over(ui, tx, moved.clone())),
        MenuItem::separator(),
        MenuItem::new("Delete").on_press(move |ui, _| del(ui, gone.clone())),
    ]
}

fn options(tab: Tab, task: &Task, today: &str) -> El {
    let look = tab.look;
    let (edit, moved, gone) = (task.clone(), task.clone(), task.clone());
    let actions = [
        sheet_action(look, &PENCIL_EDIT_02, "Edit".into())
            .key("held-edit")
            .on_press(move |ui: &mut Ui, tx: &mut Tx| start_edit(ui, tx, edit.clone())),
        sheet_action(look, &ARROW_RIGHT_02, other_day(task, today).1.into()).key("held-move").on_press(move |ui: &mut Ui, tx: &mut Tx| {
            mine(ui).held = None;
            move_over(ui, tx, moved.clone());
        }),
        sheet_action(look, &DELETE_02, "Delete".into()).key("held-delete").on_press(move |ui: &mut Ui| {
            mine(ui).held = None;
            del(ui, gone.clone());
        }),
    ];
    look.sheet("task-options", |ui, _| mine(ui).held = None).title(task.text.clone()).el([col().w_full().pb(8.0).children(actions)])
}

fn submit(ui: &mut Ui, tx: &mut Tx) {
    let now = tx.unix_ms();
    let here = here();
    let text = mine(ui).draft.text.trim().to_owned();
    if text.is_empty() {
        return;
    }
    let line = parse_task_line(&text, &here, now);
    if let Some((task, before)) = mine(ui).edit.take() {
        mine(ui).draft.replace_text(before);
        // A day typed into the edit moves the task there, keeping its time unless a new one was typed.
        match line.date.filter(|date| *date != task.date) {
            Some(date) => {
                let time = line.time.or_else(|| task.time.clone());
                move_to(ui, Task { text: line.text, ..task }, date, time);
            }
            None => change(ui, TASKS, &task.id, Some(&task.date), fields(json!({ "text": line.text, "time": line.time }))),
        }
        return;
    }
    let today = task_day(&here, now).to_string();
    let date = line.date.unwrap_or_else(|| today.clone());
    mine(ui).draft.clear();
    let item = fields(json!({ "text": line.text, "date": date, "time": line.time }));
    upsert(ui, TASKS, item, move |ui, tx, answer| match answer {
        // Tasks for another day don't appear in today's list, so say where they went.
        Ok(_) if date != today => {
            let place = where_words(&date, line.time.as_deref(), &here, now);
            ui.show_toast(
                tx,
                Toast::new(format!("Added to {place}")).action("View", |ui, tx| {
                    mine(ui).later_open = true;
                    tx.scroll_into_view(LATER);
                }),
            );
        }
        Ok(_) => {}
        Err(why) => {
            if mine(ui).draft.text.is_empty() {
                mine(ui).draft.replace_text(text);
            }
            fail_for(ui, tx, &date, &why);
        }
    });
}

/// Why the phone did not take a task for `date`: a full day says so.
fn fail_for(ui: &mut Ui, tx: &mut Tx, date: &str, why: &Refused) {
    if why.code == "busy" {
        let day = day_words(date, &here(), tx.unix_ms());
        ui.toast(tx, format!("{day} already has {MAX_PER_DAY} tasks"));
    } else {
        fail(ui, tx, TASKS, why);
    }
}

fn start_edit(ui: &mut Ui, tx: &mut Tx, task: Task) {
    let state = mine(ui);
    state.held = None;
    let before = state.edit.take().map_or_else(|| state.draft.text.to_string(), |(_, before)| before);
    state.draft.replace_text(task.text.clone());
    state.edit = Some((task, before));
    tx.focus_when_shown(FIELD, false);
}

fn toggle(ui: &mut Ui, tx: &mut Tx, task: &Task) {
    let done = !task.done;
    let id = task.id.clone();
    mine(ui).strikes.insert(id.clone(), (done, tx.unix_ms()));
    if done {
        mine(ui).lingering.insert(id.clone());
        ui.after(tx, DONE_LINGER, move |ui, tx| {
            mine(ui).lingering.remove(&id);
            tx.animated();
        });
    }
    change(ui, TASKS, &task.id, Some(&task.date), fields(json!({ "done": done })));
}

/// Adds the task to `to`, then takes it off its own day. Undo puts it back.
fn move_to(ui: &mut Ui, task: Task, to: String, time: Option<String>) {
    leave(ui, TASKS, &task.id);
    let item = fields(json!({ "text": task.text, "date": to, "time": time }));
    upsert(ui, TASKS, item, move |ui, tx, added| match added {
        Err(why) => {
            stay(ui, TASKS, &task.id);
            fail_for(ui, tx, &to, &why);
        }
        Ok(moved) => remove(ui, TASKS, &task.id.clone(), Some(task.date.clone()), move |ui, tx, gone| {
            if let Err(why) = gone {
                stay(ui, TASKS, &task.id);
                return fail_for(ui, tx, &to, &why);
            }
            let place = where_words(&to, time.as_deref(), &here(), tx.unix_ms());
            let undo = move |ui: &mut Ui, _: &mut Tx| {
                let task = task.clone();
                remove(ui, TASKS, &moved.id, Some(to.clone()), move |ui, tx, gone| match gone {
                    Ok(()) => add_back(ui, &task),
                    Err(why) => fail_for(ui, tx, &task.date, &why),
                });
            };
            ui.show_toast(tx, Toast::new(format!("Moved to {place}")).action("Undo", undo));
        }),
    });
}

fn del(ui: &mut Ui, task: Task) {
    delete(ui, TASKS, &task.id.clone(), Some(task.date.clone()), move |ui, tx| {
        ui.show_toast(tx, Toast::new("Task deleted").action("Undo", move |ui, _| add_back(ui, &task)));
    });
}

fn add_back(ui: &mut Ui, task: &Task) {
    let date = task.date.clone();
    let item = fields(json!({ "text": task.text, "date": task.date, "time": task.time }));
    upsert(ui, TASKS, item, move |ui, tx, answer| {
        if let Err(why) = answer {
            fail_for(ui, tx, &date, &why);
        }
    });
}

/// A round box and the task beside it. The whole row toggles; holding it opens its options, right-click opens the
/// same as a menu. The current task sits on a soft surface that glides from row to row as tasks are checked.
fn task_row(tab: Tab, cx: &mut Cx<Ui>, here: &Here, task: &Task, now_on: bool) -> El {
    let look = tab.look;
    let state = &tab.lists.open.tasks;
    let editing = state.edit.as_ref().is_some_and(|(edited, _)| edited.id == task.id);
    let alpha = match (editing, task.done, now_on) {
        (true, ..) => 0.3,
        (_, true, _) => 0.35,
        (.., true) => 1.0,
        _ => 0.75,
    };
    let surface = now_on.then(|| {
        el().pin(Some(0.0), Some(0.0), Some(0.0), Some(0.0))
            .radius(16.0)
            .fill(look.surface)
            .matched("task-now")
            .matched_in_place()
            .matched_motion(motion::soft())
    });
    let words = look
        .words(16.5, task.text.clone())
        .font(look.style(16.5).lh(24.0))
        .max_lines(2)
        .color(look.ink_at(alpha))
        .strike(0, struck(state, cx, task), None)
        .grow(1.0)
        .min_w(0.0);
    let time = task.time.as_ref().map(|time| {
        let words = look.text(12.5, time_words(time, here)).font_features([(*b"tnum", 1)]).color(look.ink_at(alpha * 0.7));
        el().pt(3.0).child(words)
    });
    let line = motion::pressable(row().key(format!("task-{}", task.id)).w_full().items_start().gap(14.0).px(12.0).py(10.0).radius(16.0))
        .role("checkbox")
        .checked(task.done)
        .maybe(surface)
        .child(check(tab, task.done))
        .child(words)
        .maybe(time);
    let (tapped, held, clicked) = (task.clone(), task.clone(), task.clone());
    let line = press_when(line, tab.editable, move |ui: &mut Ui, tx: &mut Tx| toggle(ui, tx, &tapped));
    if !tab.editable {
        return line;
    }
    line.when(!now_on, |line| line.hover_fill(look.ink_at(0.04)))
        .on_long_press(move |ui: &mut Ui, _: PointerEvent, _| mine(ui).held = Some(held.clone()))
        .long_press_delay(HOLD)
        // Rune looks for a mouse held still only while a frame is drawn, so one is asked for at that time.
        .on_pressing_change(|ui: &mut Ui, on, tx| {
            if on {
                ui.after(tx, HOLD + Duration::from_millis(10), |_, _| {});
            }
        })
        .on_secondary_press(move |ui: &mut Ui, at, tx| {
            let today = task_day(&self::here(), tx.unix_ms()).to_string();
            let task = clicked.clone();
            ui.open_menu(WindowKind::Main, tx, at, move |_| menu(&task, &today));
        })
}

/// How far into the task's words the strike runs, in bytes. It sweeps across each line in turn.
fn struck(state: &Tasks, cx: &Cx<Ui>, task: &Task) -> usize {
    let count = task.text.chars().count();
    let letters = match state.strikes.get(&task.id) {
        Some(&(done, since)) if done == task.done && !cx.system_reduced_motion() => {
            let (letters, next) = strike(count, done, (cx.unix_ms() - since).max(0));
            if let Some(next) = next {
                cx.wake_at_unix(since + next);
            }
            letters
        }
        _ if task.done => count,
        _ => 0,
    };
    task.text.char_indices().nth(letters).map_or(task.text.len(), |(at, _)| at)
}

/// How many of `count` letters are struck `passed` ms after a tick, or an untick, and at how many ms that changes next.
fn strike(count: usize, done: bool, passed: Millis) -> (usize, Option<Millis>) {
    let letters = |at: Millis| {
        let far = (at as f32 / STRIKE_MS as f32).min(1.0);
        let eased = far * far * (3.0 - 2.0 * far);
        (count as f32 * if done { eased } else { 1.0 - eased }).round() as usize
    };
    let struck = letters(passed);
    // A long task has letters due faster than a screen draws: they wait for each other.
    (struck, (passed + 8..=STRIKE_MS + 8).find(|&at| letters(at) != struck))
}

/// Checking fills the ring from the centre with a little overshoot, then draws the tick; unchecking runs back.
fn check(tab: Tab, done: bool) -> El {
    let look = tab.look;
    let ring = el().absolute(0.0, 0.0).size(24.0, 24.0).radius(12.0).border(1.5, look.ink_at(if done { 0.0 } else { 0.45 }));
    let disc = el()
        .absolute(0.0, 0.0)
        .size(24.0, 24.0)
        .radius(12.0)
        .fill(look.ink_at(0.6))
        .scale(if done { 1.0 } else { 0.0 })
        .scale_motion(motion::quick());
    let tick = el()
        .absolute(0.0, 0.0)
        .h(24.0)
        .animated_width(if done { 24.0 } else { 0.0 }, motion::soft())
        .clip_soft(0.0)
        .child(look.icon(&TICK, 24.0).color(look.bg));
    el().size(24.0, 24.0).child(ring).child(disc).child(tick).a11y_hidden()
}

/// A habit due today: quiet until marked, then filled with ink.
fn habit_pill(tab: Tab, habit: &SyncItem) -> El {
    let look = tab.look;
    let (done, can_tap) = (is(habit, "doneToday"), is(habit, "canTapToday"));
    let pill = motion::pressable(el().key(format!("habit-{}", habit.id)).max_w_full().h(36.0).px(16.0).center_y().radius(18.0))
        .role("checkbox")
        .checked(done);
    let pill = if done { pill.fill(look.ink) } else { look.control(pill) };
    let ink = if done { look.bg } else { look.ink_at(0.85) };
    let name = look.text(13.5, str(habit, "name").unwrap_or_default().to_owned()).font(look.weight(13.5, 600.0)).color(ink).truncate();
    let id = habit.id.clone();
    press_when(pill.child(name), tab.editable, move |ui: &mut Ui, _: &mut Tx| {
        if done || can_tap {
            change(ui, SyncKind::Habits, &id, None, fields(json!({ "doneToday": !done })));
        }
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn task(object: Value) -> Option<Task> {
        Task::read(&serde_json::from_value(object).expect("an item"), "2026-11-10")
    }

    #[test]
    fn which_rows_are_tasks_and_their_day() {
        for (item, date) in [
            (json!({ "id": "a", "text": "Tea", "date": "2026-11-12" }), Some("2026-11-12")),
            (json!({ "id": "a", "text": "Tea", "date": "soon" }), Some("2026-11-10")),
            (json!({ "id": "a", "text": "Tea" }), Some("2026-11-10")),
            (json!({ "id": "a", "text": "Tea", "rolledTo": "2026-11-12" }), None),
            (json!({ "id": "a", "text": "" }), None),
            (json!({ "id": "a" }), None),
        ] {
            assert_eq!(task(item.clone()).map(|task| task.date).as_deref(), date, "{item}");
        }
    }

    #[test]
    fn a_strike_is_drawn_once_a_letter_until_it_is_whole() {
        for (count, done) in [(0, true), (1, true), (16, true), (16, false), (300, true), (300, false)] {
            let (mut at, mut draws) = (0, 0);
            while let (_, Some(next)) = strike(count, done, at) {
                assert!(next >= at + 8, "{count} {done}");
                (at, draws) = (next, draws + 1);
            }
            assert_eq!(strike(count, done, at).0, if done { count } else { 0 }, "{count} {done}");
            assert!(draws <= count && draws <= 43, "{count} {done}: {draws}");
            assert_eq!(strike(count, done, 5_000), strike(count, done, at));
        }
    }

    #[test]
    fn habits_due_today() {
        // A Tuesday.
        let today = jiff::civil::date(2026, 11, 10);
        let habits: Vec<SyncItem> = serde_json::from_value(json!([
            { "id": "last", "startDate": "2026-11-10", "order": 9 },
            { "id": "tuesdays", "startDate": "2026-11-01", "daysOfWeek": [2], "order": 1 },
            { "id": "mondays", "startDate": "2026-11-01", "daysOfWeek": [1] },
            { "id": "off", "startDate": "2026-11-01", "enabled": false },
            { "id": "tomorrow", "startDate": "2026-11-11" },
        ]))
        .expect("habits");
        let due = due_today(habits.iter().map(Cow::Borrowed).collect(), today);
        assert_eq!(due.iter().map(|habit| habit.id.as_str()).collect::<Vec<_>>(), ["tuesdays", "last"]);
    }

    #[test]
    fn later_is_grouped_by_day_in_order() {
        let tasks = [("a", "2026-11-13", 1), ("b", "2026-11-11", 0), ("c", "2026-11-13", 0)]
            .map(|(id, date, order)| task(json!({ "id": id, "text": id, "date": date, "order": order })).expect("a task"));
        let days = by_day(tasks.to_vec());
        let ids: Vec<(&str, Vec<&str>)> =
            days.iter().map(|(date, day)| (date.as_str(), day.iter().map(|task| task.id.as_str()).collect())).collect();
        assert_eq!(ids, [("2026-11-11", vec!["b"]), ("2026-11-13", vec!["c", "a"])]);
    }
}
