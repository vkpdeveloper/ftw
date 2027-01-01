use std::fs;
use std::os::unix::fs::{MetadataExt, PermissionsExt};
use std::path::Path;
use std::sync::atomic::{AtomicBool, Ordering};

use calm_types::bridge::{PathKind, Refused};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::UnixStream;

use super::signed::{keychain_payload, unlock_payload};
use super::*;
use crate::fakes::{FakeApp, FakeMachine, FakePeer, FakeSafe, PhoneKey, TempDir, refused};
use crate::machine::Done;
use crate::random;
use crate::remote::{Remote, Tools};

const PASSWORD: &str = "correct horse ✓";
const COMPUTER: &str = "0123456789abcdef";
const ALL: [Feature; 3] = [Feature::Unlock, Feature::LoginKeychain, Feature::Sudo];

/// The phone's half: its keys, and the key to the password it was given.
struct Nord {
    quiet: PhoneKey,
    approve: PhoneKey,
    k: Mutex<Value>,
    /// Signs with the approval key though asked quietly, or the other way round.
    other_key: AtomicBool,
    refuses: Mutex<Option<Refused>>,
}

impl Nord {
    fn answer(&self, t: &str, params: &Value) -> Result<Value, Refused> {
        let text = |name: &str| params[name].as_str().unwrap_or_default();
        if let Some(refused) = lock(&self.refuses).clone() {
            return Err(refused);
        }
        let k = lock(&self.k).clone();
        Ok(match t {
            "unlock.setup" => {
                *lock(&self.k) = params["k"].clone();
                json!({ "unlockKey": self.quiet.spki(), "approveKey": self.approve.spki() })
            }
            "unlock.ping" | "unlock.forget" => json!({}),
            "unlock.ask" => {
                let approve = params["askFirst"] == true || self.other_key.load(Ordering::Relaxed);
                let payload = unlock_payload(text("nonce"), COMPUTER, params["t"].as_i64().unwrap());
                let (name, key) = if approve { ("approve", &self.approve) } else { ("quiet", &self.quiet) };
                json!({ "key": name, "sig": key.sign(&payload), "k": k })
            }
            "unlock.keychain" => json!({ "sig": self.approve.sign(&keychain_payload(text("nonce"), COMPUTER)), "k": k }),
            "sudo.key" => json!({ "key": self.approve.spki() }),
            "sudo.ask" => {
                json!({ "sig": self.approve.sign(&["calmos-sudo-v1", text("nonce"), text("user"), text("host"), text("command")].join("\n")) })
            }
            "unlock.auth" => {
                let payload = ["calmos-auth-v1", text("nonce"), text("user"), text("host"), text("right"), text("client")].join("\n");
                json!({ "sig": self.approve.sign(&payload), "k": k })
            }
            _ => return Err(refused("unexpected")),
        })
    }
}

struct Setup {
    dir: TempDir,
    app: Arc<FakeApp>,
    machine: Arc<FakeMachine>,
    nord: Arc<Nord>,
    peer: Arc<FakePeer>,
    nearby: Arc<Nearby>,
    unlock: Arc<PhoneUnlock>,
}

/// A computer with every native part, and "Nord 6" connected over the cable.
fn setup(os: OsName) -> Setup {
    let (dir, app, machine) = (TempDir::new(), FakeApp::new(|_| {}), Arc::new(FakeMachine::default()));
    *lock(&machine.locked) = Some(false);
    let nord = Arc::new(Nord {
        quiet: PhoneKey::new(),
        approve: PhoneKey::new(),
        k: Mutex::default(),
        other_key: AtomicBool::new(false),
        refuses: Mutex::default(),
    });
    let phone = nord.clone();
    let peer = FakePeer::new(move |t, params| phone.answer(t, params));
    app.phone(&ALL, Some((1, peer.clone(), PathKind::Usb)));

    let native = dir.path().join("native");
    fs::create_dir(&native).unwrap();
    for part in [
        "calmos-keys",
        "calmos-keychain",
        "calmos-auth-key",
        "pam_calmos.so",
        "pam_calmos.so.2",
        "install-mac.sh",
        "install-linux.sh",
        "uninstall-mac.sh",
        "uninstall-linux.sh",
        "CalmOSAuth.bundle",
        "install-mac-auth.sh",
        "uninstall-mac-auth.sh",
    ] {
        fs::write(native.join(part), "").unwrap();
    }
    machine.answers(&["osascript", "-l", "JavaScript"], "OK\n");
    machine.answers(&["osascript", "-e"], "");
    machine.answers(&["pkexec"], "");
    machine.answers(&[&native.join("calmos-keys").to_string_lossy()], "");
    machine.answers(&[&native.join("calmos-keychain").to_string_lossy()], "");

    let tools = Tools::default();
    let remote = Arc::new(Remote::new(machine.clone(), os, tools.clone()));
    let nearby = Nearby::new(app.clone(), machine.clone(), remote, Profile::new(dir.path()), None, os, &tools);
    let unlock = build(&dir, &app, &machine, &nearby, os, false);
    Setup { dir, app, machine, nord, peer, nearby, unlock }
}

fn build(dir: &TempDir, app: &Arc<FakeApp>, machine: &Arc<FakeMachine>, nearby: &Arc<Nearby>, os: OsName, check: bool) -> Arc<PhoneUnlock> {
    let place = Place {
        os,
        user: "vaibhav".into(),
        socket: dir.path().join("run/calmos-pam.sock"),
        native: Native::packaged(dir.path().join("native")),
        auth: AuthFiles {
            state: dir.path().join("state"),
            plugin: dir.path().join("plugin"),
            key_dir: dir.path().join("etc"),
            owner: fs::metadata(dir.path()).unwrap().uid(),
        },
    };
    let safe = Some(Arc::new(FakeSafe) as Arc<dyn Safe>);
    PhoneUnlock::new(app.clone(), machine.clone(), nearby.clone(), Profile::new(dir.path()), safe, place, check)
}

/// Lets everything that is ready run.
async fn settle() {
    for _ in 0..50 {
        tokio::task::yield_now().await;
    }
}

impl Setup {
    fn native(&self, name: &str) -> String {
        self.dir.path().join("native").join(name).to_string_lossy().into_owned()
    }
    fn file(&self) -> Value {
        serde_json::from_slice(&fs::read(self.dir.path().join(FILE)).unwrap()).unwrap()
    }
    async fn set_up(&self) {
        let done = self.unlock.setup(Zeroizing::new(PASSWORD.into())).await;
        assert_eq!(done, outcome(true, "Nord 6 can unlock this Mac now"));
    }
    fn result(&self) -> Option<Value> {
        lock(&self.peer.sent).pop()
    }
    fn typed(&self) -> Option<String> {
        self.machine.input_of(&self.native("calmos-keys")).map(|typed| String::from_utf8(typed).unwrap())
    }
    /// The screen locks with the phone beside it, and someone touches a key.
    async fn lock_and_wait(&self) {
        self.unlock.power(Power::ScreenLocked);
        self.nearby.heard_close("nord");
        sleep(Duration::from_millis(800)).await;
    }

    /// What install-mac-auth.sh and the plugin leave behind.
    fn installed(&self, name: &str, text: &str) {
        let path = self.dir.path().join(name);
        let dir = path.parent().unwrap();
        fs::create_dir_all(dir).unwrap();
        fs::write(&path, text).unwrap();
        for (path, mode) in [(dir, 0o755), (&path, 0o644)] {
            fs::set_permissions(path, fs::Permissions::from_mode(mode)).unwrap();
        }
    }
    fn plugin_installed(&self) {
        self.installed("plugin", "");
        self.installed("etc/auth.pub", &format!("{}\n", password::tests::plugin_key()));
        self.installed("state/version", "3\n");
    }
    fn socket(&self) -> &Path {
        &self.unlock.place.socket
    }
    async fn dial(&self, line: &str) -> String {
        let mut stream = UnixStream::connect(self.socket()).await.unwrap();
        stream.write_all(line.as_bytes()).await.unwrap();
        let mut answer = String::new();
        stream.read_to_string(&mut answer).await.unwrap();
        answer
    }
}

fn line(kind: &str, nonce: &str, user: &str, command: &str) -> String {
    format!("CALMOS1 {kind} {nonce} {} {} {}\n", to_b64(user), to_b64("mac-mini"), to_b64(command))
}

#[tokio::test]
async fn setting_up_keeps_only_a_sealed_password_and_forgetting_drops_it() {
    let s = setup(OsName::Darwin);
    fs::write(s.dir.path().join(FILE), r#"{"sudoKey":"old","later":{"a":1}}"#).unwrap();
    s.unlock.start();
    s.set_up().await;
    let file = s.file();
    assert_eq!((&file["phoneId"], &file["sudoKey"], &file["later"]), (&json!("nord"), &json!("old"), &json!({ "a": 1 })));
    assert_eq!((&file["unlockKey"], &file["approveKey"]), (&json!(s.nord.quiet.spki()), &json!(s.nord.approve.spki())));
    // The phone's key opens what is inside the system keychain's own layer, and only that.
    let inner = FakeSafe.open(&from_b64(file["sealed"].as_str().unwrap()).unwrap()).unwrap();
    let k = from_b64(lock(&s.nord.k).as_str().unwrap()).unwrap();
    assert_eq!(password::open(&k, &inner).unwrap().as_slice(), PASSWORD.as_bytes());
    assert_eq!(s.machine.input_of("osascript").unwrap(), PASSWORD.as_bytes());
    assert!(s.machine.ran().iter().flatten().all(|arg| !arg.contains(PASSWORD)));
    assert!(s.unlock.status().unlock_on && s.app.settings().unlock_with_phone);

    s.unlock.forget();
    assert_eq!(s.file(), json!({ "sudoKey": "old", "later": { "a": 1 } }));
    assert!(!s.unlock.status().unlock_on && !s.app.settings().unlock_with_phone);
    assert_eq!(s.peer.asked(), ["unlock.setup", "unlock.forget"]);
}

#[tokio::test]
async fn setting_up_says_what_is_missing_and_changes_nothing() {
    let s = setup(OsName::Darwin);
    let fails = async |password: &str, words: &str| {
        let done = s.unlock.setup(Zeroizing::new(password.into())).await;
        assert!(!done.ok && done.message.contains(words), "{done:?}");
    };
    fails("", "Type your login password").await;
    fails(&"x".repeat(1025), "Type your login password").await;
    s.machine.may_press.store(false, Ordering::Relaxed);
    fails(PASSWORD, "Accessibility").await;
    s.machine.may_press.store(true, Ordering::Relaxed);
    s.machine.answers(&["osascript", "-l", "JavaScript"], "NO\n");
    fails(PASSWORD, "That isn't the login password for this Mac").await;
    s.machine.answers(&["osascript", "-l", "JavaScript"], "OK\n");
    *lock(&s.nord.refuses) = Some(refused("The phone did not answer"));
    fails(PASSWORD, "The phone did not answer").await;
    s.app.phone(&[Feature::Sudo], Some((1, s.peer.clone(), PathKind::Usb)));
    fails(PASSWORD, "Turn on Unlock this computer for this Mac on your phone").await;
    assert!(!s.dir.path().join(FILE).exists() && !s.app.settings().unlock_with_phone);

    let linux = setup(OsName::Linux);
    assert_eq!(linux.unlock.setup(Zeroizing::new(PASSWORD.into())).await.message, "Unlock with phone works on a Mac for now");
}

#[tokio::test(start_paused = true)]
async fn a_locked_mac_is_unlocked_once_with_the_phone_beside_it() {
    let s = setup(OsName::Darwin);
    s.set_up().await;
    s.lock_and_wait().await;
    assert_eq!(s.typed().as_deref(), Some(PASSWORD));
    assert_eq!(s.result(), None);
    s.unlock.power(Power::ScreenUnlocked);
    settle().await;
    assert_eq!(s.result(), Some(json!({ "t": "unlock.result", "ok": true })));

    // Locked again: no try so soon after the last, then one, and no other when it did not unlock.
    s.lock_and_wait().await;
    assert_eq!(s.peer.asked().iter().filter(|t| *t == "unlock.ask").count(), 1);
    sleep(Duration::from_secs(30)).await;
    s.nearby.heard_close("nord");
    sleep(Duration::from_secs(5)).await;
    let reason = "The Mac did not unlock. If the password changed, set up Unlock with phone again.";
    assert_eq!(s.result(), Some(json!({ "t": "unlock.result", "ok": false, "reason": reason })));
    assert_eq!(s.unlock.status().note.as_deref(), Some(reason));
    sleep(Duration::from_secs(60)).await;
    s.nearby.heard_close("nord");
    sleep(Duration::from_secs(5)).await;
    assert_eq!(s.peer.asked().iter().filter(|t| *t == "unlock.ask").count(), 2);
}

#[tokio::test(start_paused = true)]
async fn the_lock_screen_is_watched_until_the_try_is_used_and_again_at_the_next_lock() {
    let s = setup(OsName::Darwin);
    s.set_up().await;
    let watching = || lock(&s.unlock.state).poll.is_some();
    let asked = || s.peer.asked().iter().filter(|t| *t == "unlock.ask").count();
    // Nobody at the keys: it goes on, however long that takes.
    *lock(&s.app.idle) = Duration::from_mins(5);
    s.lock_and_wait().await;
    sleep(Duration::from_mins(60)).await;
    assert!(watching() && asked() == 0);
    *lock(&s.app.idle) = Duration::ZERO;
    s.nearby.heard_close("nord");
    sleep(Duration::from_secs(1)).await;
    assert!(!watching() && asked() == 1);

    // Locked again with no unlock in between: a new lock, with a try of its own.
    sleep(Duration::from_secs(30)).await;
    s.lock_and_wait().await;
    assert!(!watching() && asked() == 2);
}

#[tokio::test(start_paused = true)]
async fn an_answer_that_does_not_check_out_types_nothing() {
    for (what, reason) in [
        ("slow", Some("The phone answered too slowly to be beside the Mac.")),
        ("another key", Some("Set up Unlock with phone again on the Mac.")),
        ("wrong signature", Some("The phone’s answer did not check out. Set up Unlock with phone again.")),
        ("quiet though asked first", Some("The phone’s answer did not check out. Set up Unlock with phone again.")),
        ("refused", Some("Not approved")),
        ("unlocked by hand", None),
        ("far", None),
    ] {
        let s = setup(OsName::Darwin);
        s.set_up().await;
        match what {
            "slow" => *lock(&s.peer.takes) = Duration::from_millis(51),
            "another key" => *lock(&s.nord.k) = json!(to_b64(random::<32>())),
            "wrong signature" => {
                let other = PhoneKey::new().spki();
                s.unlock.save(|file| file.unlock_key = Some(other));
            }
            "quiet though asked first" => {
                s.app.edit_settings(Box::new(|settings| settings.unlock_ask_first = true));
                s.unlock.save(|file| std::mem::swap(&mut file.unlock_key, &mut file.approve_key));
            }
            "refused" => *lock(&s.nord.refuses) = Some(refused("Not approved")),
            "far" => s.app.phone(&ALL, Some((1, s.peer.clone(), PathKind::Tailscale))),
            _ => {}
        }
        if what == "unlocked by hand" {
            s.unlock.power(Power::ScreenLocked);
            s.nearby.heard_close("nord");
            // Asked and answered by now, and about to type.
            sleep(Duration::from_millis(400)).await;
            s.unlock.power(Power::ScreenUnlocked);
            sleep(Duration::from_secs(1)).await;
            assert!(s.peer.asked().contains(&"unlock.ask".into()));
        } else {
            s.lock_and_wait().await;
        }
        assert_eq!(s.typed(), None, "{what}");
        assert_eq!(s.result(), reason.map(|reason| json!({ "t": "unlock.result", "ok": false, "reason": reason })), "{what}");
    }
}

#[tokio::test(start_paused = true)]
async fn quiet_mode_takes_a_fingerprint_approval_too() {
    let s = setup(OsName::Darwin);
    s.set_up().await;
    s.nord.other_key.store(true, Ordering::Relaxed);
    s.lock_and_wait().await;
    assert_eq!(s.typed().as_deref(), Some(PASSWORD));
}

#[tokio::test(start_paused = true)]
async fn a_locked_login_keychain_is_unlocked_after_an_approval() {
    let s = setup(OsName::Darwin);
    s.set_up().await;
    let say = |state: &str| {
        let spawned = lock(&s.machine.spawned);
        let watcher = spawned.last().unwrap();
        assert_eq!(watcher.argv, [s.native("calmos-keychain"), "watch".into()]);
        watcher.print.as_ref().unwrap().try_send(state.into()).unwrap();
    };
    let helper = s.native("calmos-keychain");
    // Not while the screen is locked; asked once it is not.
    s.unlock.power(Power::ScreenLocked);
    say("L");
    settle().await;
    assert_eq!(s.unlock.keychain_status(), Some("Waiting for active Mac session"));
    s.unlock.power(Power::ScreenUnlocked);
    settle().await;
    assert_eq!(s.machine.input_of(&helper).as_deref(), Some(PASSWORD.as_bytes()));
    assert_eq!(s.unlock.keychain_status(), Some("Password sent to login keychain"));
    assert!(lock(&s.app.notes).is_empty());

    s.machine.ends(&[&helper], Done { code: Some(1), ..Done::default() });
    say("UL");
    settle().await;
    assert_eq!(lock(&s.app.notes)[0].0, "Could not unlock the login keychain");
    // Over Tailscale the phone is not asked.
    s.app.phone(&ALL, Some((1, s.peer.clone(), PathKind::Tailscale)));
    say("UL");
    settle().await;
    assert_eq!(s.unlock.keychain_status(), Some("Waiting for USB or Wi-Fi"));
    assert_eq!(s.peer.asked().iter().filter(|t| *t == "unlock.keychain").count(), 2);

    lock(&s.machine.spawned).last_mut().unwrap().print = None;
    settle().await;
    assert_eq!(s.unlock.keychain_status(), None);
}

#[tokio::test(start_paused = true)]
async fn the_keychain_check_asks_the_phone_but_opens_nothing() {
    let s = setup(OsName::Darwin);
    s.set_up().await;
    let checking = build(&s.dir, &s.app, &s.machine, &s.nearby, OsName::Darwin, true);
    checking.start();
    lock(&s.machine.spawned).last().unwrap().print.as_ref().unwrap().try_send(b"U".to_vec()).unwrap();
    settle().await;
    assert_eq!(checking.keychain_status(), Some("Fingerprint verified. No password opened"));
    assert_eq!(s.machine.input_of(&s.native("calmos-keychain")), None);
}

#[tokio::test]
async fn sudo_asks_the_phone_over_the_socket_while_it_is_on() {
    let s = setup(OsName::Linux);
    s.unlock.start();
    assert!(!s.socket().exists());
    assert_eq!(s.unlock.sudo_install().await, outcome(true, "sudo in Terminal asks Nord 6 first now"));
    let ran = ["pkexec", "/bin/sh", &s.native("install-linux.sh"), &s.native("pam_calmos.so"), &s.nord.approve.spki()];
    assert_eq!(s.machine.ran(), [ran]);
    let mode = |path: &Path| fs::metadata(path).unwrap().mode() & 0o777;
    assert_eq!((mode(s.socket()), mode(s.socket().parent().unwrap())), (0o600, 0o700));

    let nonce = to_b64(random::<32>());
    let ask = line("sudo", &nonce, "vaibhav", "sudo ls");
    let answer = s.dial(&ask).await;
    let sig = answer.strip_prefix("OK ").unwrap().trim_end();
    let payload = format!("calmos-sudo-v1\n{nonce}\nvaibhav\nmac-mini\nsudo ls");
    assert!(signed::signature_in(&json!(sig), &s.nord.approve.spki(), &payload).is_some());

    assert_eq!(s.dial("hello\n").await, "NO bad request\n");
    assert_eq!(s.dial(&"x".repeat(9000)).await, "NO too long\n");
    assert_eq!(s.dial(&line("auth", &nonce, "vaibhav", "a.b\n/x")).await, "NO admin prompts with phone are off\n");
    *lock(&s.nord.refuses) = Some(refused("Declined"));
    assert_eq!(s.dial(&ask).await, "NO not approved\n");
    *lock(&s.nord.refuses) = None;
    let other = PhoneKey::new().spki();
    s.unlock.save(|file| file.sudo_key = Some(other));
    assert_eq!(s.dial(&ask).await, "NO bad signature\n");
    s.app.phone(&ALL, None);
    assert_eq!(s.dial(&ask).await, "NO phone not connected\n");

    // Dismissed: it stays on.
    s.machine.ends(&["pkexec"], Done { code: Some(126), ..Done::default() });
    assert_eq!(s.unlock.sudo_uninstall().await, outcome(false, "Nothing changed"));
    assert!(s.socket().exists() && s.unlock.status().sudo_on);
    s.machine.answers(&["pkexec"], "");
    assert_eq!(s.unlock.sudo_uninstall().await, outcome(true, "sudo asks for your password again"));
    assert!(!s.socket().exists() && !s.unlock.status().sudo_on);
}

#[tokio::test]
async fn an_admin_prompt_gets_the_password_sealed_to_the_plugin_only() {
    let s = setup(OsName::Darwin);
    assert_eq!(s.unlock.auth_install().await, outcome(false, "Set up Unlock this Mac with my phone first"));
    s.set_up().await;
    s.plugin_installed();
    assert_eq!(s.unlock.auth_install().await, outcome(true, "Admin prompts on this Mac ask Nord 6 first now"));

    let nonce = to_b64(random::<32>());
    let command = "system.preferences.sharing\n/System/Applications/System Settings.app";
    let ask = line("auth", &nonce, "vaibhav", command);
    let answer = s.dial(&ask).await;
    let parts: Vec<&str> = answer.trim_end().split(' ').collect();
    let ["OK", sig, sealed] = parts[..] else { panic!("{answer}") };
    assert!(
        signed::signature_in(&json!(sig), &s.nord.approve.spki(), &format!("calmos-auth-v1\n{nonce}\nvaibhav\nmac-mini\n{command}"))
            .is_some()
    );
    assert_eq!(password::tests::open_as_plugin(sealed, &nonce).as_deref(), Some(PASSWORD));
    assert_eq!(lock(&s.app.notes).pop().unwrap(), ("Approve on Nord 6".into(), "System Settings wants to change system settings".into()));

    assert_eq!(s.dial(&line("auth", &nonce, "root", command)).await, "NO another user\n");
    *lock(&s.nord.k) = json!(to_b64(random::<32>()));
    assert_eq!(s.dial(&ask).await, "NO set up unlock again\n");
    lock(&s.app.notes).clear();

    // Something the person can fix is told, at most once a minute.
    *lock(&s.nord.refuses) = Some(refused("Set up a fingerprint first"));
    assert_eq!(s.dial(&ask).await, "NO set up unlock again\n");
    let told = ("System Settings asks for your password".into(), "Set up a fingerprint on Nord 6 first".into());
    assert_eq!(lock(&s.app.notes).pop(), Some(told));
    lock(&s.app.notes).clear();
    // A key anyone could have put there is no key.
    fs::set_permissions(s.dir.path().join("etc/auth.pub"), fs::Permissions::from_mode(0o666)).unwrap();
    assert_eq!(s.dial(&ask).await, "NO turn admin prompts with phone off and on again\n");
    assert!(lock(&s.app.notes).is_empty());

    // Set up again with new keys: the plugin still has the old one.
    s.unlock.save(|file| file.approve_key = None);
    assert!(s.unlock.status().auth_stale);
    assert_eq!(s.dial(&ask).await, "NO admin prompts with phone are off\n");
}

#[tokio::test(start_paused = true)]
async fn settings_says_what_keeps_admin_prompts_from_the_phone_and_how_the_last_went() {
    let s = setup(OsName::Darwin);
    s.set_up().await;
    s.plugin_installed();
    s.unlock.auth_install().await;
    let security = ["/usr/bin/security", "authorizationdb", "read", "system.privilege.admin"];
    s.machine.answers(&security, "<string>com.vkpdeveloper.calmos.phone.system.privilege.admin</string>");
    let problem = |s: &Setup| s.unlock.status().auth_problem.unwrap_or_default();
    assert_eq!(problem(&s), "");
    settle().await;

    // A macOS update put its own rule back: seen within a minute.
    s.machine.answers(&security, "<string>authenticate-admin</string>");
    assert_eq!(problem(&s), "");
    sleep(Duration::from_secs(61)).await;
    problem(&s);
    settle().await;
    assert!(problem(&s).contains("Press Fix") && s.unlock.status().auth_fix == Some(true));
    // Installing again forgets it at once.
    s.unlock.auth_install().await;
    assert_eq!(problem(&s), "");
    s.app.phone(&ALL, None);
    assert_eq!(problem(&s), "Nord 6 isn't connected, so admin prompts ask for your password");

    let at = s.machine.now() / 1000;
    s.installed("state/last", &format!("{at}\ta.b\t/A/Finder.app\tchecking\tapproved on the phone"));
    s.installed("state/recorded", "x.y\na.b\n");
    assert_eq!(s.unlock.status().auth_last.unwrap(), "The last admin prompt, from Finder, was approved on Nord 6");
    settle().await;
    let changes = s.app.changes.load(Ordering::Relaxed);
    sleep(Duration::from_secs(32)).await;
    assert_eq!(s.app.changes.load(Ordering::Relaxed), changes + 1);
    assert!(s.unlock.status().auth_last.unwrap().contains("didn't take the password CalmOS keeps"));
    sleep(Duration::from_secs(30 * 60)).await;
    assert_eq!(s.unlock.status().auth_last, None);
}

#[tokio::test]
async fn an_install_that_covers_only_some_prompts_is_told_of_once() {
    let s = setup(OsName::Darwin);
    s.set_up().await;
    s.plugin_installed();
    s.unlock.auth_install().await;
    s.installed("state/version", "1");
    for _ in 0..2 {
        build(&s.dir, &s.app, &s.machine, &s.nearby, OsName::Darwin, false).start();
    }
    let titles: Vec<String> = lock(&s.app.notes).iter().map(|(title, _)| title.clone()).collect();
    assert_eq!(titles, ["Admin prompts with your phone can cover more now"]);
}
