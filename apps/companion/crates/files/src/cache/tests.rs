use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};

use serde_json::json;
use tempfile::TempDir;
use tokio::sync::Semaphore;

use super::*;

fn keep(cache: &DiskCache, t: &str, params: Value, data: Value) {
    cache.keep_answer("p1", t, &params, data.as_object().unwrap());
}

/// As the file has them.
async fn answers(cache: &DiskCache) -> Vec<Value> {
    cache.all_answers(&["p1".into()]).await.into_iter().map(|answer| serde_json::to_value(&*answer).unwrap()).collect()
}

async fn kinds(cache: &DiskCache) -> Vec<String> {
    cache.all_answers(&["p1".into()]).await.into_iter().map(|answer| answer.t.clone()).collect()
}

fn file(profile: &TempDir) -> PathBuf {
    // The Electron app's folder for this phone: sha1("p1"), cut at 16.
    profile.path().join("phone-cache").join(&sha1_hex("p1")[..16]).join("answers.json")
}

fn written(profile: &TempDir) -> Value {
    serde_json::from_slice(&fs::read(file(profile)).unwrap()).unwrap()
}

/// Only the answers file, no temp files beside it.
fn alone(profile: &TempDir) -> bool {
    fs::read_dir(file(profile).parent().unwrap()).unwrap().count() == 1
}

fn write(profile: &TempDir, text: &str) {
    fs::create_dir_all(file(profile).parent().unwrap()).unwrap();
    fs::write(file(profile), text).unwrap();
}

#[tokio::test]
async fn a_saved_answer_comes_back_in_the_next_run() {
    let profile = tempfile::tempdir().unwrap();
    let cache = DiskCache::new(profile.path());
    let data = json!({ "threads": [{ "threadId": "t", "snippet": "héllo \"quoted\" 👋" }] });
    keep(&cache, "sms.threads", json!({ "limit": 60 }), data.clone());
    keep(&cache, "battery", json!({}), json!({ "level": 1 }));
    keep(&cache, "calllog.list", json!({ "after": 3 }), json!({ "calls": [] }));
    keep(&cache, "photos.recent", json!({}), json!({ "unchanged": true }));
    assert_eq!(kinds(&cache).await, ["sms.threads"]);
    cache.save().await;
    let next = answers(&DiskCache::new(profile.path())).await;
    assert_eq!((&next[0]["phoneId"], &next[0]["params"], &next[0]["data"]), (&json!("p1"), &json!({ "limit": 60 }), &data));
    assert!(alone(&profile));
    // The format earlier versions read: one line, a JSON array of whole answers.
    let text = fs::read_to_string(file(&profile)).unwrap();
    assert!(text.starts_with(r#"[{"phoneId":"p1","t":"sms.threads","params":{"limit":60},"at":"#) && !text.contains('\n'));
    assert_eq!(serde_json::from_str::<Vec<Value>>(&text).unwrap(), next);
}

#[tokio::test]
async fn an_earlier_versions_file_is_read_and_kept() {
    let profile = tempfile::tempdir().unwrap();
    let old = r#"[{"phoneId":"p1","t":"apps.list","params":{},"data":{"apps":[{"pkg":"a","label":"A"}]},"at":1},{"phoneId":"p1","t":"chats.list","params":{},"data":{"chats":[]},"at":2}]"#;
    write(&profile, old);
    let cache = DiskCache::new(profile.path());
    // Kept before the file is read, it joins what is there.
    keep(&cache, "files.roots", json!({}), json!({ "roots": [] }));
    assert_eq!(kinds(&cache).await, ["apps.list", "chats.list", "files.roots"]);
    cache.save().await;
    let list = written(&profile);
    assert_eq!(list.as_array().unwrap()[..2], serde_json::from_str::<Vec<Value>>(old).unwrap());
    assert_eq!(list[2]["t"], "files.roots");

    write(&profile, r#"[{"t":3},{"phoneId":"p1","t":"chats.list","params":{},"data":{"chats":[]},"at":2}]"#);
    assert_eq!(kinds(&DiskCache::new(profile.path())).await, ["chats.list"]);
    write(&profile, "{not json");
    assert_eq!(kinds(&DiskCache::new(profile.path())).await, [""; 0]);
}

#[tokio::test]
async fn the_same_answer_again_is_not_written_again() {
    let profile = tempfile::tempdir().unwrap();
    write(&profile, r#"[{"phoneId":"p1","t":"apps.list","params":{},"data":{"apps":[]},"at":1}]"#);
    let cache = DiskCache::new(profile.path());
    answers(&cache).await;
    fs::remove_file(file(&profile)).unwrap();
    keep(&cache, "apps.list", json!({}), json!({ "apps": [], "re": 7, "hash": "h1" }));
    cache.save().await;
    assert!(!file(&profile).exists());
    keep(&cache, "apps.list", json!({}), json!({ "apps": [{ "pkg": "b", "label": "B" }] }));
    cache.save().await;
    assert_eq!(written(&profile).as_array().unwrap().len(), 1);
}

#[tokio::test]
async fn an_answer_the_phone_says_is_the_same_moves_up_without_a_write() {
    let profile = tempfile::tempdir().unwrap();
    let kept = |t: &str| json!({ "phoneId": "p1", "t": t, "params": {}, "data": {}, "at": 1 });
    write(&profile, &json!([kept("apps.list"), kept("chats.list")]).to_string());
    let cache = DiskCache::new(profile.path());
    answers(&cache).await;
    fs::remove_file(file(&profile)).unwrap();
    assert!(!cache.lacks("p1", "apps.list", &json!({})));
    cache.confirm("p1", "apps.list", &json!({}));
    assert_eq!(kinds(&cache).await, ["chats.list", "apps.list"]);
    assert!(answers(&cache).await[1]["at"].as_i64() > Some(1));
    cache.save().await;
    assert!(!file(&profile).exists());

    cache.clear().await;
    cache.confirm("p1", "apps.list", &json!({}));
    assert!(cache.lacks("p1", "apps.list", &json!({})), "cleared, so it is asked for whole");
    assert!(!cache.lacks("p1", "notif.list", &json!({})), "never kept");
}

#[tokio::test]
async fn a_write_still_running_loses_to_a_quit_and_to_a_clear() {
    let profile = tempfile::tempdir().unwrap();
    let cache = DiskCache::new(profile.path());
    answers(&cache).await;
    keep(&cache, "apps.list", json!({}), json!({ "apps": [] }));
    let running = cache.take_dirty();
    // Nothing changed since: quitting still writes what the running write was going to.
    cache.flush();
    assert_eq!(written(&profile)[0]["data"], json!({ "apps": [] }));
    keep(&cache, "apps.list", json!({}), json!({ "apps": ["new"] }));
    cache.flush();
    join_all(running).await;
    assert_eq!(written(&profile)[0]["data"], json!({ "apps": ["new"] }));
    assert!(alone(&profile));

    keep(&cache, "chats.list", json!({}), json!({ "chats": [] }));
    let running = cache.take_dirty();
    cache.clear().await;
    join_all(running).await;
    assert!(!file(&profile).exists());
    assert_eq!(answers(&cache).await, [Value::Null; 0]);
}

#[tokio::test]
async fn the_answers_used_longest_ago_go_first() {
    let profile = tempfile::tempdir().unwrap();
    let cache = DiskCache::new(profile.path());
    let ask = |i: usize| keep(&cache, "files.list", json!({ "path": i }), json!({ "entries": [] }));
    (0..MAX_ANSWERS).for_each(ask);
    ask(0);
    ask(MAX_ANSWERS);
    let kept = answers(&cache).await;
    assert_eq!((kept.len(), &kept[0]["params"]), (MAX_ANSWERS, &json!({ "path": 2 })));

    cache.drop_kind("files.list", &["p1".into()]).await;
    assert_eq!((answers(&cache).await, written(&profile)), (vec![], json!([])));
}

#[tokio::test]
async fn images_are_fetched_once_kept_and_named_as_before() {
    let profile = tempfile::tempdir().unwrap();
    let cache = DiskCache::new(profile.path());
    let thumb = ImageId::FileThumb { path: "/a.jpg".into(), size: 5, modified: 9 };
    let asked = Arc::new(AtomicUsize::new(0));
    let ask = |answer: Option<Vec<u8>>| {
        let asked = asked.clone();
        cache.image("p1", &thumb, move || async move {
            asked.fetch_add(1, Ordering::Relaxed);
            answer
        })
    };
    // One that failed is asked for again.
    assert_eq!(ask(None).await, None);
    let (one, other) = tokio::join!(ask(Some(vec![1, 2])), ask(None));
    assert_eq!((one.as_deref(), other.as_deref()), (Some(&[1, 2][..]), Some(&[1, 2][..])));
    assert_eq!(ask(None).await.as_deref(), Some(&[1, 2][..]));
    assert_eq!(asked.load(Ordering::Relaxed), 2);
    let name = format!("file-{}", sha1_hex("5:9:/a.jpg"));
    assert!(file(&profile).with_file_name("img").join(name).exists());
    assert_eq!(cache.size().await, 2);
    cache.drop_phone("p1").await;
    assert_eq!(cache.size().await, 0);
}

#[tokio::test]
async fn cold_thumbnails_share_four_asks_while_icons_still_come() {
    let profile = tempfile::tempdir().unwrap();
    let cache = DiskCache::new(profile.path());
    let (running, peak, gate) = (Arc::new(AtomicUsize::new(0)), Arc::new(AtomicUsize::new(0)), Arc::new(Semaphore::new(0)));
    let pictures: Vec<_> = (0..16)
        .map(|i| {
            let (running, peak, gate) = (running.clone(), peak.clone(), gate.clone());
            cache.image("p1", &ImageId::PhotoThumb(i.to_string()), move || async move {
                peak.fetch_max(running.fetch_add(1, Ordering::Relaxed) + 1, Ordering::Relaxed);
                gate.acquire().await.unwrap().forget();
                running.fetch_sub(1, Ordering::Relaxed);
                None
            })
        })
        .collect();
    while running.load(Ordering::Relaxed) < 4 {
        sleep(Duration::from_millis(1)).await;
    }
    let came = Arc::new(AtomicBool::new(false));
    let icon = came.clone();
    let fetch = move || async move {
        icon.store(true, Ordering::Relaxed);
        None
    };
    cache.image("p1", &ImageId::AppIcon("app".into()), fetch).await;
    assert!(came.load(Ordering::Relaxed));
    gate.add_permits(16);
    join_all(pictures).await;
    assert_eq!(peak.load(Ordering::Relaxed), 4);
}
