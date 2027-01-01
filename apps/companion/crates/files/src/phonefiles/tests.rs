use std::sync::atomic::AtomicUsize;

use calm_core::testing::FakePhone;
use calm_types::bridge::{TransferState, WorkKind};
use tempfile::TempDir;

use super::*;
use crate::testing::{all_of, connected, entry, has_files, holds_files, names_in, saves_in, settle, text_in, unheard, until};
use crate::work::WorkList;

struct Here {
    home: TempDir,
    transfers: Transfers,
    phone: FakePhone,
    peer: Peer,
}

async fn here() -> Here {
    let home = tempfile::tempdir().unwrap();
    std::fs::create_dir(home.path().join("Downloads")).unwrap();
    let (phone, peer) = connected(&["files"]).await;
    Here { transfers: saves_in(home.path()), home, phone, peer }
}

impl Here {
    fn saved(&self) -> PathBuf {
        self.home.path().join("Downloads").join("CalmOS")
    }

    async fn download(&self, entries: &[PhoneEntry], run: Option<&WorkRun>) -> Vec<PathBuf> {
        download_all(&self.peer, entries, &self.transfers, run, None).await
    }

    /// Everything of `entries` replaces what has its name; the old ones go to the folder in the answer.
    async fn replace(&self, entries: &[PhoneEntry]) -> (Vec<PathBuf>, PathBuf) {
        let bin = self.home.path().join("bin");
        std::fs::create_dir(&bin).unwrap();
        let into = bin.clone();
        let trash: Trash = Arc::new(move |path| std::fs::rename(path, into.join(path.file_name().unwrap())));
        let replacing = Replacing::new(entries.iter().map(|entry| entry.path.clone()));
        let saved = download_all(&self.peer, entries, &self.transfers, None, Some((&replacing, &trash))).await;
        assert_eq!(replacing.note(), None);
        (saved, bin)
    }
}

fn work() -> WorkList {
    WorkList::new(unheard(), unheard(), |_| {})
}

#[tokio::test]
async fn a_folder_comes_down_whole_and_in_place() {
    let here = here().await;
    let tree: [(&str, &[&str]); 4] = [
        ("/s/T", &["sub", "f0.txt", "f1.txt", "f2.txt"]),
        ("/s/T/sub", &["a.txt", "deeper"]),
        ("/s/T/sub/deeper", &["b.txt"]),
        ("/s/x", &[]),
    ];
    has_files(&here.phone, &tree, &[]);
    let folder = here.saved().join("T");
    assert_eq!(here.download(&[entry("/s/T", true)], None).await, std::slice::from_ref(&folder));
    for name in ["f0.txt", "f1.txt", "f2.txt", "sub/a.txt", "sub/deeper/b.txt"] {
        assert_eq!(text_in(folder.join(name)), format!("/s/T/{name}"));
    }
    let rows = here.transfers.list();
    let row = &rows[0];
    assert_eq!((rows.len(), row.name.as_str(), row.state, row.done), (1, "T", TransferState::Done, row.size));
}

#[tokio::test]
async fn two_picked_files_with_one_name_both_arrive_and_one_that_fails_only_fails_itself() {
    let here = here().await;
    has_files(&here.phone, &[], &["/s/C/gone.txt"]);
    let picked = ["/s/A/same.txt", "/s/B/same.txt", "/s/C/gone.txt"].map(|path| entry(path, false));
    let [first, second] = ["same.txt", "same (1).txt"].map(|name| here.saved().join(name));
    assert_eq!(here.download(&picked, None).await, [first.clone(), second.clone()]);
    assert_eq!((text_in(first).as_str(), text_in(second).as_str()), ("/s/A/same.txt", "/s/B/same.txt"));
    assert_eq!(names_in(&here.saved()).len(), 2);
    assert_eq!(here.transfers.list().iter().filter(|row| row.state == TransferState::Failed).count(), 1);
}

#[tokio::test]
async fn a_folder_whose_listing_fails_is_one_failed_row_and_nothing_is_written() {
    let here = here().await;
    has_files(&here.phone, &[("/s/L", &["ok", "sub"]), ("/s/L/ok", &["x.txt"]), ("/s/L/sub", &[])], &["/s/L/sub"]);
    assert!(here.download(&[entry("/s/L", true)], None).await.is_empty());
    let rows = here.transfers.list();
    assert_eq!((rows.len(), rows[0].state), (1, TransferState::Failed));
    assert!(!here.saved().join("L").exists());
}

#[tokio::test]
async fn a_download_stops_what_is_on_its_way_and_never_starts_the_rest() {
    let here = here().await;
    let coming = holds_files(&here.phone);
    let entries: Vec<_> = (0..9).map(|i| entry(&format!("/s/f{i}"), false)).collect();
    let work = work();
    let run = work.start(WorkKind::Download, &["f0".into()], None);
    let stopping = async {
        until("four asks", || lock(&coming).len() == 4).await;
        let mut held = std::mem::take(&mut *lock(&coming));
        for file in &mut held {
            file.give("12345").await;
        }
        until("some progress", || work.list()[0].progress > 0.0).await;
        settle().await;
        assert_eq!(here.phone.waiting("files.get"), 4, "a few files at once");
        work.stop(run.id());
        held
    };
    let (saved, held) = tokio::join!(here.download(&entries, Some(&run)), stopping);
    assert!(saved.is_empty());
    for file in held {
        assert!(file.cancelled().await);
    }
    assert_eq!(here.phone.waiting("files.get"), 4);
    let reasons: Vec<_> = here.transfers.list().into_iter().map(|row| row.reason).collect();
    assert_eq!(reasons, vec![Some(STOPPED.to_owned()); 4]);
    assert_eq!(names_in(&here.saved()), [""; 0]);
}

#[tokio::test]
async fn a_stopped_folder_asks_for_no_more_folders() {
    let here = here().await;
    let work = work();
    let run = work.start(WorkKind::Download, &["Trips".into()], None);
    let (asked, list, id) = (Arc::new(AtomicUsize::new(0)), work.clone(), run.id().to_owned());
    let count = asked.clone();
    here.phone.on("files.list", move |request| {
        count.fetch_add(1, Ordering::Relaxed);
        list.stop(&id);
        let path = request.str("path").unwrap();
        Ok(json!({ "path": path, "entries": [entry(&format!("{path}/0"), true), entry(&format!("{path}/1"), true)] }))
    });
    assert!(here.download(&[entry("/s/Trips", true)], Some(&run)).await.is_empty());
    assert_eq!(asked.load(Ordering::Relaxed), 1);
}

#[tokio::test]
async fn names_from_the_phone_stay_inside_the_folder() {
    let here = here().await;
    let away = PhoneEntry { name: "../../away.txt".into(), ..entry("/s/T/away.txt", false) };
    here.phone.on("files.list", move |_| Ok(json!({ "path": "/s/T", "entries": [away] })));
    here.phone.on_file("files.get", |_| Ok((json!({ "name": "x", "size": 1, "mime": "" }), b"x".to_vec())));
    assert_eq!(here.download(&[entry("/s/T", true)], None).await.len(), 1);
    assert_eq!(names_in(&here.saved().join("T")), [".._.._away.txt"]);
}

const TRIPS: [(&str, &[&str]); 3] = [("/s/Trips", &["Goa", "a.txt", "Empty"]), ("/s/Trips/Goa", &["b.txt"]), ("/s/Trips/Empty", &[])];

#[tokio::test]
async fn a_download_takes_the_name_once_it_is_whole_and_the_old_one_is_in_the_trash() {
    let here = here().await;
    has_files(&here.phone, &TRIPS, &[]);
    let dir = here.saved();
    std::fs::create_dir_all(dir.join("Trips")).unwrap();
    std::fs::write(dir.join("Trips/old.txt"), "old").unwrap();
    std::fs::write(dir.join("x"), "old x").unwrap();
    let (saved, bin) = here.replace(&[entry("/s/Trips", true), entry("/s/x", false)]).await;
    assert_eq!(saved, [dir.join("Trips"), dir.join("x")]);
    assert_eq!(names_in(&dir.join("Trips")), ["Empty", "Goa", "a.txt"]);
    assert_eq!(names_in(&dir), ["Trips", "x"]);
    assert_eq!((text_in(dir.join("x")), text_in(bin.join("x"))), ("/s/x".into(), "old x".into()));
    assert_eq!(text_in(bin.join("Trips/old.txt")), "old");
    let mut paths: Vec<_> = here.transfers.list().into_iter().filter_map(|row| row.path).collect();
    paths.sort();
    assert_eq!(paths, [dir.join("Trips"), dir.join("x")].map(|path| path.to_string_lossy().into_owned()));
}

#[tokio::test]
async fn a_replacement_that_fails_leaves_the_old_one_untouched() {
    let here = here().await;
    has_files(&here.phone, &TRIPS, &["/s/x", "/s/Trips/Goa/b.txt"]);
    let dir = here.saved();
    std::fs::create_dir_all(dir.join("Trips")).unwrap();
    std::fs::write(dir.join("x"), "old x").unwrap();
    let (saved, bin) = here.replace(&[entry("/s/x", false), entry("/s/Trips", true)]).await;
    assert!(saved.is_empty());
    assert_eq!(text_in(dir.join("x")), "old x");
    assert_eq!((names_in(&dir.join("Trips")), names_in(&bin)), (vec![], vec![]));
}

#[tokio::test]
async fn with_no_trash_to_put_the_old_one_in_both_are_kept() {
    let here = here().await;
    has_files(&here.phone, &[], &[]);
    let dir = here.saved();
    std::fs::create_dir_all(&dir).unwrap();
    std::fs::write(dir.join("a"), "old").unwrap();
    let none: Trash = Arc::new(|_| Err(std::io::Error::other("no Trash here")));
    let replacing = Replacing::new(["/s/a".to_owned()]);
    let saved = download_all(&here.peer, &[entry("/s/a", false)], &here.transfers, None, Some((&replacing, &none))).await;
    assert_eq!(saved, [dir.join("a (1)")]);
    assert_eq!((text_in(dir.join("a")), text_in(dir.join("a (1)"))), ("old".into(), "/s/a".into()));
    assert_eq!(replacing.kept(), ["a"]);
    assert_eq!(all_of(&here.phone, "files.get").await.len(), 1);
}
