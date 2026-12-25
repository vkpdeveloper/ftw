//! Which screen a run gets, and how runs of several agents keep out of each other's way.

use super::*;

const BETA: &str = "com.example.todo.beta";

/// A phone with test displays ready through its lane, and these runs on them.
fn ready(bench: &Bench, runs: Value) {
    bench.phone.answers(
        "dev.status",
        json!({
            "apps": [APP, BETA],
            "versions": { APP: { "versionName": "1.4", "versionCode": 14 } },
            "shell": { "state": "connected" },
            "display": { "state": "ready", "max": 5, "runs": runs },
        }),
    );
}

/// A phone with no test display: every run is on its own screen.
fn own_screen_only(bench: &Bench) {
    bench.phone.answers("dev.status", json!({ "apps": [APP, NOTES], "shell": { "state": "off" }, "display": { "state": "off" } }));
}

fn opens(bench: &Bench, reply: Value) {
    bench.phone.on("dev.display", move |params| Ok(if params["op"] == "open" { reply.clone() } else { json!({}) }));
}

fn opened() -> Value {
    json!({ "id": 4, "w": 1080, "h": 2400, "launched": true, "tree": true, "shown": true, "component": "com.example.todo/.Main" })
}

fn start(pkg: &str) -> Value {
    json!({ "package": pkg, "goal": "Add a task" })
}

#[tokio::test]
async fn a_run_opens_its_app_on_a_test_display_and_closes_it_at_the_finish() {
    let mut bench = Bench::new();
    bench.phone.acts = vec!["draw2"];
    ready(&bench, json!([]));
    opens(&bench, opened());
    let said = bench.call("dev_start", start(APP)).await.expect("a run");
    has(&said, "Opened com.example.todo on the test display (1080×2400)");
    // The phone opens a display only for a computer that names it on its run's calls.
    assert_eq!(
        bench.phone.last("dev.display"),
        json!({ "op": "open", "pkg": APP, "fresh": true, "launch": true, "targets": true, "agent_key": CLAUDE, "agent": CLAUDE })
    );
    assert!(bench.phone.all("agent.open").is_empty());
    assert_eq!(bench.run(CLAUDE).expect("a run").display(), Some(4));
    // A stamp would show only on the phone's own screen.
    bench.say("dev_check", json!({ "what": "Task shows", "passed": true })).await;
    assert!(bench.phone.all("agent.draw").is_empty());
    let (_, data, _) = bench.finish(json!({})).await;
    assert_eq!(data["steps"][0]["args"], json!({ "app": APP, "fresh": true, "display": "test" }));
    assert_eq!(bench.phone.last("dev.display"), json!({ "op": "close", "agent": CLAUDE, "agent_key": CLAUDE }));
}

#[tokio::test]
async fn over_the_cable_this_computer_opens_the_app_there() {
    let mut bench = Bench::new();
    let asked = bench.plug_in(|_| ok("Status: ok"));
    bench.phone.answers("dev.status", json!({ "apps": [APP], "shell": { "state": "off" }, "display": { "state": "needs_shell" } }));
    bench.phone.on("dev.display", |params| {
        Ok(match params["op"].as_str() {
            Some("open") => json!({ "id": 9, "w": 1080, "h": 2400, "launched": false, "component": "com.example.todo/.Main" }),
            Some("check") => json!({ "tree": false, "shown": false }),
            _ => json!({}),
        })
    });
    let said = bench.call("dev_start", start(APP)).await.expect("a run");
    let line = asked.lock().unwrap().last().expect("a command").join(" ");
    assert_eq!(line, "-s S1 shell am start --display 9 -W -S -n com.example.todo/.Main");
    has(&said, "use screenshot, and tap or swipe with x and y");
}

#[tokio::test]
async fn without_a_test_display_auto_takes_the_phones_screen_and_an_explicit_test_fails() {
    let bench = Bench::new();
    let display = json!({ "state": "needs_shell", "why": "Needs the cable or lane." });
    bench.phone.answers("dev.status", json!({ "apps": [APP], "shell": { "state": "off" }, "display": display }));
    let must = json!({ "package": APP, "goal": "", "display": "test" });
    let refused = bench.call("dev_start", must.clone()).await.expect_err("no display");
    assert_eq!(refused, "Needs the cable or lane. Use display \"phone\" to test on the phone's screen.");
    bench.call("dev_start", start(APP)).await.expect("a run");
    assert!(bench.phone.all("dev.display").is_empty());
    assert_eq!(bench.phone.last("agent.open")["pkg"], APP);
    bench.finish(json!({})).await;

    // One that fails once begun: auto goes on without it, an explicit test leaves no run, watch or display behind.
    ready(&bench, json!([]));
    bench.phone.on("dev.display", |params| {
        if params["op"] == "open" { Err(refusal("failed", "Android would not make it.")) } else { Ok(json!({})) }
    });
    let failed = bench.call("dev_start", must).await.expect_err("no display");
    assert_eq!(failed, "The test display couldn't be used: Android would not make it.");
    assert!(bench.run(CLAUDE).is_none());
    assert_eq!(bench.phone.last("dev.watch")["on"], false);
    assert_eq!(bench.phone.last("dev.display")["op"], "close");
    let auto = bench.call("dev_start", start(APP)).await.expect("a run");
    has(&auto, "The test display couldn't be used (Android would not make it.), so this run uses the phone's screen.");
}

#[tokio::test]
async fn an_app_another_run_is_testing_waits_with_every_run_listed() {
    let bench = Bench::new();
    let todo = json!({ "id": 4, "pkg": APP, "label": "Todo", "agent": CODEX, "mine": true, "since": START, "idle": false });
    let chat = json!({ "id": 6, "pkg": "com.other.chat", "label": "Chat", "agent": CLAUDE, "mine": false, "since": START, "idle": false });
    ready(&bench, json!([todo, chat]));
    opens(&bench, opened());
    bench.tick(3 * 60_000);
    let wait = bench.call("dev_start", start(APP)).await.expect_err("taken");
    has(&wait, "Todo (com.example.todo) 1.4 (14) is already being tested by Codex on test display 4.");
    has(&wait, "- Todo (com.example.todo) 1.4 (14): Codex, test display 4, started 3 min ago");
    has(&wait, "- Chat (com.other.chat): Claude Code on another computer, test display 6, started 3 min ago");
    assert!(bench.phone.all("dev.watch").is_empty() && bench.phone.all("dev.display").is_empty());

    // Another build with its own package name runs beside it, and an idle run holds nothing.
    let idle = json!({ "id": 5, "pkg": BETA, "agent": CODEX, "mine": true, "since": 0, "idle": true });
    ready(&bench, json!([todo, idle]));
    has(&bench.call("dev_start", start(BETA)).await.expect("a run"), "Opened com.example.todo.beta on the test display");
}

#[tokio::test]
async fn with_every_display_in_use_a_run_waits_rather_than_take_the_persons_screen() {
    let bench = Bench::new();
    ready(&bench, json!([]));
    bench.phone.on("dev.display", |params| {
        if params["op"] == "open" { Err(refusal("busy", "All 5 test displays are in use.")) } else { Ok(json!({})) }
    });
    assert_eq!(bench.call("dev_start", start(APP)).await.expect_err("busy"), "All 5 test displays are in use.");
    assert!(bench.phone.all("agent.open").is_empty() && bench.run(CLAUDE).is_none());
    assert_eq!(bench.phone.last("dev.watch")["on"], false);
}

#[tokio::test]
async fn two_runs_cannot_share_the_phones_own_screen() {
    let mut bench = Bench::new();
    own_screen_only(&bench);
    bench.call("dev_start", start(APP)).await.expect("a run");
    let wait = bench.call_as(CODEX, "dev_start", start(NOTES)).await.expect_err("taken");
    has(&wait, "com.example.todo is being tested by Claude Code on the phone's own screen, and two runs can't share it");
    has(&wait, "- com.example.todo: Claude Code, the phone's own screen, started under a minute ago");

    // Nor does a test display that fails fall back to it.
    ready(&bench, json!([]));
    bench.phone.refuses("dev.display", "failed", "The app did not open");
    let wait = bench.call_as(CODEX, "dev_start", start(BETA)).await.expect_err("taken");
    has(&wait, "The test display couldn't be used (The app did not open). com.example.todo 1.4 (14) is being tested by Claude Code");
    assert_eq!(bench.phone.all("agent.open").len(), 1);
    assert!(bench.run(CODEX).is_none());

    // A run on another phone holds nothing here.
    bench.phone.id = "another".into();
    own_screen_only(&bench);
    bench.call_as(CODEX, "dev_start", start(APP)).await.expect("a run");
    assert_eq!(bench.run(CLAUDE).expect("still there").about.pkg, APP);
}

#[tokio::test]
async fn a_display_the_phone_no_longer_lists_does_not_hold_its_app() {
    let bench = Bench::new();
    ready(&bench, json!([]));
    opens(&bench, opened());
    bench.call_as(CODEX, "dev_start", start(APP)).await.expect("a run");
    assert_eq!(bench.run(CODEX).expect("a run").display(), Some(4));
    bench.call("dev_start", start(APP)).await.expect("a run");
    // A phone too old to list its runs: this computer's own word on the display counts.
    bench.phone.answers("dev.status", json!({ "apps": [APP], "shell": { "state": "connected" }, "display": { "state": "ready" } }));
    let wait = bench.call_as("third", "dev_start", start(APP)).await.expect_err("taken");
    has(&wait, "is already being tested by Codex on test display 4");
}

#[tokio::test]
async fn a_quiet_run_is_ended_when_another_takes_the_screen_and_its_agent_is_told_once() {
    let bench = Bench::new();
    own_screen_only(&bench);
    bench.call_as(CODEX, "dev_start", start(NOTES)).await.expect("a run");
    has(&bench.say("dev_status", json!({})).await, "- com.example.notes: Codex, the phone's own screen, started under a minute ago");
    bench.tick(16 * 60_000);
    has(&bench.say("dev_status", json!({})).await, "No other agent is testing now.");
    bench.call("dev_start", start(APP)).await.expect("a run");
    let told = bench.call_as(CODEX, "dev_status", json!({})).await.expect_err("dropped");
    has(&told, "Your Dev Mode run for com.example.notes was ended after 15 minutes with no calls");
    bench.call_as(CODEX, "dev_status", json!({})).await.expect("told once");
}

#[tokio::test]
async fn starts_on_one_phone_go_one_at_a_time_whichever_agent() {
    let bench = Bench::new();
    own_screen_only(&bench);
    let (one, two) = tokio::join!(bench.call("dev_start", start(APP)), bench.call_as(CODEX, "dev_start", start(NOTES)));
    one.expect("a run");
    // The first run took the screen before the second start read the phone's state.
    has(&two.expect_err("taken"), "two runs can't share it");
    let order: Vec<_> = bench.phone.calls.lock().unwrap().iter().map(|(t, _)| *t).collect();
    assert_eq!(order, ["dev.status", "dev.watch", "agent.open", "dev.status"]);
}
