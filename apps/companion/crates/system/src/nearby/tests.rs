use calm_types::bridge::{NearbyRange, PathKind};

use serde_json::Value;

use super::*;
use crate::fakes::{FakeApp, FakeMachine, FakePeer, FakeSafe, TempDir, hex, refused};
use crate::proximity::{EPOCH_MS, beacon_token};

const KEY: [u8; 32] = [7; 32];

struct Setup {
    dir: TempDir,
    app: Arc<FakeApp>,
    machine: Arc<FakeMachine>,
    nearby: Arc<Nearby>,
}

fn setup(os: OsName, edit: impl FnOnce(&mut Settings)) -> Setup {
    let (dir, app, machine) = (TempDir::new(), FakeApp::new(edit), Arc::new(FakeMachine::default()));
    let nearby = build(&dir, &app, &machine, os);
    Setup { dir, app, machine, nearby }
}

fn build(dir: &TempDir, app: &Arc<FakeApp>, machine: &Arc<FakeMachine>, os: OsName) -> Arc<Nearby> {
    let tools = Tools::new(&["bluetoothctl", "busctl", "loginctl"], false);
    let remote = Arc::new(Remote::new(machine.clone(), os, tools.clone()));
    Nearby::new(app.clone(), machine.clone(), remote, Profile::new(dir.path()), Some(Arc::new(FakeSafe)), os, &tools)
}

fn phone(service: bool) -> Arc<FakePeer> {
    FakePeer::new(move |t, _| match t {
        "proximity.key" if service => Ok(json!({ "key": to_b64(KEY), "service": "ca1e" })),
        "proximity.key" => Ok(json!({ "key": to_b64(KEY) })),
        _ => Err(refused("unexpected")),
    })
}

async fn seconds(n: u64) {
    sleep(Duration::from_secs(n)).await;
}

impl Setup {
    /// The beacon as the phone sends it now.
    fn advert(&self, rssi: i32) -> String {
        format!("ADV ffff {} {rssi}", hex(&beacon_token(&KEY, self.machine.now() / EPOCH_MS)))
    }
    fn say(&self, line: &str) {
        lock(&self.machine.spawned).last().unwrap().say(line);
    }
    fn scanners(&self) -> usize {
        lock(&self.machine.spawned).len()
    }
    fn scanning(&self) -> bool {
        lock(&self.machine.spawned).last().is_some_and(crate::fakes::Spawned::running)
    }
}

#[tokio::test(start_paused = true)]
async fn a_key_is_asked_for_once_a_session_and_kept_sealed_for_the_next_run() {
    let s = setup(OsName::Darwin, |_| {});
    let peer = phone(true);
    s.app.phone(&[Feature::Proximity], Some((1, peer.clone(), PathKind::Lan)));
    s.nearby.start();
    seconds(40).await;
    assert_eq!(peer.asked(), ["proximity.key"]);
    // Connected, with no lock or unlock waiting: nothing listens.
    assert_eq!(s.scanners(), 0);
    assert_eq!(s.nearby.status().state, NearbyKind::Listening);

    s.nearby.key_changed("nord");
    seconds(1).await;
    assert_eq!(peer.asked().len(), 2);

    // Read back as Electron wrote it: keys, offsets and tagged, the key sealed.
    let saved: Value = Profile::new(s.dir.path()).read_json(FILE);
    let sealed = to_b64(FakeSafe.seal(&to_b64(KEY)).unwrap());
    assert_eq!(saved, json!({ "keys": { "nord": sealed }, "offsets": { "nord": 0 }, "tagged": ["nord"] }));
    s.nearby.stop();
    s.app.phone(&[], None);
    let next = build(&s.dir, &s.app, &s.machine, OsName::Darwin);
    next.start();
    seconds(3).await;
    assert!(lock(&s.machine.spawned)[0].argv[4].contains("var SERVICE = 'ca1e'"));

    // Its hello stops listing proximity: the key goes.
    s.app.phone(&[Feature::Device], Some((2, peer, PathKind::Lan)));
    next.poke();
    seconds(1).await;
    assert_eq!(next.status().state, NearbyKind::PhoneOff);
    assert_eq!(Profile::new(s.dir.path()).read_json::<Value>(FILE)["keys"], json!({}));
    assert!(!s.scanning());
}

#[tokio::test(start_paused = true)]
async fn a_phone_that_comes_back_in_range_is_dialled_at_once() {
    let s = setup(OsName::Darwin, |_| {});
    s.app.phone(&[Feature::Proximity], Some((1, phone(false), PathKind::Lan)));
    s.nearby.start();
    seconds(3).await;
    s.app.phone(&[Feature::Proximity], None);
    s.nearby.poke();
    seconds(1).await;
    let argv = lock(&s.machine.spawned)[0].argv.clone();
    assert!(argv[4].contains("var BURST = true") && argv[4].contains("var SERVICE = ''"));
    // Before it is ready, nothing it says counts.
    s.say(&s.advert(-50));
    s.say("READY");
    seconds(1).await;
    assert!(lock(&s.app.kicks).is_empty() && s.nearby.close_at("nord").is_none());
    s.say(&s.advert(-70));
    s.say(&s.advert(-60));
    seconds(1).await;
    assert_eq!(*lock(&s.app.kicks), ["nord"]);
    assert!(s.nearby.status().near);
    assert_eq!(s.nearby.close_at("nord"), Some(s.machine.now() - 1000));
}

#[tokio::test(start_paused = true)]
async fn walking_away_locks_once() {
    let s = setup(OsName::Darwin, |settings| {
        settings.nearby_lock = true;
        settings.nearby_range = NearbyRange::Room;
    });
    s.machine.answers(&["osascript"], "");
    s.app.phone(&[Feature::Proximity], Some((1, phone(true), PathKind::Lan)));
    *lock(&s.app.idle) = Duration::from_mins(5);
    s.nearby.start();
    seconds(5).await;
    s.say("READY");
    let heartbeat = async |n: u64| {
        for _ in 0..n {
            seconds(2).await;
            s.say("TICK");
        }
    };
    for _ in 0..20 {
        heartbeat(1).await;
        s.say(&s.advert(-60));
    }
    assert!(s.machine.ran().is_empty());
    heartbeat(13).await;
    assert!(s.machine.ran().is_empty());
    heartbeat(30).await;
    let ran = s.machine.ran();
    assert_eq!(ran.len(), 1);
    assert!(ran[0][4].contains("SACLockScreenImmediate"));

    // Back, then gone while the scanner had died: silence proves nothing.
    s.say(&s.advert(-60));
    seconds(60).await;
    assert_eq!(s.machine.ran().len(), 1);
}

#[tokio::test(start_paused = true)]
async fn on_linux_bluez_is_polled_and_says_when_bluetooth_is_off() {
    let s = setup(OsName::Linux, |_| {});
    let bluez = |powered: bool| json!({ "data": [{ "/org/bluez/hci0": { "org.bluez.Adapter1": { "Powered": { "data": powered } } } }] });
    s.machine.answers(&["busctl"], &bluez(false).to_string());
    s.app.phone(&[Feature::Proximity], Some((1, phone(true), PathKind::Lan)));
    s.nearby.start();
    seconds(3).await;
    s.nearby.watch_for_unlock(true);
    seconds(4).await;
    assert_eq!(lock(&s.machine.spawned)[0].typed.try_recv().unwrap(), scan_commands());
    let status = s.nearby.status();
    assert_eq!((status.state, status.reason.as_deref()), (NearbyKind::Blocked, Some("Bluetooth is off on this computer")));
    s.machine.answers(&["busctl"], &bluez(true).to_string());
    seconds(4).await;
    assert_eq!(s.nearby.status().state, NearbyKind::Listening);
    s.nearby.watch_for_unlock(false);
    seconds(1).await;
    assert!(!s.scanning());
}

#[tokio::test(start_paused = true)]
async fn on_linux_the_radio_rests_between_bursts_while_the_phone_is_away() {
    let s = setup(OsName::Linux, |_| {});
    let bluez = |powered: bool| {
        let token = beacon_token(&KEY, s.machine.now() / EPOCH_MS);
        let adapter = json!({ "org.bluez.Adapter1": { "Powered": { "data": powered } } });
        let beacon = json!({ "RSSI": { "data": -60 }, "ManufacturerData": { "data": { "65535": { "data": token } } } });
        json!({ "data": [{ "/org/bluez/hci0": adapter, "/org/bluez/hci0/dev_AA": { "org.bluez.Device1": beacon } }] }).to_string()
    };
    let typed = || {
        let mut text = String::new();
        while let Ok(bytes) = lock(&s.machine.spawned).last_mut().unwrap().typed.try_recv() {
            text.push_str(std::str::from_utf8(&bytes).unwrap());
        }
        text
    };
    let looks = || s.machine.ran().len();
    s.machine.answers(&["busctl"], &bluez(true));
    s.app.phone(&[Feature::Proximity], Some((1, phone(true), PathKind::Lan)));
    s.nearby.start();
    seconds(3).await;
    s.app.phone(&[Feature::Proximity], None);
    s.nearby.poke();
    // Half a second off from here on, so no look falls on the edge of a count.
    sleep(Duration::from_millis(2500)).await;
    assert_eq!((typed().into_bytes(), looks()), (scan_commands(), 0));
    seconds(1).await;
    assert_eq!((typed().as_str(), looks()), ("scan off\n", 1));
    assert_eq!(*lock(&s.app.kicks), ["nord"]);
    seconds(9).await;
    assert_eq!((typed().as_str(), looks()), ("scan on\n", 1));
    // Five bursts a minute, and never silent for so long that the scanner counts as dead.
    for _ in 0..60 {
        seconds(1).await;
        assert!(s.machine.now() - lock(&s.nearby.state).last_heard < 12_000);
    }
    assert_eq!((typed().as_str(), looks()), ("scan off\nscan on\n".repeat(5).as_str(), 6));

    s.machine.answers(&["busctl"], &bluez(false));
    seconds(3).await;
    assert_eq!((s.nearby.status().state, looks()), (NearbyKind::Blocked, 7));
    seconds(60).await;
    assert_eq!(looks(), 9);

    // The walk-away lock needs every reading: another scanner, which never rests.
    s.machine.answers(&["busctl"], &bluez(true));
    s.app.edit_settings(Box::new(|settings| settings.nearby_lock = true));
    s.nearby.poke();
    seconds(31).await;
    assert_eq!((s.scanners(), typed().into_bytes(), looks()), (2, scan_commands(), 20));
}

#[tokio::test(start_paused = true)]
async fn with_no_key_it_looks_again_only_when_poked_or_to_ask_for_one_again() {
    let s = setup(OsName::Darwin, |_| {});
    *lock(&s.app.offers) = vec![Feature::Remote];
    s.app.phone(&[Feature::Device], Some((1, phone(true), PathKind::Lan)));
    s.nearby.start();
    seconds(3).await;
    s.app.edit_settings(Box::new(|settings| settings.phone_remote = false));
    seconds(60).await;
    assert!(lock(&s.app.hellos).is_empty());
    s.nearby.poke();
    seconds(1).await;
    assert_eq!(*lock(&s.app.hellos), ["nord"]);

    let busy = FakePeer::new(|_, _| Err(refused("busy")));
    s.app.phone(&[Feature::Proximity], Some((2, busy.clone(), PathKind::Lan)));
    s.nearby.poke();
    seconds(40).await;
    assert_eq!(busy.asked().len(), 3);
}

fn scan_commands() -> Vec<u8> {
    b"menu scan\ntransport le\nduplicate-data on\nback\nscan on\n".to_vec()
}

#[tokio::test(start_paused = true)]
async fn a_scanner_that_keeps_ending_is_started_less_and_less() {
    let s = setup(OsName::Win32, |settings| settings.nearby_lock = true);
    s.app.phone(&[Feature::Proximity], Some((1, phone(true), PathKind::Lan)));
    s.nearby.start();
    seconds(3).await;
    let end = || lock(&s.machine.spawned).last_mut().unwrap().print = None;
    for (after, scanners) in [(4, 1), (2, 2)] {
        end();
        seconds(after).await;
        assert_eq!(s.scanners(), scanners);
    }
    end();
    seconds(9).await;
    assert_eq!(s.scanners(), 2);
    seconds(2).await;
    assert_eq!(s.scanners(), 3);
    // One that listened is started again soon.
    s.say("READY");
    seconds(1).await;
    end();
    seconds(6).await;
    assert_eq!(s.scanners(), 4);
}

#[tokio::test(start_paused = true)]
async fn the_hello_follows_the_remote_switch() {
    let s = setup(OsName::Linux, |_| {});
    *lock(&s.app.offers) = vec![Feature::Files, Feature::Remote, Feature::Proximity];
    s.app.phone(&[Feature::Device], Some((1, phone(true), PathKind::Lan)));
    s.nearby.start();
    s.app.edit_settings(Box::new(|settings| settings.phone_remote = false));
    assert_eq!(s.nearby.features(), [Feature::Files, Feature::Proximity]);
    s.nearby.poke();
    seconds(20).await;
    assert_eq!(*lock(&s.app.hellos), ["nord"]);

    let remote = Arc::new(Remote::new(s.machine.clone(), OsName::Linux, Tools::default()));
    let bare = Nearby::new(s.app.clone(), s.machine.clone(), remote, Profile::new(s.dir.path()), None, OsName::Linux, &Tools::default());
    assert_eq!(bare.features(), [Feature::Files]);
    assert_eq!(bare.status().state, NearbyKind::Unsupported);
}
