use super::*;
use crate::testing::{FakeLink, FakePeer, FakeSoundHost, Scratch, until};

/// Loads the pipe source by reading the pipe into `heard`, as PulseAudio would.
const PACTL: &str = r#"case "$1 $2" in
"load-module module-pipe-source") (cat "${4#file=}" > "$root/heard") > /dev/null 2>&1 & echo 42;;
"list short") printf '7\tmodule-pipe-source\tsource_name=calmos_phone_mic file=/x\n8\tmodule-null-sink\tsink_name=other\n';;
esac"#;

struct Bench {
    dir: Scratch,
    peer: Arc<FakePeer>,
    phone: Phone,
    link: Link,
    host: Arc<FakeSoundHost>,
    mic: PhoneMic,
}

fn bench(os: OsName) -> Bench {
    let dir = Scratch::new();
    let peer = FakePeer::new(1);
    let host = FakeSoundHost::new();
    let mic = PhoneMic::new(Computer::fake(os, &dir), host.clone());
    Bench { phone: peer.clone(), link: FakeLink::of(&peer, &[Feature::Mic]), dir, peer, host, mic }
}

fn heard(dir: &Scratch) -> Vec<u8> {
    std::fs::read(dir.join("heard")).unwrap_or_default()
}

#[tokio::test]
async fn linux_plays_the_phone_into_a_pipe_source_and_unloads_it_after() {
    let b = bench(OsName::Linux);
    b.dir.tool("mkfifo", r#"mkfifo "$@""#);
    b.dir.tool("pactl", PACTL);
    b.mic.start(&b.link, &b.phone, &json!({ "id": 3, "stream": 7, "hold": true }));
    assert!(b.mic.active() && b.mic.busy_with(&b.phone));
    // Sound that comes before the input is there is played once it is.
    b.peer.feed(7, b"early ");
    until("the answer", || !b.peer.heard().is_empty()).await;
    assert_eq!(b.peer.heard(), [json!({ "re": 3, "fields": { "device": "CalmOS Phone Mic" } })]);
    assert_eq!(*lock(&b.host.notices), ["Nord 6 is your mic: Pick “CalmOS Phone Mic” as the input in any app"]);
    b.peer.feed(7, b"later");
    until("the sound", || heard(&b.dir) == b"early later").await;

    b.mic.on_message(&b.phone, &json!({ "t": "mic.state", "hold": false }));
    assert!(!b.mic.status().hold && b.mic.status().active);
    // Another phone's stop is not this one's.
    let other: Phone = FakePeer::new(2);
    b.mic.on_message(&other, &json!({ "t": "mic.stop" }));
    assert!(b.mic.active());
    b.mic.stop(true);
    assert!(!b.mic.active() && b.peer.heard_t("mic.stop"));
    until("the unload", || b.dir.log().contains(&"pactl unload-module 42".to_owned())).await;
}

#[tokio::test]
async fn what_the_computer_refuses_reaches_the_phone() {
    let b = bench(OsName::Linux);
    b.dir.tool("mkfifo", r#"mkfifo "$@""#);
    b.dir.tool("pactl", "echo 'Connection refused' >&2; exit 1");
    b.mic.start(&b.link, &b.phone, &json!({ "id": 3, "stream": 7 }));
    until("the refusal", || !b.mic.active()).await;
    assert_eq!(b.peer.heard(), [json!({ "re": 3, "code": "failed", "msg": "Connection refused" })]);
    assert!(lock(&b.peer.streams).is_empty());
}

#[tokio::test]
async fn a_mac_needs_the_driver_first_and_feeds_its_helper() {
    let b = bench(OsName::Darwin);
    let start = json!({ "id": 3, "stream": 7 });
    b.mic.start(&b.link, &b.phone, &start);
    assert_eq!(b.peer.heard()[0]["msg"], "Set up the phone mic in CalmOS Settings on the Mac first");
    assert!(!b.mic.status().can_install);

    b.dir.put("native/calmos_mic/install-mac.sh", "");
    b.dir.put(&format!("native/calmos_mic/{MAC_DRIVER}"), "");
    assert!(b.mic.install().await.ok);
    assert!(lock(&b.host.admin)[0][1].ends_with("CalmOSPhoneMic.driver"));

    b.dir.put(&format!("hal/{MAC_DRIVER}"), "");
    b.dir.put("native/calmos_mic/calmos-mic-feed", "");
    assert!(b.mic.status().ready);
    b.dir.tool("calmos-mic-feed", r#"echo ready; cat > "$root/heard""#);
    b.mic.start(&b.link, &b.phone, &start);
    until("the answer", || b.peer.heard().len() == 2).await;
    b.peer.feed(7, b"hello");
    until("the sound", || heard(&b.dir) == b"hello").await;
    b.peer.end(7, true);
    assert!(!b.mic.active());
    assert_eq!(b.dir.log(), ["calmos-mic-feed CalmOSPhoneMic_2_UID"]);

    b.dir.tool("calmos-mic-feed", "echo 'warming up' >&2; echo 'No such device' >&2; exit 1");
    b.mic.start(&b.link, &b.phone, &start);
    until("the refusal", || b.peer.heard().len() == 3).await;
    assert_eq!(b.peer.heard()[2], json!({ "re": 3, "code": "failed", "msg": "No such device" }));
}

#[tokio::test]
async fn the_toggle_asks_the_phone_and_says_what_is_missing() {
    let b = bench(OsName::Linux);
    let off = FakeLink::of(&b.peer, &[]);
    assert_eq!(b.mic.ask(Some(&off), true).await.error.unwrap(), "Turn on “Use the phone as a mic” for this computer on the phone");
    b.peer.answer("mic.ask", json!({ "pending": true }));
    assert_eq!(b.mic.ask(Some(&b.link), true).await, Toggled { on: false, pending: Some(true), error: None });
    b.peer.refuse("mic.ask", "Locked");
    assert_eq!(b.mic.ask(Some(&b.link), true).await.error.unwrap(), "Locked");
}

#[tokio::test]
async fn cleanup_unloads_only_its_own_source() {
    let b = bench(OsName::Linux);
    b.dir.tool("pactl", PACTL);
    b.mic.cleanup().await;
    assert_eq!(b.dir.log(), ["pactl list short modules", "pactl unload-module 7"]);
}
