use std::path::PathBuf;
use std::rc::Rc;
use std::time::Duration;

use calm_types::PushEvent;
use calm_types::action::Sent;
use calm_types::bridge::{Held, HeldSend};
use calm_types::protocol::Contact;
use calm_types::requests::{Contacts, ContactsSearch, Messages, SmsMessages, SmsRead, SmsThreads, Threads};
use calm_ui::testing::Live;
use rune::{ClipboardContent, Key, KeyEvent};
use serde_json::json;

use crate::common::*;

const MOM: &str = "+919800000001";

fn with_mom() -> Live {
    let mut live = messages().open();
    live.press("thread-t1");
    live
}

fn long(count: i64) -> Live {
    let stage = messages();
    long_thread(&stage, count);
    let mut live = stage.open();
    live.press("thread-t1");
    live
}

fn write_to_mom(live: &mut Live, words: &str) {
    live.press("text-message");
    live.write(words);
}

/// Turns the wheel over the texts.
fn wheel(live: &mut Live, by: f32) {
    let (x, y) = live.find("texts-scroll").expect("the texts");
    live.rt.wheel(x, y, by);
}

#[test]
fn what_shows_is_read_here_and_on_the_phone() {
    let mut live = messages().open();
    assert!(live.host.asked::<SmsRead>().is_empty());
    live.press("thread-t1");
    let read: Vec<String> = live.host.asked::<SmsRead>().into_iter().map(|read| read.thread_id).collect();
    assert_eq!(read, ["t1"]);
    let threads = live.state.threads().ready().unwrap().clone();
    assert!(threads.threads.iter().all(|thread| thread.thread_id != "t1" || !thread.unread));
    assert!(Rc::ptr_eq(&threads, live.state.threads().ready().unwrap()), "made once while nothing changes");

    // Without the window's focus nobody has seen the next one.
    live.host.forget();
    live.rt.window_focus(false);
    let late = threads.threads[0].time + 60_000;
    let push = PushEvent::Sms { phone_id: Some("fake-pixel".into()), message: Some(text("m9", "Are you there?", late, false)) };
    live.push(MAIN, &push);
    assert!(live.shows("Are you there?"));
    assert!(live.state.threads().ready().unwrap().threads[0].unread);
    assert!(live.host.asked::<SmsRead>().is_empty());
    live.rt.window_focus(true);
    live.settle();
    assert_eq!(live.host.asked::<SmsRead>().len(), 1);
}

#[test]
fn a_long_conversation_opens_at_the_newest_and_builds_only_what_shows() {
    let mut live = long(1500);
    let shown = places(&live, "text-n");
    assert_eq!(shown.last().unwrap().0, "text-n1499");
    let field = live.find("text-message-field").unwrap().1;
    assert!((0.0..120.0).contains(&(field - shown.last().unwrap().1)), "the last one is right above the field: {shown:?}");
    assert!(shown.len() < 60, "{} rows built", shown.len());
    assert_eq!(live.host.asked::<SmsMessages>().len(), 1);

    // The way up asks for a page at a time, and never for the same one twice.
    for _ in 0..400 {
        wheel(&mut live, 900.0);
        live.rt.frame(1.0 / 60.0);
    }
    live.wait(Duration::from_secs(1));
    let asked: Vec<_> = live.host.asked::<SmsMessages>().into_iter().filter_map(|ask| ask.before).collect();
    assert!(asked.len() > 5, "{} pages", asked.len());
    assert!(asked.windows(2).all(|two| two[1] < two[0]), "{asked:?}");
    assert!(places(&live, "text-n").len() < 60);
}

#[test]
fn older_texts_come_in_above_without_moving_what_is_read() {
    let mut live = long(400);
    live.host.hold::<SmsMessages>();
    for _ in 0..60 {
        wheel(&mut live, 60.0);
        live.rt.frame(1.0 / 60.0);
        if live.host.asked::<SmsMessages>().len() > 1 {
            break;
        }
    }
    live.settle();
    assert_eq!(live.host.asked::<SmsMessages>().len(), 2, "one page is on its way");
    let before = places(&live, "text-n");
    live.host.release::<SmsMessages>();
    for _ in 0..4 {
        live.rt.frame(1.0 / 60.0);
        for (key, y) in places(&live, "text-n") {
            if let Some((_, was)) = before.iter().find(|(other, _)| *other == key) {
                assert!((y - was).abs() < 1.0, "{key} moved from {was} to {y}");
            }
        }
    }
    live.settle();
    // And there is more above now.
    wheel(&mut live, 4000.0);
    live.settle();
    let first: i64 = places(&live, "text-n")[0].0["text-n".len()..].parse().unwrap();
    assert!(first < 320, "{first}");
}

#[test]
fn a_new_text_shows_at_the_end_but_does_not_pull_a_reader_down() {
    let mut live = long(200);
    let send = |live: &mut Live, id: &str| {
        let now = time(live);
        live.push(MAIN, &PushEvent::Sms { phone_id: Some("fake-pixel".into()), message: Some(text(id, id, now, false)) });
    };
    send(&mut live, "fresh-1");
    let newest = places(&live, "text-fresh-1")[0].1;
    assert!((0.0..120.0).contains(&(live.find("text-message-field").unwrap().1 - newest)));
    wheel(&mut live, 500.0);
    live.settle();
    let before = places(&live, "text-n");
    send(&mut live, "fresh-2");
    let after = places(&live, "text-n");
    assert!((before[3].1 - after.iter().find(|(key, _)| *key == before[3].0).unwrap().1).abs() < 1.0);
}

#[test]
fn a_sent_text_shows_at_once_and_settles_where_it_is() {
    let mut live = with_mom();
    live.host.forget();
    write_to_mom(&mut live, "On my way");
    live.press("send-text");
    let went = live.host.did("ReplySend");
    assert!(went.len() == 1 && went[0].contains(MOM) && went[0].contains(r#"body: "On my way""#), "{went:?}");
    assert!(live.shows("On my way") && live.shows("Sending"));
    assert_eq!(focused(&live).as_deref(), Some("text-message"));
    let sent = places(&live, "sent-");
    assert_eq!(sent.len(), 1);

    // The phone stores it a moment later and says nothing, so it is asked again.
    let now = time(&mut live);
    live.host.answer::<SmsMessages>(move |_| Ok(Messages { messages: vec![text("m4", "On my way", now, true)] }));
    live.wait(Duration::from_secs(5));
    assert!(!live.shows("Sending"));
    assert_eq!(places(&live, "sent-")[0].0, sent[0].0, "it is the same row");
    assert!(places(&live, "text-m4").is_empty(), "and shows once");
}

#[test]
fn the_phone_is_asked_again_only_until_it_has_the_text() {
    // How often its texts and its thread list are asked for after one more "On my way", with so many of them stored.
    fn asks(live: &mut Live, stored: usize, listed: bool) -> (usize, usize) {
        let now = time(live);
        let texts: Vec<_> = (0..stored).map(|i| text(&format!("s{i}"), "On my way", now, true)).collect();
        live.host.answer::<SmsMessages>(move |_| Ok(Messages { messages: texts.clone() }));
        let at = if listed { now } else { 1 };
        let thread = json!({ "threadId": "t1", "address": MOM, "snippet": "On my way", "time": at, "unread": false });
        live.host.answer::<SmsThreads>(move |_| Ok(Threads { threads: vec![serde_json::from_value(thread.clone()).unwrap()] }));
        write_to_mom(live, "On my way");
        live.host.forget();
        live.press("send-text");
        live.wait(Duration::from_secs(12));
        (live.host.asked::<SmsMessages>().len(), live.host.asked::<SmsThreads>().len())
    }
    assert_eq!(asks(&mut with_mom(), 1, true), (1, 1));
    assert_eq!(asks(&mut with_mom(), 1, false), (1, 4), "the list is from before it");
    let mut live = with_mom();
    assert_eq!(asks(&mut live, 0, false), (4, 4));
    assert_eq!(asks(&mut live, 1, true), (4, 4), "one of the two is not stored yet");
}

#[test]
fn a_text_that_fails_stays_in_the_field() {
    let mut live = with_mom();
    replies(&live.host, Err("No signal"));
    write_to_mom(&mut live, "On my way");
    live.key(KeyEvent::from(Key::Enter));
    live.settle();
    assert!(live.shows("No signal") && live.shows("On my way") && !live.shows("Sending"));
}

#[test]
fn away_a_text_waits_and_can_be_let_go() {
    let mut live = with_mom();
    live.state(|snap| snap.phone.as_mut().unwrap().connected = false);
    replies(&live.host, Ok(Sent::Held));
    write_to_mom(&mut live, "On my way");
    live.press("send-text");
    let send = HeldSend::SmsSend { address: "+91 98000 00001".into(), body: "On my way".into() };
    let held = Held { send, id: "x1".into(), phone_id: "fake-pixel".into(), at: time(&mut live) };
    live.state(|snap| snap.held.push(held.clone()));
    assert!(live.shows("Waits for Fake Pixel"));
    live.press("drop-x1");
    assert_eq!(live.host.did("HeldDrop").len(), 1);

    // It went after all: it stays there as one just sent.
    live.state(|snap| {
        snap.held.clear();
        snap.phone.as_mut().unwrap().connected = true;
    });
    live.push(MAIN, &PushEvent::HeldSent { held, phone_name: "Fake Pixel".into() });
    assert!(live.shows("On my way") && live.shows("Sending"));
}

#[test]
fn pictures_come_from_the_picker_a_paste_and_are_ten_at_most() {
    let mut live = with_mom();
    live.press("add-pictures");
    let picked = vec![PathBuf::from("/tmp/a.png"), PathBuf::from("/tmp/b.jpg")];
    live.rt.resolve_file_dialog_files(Some(picked.clone())).unwrap();
    live.settle();
    assert!(live.shows("a.png") && live.shows("b.jpg"));

    live.press("text-message");
    let files = |files: Vec<PathBuf>| ClipboardContent::new("").with_files(files);
    paste(&mut live, &files(vec!["/tmp/b.jpg".into(), "/tmp/c.png".into()]));
    assert_eq!(places(&live, "file-").len(), 3, "each file once");

    live.press("file-/tmp/b.jpg/remove");
    live.press("send-text");
    assert_eq!(live.host.did("MmsSend").len(), 1);
    assert!(live.host.did("MmsSend")[0].contains(r#"["/tmp/a.png", "/tmp/c.png"]"#), "{:?}", live.host.did("MmsSend"));
    assert!(live.shows("2 pictures"));
    assert!(places(&live, "file-").is_empty());

    live.press("text-message");
    paste(&mut live, &files((0..12).map(|i| format!("/tmp/{i}.png").into()).collect()));
    assert_eq!(places(&live, "file-").len(), 10);
    assert!(live.shows("A picture text can carry 10 files at most"));
}

#[test]
fn contacts_are_found_as_one_types_and_several_make_a_group() {
    let mut live = messages().open();
    live.press("new-text");
    assert_eq!(focused(&live).as_deref(), Some("text-address"));
    live.write("mo");
    live.write("m");
    live.wait(Duration::from_millis(300));
    let asked: Vec<_> = live.host.asked::<ContactsSearch>().into_iter().map(|ask| ask.q).collect();
    assert_eq!(asked, ["mom"], "typed fast it is one search");
    let pick = places(&live, "pick-Mom")[0].0.clone();
    live.press(&pick);
    assert!(live.shows("Call me when you are free"), "the conversation there is opens");

    live.press("new-text");
    live.write("+15550100, riy");
    live.wait(Duration::from_millis(300));
    live.host.answer::<ContactsSearch>(|_| Ok(Contacts { contacts: Vec::<Contact>::new() }));
    let pick = places(&live, "pick-Riya")[0].0.clone();
    live.press(&pick);
    live.press("text-message");
    live.write("Hi both");
    live.press("send-text");
    let sent = &live.host.did("MmsSend")[0];
    assert!(sent.contains("+15550100") && sent.matches('+').count() == 2, "{sent}");
}

#[test]
fn a_first_text_becomes_the_conversation_the_phone_makes_of_it() {
    let mut live = messages().open();
    live.push(MAIN, &PushEvent::Compose { address: "+15550123".into(), name: Some("Noor".into()), thread_id: None });
    assert!(live.shows("Noor"));
    assert_eq!(focused(&live).as_deref(), Some("text-message"));
    live.write("Hello");
    live.press("send-text");
    let now = time(&mut live);
    live.host.answer::<SmsThreads>(move |_| {
        let thread = json!({ "threadId": "t9", "address": "+15550123", "name": "Noor", "snippet": "Hello", "time": now, "unread": false });
        Ok(Threads { threads: vec![serde_json::from_value(thread).unwrap()] })
    });
    live.host.answer::<SmsMessages>(move |ask| {
        assert_eq!(ask.thread_id, "t9");
        Ok(Messages { messages: vec![text("m1", "Hello", now, true)] })
    });
    live.write("and one more thing");
    live.wait(Duration::from_secs(5));
    assert!(has(&live, "thread-t9") && !live.shows("Sending"));
    assert!(live.shows("and one more thing"), "what was typed since stays");
}

#[test]
fn asked_for_from_elsewhere_a_conversation_opens_ready_to_write() {
    let mut live = messages().open();
    live.push(MAIN, &PushEvent::Compose { address: "+91 98000 00002".into(), name: None, thread_id: None });
    assert!(live.shows("Dinner tomorrow?"), "numbers are the same however they are written");
    assert_eq!(focused(&live).as_deref(), Some("text-message"));
}

#[test]
fn what_is_unsent_is_there_again() {
    let mut live = with_mom();
    write_to_mom(&mut live, "Half a tho");
    live.press("thread-t3");
    assert!(!live.shows("Half a tho"));
    live.press("page-notifications");
    live.press("page-messages");
    live.press("thread-t1");
    assert!(live.shows("Half a tho"));
}

#[test]
fn the_list_is_searched_by_name_number_and_words() {
    let mut live = messages().open();
    command(&mut live, 'f');
    for (words, found) in [("rah", vec!["thread-t3"]), ("blue tok", vec!["thread-t2"]), ("00001", vec!["thread-t1"]), ("zzz", vec![])] {
        live.write(words);
        assert_eq!(places(&live, "thread-t").into_iter().map(|(key, _)| key).collect::<Vec<_>>(), found, "{words}");
        live.select_all();
    }
    assert!(live.shows("No matches"));
}

#[test]
fn a_phone_that_shares_no_texts_says_so() {
    let stage = messages();
    stage.host.refuse::<SmsThreads>("unsupported", "no");
    assert!(stage.open().shows("This phone does not share texts"));
}

#[test]
fn reads_well_to_a_screen_reader() {
    let mut live = with_mom();
    audit(&mut live);
    live.press("new-text");
    audit(&mut live);
}

#[test]
fn a_text_that_only_just_does_not_fit_wraps() {
    let words = "Can you pick up the parcel from the shop on the corner before it closes, and maybe some milk and bread too";
    let stage = messages();
    let start = stage.now - 60_000;
    stage.host.answer::<SmsMessages>(move |_| {
        let texts = (60..words.len() as i64).rev().map(|i| text(&format!("n{i}"), &words[..i as usize], start + i, i % 2 == 0));
        Ok(Messages { messages: texts.collect() })
    });
    let mut live = stage.open();
    live.press("thread-t1");
    let all = live.rt.elements();
    let mut wrapped = 0;
    for (bubble, body) in all.iter().zip(&all[1..]).filter(|(_, el)| el.text.as_ref().is_some_and(|text| text.starts_with("Can you"))) {
        assert!(body.rect[0] + body.rect[2] <= bubble.rect[0] + bubble.rect[2] - 14.0 + 0.5, "{:?} in {:?}", body.rect, bubble.rect);
        wrapped += usize::from(body.rect[3] > 30.0);
    }
    assert!(wrapped > 3, "{wrapped}");
}

fn words_at(live: &Live, words: &str) -> [f32; 4] {
    let found = live.rt.elements().into_iter().filter(|el| !el.exiting && el.text.as_deref() == Some(words)).map(|el| el.rect);
    // The list says the newest text too, further left.
    found.max_by(|a, b| a[0].total_cmp(&b[0])).unwrap_or_else(|| panic!("no {words}"))
}

#[test]
fn a_drag_picks_out_words_across_texts() {
    let mut live = with_mom();
    let (from, to) = (words_at(&live, "Did you eat?"), words_at(&live, "Call me when you are free"));
    let (x, y) = (from[0] + 1.0, from[1] + from[3] / 2.0);
    live.rt.pointer_move(x, y);
    live.rt.pointer_down(x, y);
    live.rt.frame(1.0 / 60.0);
    for step in 1..=4 {
        let part = step as f32 / 4.0;
        live.rt.pointer_move(x + (to[0] + to[2] - x) * part, y + (to[1] + to[3] / 2.0 - y) * part);
        live.rt.frame(1.0 / 60.0);
    }
    assert_eq!(live.rt.selected_text().as_deref(), Some("Did you eat?\nYes, just now\nCall me when you are free"));
}

#[test]
fn in_a_small_window_the_name_glides_from_its_row_to_the_top() {
    let mut live = messages().narrow().open();
    let row = words_at(&live, "Mom");
    live.rt.click("thread-t1");
    live.rt.frame(1.0 / 60.0);
    let leaving = words_at(&live, "Mom");
    live.settle();
    let top = words_at(&live, "Mom");
    assert!(top[1] < row[1] - 60.0, "{row:?} to {top:?}");
    assert!((leaving[1] - row[1]).abs() < 30.0, "it starts where the row was: {row:?}, {leaving:?}");
    live.press("back");
    assert!((words_at(&live, "Mom")[1] - row[1]).abs() < 1.0);
}
