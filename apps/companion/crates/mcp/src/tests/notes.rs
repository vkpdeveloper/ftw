//! Notes: shared to the notes app, saved there, and called saved only when that showed.

use std::collections::VecDeque;

use serde_json::{Value, json};

use super::{Setup, assert_asked, assert_has, chat, landed, setup};

const NOTION: &str = "notion.id";

fn with_notion() -> Setup {
    let s = setup();
    s.phone().installed(&[(NOTION, "Notion")]);
    s
}

/// A note screen: the note's field, and its other elements from [2] on.
fn editor(text: &str, more: Vec<Value>) -> Vec<Value> {
    let mut nodes = vec![
        json!({"i": 0, "cls": "View", "b": [0, 0, 1080, 2400], "click": true}),
        json!({"i": 1, "cls": "EditText", "text": text, "b": [0, 200, 1080, 300], "edit": true, "click": true, "parent": 0}),
    ];
    nodes.extend(more);
    nodes
}

fn done(i: i64) -> Value {
    json!({"i": i, "cls": "Button", "text": "Done", "b": [900, 50, 1080, 150], "click": true, "parent": 0})
}

/// Shows these screens one read after another, the last for good. The share's answer takes the first.
fn show_in_turn(s: &Setup, screens: Vec<(&'static str, &'static str, Vec<Value>)>) {
    let turns = std::sync::Arc::new(std::sync::Mutex::new(VecDeque::from(screens)));
    let next = move |p: &mut super::FakePhone| {
        let mut turns = turns.lock().unwrap();
        let (pkg, app, nodes) = if turns.len() > 1 { turns.pop_front().unwrap() } else { turns[0].clone() };
        p.show(pkg, app, nodes);
        p.screen()
    };
    let on_act = next.clone();
    s.phone().on("agent.act", move |params, p| {
        Ok(if params["action"] == "intent" {
            json!({"done": true, "how": "intent", "to": {"pkg": NOTION, "app": "Notion"}, "screen": on_act(p)})
        } else {
            json!({"done": true, "how": "node"})
        })
    });
    s.phone().on("agent.screen", move |_, p| Ok(next(p)));
}

fn taps(s: &Setup) -> Vec<Value> {
    s.phone().each("agent.act", "i").into_iter().filter(|i| !i.is_null()).collect()
}

#[tokio::test]
async fn the_phones_notes_app_is_picked_and_named() {
    let s = setup();
    s.phone().installed(&[(NOTION, "Notion"), ("com.whatsapp", "WhatsApp")]);
    // The share brings Notion to the front; by the next read it has closed its note screen.
    s.phone().on("agent.act", |_, p| {
        let mut reply = landed(NOTION, "Notion", p);
        reply["screen"]["pkg"] = NOTION.into();
        Ok(reply)
    });
    s.call("create_note", json!({"text": "847 × 293 = 248171", "title": "Findings"})).await.first(
        "Wrote the note in Notion (notion.id) and Notion closed its note screen by itself, which most apps do once the note is kept.",
    );
    let shared =
        json!({"action": "intent", "kind": "share", "pkg": NOTION, "text": "847 × 293 = 248171", "subject": "Findings", "settle": true});
    assert_asked(&s.phone().last("agent.act"), shared);
    s.call("create_note", json!({"text": "x", "app": "com.whatsapp"})).await;
    assert_has(&s.phone().last("agent.act"), json!({"pkg": "com.whatsapp"}));

    let s = setup();
    s.phone().installed(&[("com.whatsapp", "WhatsApp")]);
    s.call("create_note", json!({"text": "x"})).await.starts("No notes app is on the phone.");
}

#[tokio::test]
async fn it_waits_for_the_app_taps_done_and_sees_it_close() {
    let s = with_notion();
    let loading = || editor("", vec![json!({"i": 2, "cls": "View", "desc": "Loading", "b": [0, 0, 1080, 2400], "parent": 0})]);
    let mut creating = loading();
    creating.push(json!({"i": 3, "cls": "TextView", "text": "Creating…", "b": [0, 300, 1080, 400], "parent": 0}));
    show_in_turn(
        &s,
        vec![
            (NOTION, "Notion", loading()),
            (NOTION, "Notion", loading()),
            (NOTION, "Notion", editor("Findings", vec![done(2)])),
            (NOTION, "Notion", creating),
            ("com.oneplus.calculator", "Calculator", chat()),
        ],
    );
    let said = s.call("create_note", json!({"text": "findings", "title": "Findings"})).await;
    said.first("Wrote the note in Notion (notion.id) and saved it: [2] Button \"Done\" was tapped and Notion closed its note screen.");
    said.has("App: Calculator");
    assert_eq!(taps(&s), [2]);
}

#[tokio::test]
async fn done_is_found_by_a_rows_words_and_the_apps_own_saved_sign_is_given() {
    let s = with_notion();
    // The row that takes the tap holds no words itself.
    let row = vec![
        json!({"i": 2, "cls": "View", "b": [880, 40, 1080, 160], "click": true, "parent": 0}),
        json!({"i": 3, "cls": "TextView", "text": "Done", "b": [900, 60, 1060, 140], "parent": 2}),
    ];
    let shade =
        || ("com.android.systemui", "System UI", vec![json!({"i": 0, "cls": "TextView", "text": "Notion", "b": [0, 100, 1080, 200]})]);
    let note = || (NOTION, "Notion", editor("Findings", row.clone()));
    show_in_turn(&s, vec![note(), note(), shade(), shade(), ("com.oneplus.calculator", "Calculator", chat())]);
    let now = s.deps.host.now();
    let added = json!({"key": "n1", "pkg": NOTION, "appName": "Notion", "title": "Added to Private", "text": "Findings", "time": now, "actions": []});
    s.phone().answer("notif.list", json!({"items": [added]}));
    s.call("create_note", json!({"text": "findings", "title": "Findings"})).await.first(
        "Wrote the note in Notion (notion.id) and saved it: [2] View \"Done\" was tapped and Notion closed its note screen, and Notion's notification says \"Added to Private: Findings\".",
    );
    assert_eq!(taps(&s), [2]);
}

#[tokio::test]
async fn a_save_that_never_showed_is_not_called_one() {
    // The notification shade over the note; a note screen that stays without Done; and one that never came up.
    for (screens, said) in [
        (
            vec![(NOTION, "Notion", editor("Findings", vec![])), ("com.android.systemui", "System UI", editor("Findings", vec![]))],
            "but System UI stayed over Notion's note screen for 10 s, so the save isn't confirmed. Read the screen once it's gone, or open Notion to check.",
        ),
        (
            vec![(NOTION, "Notion", chat())],
            "but found no Done or Save to tap within 10 s. If the app keeps notes as they are typed, it is saved; otherwise tap its save control.",
        ),
        (
            vec![("com.whatsapp", "WhatsApp", chat())],
            "but Notion's note screen never came to the front within 10 s (the phone shows WhatsApp), so the note may not have been made. Read the screen, or open Notion to check.",
        ),
    ] {
        let s = with_notion();
        show_in_turn(&s, screens);
        let note = s.call("create_note", json!({"text": "findings", "title": "Findings"})).await;
        note.first(&format!("Wrote the note in Notion (notion.id) {said}"));
        assert_eq!(taps(&s), [0; 0]);
    }
}

#[tokio::test]
async fn a_note_screen_that_stays_after_done_is_not_saved() {
    let s = with_notion();
    s.phone().show(NOTION, "Notion", editor("x", vec![done(2)]));
    s.phone().on("agent.act", |params, p| {
        // Done hides itself, with no busy label, and the editor stays.
        if params["action"] == "tap" {
            p.nodes.truncate(2);
        }
        Ok(landed(NOTION, "Notion", p))
    });
    s.call("create_note", json!({"text": "x"})).await.first(
        "Wrote the note in Notion (notion.id) and tapped [2] Button \"Done\", but Notion still shows its note screen after 10 s, so the save isn't confirmed. Read the screen to see whether it saved.",
    );
}

#[tokio::test]
async fn the_notes_own_words_are_no_sign_of_loading() {
    let s = with_notion();
    let saving = json!({"i": 2, "cls": "TextView", "text": "Saving", "b": [0, 300, 1080, 400], "parent": 0});
    s.phone().show(NOTION, "Notion", editor("Loading", vec![saving, done(3)]));
    s.phone().on("agent.act", |params, p| {
        if params["i"] == 3 {
            p.show("com.whatsapp", "WhatsApp", chat());
        }
        Ok(landed(NOTION, "Notion", p))
    });
    s.call("create_note", json!({"title": "Loading", "text": "Saving"}))
        .await
        .first("Wrote the note in Notion (notion.id) and saved it: [3] Button \"Done\" was tapped and Notion closed its note screen.");
}

#[tokio::test]
async fn landing_on_the_notes_app_counts_even_while_it_was_still_empty() {
    let s = with_notion();
    s.phone().on("agent.act", |_, p| {
        let mut reply = landed(NOTION, "Notion", p);
        reply["screen"]["pkg"] = NOTION.into();
        reply["screen"]["nodes"] = json!([]);
        Ok(reply)
    });
    s.call("create_note", json!({"text": "x"})).await.first(
        "Wrote the note in Notion (notion.id) and Notion closed its note screen by itself, which most apps do once the note is kept.",
    );
}

#[tokio::test]
async fn in_do_steps_the_note_is_saved_before_the_next_step() {
    let s = with_notion();
    // The note's own field reads Done too, and is never tapped.
    s.phone().show(NOTION, "Notion", editor("Done", vec![done(2)]));
    s.phone().on("agent.act", |params, p| {
        if params["i"] == 2 {
            p.show("com.oneplus.calculator", "Calculator", chat());
        }
        Ok(json!({"done": true}))
    });
    let steps = json!([{"tool": "create_note", "title": "Done", "text": "x"}, {"tool": "navigate", "action": "home"}]);
    let said = s.call("do_steps", json!({"steps": steps})).await;
    let expected = [
        "1. Wrote the note in Notion (notion.id) and saved it: [2] Button \"Done\" was tapped and Notion closed its note screen.",
        "2. Pressed home.",
    ];
    assert_eq!(said.lines()[..2], expected);
    let batches: Vec<_> = s.phone().each("agent.batch", "steps").iter().map(|steps| steps[0]["action"].clone()).collect();
    assert_eq!(batches, ["intent", "nav"]);
    assert_eq!(taps(&s), [2]);
}

#[tokio::test]
async fn in_do_steps_the_shares_own_screen_counts_not_an_earlier_read() {
    let steps = json!({"steps": [{"tool": "create_note", "text": "x"}]});
    let s = with_notion();
    s.phone().on("agent.batch", |_, p| {
        let mut screen = p.screen();
        screen["pkg"] = NOTION.into();
        Ok(json!({"steps": [{"done": true, "how": "intent"}], "screen": screen}))
    });
    s.call("do_steps", steps.clone()).await.first(
        "1. Wrote the note in Notion (notion.id) and Notion closed its note screen by itself, which most apps do once the note is kept.",
    );
    s.phone().show(NOTION, "Notion", chat());
    s.read().await;
    s.phone().show("com.whatsapp", "WhatsApp", chat());
    s.phone().reset("agent.batch");
    s.call("do_steps", steps).await.has("Notion's note screen never came to the front within 10 s (the phone shows WhatsApp)");
}
