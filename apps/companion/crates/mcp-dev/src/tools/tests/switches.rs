//! dev_switch, and dev_finish putting back what a run changed.

use super::super::switches::USE_SWITCH;
use super::*;

/// The switches changed on the phone: what each was before, and is now.
type Kept = Arc<Mutex<Vec<(String, Value)>>>;

/// A phone that keeps its switches the way the real one does: the values from before, and Restore by key.
fn switch_phone() -> (Bench, Kept) {
    let mut bench = Bench::new();
    bench.phone.features.push(Feature::DevSwitches);
    let kept = Kept::default();
    let all = kept.clone();
    bench.phone.on("dev.switch", move |params| {
        let mut kept = all.lock().unwrap();
        let word = |key: &str| text(params.get(key));
        if params.get("restore") == Some(&json!(true)) {
            let asked = |key: &str| match params.get("keys").and_then(Value::as_array) {
                Some(keys) => keys.iter().any(|asked| asked == key),
                None => !params.contains_key("setting") || key == word("setting"),
            };
            let back: Vec<_> = kept.extract_if(.., |(key, _)| asked(key)).collect();
            let names = back.iter().map(|(key, _)| key.as_str()).collect::<Vec<_>>().join(", ");
            let said = if back.is_empty() { "Nothing to put back.".to_owned() } else { format!("Put back: {names}.") };
            let changed: Fields =
                back.into_iter().map(|(key, was)| (key, json!({ "before": was["before"], "now": was["before"] }))).collect();
            return Ok(json!({ "changed": changed, "left": [], "failed": [], "laneGone": false, "text": said }));
        }
        let key = if word("setting") == "app_locale" { format!("app_locale:{}", word("pkg")) } else { word("setting") };
        let now = if word("value") == "dark" { "yes".to_owned() } else { word("value") };
        let change = json!({ "before": if key == "dark" { "no" } else { "" }, "now": now });
        kept.push((key.clone(), change.clone()));
        let mut reply = json!({ "changed": { key.clone(): change } });
        if key == "layout_bounds" {
            reply["note"] = "Restart the app to see bounds.".into();
        }
        Ok(reply)
    });
    (bench, kept)
}

#[tokio::test]
async fn a_run_puts_back_what_it_changed() {
    let (bench, kept) = switch_phone();
    bench.start().await;
    assert_eq!(
        bench.say("dev_switch", json!({ "setting": "dark", "value": "dark" })).await,
        "Set on Pixel 9: dark yes (was no). This changes the whole phone, not just the test app. dev_finish puts it back unless \
         keep_switches is true."
    );
    // app_locale is the run's own app unless another test app is named.
    bench.say("dev_switch", json!({ "setting": "app_locale", "value": "hi" })).await;
    assert_eq!(bench.phone.last("dev.switch"), json!({ "setting": "app_locale", "value": "hi", "pkg": APP, "agent": CLAUDE }));

    let (said, data, _) = bench.finish(json!({})).await;
    assert_eq!(bench.phone.last("dev.switch")["keys"], json!(["dark", "app_locale:com.example.todo"]));
    has(&said, "Test switches: Put back: dark, app_locale:com.example.todo.");
    assert!(kept.lock().unwrap().is_empty());
    let events = data["events"].as_array().expect("events").iter().filter(|event| event["kind"] == "switch");
    assert_eq!(
        events.map(|event| event["text"].clone()).collect::<Vec<_>>(),
        ["dark yes (was no)", "app_locale for com.example.todo hi (was system)", "restore: Put back: dark, app_locale:com.example.todo."]
    );
}

#[tokio::test]
async fn switches_can_stay_and_go_back_later_without_a_run() {
    let (bench, kept) = switch_phone();
    bench.start().await;
    bench.say("dev_switch", json!({ "setting": "font_scale", "value": "1.3" })).await;
    let (said, ..) = bench.finish(json!({ "keep_switches": true })).await;
    has(&said, "Test switches left as set: font_scale. The phone's notification offers Restore");
    assert_eq!(bench.phone.all("dev.switch").len(), 1);
    assert_eq!(bench.say("dev_switch", json!({ "restore": true })).await, "Put back: font_scale.");
    assert_eq!(bench.phone.last("dev.switch"), json!({ "restore": true }));
    assert!(kept.lock().unwrap().is_empty());
    assert_eq!(
        bench.say("dev_switch", json!({ "setting": "layout_bounds", "value": "on" })).await,
        "Set on Pixel 9: layout_bounds on (was system). This changes the whole phone, not just the test app. Put it back with dev_switch \
         restore true when you are done; the phone also offers Restore in its notification. Restart the app to see bounds."
    );
}

#[tokio::test]
async fn a_restore_the_phone_cannot_do_is_tried_again_or_left_to_its_notification() {
    let (bench, kept) = switch_phone();
    bench.start().await;
    for (setting, value, pkg) in [("app_locale", "hi", APP), ("app_locale", "fr", NOTES), ("show_taps", "on", "")] {
        bench.say("dev_switch", json!({ "setting": setting, "value": value, "package": pkg })).await;
    }
    // One app's language put back leaves the other's for dev_finish.
    let restore = bench.phone.handlers.lock().unwrap()["dev.switch"].clone();
    let real = restore.clone();
    bench.phone.on("dev.switch", move |params| {
        let mut params = params.clone();
        params.insert("setting".into(), format!("app_locale:{APP}").into());
        real(&params)
    });
    bench.say("dev_switch", json!({ "restore": true, "setting": "app_locale", "package": APP })).await;
    // The lane is gone for the next one: nothing went back, so show_taps stays for dev_finish too.
    bench.phone.answers(
        "dev.switch",
        json!({ "changed": {}, "left": [], "failed": [], "laneGone": true, "text": "Reconnect the debugging lane to put these back." }),
    );
    bench.say("dev_switch", json!({ "restore": true, "setting": "show_taps" })).await;
    bench.phone.on("dev.switch", move |params| restore(params));
    bench.finish(json!({})).await;
    assert_eq!(bench.phone.last("dev.switch")["keys"], json!(["app_locale:com.example.notes", "show_taps"]));
    assert!(kept.lock().unwrap().is_empty());

    bench.start().await;
    bench.say("dev_switch", json!({ "setting": "show_taps", "value": "on" })).await;
    bench.phone.refuses("dev.switch", "failed", "Reconnect the debugging lane to put these back.");
    has(
        &bench.finish(json!({})).await.0,
        "Test switches couldn't be put back (Reconnect the debugging lane to put these back). The phone's notification still offers \
         Restore; tell the person.",
    );
}

#[tokio::test]
async fn status_says_what_is_changed_and_an_older_phone_has_no_switches() {
    let (mut bench, _) = switch_phone();
    let changed = json!({ "dark": { "before": "no", "now": "yes" }, "app_locale:com.example.todo": { "before": "", "now": "hi" } });
    bench.phone.answers("dev.status", json!({ "apps": [APP], "shell": { "state": "connected" }, "switches": changed }));
    has(
        &bench.say("dev_status", json!({})).await,
        "Test switches changed on the phone (the whole phone, until put back): dark yes (was no); app_locale for com.example.todo hi (was \
         system). dev_switch with restore true puts them back.",
    );
    has(&bench.say("dev_switch", json!({ "setting": "dark" })).await, "Give the value to set");
    let no_app = bench.say("dev_switch", json!({ "setting": "app_locale", "value": "hi" })).await;
    assert_eq!(no_app, "app_locale needs package, the test app whose language changes.");

    bench.phone.features.clear();
    assert!(!bench.say("dev_status", json!({})).await.contains("Test switches"));
    let old = bench.say("dev_switch", json!({ "setting": "dark", "value": "dark" })).await;
    assert_eq!(old, "CalmOS on Pixel 9 is too old for test switches. Ask the person to update it.");
}

#[tokio::test]
async fn the_shell_sends_switches_to_dev_switch_over_the_cable_too() {
    let (mut bench, _) = switch_phone();
    let asked = bench.plug_in(|_| ok(""));
    assert_eq!(bench.say("dev_shell", json!({ "command": ["wm", "density", "480"] })).await, USE_SWITCH);
    assert!(asked.lock().unwrap().is_empty());
}
