//! Answers kept and refreshed the way a page sees them, over a fake host.

use std::rc::Rc;
use std::sync::Arc;
use std::time::Duration;

use calm_types::action::CachedAnswer;
use calm_types::bridge::Refused;
use calm_types::requests::{AppsList, ChatsGet, ChatsList, FilesList, FilesRoots, PhotosRecent, Request, SmsThreads};
use calm_types::{PushEvent, View, WindowKind};
use calm_ui::query::{FRESH, MAX_UNSHOWN};
use calm_ui::shell::PageSpec;
use calm_ui::testing::{Live, Stage};
use calm_ui::{Load, Ui};
use rune::{Cx, El};
use serde_json::value::to_raw_value;
use serde_json::{Value, json};

const LIST: SmsThreads = SmsThreads { limit: Some(7) };

fn page(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    let words = match ui.query(&LIST) {
        Load::Loading => "loading".to_owned(),
        Load::Failed(why) => why.msg,
        Load::Ready(data) => data.threads[0].snippet.clone(),
    };
    ui.look(cx).text(14.0, words)
}

fn threads(snippet: &str) -> Value {
    json!({ "threads": [{ "threadId": "t1", "address": "1", "snippet": snippet, "time": 1, "unread": false }] })
}

fn stage() -> Stage {
    let stage = Stage::pages([PageSpec::new(View::Apps, page), PageSpec::new(View::Lists, |ui, cx| ui.look(cx).text(14.0, "elsewhere"))]);
    says(&stage.host, "first");
    stage
}

fn says(host: &calm_ui::testing::FakeHost, snippet: &'static str) {
    host.answer_json(SmsThreads::T, move |_| Ok(threads(snippet)));
}

fn asked(live: &Live) -> usize {
    live.host.asked::<SmsThreads>().into_iter().filter(|asked| *asked == LIST).count()
}

fn go(live: &mut Live, view: View) {
    live.rt.update(|ui, _| ui.go(view, false));
    live.settle();
}

#[test]
fn a_second_visit_shows_the_last_answer_at_once_and_refreshes_behind_it() {
    let mut live = stage().open();
    assert!(live.shows("first"));
    go(&mut live, View::Lists);
    go(&mut live, View::Apps);
    assert_eq!(asked(&live), 1, "back within a few seconds");

    go(&mut live, View::Lists);
    live.wait(FRESH * 2);
    says(&live.host, "second");
    live.host.hold::<SmsThreads>();
    go(&mut live, View::Apps);
    assert_eq!(asked(&live), 2);
    assert!(live.shows("first"));
    live.host.release::<SmsThreads>();
    live.settle();
    assert!(live.shows("second"));
}

#[test]
fn an_error_shows_and_the_last_good_answer_comes_back_while_retrying() {
    let mut live = stage().open();
    live.host.refuse::<SmsThreads>("busy", "Phone is busy");
    live.rt.update(|ui, _| ui.reload(&LIST));
    live.settle();
    assert!(live.shows("Phone is busy"));
    live.host.hold::<SmsThreads>();
    live.rt.update(|ui, _| ui.reload(&LIST));
    live.settle();
    assert!(live.shows("first"));
}

/// Its list never changes: it says so to a window that has it.
fn stays_the_same(host: &calm_ui::testing::FakeHost) {
    host.answer_json(SmsThreads::T, |params| {
        if params["have"] == "h1" {
            return Ok(json!({ "same": true }));
        }
        let mut list = threads("first");
        list["hash"] = "h1".into();
        Ok(list)
    });
}

#[test]
fn an_answer_that_is_the_same_is_kept_as_it_is_and_draws_nothing() {
    let stage = stage();
    stays_the_same(&stage.host);
    let mut live = stage.open();
    live.rt.check_live_only(false);
    let list = |live: &Live| live.state.answers::<SmsThreads>().into_iter().find(|(params, ..)| *params == LIST).unwrap().1.unwrap();
    let refresh = |live: &mut Live, force: bool| {
        live.rt.update(move |ui, tx| {
            ui.refresh_shown(Some(&[SmsThreads::T]), force);
            tx.live_only();
        });
        live.settle();
    };
    let (first, drawn) = (list(&live), live.rt.stats.commits);
    refresh(&mut live, true);
    assert_eq!(asked(&live), 2);
    assert!(Rc::ptr_eq(&first, &list(&live)));
    assert_eq!(live.rt.stats.commits, drawn);
    refresh(&mut live, false);
    assert_eq!(asked(&live), 2, "confirmed a moment ago");

    live.host.refuse::<SmsThreads>("busy", "Phone is busy");
    live.rt.update(|ui, _| ui.reload(&LIST));
    live.settle();
    assert!(live.shows("Phone is busy"));
    stays_the_same(&live.host);
    refresh(&mut live, true);
    assert!(live.shows("first"), "drawn again in place of the error");

    // Changed here, so what the phone has is not the same any more.
    let mine = serde_json::from_value(threads("mine")).unwrap();
    live.rt.update(|ui, _| ui.write_query(&LIST, |_| mine));
    live.settle();
    assert!(live.shows("mine"));
    refresh(&mut live, true);
    assert!(live.shows("first"));
}

#[test]
fn a_change_during_a_request_asks_once_more() {
    let stage = stage();
    stage.host.hold::<SmsThreads>();
    let mut live = stage.open();
    let text = PushEvent::Sms { phone_id: Some("fake-pixel".into()), message: None };
    live.push(WindowKind::Main, &text);
    live.push(WindowKind::Main, &text);
    assert_eq!(asked(&live), 1);
    live.host.release::<SmsThreads>();
    live.settle();
    assert_eq!(asked(&live), 2);
}

#[test]
fn what_is_missing_is_asked_for_again_only_when_the_answer_on_its_way_lacks_it() {
    fn lacks(ui: &Ui, snippet: &str) -> bool {
        let lists = ui.answers::<SmsThreads>();
        !lists.iter().any(|(asked, data, _)| *asked == LIST && data.as_ref().is_some_and(|data| data.threads[0].snippet == snippet))
    }
    let mut live = stage().open();
    says(&live.host, "second");
    for (snippet, asks) in [("second", 2), ("third", 4)] {
        live.host.hold::<SmsThreads>();
        live.rt.update(move |ui, _| {
            ui.reload(&LIST);
            ui.reload_while(&LIST, move |ui| lacks(ui, snippet));
            ui.reload_while(&LIST, move |ui| lacks(ui, snippet));
        });
        live.host.release::<SmsThreads>();
        live.settle();
        assert_eq!(asked(&live), asks, "{snippet}");
    }
    live.rt.update(|ui, _| ui.reload_while(&LIST, |ui| lacks(ui, "second")));
    live.settle();
    assert_eq!(asked(&live), 4, "it is here already");
}

#[test]
fn a_local_write_is_not_undone_by_an_answer_asked_for_before_it() {
    let stage = stage();
    stage.host.hold::<SmsThreads>();
    let mut live = stage.open();
    says(&live.host, "older");
    let mine = serde_json::from_value(threads("mine")).unwrap();
    live.rt.update(|ui, _| ui.write_query(&LIST, |_| mine));
    live.settle();
    assert!(live.shows("mine"));
    // The first answer comes back older than the write; it is dropped and the phone asked again, which is held too.
    let mut waiting = Vec::new();
    live.host.on(move |_, action| match action {
        calm_types::Action::Request { t: SmsThreads::T, reply, .. } => {
            waiting.push(reply);
            None
        }
        other => Some(other),
    });
    live.host.release::<SmsThreads>();
    live.settle();
    assert!(live.shows("mine"));
    assert_eq!(asked(&live), 2);
}

#[test]
fn refresh_asks_for_what_is_on_screen_and_leaves_the_rest_for_its_next_visit() {
    let mut live = stage().open();
    let there = FilesList { path: "/b".into() };
    live.rt.update(|ui, _| ui.warm(&FilesList { path: "/b".into() }));
    live.settle();
    live.host.forget();
    live.rt.update(|ui, _| ui.refresh_shown(Some(&[SmsThreads::T, FilesList::T]), true));
    live.settle();
    assert_eq!((asked(&live), live.host.asked::<FilesList>().len()), (1, 0));
    live.rt.update(move |ui, _| ui.warm(&there));
    live.settle();
    assert_eq!(live.host.asked::<FilesList>().len(), 1, "out of date, though it is young");
}

#[test]
fn each_phone_has_its_own_answers_and_an_unpaired_phone_loses_them() {
    let mut live = stage().open();
    live.rt.update(|ui, _| ui.warm(&ChatsList {}));
    live.settle();
    live.host.hold::<SmsThreads>();
    live.state(|snap| {
        let mut other = snap.phones[0].clone();
        other.id = "other".into();
        snap.phones.push(other);
        snap.phone.as_mut().unwrap().id = "other".into();
    });
    assert!(live.shows("loading"));
    live.state(|snap| snap.phone.as_mut().unwrap().id = "fake-pixel".into());
    assert!(live.shows("first"));
    live.state(|snap| {
        snap.phones.remove(0);
        snap.phone.as_mut().unwrap().id = "other".into();
    });
    live.state(|snap| {
        snap.phones[0].id = "fake-pixel".into();
        snap.phone.as_mut().unwrap().id = "fake-pixel".into();
    });
    assert!(live.shows("loading"));
}

#[test]
fn an_answer_from_the_last_run_shows_until_the_phone_says_more() {
    let kept = Arc::new(CachedAnswer {
        phone_id: "fake-pixel".into(),
        t: SmsThreads::T.into(),
        params: json!({ "limit": 7 }),
        at: 1,
        data: to_raw_value(&threads("kept")).unwrap(),
    });
    let (first, again) = (kept.clone(), kept.clone());
    let stage = stage().with(move |ui| ui.queries.seed(vec![first]));
    stage.host.hold::<SmsThreads>();
    let mut live = stage.open();
    assert!(live.shows("kept"));
    assert_eq!(Arc::strong_count(&kept), 2, "read, its text is let go");
    assert_eq!(asked(&live), 1);
    live.host.release::<SmsThreads>();
    live.settle();
    assert!(live.shows("first"));
    live.rt.update(move |ui, _| ui.queries.seed(vec![again]));
    live.settle();
    assert!(live.shows("first"), "a kept answer never replaces one this run has");
    assert_eq!(Arc::strong_count(&kept), 1);
}

/// Fetches folders no window shows.
fn fetch_folders(live: &mut Live, name: &str, count: usize) {
    let paths: Vec<_> = (0..count).map(|i| format!("/{name}/{i}")).collect();
    live.rt.update(move |ui, _| {
        for path in paths {
            ui.warm(&FilesList { path });
        }
    });
    live.settle();
}

fn has_folder(live: &Live, path: &str) -> bool {
    live.state.answers::<FilesList>().iter().any(|(asked, data, _)| asked.path == path && data.is_some())
}

#[test]
fn past_a_limit_the_answers_shown_longest_ago_go_first() {
    fn folder(ui: &Ui, cx: &mut Cx<Ui>) -> El {
        ui.query(&FilesList { path: "/seen".into() });
        ui.look(cx).text(14.0, "folder")
    }
    let elsewhere = PageSpec::new(View::Lists, |ui, cx| ui.look(cx).text(14.0, "elsewhere"));
    let mut live = Stage::pages([PageSpec::new(View::Apps, folder), elsewhere]).open();
    live.host.hold::<ChatsGet>();
    live.rt.update(|ui, _| ui.warm(&ChatsGet { chat_id: "c1".into() }));
    fetch_folders(&mut live, "old", 20);
    // Shown again after those, then left.
    go(&mut live, View::Lists);
    go(&mut live, View::Apps);
    go(&mut live, View::Lists);
    fetch_folders(&mut live, "new", MAX_UNSHOWN - 11);
    fetch_folders(&mut live, "last", 1);
    assert!(!has_folder(&live, "/old/0"));
    assert!(has_folder(&live, "/old/19") && has_folder(&live, "/seen") && has_folder(&live, "/new/0"));
    assert!(live.state.answers::<FilesList>().len() <= MAX_UNSHOWN + 1);

    go(&mut live, View::Apps);
    fetch_folders(&mut live, "more", MAX_UNSHOWN + 1);
    fetch_folders(&mut live, "last", 1);
    assert!(!has_folder(&live, "/new/0"));
    assert!(has_folder(&live, "/seen"), "on screen");
    live.host.release::<ChatsGet>();
    live.settle();
    assert!(live.state.answers::<ChatsGet>()[0].1.is_some(), "on its way all along");
}

#[test]
fn what_connecting_fetched_ahead_is_never_let_go() {
    let mut live = stage().open();
    live.state(|snap| snap.phone.as_mut().unwrap().connected = false);
    live.state(|snap| snap.phone.as_mut().unwrap().connected = true);
    live.wait(Duration::from_secs(2));
    fetch_folders(&mut live, "a", MAX_UNSHOWN + 1);
    fetch_folders(&mut live, "b", 1);
    assert!(!has_folder(&live, "/a/0"));
    let ui = &live.state;
    assert!(ui.answers::<SmsThreads>().iter().any(|(asked, ..)| asked.limit == Some(60)));
    assert_eq!((ui.answers::<AppsList>().len(), ui.answers::<ChatsList>().len()), (1, 1));
    assert_eq!((ui.answers::<PhotosRecent>().len(), ui.answers::<FilesRoots>().len()), (1, 1));
}

#[test]
fn an_answer_that_is_not_what_was_asked_for_is_a_plain_failure() {
    let mut live = stage().open();
    live.host.answer_json(ChatsGet::T, |_| Ok(json!({ "messages": 3 })));
    live.rt.update(|ui, _| {
        ui.request(ChatsGet { chat_id: "c1".into() }, |ui, tx, answer: Result<_, Refused>| ui.toast(tx, answer.unwrap_err().msg));
    });
    live.settle();
    assert!(live.shows("The phone did not respond"));
}
