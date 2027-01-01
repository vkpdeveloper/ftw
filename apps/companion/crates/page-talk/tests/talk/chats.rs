use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_types::bridge::Refused;
use calm_types::protocol::{ChatMessage, ChatStep};
use calm_types::requests::{ChatSent, ChatsGet};
use calm_types::{Action, PushEvent, Reply, View};
use calm_ui::testing::{Live, Stage};
use rune::memo::MemoVerifyMode;
use rune::{ClipboardContent, Key};
use serde_json::json;

use crate::common::*;

type Answer = Result<ChatSent, Refused>;
/// Its tag, words, files and where the answer goes.
type Question = (String, String, Vec<PathBuf>, Reply<Answer>);

/// Questions wait here until a test answers them.
#[derive(Clone, Default)]
struct Asked(Arc<Mutex<Vec<Question>>>);

impl Asked {
    fn hear(stage: &Stage) -> Self {
        let asked = Self::default();
        let keeps = asked.clone();
        stage.host.on(move |_, action| match action {
            Action::ChatSend { text, paths, tag, reply, .. } => {
                keeps.0.lock().unwrap().push((tag, text, paths, reply));
                None
            }
            other => Some(other),
        });
        asked
    }

    fn tag(&self) -> String {
        self.0.lock().unwrap().last().expect("a question went out").0.clone()
    }

    fn answer(&self, live: &mut Live, answer: Answer) {
        let (.., reply) = self.0.lock().unwrap().pop().expect("a question went out");
        reply.send(answer);
        live.settle();
    }
}

fn open() -> (Live, Asked) {
    let stage = chats();
    let asked = Asked::hear(&stage);
    (stage.open(), asked)
}

fn delta(tag: &str, text: &str) -> PushEvent {
    PushEvent::Delta { tag: tag.into(), text: text.into(), bubble: false }
}

fn step(tag: &str, id: &str, state: &str) -> PushEvent {
    let step: ChatStep = serde_json::from_value(json!({ "kind": "tool", "label": "Looked at the weather", "state": state })).unwrap();
    PushEvent::Step { tag: tag.into(), step_id: id.into(), step }
}

fn ask(live: &mut Live, words: &str) {
    live.write(words);
    press_key(live, Key::Enter);
}

fn saved(asked: &str, answer: &str) -> Answer {
    let message = |json| serde_json::from_value::<ChatMessage>(json).unwrap();
    let messages = vec![
        message(json!({ "role": "user", "text": asked, "time": 1 })),
        message(json!({ "role": "assistant", "text": answer, "time": 2 })),
    ];
    Ok(ChatSent { chat_id: "c9".into(), title: None, text: None, messages: Some(messages) })
}

#[test]
fn an_answer_grows_once_a_frame_and_stays_in_view() {
    let (mut live, asked) = open();
    live.rt.check_live_only(false);
    assert!(live.shows("What's on your mind?"));
    assert_eq!(focused(&live).as_deref(), Some("composer-field"));
    ask(&mut live, "Tell me a long story");
    assert!(live.shows("Tell me a long story") && !live.shows("What's on your mind?"));
    let tag = asked.tag();
    live.push(MAIN, &delta("another", "Not for this one"));
    assert!(!live.shows("Not for this one"));

    for i in 0..60 {
        let before = live.rt.stats.commits;
        for word in 0..20 {
            live.rt.update(|ui, tx| ui.take_push(MAIN, &delta(&tag, &format!("word{i}-{word} ")), tx));
        }
        live.rt.frame(1.0 / 60.0);
        // The first words also bring the row they are in.
        let most = if i == 0 { 2 } else { 1 };
        assert!(live.rt.stats.commits - before <= most, "{} commits in frame {i}", live.rt.stats.commits - before);
    }
    live.wait(Duration::from_secs(1));
    assert!(live.shows("word59-19"));
    let rect = |key: &str| live.rt.elements().into_iter().find(|el| el.key.as_deref() == Some(key)).unwrap().rect;
    let (answer, composer) = (rect("chat-1-u0:a0"), rect("composer"));
    let room = composer[1] - (answer[1] + answer[3]);
    assert!(answer[3] > 800.0 && (8.0..60.0).contains(&room), "the end of it shows: {answer:?} over {composer:?}");
}

#[test]
fn a_reader_who_scrolled_up_is_left_there() {
    let (mut live, asked) = open();
    ask(&mut live, "Tell me a long story");
    let tag = asked.tag();
    live.push(MAIN, &delta(&tag, &"A line of the story.\n\n".repeat(80)));
    live.rt.wheel(700.0, 300.0, 900.0);
    live.settle();
    let turns = |live: &Live| places(live, "turns")[0].1;
    let at = turns(&live);
    live.push(MAIN, &delta(&tag, &"And another line.\n\n".repeat(20)));
    assert!((turns(&live) - at).abs() < 1.0);
}

#[test]
fn the_finished_turn_stays_as_it_is_and_the_chat_is_kept() {
    let (mut live, asked) = open();
    ask(&mut live, "Hi");
    live.push(MAIN, &delta(&asked.tag(), "Hello there"));
    let before: Vec<_> = live.words();
    live.host.forget();
    asked.answer(&mut live, saved("Hi", "Hello there"));
    assert_eq!(live.words(), before, "nothing moves or comes in again");
    assert!(live.host.asked::<ChatsGet>().is_empty(), "it is not fetched back");
    assert_eq!(live.host.did("Request").iter().filter(|did| did.contains("chats.list")).count(), 1);

    // The next question belongs to the chat it made.
    live.host.forget();
    ask(&mut live, "And you?");
    assert!(live.host.did("ChatSend")[0].contains(r#"chat_id: Some("c9")"#));
    assert!(live.shows("Hello there"));
}

#[test]
fn a_failed_turn_says_why_and_goes_again() {
    let (mut live, asked) = open();
    ask(&mut live, "Hi");
    asked.answer(&mut live, Err(Refused { code: "failed".into(), msg: "The assistant did not answer".into() }));
    assert!(live.shows("The assistant did not answer") && live.shows("Hi"));
    live.press("retry");
    assert!(!live.shows("The assistant did not answer"));
    assert_eq!(asked.0.lock().unwrap().last().unwrap().1, "Hi");
    asked.answer(&mut live, saved("Hi", "Hello"));
    assert!(live.shows("Hello") && live.words().iter().filter(|words| *words == "Hi").count() == 1);
}

/// Folded steps are still there, with no height.
fn steps_height(live: &Live) -> f32 {
    live.rt.elements().into_iter().find(|el| !el.exiting && el.key.as_deref() == Some("steps")).expect("steps").rect[3]
}

#[test]
fn steps_show_while_they_run_and_fold_when_the_answer_is_there() {
    let (mut live, asked) = open();
    ask(&mut live, "Will it rain?");
    let tag = asked.tag();
    live.push(MAIN, &step(&tag, "s1", "active"));
    assert!(live.shows("Looked at the weather") && steps_height(&live) > 20.0);
    live.push(MAIN, &step(&tag, "s1", "done"));
    live.push(MAIN, &delta(&tag, "No."));
    assert!(steps_height(&live) > 20.0, "they stay a moment");
    live.wait(Duration::from_secs(2));
    assert!(live.shows("No."));
    assert_eq!(steps_height(&live), 0.0);

    // One that was kept opens and folds by hand.
    live.press("chat-c1");
    assert_eq!(steps_height(&live), 0.0);
    for open in [true, false] {
        live.try_click_by_role("button", "Thought for 9s").unwrap();
        live.settle();
        assert_eq!(steps_height(&live) > 20.0, open);
    }
}

#[test]
fn rows_kept_from_an_earlier_draw_are_up_to_date() {
    let (mut live, asked) = open();
    live.rt.verify_memos(MemoVerifyMode::WARN);
    ask(&mut live, "Will it rain?");
    let tag = asked.tag();
    live.push(MAIN, &step(&tag, "s1", "active"));
    live.push(MAIN, &step(&tag, "s1", "done"));
    live.push(MAIN, &delta(&tag, "No."));
    live.wait(Duration::from_secs(2));
    asked.answer(&mut live, saved("Will it rain?", "No."));
    live.press("chat-c2");
    live.press("chat-c1");
    live.try_click_by_role("button", "Thought for 9s").unwrap();
    live.settle();
    live.state(|snap| {
        if let Some(phone) = &mut snap.phone {
            phone.appearance = None;
        }
    });
    live.press("chat-c2");
    live.write("And for four?");
    let own = |stale: &&String| stale.contains("memo \"u0\"") || stale.contains("memo \"work-");
    let stale: Vec<_> = live.rt.stale_memo_reuses().iter().filter(own).collect();
    assert!(stale.is_empty(), "{stale:#?}");
}

#[test]
fn files_come_by_drop_and_paste_and_go_with_the_question() {
    let folder = std::env::temp_dir().join(format!("calm-talk-{}", std::process::id()));
    std::fs::create_dir_all(&folder).unwrap();
    let file = |name: &str| {
        let path = folder.join(name);
        std::fs::write(&path, "words").unwrap();
        path
    };
    let (one, two) = (file("one.txt"), file("two.txt"));
    let (mut live, asked) = open();
    live.rt.drag_files(vec![one.clone()], Some((700.0, 300.0)));
    live.settle();
    assert!(live.shows("Drop photos or files to send"));
    live.rt.drag_files_leave();
    live.settle();
    assert!(!live.shows("Drop photos or files to send"));
    live.rt.update(|_, tx| tx.focus("add", false));
    live.settle();
    assert_eq!(focused(&live).as_deref(), Some("add"));
    live.rt.drop_files(vec![one.clone()], Some((700.0, 300.0)));
    // Files are read on a thread of their own.
    let comes = |live: &mut Live, name: &str| {
        for _ in 0..200 {
            live.settle();
            if live.shows(name) {
                return;
            }
            std::thread::sleep(Duration::from_millis(5));
        }
        panic!("{name} never came: {:?}", live.words());
    };
    comes(&mut live, "one.txt");
    assert_eq!(focused(&live).as_deref(), Some("add"), "the button that picked it keeps the keyboard");
    let draft = live.rt.elements().into_iter().find(|el| el.key.as_deref().is_some_and(|key| key.starts_with("draft-"))).unwrap();
    assert!(draft.rect[2] < 281.0, "its Remove button sits on it, not at the end of the field: {:?}", draft.rect);
    live.press("composer-field");
    paste(&mut live, &ClipboardContent::new("").with_files([two.clone()]));
    comes(&mut live, "two.txt");
    paste(&mut live, &ClipboardContent::new("What are these?"));
    press_key(&mut live, Key::Enter);
    {
        let asked = asked.0.lock().unwrap();
        assert_eq!((asked[0].1.as_str(), &asked[0].2), ("What are these?", &vec![one, two]));
    }
    std::fs::remove_dir_all(&folder).unwrap();
}

#[test]
fn a_drop_beside_the_open_chat_goes_to_the_phone() {
    let (mut live, _) = open();
    let file = PathBuf::from("/tmp/one.txt");
    live.rt.drag_files(vec![file.clone()], Some((140.0, 500.0)));
    live.settle();
    assert!(live.shows("Drop to send to Fake Pixel") && !live.shows("Drop photos or files to send"));
    live.rt.drag_files_to(Some((700.0, 300.0)));
    live.settle();
    assert!(!live.shows("Drop to send to Fake Pixel") && live.shows("Drop photos or files to send"));
    live.rt.drag_files_to(Some((140.0, 500.0)));
    live.rt.drop_files(vec![file], Some((140.0, 500.0)));
    live.settle();
    assert!(!live.shows("Drop to send to Fake Pixel"));
    assert_eq!(live.host.did("SendFiles").len(), 1);

    let mut live = chats().away().open();
    live.rt.drag_files(vec!["/tmp/one.txt".into()], Some((140.0, 500.0)));
    live.settle();
    assert!(live.shows("Connect your phone to send files"));
}

#[test]
fn wide_opens_on_a_new_chat_and_narrow_on_the_list() {
    let mut live = chats().narrow().open();
    assert!(live.shows("Weekend trip ideas") && !has(&live, "composer-field"));
    live.press("chat-c1");
    assert!(live.shows("ooh that view is lovely") && !has(&live, "chat-c2"));
    live.press("back");
    assert!(has(&live, "chat-c2"));

    // The bar's Continue in Assistant opens the chat it had.
    let mut live = messages().open();
    live.push(MAIN, &PushEvent::ChatOpen(Some("c2".into())));
    assert!(has(&live, "composer-field") && !live.shows("What's on your mind?"));
    live.press("page-notifications");
    live.push(MAIN, &PushEvent::Navigate(View::Chats));
    assert!(live.shows("What's on your mind?"), "it is opened once");
}

#[test]
fn reads_well_to_a_screen_reader() {
    let (mut live, _) = open();
    audit(&mut live);
    live.press("chat-c1");
    audit(&mut live);
}

#[test]
fn a_question_that_only_just_does_not_fit_wraps() {
    let (mut live, _asked) = open();
    let words = "Ideas for a quiet weekend near Bangalore? This is the view I liked last time, and more of it, please";
    let mut wrapped = 0;
    for length in 80..=words.len() {
        live.press("new-chat");
        ask(&mut live, &words[..length]);
        let asked = live.rt.elements().into_iter().find(|el| !el.exiting && el.text.as_deref() == Some(words[..length].trim())).unwrap();
        // Four fifths of the 768 px column, without the padding.
        assert!(asked.rect[2] <= 768.0 * 0.8 - 32.0 + 0.5, "{length}: {:?}", asked.rect);
        wrapped += usize::from(asked.rect[3] > 40.0);
    }
    assert!(wrapped > 5);
}
