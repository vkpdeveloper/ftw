//! Pictures to hold against the Electron app: `CALMOS_SHOTS=<folder> cargo test -p calm-page-day --test day -- --ignored`.

use calm_types::View;
use calm_types::protocol::DeepState;
use serde_json::{Value, json};

use crate::stage;

const VIEWS: [(View, &str); 5] =
    [(View::Home, "home"), (View::Time, "time"), (View::Apps, "apps"), (View::Calls, "calls"), (View::Lists, "lists")];

#[test]
#[ignore = "writes pictures"]
fn pages() {
    for (view, name) in VIEWS {
        stage(view).png(&format!("{name}-dark-normal"));
        stage(view).narrow().png(&format!("{name}-dark-small"));
        stage(view).light().png(&format!("{name}-light-normal"));
        stage(view).light().narrow().png(&format!("{name}-light-small"));
    }
}

#[test]
#[ignore = "writes pictures"]
fn lists() {
    let click = |key: &str| json!({ "type": "click", "key": key });
    let menu = |key: &str| json!({ "type": "secondary-click", "key": key });
    let words = |text: &str| json!({ "type": "type", "text": text });
    let down = |by: i32| json!({ "type": "wheel", "x": 360, "y": 300, "dy": -by });
    let shots: [(&str, Vec<Value>); 10] = [
        ("lists-folds", vec![down(400), click("tasks-later-toggle"), click("tasks-done-toggle"), down(600)]),
        ("lists-ticked", vec![click("task-k1")]),
        ("lists-menu", vec![menu("task-k2")]),
        ("lists-spends", vec![click("list-kinds/Spending")]),
        ("lists-spend-form", vec![click("list-kinds/Spending"), down(2000), click("spend-new"), words("25x0")]),
        ("lists-habits", vec![click("list-kinds/Habits")]),
        ("lists-habit-form", vec![click("list-kinds/Habits"), down(600), click("habit-new"), words("Swim")]),
        ("lists-habit-sheet", vec![click("list-kinds/Habits"), click("habit-h1")]),
        ("lists-notes", vec![click("list-kinds/Notes")]),
        ("lists-note-sheet", vec![click("list-kinds/Notes"), click("note-2026-11-05-180000.md")]),
    ];
    for (name, steps) in shots {
        stage(View::Lists).png_after(name, &steps);
        stage(View::Lists).light().narrow().png_after(&format!("{name}-light-small"), &steps);
    }
    stage(View::Lists).liquid().png("lists-liquid");
}

#[test]
#[ignore = "writes pictures"]
fn states() {
    let deep = |snap: &mut calm_types::Snapshot| {
        let ends_at = snap.phones[0].last_seen.map(|now| now + 24 * 60_000);
        if let Some(phone) = &mut snap.phone {
            phone.deep = Some(DeepState { active: true, goal: Some("Write the report".into()), ends_at, started_at: None });
        }
    };
    stage(View::Home).no_phone().png("home-unpaired");
    stage(View::Home).away().png("home-away");
    stage(View::Home).away().light().narrow().png("home-away-light-small");
    stage(View::Home).snap(deep).png("home-deep");
    stage(View::Home).liquid().png("home-liquid");
    stage(View::Home).narrow().png_after(
        "home-send-small",
        &[
            json!({ "type": "wheel", "x": 150, "y": 400, "dy": -900 }),
            json!({ "type": "click", "key": "send-field" }),
            json!({ "type": "type", "text": "https://example.org/a/very/long/link/that/does/not/fit" }),
        ],
    );
    stage(View::Home).png_after(
        "home-reply",
        &[json!({ "type": "click", "key": "reply-com.whatsapp" }), json!({ "type": "type", "text": "On my way" })],
    );
    for (view, name) in VIEWS.into_iter().skip(1) {
        stage(view).away().png(&format!("{name}-away"));
    }
}
