//! Reading the screen, acting on it, and the agent's session on the phone.

use std::time::Duration;

use calm_mcp_dev::tool::Content;
use calm_types::bridge::AgentAppId;
use serde_json::{Value, json};

use super::{agent, assert_asked, assert_has, chat, old_phone, refused, setup};

#[tokio::test]
async fn read_screen_starts_the_session_once_then_reads() {
    let s = setup();
    s.read().await.has("[5] ImageButton desc=\"Send\" click");
    s.call("read_screen", json!({"all": true})).await.has("[0] FrameLayout");
    let phone = s.phone();
    let asked: Vec<_> = phone.asked.iter().map(|asked| (asked.t, asked.params.clone(), asked.timeout.as_secs())).collect();
    let expected = [
        ("agent.start", json!({"agent": "Claude Code"}), 75),
        ("agent.screen", json!({"agent": "Claude Code"}), 15),
        ("agent.screen", json!({"agent": "Claude Code", "all": true}), 15),
    ];
    assert_eq!(asked, expected);
}

#[tokio::test]
async fn the_start_names_the_coding_agent_so_the_phone_shows_its_mark() {
    for (app, start) in [
        (Some(AgentAppId::Codex), json!({"agent": "Codex", "app": "codex"})),
        (Some(AgentAppId::Other), json!({"agent": "Codex"})),
        (None, json!({"agent": "Codex"})),
    ] {
        let s = setup();
        s.call_as(&agent("a", "Codex", app), "read_screen", json!({})).await;
        assert_eq!(s.phone().last("agent.start"), start);
        assert_eq!(s.phone().last("agent.screen"), json!({"agent": "Codex"}));
    }
}

#[tokio::test]
async fn the_session_starts_again_after_a_minute_and_on_a_new_connection() {
    let s = setup();
    for (wait, reconnect, starts) in [(0, false, 1), (30_000, false, 1), (31_000, false, 2), (0, true, 3)] {
        s.phone().tick(wait);
        if reconnect {
            s.new_connection();
        }
        s.read().await;
        assert_eq!(s.phone().count("agent.start"), starts);
    }
}

#[tokio::test]
async fn a_session_the_phone_lost_is_started_once_more_and_never_in_a_loop() {
    let s = setup();
    s.read().await;
    s.phone().session_up = false;
    s.phone().forget();
    assert!(!s.read().await.is_error);
    let types = |s: &super::Setup| s.phone().asked.iter().map(|asked| asked.t).collect::<Vec<_>>();
    assert_eq!(types(&s), ["agent.screen", "agent.start", "agent.screen"]);

    s.phone().refuse("agent.screen", "failed", "No agent session");
    s.phone().forget();
    assert!(s.read().await.is_error);
    assert_eq!(types(&s), ["agent.screen", "agent.start", "agent.screen"]);
}

#[tokio::test]
async fn tapping_by_number_sends_the_snapshot_and_answers_with_the_settled_screen() {
    let s = setup();
    let early = s.call("tap", json!({"element": 5})).await;
    assert!(early.is_error);
    early.has("Call read_screen first");
    s.read().await;
    let tapped = s.call("tap", json!({"element": 5})).await;
    tapped.first("Tapped [5] ImageButton \"Send\".");
    tapped.has("App: WhatsApp (com.whatsapp)");
    assert_asked(&s.phone().last("agent.act"), json!({"action": "tap", "i": 5, "snap": 1, "settle": true}));
    assert_eq!(s.phone().asked.last().unwrap().timeout, Duration::from_secs(75));
    s.call("tap", json!({"element": 99})).await.has("There is no element [99]");

    s.phone().nodes = vec![
        json!({"i": 0, "cls": "LinearLayout", "b": [0, 0, 1080, 100], "click": true}),
        json!({"i": 1, "cls": "TextView", "text": "Wi-Fi", "b": [0, 0, 800, 100], "parent": 0}),
    ];
    s.read().await;
    s.call("tap", json!({"element": 0})).await.first("Tapped [0] LinearLayout \"Wi-Fi\".");
}

#[tokio::test]
async fn tapping_by_words_or_coordinates_with_one_target_only() {
    let s = setup();
    s.call("tap", json!({"text": "Send"})).await;
    assert_asked(&s.phone().last("agent.act"), json!({"action": "tap", "text": "Send", "settle": true}));
    s.call("tap", json!({"x": 100.4, "y": "200", "long": true, "settle": false})).await;
    assert_asked(&s.phone().last("agent.act"), json!({"action": "long_press", "x": 100, "y": 200, "settle": false}));
    s.read().await;
    for (args, said) in [
        (json!({"x": 1}), "Give both x and y, or use element instead."),
        (json!({"text": "a", "x": 1, "y": 2}), "Give one target: element, text, or x and y."),
        (json!({}), "Say what to tap"),
        (json!({"x": 5000, "y": 10}), "off the screen, which is 1080×2400"),
        (json!({"x": 10, "y": 10, "coords": "screenshot"}), "needs a screenshot first"),
    ] {
        s.call("tap", args).await.has(said);
    }
}

#[tokio::test]
async fn a_view_id_given_as_words_goes_as_an_id_when_nothing_shows_them() {
    let s = setup();
    s.read().await;
    s.call("tap", json!({"text": "entry"})).await;
    assert_has(&s.phone().last("agent.act"), json!({"view_id": "entry", "text": null}));
    s.call("tap", json!({"text": "Mom"})).await;
    assert_has(&s.phone().last("agent.act"), json!({"text": "Mom", "view_id": null}));
}

#[tokio::test]
async fn screenshot_coordinates_are_scaled_to_the_screen() {
    let s = setup();
    let shot = s.call("screenshot", json!({})).await;
    assert_eq!(shot.content[0], Content::Image { bytes: b"JPEG".to_vec(), mime: "image/jpeg".into() });
    shot.has("Screenshot, 576×1280 pixels, of the 1080×2400 screen.");
    shot.has("multiply by 1.875");
    assert_asked(&s.phone().last("agent.screenshot"), json!({"maxSize": 1024, "quality": 70}));
    s.call("tap", json!({"x": 288, "y": 640, "coords": "screenshot"})).await;
    assert_has(&s.phone().last("agent.act"), json!({"x": 540, "y": 1200}));
    s.call("swipe", json!({"x1": 288, "y1": 1000, "x2": 288, "y2": 200, "coords": "screenshot", "duration_ms": 500})).await;
    assert_has(&s.phone().last("agent.act"), json!({"action": "swipe", "x1": 540, "y1": 1875, "x2": 540, "y2": 375, "ms": 500}));
}

#[tokio::test]
async fn a_phone_that_takes_no_screenshots_says_why() {
    let s = setup();
    s.phone().on("agent.start", |_, p| {
        p.session_up = true;
        Ok(json!({"w": 720, "h": 1280, "sdk": 29, "screenshot": false}))
    });
    let shot = s.call("screenshot", json!({})).await;
    assert!(shot.is_error);
    shot.has("Android 11");
    assert_eq!(s.phone().types(), [""; 0]);
}

#[tokio::test]
async fn swiping_takes_a_direction_across_the_screen_or_an_element() {
    let s = setup();
    s.read().await;
    s.call("swipe", json!({"direction": "up"})).await.starts("Swiped up.");
    assert_has(&s.phone().last("agent.act"), json!({"action": "swipe", "x1": 540, "y1": 1680, "x2": 540, "y2": 720, "ms": 300}));
    s.call("swipe", json!({"direction": "right", "element": 2})).await;
    assert_has(&s.phone().last("agent.act"), json!({"x1": 324, "y1": 1150, "x2": 756, "y2": 1150}));
    for (args, said) in [
        (json!({}), "Give direction (up, down, left or right), or x1, y1, x2 and y2."),
        (json!({"element": 2}), "Give direction with element: up, down, left or right."),
    ] {
        assert_eq!(s.call("swipe", args).await.text, said);
    }
}

#[tokio::test]
async fn zooming_pinches_round_a_point_an_element_or_the_middle() {
    let s = setup();
    let old = s.call("swipe", json!({"zoom": "in"})).await;
    old.starts("Pinching needs a newer CalmOS on the phone");
    assert_eq!(s.phone().count("agent.act"), 0);
    s.phone().acts = vec!["pinch"];
    s.new_connection();
    s.call("swipe", json!({"zoom": "in", "x1": 300, "y1": 500})).await.has("Pinched to zoom in");
    assert_has(&s.phone().last("agent.act"), json!({"action": "pinch", "zoom": "in", "x": 300, "y": 500}));
    s.call("swipe", json!({"zoom": "out"})).await;
    assert_has(&s.phone().last("agent.act"), json!({"zoom": "out", "x": null}));
    s.read().await;
    let snap = s.phone().snap;
    s.call("swipe", json!({"zoom": "in", "element": 3})).await;
    assert_has(&s.phone().last("agent.act"), json!({"zoom": "in", "i": 3, "snap": snap, "x": null}));
}

#[tokio::test]
async fn typing_clearing_keys_and_navigation() {
    let s = setup();
    s.read().await;
    for (tool, args, asked, said) in [
        (
            "type_text",
            json!({"text": "On my way", "element": 4, "submit": true}),
            json!({"action": "type", "i": 4, "snap": 1, "text": "On my way", "replace": true, "submit": true, "settle": true}),
            "Typed \"On my way\" into [4] EditText \"Message\" and pressed Enter.",
        ),
        (
            "type_text",
            json!({"text": "!", "replace": false}),
            json!({"action": "type", "text": "!", "replace": false, "submit": false, "settle": true}),
            "Added \"!\"",
        ),
        ("type_text", json!({"text": ""}), json!({"action": "clear", "settle": true}), "Cleared"),
        ("press_key", json!({"key": "enter"}), json!({"action": "key", "key": "enter", "settle": true}), "Pressed enter."),
        (
            "navigate",
            json!({"action": "quick_settings"}),
            json!({"action": "nav", "nav": "quick_settings", "settle": true}),
            "Pressed quick settings.",
        ),
    ] {
        s.call(tool, args).await.starts(said);
        assert_asked(&s.phone().last("agent.act"), asked);
    }
    assert!(s.call("press_key", json!({"key": "paste"})).await.is_error);
}

#[tokio::test]
async fn typing_finds_its_field_by_words_and_old_numbers_by_theirs() {
    let s = setup();
    s.read().await;
    s.call("type_text", json!({"into": "Message", "text": "hi"})).await.starts("Typed \"hi\" into [4] EditText");
    assert_has(&s.phone().last("agent.act"), json!({"action": "type", "i": 4}));
    // [5] is gone; the one element with its words is [6] now.
    s.phone().nodes[5]["i"] = 6.into();
    s.read().await;
    s.call("tap", json!({"element": 5})).await.starts("Tapped [6] ImageButton \"Send\"");
    assert_has(&s.phone().last("agent.act"), json!({"action": "tap", "i": 6}));
    s.call("tap", json!({"element": 9})).await.starts("There is no element [9]");
}

#[tokio::test]
async fn an_old_number_is_found_again_only_by_exactly_its_words_on_one_element() {
    let mom = |i: i64, text: &str| json!({"i": i, "cls": "TextView", "text": text, "b": [100, 100 * i, 500, 100 * i + 80], "click": true, "parent": 0});
    let s = setup();
    let read = async |nodes: Vec<Value>| {
        s.phone().nodes = nodes;
        s.read().await;
    };
    for (now, tapped) in
        [(vec![mom(6, "Mom work")], None), (vec![mom(6, "Mom"), mom(7, "Mom")], None), (vec![mom(6, "Mom work"), mom(7, "mom ")], Some(7))]
    {
        read(chat()).await;
        read([vec![chat()[0].clone()], now].concat()).await;
        s.phone().forget();
        let said = s.call("tap", json!({"element": 1})).await;
        assert_eq!(s.phone().last("agent.act")["i"], json!(tapped));
        assert_eq!(said.text.starts_with("There is no element [1]"), tapped.is_none());
    }
    // In a later step the screen isn't known here: only a phone that checks the words itself gets them.
    let steps = json!({"steps": [{"tool": "back"}, {"tool": "tap", "element": 1}]});
    let moved = vec![chat()[0].clone(), mom(6, "Mom work")];
    read(chat()).await;
    read(moved.clone()).await;
    s.call("do_steps", steps.clone()).await.starts("Step 2 (tap): There is no element [1]");
    s.phone().acts = vec!["was"];
    s.new_connection();
    read(chat()).await;
    let snap = s.phone().snap;
    read(moved).await;
    s.call("do_steps", steps).await;
    assert_eq!(s.phone().last("agent.batch")["steps"][1], json!({"action": "tap", "i": 1, "snap": snap, "was": "Mom"}));
}

#[tokio::test]
async fn a_phone_that_checks_words_gets_an_elements_text_or_hint() {
    let s = setup();
    s.phone().acts = vec!["was"];
    s.read().await;
    for (element, was) in [(1, "Mom"), (4, "Message")] {
        s.call("tap", json!({"element": element})).await;
        assert_has(&s.phone().last("agent.act"), json!({"i": element, "was": was}));
    }
}

#[tokio::test]
async fn scrolling_says_when_nothing_changed() {
    let s = setup();
    s.read().await;
    s.call("scroll", json!({"direction": "down"})).await.has("Nothing changed");
    assert_asked(&s.phone().last("agent.act"), json!({"action": "scroll", "direction": "down", "amount": "page", "settle": true}));
    s.phone().nodes.push(json!({"i": 6, "cls": "TextView", "text": "Older", "b": [0, 400, 100, 500], "parent": 2}));
    s.call("scroll", json!({"direction": "up", "element": 3, "amount": "half"}))
        .await
        .first("Scrolled up in [3] TextView \"See you at 3\".");
    s.call("scroll", json!({"direction": "down", "text": "See you"})).await;
    assert_has(&s.phone().last("agent.act"), json!({"action": "scroll", "text": "See you"}));
}

#[tokio::test]
async fn an_action_that_lands_in_a_payment_app_shows_no_screen() {
    let s = setup();
    s.read().await;
    let blocked = json!({"done": true, "screen": null, "blocked": "Payment and banking apps are off-limits to agents"});
    s.phone().answer("agent.act", blocked);
    let tapped = s.call("tap", json!({"element": 5})).await;
    assert!(!tapped.is_error);
    tapped.has("Payment and banking apps are off-limits to agents. The screen now shows an app agents can't use.");
    assert_eq!(s.state().snap, None);
}

#[tokio::test]
async fn the_keyboard_opening_or_closing_says_the_numbers_changed() {
    let s = setup();
    s.read().await;
    let after = json!([
        chat()[0],
        {"i": 1, "cls": "EditText", "hint": "Message", "b": [0, 1500, 900, 1650], "edit": true, "click": true, "parent": 0},
        {"i": 2, "cls": "ImageButton", "desc": "Send", "b": [900, 1500, 1080, 1650], "click": true, "parent": 0},
    ]);
    let screen = json!({"pkg": "com.whatsapp", "app": "WhatsApp", "w": 1080, "h": 2400, "keyboard": false, "nodes": after, "snap": 9});
    s.phone().answer("agent.act", json!({"done": true, "screen": screen}));
    let tapped = s.call("tap", json!({"element": 5})).await;
    assert!(tapped.lines().contains(&"The keyboard closed, so element numbers changed: use the ones below."));
}

#[tokio::test]
async fn an_empty_screen_after_an_action_is_read_again() {
    let s = setup();
    let empty = json!({"pkg": "com.android.settings", "app": "Settings", "w": 1080, "h": 2400, "nodes": [], "snap": 99});
    s.phone().answer("agent.act", json!({"done": true, "screen": empty}));
    s.call("tap", json!({"x": 10, "y": 10})).await.has("6 elements");
    assert_eq!(s.phone().types(), ["agent.act", "agent.screen"]);
}

#[tokio::test]
async fn words_only_reads_give_no_numbers_so_the_next_action_sends_the_whole_screen() {
    let s = setup();
    let words = s.call("read_screen", json!({"text_only": true})).await;
    assert_eq!(words.lines(), ["App: WhatsApp (com.whatsapp) · keyboard open · words only", "Mom", "See you at 3", "Send"]);
    s.call("tap", json!({"element": 5})).await.has("[4] EditText");
}

#[tokio::test]
async fn find_lists_matches_with_their_numbers() {
    let s = setup();
    assert_eq!(s.call("find", json!({"text": "mom"})).await.text, "1 element matches \"mom\" in WhatsApp:\n[1] \"Mom\"");
    assert_eq!(s.state().snap, Some(1));
    s.call("find", json!({"text": "zebra"})).await.starts("Nothing on screen in WhatsApp matches \"zebra\".");
}

#[tokio::test]
async fn an_older_phone_gets_an_action_as_a_batch_of_one() {
    let s = old_phone();
    s.call("tap", json!({"x": 540, "y": 1200})).await.starts("Tapped 540,1200.\n\nApp: WhatsApp (com.whatsapp)");
    assert_asked(&s.phone().last("agent.batch"), json!({"steps": [{"action": "tap", "x": 540, "y": 1200}]}));
    for (tool, args, step) in [
        (
            "scroll",
            json!({"direction": "down", "settle": false}),
            json!({"action": "scroll", "direction": "down", "amount": "page", "settle": false}),
        ),
        ("type_text", json!({"text": "hi"}), json!({"action": "type", "text": "hi", "replace": true, "submit": false})),
    ] {
        s.call(tool, args).await;
        assert_eq!(s.phone().last("agent.batch")["steps"], json!([step]));
    }
    assert_eq!(s.phone().count("agent.act"), 0);
}

#[tokio::test]
async fn an_older_phones_failed_step_is_the_tools_error() {
    let s = old_phone();
    for (reply, tool, args, said, is_error) in [
        (
            json!({"steps": [{"error": "Tap a text field first, or say which one to type in", "code": "failed"}]}),
            "type_text",
            json!({"text": "hi"}),
            "Tap a text field first, or say which one to type in. Pass element: the text field's number from the latest screen.",
            true,
        ),
        (
            json!({"steps": [{"error": "Not allowed on the phone", "code": "denied"}], "screen": null}),
            "tap",
            json!({"text": "Send"}),
            "Not allowed on the phone. The person said no",
            true,
        ),
        (
            json!({"steps": [{"done": true}], "screen": null, "blocked": "Payment and banking apps are off-limits to agents"}),
            "tap",
            json!({"text": "Send"}),
            "The screen now shows an app agents can't use.",
            false,
        ),
    ] {
        s.phone().answer("agent.batch", reply);
        let output = s.call(tool, args).await;
        output.has(said);
        assert_eq!(output.is_error, is_error);
    }
}

#[tokio::test]
async fn a_phone_too_old_for_batches_gets_the_plain_action() {
    let s = old_phone();
    s.phone().on("agent.batch", |_, _| refused("unsupported", "This phone does not know agent.batch"));
    assert!(!s.call("navigate", json!({"action": "home"})).await.is_error);
    assert_eq!(s.phone().types(), ["agent.batch", "agent.act"]);
    assert_asked(&s.phone().last("agent.act"), json!({"action": "nav", "nav": "home", "settle": true}));
}
