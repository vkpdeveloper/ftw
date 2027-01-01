use calm_core::testing::FakePhone;
use calm_types::bridge::WorkKind;

use super::*;
use crate::testing::{Coming, connected, entry, has_files, holds_files, settle, text_in, unheard, until};
use crate::work::WorkList;

fn item(path: &str) -> PhoneItem {
    PhoneItem::File(entry(path, false))
}

fn heard() -> (Arc<Mutex<Vec<f64>>>, Option<Watcher>) {
    let heard = Arc::new(Mutex::new(Vec::new()));
    let into = heard.clone();
    (heard, Some(Box::new(move |done, size| lock(&into).push(done as f64 / size as f64))))
}

fn with(stop: &Stop) -> FetchOptions {
    FetchOptions { stop: Some(stop.clone()), ..FetchOptions::default() }
}

struct Held {
    cache: ItemCache,
    dir: tempfile::TempDir,
    phone: FakePhone,
    peer: Peer,
    coming: Arc<Mutex<Vec<Coming>>>,
}

/// A cache, and a phone that sends a file only as far as the test lets it.
async fn held() -> Held {
    let dir = tempfile::tempdir().unwrap();
    let (phone, peer) = connected(&["files"]).await;
    let coming = holds_files(&phone);
    Held { cache: ItemCache::in_dir(dir.path().into()), dir, phone, peer, coming }
}

impl Held {
    /// The next file the phone was asked for.
    async fn next(&self) -> Coming {
        until("an ask for a file", || !lock(&self.coming).is_empty()).await;
        lock(&self.coming).remove(0)
    }
}

#[tokio::test]
async fn a_copy_that_joins_the_hover_prefetch_hears_its_progress_from_where_it_is() {
    let at = held().await;
    let a = item("/s/a.txt");
    let (early, progress) = heard();
    let ahead = FetchOptions { ahead: true, phone: "one".into(), progress, ..FetchOptions::default() };
    let prefetch = at.cache.fetch(&at.peer, &a, ahead);
    let mut coming = at.next().await;
    coming.give("1234").await;
    until("the first bytes", || !lock(&early).is_empty()).await;
    let (heard, progress) = heard();
    let copy = at.cache.fetch(&at.peer, &a, FetchOptions { progress, ..with(&Stop::new()) });
    coming.give("56").await;
    until("two more", || lock(&heard).len() == 2).await;
    coming.end_with("7890").await;
    let file = copy.await.unwrap();
    assert_eq!(prefetch.await.as_ref(), Some(&file));
    assert_eq!(*lock(&heard), [0.4, 0.6, 1.0]);
    assert_eq!(at.phone.waiting("files.get"), 1);
    assert_eq!(text_in(&file), "1234567890");
    assert_eq!(file.file_name().unwrap(), "a.txt");
    assert_eq!(at.cache.get(&a).as_ref(), Some(&file));
    assert_eq!(at.cache.item_at(&file, "one").as_ref().map(item_key), Some(item_key(&a)));
    assert!(at.cache.item_at(&file, "two").is_none());
    assert!(at.cache.item_at(Path::new("/elsewhere/a.txt"), "one").is_none());
    at.cache.clear();
    assert!(!at.dir.path().exists());
}

#[tokio::test]
async fn stop_ends_the_fetch_and_leaves_no_half_file_and_asking_again_starts_over() {
    let at = held().await;
    let (b, stop) = (item("/s/b.txt"), Stop::new());
    let copy = at.cache.fetch(&at.peer, &b, with(&stop));
    let mut coming = at.next().await;
    coming.give("123").await;
    settle().await;
    stop.stop();
    assert_eq!(copy.await, None);
    assert!(coming.cancelled().await);
    let half = at.dir.path().join("1");
    until("the half file is deleted", || std::fs::read_dir(&half).is_ok_and(|mut left| left.next().is_none())).await;

    let again = at.cache.fetch(&at.peer, &b, FetchOptions::default());
    at.next().await.end_with("1234567890").await;
    let file = again.await.unwrap();
    assert_eq!(text_in(&file), "1234567890");
    assert_eq!(at.cache.get(&b), Some(file));
}

#[tokio::test]
async fn stopping_one_of_two_leaves_the_other_its_file() {
    let at = held().await;
    let (c, stop) = (item("/s/c.txt"), Stop::new());
    let one = at.cache.fetch(&at.peer, &c, with(&stop));
    let two = at.cache.fetch(&at.peer, &c, with(&Stop::new()));
    let coming = at.next().await;
    stop.stop();
    assert_eq!(one.await, None);
    coming.end_with("1234567890").await;
    assert!(two.await.is_some());
}

#[tokio::test]
async fn stopping_a_copy_leaves_a_page_its_fetch_but_ends_a_prefetch() {
    for ahead in [false, true] {
        let at = held().await;
        let (d, stop) = (item("/s/d.txt"), Stop::new());
        let shown = at.cache.fetch(&at.peer, &d, FetchOptions { ahead, ..FetchOptions::default() });
        let copy = at.cache.fetch(&at.peer, &d, with(&stop));
        let coming = at.next().await;
        stop.stop();
        assert_eq!(copy.await, None);
        if ahead {
            assert!(coming.cancelled().await);
        } else {
            coming.end_with("1234567890").await;
        }
        assert_eq!(shown.await.is_none(), ahead);
    }
}

#[tokio::test]
async fn the_pointer_moving_on_ends_only_a_fetch_nobody_waits_for() {
    let at = held().await;
    let (seen, passed) = (item("/s/seen"), item("/s/passed"));
    let ahead = || FetchOptions { ahead: true, ..FetchOptions::default() };
    let wanted = at.cache.fetch(&at.peer, &seen, FetchOptions::default());
    let first = at.next().await;
    let unwanted = at.cache.fetch(&at.peer, &passed, ahead());
    let second = at.next().await;
    at.cache.stop_ahead(&seen);
    at.cache.stop_ahead(&passed);
    assert_eq!(unwanted.await, None);
    assert!(second.cancelled().await);
    first.end_with("1234567890").await;
    assert!(wanted.await.is_some());
}

#[tokio::test]
async fn a_file_fetched_early_is_deleted_when_forgotten_unless_it_was_used() {
    let at = held().await;
    let (passed, dragged) = (item("/s/passed"), item("/s/dragged"));
    let mut files = Vec::new();
    for one in [&passed, &dragged] {
        let early = at.cache.fetch(&at.peer, one, FetchOptions { ahead: true, ..FetchOptions::default() });
        at.next().await.end_with("1234567890").await;
        files.push(early.await.unwrap());
    }
    at.cache.keep(&dragged);
    at.cache.forget(files.clone());
    assert_eq!(at.cache.get(&passed), None);
    until("its folder is deleted", || !files[0].parent().unwrap().exists()).await;
    assert_eq!(at.cache.get(&dragged).as_ref(), Some(&files[1]));
    assert_eq!(text_in(&files[1]), "1234567890");
}

#[test]
fn only_the_folders_of_runs_that_are_over_are_cleared() {
    let temp = tempfile::tempdir().unwrap();
    let at = |name: &str| temp.path().join(name);
    let others = [
        "calmos-items-2",
        "calmos-items-",
        "calmos-items-01",
        "calmos-items-+1",
        "calmos-items-1-old",
        "calmos-items-test-1",
        "calmos-items-99999999999",
        "old-calmos-items-1",
    ];
    for name in others.into_iter().chain(["calmos-items-1"]) {
        std::fs::create_dir_all(at(name).join("1")).unwrap();
        std::fs::write(at(name).join("1/a.jpg"), "a").unwrap();
    }
    std::fs::write(at("calmos-items-3"), "a file").unwrap();
    #[cfg(unix)]
    std::os::unix::fs::symlink(at("old-calmos-items-1"), at("calmos-items-4")).unwrap();

    clear_left(temp.path(), |_| false, |_| false);
    assert!(at("calmos-items-1/1/a.jpg").exists(), "someone else's");
    clear_left(temp.path(), |_| true, |process| process == 2);
    assert!(!at("calmos-items-1").exists());
    for name in others {
        assert!(at(name).join("1/a.jpg").exists(), "{name}");
    }
    assert!(at("calmos-items-3").exists());
    #[cfg(unix)]
    assert!(at("calmos-items-4").is_symlink());
}

#[tokio::test]
async fn a_stop_still_counts_while_the_last_bytes_are_written() {
    let at = held().await;
    let stop = Stop::new();
    let copy = at.cache.fetch(&at.peer, &item("/s/e.txt"), with(&stop));
    at.next().await.end_with("1234567890").await;
    stop.stop();
    assert_eq!(copy.await, None);
}

const TREE: [(&str, &[&str]); 3] = [("/s/Trips", &["Goa", "a.txt", "Empty"]), ("/s/Trips/Goa", &["b.txt"]), ("/s/Trips/Empty", &[])];

#[tokio::test]
async fn a_folder_comes_whole_and_is_known_when_it_comes_back() {
    let dir = tempfile::tempdir().unwrap();
    let cache = ItemCache::in_dir(dir.path().into());
    let (phone, peer) = connected(&["files"]).await;
    has_files(&phone, &TREE, &[]);
    let trips = PhoneItem::File(entry("/s/Trips", true));
    let (heard, progress) = heard();
    let file = cache.fetch(&peer, &trips, FetchOptions { progress, phone: "one".into(), ..FetchOptions::default() }).await.unwrap();
    assert_eq!(file.file_name().unwrap(), "Trips");
    assert_eq!(text_in(file.join("Goa/b.txt")), "/s/Trips/Goa/b.txt");
    assert!(file.join("Empty").is_dir());
    assert_eq!(lock(&heard).last(), Some(&1.0));
    assert_eq!(cache.get(&trips).as_ref(), Some(&file));
    assert!(cache.item_at(&file, "one").is_some());
}

#[tokio::test]
async fn a_folder_that_does_not_come_whole_is_not_dragged_at_all() {
    let dir = tempfile::tempdir().unwrap();
    let cache = ItemCache::in_dir(dir.path().into());
    let (phone, peer) = connected(&["files"]).await;
    has_files(&phone, &TREE, &["/s/Trips/a.txt"]);
    let trips = PhoneItem::File(entry("/s/Trips", true));
    assert_eq!(cache.fetch(&peer, &trips, FetchOptions::default()).await, None);
    assert_eq!(crate::testing::names_in(dir.path()), [""; 0]);
}

fn copying() -> (WorkList, WorkRun) {
    let work = WorkList::new(unheard(), unheard(), |_| {});
    let run = work.start(WorkKind::Copy, &[], None);
    (work, run)
}

#[tokio::test]
async fn several_items_come_four_files_at_a_time_and_stay_in_order() {
    let at = held().await;
    at.phone.on("files.list", |asked| {
        let path = asked.str("path").unwrap();
        let inside = ["1", "2", "3"].map(|name| entry(&format!("{path}/{name}"), false));
        Ok(json!({ "path": path, "entries": inside }))
    });
    let folder = |path| PhoneItem::File(entry(path, true));
    let items = [item("/s/a"), folder("/s/Goa"), item("/s/b"), folder("/s/Pune"), item("/s/c")];
    let (_, run) = copying();
    let fetch = |item: &PhoneItem, options: FetchOptions| at.cache.fetch(&at.peer, item, options);
    let sends = async {
        for left in (1..=9).rev() {
            until("as many asks as may go at once", || lock(&at.coming).len() == left.min(4)).await;
            settle().await;
            assert_eq!(lock(&at.coming).len(), left.min(4));
            let newest = lock(&at.coming).pop().unwrap();
            newest.end_with("1234567890").await;
        }
    };
    let (files, ()) = tokio::join!(gather(&items, &run, fetch), sends);
    let files = files.unwrap();
    let names: Vec<_> = files.iter().map(|file| file.file_name().unwrap().to_str().unwrap()).collect();
    assert_eq!(names, ["a", "Goa", "b", "Pune", "c"]);
    assert_eq!(crate::testing::names_in(&files[1]), ["1", "2", "3"]);
}

#[tokio::test]
async fn one_that_does_not_come_ends_the_others_and_those_that_wait_are_never_asked_for() {
    let at = held().await;
    let items = ["1", "2", "3", "4", "5", "6"].map(|name| item(&format!("/s/{name}")));
    let (_, run) = copying();
    let lost = Stop::new();
    let fetch = |item: &PhoneItem, options: FetchOptions| {
        let coming = (item_name(item) != "2").then(|| at.cache.fetch(&at.peer, item, options));
        let lost = lost.stopped();
        async move {
            let Some(coming) = coming else {
                lost.await;
                return None;
            };
            coming.await
        }
    };
    let fails = async {
        until("three asks", || lock(&at.coming).len() == 3).await;
        lost.stop();
    };
    let (files, ()) = tokio::join!(gather(&items, &run, fetch), fails);
    assert_eq!(files, None);
    let coming = std::mem::take(&mut *lock(&at.coming));
    for file in coming {
        assert!(file.cancelled().await);
    }
    assert_eq!(at.phone.waiting("files.get"), 3);
}

#[tokio::test]
async fn photos_count_the_same_however_big_they_are() {
    let photos = ["1", "2"].map(|id| PhoneItem::Photo { id: id.into(), name: id.into() });
    let (work, run) = copying();
    let fetch = |item: &PhoneItem, options: FetchOptions| {
        let first = item_name(item) == "1";
        let (done, size) = if first { (10, 10) } else { (500, 1000) };
        options.progress.unwrap()(done, size);
        std::future::ready(first.then(PathBuf::new))
    };
    assert_eq!(gather(&photos, &run, fetch).await, None);
    assert_eq!(work.list()[0].progress, 0.75);
}
