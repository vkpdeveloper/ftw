//! What each step of `do_steps` answers with, and how calls are timed.

use serde_json::json;

use super::direct::results;
use super::{chat, setup};

#[tokio::test]
async fn read_screen_as_a_step_gives_just_the_words_unless_told_not_to() {
    let s = setup();
    let read = async |text_only: serde_json::Value| {
        let mut step = json!({"tool": "read_screen"});
        if !text_only.is_null() {
            step["text_only"] = text_only;
        }
        s.call("do_steps", json!({"steps": [{"tool": "press_key", "key": "tab"}, step]})).await
    };
    let words = [
        "1. Pressed tab.",
        "2. The screen says:",
        "App: WhatsApp (com.whatsapp) · keyboard open · words only",
        "Mom",
        "See you at 3",
        "Send",
    ];
    assert_eq!(read(json!(null)).await.lines(), words);
    let full = read(json!(false)).await;
    full.has("2. The screen now:");
    full.has("[5] ImageButton desc=\"Send\"");
}

#[tokio::test]
async fn each_step_is_answered_from_its_own_screen() {
    let s = setup();
    s.phone().installed(&[("com.google.android.apps.maps", "Maps"), ("com.android.chrome", "Chrome")]);
    s.phone().on("agent.batch", |params, p| {
        let steps = params["steps"].as_array().unwrap();
        let url = steps.last().unwrap()["url"].as_str().unwrap_or_default();
        if url.contains("/maps/dir/") {
            let route = vec![
                chat()[0].clone(),
                json!({"i": 1, "cls": "TextView", "text": "22 min", "b": [0, 1800, 300, 1900], "parent": 0}),
                json!({"i": 2, "cls": "TextView", "text": "14 km", "b": [300, 1800, 600, 1900], "parent": 0}),
            ];
            p.show("com.google.android.apps.maps", "Maps", route);
        } else if url.contains("google.com/search") {
            p.show("com.android.chrome", "Chrome", results("tallest building in Japan"));
        }
        Ok(json!({"steps": vec![json!({"done": true, "how": "intent"}); steps.len()], "screen": p.screen()}))
    });
    let steps = json!([
        {"tool": "directions", "to": "Airport"},
        {"tool": "web_search", "query": "tallest building in Japan", "app": "Chrome"},
        {"tool": "set_clipboard", "text": "Tokyo Skytree"},
        {"tool": "phone_status"},
    ]);
    let done = s.call("do_steps", json!({"steps": steps})).await;
    let lines = done.lines();
    assert_eq!(lines[0], "1. Opened driving directions to \"Airport\" in Maps (com.google.android.apps.maps). Maps shows: 22 min · 14 km.");
    let found = "2. Searched Google for \"tallest building in Japan\" in Chrome (com.android.chrome); the results have loaded. They say: Tokyo Skytree, 634 m · Result 1 · Result 2";
    assert!(lines[1].starts_with(found), "{}", lines[1]);
    assert_eq!(lines[2], "3. Put \"Tokyo Skytree\" on the phone’s clipboard.");
    done.has("4. Phone status:\nPhone: Pixel 9, connected.");
    done.has("App: Chrome");
    assert_eq!(s.phone().sent, [("clip.set", json!({"text": "Tokyo Skytree"}))]);
    // Each step with a check ends its batch.
    assert_eq!(s.phone().count("agent.batch"), 2);
}

#[tokio::test]
async fn calls_are_timed_by_tool_and_kept_from_agents() {
    let s = setup();
    assert_eq!(s.deps.times().text(), "");
    s.phone()
        .on("agent.act", |_, p| Ok(json!({"done": true, "screen": p.screen(), "ms": {"act": 12, "settle": 300, "read": 40, "nodes": 6}})));
    s.read().await;
    s.call("tap", json!({"element": 5})).await.lacks("300");
    s.call("do_steps", json!({"steps": [{"tool": "press_key", "key": "tab"}]})).await;
    let text = s.deps.times().text();
    let line = |tool: &str| text.lines().find(|line| line.starts_with(tool)).unwrap_or_else(|| panic!("no {tool} in {text}")).to_owned();
    assert!(text.starts_with("Phone agents, median/p95 ms\n"));
    assert!(line("read_screen (1): round trip ").split(' ').count() == 5);
    let tap = line("tap (1): round trip ");
    assert!(tap.contains(", act 12/12, settle 300/300, read 40/40, link ") && tap.ends_with("; 6 elements"), "{tap}");
    let steps = line("do_steps (1): ");
    assert!(steps.contains("settle 600/600") && steps.ends_with("; 6 elements, 1 steps"), "{steps}");
}
