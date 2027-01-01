//! dev_install, dev_status, dev_logs, dev_shell and dev_reset.

use super::*;

/// An APK by name only: nothing here reads it.
fn apk(bench: &Bench) -> String {
    let path = bench.host.dir.path().join("todo-debug.apk");
    fs::write(&path, [7; 4096]).expect("written");
    path.to_string_lossy().into_owned()
}

#[tokio::test]
async fn an_apk_goes_over_the_link_and_the_phone_says_it_went_in() {
    let bench = Bench::new();
    let asks = AtomicI64::new(0);
    bench.phone.on("dev.result", move |_| {
        Ok(if asks.fetch_add(1, Ordering::Relaxed) == 0 {
            json!({ "state": "installing" })
        } else {
            json!({ "state": "installed", "how": "confirmed", "pkg": APP, "versionName": "1.2", "versionCode": 12 })
        })
    });
    let said = bench.call("dev_install", json!({ "path": apk(&bench) })).await;
    assert_eq!(
        said.as_deref(),
        Ok("Installed com.example.todo 1.2 (12) on Pixel 9 with CalmOS pressing Android's Install button. Next: dev_start with package \
             \"com.example.todo\" to test it. If the phone's own \"Installed\" screen shows up later (some phones open one), close it and \
             carry on.")
    );
    let sent = bench.phone.last("dev.install");
    let token = bench.phone.last("dev.result")["token"].clone();
    // Never marked as the person's: only an APK dropped on the phone screen window is.
    assert_eq!(sent, json!({ "name": "todo-debug.apk", "size": 4096, "agent": CLAUDE, "token": token, "grant": false }));
}

#[tokio::test]
async fn an_install_that_did_not_go_in_says_why() {
    let mut bench = Bench::new();
    let path = apk(&bench);
    let install = json!({ "path": path });
    for (reply, why) in [
        (
            json!({ "state": "person", "pkg": APP, "message": "Play Protect asked whether to scan the app" }),
            "needs the person for this install: Play Protect asked whether to scan the app",
        ),
        (
            json!({ "state": "failed", "pkg": APP, "message": "INSTALL_FAILED_UPDATE_INCOMPATIBLE" }),
            "Pixel 9 couldn't install com.example.todo: INSTALL_FAILED_UPDATE_INCOMPATIBLE.",
        ),
    ] {
        bench.phone.answers("dev.result", reply);
        has(&bench.call("dev_install", install.clone()).await.expect_err("refused"), why);
    }
    bench.phone.takes_files = false;
    assert_eq!(
        bench.call("dev_install", install.clone()).await.expect_err("not taken"),
        "Pixel 9 didn't take todo-debug.apk. Check that Dev Mode is on in Settings > Labs on the phone and that it stayed connected, then \
         try again."
    );
    bench.plug_in(|_| Ran {
        ok: false,
        stdout: "Performing Streamed Install".into(),
        stderr: "adb: failed to install x: Failure [INSTALL_FAILED_VERSION_DOWNGRADE]".into(),
    });
    assert_eq!(
        bench.call("dev_install", install).await.expect_err("not in"),
        "adb couldn't install todo-debug.apk: adb: failed to install x: Failure [INSTALL_FAILED_VERSION_DOWNGRADE]."
    );
    let drive = if cfg!(windows) { "C:" } else { "" };
    for (path, why) in [
        ("todo.apk".into(), "Give the absolute path".into()),
        (format!("{drive}/tmp/todo.zip"), "Only .apk files".into()),
        (format!("{drive}/nowhere/todo.apk"), format!("There is no file at {drive}/nowhere/todo.apk.")),
    ] {
        has(&bench.call("dev_install", json!({ "path": path })).await.expect_err("no APK"), &why);
    }
}

#[tokio::test]
async fn on_the_cable_adb_installs_with_calmos_as_the_installer() {
    let mut bench = Bench::new();
    let asked = bench.plug_in(|_| ok("Performing Streamed Install\nSuccess\n"));
    bench.phone.answers("dev.adopt", json!({ "pkg": APP, "versionName": "1.3", "versionCode": 13 }));
    let path = apk(&bench);
    let said = bench.call("dev_install", json!({ "path": path, "grant_permissions": true })).await.expect("installed");
    has(&said, "Installed com.example.todo 1.3 (13) on Pixel 9 over the USB cable.");
    assert_eq!(asked.lock().unwrap()[0], ["-s", "S1", "install", "-r", "-t", "-g", "-i", "com.vkpdeveloper.ftw", &path]);
    assert!(bench.phone.all("dev.install").is_empty());
    assert_eq!(bench.phone.last("dev.adopt"), json!({ "since": START - 5_000, "agent": CLAUDE }));
}

#[tokio::test]
async fn status_leads_with_installs_and_notes_what_is_missing() {
    let mut bench = Bench::new();
    let said = bench.say("dev_status", json!({})).await;
    let lines: Vec<_> = said.lines().collect();
    assert_eq!(lines[0], "Dev Mode on Pixel 9, connected over Wi-Fi.");
    has(lines[1], "Installs: ready over this connection (");
    has(lines[1], "if Android still wants the person to allow installs from CalmOS, dev_install says so.");
    has(lines[2], "Logs and shell: none in this session (no USB cable; debugging lane off).");
    has(&said, "Test without them and say what wasn't covered in dev_finish's summary.");
    has(&said, "No run of yours under way. dev_start begins one.");
    assert!(!said.contains("Screen recording:"));

    bench.phone.features.push(Feature::DevRecord);
    bench.start().await;
    bench.tick(5_400);
    let said = bench.say("dev_status", json!({})).await;
    has(&said, "Screen recording: the person can record a test app's screen on the phone");
    has(&said, "Your run under way: com.example.todo, since 5 s ago.");
}

#[tokio::test]
async fn logs_and_shell_need_the_cable_or_the_lane() {
    let bench = Bench::new();
    for (tool, args) in [
        ("dev_logs", json!({ "crash_only": true })),
        ("dev_shell", json!({ "command": ["getprop"] })),
        ("dev_reset", json!({ "package": APP })),
    ] {
        let said = bench.call(tool, args).await.expect_err("no lane");
        has(&said, "neither is in this session. Carry on without it: dev_install, test runs and crash watching all work");
    }
    // A paired lane connects when it is needed. Commands go as the agent, so Stop on the phone ends them.
    for state in ["connected", "paired"] {
        bench.phone.answers("dev.status", json!({ "apps": [APP], "shell": { "state": state } }));
        bench.phone.on("dev.shell", |params| Ok(json!({ "out": format!("ran {}", params["argv"]), "code": 0 })));
        let said = bench.say("dev_logs", json!({ "crash_only": true, "lines": 50 })).await;
        assert_eq!(said, r#"ran ["logcat","-d","-b","crash","-v","threadtime","-t","50"]"#);
        assert_eq!(bench.say("dev_shell", json!({ "command": ["getprop", "x"] })).await, r#"ran ["getprop","x"]"#);
        assert_eq!(bench.phone.last("dev.shell")["agent"], CLAUDE);
    }
    bench.phone.answers("dev.shell", json!({ "out": "lots", "code": 1, "cut": true }));
    assert_eq!(
        bench.say("dev_shell", json!({ "command": ["logcat", "-d"] })).await,
        "Exit code 1.\nlots\n(Output was cut on the phone; narrow the command, such as logcat -t, to see the rest.)"
    );
    bench.phone.answers("dev.shell", json!({ "out": "a".repeat(60_001), "code": 0 }));
    has(&bench.say("dev_shell", json!({ "command": ["ps"] })).await, "a\n(Output was cut at 60000 characters;");
}

#[tokio::test]
async fn over_the_cable_this_computer_checks_and_quotes_each_command() {
    let mut bench = Bench::new();
    let asked = bench.plug_in(|_| ok("Success"));
    let refused = bench.call("dev_shell", json!({ "command": ["pm", "clear", "com.android.chrome"] })).await.expect_err("not a test app");
    has(&refused, "com.android.chrome isn't one of Dev Mode's test apps");
    assert!(asked.lock().unwrap().is_empty());
    let cleared = bench.say("dev_reset", json!({ "package": APP })).await;
    assert_eq!(cleared, "Cleared com.example.todo's data: it starts as if just installed.");
    assert_eq!(asked.lock().unwrap().last().expect("a command")[..], ["-s", "S1", "shell", "'pm'", "'clear'", "'com.example.todo'"]);
    assert!(bench.phone.all("dev.forget").is_empty());

    // The phone is told, so a later app with the same name isn't a test app by inheritance.
    assert_eq!(bench.say("dev_reset", json!({ "package": APP, "what": "uninstall" })).await, "Uninstalled com.example.todo.");
    assert_eq!(bench.phone.last("dev.forget"), json!({ "pkg": APP, "agent": CLAUDE }));

    bench.plug_in(|_| ok("Failure [DELETE_FAILED]"));
    let failed = bench.call("dev_reset", json!({ "package": APP, "what": "uninstall" })).await;
    assert_eq!(failed.expect_err("still there"), "pm uninstall com.example.todo didn't work: Failure [DELETE_FAILED].");
}

#[tokio::test]
async fn a_call_over_the_cable_asks_for_the_status_once_however_many_commands_it_runs() {
    let mut bench = Bench::new();
    let asked = bench.plug_in(|args| ok(if args.join(" ").contains("pidof") { "4321" } else { "" }));
    bench.start().await;
    let counts = || (bench.phone.all("dev.status").len(), asked.lock().unwrap().len());
    assert_eq!(counts(), (1, 0));
    bench.say("dev_logs", json!({ "package": APP })).await;
    assert_eq!(counts(), (2, 2));
    bench.finish(json!({})).await;
    assert_eq!(counts(), (3, 5));

    // The next call asks again, so it hears that Dev Mode went off.
    bench.phone.refuses("dev.status", "denied", "Dev Mode is off");
    assert_eq!(bench.call("dev_logs", json!({ "package": APP })).await.expect_err("off"), "Dev Mode is off");
    assert_eq!(counts(), (4, 5));
}

#[tokio::test]
async fn a_start_that_closes_a_run_clears_data_by_the_phones_latest_word() {
    let clear = json!({ "package": APP, "clear_data": true, "launch": false });
    // Once the old run is closed: the app is no test app any more, or the lane is gone.
    let on_cable = (true, json!({ "apps": [] }), "com.example.todo isn't one of Dev Mode's test apps");
    let on_lane = (false, json!({ "apps": [APP], "shell": { "state": "off" } }), "neither is in this session. Carry on without it");
    for (cable, later, why) in [on_cable, on_lane] {
        let mut bench = Bench::new();
        if cable {
            bench.plug_in(|_| ok(""));
        }
        bench.start().await;
        let asks = AtomicI64::new(0);
        bench.phone.on("dev.status", move |_| {
            let first = asks.fetch_add(1, Ordering::Relaxed) == 0;
            Ok(if first { json!({ "apps": [APP], "shell": { "state": "connected" } }) } else { later.clone() })
        });
        has(&bench.call("dev_start", clear.clone()).await.expect_err("not cleared"), why);
    }
}

#[tokio::test]
async fn an_apps_crash_log_leaves_others_out_and_says_when_part_was_not_searched() {
    let bench = Bench::new();
    bench.phone.answers("dev.status", json!({ "apps": [APP], "shell": { "state": "connected" } }));
    let other = "--------- beginning of crash\n12-10 08:00:01.000     1     1 F libc    : Fatal signal 6 (SIGABRT) in tid 1 (init)";
    let mine = "12-17 01:40:00.100  4321  4321 E AndroidRuntime: Process: com.example.todo, PID: 4321\n\
                12-17 01:40:00.100  4321  4321 E AndroidRuntime: java.lang.IllegalStateException: boom";
    let both = format!("{other}\n{mine}");
    let whole = |out: &str| json!({ "out": out, "code": 0 });
    let cut = |out: &str| json!({ "out": out, "code": 0, "cut": true });
    let failed = |out: &str, code: i64| json!({ "out": out, "code": code });
    let partial = "No crash of com.example.todo in the parts of the crash log that came back; the log was too long to read whole, so part \
                   of it wasn't searched.";
    // The first read takes 2000 lines; one the lane cut is read again with the lines asked for.
    let cases = [
        (whole(&both), Value::Null, mine.to_owned()),
        (whole("--------- beginning of crash\n"), Value::Null, "No crash of com.example.todo in the crash log.".into()),
        (
            whole(other),
            Value::Null,
            "No crash of com.example.todo in the crash log. Crashes of other processes there were left out.".into(),
        ),
        (cut("x"), cut(other), partial.into()),
        (cut("x"), whole(other), partial.into()),
        (cut(&both), whole(other), mine.to_owned()),
        (failed("logcat: read failed", 1), Value::Null, "Couldn't read the crash log (exit 1): logcat: read failed".into()),
        (failed("", 2), Value::Null, "Couldn't read the crash log (exit 2).".into()),
        (cut("x"), failed("", 1), "Couldn't read the crash log (exit 1). Its newest lines may be missing.".into()),
        (
            cut(&both),
            failed("gone", 1),
            format!(
                "{mine}\n\nCouldn't read the crash log (exit 1): gone Its newest lines may be missing, so a later crash may not be shown \
                 above."
            ),
        ),
    ];
    for (long, short, expected) in cases {
        bench.phone.on("dev.shell", move |params| {
            let lines = params["argv"].as_array().and_then(|argv| argv.last()).expect("a count").clone();
            Ok(if lines == "2000" { long.clone() } else { short.clone() })
        });
        assert_eq!(bench.say("dev_logs", json!({ "crash_only": true, "package": APP, "lines": 300 })).await, expected);
    }
    has(&bench.call("dev_logs", json!({ "package": "not a package" })).await.expect_err("no package"), "Give the package name");
}
