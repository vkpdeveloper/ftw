use std::time::Duration;

use calm_types::View;
use calm_types::bridge::Refused;
use calm_types::protocol::{SyncItem, SyncKind};
use calm_types::requests::{SyncDelete, SyncUpsert};
use calm_ui::testing::Live;
use serde_json::{Value, json};

use crate::{button, enter, escape, has, reads_well, stage};

fn open(tab: &str) -> Live {
    let mut live = stage(View::Lists).size(1080.0, 2000.0).open();
    live.press(&format!("list-kinds/{tab}"));
    // A new item gets its id from the phone.
    live.host.answer::<SyncUpsert>(|asked| {
        let mut item = asked.item;
        item.entry("id").or_insert("new".into());
        Ok(calm_types::requests::SyncOne { item: serde_json::from_value(Value::Object(item)).expect("an item") })
    });
    live.host.forget();
    live
}

/// The items sent to the phone since the last look, as it gets them.
fn sent(live: &Live) -> Vec<Value> {
    let sent = live.host.asked::<SyncUpsert>().into_iter().map(|asked| Value::Object(asked.item)).collect();
    live.host.forget();
    sent
}

/// The ids taken off the phone since the last look.
fn taken(live: &Live) -> Vec<String> {
    live.host.asked::<SyncDelete>().into_iter().map(|asked| asked.item_id).collect()
}

/// The phone sends a list again after `edit`.
fn synced(live: &mut Live, kind: SyncKind, edit: impl FnOnce(&mut Vec<SyncItem>)) {
    live.state(|snap| {
        let list = snap.phone.as_mut().and_then(|phone| phone.sync.get_mut(&kind)).expect("the list");
        let mut new = (**list).clone();
        edit(&mut new.items);
        *list = new.into();
    });
}

fn secondary(live: &mut Live, key: &str) {
    let (x, y) = live.find(key).expect("the row");
    live.secondary_down(x, y);
    live.secondary_up(x, y);
    live.settle();
}

fn top(live: &Live, key: &str) -> f32 {
    live.elements().iter().find(|info| info.key.as_deref() == Some(key)).unwrap_or_else(|| panic!("{key}")).rect[1]
}

/// An item of the phone's list as it was sent here.
fn item(live: &Live, kind: SyncKind, id: &str) -> SyncItem {
    let phone = live.state.phone().expect("a phone");
    phone.sync[&kind].items.iter().find(|item| item.id == id).unwrap_or_else(|| panic!("{id}")).clone()
}

fn date_of(live: &Live, task: &str) -> Value {
    item(live, SyncKind::Tasks, task).fields["date"].clone()
}

fn busy() -> Refused {
    Refused { code: "busy".into(), msg: "Full".into() }
}

#[test]
fn a_ticked_task_lingers_then_folds_into_done() {
    let mut live = open("Tasks");
    live.host.hold::<SyncUpsert>();
    live.rt.click("task-k1");
    for _ in 0..24 {
        live.rt.frame(1.0 / 60.0);
    }
    let day = date_of(&live, "k1");
    assert_eq!(sent(&live), [json!({ "id": "k1", "date": day, "done": true })]);
    assert!(live.shows("Done 2"), "it stays while its tick plays, before the phone has answered");
    assert!(top(&live, "task-k1") < top(&live, "task-k2"));
    live.wait(Duration::from_millis(700));
    assert!(live.shows("Done 3"));

    live.press("tasks-done-toggle");
    assert!(top(&live, "task-k1") > top(&live, "tasks-done-toggle"));
    live.press("task-k1");
    assert_eq!(sent(&live), [json!({ "id": "k1", "date": day, "done": false })]);
    assert!(live.shows("Done 2") && top(&live, "task-k1") < top(&live, "task-k2"), "back at once, to its own place");
}

#[test]
fn a_tick_the_phone_refuses_goes_back() {
    let mut live = open("Tasks");
    live.host.refuse::<SyncUpsert>("failed", "The phone is full");
    live.press("task-k1");
    live.wait(Duration::from_millis(700));
    assert!(live.shows("Done 2") && live.shows("The phone is full"));
    live.host.refuse::<SyncUpsert>("unsupported", "no");
    live.press("task-k2");
    assert!(live.shows("The phone does not share tasks yet"));
}

#[test]
fn a_tick_stands_until_the_phone_says_otherwise() {
    let mut live = open("Tasks");
    live.press("task-k1");
    live.wait(Duration::from_millis(700));
    let done = |live: &mut Live, done: bool| {
        synced(live, SyncKind::Tasks, |items| {
            items[0].fields.insert("done".into(), done.into());
        })
    };
    done(&mut live, false);
    assert!(live.shows("Done 3"), "the phone's old list does not undo it");
    done(&mut live, true);
    done(&mut live, false);
    assert!(live.shows("Done 2"), "but a change on the phone after that does");
}

#[test]
fn adding_a_task() {
    let mut live = open("Tasks");
    let today = date_of(&live, "k1");
    live.press("task-field");
    live.write("  Buy milk ");
    enter(&mut live);
    assert_eq!(sent(&live), [json!({ "text": "Buy milk", "date": today })]);
    synced(&mut live, SyncKind::Tasks, |items| {
        let new = json!({ "id": "k10", "text": "Buy milk", "date": today, "order": 9 });
        items.push(serde_json::from_value(new).expect("a task"));
    });
    assert!(top(&live, "task-k10") > top(&live, "task-k4"));

    // For another day it says where it went, and shows it.
    live.press("task-field");
    live.write("Call the bank tomorrow");
    enter(&mut live);
    assert_eq!(sent(&live), [json!({ "text": "Call the bank", "date": date_of(&live, "k6") })]);
    assert!(live.shows("Added to tomorrow"));
    button(&mut live, "button", "View");
    let later = live.elements().iter().find(|info| info.key.as_deref() == Some("tasks-later-toggle")).and_then(|info| info.expanded);
    assert_eq!(later, Some(true));

    enter(&mut live);
    assert_eq!(sent(&live), Vec::<Value>::new(), "nothing typed, nothing added");
}

#[test]
fn a_task_the_phone_has_no_room_for_is_typed_back() {
    let mut live = open("Tasks");
    live.host.answer::<SyncUpsert>(|_| Err(busy()));
    live.press("task-field");
    live.write("Buy milk");
    enter(&mut live);
    assert!(live.shows("Today already has 8 tasks"));
    assert_eq!(live.find_by_role("textbox", "Type your task").map(|field| field.text), Ok(Some("Buy milk".into())));
}

#[test]
fn a_full_day_says_so_in_the_field() {
    let mut live = open("Tasks");
    synced(&mut live, SyncKind::Tasks, |items| {
        let one = items[0].clone();
        items.extend((0..3).map(|i| SyncItem { id: format!("more-{i}"), ..one.clone() }));
    });
    assert!(live.find_by_role("textbox", "Finish a task to add more").is_ok());
}

#[test]
fn editing_a_task_and_leaving_it() {
    let mut live = open("Tasks");
    let day = date_of(&live, "k2");
    live.press("task-field");
    live.write("Half typed");
    secondary(&mut live, "task-k2");
    button(&mut live, "menuitem", "Edit");
    assert!(live.find_by_role("button", "Save").is_ok());
    let field = |live: &Live| live.find_by_role("textbox", "Type your task").expect("the field");
    assert!(field(&live).focused);
    assert_eq!(field(&live).text.as_deref(), Some("Book train tickets"));
    escape(&mut live);
    assert_eq!(field(&live).text.as_deref(), Some("Half typed"), "Escape brings back what was typed before");
    assert_eq!(sent(&live), Vec::<Value>::new());

    secondary(&mut live, "task-k2");
    button(&mut live, "menuitem", "Edit");
    live.write(" at 9pm");
    enter(&mut live);
    assert_eq!(sent(&live), [json!({ "id": "k2", "date": day, "text": "Book train tickets", "time": "21:00" })]);
    assert_eq!(field(&live).text.as_deref(), Some("Half typed"));
}

#[test]
fn moving_a_task_and_back() {
    let mut live = open("Tasks");
    let (today, tomorrow) = (date_of(&live, "k1"), date_of(&live, "k6"));
    secondary(&mut live, "task-k1");
    button(&mut live, "menuitem", "Move to tomorrow");
    assert!(!has(&live, "task-k1"), "it leaves today at once");
    assert_eq!(taken(&live), ["k1"]);
    assert_eq!(sent(&live), [json!({ "text": "Send the invoice", "date": tomorrow, "time": "11:00" })]);
    assert!(live.shows("Moved to tomorrow"), "{:?}", live.words());
    button(&mut live, "button", "Undo");
    assert_eq!(taken(&live), ["new"]);
    assert_eq!(sent(&live), [json!({ "text": "Send the invoice", "date": today, "time": "11:00" })]);
}

#[test]
fn a_task_that_cannot_move_stays() {
    let mut live = open("Tasks");
    live.host.answer::<SyncUpsert>(|_| Err(busy()));
    secondary(&mut live, "task-k1");
    button(&mut live, "menuitem", "Move to tomorrow");
    assert!(has(&live, "task-k1") && live.shows("Tomorrow already has 8 tasks"), "{:?}", live.words());
    assert_eq!(taken(&live), Vec::<String>::new());
}

#[test]
fn holding_a_task_opens_its_options_and_does_not_tick_it() {
    let mut live = open("Tasks");
    let day = date_of(&live, "k1");
    let (x, y) = live.find("task-k1").expect("the task");
    live.pointer_down(x, y);
    live.wait(Duration::from_millis(500));
    live.pointer_up(x, y);
    live.settle();
    assert!(live.find_by_role("dialog", "Send the invoice").is_ok());
    assert_eq!(sent(&live), Vec::<Value>::new());
    live.press("held-delete");
    assert!(!has(&live, "task-k1") && live.shows("Task deleted"));
    assert_eq!(
        live.host.asked::<SyncDelete>(),
        [SyncDelete { kind: SyncKind::Tasks, item_id: "k1".into(), date: day.as_str().map(str::to_owned) }]
    );
    button(&mut live, "button", "Undo");
    assert_eq!(sent(&live), [json!({ "text": "Send the invoice", "date": day, "time": "11:00" })]);
}

#[test]
fn a_task_the_phone_keeps_comes_back() {
    let mut live = open("Tasks");
    live.host.hold::<SyncDelete>();
    secondary(&mut live, "task-k1");
    button(&mut live, "menuitem", "Delete");
    assert!(!has(&live, "task-k1"));
    live.host.refuse::<SyncDelete>("failed", "Not now");
    live.host.release::<SyncDelete>();
    live.settle();
    assert!(has(&live, "task-k1") && live.shows("Not now"));
}

#[test]
fn a_habit_ticks_both_ways_when_it_can() {
    let mut live = open("Tasks");
    live.host.hold::<SyncUpsert>();
    for done in [true, false] {
        live.press("habit-h1");
        assert_eq!(sent(&live), [json!({ "id": "h1", "doneToday": done })]);
    }
    synced(&mut live, SyncKind::Habits, |items| {
        items[2].fields.insert("canTapToday".into(), false.into());
    });
    live.press("habit-h3");
    assert_eq!(sent(&live), Vec::<Value>::new(), "the phone would not take it");
}

#[test]
fn a_new_habit_is_typed_where_the_row_was() {
    let mut live = open("Habits");
    live.press("habit-new");
    live.write("Swim");
    escape(&mut live);
    assert!(has(&live, "habit-new") && !has(&live, "habit-name"));
    live.press("habit-new");
    live.host.refuse::<SyncUpsert>("failed", "Not now");
    enter(&mut live);
    assert_eq!(sent(&live), [json!({ "name": "Swim" })]);
    assert!(live.shows("Not now") && live.shows("Swim"), "a refused habit is back in the field");
}

#[test]
fn renaming_and_deleting_a_habit() {
    let mut live = open("Habits");
    live.press("habit-h1");
    live.press("habit-rename");
    live.write("!");
    enter(&mut live);
    assert!(!has(&live, "habit-rename"));
    let names = sent(&live);
    assert_eq!(names, [json!({ "id": "h1", "name": "Read 20 pages!" })]);
    assert!(live.shows("Read 20 pages!"));

    live.press("habit-h2");
    live.press("habit-ask");
    assert!(live.shows("Delete Walk?"));
    live.press("habit-keep");
    assert!(live.shows("Delete habit"));
    live.press("habit-ask");
    live.press("habit-delete");
    assert!(!has(&live, "habit-h2") && !live.shows("Delete Walk?"));
    assert_eq!(taken(&live), ["h2"]);
}

#[test]
fn a_spend_is_saved_or_comes_back() {
    let mut live = open("Spending");
    live.press("spend-new");
    live.write("2x5.50");
    live.press("spend-note");
    live.write("food");
    live.host.refuse::<SyncUpsert>("failed", "Not now");
    enter(&mut live);
    assert_eq!(sent(&live), [json!({ "amount": 25.5, "note": "food" })], "only digits stay in the amount");
    assert!(has(&live, "spend-form") && live.shows("25.5") && live.shows("Not now"));
    live.host.answer_json("sync.upsert", |_| Ok(json!({ "item": { "id": "s99" } })));
    live.press("spend-save");
    assert!(!has(&live, "spend-form") && live.shows("Spend saved"));
}

#[test]
fn looking_through_spending() {
    let mut live = open("Spending");
    live.press("spend-period/Day");
    assert!(live.shows("₹1,749"), "{:?}", live.words());
    live.press("spend-earlier");
    assert!(live.shows("₹220"));
    live.press("spend-by/Merchant");
    assert!(has(&live, "spend-by-true-Uber"));
    live.press("spend-later");
    assert!(live.shows("₹1,749"));
}

#[test]
fn writing_notes() {
    let mut live = open("Notes");
    live.press("note-draft");
    live.write("Ask about the lease");
    enter(&mut live);
    assert_eq!(sent(&live), [json!({ "text": "Ask about the lease" })]);

    let id = "2026-11-08-201500.md";
    live.press(&format!("note-{id}"));
    live.write("!");
    live.press("note-save");
    assert_eq!(sent(&live), [json!({ "id": id, "text": "Wi-Fi at the studio: calm-guest!" })]);
    assert!(live.shows("calm-guest!"));

    live.press(&format!("note-{id}"));
    live.press("note-delete");
    assert!(!has(&live, &format!("note-{id}")));
    assert_eq!(taken(&live), [id]);
    live.host.forget();
    button(&mut live, "button", "Undo");
    assert_eq!(sent(&live), [json!({ "text": "Wi-Fi at the studio: calm-guest!" })]);
}

#[test]
fn away_the_lists_only_show() {
    let mut live = stage(View::Lists).away().open();
    assert!(!has(&live, "task-field"));
    live.host.forget();
    live.press("task-k1");
    live.press("habit-h1");
    secondary(&mut live, "task-k1");
    assert!(sent(&live).is_empty() && !live.shows("Delete"));
}

#[test]
fn a_screen_reader_can_use_lists() {
    reads_well(View::Lists);
}
