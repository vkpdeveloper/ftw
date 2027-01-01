use super::*;
use crate::testing::{FakeLink, FakePeer, FakeSoundHost, Scratch, until};

const PACTL: &str = r#"case "$*" in
get-default-sink) echo speakers;;
load-module*) echo 42;;
"list short sink-inputs") printf '5\t0\tx\n8\t0\ty\n';;
"list short modules") printf '7\tmodule-null-sink\tsink_name=calmos_phone\n';;
esac"#;

/// Two whole chunks of sound, then quiet.
const PAREC: &str = "head -c 7680 /dev/zero | tr '\\0' 'A'; exec sleep 5";

struct Bench {
    dir: Scratch,
    peer: Arc<FakePeer>,
    phone: Phone,
    link: Link,
    host: Arc<FakeSoundHost>,
    headset: PhoneHeadset,
}

fn bench(os: OsName) -> Bench {
    let dir = Scratch::new();
    let peer = FakePeer::new(1);
    let host = FakeSoundHost::new();
    let headset = PhoneHeadset::new(Computer::fake(os, &dir), host.clone());
    dir.tool("pactl", PACTL);
    dir.tool("parec", PAREC);
    dir.tool("playerctl", "");
    Bench { phone: peer.clone(), link: FakeLink::of(&peer, &[Feature::Headset]), dir, peer, host, headset }
}

#[tokio::test]
async fn linux_makes_the_phone_the_output_and_puts_the_speakers_back() {
    let b = bench(OsName::Linux);
    // Sound that keeps coming, so some is left once the phone plays.
    b.dir.tool("parec", "while head -c 3840 /dev/zero | tr '\\0' 'A'; do sleep 0.02; done");
    let both = tokio::join!(b.headset.start(Some(&b.link), true), b.headset.start(Some(&b.link), true));
    assert_eq!(both, (Ok(()), Ok(())));
    assert_eq!(b.peer.heard(), [json!({ "t": "headset.start", "params": headset_start_params(9) })]);
    assert_eq!(*lock(&b.host.notices), ["This computer’s sound plays on Nord 6: “CalmOS Phone” is the output while it does"]);
    until("the sound", || lock(&b.peer.sound).len() >= 2 * HEADSET_CHUNK_BYTES).await;
    assert!(lock(&b.peer.sound).iter().all(|byte| *byte == b'A'));

    // A call: what plays pauses, nothing goes to the phone, and it plays again after.
    b.headset.on_message(&b.phone, &json!({ "t": "headset.call", "active": true }));
    assert!(b.headset.calling());
    until("the pause", || b.dir.log().contains(&"playerctl --all-players pause".to_owned())).await;
    tokio::time::sleep(Duration::from_millis(50)).await;
    b.headset.on_message(&b.phone, &json!({ "t": "headset.call", "active": false }));
    until("the resume", || b.dir.log().contains(&"playerctl play".to_owned())).await;

    b.headset.shutdown().await;
    assert!(!b.headset.active() && b.peer.heard_t("headset.stop"));
    let log = b.dir.log();
    let put_back = [
        "pactl set-default-sink speakers",
        "pactl list short sink-inputs",
        "pactl move-sink-input 5 speakers",
        "pactl move-sink-input 8 speakers",
        "pactl unload-module 42",
    ];
    assert_eq!(log[log.len() - 5..], put_back);
}

#[tokio::test]
async fn sound_waiting_on_the_link_is_dropped_not_delayed() {
    let b = bench(OsName::Linux);
    b.dir.tool("parec", "while head -c 3840 /dev/zero | tr '\\0' 'A'; do sleep 0.01; done");
    *lock(&b.peer.pending) = HEADSET_MAX_QUEUED_BYTES + 1;
    b.headset.start(Some(&b.link), true).await.unwrap();
    tokio::time::sleep(Duration::from_millis(100)).await;
    assert!(lock(&b.peer.sound).is_empty());
    *lock(&b.peer.pending) = 0;
    until("the sound", || !lock(&b.peer.sound).is_empty()).await;
}

#[tokio::test]
async fn a_long_silence_stays_here_and_sound_comes_back_after_one_silent_chunk() {
    let b = bench(OsName::Linux);
    // Once the phone plays: 3 s of silence, then a chunk of sound.
    let silence = "until [ -e \"$root/play\" ]; do sleep 0.01; done; head -c 576000 /dev/zero";
    b.dir.tool("parec", &format!("{silence}; head -c 3840 /dev/zero | tr '\\0' 'A'; exec sleep 5"));
    b.headset.start(Some(&b.link), true).await.unwrap();
    b.dir.put("play", "");
    until("the sound", || lock(&b.peer.sound).ends_with(b"A")).await;
    let sent = lock(&b.peer.sound).clone();
    let (silent, sound) = sent.split_at(101 * HEADSET_CHUNK_BYTES);
    assert!(silent.iter().all(|byte| *byte == 0));
    assert_eq!(sound, [b'A'; HEADSET_CHUNK_BYTES]);
}

#[tokio::test]
async fn a_phone_that_refuses_or_a_recorder_that_quits_leaves_the_speakers_as_they_were() {
    let b = bench(OsName::Linux);
    b.peer.refuse("headset.start", "No earbuds");
    assert_eq!(b.headset.start(Some(&b.link), true).await, Err("No earbuds".to_owned()));
    assert_eq!(b.dir.log().last().unwrap(), "pactl unload-module 42");
    assert!(!b.headset.active());

    b.peer.answer("headset.start", json!({}));
    b.dir.tool("parec", "sleep 0.3; echo 'Stream error' >&2; exit 1");
    b.headset.start(Some(&b.link), true).await.unwrap();
    until("the end", || !b.headset.active()).await;
    assert_eq!(lock(&b.host.notices).last().unwrap(), "Phone headset stopped: Stream error");
    until("the unload", || b.dir.log().iter().filter(|line| *line == "pactl unload-module 42").count() == 2).await;
}

#[tokio::test]
async fn the_mac_asks_for_the_microphone_and_opens_its_pane_only_when_pressed() {
    let b = bench(OsName::Darwin);
    assert!(!b.headset.can_start(Some(&b.link)));
    b.dir.put(&format!("hal/{MAC_OUT_DRIVER}"), "");
    b.dir.put("native/calmos_mic/calmos-phone-tap", "");
    b.dir.tool("calmos-phone-tap", "echo ready >&2; head -c 5000000 /dev/zero; cat > /dev/null; echo restored >> \"$root/log\"");
    assert!(b.headset.can_start(Some(&b.link)));

    *lock(&b.host.access) = MacRecordAccess::NotDetermined;
    let refused = b.headset.start(Some(&b.link), false).await.unwrap_err();
    assert!(refused.starts_with("Allow CalmOS under Privacy & Security > Microphone"));
    assert!(lock(&b.host.opened).is_empty());
    *lock(&b.host.access) = MacRecordAccess::Denied;
    b.headset.start(Some(&b.link), true).await.unwrap_err();
    assert_eq!(*lock(&b.host.opened), [MICROPHONE_PANE]);

    *lock(&b.host.access) = MacRecordAccess::Granted;
    b.headset.start(Some(&b.link), true).await.unwrap();
    b.headset.shutdown().await;
    assert_eq!(b.dir.log(), ["calmos-phone-tap CalmOSPhone_2_UID --switch CalmOSPhone_UID", "restored"]);
}

#[tokio::test]
async fn the_phones_tile_and_its_switch() {
    let b = bench(OsName::Linux);
    let off = FakeLink::of(&b.peer, &[]);
    b.headset.ask(&off, &b.phone, &json!({ "id": 4, "on": true })).await;
    let why = "Turn on “Play the computer’s sound” for this computer on the phone";
    assert_eq!(b.peer.heard(), [json!({ "re": 4, "code": "unsupported", "msg": why })]);
    let row = b.headset.status(true, Some(&off)).checks.pop().unwrap();
    assert_eq!((row.label.as_str(), row.ok), ("Allowed on Nord 6", false));
    assert!(row.detail.unwrap().contains("Settings > Computers on the phone"));
    assert_eq!(b.headset.status(true, None).checks.len(), 2);

    b.headset.ask(&b.link, &b.phone, &json!({ "id": 5 })).await;
    assert_eq!(b.peer.heard().last().unwrap(), &json!({ "re": 5, "fields": { "on": true } }));
    b.headset.ask(&b.link, &b.phone, &json!({ "id": 6, "on": false })).await;
    assert!(!b.headset.active());
    b.headset.cleanup().await;
    assert!(b.dir.log().contains(&"pactl unload-module 7".to_owned()));
}
