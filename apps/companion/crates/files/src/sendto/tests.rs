use calm_core::testing::FakePhone;
use tempfile::TempDir;

use super::*;
use crate::testing::{connected, saves_in};
#[cfg(unix)]
use crate::testing::{names_in, text_in};

/// Whether a phone is there, whether it takes files, and what the person was told.
struct Host {
    peer: Peer,
    here: Mutex<(bool, bool)>,
    said: Mutex<Vec<String>>,
    used: Mutex<Vec<UsageFeature>>,
}

impl SendToHost for Host {
    fn phone(&self, files: bool) -> Option<(String, Peer)> {
        let (connected, takes_files) = *lock(&self.here);
        (connected && (takes_files || !files)).then(|| ("Pixel".into(), self.peer.clone()))
    }

    fn notice(&self, title: &str, body: &str) {
        lock(&self.said).push(format!("{title} | {body}"));
    }

    fn used(&self, feature: UsageFeature) {
        lock(&self.used).push(feature);
    }
}

struct Here {
    dir: TempDir,
    phone: FakePhone,
    host: Arc<Host>,
    to: SendTo,
}

async fn here(connected_now: bool, takes_files: bool) -> Here {
    let dir = tempfile::tempdir().unwrap();
    for name in ["a.txt", "my b.txt"] {
        fs::write(dir.path().join(name), name).unwrap();
    }
    fs::create_dir(dir.path().join("folder")).unwrap();
    let (phone, peer) = connected(&["files"]).await;
    phone.on_call("file.offer", |call| {
        tokio::spawn(call.collect());
    });
    let host = Arc::new(Host { peer, here: Mutex::new((connected_now, takes_files)), said: Mutex::default(), used: Mutex::default() });
    Here { to: SendTo::new(saves_in(dir.path()), host.clone()), dir, phone, host }
}

impl Here {
    fn queue(&self, args: &[&str]) -> bool {
        let args: Vec<_> = args.iter().map(|arg| (*arg).to_owned()).collect();
        self.to.queue_args(&args, self.dir.path())
    }

    /// What the person was told within `secs`.
    async fn said(&self, secs: u64) -> Vec<String> {
        sleep(Duration::from_secs(secs)).await;
        std::mem::take(&mut *lock(&self.host.said))
    }
}

#[tokio::test(start_paused = true)]
async fn files_opened_close_together_go_as_one_batch() {
    let here = here(true, true).await;
    assert!(!here.queue(&["calmos", "--hidden"]), "an ordinary launch");
    assert!(here.queue(&["calmos", SEND_FLAG, "a.txt"]));
    assert!(here.queue(&["calmos", SEND_FLAG, "my b.txt"]));
    assert_eq!(here.said(2).await, ["Sent 2 files | To Pixel"]);
    let mut names =
        [here.phone.next("file.offer").await, here.phone.next("file.offer").await].map(|offer| offer.str("name").unwrap().to_owned());
    names.sort();
    assert_eq!(names, ["a.txt", "my b.txt"]);
    assert_eq!(*lock(&here.host.used), [UsageFeature::SendFiles]);
}

#[tokio::test(start_paused = true)]
async fn folders_and_missing_files_are_said_and_the_rest_goes() {
    let here = here(true, true).await;
    here.queue(&["calmos", SEND_FLAG, "a.txt", "folder", "gone", "gone 2"]);
    let want = [
        "Folders can't be sent yet | The files were sent without them.",
        "2 files were not found | It may have moved or be on a drive CalmOS cannot read.",
        "Sent a.txt | To Pixel",
    ];
    assert_eq!(here.said(2).await, want);
    here.queue(&["calmos", SEND_FLAG, "folder"]);
    assert_eq!(here.said(2).await, ["Folders can't be sent yet | Choose the files inside instead."]);
}

#[tokio::test(start_paused = true)]
async fn what_waits_goes_once_a_phone_connects() {
    let here = here(false, false).await;
    here.queue(&["calmos", SEND_FLAG, "a.txt"]);
    assert_eq!(here.said(10).await, [""; 0]);
    lock(&here.host.here).0 = true;
    here.to.phone_ready();
    assert_eq!(here.said(1).await, [""; 0], "this phone can't take files yet");
    lock(&here.host.here).1 = true;
    here.to.phone_ready();
    assert_eq!(here.said(60).await, ["Sent a.txt | To Pixel"]);
}

#[tokio::test(start_paused = true)]
async fn it_gives_up_after_a_while_and_says_why() {
    let cases = [
        (false, "Phone is not connected | Nothing was sent. Open CalmOS on your phone and try again."),
        (true, "Your phone cannot take files | Update CalmOS on your phone, then try again."),
    ];
    for (connected, said) in cases {
        let here = here(connected, false).await;
        here.queue(&["calmos", SEND_FLAG, "a.txt"]);
        assert_eq!(here.said(60).await, [said]);
        lock(&here.host.here).1 = true;
        here.to.phone_ready();
        assert_eq!(here.said(5).await, [""; 0], "nothing is left to send");
    }
}

#[tokio::test(start_paused = true)]
async fn a_file_that_did_not_go_is_said() {
    let here = here(true, true).await;
    fs::write(here.dir.path().join("big"), vec![0; 6 << 20]).unwrap();
    here.phone.on_call("file.offer", |call| {
        tokio::spawn(call.collect());
        if call.request.str("name") == Some("big") {
            call.peer.cancel_incoming(call.request.stream().unwrap());
        }
    });
    here.queue(&["calmos", SEND_FLAG, "big"]);
    assert_eq!(here.said(5).await, ["big was not sent | You can try again from CalmOS."]);
    here.queue(&["calmos", SEND_FLAG, "big", "a.txt"]);
    assert_eq!(here.said(5).await, ["Sent 1 of 2 files | To Pixel. You can try the rest again from CalmOS."]);
}

#[tokio::test(start_paused = true)]
async fn links_open_on_the_phone_and_anything_else_is_copied_there() {
    let here = here(true, false).await;
    let long = format!("https://example.com/{}", "a".repeat(80));
    here.to.queue_sent(Outgoing::Link(format!(" {long} ")));
    let shown = format!("Link sent to Pixel | {}…", &long[..79]);
    assert_eq!(here.said(1).await, [shown]);
    assert_eq!(here.phone.next("link.open").await.str("url"), Some(long.as_str()));
    for item in [Outgoing::Text("hello".into()), Outgoing::Link("file:///etc/hosts".into())] {
        let (Outgoing::Text(text) | Outgoing::Link(text)) = item.clone() else { unreachable!() };
        here.to.queue_sent(item);
        assert_eq!(here.said(1).await, ["Copied on Pixel | Paste it on your phone."]);
        assert_eq!(here.phone.next("clip.set").await.str("text"), Some(text.as_str()));
    }
}

#[test]
fn addresses_and_paths_from_a_menu_are_found() {
    let dir = tempfile::tempdir().unwrap();
    let file = dir.path().join("my 100% file.txt");
    fs::write(&file, "x").unwrap();
    // Windows has file:///C:/Users for C:\Users.
    let folder = dir.path().to_str().unwrap().replace('\\', "/");
    let address = format!("file:///{}/my%20100%25%20file.txt", folder.trim_start_matches('/'));
    let found = Found::of(&[address.into(), "my 100% file.txt".into(), "file://other/x".into(), "..".into()], dir.path());
    assert_eq!((found.files, found.folders, found.missing), (vec![file.clone(), file], 1, 1));
    assert_eq!(file_of("localhost/a%C3%A9"), Some(if cfg!(windows) { "aé" } else { "/aé" }.into()));
    assert_eq!((file_of("/a%2"), file_of("/a%zz"), file_of("/%ff")), (None, None, None));
}

#[cfg(unix)]
#[test]
fn the_menus_come_and_go_with_the_setting() {
    use std::os::unix::fs::PermissionsExt;

    let data = tempfile::tempdir().unwrap();
    let program = ["/opt/CalmOS/calmos".to_owned()];
    // Nothing there to remove.
    linux_menus(false, data.path(), &program);
    assert_eq!(names_in(data.path()), [""; 0]);
    let menus = [
        ("nautilus/scripts/Send to phone", 0o755, "exec '/opt/CalmOS/calmos' --send-to-phone \"$@\""),
        ("kio/servicemenus/calmos-send-to-phone.desktop", 0o755, "Exec=\"/opt/CalmOS/calmos\" --send-to-phone %F"),
        ("nemo/actions/calmos-send-to-phone.nemo_action", 0o644, "Exec='/opt/CalmOS/calmos' --send-to-phone %F"),
    ];
    linux_menus(true, data.path(), &program);
    for (path, mode, line) in menus {
        let path = data.path().join(path);
        assert_eq!(path.metadata().unwrap().permissions().mode() & 0o777, mode, "{path:?}");
        assert!(text_in(&path).contains(line), "{path:?}");
    }
    linux_menus(false, data.path(), &program);
    assert!(menus.iter().all(|(path, ..)| !data.path().join(path).exists()));
}
