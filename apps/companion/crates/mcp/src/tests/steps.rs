//! `do_steps`: planned as each tool plans, sent in batches, and stopped at the first failure.

use serde_json::{Value, json};

use super::{Setup, assert_asked, assert_has, old_phone, setup};

async fn steps(s: &Setup, steps: Value) -> super::Said {
    s.call("do_steps", json!({"steps": steps})).await
}

fn many(count: usize) -> Value {
    vec![json!({"tool": "press_key", "key": "tab"}); count].into()
}

fn batch_sizes(s: &Setup) -> Vec<usize> {
    s.phone().each("agent.batch", "steps").iter().map(|steps| steps.as_array().unwrap().len()).collect()
}

fn texting() -> Value {
    json!([
        {"tool": "open_app", "app": "whatsapp"},
        {"tool": "tap", "text": "Mom"},
        {"tool": "type_text", "text": "On my way", "element": 4},
        {"tool": "tap", "element": 5},
    ])
}

#[tokio::test]
async fn several_steps_go_as_one_request() {
    let s = setup();
    s.read().await;
    s.phone().forget();
    let mut flow = texting();
    let more =
        [json!({"tool": "wait", "ms": 2000, "until_text": "Delivered"}), json!({"tool": "navigate", "action": "back", "settle": false})];
    flow.as_array_mut().unwrap().extend(more);
    let done = steps(&s, flow).await;
    assert!(!done.is_error);
    assert_eq!(s.phone().types(), ["apps.list", "agent.batch"]);
    assert_eq!(s.phone().asked.last().unwrap().timeout.as_secs(), 240);
    let asked = json!({
        // The read every step was planned on, kept on the phone in case the steps go in several batches.
        "keep": [1],
        "steps": [
            {"action": "open", "pkg": "com.whatsapp"},
            {"action": "tap", "text": "Mom"},
            {"action": "type", "i": 4, "snap": 1, "text": "On my way", "replace": true, "submit": false},
            {"action": "tap", "i": 5, "snap": 1},
            {"action": "wait", "ms": 2000, "until": "Delivered"},
            {"action": "nav", "nav": "back", "settle": false},
        ],
    });
    assert_asked(&s.phone().last("agent.batch"), asked);
    let expected = [
        "1. Opened WhatsApp (com.whatsapp).",
        "2. Tapped the element matching \"Mom\".",
        "3. Typed \"On my way\" into [4] EditText \"Message\".",
        "4. Tapped [5] ImageButton \"Send\".",
        "5. \"Delivered\" showed.",
        "6. Pressed back.",
    ];
    assert_eq!(done.lines()[..6], expected);
    done.has("Nothing on screen changed.");
}

#[tokio::test]
async fn the_step_the_phone_stops_at_ends_the_call_with_what_to_do() {
    let s = setup();
    s.read().await;
    s.phone().on("agent.batch", |_, p| {
        let stopped =
            json!({"error": "This step is for the person to do on the phone. Paying and buying stay with them.", "code": "denied"});
        Ok(json!({"steps": [{"done": true, "how": "app"}, stopped], "screen": p.screen()}))
    });
    let stopped = steps(&s, texting()).await;
    assert!(stopped.is_error);
    stopped.has("1. Opened WhatsApp (com.whatsapp).");
    stopped.has("2. Stopped: This step is for the person to do on the phone. Paying and buying stay with them. It wasn't done");
    stopped.has("Steps 3 to 4 were not run.");
    assert_eq!(s.state().snap, Some(2));

    s.phone().answer("agent.batch", json!({"steps": [{"error": "No element matches \"Nope\"", "code": "failed"}]}));
    let two = json!([{"tool": "tap", "text": "Nope"}, {"tool": "back"}]);
    steps(&s, two).await.has("Step 2 was not run.");
}

#[tokio::test]
async fn a_bad_step_never_reaches_the_phone() {
    let s = setup();
    s.read().await;
    s.phone().forget();
    for (list, said) in [
        (
            json!([{"tool": "tap", "element": 5}, {"tool": "send_text", "to": "1"}]),
            "\"steps\" item 2: \"tool\" should be one of \"tap\", \"type_text\", \"scroll\", \"swipe\",",
        ),
        (
            json!([{"tool": "scroll", "direction": "sideways"}]),
            "Step 1 (scroll): \"direction\" should be one of \"down\", \"up\", \"left\", \"right\".",
        ),
        (json!([{"tool": "tap", "element": 99}]), "Step 1 (tap): There is no element [99]"),
        (json!([{"tool": "tap", "element": 1, "device": "x"}]), "Step 1: device goes on do_steps itself, not on a step."),
        (json!([]), "\"steps\" should hold at least 1."),
        (many(21), "\"steps\" should hold at most 20."),
        (json!(["tap"]), "\"steps\" item 1: Arguments must be an object."),
    ] {
        steps(&s, list).await.starts(said);
    }
    assert!(s.phone().asked.is_empty());
}

#[tokio::test]
async fn steps_sent_as_text_are_read_too() {
    let s = setup();
    steps(&s, json!("[{\"tool\": \"press_key\", \"key\": \"tab\"}]")).await;
    assert_eq!(s.phone().last("agent.batch")["steps"], json!([{"action": "key", "key": "tab"}]));
}

#[tokio::test]
async fn an_older_phone_takes_ten_at_a_time_or_one_by_one() {
    let s = old_phone();
    let done = steps(&s, many(20)).await;
    assert!(!done.is_error);
    assert_eq!(batch_sizes(&s), [10, 10]);
    assert_eq!(done.lines()[19], "20. Pressed tab.");
    s.phone().refuse("agent.batch", "unsupported", "Not on this phone");
    steps(&s, many(1)).await.starts("CalmOS on this phone can't run several steps in one call yet.");
}

#[tokio::test]
async fn swipes_values_and_direct_tools_are_steps_too() {
    let s = setup();
    s.phone().on("agent.batch", |params, p| {
        let chrome = json!({"done": true, "how": "intent", "to": {"pkg": "com.android.chrome", "app": "Chrome"}});
        let results: Vec<_> =
            (0..params["steps"].as_array().unwrap().len()).map(|k| if k == 1 { chrome.clone() } else { json!({"done": true}) }).collect();
        Ok(json!({"steps": results, "screen": p.screen()}))
    });
    s.read().await;
    let flow = json!([
        {"tool": "swipe", "x1": 540, "y1": 1800, "x2": 540, "y2": 600},
        {"tool": "open_link", "url": "https://example.com", "new_tab": true},
        {"tool": "set_value", "element": 3, "value": "7"},
        {"tool": "set_timer", "minutes": 5, "show": false},
    ]);
    let done = steps(&s, flow).await;
    let asked = json!([
        {"action": "swipe", "x1": 540, "y1": 1800, "x2": 540, "y2": 600, "ms": 300},
        {"action": "intent", "kind": "view", "url": "https://example.com/", "new_tab": true},
        {"action": "set", "i": 3, "snap": 1, "value": "7"},
        {"action": "intent", "kind": "timer", "seconds": 300, "show": false},
    ]);
    assert_eq!(s.phone().last("agent.batch")["steps"], asked);
    let expected = [
        "1. Swiped from 540,1800 to 540,600.",
        "2. Opened https://example.com/ in a new tab in Chrome (com.android.chrome).",
        "3. Set [3] TextView \"See you at 3\" to \"7\".",
        "4. Asked the phone to start a 5 min timer, but it isn't confirmed running: CalmOS on the phone is too old to report timers, and the screen shows no Pause. Read the screen before saying it started.",
    ];
    assert_eq!(done.lines()[..4], expected);
}

#[tokio::test]
async fn typing_by_words_taps_the_field_first_unless_the_phone_finds_it() {
    let s = setup();
    s.read().await;
    let typing = json!({"tool": "type_text", "into": "Search", "text": "x", "submit": true});
    let flow = json!([{"tool": "tap", "text": "Mom"}, typing, {"tool": "long_press", "text": "Mom"}, {"tool": "back"}]);
    let done = steps(&s, flow).await;
    let asked = json!([
        {"action": "tap", "text": "Mom"},
        {"action": "tap", "text": "Search"},
        {"action": "type", "text": "x", "replace": true, "submit": true},
        {"action": "long_press", "text": "Mom"},
        {"action": "nav", "nav": "back"},
    ]);
    assert_eq!(s.phone().last("agent.batch")["steps"], asked);
    done.has("2. Typed \"x\" into the field matching \"Search\" and pressed Enter.");
    done.has("4. Pressed back.");

    s.phone().acts = vec!["into", "was", "fresh"];
    s.new_connection();
    steps(&s, json!([{"tool": "open_app", "app": "Settings", "fresh": true}, typing])).await;
    let asked = json!([
        {"action": "open", "pkg": "com.android.settings", "fresh": true},
        {"action": "type", "into": "Search", "text": "x", "replace": true, "submit": true},
    ]);
    assert_eq!(s.phone().last("agent.batch")["steps"], asked);
}

#[tokio::test]
async fn added_taps_split_the_steps_into_batches_the_phone_takes() {
    let s = setup();
    s.read().await;
    // 12 of 20 type into a field by its words: the first is on screen, the other 11 get a tap first.
    let flow: Value = (0..20)
        .map(|k| {
            if k % 5 < 3 {
                json!({"tool": "type_text", "into": "Message", "text": format!("t{k}")})
            } else {
                json!({"tool": "tap", "text": "Mom"})
            }
        })
        .collect();
    let done = steps(&s, flow.clone()).await;
    assert!(!done.is_error);
    let sizes = batch_sizes(&s);
    assert_eq!((sizes.len(), sizes.iter().sum::<usize>()), (2, 31));
    assert!(sizes.iter().all(|size| *size <= 20));
    assert_eq!(done.lines()[2], "3. Typed \"t2\" into the field matching \"Message\".");
    assert_eq!(done.lines()[19], "20. Tapped the element matching \"Mom\".");

    s.phone().forget();
    s.phone().answer("agent.batch", json!({"steps": [{"done": true}, {"error": "No element matches \"Message\"", "code": "failed"}]}));
    let stopped = steps(&s, flow).await;
    assert!(stopped.is_error);
    assert_eq!(s.phone().count("agent.batch"), 1);
    stopped.has("Steps 3 to 20 were not run.");
}

#[tokio::test]
async fn the_phone_is_told_which_reads_later_steps_still_need() {
    let s = setup();
    s.phone().acts = vec!["fresh"];
    s.phone().installed(&[("com.oneplus.calculator", "Calculator")]);
    s.read().await;
    let mut flow = vec![json!({"tool": "open_app", "app": "Calculator", "fresh": true}); 5];
    flow.push(json!({"tool": "tap", "element": 1}));
    steps(&s, flow.into()).await;
    assert_eq!(s.phone().each("agent.batch", "keep"), vec![json!([1]); 6]);
}

#[tokio::test]
async fn an_element_goes_with_its_words_to_a_phone_that_checks_them() {
    let s = setup();
    s.phone().acts = vec!["was"];
    s.read().await;
    steps(&s, json!([{"tool": "tap", "element": 1}])).await;
    assert_has(&s.phone().last("agent.batch")["steps"][0], json!({"i": 1, "snap": 1, "was": "Mom"}));
}
