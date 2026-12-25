//! An address bar that doesn't take Enter: what was typed opens directly.

use std::sync::{Arc, Mutex};

use serde_json::{Value, json};

use super::{Setup, assert_has, chat, refused, setup};

const NO_ENTER: &str = "The field didn't take Enter";

/// Chrome with its address bar focused, holding `text`, and a link under it.
async fn chrome(s: &Setup, text: &str) {
    let nodes = json!([
        chat()[0],
        {"i": 1, "cls": "EditText", "text": text, "id": "com.android.chrome:id/url_bar", "b": [0, 100, 1080, 200], "edit": true, "click": true, "focus": true, "parent": 0},
        {"i": 2, "cls": "TextView", "text": "Results", "b": [0, 300, 1080, 400], "click": true, "parent": 0},
    ]);
    s.phone().show("com.android.chrome", "Chrome", nodes.as_array().unwrap().clone());
    s.read().await;
}

/// Types as the phone does and refuses Enter, for one action and in batches; the actions of each batch are kept.
fn refuse_enter(s: &Setup) -> Arc<Mutex<Vec<Vec<Value>>>> {
    fn typed(step: &Value, p: &mut super::FakePhone) -> bool {
        if step["action"] != "type" {
            return true;
        }
        let held = if step["replace"] == false { p.nodes[1]["text"].as_str().unwrap().to_owned() } else { String::new() };
        p.nodes[1]["text"] = format!("{held}{}", step["text"].as_str().unwrap()).into();
        step["submit"] != true
    }
    let batches = Arc::new(Mutex::new(Vec::new()));
    let kept = batches.clone();
    s.phone().on("agent.batch", move |params, p| {
        let steps = params["steps"].as_array().unwrap();
        kept.lock().unwrap().push(steps.iter().map(|step| step["action"].clone()).collect());
        let mut results = Vec::new();
        for step in steps {
            if !typed(step, p) {
                results.push(json!({"error": NO_ENTER, "code": "failed"}));
                break;
            }
            results.push(json!({"done": true}));
        }
        Ok(json!({"steps": results, "screen": p.screen()}))
    });
    s.phone().on("agent.act", |step, p| {
        if typed(step, p) { Ok(json!({"done": true, "how": "intent", "screen": p.screen()})) } else { refused("failed", NO_ENTER) }
    });
    batches
}

#[tokio::test]
async fn what_was_typed_opens_as_a_link_or_a_search() {
    let s = setup();
    refuse_enter(&s);
    for (typed, url) in [
        ("tallest building in Japan", "https://www.google.com/search?q=tallest%20building%20in%20Japan"),
        ("https://example.com?token=abc", "https://example.com?token=abc"),
        ("https://example.com#section", "https://example.com#section"),
        ("http://localhost:3000", "http://localhost:3000"),
        ("localhost:3000/app", "http://localhost:3000/app"),
        ("example.com?q=1", "https://example.com?q=1"),
        ("news.example.co.uk/a/b", "https://news.example.co.uk/a/b"),
        ("what is 2+2", "https://www.google.com/search?q=what%20is%202%2B2"),
    ] {
        chrome(&s, "google.com").await;
        let said = s.call("type_text", json!({"element": 1, "text": typed, "submit": true})).await;
        said.starts(&format!("The address bar didn't take Enter, so opened {url} directly."));
        assert_has(&s.phone().last("agent.act"), json!({"action": "intent", "kind": "view", "url": url, "pkg": "com.android.chrome"}));
    }
}

#[tokio::test]
async fn enter_that_left_the_words_in_a_focused_bar_did_nothing_either() {
    let s = setup();
    chrome(&s, "google.com").await;
    s.phone().on("agent.act", |params, p| {
        if params["action"] == "type" {
            p.nodes[1]["text"] = params["text"].clone();
        }
        Ok(json!({"done": true, "screen": p.screen()}))
    });
    let said = s.call("type_text", json!({"element": 1, "text": "example.com", "submit": true})).await;
    said.starts("The address bar didn't take Enter, so opened https://example.com directly.");
}

#[tokio::test]
async fn text_added_to_an_address_opens_the_whole_address() {
    let s = setup();
    refuse_enter(&s);
    let added = |text: &str| json!({"tool": "type_text", "element": 1, "text": text, "replace": false, "submit": true});
    chrome(&s, "example.com").await;
    let mut alone = added("/docs");
    alone.as_object_mut().unwrap().remove("tool");
    s.call("type_text", alone).await.starts("The address bar didn't take Enter, so opened https://example.com/docs directly.");
    chrome(&s, "example.com").await;
    let said = s.call("do_steps", json!({"steps": [added("/news")]})).await;
    said.starts("1. The address bar didn't take Enter, so opened https://example.com/news directly.");
}

#[tokio::test]
async fn in_do_steps_the_steps_after_it_still_run() {
    let s = setup();
    let batches = refuse_enter(&s);
    chrome(&s, "google.com").await;
    let typing = |text: &str| json!({"tool": "type_text", "element": 1, "text": text, "submit": true});
    let steps = json!([{"tool": "tap", "element": 1}, typing("tallest building in Japan"), {"tool": "tap", "text": "Results"}]);
    let done = s.call("do_steps", json!({"steps": steps})).await;
    assert!(!done.is_error);
    let expected = [
        "1. Tapped [1] EditText \"google.com\".",
        "2. The address bar didn't take Enter, so opened https://www.google.com/search?q=tallest%20building%20in%20Japan directly.",
        "3. Tapped the element matching \"Results\".",
    ];
    assert_eq!(done.lines()[..3], expected);
    assert_eq!(*batches.lock().unwrap(), [vec!["tap", "type", "tap"], vec!["tap"]]);
    // As the last step, its answer ends with the page it opened.
    chrome(&s, "google.com").await;
    let last = s.call("do_steps", json!({"steps": [typing("example.com")]})).await;
    assert!(!last.is_error);
    last.starts("1. The address bar didn't take Enter, so opened https://example.com directly.\n\n");
}
