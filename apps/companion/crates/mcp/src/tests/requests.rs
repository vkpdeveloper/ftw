//! The tools that are one of the phone's requests: notifications, texts, calls, files, photos, music and switches.

use calm_mcp_dev::tool::Content;
use calm_types::protocol::Feature;
use serde_json::{Value, json};

use super::{assert_has, notifications, setup};

#[tokio::test]
async fn each_tool_makes_its_request() {
    let s = setup();
    for (tool, args, t, asked) in [
        (
            "send_text",
            json!({"to": "+15551234", "body": "Running late"}),
            "sms.send",
            json!({"address": "+15551234", "body": "Running late"}),
        ),
        ("call", json!({"number": "+15551234"}), "call.dial", json!({"number": "+15551234"})),
        ("answer_call", json!({}), "call.answer", json!({})),
        ("decline_call", json!({}), "call.decline", json!({})),
        ("open_notification", json!({"key": "k1"}), "notif.open", json!({"key": "k1"})),
        ("notification_action", json!({"key": "k1", "action_id": "read"}), "notif.action", json!({"key": "k1", "actionId": "read"})),
        ("set_volume", json!({"level": 7}), "device.volume", json!({"level": 7})),
        ("set_volume", json!({"step": -1}), "device.volume", json!({"step": -1})),
        ("set_dnd", json!({"on": true}), "dnd.set", json!({"on": true})),
        ("ring_phone", json!({"on": false}), "find.ring", json!({"on": false})),
        ("media_control", json!({"action": "next"}), "media.control", json!({"action": "next"})),
        ("search_contacts", json!({"query": "mom"}), "contacts.search", json!({"q": "mom"})),
        ("list_text_threads", json!({"limit": 5}), "sms.threads", json!({"limit": 5})),
        ("read_text_thread", json!({"thread_id": "12"}), "sms.messages", json!({"threadId": "12", "limit": 30})),
        ("call_log", json!({}), "calllog.list", json!({"limit": 30})),
        ("list_files", json!({}), "files.roots", json!({})),
        ("list_files", json!({"path": "/storage/emulated/0"}), "files.list", json!({"path": "/storage/emulated/0"})),
        ("search_files", json!({"query": "invoice"}), "files.search", json!({"q": "invoice", "limit": 50})),
        ("recent_photos", json!({}), "photos.recent", json!({"limit": 20})),
    ] {
        s.call(tool, args).await;
        assert_eq!(s.phone().last(t), asked, "{tool}");
    }
    assert!(s.call("set_volume", json!({})).await.is_error);
    // None of them looks at the screen or acts on it.
    assert!(!s.phone().types().iter().any(|t| t.starts_with("agent.")));
}

#[tokio::test]
async fn a_text_and_a_call_say_what_came_of_them() {
    let s = setup();
    assert_eq!(s.call("send_text", json!({"to": "+15551234", "body": "Hi"})).await.text, "Text sent to +15551234.");
    // A phone from before call.dial said whether the call started.
    assert_eq!(
        s.call("call", json!({"number": "+15551234"})).await.text,
        "Asked the phone to call +15551234. It can't say whether the call started: read the screen to check."
    );
    let from_sim = json!({"number": "+15551234", "sim": "1"});
    s.call("call", from_sim.clone()).await.starts("Asked the phone to call +15551234. CalmOS on the phone is too old to pick a SIM");
    let sims = json!([{"slot": 1, "label": "Jio"}, {"slot": 2, "label": "Airtel"}]);
    s.phone().answer("call.dial", json!({"sims": sims, "sim": sims[0], "placed": true}));
    assert_eq!(s.call("call", from_sim).await.text, "Calling +15551234 from SIM 1 (Jio): the call has started.");
    s.phone().answer("call.dial", json!({"sims": sims, "placed": false}));
    let stuck = s.call("call", json!({"number": "+15551234"})).await;
    assert!(stuck.is_error);
    stuck.starts("Asked the phone to call +15551234, but no call started within 4 s.");
}

#[tokio::test]
async fn notifications_are_listed_replied_to_and_acted_on() {
    let s = setup();
    let list = s.call("list_notifications", json!({})).await;
    list.has("key=k1 · WhatsApp · 2 min ago · can reply");
    list.has("buttons: read \"Mark as read\"");
    assert!(list.text.find("k1") < list.text.find("k2"));
    s.phone().forget();
    assert_eq!(s.call("reply_notification", json!({"key": "k1", "text": "Calling now"})).await.text, "Reply sent.");
    assert_eq!(s.phone().types(), ["notif.list", "notif.reply"]);
    s.call("reply_notification", json!({"key": "k2", "text": "x"})).await.has("doesn't take a reply");
    s.call("notification_action", json!({"key": "k1", "action_id": "nope"})).await.has("no button \"nope\"");
}

#[tokio::test]
async fn a_notification_is_dismissed_only_once_the_phone_no_longer_lists_it() {
    let s = setup();
    let gone = s.call("dismiss_notification", json!({"key": "made-up"})).await;
    assert!(gone.is_error);
    gone.starts("No notification has that key now.");
    assert_eq!(s.phone().sent, []);
    let all = notifications(s.deps.host.now());
    s.phone().on("notif.list", move |_, p| {
        let cleared = |item: &&Value| item["key"] == "k2" && p.sent.iter().any(|(_, fields)| fields["key"] == "k2");
        Ok(json!({"items": all.iter().filter(|item| !cleared(item)).collect::<Vec<_>>()}))
    });
    s.call("dismiss_notification", json!({"key": "k1"})).await.starts("Asked the phone to clear it, but it still shows");
    assert_eq!(s.call("dismiss_notification", json!({"key": "k2"})).await.text, "Dismissed.");
    assert_eq!(s.phone().sent.last(), Some(&("notif.dismiss", json!({"key": "k2"}))));
}

#[tokio::test]
async fn card_numbers_stay_with_the_person() {
    let s = setup();
    let refused = s.call("send_text", json!({"to": "+15551234", "body": "It is 4111-1111-1111-1111, exp 12/29"})).await;
    assert!(refused.is_error);
    refused.starts("This step is for the person to do on the phone");
    refused.has("Don't look for another way");
    assert_eq!(s.phone().types(), [""; 0]);
}

#[tokio::test]
async fn a_burst_of_sends_waits_for_the_person() {
    let s = setup();
    let send = async || s.call("send_text", json!({"to": "+15551234", "body": "one more"})).await;
    for _ in 0..20 {
        send().await;
    }
    assert_eq!(s.phone().count("agent.ask"), 0);
    s.phone().allow = false;
    let refused = send().await;
    assert!(refused.is_error);
    refused.starts("Not allowed on the phone.");
    assert_has(&s.phone().last("agent.ask"), json!({"action": "keep sending after 20 messages in a minute"}));
    s.phone().allow = true;
    assert_eq!(send().await.text, "Text sent to +15551234.");
}

#[tokio::test]
async fn lists_read_well() {
    let s = setup();
    let now = s.deps.host.now();
    let thread = json!({"threadId": "7", "address": "+1555", "name": "Mom", "snippet": "See you", "time": now, "unread": true});
    s.phone().answer("sms.threads", json!({"threads": [thread]}));
    assert_eq!(s.call("list_text_threads", json!({})).await.text, "thread_id=7 · Mom (+1555) · just now · unread\n  \"See you\"");
    let messages = json!([
        {"id": "2", "threadId": "7", "address": "+1555", "body": "Later", "time": 2000, "out": true},
        {"id": "1", "threadId": "7", "address": "+1555", "name": "Mom", "body": "Hi", "time": 1000, "out": false},
    ]);
    s.phone().answer("sms.messages", json!({"messages": messages}));
    let read = s.call("read_text_thread", json!({"thread_id": "7"})).await;
    assert!(read.lines()[0].ends_with("Mom: Hi") && read.lines()[1].ends_with("Me: Later"), "{}", read.text);
    let entries = json!([
        {"name": "DCIM", "path": "/sd/DCIM", "dir": true, "size": 0, "modified": 0},
        {"name": "a.pdf", "path": "/sd/a.pdf", "dir": false, "size": 2048, "modified": 0},
    ]);
    s.phone().answer("files.list", json!({"path": "/sd", "entries": entries}));
    let files = s.call("list_files", json!({"path": "/sd"})).await;
    assert_eq!(files.lines()[..2], ["/sd: 2 items", "/sd/DCIM/"]);
    assert!(files.lines()[2].starts_with("/sd/a.pdf · 2.0 KB · "));
    assert_eq!(
        s.call("list_apps", json!({"query": "mail"})).await.text,
        "3 apps:\nGmail (com.google.android.gm)\nMail (com.example.mail)\nMailbox (com.example.mailbox)"
    );
    s.phone().answer("photos.thumb", json!({"data": "AAAA"}));
    let photo = s.call("get_photo", json!({"photo_id": "42"})).await;
    assert_eq!(photo.content[0], Content::Image { bytes: vec![0; 3], mime: "image/jpeg".into() });
}

#[tokio::test]
async fn the_phones_status_says_what_works_and_how_to_turn_on_the_rest() {
    let s = setup();
    s.phone().features = [Feature::Agent, Feature::Device, Feature::Notifications].into();
    let status = s.call("phone_status", json!({})).await;
    for part in [
        "Phone: Pixel 9, connected.",
        "Battery 81%, charging. Ringer normal. Do not disturb off.",
        "Android API 34.",
        "Screen control: on, 1080×2400; screenshots yes.",
        "need a newer CalmOS on the phone",
        "Also works: notifications, Do not disturb and ringing.",
        "- Text messages are off for this computer.",
    ] {
        status.has(part);
    }
    let direct = "Direct tools (set_timer, web_search, directions, create_note, set_value…): yes.";
    let s = setup();
    for (start, line) in [
        (
            json!({"w": 1080, "h": 2412, "sdk": 36, "release": "16", "maker": "OnePlus", "model": "CPH2661", "build": "CPH2661_16.0.0.400"}),
            "Android 16 (API 36), OnePlus CPH2661, build CPH2661_16.0.0.400.",
        ),
        (
            json!({"sdk": 34, "release": "14", "maker": "samsung", "model": "SM-S918B", "build": ""}),
            "Android 14 (API 34), Samsung SM-S918B.",
        ),
        (json!({"sdk": 34, "release": "14", "maker": "Nothing", "model": "Nothing Phone (2)"}), "Android 14 (API 34), Nothing Phone (2)."),
    ] {
        s.phone().answer("agent.start", start);
        s.new_connection();
        let status = s.call("phone_status", json!({})).await;
        assert_eq!(status.lines()[..2], ["Phone: Pixel 9, connected.", line]);
        status.has(direct);
    }
}

#[tokio::test]
async fn unlocking_turns_the_screen_on_and_says_what_is_left() {
    let s = setup();
    let off = s.call("unlock_phone", json!({})).await;
    assert!(off.is_error);
    off.has("The Unlock button is off for this computer");
    off.has("Phone screen");
    s.phone().features.insert(Feature::ScreenWake);
    for (reply, parts) in [
        (json!({"wasOn": false, "locked": true, "asked": true}), vec!["Face unlock may open it", "Never type a PIN"]),
        (json!({"wasOn": false, "locked": false, "asked": true}), vec!["The screen is on."]),
        (json!({"wasOn": true, "locked": false, "asked": false}), vec!["The screen is already on and unlocked."]),
    ] {
        s.phone().answer("screen.wake", reply);
        let said = s.call("unlock_phone", json!({})).await;
        for part in parts {
            said.has(part);
        }
    }
}

#[tokio::test]
async fn an_apk_goes_to_the_phone_for_the_person_to_install() {
    let folder = tempfile::tempdir().unwrap();
    let path = |name: &str| folder.path().join(name).display().to_string();
    std::fs::write(path("app-debug.apk"), vec![1; 2048]).unwrap();
    std::fs::write(path("notes.txt"), "x").unwrap();
    let s = setup();
    s.call("install_app", json!({"path": path("app-debug.apk")})).await.has("App installs from agents are off for this computer");
    s.phone().features.insert(Feature::AgentInstall);
    for (given, said) in [
        ("app.apk".to_owned(), "Give the absolute path to the .apk on this computer.".to_owned()),
        (path("notes.txt"), "Only .apk files can be installed.".to_owned()),
        (path("gone.apk"), format!("There is no file at {}.", path("gone.apk"))),
    ] {
        s.call("install_app", json!({"path": given})).await.starts(&said);
    }
    let sent = s.call("install_app", json!({"path": path("app-debug.apk")})).await;
    assert!(!sent.is_error);
    sent.starts("Sent app-debug.apk (2.0 KB) to Pixel 9. Android's Install screen is up there, and installing is the person's step");
    let fields = json!({"name": "app-debug.apk", "size": 2048, "agent": "Claude Code"});
    assert_eq!(s.phone().files, [("agent.install", fields, path("app-debug.apk"))]);
    s.phone().accept_files = false;
    s.call("install_app", json!({"path": path("app-debug.apk")})).await.starts("Pixel 9 didn't take app-debug.apk.");
}
