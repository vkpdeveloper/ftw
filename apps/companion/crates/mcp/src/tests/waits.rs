//! Waiting: for time, for words on screen, for apps, and for the person.

use calm_types::protocol::Feature;
use serde_json::{Value, json};

use super::{Setup, assert_asked, assert_has, chat, setup};

/// Shows "Delivered" from the `from`th read on.
fn delivered_from(s: &Setup, from: usize) {
    let mut reads = 0;
    s.phone().on("agent.screen", move |_, p| {
        reads += 1;
        p.nodes = chat();
        if reads >= from {
            p.nodes.push(json!({"i": 9, "cls": "TextView", "text": "Delivered", "b": [0, 0, 10, 10], "parent": 0}));
        }
        Ok(p.screen())
    });
}

fn that_waits() -> Setup {
    let s = setup();
    s.phone().features.extend([Feature::AgentWait, Feature::AgentHandoff]);
    s
}

#[tokio::test]
async fn plain_waits_go_by_the_time_given_within_the_phones_ten_seconds() {
    let s = setup();
    for (args, said) in [
        (json!({}), "Waited 1000 ms."),
        (json!({"ms": 50}), "Waited 100 ms."),
        (json!({"seconds": 2}), "Waited 2000 ms."),
        (json!({"ms": 30_000}), "Waited 10000 ms."),
    ] {
        s.call("wait", args).await.first(said);
    }
}

#[tokio::test]
async fn waiting_for_words_reads_the_screen_ever_more_slowly() {
    let s = setup();
    for (from, ms, reads, said) in [
        // 400 ms, then 800 ms between reads.
        (3, 5000, 3, "\"delivered\" is on screen after 1200 ms."),
        (99, 1000, 3, "\"delivered\" did not show within 1000 ms."),
        // 0, 0.4, 1.2, 2.7, 4.2, 5.7, 7.2, 8.7 s, and a last one at 10 s.
        (99, 10_000, 9, "\"delivered\" did not show within 10000 ms."),
    ] {
        delivered_from(&s, from);
        s.phone().forget();
        s.call("wait", json!({"ms": ms, "until_text": "delivered"})).await.first(said);
        assert_eq!(s.phone().count("agent.screen"), reads);
    }
}

#[tokio::test]
async fn a_phone_that_can_wait_watches_its_own_screen() {
    let s = that_waits();
    delivered_from(&s, 1);
    s.phone().on("agent.wait", |_, p| {
        p.tick(700);
        Ok(json!({"met": true, "waited": 700, "what": "on screen"}))
    });
    s.call("wait", json!({"ms": 5000, "until_text": "delivered"})).await.first("\"delivered\" is on screen after 700 ms.");
    assert_has(&s.phone().last("agent.wait"), json!({"until": "text", "text": "delivered", "ms": 5000}));
    assert_eq!(s.phone().count("agent.screen"), 1);

    delivered_from(&s, 99);
    s.phone().on("agent.wait", |params, p| {
        p.tick(params["ms"].as_i64().unwrap());
        Ok(json!({"met": false}))
    });
    s.phone().forget();
    s.call("wait", json!({"ms": 1000, "until_text": "delivered"})).await.first("\"delivered\" did not show within 1000 ms.");
    assert_eq!(s.phone().count("agent.screen"), 1);
}

#[tokio::test]
async fn a_phone_that_cannot_wait_for_words_is_read_instead() {
    let s = that_waits();
    s.phone().refuse("agent.wait", "unsupported", "Unknown wait");
    s.call("wait", json!({"ms": 1000, "until_text": "delivered"})).await.first("\"delivered\" did not show within 1000 ms.");
    assert_eq!(s.phone().count("agent.screen"), 3);
}

/// Answers every `agent.wait` with "not yet" once its time has passed.
fn never(s: &Setup) {
    s.phone().on("agent.wait", |params, p| {
        p.tick(params["ms"].as_i64().unwrap());
        Ok(json!({"met": false, "waited": params["ms"]}))
    });
}

#[tokio::test]
async fn wait_for_goes_in_turns_on_the_phone_and_ends_with_what_happened() {
    let s = that_waits();
    let mut turns = 0;
    s.phone().on("agent.wait", move |params, p| {
        turns += 1;
        p.tick(params["ms"].as_i64().unwrap());
        Ok(json!({"met": turns == 2, "what": "installed Spotify (com.spotify.music)"}))
    });
    let said = s.call("wait_for", json!({"until": "person"})).await;
    assert_eq!(said.text, "Done: installed Spotify (com.spotify.music), after 50 s. Go on with the task.");
    assert_asked(&s.phone().last("agent.wait"), json!({"until": "person", "ms": 25_000}));
    assert_eq!(s.phone().asked.last().unwrap().timeout.as_secs(), 35);
}

#[tokio::test]
async fn the_same_wait_carries_on_over_calls_until_its_timeout() {
    let s = that_waits();
    never(&s);
    let spotify = json!({"until": "installed", "app": "Spotify"});
    assert_eq!(
        s.call("wait_for", spotify.clone()).await.text,
        "Still waiting for Spotify to be installed (50 s so far). Call wait_for again with the same arguments."
    );
    assert_has(&s.phone().last("agent.wait"), json!({"until": "installed", "name": "Spotify"}));
    s.call("wait_for", spotify).await.has("(1 min 40 s so far)");
    assert_eq!(
        s.call("wait_for", json!({"until": "installed", "app": "Spotify", "timeout_s": 120})).await.text,
        "Still not done after 2 min. Ask the person whether they're on it, then call wait_for again if they are."
    );
    assert_eq!(s.state().waiting, None);
}

#[tokio::test]
async fn how_a_wait_ends_says_what_to_do_next() {
    let s = that_waits();
    for (args, reply, said) in [
        (
            json!({"until": "open", "app": "com.spotify.music"}),
            json!({"met": true, "what": "Spotify (com.spotify.music) is open"}),
            "Done: Spotify (com.spotify.music) is open, after 0 s. Go on with the task.",
        ),
        (
            json!({"until": "person"}),
            json!({"met": true, "what": "Nothing was handed to the person"}),
            "Nothing is waiting on the person. Read the screen and go on.",
        ),
        (
            json!({"until": "person"}),
            json!({"met": true, "why": "done", "what": "the person tapped Done"}),
            "Done: the person tapped Done, after 0 s. Go on with the task.",
        ),
        (
            json!({"until": "person"}),
            json!({"met": true, "why": "cancelled", "what": "the person tapped Cancel"}),
            "The person cancelled the step after 0 s. Ask them how they want to go on; don't do it another way.",
        ),
        (
            json!({"until": "person"}),
            json!({"met": true, "why": "changed", "what": "the field it was on is gone, so the screen moved on"}),
            "The screen moved on after 0 s: the field it was on is gone, so the screen moved on. Read the screen to check the step is done, then go on.",
        ),
        (json!({"until": "text"}), Value::Null, "Say which text to wait for."),
    ] {
        s.phone().answer("agent.wait", reply);
        assert_eq!(s.call("wait_for", args).await.text, said);
    }
    assert_eq!(s.phone().each("agent.wait", "pkg")[0], "com.spotify.music");
}

#[tokio::test]
async fn a_step_is_handed_to_the_person_without_card_numbers() {
    let s = that_waits();
    s.phone().answer("agent.handoff", json!({"id": 3, "anchor": "field"}));
    assert_eq!(
        s.call("hand_off", json!({"reason": "Type the code we just texted you"})).await.text,
        "The phone is showing the person: \"Type the code we just texted you\". Call wait_for with until \"person\"; it waits until the field on screen is gone, or for Done or Cancel. Leaving the app doesn't count."
    );
    assert_asked(&s.phone().last("agent.handoff"), json!({"reason": "Type the code we just texted you"}));
    s.phone().forget();
    assert!(s.call("hand_off", json!({"reason": "Type 4111 1111 1111 1111"})).await.is_error);
    assert_eq!(s.phone().count("agent.handoff"), 0);
}

#[tokio::test]
async fn a_phone_that_cannot_wait_or_hand_over_says_what_is_missing() {
    let s = setup();
    s.call("wait_for", json!({"until": "person"})).await.has("Waiting on the phone is off for this computer");
    s.call("hand_off", json!({"reason": "Sign in"})).await.has("Handing steps to the person is off for this computer");
}
