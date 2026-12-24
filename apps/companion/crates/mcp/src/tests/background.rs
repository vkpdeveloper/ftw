//! Runs on a hidden display, while the person uses their own screen.

use serde_json::{Value, json};

use super::{Setup, agent, assert_has, refused, setup};

const GONE: &str = "This agent's background run has ended (Stop on the phone, Background runs turned off, or no call for 15 minutes), so nothing was done. Open the app again with open_app and background true, or work on the phone's screen.";

fn hidden() -> Setup {
    let s = setup();
    s.phone().acts = vec!["fresh", "hidden"];
    s.phone().on("agent.hidden", |params, _| {
        Ok(match params["op"].as_str().unwrap() {
            "open" => json!({"id": 7, "w": 1080, "h": 2400, "dpi": 420, "pkg": null}),
            "show" => json!({"moved": true, "pkg": "com.whatsapp", "label": "WhatsApp"}),
            "status" => json!({"open": true, "id": 7, "pkg": "com.whatsapp", "moved": false}),
            _ => json!({}),
        })
    });
    s
}

async fn in_background() -> Setup {
    let s = hidden();
    s.call("open_app", json!({"app": "WhatsApp", "background": true}))
        .await
        .starts("In the background, on a hidden display: Opened WhatsApp");
    s
}

#[tokio::test]
async fn an_app_opens_on_the_phones_screen_unless_the_agent_asks() {
    let s = hidden();
    s.call("open_app", json!({"app": "WhatsApp"})).await.lacks("hidden display");
    assert_eq!(s.phone().count("agent.hidden"), 0);
    assert_eq!(s.phone().last("agent.open")["test_display"], Value::Null);
}

#[tokio::test]
async fn every_later_call_of_this_agent_names_its_hidden_display() {
    let s = in_background().await;
    let on_it = json!({"test_display": 7, "hidden": true, "agent_key": "agent-1"});
    assert_has(&s.phone().last("agent.hidden"), json!({"op": "open", "agent_key": "agent-1", "agent": "Claude Code"}));
    assert_has(&s.phone().last("agent.open"), on_it.clone());
    s.call("screenshot", json!({})).await;
    assert_has(&s.phone().last("agent.screenshot"), on_it.clone());
    s.call("do_steps", json!({"steps": [{"tool": "tap", "text": "Mom"}]})).await;
    assert_has(&s.phone().last("agent.batch"), on_it.clone());
    // Opening another app keeps to the same run.
    s.call("open_app", json!({"app": "Gmail"})).await;
    assert_has(&s.phone().last("agent.open"), on_it);
    assert_eq!(s.phone().count("agent.hidden"), 1);

    s.call_as(&agent("agent-2", "Codex", None), "screenshot", json!({})).await;
    assert_eq!(s.phone().last("agent.screenshot")["test_display"], Value::Null);
}

#[tokio::test]
async fn background_false_ends_the_run_and_opens_on_the_persons_screen() {
    let s = in_background().await;
    s.call("open_app", json!({"app": "Gmail", "background": false})).await.lacks("hidden display");
    assert_eq!(s.phone().each("agent.hidden", "op"), ["open", "close"]);
    assert_eq!(s.phone().last("agent.open")["test_display"], Value::Null);
    assert_eq!(s.state().hidden, None);
}

#[tokio::test]
async fn a_run_that_cannot_start_leaves_nothing_behind() {
    let s = hidden();
    s.phone().refuse(
        "agent.hidden",
        "denied",
        "Background runs are off on the phone. The person can turn them on in CalmOS Settings > Labs > Background runs.",
    );
    let off = s.call("open_app", json!({"app": "WhatsApp", "background": true})).await;
    assert!(off.is_error);
    off.has("Settings > Labs > Background runs");
    assert_eq!((s.phone().count("agent.open"), s.state().hidden), (0, None));

    let s = hidden();
    s.phone().acts = vec!["fresh"];
    s.call("open_app", json!({"app": "WhatsApp", "background": true})).await.has("too old for background runs");
    assert_eq!(s.phone().count("agent.hidden"), 0);

    let s = hidden();
    s.phone().refuse(
        "agent.open",
        "busy",
        "WhatsApp is open on the person's screen now, so it isn't taken onto a hidden display while they use it.",
    );
    s.call("open_app", json!({"app": "WhatsApp", "background": true})).await.has("open on the person's screen now");
    assert_eq!(s.phone().last("agent.hidden")["op"], "close");
    assert_eq!(s.state().hidden, None);
}

#[tokio::test]
async fn show_moves_the_app_to_the_persons_screen_and_later_calls_follow() {
    let s = in_background().await;
    s.call("background", json!({"action": "show"})).await.starts("WhatsApp is on the person's screen now");
    assert_has(&s.phone().last("agent.hidden"), json!({"op": "show", "test_display": 7}));
    s.call("screenshot", json!({})).await;
    assert_eq!(s.phone().last("agent.screenshot")["test_display"], Value::Null);
}

#[tokio::test]
async fn status_and_end() {
    let s = hidden();
    s.call("background", json!({"action": "status"})).await.has("No background run of yours is open");
    s.call("open_app", json!({"app": "WhatsApp", "background": true})).await;
    s.call("background", json!({"action": "status"})).await.has("open on hidden display 7, with com.whatsapp on it");
    s.call("background", json!({"action": "end"})).await.starts("Ended your background run");
    assert_eq!(s.phone().last("agent.hidden")["op"], "close");
    assert_eq!(s.call("background", json!({"action": "end"})).await.text, "No background run to end.");
}

#[tokio::test]
async fn a_close_the_phone_refused_keeps_the_run_to_try_again() {
    let s = in_background().await;
    s.phone().refuse("agent.hidden", "failed", "Something went wrong on the phone");
    assert!(s.call("background", json!({"action": "end"})).await.is_error);
    assert_eq!(s.state().hidden, Some(7));
}

#[tokio::test]
async fn a_run_the_phone_ended_is_forgotten() {
    let s = in_background().await;
    s.phone().on("agent.screen", |params, p| if params["test_display"].is_null() { Ok(p.screen()) } else { refused("failed", GONE) });
    s.read().await.has("background run has ended");
    s.read().await.has("App: WhatsApp");
    assert_eq!(s.phone().last("agent.screen")["test_display"], Value::Null);
}

#[tokio::test]
async fn a_run_the_person_took_is_checked_before_reuse_and_a_new_one_made() {
    let s = in_background().await;
    s.phone().on("agent.hidden", |params, _| {
        Ok(if params["op"] == "status" { json!({"open": false, "moved": true}) } else { json!({"id": 8}) })
    });
    s.call("open_app", json!({"app": "Gmail", "background": true})).await;
    assert_eq!(s.phone().each("agent.hidden", "op"), ["open", "status", "open"]);
    assert_has(&s.phone().last("agent.open"), json!({"test_display": 8, "hidden": true}));
}

#[tokio::test]
async fn a_step_cannot_start_a_run_however_it_is_spelled() {
    let s = hidden();
    for key in ["background", "Background"] {
        let steps = json!([{"tool": "open_app", "app": "WhatsApp", key: true}]);
        s.call("do_steps", json!({"steps": steps})).await.has("start or end a background run with open_app on its own");
    }
}

#[tokio::test]
async fn a_black_picture_says_to_read_the_screen() {
    let s = hidden();
    s.phone().answer("agent.screenshot", json!({"mime": "image/jpeg", "data": "SlBFRw==", "w": 576, "h": 1280, "blank": true}));
    s.call("screenshot", json!({})).await.has("blocks screenshots");
}
