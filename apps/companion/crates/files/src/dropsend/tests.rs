use std::sync::atomic::{AtomicBool, Ordering};

use calm_core::Refused;
use calm_core::testing::{Call, FakePhone};
use calm_logic_mirror::drop::{done_notice, drop_result_line};
use calm_mcp_dev::port::{Cable, Ran};
use calm_types::bridge::{DropAppState, PathKind, TransferState};
use tempfile::TempDir;

use super::*;
use crate::testing::{connected, saves_in, stops_when, unheard, until};

const DEV: [Feature; 4] = [Feature::Files, Feature::Agent, Feature::Dev, Feature::DevDrop];
const FILES: [Feature; 1] = [Feature::Files];
const DEV_MODE_HINT: &str = "Turn on Dev Mode in Labs on the phone to install apps by dropping them.";
/// More than may be on its way unacknowledged, so it goes only once the phone takes it.
const BIG: usize = 6 << 20;

type Adb = Box<dyn Fn(&Phone, Vec<String>) -> Option<Ran> + Send + Sync>;

/// What a drop acts on, and what became of it.
struct Phone {
    features: Mutex<Vec<Feature>>,
    /// adb on the cable; one that answers `None` never ends.
    adb: Option<Adb>,
    /// Sends installs over this connection instead of taking them at once.
    wire: Option<Peer>,
    installs: Mutex<Vec<(PathBuf, Fields)>>,
    sending: AtomicBool,
}

impl Phone {
    fn new(features: &[Feature]) -> Self {
        let (installs, sending) = Default::default();
        Self { features: Mutex::new(features.into()), adb: None, wire: None, installs, sending }
    }

    fn cable(adb: impl Fn(&Self, Vec<String>) -> Option<Ran> + Send + Sync + 'static) -> Self {
        Self { adb: Some(Box::new(adb)), ..Self::new(&DEV) }
    }
}

fn success() -> Option<Ran> {
    Some(Ran { ok: true, stdout: "Performing Streamed Install\nSuccess\n".into(), stderr: String::new() })
}

impl DevPhone for Phone {
    fn id(&self) -> String {
        "one".into()
    }

    fn name(&self) -> String {
        "Pixel".into()
    }

    fn path(&self) -> Option<PathKind> {
        None
    }

    fn has(&self, feature: Feature) -> bool {
        lock(&self.features).contains(&feature)
    }

    fn cable(&self) -> Option<Cable> {
        self.adb.is_some().then(|| Cable { bin: "adb".into(), serial: "S1".into() })
    }

    fn send_file<'a>(&'a self, _: &'static str, fields: Fields, path: &'a Path, watch: &'a dyn SendWatch) -> Boxed<'a, bool> {
        lock(&self.installs).push((path.into(), fields));
        Box::pin(async move {
            let Some(peer) = &self.wire else { return true };
            let stream = peer.alloc_stream();
            watch.stream(stream);
            let sending = peer.send_stream(stream, tokio::fs::File::open(path).await.unwrap(), |sent| watch.sent(sent));
            peer.send("dev.install", json!({ "stream": stream }));
            self.sending.store(true, Ordering::Relaxed);
            sending.await.unwrap()
        })
    }
}

impl DevHost for Phone {
    fn adb(&self, _: String, args: Vec<String>, _: Duration) -> Boxed<'static, Ran> {
        let ran = self.adb.as_ref().unwrap()(self, args);
        Box::pin(async move {
            match ran {
                Some(ran) => ran,
                None => std::future::pending().await,
            }
        })
    }
}

struct Here {
    dir: TempDir,
    transfers: Transfers,
    phone: FakePhone,
    drop: DropSending,
}

async fn here() -> Here {
    let dir = tempfile::tempdir().unwrap();
    let (phone, peer) = connected(&["files", "agent", "dev", "devDrop"]).await;
    phone.on_call("file.offer", |call| {
        tokio::spawn(call.collect());
    });
    phone.on("dev.result", |_| {
        Ok(json!({ "state": "installed", "how": "silent", "pkg": "com.example.todo", "label": "Todo", "versionName": "1.4.2", "versionCode": 142 }))
    });
    let transfers = saves_in(dir.path());
    let drop = DropSending::new(peer, transfers.clone(), unheard());
    Here { dir, transfers, phone, drop }
}

impl Here {
    fn file(&self, name: &str, size: usize) -> PathBuf {
        let path = self.dir.path().join(name);
        std::fs::write(&path, vec![1; size]).unwrap();
        path
    }

    fn apk(&self, name: &str, size: usize) -> PathBuf {
        let path = self.dir.path().join(name);
        let mut body = vec![9; size];
        body[..4].copy_from_slice(b"PK\x03\x04");
        std::fs::write(&path, body).unwrap();
        path
    }

    async fn send(&self, paths: impl IntoIterator<Item = PathBuf>, on: &Phone) -> DropResult {
        self.drop.send(paths, on, on).await
    }

    fn progress(&self) -> DropProgress {
        self.drop.progress().unwrap()
    }
}

fn result(sent: usize, failed: usize, skipped: usize) -> DropResult {
    DropResult { sent, failed, skipped, reason: None, cancelled: None, lost: None, apps: None, hint: None }
}

fn app(name: &str, state: DropAppState, label: Option<&str>, version: Option<&str>, why: Option<&str>) -> Vec<DropApp> {
    let [label, version, why] = [label, version, why].map(|text| text.map(Into::into));
    vec![DropApp { name: name.into(), state, label, version, why }]
}

#[tokio::test]
async fn cancel_stops_the_file_going_now_on_the_wire_and_sends_no_more() {
    let here = here().await;
    let files = [here.file("a.txt", 1024), here.file("b.txt", BIG), here.file("c.txt", 1024)];
    let stop = Stop::new();
    let first = here.phone.next("file.offer");
    let cancelling = async {
        first.await;
        // From here on the phone hears of the second.
        let took = stops_when(&here.phone, "file.offer", &stop);
        stop.stopped().await;
        here.drop.cancel();
        took.await.unwrap()
    };
    let phone = Phone::new(&FILES);
    let (got, took) = tokio::join!(here.send(files, &phone), cancelling);
    assert_eq!(got, DropResult { cancelled: Some(true), ..result(1, 2, 0) });
    assert_eq!(took, None);
    assert_eq!(here.phone.waiting("file.offer"), 1);
    assert_eq!(here.transfers.list()[0].reason.as_deref(), Some("you stopped it"));
}

#[tokio::test]
async fn a_phone_that_goes_away_partway_is_told_apart_from_a_stop() {
    let here = here().await;
    here.phone.on_call("file.offer", |call| call.peer.close());
    let files = [here.file("d.txt", BIG), here.file("e.txt", 1024)];
    assert_eq!(here.send(files, &Phone::new(&FILES)).await, DropResult { lost: Some(true), ..result(0, 2, 0) });
    let row = &here.transfers.list()[0];
    assert_eq!((row.state, row.reason.as_deref()), (TransferState::Failed, Some("the phone went away")));
}

#[tokio::test]
async fn the_drop_knows_its_totals_up_front_and_follows_the_file_going_now() {
    let here = here().await;
    let offers: Arc<Mutex<Vec<Call>>> = Arc::default();
    let into = offers.clone();
    here.phone.on_call("file.offer", move |call| lock(&into).push(call));
    let (g, h) = (here.file("g.txt", BIG), here.file("h.txt", BIG));
    let paths = [g.clone(), here.dir.path().into(), h, g];
    let watching = async {
        for (index, name, before) in [(1, "g.txt", 0), (2, "h.txt", BIG as u64)] {
            until("the first of the file", || here.drop.progress().is_some_and(|now| now.done > before)).await;
            // The folder is left out and the repeat counted once.
            let now = here.progress();
            assert_eq!((now.name.as_str(), now.index, now.count, now.size), (name, index, 2, 2 * BIG as u64));
            assert!(now.done < before + BIG as u64, "{}", now.done);
            let call = lock(&offers).remove(0);
            tokio::spawn(call.collect());
        }
    };
    assert!(here.drop.progress().is_none());
    let phone = Phone::new(&FILES);
    let (got, ()) = tokio::join!(here.send(paths, &phone), watching);
    assert_eq!(got, result(2, 0, 1));
}

#[tokio::test]
async fn an_apk_is_installed_through_the_phone_as_the_person() {
    let here = here().await;
    let (path, phone) = (here.apk("todo.apk", 2048), Phone::new(&DEV));
    let got = here.send([path.clone()], &phone).await;
    assert_eq!((here.phone.waiting("file.offer"), here.phone.waiting("agent.start")), (0, 0));
    let installs = lock(&phone.installs).clone();
    let [(sent, fields)] = &installs[..] else { panic!("{installs:?}") };
    assert_eq!(*sent, path);
    let token = &fields["token"];
    assert_eq!(
        Value::Object(fields.clone()),
        json!({ "name": "todo.apk", "size": 2048, "agent": "CalmOS", "person": true, "grant": false, "token": token })
    );
    assert_eq!(here.phone.next("dev.result").await.str("token"), token.as_str());
    let apps = app("todo.apk", DropAppState::Installed, Some("Todo"), Some("1.4.2 (142)"), None);
    assert_eq!(got, DropResult { apps: Some(apps), ..result(0, 0, 0) });
    assert_eq!(done_notice(&got, "Pixel").unwrap().body, "It's on Pixel as a test app.");
}

#[tokio::test]
async fn over_the_cable_it_goes_in_with_adb_and_the_phone_adopts_it() {
    let here = here().await;
    here.phone.on("dev.adopt", |_| Ok(json!({ "pkg": "com.example.todo", "label": "Todo", "versionName": "2.0", "versionCode": 20 })));
    let path = here.apk("todo.apk", 2048);
    let want = format!("-s S1 install -r -t -i com.vkpdeveloper.ftw {}", path.display());
    let phone = Phone::cable(move |_, args| {
        assert_eq!(args.join(" "), want);
        success()
    });
    let got = here.send([path], &phone).await;
    assert!(lock(&phone.installs).is_empty());
    let asked = here.phone.next("dev.adopt").await;
    assert_eq!((asked.str("agent"), asked.bool("person")), (Some("CalmOS"), Some(true)));
    assert!(now_ms() - asked.int("since").unwrap() < 60_000);
    assert_eq!(got.apps, Some(app("todo.apk", DropAppState::Installed, Some("Todo"), Some("2.0 (20)"), None)));
}

#[tokio::test]
async fn a_cable_install_says_what_kept_it_from_being_whole() {
    let old = "adb: failed to install x.apk: Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE: Package signatures do not match newer version]";
    let failed = move |_: &Phone, _| Some(Ran { ok: false, stdout: String::new(), stderr: old.into() });
    let signed = "signed with a different key than the build on the phone";
    let adopting = "it isn't a test app yet; add it under Labs > Dev Mode > Test apps on the phone";
    let cases = [
        (Phone::cable(failed), DropAppState::Failed, signed),
        // The phone won't take it as a test app.
        (Phone::cable(|_, _| success()), DropAppState::Installed, adopting),
    ];
    for (phone, state, why) in cases {
        let here = here().await;
        here.phone.on("dev.adopt", |_| Err(Refused { code: "off".into(), msg: "Dev Mode is off on the phone.".into() }));
        let got = here.send([here.apk("old.apk", 2048)], &phone).await;
        assert_eq!(got.apps, Some(app("old.apk", state, None, None, Some(why))));
    }
}

#[tokio::test]
async fn dev_mode_turned_off_partway_copies_the_apks_after_that() {
    let here = here().await;
    here.phone.on("dev.adopt", |_| Ok(json!({ "pkg": "com.example.one", "label": "One" })));
    let phone = Phone::cable(|phone, _| {
        // The first install is in; the person turns Dev Mode off before the second.
        *lock(&phone.features) = vec![Feature::Files, Feature::Agent];
        success()
    });
    let got = here.send([here.apk("one.apk", 2048), here.apk("two.apk", 2048)], &phone).await;
    let apps = app("one.apk", DropAppState::Installed, Some("One"), None, None);
    assert_eq!(got, DropResult { hint: Some(DEV_MODE_HINT.into()), apps: Some(apps), ..result(1, 0, 0) });
    assert_eq!(here.phone.next("file.offer").await.str("name"), Some("two.apk"));
}

#[tokio::test]
async fn an_apk_is_copied_with_a_hint_without_dev_mode_and_a_file_only_named_so_with_none() {
    for (features, zip, hint) in [(&[Feature::Files, Feature::Agent][..], true, Some(DEV_MODE_HINT)), (&DEV, false, None)] {
        let here = here().await;
        let path = if zip { here.apk("notes.apk", 2048) } else { here.file("notes.apk", 2048) };
        let phone = Phone::new(features);
        assert_eq!(here.send([path], &phone).await, DropResult { hint: hint.map(Into::into), ..result(1, 0, 0) });
        assert!(lock(&phone.installs).is_empty());
    }
    let refused = here().await.send([], &Phone::new(&[])).await;
    assert_eq!(refused.reason.as_deref(), Some("Sending files is off for this computer on the phone."));
}

#[tokio::test]
async fn a_mixed_drop_goes_one_at_a_time_in_order() {
    let here = here().await;
    let order: Arc<Mutex<Vec<&str>>> = Arc::default();
    let (copies, installs) = (order.clone(), order.clone());
    here.phone.on_call("file.offer", move |call| {
        lock(&copies).push("copy");
        tokio::spawn(call.collect());
    });
    here.phone.on("dev.result", move |_| {
        lock(&installs).push("install");
        Ok(json!({ "state": "installed", "label": "Todo" }))
    });
    let paths = [here.file("one.txt", 1024), here.apk("mixed.apk", 2048), here.file("two.txt", 1024)];
    let got = here.send(paths, &Phone::new(&DEV)).await;
    until("the last copy", || lock(&order).len() == 3).await;
    assert_eq!(*lock(&order), ["copy", "install", "copy"]);
    assert_eq!(drop_result_line(&got, "Pixel"), "Installed Todo. Sent 2 files to Pixel");
}

#[tokio::test]
async fn the_card_follows_the_app_on_the_wire_and_stop_cancels_its_stream() {
    let here = here().await;
    let phone = Phone { wire: Some(here.drop.0.peer.clone()), ..Phone::new(&DEV) };
    let stopping = async {
        until("the install goes", || phone.sending.load(Ordering::Relaxed)).await;
        until("the first of it", || here.drop.progress().is_some_and(|now| now.done > 0)).await;
        let now = here.progress();
        assert_eq!((now.name.as_str(), now.index, now.count, now.size), ("big.apk", 1, 2, BIG as u64 + 2048));
        assert_eq!((now.install, now.installing), (Some(true), None));
        assert!(now.done < BIG as u64, "{}", now.done);
        here.drop.cancel();
    };
    let paths = [here.apk("big.apk", BIG), here.apk("next.apk", 2048)];
    let (got, ()) = tokio::join!(here.send(paths, &phone), stopping);
    assert_eq!(got, DropResult { cancelled: Some(true), ..result(0, 2, 0) });
    assert_eq!(lock(&phone.installs).len(), 1);
}

#[tokio::test]
async fn stop_while_it_installs_stops_waiting_and_leaves_the_install_alone() {
    let cases = [
        ("dev.result", Phone::new(&DEV)),
        ("dev.adopt", Phone::cable(|_, _| success())),
        // adb itself never ends.
        ("", Phone::cable(|_, _| None)),
    ];
    for (waits_on, phone) in cases {
        let here = here().await;
        here.phone.on_call(waits_on, |_| {});
        let stopping = async {
            until("the install", || here.drop.progress().is_some_and(|now| now.installing == Some(true))).await;
            if !waits_on.is_empty() {
                here.phone.next(waits_on).await;
            }
            assert_eq!(here.progress().done, 2048);
            here.drop.cancel();
        };
        let paths = [here.apk("wait.apk", 2048), here.file("after.txt", 1024)];
        let (got, ()) = tokio::join!(here.send(paths, &phone), stopping);
        let apps = app("wait.apk", DropAppState::Stopped, None, None, None);
        assert_eq!(got, DropResult { cancelled: Some(true), apps: Some(apps), ..result(0, 1, 0) }, "{waits_on}");
        assert!(done_notice(&got, "Pixel").is_none());
    }
}
