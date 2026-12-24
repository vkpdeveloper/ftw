//! Answers kept and refreshed the way a page sees them, over a fake host.

use calm_types::action::CachedAnswer;
use calm_types::bridge::Refused;
use calm_types::requests::{ChatsGet, ChatsList, FilesList, Request, SmsThreads};
use calm_types::{PushEvent, View, WindowKind};
use calm_ui::query::FRESH;
use calm_ui::shell::PageSpec;
use calm_ui::testing::{Live, Stage};
use calm_ui::{Load, Ui};
use rune::{Cx, El};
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
    let kept = || CachedAnswer {
        phone_id: "fake-pixel".into(),
        t: SmsThreads::T.into(),
        params: json!({ "limit": 7 }),
        data: threads("kept"),
        at: 1,
    };
    let stage = stage().with(move |ui| ui.queries.seed(vec![kept()]));
    stage.host.hold::<SmsThreads>();
    let mut live = stage.open();
    assert!(live.shows("kept"));
    assert_eq!(asked(&live), 1);
    live.host.release::<SmsThreads>();
    live.settle();
    assert!(live.shows("first"));
    live.rt.update(move |ui, _| ui.queries.seed(vec![kept()]));
    live.settle();
    assert!(live.shows("first"), "a kept answer never replaces one this run has");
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
