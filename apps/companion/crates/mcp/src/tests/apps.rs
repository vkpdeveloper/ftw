//! Opening apps by name, afresh, and on old input.

use calm_types::protocol::Feature;
use serde_json::{Value, json};

use super::{assert_asked, assert_has, changed, chat, setup};

const CALCULATOR: &str = "com.oneplus.calculator";

/// A calculator that holds `sum`, with `clear` as its clear key.
fn calculator(sum: &str, clear: Value) -> Vec<Value> {
    let key = |k: usize| json!({"i": 10 + k, "cls": "Button", "text": k.to_string(), "b": [k * 100, 2300, k * 100 + 90, 2390], "click": true, "parent": 0});
    let mut nodes = vec![
        chat()[0].clone(),
        json!({"i": 1, "cls": "EditText", "text": sum, "b": [0, 300, 1080, 500], "edit": true, "click": true, "parent": 0}),
        changed(&json!({"i": 2, "cls": "Button", "b": [0, 1000, 270, 1200], "click": true, "parent": 0}), clear),
    ];
    nodes.extend((0..10).map(key));
    nodes
}

#[tokio::test]
async fn names_are_found_in_the_phones_app_list() {
    let s = setup();
    s.call("open_app", json!({"app": "settings"})).await.first("Opened Settings (com.android.settings).");
    assert_asked(&s.phone().last("agent.open"), json!({"pkg": "com.android.settings", "settle": true}));
    let several = s.call("open_app", json!({"app": "mai"})).await;
    assert!(several.is_error);
    several.has("Mail (com.example.mail), Mailbox (com.example.mailbox)");
    assert!(s.phone().count("apps.list") <= 2);

    s.phone().features.remove(&Feature::Apps);
    for (app, pkg) in [("org.example.app", "org.example.app"), ("Google Maps", "com.google.android.apps.maps")] {
        s.call("open_app", json!({"app": app})).await;
        assert_has(&s.phone().last("agent.open"), json!({"pkg": pkg}));
    }
    s.call("open_app", json!({"app": "Foo"})).await.has("Or call open_app with the app");
}

#[tokio::test]
async fn a_kind_of_app_opens_the_phones_own_and_says_so() {
    let s = setup();
    s.phone().installed(&[("com.notion.id", "Notion")]);
    let opened = s.call("open_app", json!({"app": "Notes"})).await;
    opened.first("No app is called \"Notes\"; opened Notion (com.notion.id), the phone's notes app.");
    assert_has(&s.phone().last("agent.open"), json!({"pkg": "com.notion.id"}));
}

#[tokio::test]
async fn an_app_that_opened_on_old_input_says_so() {
    let s = setup();
    s.phone().nodes[4]["text"] = "847×293".into();
    s.call("open_app", json!({"app": "WhatsApp", "fresh": true})).await.first(
        "Opened WhatsApp (com.whatsapp). CalmOS on this phone can't restart apps yet, so it may show what was left there. It opened on old input: [4] holds \"847×293\". type_text with element 4 replaces it.",
    );
    assert_has(&s.phone().last("agent.open"), json!({"pkg": "com.whatsapp", "fresh": true}));
    s.call("open_app", json!({"app": "WhatsApp"})).await.first(
        "Opened WhatsApp (com.whatsapp). It opened on old input: [4] holds \"847×293\". type_text with element 4 replaces it, or open_app again with fresh: true.",
    );
    s.phone().acts = vec!["fresh"];
    s.new_connection();
    s.call("open_app", json!({"app": "WhatsApp", "fresh": true})).await.first(
        "Opened WhatsApp (com.whatsapp) from its first screen. The app kept old input through the restart: [4] holds \"847×293\". type_text with element 4 replaces it.",
    );
    s.phone().nodes = chat();
    s.call("open_app", json!({"app": "WhatsApp", "fresh": true})).await.first("Opened WhatsApp (com.whatsapp) from its first screen.");
    assert_eq!(s.phone().count("agent.act"), 0);
}

#[tokio::test]
async fn a_fresh_calculator_that_kept_its_sum_is_cleared() {
    let s = setup();
    s.phone().acts = vec!["fresh"];
    s.phone().installed(&[(CALCULATOR, "Calculator")]);
    s.phone().show(CALCULATOR, "Calculator", calculator("847×293", json!({"desc": "Clear"})));
    s.phone().on("agent.act", |params, p| {
        assert_has(params, json!({"action": "tap", "i": 2}));
        p.nodes[1]["text"] = "".into();
        Ok(json!({"done": true, "screen": p.screen()}))
    });
    s.call("open_app", json!({"app": "Calculator", "fresh": true})).await.first(
        "Opened Calculator (com.oneplus.calculator) from its first screen. Its old sum survived the restart, so I pressed [2] Button \"Clear\". It is clear now.",
    );
    // Not fresh: the agent may want the old result.
    s.phone().nodes[1]["text"] = "847×293".into();
    s.call("open_app", json!({"app": "Calculator"})).await.has("It opened on old input: [1] holds \"847×293\"");
    assert_eq!(s.phone().count("agent.act"), 1);
}

#[tokio::test]
async fn clear_is_pressed_only_beside_a_keypad() {
    let s = setup();
    s.phone().acts = vec!["fresh"];
    s.phone().installed(&[("org.example.mycalc", "My Calc")]);
    let mut nodes = calculator("draft", json!({"text": "Clear"}));
    nodes.truncate(3);
    s.phone().show("org.example.mycalc", "My Calc", nodes);
    s.call("open_app", json!({"app": "My Calc", "fresh": true})).await.has("The app kept old input through the restart");
    assert_eq!(s.phone().count("agent.act"), 0);
}

#[tokio::test]
async fn a_fresh_calculator_in_do_steps_is_cleared_before_the_keys() {
    let s = setup();
    s.phone().acts = vec!["fresh"];
    s.phone().installed(&[(CALCULATOR, "Calculator")]);
    s.phone().on("agent.batch", |params, p| {
        if params["steps"][0]["action"] == "open" {
            p.show(CALCULATOR, "Calculator", calculator("847×293", json!({"text": "AC", "desc": "clear"})));
        }
        Ok(json!({"steps": [{"done": true}], "screen": p.screen()}))
    });
    s.phone().on("agent.act", |_, p| {
        p.nodes[1]["text"] = "".into();
        Ok(json!({"done": true}))
    });
    let steps = json!([{"tool": "open_app", "app": "Calculator", "fresh": true}, {"tool": "tap", "text": "8"}]);
    s.call("do_steps", json!({"steps": steps})).await.first(
        "1. Opened Calculator (com.oneplus.calculator) from its first screen. Its old sum survived the restart, so I pressed [2] Button \"AC\". It is clear now.",
    );
    let batches: Vec<_> = s.phone().each("agent.batch", "steps").iter().map(|steps| steps[0]["action"].clone()).collect();
    assert_eq!(batches, ["open", "tap"]);
}
