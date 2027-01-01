use std::fs;
use std::sync::Mutex;
use std::sync::atomic::AtomicI64;
use std::time::UNIX_EPOCH;

use calm_core::testing::FakePhone;
use calm_core::{Peer, Refused};
use calm_logic_host::settings::default_settings;
use calm_types::Settings;
use calm_types::protocol::{Conversation, NotifMessage};
use serde_json::{Value, json};
use tempfile::TempDir;

use super::privacy::{CODE_MASK, KnownCodes, RecentCodes, hide_codes};
use super::read::is_deleted_note;
use super::*;
use crate::lock;
use crate::testing::{connected, unheard, until};

const DAY: Millis = 24 * 60 * 60_000;
const GONE: &str = "This message was deleted";

/// A history folder with a clock of its own; each open is another start of the app.
struct Kept {
    dir: TempDir,
    now: Arc<AtomicI64>,
}

impl Kept {
    fn new() -> Self {
        Self { dir: tempfile::tempdir().unwrap(), now: Arc::new(AtomicI64::new(1_780_000_000_000)) }
    }

    fn open(&self) -> NotifHistory {
        let now = self.now.clone();
        NotifHistory::open(HistoryOptions {
            dir: self.dir.path().into(),
            // Written when a test says so.
            delay: Duration::from_secs(60),
            now: Arc::new(move || now.load(Ordering::Relaxed)),
            changed: unheard(),
        })
    }

    fn read(&self, name: &str) -> String {
        fs::read_to_string(self.dir.path().join(name)).unwrap()
    }

    fn on_disk(&self) -> String {
        self.read("base.jsonl") + &self.read("log.jsonl")
    }
}

fn phone() -> HistoryPhone {
    HistoryPhone { id: "p1".into(), name: "Pixel".into() }
}

fn notif(fields: Value) -> Notif {
    let mut all = json!({ "pkg": "com.example.chat", "appName": "Chat", "title": "Priya", "text": "hello", "time": 1000 });
    all.as_object_mut().unwrap().extend(fields.as_object().unwrap().clone());
    serde_json::from_value(all).unwrap()
}

/// A plain notification.
fn plain(key: &str, text: &str) -> Notif {
    notif(json!({ "key": key, "text": text }))
}

fn chat(messages: &[(&str, &str, Millis)]) -> Notif {
    let message = |(sender, text, time): &(&str, &str, Millis)| -> NotifMessage {
        serde_json::from_value(json!({ "sender": sender, "text": text, "time": time })).unwrap()
    };
    Notif { messages: Some(messages.iter().map(message).collect()), ..plain("w", "") }
}

fn all(text: &str) -> HistoryQuery {
    HistoryQuery { text: text.into(), pkg: None, phone_id: None, offset: None, limit: Some(200) }
}

async fn texts(history: &NotifHistory, search: &str) -> Vec<String> {
    let mut texts: Vec<_> = history.search(all(search)).await.items.into_iter().map(|item| item.text).collect();
    texts.sort();
    texts
}

async fn count(history: &NotifHistory) -> usize {
    history.search(all("")).await.total
}

/// Who, what, and "deleted" or "removed", newest first.
async fn rows(history: &NotifHistory) -> Vec<[String; 3]> {
    let items = history.search(all("")).await.items;
    items.into_iter().map(|item| [item.sender.unwrap_or(item.title), item.text, item.gone.unwrap_or_default()]).collect()
}

async fn sorted_rows(history: &NotifHistory) -> Vec<[String; 3]> {
    let mut rows = rows(history).await;
    rows.sort();
    rows
}

#[tokio::test]
async fn what_reads_the_same_is_kept_once_even_after_a_restart() {
    let kept = Kept::new();
    let history = kept.open();
    history.record(&phone(), plain("a", "Your order is packed"));
    history.record(&phone(), Notif { time: 5000, ..plain("a", "Your order is packed") });
    assert_eq!(count(&history).await, 1);
    history.record(&phone(), plain("a", "Your order is on the way"));
    history.save().await;
    let before = history.search(all("")).await.items;
    let again = kept.open();
    assert_eq!(again.search(all("")).await.items, before);
    again.record(&phone(), plain("a", "Your order is packed"));
    // Another phone's, and one under another key, are their own; one that says nothing is not kept.
    assert_eq!(count(&again).await, 2);
    again.record(&HistoryPhone { id: "p2".into(), name: "Work".into() }, plain("a", "Your order is packed"));
    again.record(&phone(), plain("b", "Your order is packed"));
    again.record(&phone(), notif(json!({ "key": "x", "title": "", "text": "" })));
    assert_eq!(count(&again).await, 4);
}

/// The ids are the Electron app's, so an entry it kept is not kept again.
#[tokio::test]
async fn ids_are_the_electron_apps() {
    let kept = Kept::new();
    let history = kept.open();
    history.record(&phone(), plain("a", "Hé \"there\"\n"));
    history.record(&phone(), chat(&[("Sam", "Two", 9)]));
    history.record(&phone(), Notif { category: Some("msg".into()), lines: Some(vec!["Asha: ok".into()]), ..plain("i", "1 new") });
    history.save().await;
    let hash = |text: &str| {
        use base64::Engine;
        use sha2::Digest;
        base64::prelude::BASE64_URL_SAFE_NO_PAD.encode(sha2::Sha256::digest(text))[..16].to_owned()
    };
    let ids = [
        hash(r#"["p1","a","Priya","Hé \"there\"\n"]"#),
        hash(r#"["p1","com.example.chat","w","Sam","Two",9]"#),
        hash(r#"["p1","line","i",0,"Priya","Asha: ok"]"#),
    ];
    let log = kept.read("log.jsonl");
    let written: Vec<Value> = log.lines().map(|line| serde_json::from_str(line).unwrap()).collect();
    assert_eq!(written.iter().map(|line| line["id"].as_str().unwrap()).collect::<Vec<_>>(), ids);
    let want = format!(
        r#"{{"id":"{}","p":"p1","pn":"Pixel","pkg":"com.example.chat","app":"Chat","ti":"Priya","s":"Sam","tx":"Two","t":9,"f":1780000000000}}"#,
        ids[1]
    );
    assert_eq!(log.lines().nth(1), Some(want.as_str()));
}

#[tokio::test]
async fn a_conversation_keeps_every_message_once_as_it_grows() {
    let history = Kept::new().open();
    let messages = [("Priya", "Dinner tonight?", 100), ("Priya", "At eight", 200), ("Rahul", "Count me in", 300)];
    for shown in [2, 3] {
        history.record(&phone(), Notif { title: "Friends".into(), ..chat(&messages[..shown]) });
    }
    assert_eq!(rows(&history).await, [["Rahul", "Count me in", ""], ["Priya", "At eight", ""], ["Priya", "Dinner tonight?", ""]]);
    let newest = &history.search(all("")).await.items[0];
    assert_eq!((newest.title.as_str(), newest.time), ("Friends", 300));
}

#[tokio::test]
async fn a_message_deleted_for_everyone_keeps_its_text_and_is_marked() {
    let kept = Kept::new();
    let history = kept.open();
    history.record(&phone(), chat(&[("Priya", "the door code is under the mat", 100)]));
    history.record(&phone(), chat(&[("Priya", GONE, 100)]));
    // Posted again for the next message, with the note still in it.
    let next = chat(&[("Priya", GONE, 100), ("Priya", "never mind", 200)]);
    history.record(&phone(), next.clone());
    let want = [["Priya", "never mind", ""], ["Priya", "the door code is under the mat", "deleted"]];
    assert_eq!(rows(&history).await, want);
    history.save().await;
    let again = kept.open();
    assert_eq!(rows(&again).await, want);
    again.record(&phone(), next);
    assert_eq!(rows(&again).await, want);
}

#[tokio::test]
async fn deleted_after_a_restart_it_still_finds_the_message() {
    let kept = Kept::new();
    let history = kept.open();
    history.record(&phone(), chat(&[("Priya", "one", 100), ("Priya", "two", 200)]));
    history.save().await;
    let again = kept.open();
    again.record(&phone(), chat(&[("Priya", GONE, 100)]));
    assert_eq!(rows(&again).await, [["Priya", "two", ""], ["Priya", "one", "deleted"]]);
}

#[tokio::test]
async fn in_a_group_only_the_one_persons_message_is_marked() {
    let history = Kept::new().open();
    let group = |first: &str| Notif {
        title: "Family".into(),
        conversation: Some(Conversation { id: "g1".into(), title: Some("Family".into()), group: true }),
        ..chat(&[("Mom", first, 100), ("Dad", "ok", 100), ("Dad", "bring cake", 300)])
    };
    history.record(&phone(), group("dinner at eight"));
    history.record(&phone(), group(GONE));
    assert_eq!(sorted_rows(&history).await, [["Dad", "bring cake", ""], ["Dad", "ok", ""], ["Mom", "dinner at eight", "deleted"]]);
}

#[tokio::test]
async fn a_note_with_no_message_to_go_with_is_kept_once_and_marks_nothing_else() {
    let history = Kept::new().open();
    history.record(&phone(), chat(&[("Priya", "hello", 50), ("Priya", "again", 60)]));
    // Read on the phone; then a message this computer never got is deleted.
    history.record(&phone(), chat(&[("Priya", GONE, 100)]));
    history.record(&phone(), chat(&[("Priya", GONE, 100), ("Priya", "next", 110)]));
    assert_eq!(rows(&history).await, [["Priya", "next", ""], ["Priya", GONE, ""], ["Priya", "again", ""], ["Priya", "hello", ""]]);
}

#[tokio::test]
async fn a_message_taken_out_from_between_others_is_marked_and_ones_that_were_read_are_not() {
    let history = Kept::new().open();
    let [a, b, c, d] = [("Priya", "a", 1), ("Priya", "b", 2), ("Priya", "c", 3), ("Priya", "d", 4)];
    history.record(&phone(), chat(&[a, b, c]));
    history.record(&phone(), chat(&[a, c]));
    assert_eq!(rows(&history).await, [["Priya", "c", ""], ["Priya", "b", "removed"], ["Priya", "a", ""]]);
    history.record(&phone(), chat(&[c, d]));
    assert_eq!(rows(&history).await, [["Priya", "d", ""], ["Priya", "c", ""], ["Priya", "b", "removed"], ["Priya", "a", ""]]);
    // Shown again after all.
    history.record(&phone(), chat(&[a, b, c, d]));
    assert!(rows(&history).await.iter().all(|row| row[2].is_empty()));
}

#[tokio::test]
async fn an_edited_message_keeps_both_readings() {
    let history = Kept::new().open();
    history.record(&phone(), chat(&[("Priya", "hi", 1), ("Priya", "at 7", 2)]));
    history.record(&phone(), chat(&[("Priya", "hi", 1), ("Priya", "at 8", 2)]));
    assert_eq!(sorted_rows(&history).await, [["Priya", "at 7", ""], ["Priya", "at 8", ""], ["Priya", "hi", ""]]);
}

#[tokio::test]
async fn a_plain_notification_replaced_by_the_note_keeps_its_text_too() {
    let history = Kept::new().open();
    let post = |key: &str, title: &str, text: &str, time| notif(json!({ "key": key, "title": title, "text": text, "time": time }));
    for (text, time) in [("the plan changed", 10), (GONE, 20), (GONE, 30)] {
        history.record(&phone(), post("p", "Priya", text, time));
    }
    assert_eq!(rows(&history).await, [["Priya", "the plan changed", "deleted"]]);
    // Another person's note under the same key is not about it.
    history.record(&phone(), post("q", "Sam", "hey", 40));
    history.record(&phone(), post("q", "Asha", GONE, 50));
    assert_eq!(rows(&history).await[..2], [["Asha", GONE, ""], ["Sam", "hey", ""]]);
}

#[test]
fn knows_the_notes_and_not_messages_that_only_talk_about_deleting() {
    for note in [
        GONE,
        "🚫 This message was deleted.",
        "Priya: This message was deleted",
        "This message was deleted by admin Rahul",
        "You deleted this message",
        "Meera unsent a message",
        "यह मैसेज डिलीट किया गया",
        "Se eliminó este mensaje",
    ] {
        assert!(is_deleted_note(note), "{note}");
    }
    let album = "Your photo was removed from the album Goa because of a report";
    for text in ["", "I deleted this message by mistake, sorry", "was this message deleted?", "deleted", album] {
        assert!(!is_deleted_note(text), "{text}");
    }
}

#[tokio::test]
async fn a_long_text_is_kept_whole_found_by_its_last_words_and_opens_in_full() {
    let kept = Kept::new();
    let history = kept.open();
    let long = format!("Start {}the very end", "and more words to read ".repeat(200));
    history.record(&phone(), plain("l", &long));
    history.save().await;
    let again = kept.open();
    let item = again.search(all("very end")).await.items.remove(0);
    assert!(item.cut == Some(true) && item.text.chars().count() < 400);
    let whole = again.entry(&item.id, "very end").await.unwrap();
    assert_eq!((&whole.text, whole.cut), (&long, None));
    let marked: Vec<_> = whole.marks.unwrap().text.unwrap().into_iter().map(|(start, end)| &long[start..end]).collect();
    assert_eq!(marked, ["very", "end"]);
    assert_eq!(again.entry("nothing", "").await, None);
}

#[tokio::test]
async fn lines_are_messages_in_a_chat_and_one_text_elsewhere() {
    let history = Kept::new().open();
    let lines = |lines: &[&str]| Some(lines.iter().map(|line| line.to_string()).collect::<Vec<_>>());
    let bundle = |of: &[&str]| Notif { category: Some("msg".into()), lines: lines(of), ..plain("i", "3 new messages") };
    history.record(&phone(), bundle(&["Asha: ok", "Sam: lunch?"]));
    history.record(&phone(), bundle(&["Asha: ok", "Sam: lunch?", "Asha: ok"]));
    assert_eq!(texts(&history, "").await, ["Asha: ok", "Asha: ok", "Sam: lunch?"]);
    let train =
        Notif { lines: lines(&["On time", "Platform 4", "Coach B2"]), sub_text: Some("work@example.com".into()), ..plain("t", "On time") };
    history.record(&phone(), train);
    // The small line beside the title is found too.
    let item = history.search(all("work")).await.items.remove(0);
    assert_eq!((item.text.as_str(), item.sub_text.as_deref()), ("On time\nPlatform 4\nCoach B2", Some("work@example.com")));
    assert_eq!(item.marks.unwrap().sub_text, Some(vec![(0, 4)]));
}

#[tokio::test]
async fn an_older_history_reads_the_same_and_takes_marks() {
    let kept = Kept::new();
    let old = [
        r#"{"id":"aaaaaaaaaaaaaaaa","p":"p1","pn":"Pixel","pkg":"com.example.chat","app":"Chat","ti":"Priya","s":"Priya","tx":"from before","t":100,"f":100}"#,
        r#"{"id":"bbbbbbbbbbbbbbbb","p":"p1","pn":"Pixel","pkg":"com.example.bank","app":"Bank","ti":"BANK","tx":"•••••• is your OTP","t":90,"f":90,"c":1}"#,
    ];
    fs::write(kept.dir.path().join("base.jsonl"), old.join("\n") + "\n").unwrap();
    let history = kept.open();
    history.compact().await;
    assert_eq!(kept.read("base.jsonl"), old.join("\n") + "\n");
    history.record(&phone(), chat(&[("Priya", GONE, 100)]));
    history.compact().await;
    assert_eq!(rows(&kept.open()).await, [["Priya", "from before", "deleted"], ["BANK", "•••••• is your OTP", ""]]);
}

#[tokio::test]
async fn a_last_line_cut_short_by_a_crash_is_skipped_and_the_rest_reads() {
    let kept = Kept::new();
    let history = kept.open();
    history.record(&phone(), plain("a", "Kept one"));
    history.record(&phone(), plain("b", "Kept two"));
    history.save().await;
    let log = kept.read("log.jsonl") + r#"{"id":"zz","p":"p1","pn":"Pix"#;
    fs::write(kept.dir.path().join("log.jsonl"), log).unwrap();
    let again = kept.open();
    assert_eq!(texts(&again, "").await, ["Kept one", "Kept two"]);
    // New lines after the torn one still read on the next start.
    again.record(&phone(), plain("c", "After the crash"));
    again.save().await;
    assert_eq!(texts(&kept.open(), "").await, ["After the crash", "Kept one", "Kept two"]);
}

#[tokio::test]
async fn a_quit_writes_what_waits_at_once() {
    let kept = Kept::new();
    let history = kept.open();
    history.record(&phone(), plain("a", "Right before quitting"));
    assert_eq!(count(&history).await, 1);
    history.flush();
    assert!(kept.read("log.jsonl").contains("Right before quitting"));
}

#[tokio::test]
async fn compaction_folds_the_log_into_the_base_and_reads_the_same() {
    let kept = Kept::new();
    fs::write(kept.dir.path().join("base.jsonl.tmp"), "{\"broken").unwrap();
    let history = kept.open();
    for at in 0..20 {
        history.record(&phone(), plain(&format!("k{at}"), &format!("Message {at}")));
    }
    history.compact().await;
    assert_eq!((kept.read("log.jsonl").as_str(), kept.read("base.jsonl").lines().count()), ("", 20));
    assert_eq!(count(&kept.open()).await, 20);
    assert_eq!(fs::read_dir(kept.dir.path()).unwrap().count(), 2);
}

#[tokio::test]
async fn a_crash_between_the_new_base_and_the_new_log_loses_and_adds_nothing() {
    let kept = Kept::new();
    let history = kept.open();
    history.record(&phone(), plain("a", "Before"));
    history.save().await;
    history.record(&phone(), plain("b", "Cleared away"));
    history.clear().await;
    history.record(&phone(), plain("c", "After"));
    history.save().await;
    let log = kept.read("log.jsonl");
    history.compact().await;
    // The old log is back, as if the crash came before it was started over.
    fs::write(kept.dir.path().join("log.jsonl"), log).unwrap();
    assert_eq!(texts(&kept.open(), "").await, ["After"]);
}

#[tokio::test]
async fn what_could_not_be_written_goes_with_the_next_write() {
    let kept = Kept::new();
    let history = kept.open();
    assert_eq!(count(&history).await, 0);
    // A folder where the log should be.
    let log = kept.dir.path().join("log.jsonl");
    fs::create_dir(&log).unwrap();
    history.record(&phone(), plain("a", "One"));
    assert!(!history.take(&phone(), "log-1".into(), Vec::new(), 3).await);
    assert_eq!(history.took_from("p1").await, None);
    fs::remove_dir(&log).unwrap();
    history.record(&phone(), plain("b", "Two"));
    history.save().await;
    assert_eq!(texts(&kept.open(), "").await, ["One", "Two"]);
}

#[tokio::test]
async fn keep_for_clear_and_forget_drop_entries_on_disk_too() {
    let kept = Kept::new();
    let history = kept.open();
    history.record(&phone(), plain("old", "Two months ago"));
    assert_eq!(count(&history).await, 1);
    kept.now.fetch_add(60 * DAY, Ordering::Relaxed);
    history.record(&phone(), plain("new", "This week"));
    history.record(&phone(), notif(json!({ "key": "a", "pkg": "com.example.bank", "appName": "Bank", "text": "Salary credited" })));
    // Forever keeps everything.
    history.prune(0, false).await;
    assert_eq!(count(&history).await, 3);
    history.prune(30, false).await;
    assert_eq!(texts(&history, "").await, ["Salary credited", "This week"]);
    history.forget("com.example.bank").await;
    for history in [&history, &kept.open()] {
        assert_eq!(texts(history, "").await, ["This week"]);
        assert_eq!(history.stats().await.apps.iter().map(|app| app.pkg.as_str()).collect::<Vec<_>>(), ["com.example.chat"]);
    }
    history.clear().await;
    assert_eq!((texts(&history, "week").await, kept.on_disk()), (vec![], String::new()));
    // It fills again from the next notification.
    history.record(&phone(), plain("new", "This week"));
    assert_eq!(count(&history).await, 1);
}

#[tokio::test]
async fn what_got_too_old_leaves_the_base_once_a_day_and_at_once_when_asked() {
    const HOUR: Millis = DAY / 24;
    let kept = Kept::new();
    let history = kept.open();
    for (text, wait) in [("First", 6 * HOUR), ("Second", 30 * DAY - 6 * HOUR), ("Third", HOUR)] {
        history.record(&phone(), plain(text, text));
        // Kept, before the clock goes on.
        count(&history).await;
        kept.now.fetch_add(wait, Ordering::Relaxed);
    }
    let in_base = |text: &str| kept.read("base.jsonl").contains(text);
    history.prune(30, false).await;
    assert_eq!((in_base("First"), in_base("Second"), kept.read("log.jsonl").as_str()), (false, true, ""));
    let rewritten = UNIX_EPOCH + Duration::from_millis(kept.now.load(Ordering::Relaxed) as u64);

    // The next one that day is a line in the log, also after a restart.
    kept.now.fetch_add(6 * HOUR, Ordering::Relaxed);
    history.prune(30, false).await;
    assert_eq!((in_base("Second"), kept.read("log.jsonl").lines().count()), (true, 1));
    assert_eq!(texts(&history, "").await, ["Third"]);
    let base = fs::File::options().write(true).open(kept.dir.path().join("base.jsonl")).unwrap();
    base.set_modified(rewritten).unwrap();
    drop(base);
    let again = kept.open();
    again.prune(30, false).await;
    assert_eq!((in_base("Second"), texts(&again, "").await), (true, vec!["Third".to_owned()]));

    // A day on, its text goes too, with nothing new to drop.
    kept.now.fetch_add(DAY, Ordering::Relaxed);
    again.prune(30, false).await;
    assert_eq!((in_base("Second"), in_base("Third"), kept.read("log.jsonl").as_str()), (false, true, ""));
    again.prune(1, true).await;
    assert_eq!(kept.on_disk(), "");
}

#[tokio::test]
async fn keeping_it_for_less_takes_the_older_texts_off_the_disk_at_once() {
    let dir = tempfile::tempdir().unwrap();
    let history =
        NotifHistory::open(HistoryOptions { now: Arc::new(|| now_ms() - 40 * DAY), ..HistoryOptions::new(dir.path().into(), unheard()) });
    history.record(&phone(), plain("old", "From last month"));
    history.compact().await;
    let keep = |days| Settings { notif_history_days: days, ..settings(true) };
    let host = HistoryHost::start(dir.path().into(), &keep(90), unheard());
    let in_base = || fs::read_to_string(dir.path().join("base.jsonl")).unwrap().contains("From last month");
    assert_eq!((texts(host.history(), "").await.len(), in_base()), (1, true));
    host.settings_changed(&keep(30));
    until("the rewrite", || !in_base()).await;
}

#[tokio::test]
async fn once_many_are_dropped_the_rest_is_still_found_opened_and_kept_once() {
    let kept = Kept::new();
    let history = kept.open();
    for text in ["Salary credited", "Dinner voucher"] {
        history.record(&phone(), notif(json!({ "key": text, "pkg": "com.example.bank", "appName": "Bank", "text": text })));
    }
    let dinners = ["Dinner at eight", "Dinner at nine"];
    for text in dinners {
        history.record(&phone(), plain(text, text));
    }
    assert_eq!(texts(&history, "dinner").await.len(), 3);
    history.forget("com.example.bank").await;
    for text in dinners {
        history.record(&phone(), plain(text, text));
    }
    assert_eq!((texts(&history, "dinner").await, texts(&history, "salary").await), (dinners.map(String::from).to_vec(), vec![]));
    for item in history.search(all("")).await.items {
        assert_eq!(history.entry(&item.id, "").await.unwrap().text, item.text);
    }
}

#[tokio::test]
async fn stats_count_entries_apps_and_bytes() {
    let kept = Kept::new();
    let history = kept.open();
    history.record(&phone(), notif(json!({ "key": "c", "pkg": "com.example.mail", "appName": "Mail", "text": "Three" })));
    history.record(&phone(), plain("a", "One"));
    history.record(&phone(), plain("b", "Two"));
    history.save().await;
    let stats = history.stats().await;
    let apps: Vec<_> = stats.apps.iter().map(|app| (app.app_name.as_str(), app.count)).collect();
    assert_eq!((stats.count, apps, stats.phones), (3, vec![("Chat", 2), ("Mail", 1)], vec![phone()]));
    assert_eq!((stats.bytes, stats.loading), (kept.read("log.jsonl").len() as u64, false));
}

#[test]
fn codes_that_are_announced_are_hidden_and_other_numbers_left_alone() {
    let hide = |text: &str, known: &[&str]| hide_codes(text, &KnownCodes::new(known.iter().copied()));
    let hidden = [
        ("482913 is your OTP for login. Do not share it with anyone.", "* is your OTP for login. Do not share it with anyone."),
        ("Your verification code is 482-913", "Your verification code is *"),
        ("Use 619204 to verify your account", "Use * to verify your account"),
        ("<#> 7731 is your code. abcDEF12345", "<#> * is your code. abcDEF12345"),
        ("G-482913 is your sign-in code", "* is your sign-in code"),
        ("आपका ओटीपी 4821 है", "आपका ओटीपी * है"),
        ("Login code: AB12CD. Valid 10 mins", "Login code: *. Valid 10 mins"),
    ];
    for (text, want) in hidden {
        let got = hide(text, &[]);
        assert_eq!((got.text, got.hid), (want.replace('*', CODE_MASK), true));
    }
    for text in [
        "Rs 5000 debited from A/c XX1234 on 12 Dec. Never share your OTP.",
        "Your order 123456 has shipped",
        "Use promo code SAVE20 for 20% off",
        "No OTP needed for 4821 points",
        "Your OTP expires on 5 Dec 2026",
        "OTP helpline: 1800 123 4567",
    ] {
        let got = hide(text, &[]);
        assert_eq!((got.text.as_str(), got.hid), (text, false));
    }
    // One the phone sent, in any spacing, but not inside a longer number.
    for text in ["Here you go: 482913", "Here you go: 482 913", "Here you go: 482-913"] {
        assert_eq!(hide(text, &["482913"]).text, format!("Here you go: {CODE_MASK}"));
    }
    assert!(!hide("Room 1482913 booked", &["482913"]).hid);
}

#[test]
fn codes_from_the_phone_are_forgotten_after_ten_minutes() {
    let mut codes = RecentCodes::default();
    codes.add("1234", 0);
    assert!(hide_codes("1234", &codes.known(60_000)).hid);
    assert!(!hide_codes("1234", &codes.known(11 * 60_000)).hid);
}

#[tokio::test]
async fn a_code_never_reaches_the_disk() {
    let kept = Kept::new();
    let history = kept.open();
    let bank = notif(json!({ "key": "s1", "title": "BANK", "text": "845212 is your OTP for the payment" }));
    history.record(&phone(), bank.clone());
    history.record(&phone(), chat(&[("Sam", "my code is 663201, verification code for the app", 5)]));
    history.save().await;
    assert!(!kept.read("log.jsonl").contains("845212") && !kept.read("log.jsonl").contains("663201"));
    let item = history.search(all("otp payment")).await.items.remove(0);
    assert_eq!((item.text, item.code_hidden), (format!("{CODE_MASK} is your OTP for the payment"), Some(true)));
    // The same notification again is still one entry.
    history.record(&phone(), bank);
    assert_eq!(count(&history).await, 2);
}

#[tokio::test]
async fn a_code_the_phone_sends_is_hidden_in_what_came_and_in_what_comes() {
    let kept = Kept::new();
    let history = kept.open();
    history.record(&phone(), plain("s", "Hello, 531907 lets you in"));
    history.save().await;
    assert!(kept.read("log.jsonl").contains("531907"));
    history.code_seen("531907");
    history.record(&phone(), plain("t", "Again, 531907 lets you in"));
    let masked = ["Again", "Hello"].map(|start| format!("{start}, {CODE_MASK} lets you in"));
    assert_eq!(texts(&history, "").await, masked);
    history.compact().await;
    assert!(!kept.on_disk().contains("531907"));
    assert_eq!(texts(&history, "531907").await, [""; 0]);
}

/// A phone that keeps its own log, as LinkNotifHistory.kt does.
struct PhoneLog {
    name: &'static str,
    items: Vec<Value>,
    n: i64,
    /// What the computer said it has.
    kept: i64,
    off: bool,
    asked: usize,
    /// The ask that fails.
    fails: usize,
}

struct LogHost {
    dir: TempDir,
    host: HistoryHost,
    peer: Peer,
    phone: FakePhone,
    log: Arc<Mutex<PhoneLog>>,
}

fn settings(on: bool) -> Settings {
    Settings { notif_history: on, notif_history_days: 0, ..default_settings() }
}

impl LogHost {
    async fn new(on: bool, per_page: usize) -> Self {
        let (phone, peer) = connected(&["notifHistory"]).await;
        let log = PhoneLog { name: "log-1", items: Vec::new(), n: 0, kept: 0, off: false, asked: 0, fails: 0 };
        let log = Arc::new(Mutex::new(log));
        let answers = log.clone();
        phone.on("notif.history", move |request| {
            let mut log = lock(&answers);
            log.asked += 1;
            if log.asked == log.fails {
                return Err(Refused { code: "failed".into(), msg: "closed".into() });
            }
            if request.bool("off") == Some(true) {
                log.off = true;
                return Ok(json!({ "log": log.name, "items": [], "last": log.n }));
            }
            let after = if request.str("log") == Some(log.name) { request.int("after").unwrap_or(0) } else { 0 };
            log.kept = after;
            log.items.retain(|item| item["n"].as_i64() > Some(after));
            let items: Vec<_> = log.items.iter().take(per_page).cloned().collect();
            let last = items.last().map_or(json!(after), |item| item["n"].clone());
            Ok(json!({ "log": log.name, "items": items, "last": last }))
        });
        let dir = tempfile::tempdir().unwrap();
        let host = HistoryHost::start(dir.path().into(), &settings(on), unheard());
        Self { dir, host, peer, phone, log }
    }

    fn add(&self, notif: Notif) {
        let mut log = lock(&self.log);
        log.n += 1;
        let mut item = serde_json::to_value(logged(notif)).unwrap();
        item["n"] = log.n.into();
        log.items.push(item);
    }

    async fn take(&self) {
        self.host.take_log(&phone(), &self.peer).await;
    }

    async fn texts(&self) -> Vec<String> {
        texts(self.host.history(), "").await
    }
}

#[tokio::test]
async fn what_came_while_the_computer_was_away_is_taken_then_dropped_on_the_phone() {
    let mut away = LogHost::new(true, 2).await;
    away.add(chat(&[("Priya", "read this before I delete it", 100)]));
    away.add(chat(&[("Priya", GONE, 100)]));
    for (key, text) in [("x", "Gone in a blink"), ("y", "Last one"), ("z", "And another")] {
        away.add(plain(key, text));
    }
    away.take().await;
    assert_eq!(away.texts().await, ["And another", "Gone in a blink", "Last one", "read this before I delete it"]);
    let on_phone = |log: &PhoneLog| (log.items.len(), log.kept, log.asked);
    assert_eq!(on_phone(&lock(&away.log)), (0, 5, 4));
    // After a restart it goes on where it was, and gets nothing twice.
    away.add(plain("a", "Later"));
    away.host = HistoryHost::start(away.dir.path().into(), &settings(true), unheard());
    away.take().await;
    assert_eq!((away.texts().await.len(), on_phone(&lock(&away.log))), (5, (0, 6, 6)));
    // Clearing does not bring it back, and a new log starts over.
    away.host.clear().await;
    away.take().await;
    assert_eq!(away.texts().await, [""; 0]);
    {
        let mut log = lock(&away.log);
        (log.name, log.n) = ("log-2", 0);
    }
    away.add(plain("a", "Two"));
    away.take().await;
    assert_eq!(away.texts().await, ["Two"]);
    away.phone.hang_up();
}

#[tokio::test]
async fn with_the_history_off_nothing_is_kept_and_the_phone_is_told() {
    let off = LogHost::new(false, 2).await;
    off.add(plain("a", "Private"));
    off.take().await;
    assert!(lock(&off.log).off);
    off.host.record(&phone(), plain("b", "Off"));
    off.host.settings_changed(&settings(true));
    off.host.record(&phone(), plain("c", "On"));
    assert_eq!(off.texts().await, ["On"]);
    let odd = HistoryQuery { text: "x".repeat(5000), limit: Some(usize::MAX), ..all("") };
    assert_eq!(off.host.search(odd).await.items, []);
}

#[tokio::test]
async fn one_that_cannot_be_read_does_not_hold_up_the_rest() {
    let away = LogHost::new(true, 1).await;
    for text in ["One", "Two", "Three"] {
        away.add(plain(text, text));
    }
    lock(&away.log).items[1]["key"] = json!(7);
    lock(&away.log).items[2]["time"] = json!("late");
    away.take().await;
    assert_eq!(away.texts().await, ["One", "Three"]);
    assert_eq!(lock(&away.log).kept, 3);
}

#[tokio::test]
async fn a_drop_halfway_loses_nothing() {
    let away = LogHost::new(true, 1).await;
    for text in ["One", "Two", "Three"] {
        away.add(plain(text, text));
    }
    lock(&away.log).fails = 3;
    away.take().await;
    assert_eq!(away.texts().await, ["One", "Two"]);
    away.take().await;
    assert_eq!(away.texts().await, ["One", "Three", "Two"]);
}

#[tokio::test]
async fn news_while_it_is_being_taken_is_taken_too_in_one_round_at_a_time() {
    let away = LogHost::new(true, 2).await;
    away.add(plain("a", "One"));
    let more = async {
        while lock(&away.log).asked == 0 {
            tokio::task::yield_now().await;
        }
        away.add(plain("b", "Two"));
        let asked = lock(&away.log).asked;
        // Both end at once: the round that runs goes on for them.
        away.take().await;
        away.take().await;
        assert_eq!(lock(&away.log).asked, asked);
    };
    tokio::join!(away.take(), more);
    assert_eq!(away.texts().await, ["One", "Two"]);
}

#[tokio::test]
async fn a_phone_that_repeats_itself_is_not_asked_for_ever() {
    let away = LogHost::new(true, 2).await;
    let asked = Arc::new(Mutex::new(0));
    let count = asked.clone();
    let mut item = serde_json::to_value(logged(plain("a", "One"))).unwrap();
    item["n"] = 1.into();
    away.phone.on("notif.history", move |_| {
        *lock(&count) += 1;
        Ok(json!({ "log": "x", "items": [item], "last": 1 }))
    });
    away.take().await;
    assert_eq!(*lock(&asked), 2);
}
