//! dev_start to dev_finish: what a run records, and its report.

use super::*;

#[tokio::test]
async fn a_run_records_calls_screenshots_checks_and_the_crashes_the_phone_saw() {
    let bench = Bench::new();
    let start = bench.call("dev_start", json!({ "package": APP, "goal": "Add a task" })).await.expect("a run");
    has(&start, "started for com.example.todo");
    let run = bench.run(CLAUDE).expect("a run").id.clone();
    assert_eq!(bench.phone.last("dev.watch"), json!({ "pkg": APP, "on": true, "run": run, "agent": CLAUDE }));
    assert_eq!(bench.phone.last("agent.open")["pkg"], APP);
    bench.tick(2_000);
    bench.say("screenshot", json!({})).await;
    let passed = bench.say("dev_check", json!({ "what": "Task shows", "passed": true })).await;
    assert_eq!(passed, "Recorded PASS: Task shows. 1 passed, 0 failed so far.");
    bench.say("dev_check", json!({ "what": "Counter says 1", "passed": false, "details": "It says 0" })).await;

    let (said, data, page) = bench.finish(json!({ "verdict": "fail", "summary": "The counter does not update." })).await;
    has(&said, &format!("Run {run}: FAIL. 2 steps in 2 s; checks 1 passed, 1 failed; 1 crashes or freezes."));
    has(&said, "\n- Crash: Todo keeps stopping\n");
    has(&said, "No USB cable or debugging lane in this run, so the report has no logcat; the phone still watched for crashes and freezes.");
    // The phone keeps each run's watch apart by the run's id.
    assert_eq!(bench.phone.last("dev.watch"), json!({ "pkg": APP, "on": false, "run": run }));

    let tools: Vec<_> = data["steps"].as_array().expect("steps").iter().map(|step| step["tool"].clone()).collect();
    assert_eq!(tools, ["open_app", "screenshot"]);
    assert_eq!(data["steps"][1]["shots"], json!(["shots/0001-screenshot.jpg"]));
    assert_eq!((&data["checks"], &data["startedAt"]), (&json!({ "passed": 1, "failed": 1 }), &json!("2026-12-16T21:30:00.000Z")));
    let shot = bench.host.dir.path().join(APP).join(&run).join("shots/0001-screenshot.jpg");
    assert_eq!(fs::read(shot).expect("a screenshot"), b"jpeg");
    for part in [
        "# com.example.todo: FAIL\n\nThe counter does not update.\n",
        "- Agent: Claude Code, on Pixel 9 over Wi-Fi\n",
        "- 0:00 Crash: Todo keeps stopping\n",
        "- 0:02 PASS: Task shows\n- 0:02 FAIL: Counter says 1: It says 0\n",
        "1. 0:00 open_app {\"app\":\"com.example.todo\",\"fresh\":true}: Opened com.example.todo.\n",
        "2. 0:02 screenshot:  ![](shots/0001-screenshot.jpg)\n",
    ] {
        has(&page, part);
    }
    // The run is over: a check needs a new one.
    let none = bench.call("dev_check", json!({ "what": "x", "passed": true })).await;
    assert_eq!(none.expect_err("no run"), "No run under way. Call dev_start first.");
}

#[tokio::test]
async fn a_check_stamps_the_phones_own_screen_when_the_phone_can_and_counts_anyway() {
    let mut bench = Bench::new();
    let check = json!({ "what": "Saved", "passed": true });
    bench.phone.acts = vec!["fresh", "draw"];
    bench.start().await;
    has(&bench.say("dev_check", check.clone()).await, "Recorded PASS");
    assert!(bench.phone.all("agent.draw").is_empty());

    bench.phone.acts.push("draw2");
    bench.say("dev_check", json!({ "what": "Counter", "passed": false })).await;
    assert_eq!(bench.phone.last("agent.draw"), json!({ "marks": [{ "kind": "cross", "id": "dev-check" }], "agent": CLAUDE }));
    bench.phone.refuses("agent.draw", "failed", "Show pointer is off on the phone");
    assert_eq!(bench.say("dev_check", check).await, "Recorded PASS: Saved. 2 passed, 1 failed so far.");
}

#[tokio::test]
async fn two_starts_at_once_leave_one_run_with_the_first_closed_as_blocked() {
    let bench = Bench::new();
    let start = |goal: &str| bench.call("dev_start", json!({ "package": APP, "goal": goal, "launch": false }));
    let (one, two) = tokio::join!(start("One"), start("Two"));
    one.expect("a run");
    has(&two.expect("a run"), "The run for com.example.todo was still open, so it was closed as blocked.");
    assert_eq!(bench.run(CLAUDE).expect("a run").about.goal, "Two");
    let watches = bench.phone.all("dev.watch");
    assert_eq!(watches.iter().map(|watch| watch["on"] == true).collect::<Vec<_>>(), [true, false, true]);
    assert_eq!(watches[0]["run"], watches[1]["run"]);
    assert_ne!(watches[0]["run"], watches[2]["run"]);
}

#[tokio::test]
async fn a_finish_that_cannot_save_keeps_the_run_and_what_the_phone_handed_over() {
    let bench = Bench::new();
    bench.start().await;
    bench.host.full.store(true, Ordering::Relaxed);
    let failed = bench.call("dev_finish", json!({ "verdict": "pass", "summary": "ok" })).await;
    assert_eq!(failed.expect_err("a full disk"), "disk full.");
    bench.host.full.store(false, Ordering::Relaxed);
    // The phone gives its crashes once; the second try still has them.
    bench.phone.answers("dev.watch", json!({ "events": [] }));
    let (said, ..) = bench.finish(json!({})).await;
    has(&said, "- Crash: Todo keeps stopping");
    assert_eq!(bench.phone.all("dev.watch").len(), 2);
}

#[tokio::test]
async fn record_makes_a_step_film_at_the_finish() {
    let bench = Bench::new();
    let start = |record: &'static str| bench.call("dev_start", json!({ "package": APP, "record": record, "launch": false }));
    for (record, said_at_start) in
        [("steps", "dev_finish makes a step film of this run"), ("video", "A video of the phone's screen during a run isn't available yet")]
    {
        has(&start(record).await.expect("a run"), said_at_start);
        bench.say("screenshot", json!({})).await;
        let (said, data, page) = bench.finish(json!({})).await;
        let run = bench.host.dir.path().join(APP).join(data["run"].as_str().expect("an id"));
        has(&said, &format!("Film: {} (1 picture, one per step screenshot).", run.join("film.html").display()));
        // No film maker here, so it is the flip-book.
        has(&said, "so the film is a flip-book that opens in a browser.");
        assert!(run.join("film.html").exists());
        assert_eq!((&data["film"], &data["record"]), (&json!("film.html"), &json!(record)));
        has(&page, "- Film: [film.html](film.html), one picture per step screenshot");
        assert_eq!(said.contains("record \"video\" isn't available yet, so this is the step film."), record == "video");
    }
    start("steps").await.expect("a run");
    has(&bench.finish(json!({})).await.0, "No film: the run took no screenshots.");

    // Not asked for: a run that passed gets none, one that failed does.
    for (verdict, film) in [("pass", Value::Null), ("fail", json!("film.html"))] {
        bench.start().await;
        bench.say("screenshot", json!({})).await;
        let (_, data, _) = bench.finish(json!({ "verdict": verdict })).await;
        assert_eq!(data["film"], film);
        assert_eq!(data["record"], Value::Null);
    }
}

fn inspected(activity: &str, issues: Value) -> Value {
    json!({ "pkg": APP, "app": "Todo", "activity": activity, "issues": issues })
}

fn issues() -> Value {
    json!([
        { "i": 4, "rule": "no_label", "text": "ImageButton \"overflow\" has nothing to say." },
        { "i": 4, "rule": "small_target", "text": "ImageButton \"overflow\" is 32 × 32 dp." },
        { "rule": "image_no_description", "text": "ImageView \"logo\" has no description." },
    ])
}

#[tokio::test]
async fn an_accessibility_check_lists_each_issue_with_its_number() {
    let mut bench = Bench::new();
    let old = bench.call("check_accessibility", json!({})).await.expect_err("an old phone");
    assert_eq!(old, "CalmOS on Pixel 9 is too old for the accessibility check. Ask the person to update it.");
    assert!(bench.phone.all("dev.inspect").is_empty());

    bench.phone.features.push(Feature::DevInspect);
    bench.phone.answers("dev.inspect", inspected("SignInActivity", issues()));
    assert_eq!(
        bench.say("check_accessibility", json!({})).await,
        "Todo (com.example.todo), SignInActivity: 3 issues.\n\
         - [4] No label: ImageButton \"overflow\" has nothing to say.\n\
         - [4] Small tap target: ImageButton \"overflow\" is 32 × 32 dp.\n\
         - Image without description: ImageView \"logo\" has no description.\n\
         Numbers are the elements read_screen lists for this screen; call read_screen before acting on one. An issue with none is on a \
         view read_screen leaves out.\n\
         Contrast is not checked."
    );
    bench.phone.answers("dev.inspect", json!({ "pkg": APP, "app": "Todo", "issues": [], "cut": true, "web": true }));
    let clean = bench.say("check_accessibility", json!({})).await;
    has(&clean, "Todo (com.example.todo): no issues found.");
    has(&clean, "Only the first 6000 views were checked.");
    has(&clean, "Web content may be incomplete");
}

#[tokio::test]
async fn the_report_lists_each_screens_issues_once() {
    let mut bench = Bench::new();
    bench.phone.features.push(Feature::DevInspect);
    bench.start().await;
    bench.phone.answers("dev.inspect", inspected("SignInActivity", issues()));
    has(&bench.say("check_accessibility", json!({})).await, "dev_finish's report lists every issue found.");
    bench.say("check_accessibility", json!({})).await;
    bench.phone.answers("dev.inspect", inspected("HomeActivity", json!([])));
    bench.say("check_accessibility", json!({})).await;
    let (_, data, page) = bench.finish(json!({})).await;
    has(&page, "## Accessibility\n\ncheck_accessibility looked 3 times at 2 screens: 3 issues.");
    has(&page, "### Todo (com.example.todo), SignInActivity\n\n- No label: ImageButton \"overflow\"");
    has(&page, "### Todo (com.example.todo), HomeActivity\n\nNo issues found on this screen.");
    assert_eq!(page.matches("- Small tap target: ").count(), 1);
    assert_eq!(data["accessibility"]["checks"], 3);

    bench.start().await;
    assert!(!bench.finish(json!({})).await.2.contains("## Accessibility"));
}
