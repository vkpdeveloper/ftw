//! Timers: started by an intent, and called started only once the clock shows it.

use serde_json::{Value, json};

use super::{FakePhone, Setup, assert_asked, assert_has, chat, landed, setup};
use crate::words::{countdown_seconds, timer_fits};

const CLOCK: &str = "com.google.android.deskclock";

/// `agent.timers` with one countdown that has `left` seconds.
fn running(left: i64) -> Value {
    json!({"now": 1000, "access": true, "timers": [
        {"title": "Timer", "text": "5m", "when": 1000 + left * 1000, "chrono": true, "countdown": true, "ongoing": true, "buttons": ["Pause", "+1:00"]},
    ]})
}

fn with_clock(acts: Vec<&'static str>) -> Setup {
    let s = setup();
    s.phone().acts = acts;
    s.phone().intents_go_to(CLOCK, "Clock");
    s
}

/// The clock's screen: the time and one button.
fn clock_screen(time: &str, button: &str) -> Vec<Value> {
    vec![
        chat()[0].clone(),
        json!({"i": 1, "cls": "TextView", "text": time, "b": [100, 600, 980, 800], "parent": 0}),
        json!({"i": 2, "cls": "Button", "desc": button, "b": [400, 2000, 680, 2200], "click": true, "parent": 0}),
    ]
}

fn acts(p: &FakePhone) -> Vec<Value> {
    p.each("agent.act", "action")
}

#[tokio::test]
async fn one_intent_and_started_only_when_the_clock_shows_it_running() {
    let s = with_clock(vec!["timers"]);
    s.phone().answer("agent.timers", running(300));
    s.call("set_timer", json!({"minutes": 5}))
        .await
        .first("Started a 5 min timer with Clock (com.google.android.deskclock); checked: its notification shows it running, 5 min left.");
    assert_eq!(s.phone().types(), ["agent.act", "agent.timers"]);
    let asked = json!({"action": "intent", "kind": "timer", "seconds": 300, "show": true, "settle": true});
    assert_asked(&s.phone().last("agent.act"), asked);
    assert_has(&s.phone().last("agent.timers"), json!({"pkg": CLOCK}));
    s.call("set_timer", json!({"hours": 1, "minutes": 30, "seconds": 5, "label": "Tea", "show": false})).await;
    assert_has(&s.phone().last("agent.act"), json!({"kind": "timer", "seconds": 5405, "message": "Tea", "show": false}));
    s.call("set_timer", json!({})).await.starts("Give the timer a length");
    assert_eq!(s.call("set_timer", json!({"hours": 24, "minutes": 1})).await.text, "A timer can run at most 24 hours.");
}

#[tokio::test]
async fn a_checked_result_cues_the_pointer_only_on_a_phone_that_takes_cues() {
    let s = with_clock(vec!["timers"]);
    s.phone().answer("agent.timers", running(300));
    s.call("set_timer", json!({"minutes": 5})).await;
    s.call("set_clipboard", json!({"text": "hello"})).await;
    assert_eq!(s.phone().count("agent.cue"), 0);

    s.phone().acts.push("cue");
    s.new_connection();
    s.call("set_timer", json!({"minutes": 5})).await;
    assert_asked(&s.phone().last("agent.cue"), json!({"cue": "done"}));
    s.call("set_clipboard", json!({"text": "hello"})).await;
    assert_asked(&s.phone().last("agent.cue"), json!({"cue": "carry", "text": "hello"}));
    s.phone().refuse("agent.cue", "failed", "No pointer");
    assert!(!s.call("set_clipboard", json!({"text": "again"})).await.is_error);
}

#[tokio::test]
async fn without_a_sign_it_says_what_is_missing() {
    let nothing = json!({"now": 1000, "access": true, "timers": []});
    let paused = json!({"now": 1000, "access": true, "timers": [
        {"title": "Timer", "text": "Paused", "countdown": true, "ongoing": true, "buttons": ["Resume", "Reset"]},
    ]});
    for (acts, timers, why) in [
        (vec![], nothing, "CalmOS on the phone is too old to report timers, and the screen shows no Pause."),
        (vec!["timers"], paused, "its notification says it is paused"),
        (vec!["timers"], running(120), "the countdown in its notifications has a different time left, so it may be an older timer."),
        (
            vec!["timers"],
            json!({"now": 1000, "access": false, "off": true, "timers": []}),
            "the clock's notifications aren't shared with computers in CalmOS (Settings > Computers), and the screen shows no Pause",
        ),
    ] {
        let asks = acts.len();
        let s = with_clock(acts);
        s.phone().answer("agent.timers", timers);
        let said = s.call("set_timer", json!({"minutes": 5})).await;
        let start = "Asked Clock (com.google.android.deskclock) to start a 5 min timer, but it isn't confirmed running: ";
        said.starts(&format!("{start}{why}"));
        assert!(said.lines()[0].ends_with("Read the screen before saying it started."));
        assert_eq!(s.phone().count("agent.timers").min(1), asks);
    }
}

#[tokio::test]
async fn a_second_or_two_gone_since_the_intent_still_matches() {
    let s = with_clock(vec!["timers"]);
    s.phone().answer("agent.timers", running(297));
    let said = s.call("set_timer", json!({"minutes": 5})).await;
    assert!(said.lines()[0].ends_with("its notification shows it running, 4 min 57 s left."));
}

#[tokio::test]
async fn start_is_pressed_once_when_the_clock_only_opened_its_picker() {
    // Going by the screen, then by the new countdown beside an older timer's.
    for (acts_taken, how) in
        [(vec![], "it shows Pause with 5 min left."), (vec!["timers"], "its notification shows it running, 5 min left.")]
    {
        let s = with_clock(acts_taken);
        s.phone().show(CLOCK, "Clock", clock_screen("00h 05m 00s", "Start"));
        s.phone().answer("agent.timers", running(120));
        let by_notification = how.contains("notification");
        s.phone().on("agent.act", move |params, p| {
            if params["action"] == "intent" {
                return Ok(landed(CLOCK, "Clock", p));
            }
            if by_notification {
                p.answer("agent.timers", running(300));
            } else {
                p.nodes = clock_screen("00h 05m 00s", "Pause");
            }
            Ok(json!({"done": true, "screen": p.screen()}))
        });
        let line = format!("Started a 5 min timer with Clock (com.google.android.deskclock); checked: {how}");
        s.call("set_timer", json!({"minutes": 5})).await.first(&line);
        assert_eq!(acts(&s.phone()), ["intent", "tap"]);
    }
}

#[tokio::test]
async fn a_clock_that_started_its_own_wheels_is_reset_and_set() {
    // OnePlus Clock: the intent starts whatever its wheels held (15 min), not the 30 s asked.
    const ONEPLUS: &str = "com.oneplus.deskclock";
    fn counting(left: &str, button: &str) -> Vec<Value> {
        vec![
            chat()[0].clone(),
            json!({"i": 1, "cls": "TextView", "text": "Timer", "b": [0, 100, 400, 200], "parent": 0}),
            json!({"i": 2, "cls": "LinearLayout", "desc": left, "b": [100, 400, 1100, 900], "parent": 0}),
            json!({"i": 3, "cls": "TextView", "text": "Rings at 16:10", "b": [100, 950, 1100, 1050], "parent": 0}),
            json!({"i": 4, "cls": "ImageView", "desc": "Reset", "b": [100, 2000, 300, 2200], "click": true, "parent": 0}),
            json!({"i": 5, "cls": "ImageView", "desc": button, "b": [500, 2000, 700, 2200], "click": true, "parent": 0}),
        ]
    }
    fn picker(wheels: [i64; 3]) -> Vec<Value> {
        let wheel = |k: usize, max: i64| {
            let left = 105 + k * 389;
            json!({"i": k + 1, "cls": "COUINumberPicker", "text": format!("{:02}", wheels[k]), "rng": [-1, max, wheels[k]], "b": [left, 357, left + 284, 1155], "scroll": true, "pick": true, "parent": 0})
        };
        vec![
            chat()[0].clone(),
            wheel(0, 24),
            wheel(1, 60),
            wheel(2, 60),
            json!({"i": 4, "cls": "Button", "text": "Add", "b": [100, 1300, 300, 1400], "click": true, "parent": 0}),
            json!({"i": 5, "cls": "ImageView", "desc": "Start", "b": [500, 2000, 700, 2200], "click": true, "parent": 0}),
            json!({"i": 6, "cls": "TextView", "text": "00:02:00", "b": [100, 1500, 400, 1600], "click": true, "parent": 0}),
        ]
    }
    let s = setup();
    s.phone().show(ONEPLUS, "Clock", counting("15 min", "Pause"));
    let mut wheels = [0, 15, 0];
    s.phone().on("agent.act", move |params, p| {
        if params["action"] == "intent" {
            return Ok(landed(ONEPLUS, "Clock", p));
        }
        if params["action"] == "set" {
            let k = usize::try_from(params["i"].as_i64().unwrap() - 1).unwrap();
            wheels[k] = params["value"].as_str().unwrap().parse().unwrap();
            p.nodes = picker(wheels);
            return Ok(json!({"done": true, "value": params["value"], "screen": p.screen()}));
        }
        let pressed = p.nodes.iter().find(|node| node["i"] == params["i"]).unwrap()["desc"].clone();
        p.nodes = match pressed.as_str().unwrap() {
            "Pause" => counting("14 min 58 s", "Start"),
            "Reset" => picker(wheels),
            _ => counting(&format!("{} s", wheels[0] * 3600 + wheels[1] * 60 + wheels[2] - 1), "Pause"),
        };
        Ok(json!({"done": true, "screen": p.screen()}))
    });
    s.call("set_timer", json!({"seconds": 30})).await.first(
        "Started a 30 s timer with Clock (com.oneplus.deskclock); checked: it shows Pause with 29 s left (the clock first started 15 min from its own wheels, so that was reset and the wheels set).",
    );
    assert_eq!(acts(&s.phone()), ["intent", "tap", "tap", "set", "set", "tap"]);
    let set: Vec<_> = s.phone().each("agent.act", "value").into_iter().filter(|value| !value.is_null()).collect();
    assert_eq!(set, ["00", "30"]);
}

#[tokio::test]
async fn the_wrong_length_is_never_called_started() {
    let nothing = || json!({"now": 1000, "access": true, "timers": []});
    // Its notification may say 15 min too: the screen still decides.
    for (time, timers, counting) in [("15:00", nothing(), "15 min"), ("15:00", running(900), "15 min"), ("00:05", nothing(), "5 s")] {
        let s = with_clock(vec!["timers"]);
        s.phone().show(CLOCK, "Clock", clock_screen(time, "Pause"));
        s.phone().answer("agent.timers", timers);
        let said = s.call("set_timer", json!({"seconds": 30})).await;
        said.starts(&format!(
            "Asked Clock (com.google.android.deskclock) to start a 30 s timer, but the clock is counting down {counting}, not 30 s"
        ));
        assert!(said.lines()[0].ends_with("Read the screen and set the wheels with set_value before saying it started."));
    }
    // A Pause with no time left on screen is running, its length unchecked.
    let s = with_clock(vec!["timers"]);
    let mut nodes = clock_screen("", "Pause");
    nodes.remove(1);
    s.phone().show(CLOCK, "Clock", nodes);
    s.phone().answer("agent.timers", nothing());
    let said = s.call("set_timer", json!({"seconds": 30})).await;
    assert!(said.lines()[0].ends_with("it shows Pause, so it is running, but its time left isn't on screen to check the length."));
}

#[tokio::test]
async fn a_step_is_checked_on_its_batchs_screen() {
    let s = setup();
    s.phone().nodes.truncate(1);
    s.read().await;
    s.phone().on("agent.batch", |_, p| {
        p.show(CLOCK, "Clock", clock_screen("00h 05m 00s", "Start"));
        Ok(json!({"steps": [{"done": true, "how": "intent", "to": {"pkg": CLOCK, "app": "Clock"}}], "screen": p.screen()}))
    });
    s.phone().on("agent.act", |params, p| {
        assert_has(params, json!({"action": "tap", "i": 2}));
        p.nodes = clock_screen("00h 05m 00s", "Pause");
        Ok(json!({"done": true, "screen": p.screen()}))
    });
    s.call("do_steps", json!({"steps": [{"tool": "set_timer", "minutes": 5}]}))
        .await
        .first("1. Started a 5 min timer with Clock (com.google.android.deskclock); checked: it shows Pause with 5 min left.");
}

#[test]
fn a_clocks_time_left_is_read_and_nothing_else() {
    for (words, seconds) in [
        ("15 min", Some(900)),
        ("14 min 58 s", Some(898)),
        ("29 s", Some(29)),
        ("1 hr 5 min", Some(3900)),
        ("00h 05m 00s", Some(300)),
        ("00:14:58", Some(898)),
        ("4:59", Some(299)),
        ("Rings at 16:10", None),
        ("Timer", None),
        ("+1:00", None),
        ("5 apples", None),
    ] {
        assert_eq!(countdown_seconds(words), seconds, "{words}");
    }
    for (left, total, fits) in [(27, 30, true), (5, 30, false), (19, 30, false), (33, 30, true), (285, 300, true), (565, 600, false)] {
        assert_eq!(timer_fits(left, total), fits, "{left} of {total}");
    }
}
