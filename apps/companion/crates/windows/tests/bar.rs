mod common;

use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_types::bar::{BarData, BarOutcome};
use calm_types::bridge::{HistoryItem, HistoryPage};
use calm_types::protocol::{AppShortcut, AssistantAnswer, Choice, Feature, PhoneApp};
use calm_types::requests::{AppShortcutsGet, AssistantAsk, FilesSearch, Shortcuts};
use calm_types::{Action, PushEvent, WindowKind};
use calm_ui::testing::Live;
use common::*;
use rune::{Key, Mods};

fn open() -> Live {
    ready(bar_stage(|_| {})).open()
}

fn field(live: &Live) -> String {
    let tree = live.rt.accessibility_tree();
    let (_, field) = tree.nodes.iter().find(|(_, node)| node.author_id() == Some("bar-field")).expect("the field");
    field.value().unwrap_or_default().to_owned()
}

/// The title of the picked row.
fn picked(live: &Live) -> Option<String> {
    let tree = live.rt.accessibility_tree();
    let slot = tree.nodes.iter().filter(|(_, node)| node.author_id().is_some_and(|id| id.starts_with("slot-")));
    let at = slot.into_iter().position(|(_, node)| node.is_selected() == Some(true))?;
    titles(live).into_iter().nth(at)
}

fn titles(live: &Live) -> Vec<String> {
    let rows = live.rt.elements().into_iter().filter(|el| !el.exiting && el.key.as_deref() == Some("row-title"));
    rows.filter_map(|row| row.text).collect()
}

fn erase(live: &mut Live) {
    live.select_all();
    key(live, Key::Backspace);
}

fn answers(live: &Live, answer: AssistantAnswer) {
    live.host.answer::<AssistantAsk>(move |_| Ok(answer.clone()));
}

fn said(text: &str) -> AssistantAnswer {
    AssistantAnswer { text: Some(text.into()), chat_id: Some("chat-7".into()), failed: None, choices: None, sources: None }
}

#[test]
fn a_keystroke_has_its_rows_on_the_next_frame() {
    let mut live = open();
    assert!(live.shows("Pixel E · 76% · Same Wi-Fi"));
    live.rt.key(Key::Text("slack".into()).into());
    live.rt.frame(1.0 / 60.0);
    assert_eq!(titles(&live)[0], "Slack");
}

/// The apps whose icons were asked for, in order.
fn icons(live: &Live) -> Vec<String> {
    let app = |asked: &String| Some(asked.split_once("AppIcon(\"")?.1.split_once('"')?.0.to_owned());
    live.host.did("Image").iter().filter_map(app).collect()
}

/// More apps than are asked for at a time, the last one pinned to the first row.
fn many_apps(data: &mut BarData) {
    data.apps = (0..20).map(|n| PhoneApp { pkg: format!("com.app{n:02}"), label: format!("App {n:02}") }).collect();
    data.memory.pins = vec!["app:com.app19".into()];
}

#[test]
fn icons_no_row_shows_wait_for_the_first_opening() {
    let stage = bar_stage(many_apps);
    let now = stage.now;
    let mut data = bar_data(now);
    many_apps(&mut data);
    let mut live = ready(stage).open();
    let mut install = |live: &mut Live, pkg: &str| {
        data.apps.push(PhoneApp { pkg: pkg.into(), label: pkg.into() });
        live.push(WindowKind::Bar, &PushEvent::BarData(Arc::new(data.clone())));
    };
    install(&mut live, "com.before");
    assert_eq!(icons(&live), ["com.app19"]);
    live.push(WindowKind::Bar, &PushEvent::BarShown(now));
    assert_eq!(icons(&live).len(), 21);
    install(&mut live, "com.after");
    assert_eq!(icons(&live)[21..], ["com.after"]);
    live.write("app");
    assert_eq!(icons(&live).len(), 22, "no row asks again");
}

#[test]
fn the_first_opening_asks_for_the_icons_on_screen_first() {
    let stage = bar_stage(many_apps);
    let mut data = bar_data(stage.now);
    many_apps(&mut data);
    // It opens before any of its rows was drawn.
    let before = [PushEvent::BarData(Arc::new(data)), PushEvent::BarShown(stage.now)].map(|event| (WindowKind::Bar, event));
    let live = ready(stage.with(move |ui| ui.page_mut::<Before>().0 = before.into())).open();
    let in_order: Vec<_> = [19].into_iter().chain(0..19).map(|n| format!("com.app{n:02}")).collect();
    assert_eq!(icons(&live), in_order);
}

#[test]
fn keys_move_pick_and_run() {
    let mut live = open();
    let all = titles(&live);
    let last = all.last().cloned();
    for (step, mods, expected) in [
        (Key::Down, Mods::default(), all.get(1).cloned()),
        (Key::Up, Mods::default(), all.first().cloned()),
        (Key::Up, Mods::default(), last),
        (Key::Command('n'), CTRL, all.first().cloned()),
        (Key::Command('n'), CTRL, all.get(1).cloned()),
        (Key::Command('p'), CTRL, all.first().cloned()),
    ] {
        with_mods(&mut live, step.clone(), mods);
        assert_eq!(picked(&live), expected, "after {step:?}");
    }
    with_mods(&mut live, Key::Command('2'), CTRL);
    assert!(live.host.did("BarRun")[0].contains("SendClipboard"), "{:?}", live.host.did("BarRun"));
    assert_eq!(live.host.did("HideBar").len(), 1);
}

#[test]
fn a_run_hides_stays_or_says_why_not() {
    for (outcome, says, hides) in [
        (BarOutcome { ok: true, msg: None, stay: None }, None, 1),
        (BarOutcome { ok: true, msg: Some("Taking it".into()), stay: Some(true) }, Some("Taking it"), 0),
        (BarOutcome { ok: false, msg: Some("Ringer is locked".into()), stay: None }, Some("Ringer is locked"), 0),
        (BarOutcome { ok: false, msg: None, stay: None }, Some("That did not work"), 0),
    ] {
        let stage = bar_stage(|_| {});
        runs(&stage.host, outcome);
        let mut live = stage.open();
        live.write("slack");
        key(&mut live, Key::Enter);
        assert_eq!(live.host.did("HideBar").len(), hides, "{says:?}");
        if let Some(says) = says {
            assert!(live.shows(says), "{:?}", live.words());
            live.wait(Duration::from_secs(5));
            assert!(!live.shows(says), "the note leaves after four seconds");
        }
        assert_eq!(live.host.did("BarRemember").len(), 1, "a pick ranks higher next time");
    }
}

#[test]
fn escape_goes_back_one_step_at_a_time() {
    let mut live = open();
    answers(&live, said("Tomorrow at 9."));
    live.write("when is standup");
    while picked(&live).is_none_or(|row| !row.contains("Ponshi")) {
        key(&mut live, Key::Down);
    }
    key(&mut live, Key::Enter);
    assert!(live.shows("Tomorrow at 9."));
    live.write("slack");
    ctrl(&mut live, 'k');
    assert!(titles(&live).iter().any(|row| row.starts_with("Pin")), "{:?}", titles(&live));
    key(&mut live, Key::Escape);
    assert_eq!(field(&live), "slack");
    key(&mut live, Key::Escape);
    assert_eq!(field(&live), "");
    assert!(live.shows("Tomorrow at 9."));
    key(&mut live, Key::Escape);
    assert!(!live.shows("Tomorrow at 9."));
    assert!(live.host.did("HideBar").is_empty());
    key(&mut live, Key::Escape);
    assert_eq!(live.host.did("HideBar").len(), 1);
}

#[test]
fn an_answer_streams_in_and_its_choices_wait_for_an_arrow() {
    let mut live = open();
    live.host.hold::<AssistantAsk>();
    live.write("book a ride home");
    key(&mut live, Key::Up);
    // The mark turns while it thinks, so the window never comes to rest.
    live.rt.key(Key::Enter.into());
    live.rt.frame(1.0 / 60.0);
    assert!(live.shows("Thinking…") && live.shows("book a ride home"));
    let asked = live.host.did("Request");
    let tag = asked.iter().find_map(|a| a.split("tag: Some(\"").nth(1)?.split('"').next()).expect("a tag").to_owned();
    let piece = |text: &str| PushEvent::Delta { tag: tag.clone(), text: text.into(), bubble: false };
    live.push(WindowKind::Bar, &piece("Which app"));
    live.wait(Duration::from_millis(40));
    assert!(live.shows("Which app") && !live.shows("Thinking…"));
    live.rt.check_live_only(false);
    let drawn = live.rt.stats.commits;
    for text in [" should", " book", " it"] {
        live.rt.update(|ui, tx| ui.take_push(WindowKind::Bar, &piece(text), tx));
        live.rt.frame(0.0);
    }
    assert_eq!(live.rt.stats.commits, drawn, "pieces wait to be drawn together");
    live.wait(Duration::from_millis(40));
    assert!(live.shows("Which app should book it"), "{:?}", live.words());
    let choice = |id: &str, label: &str| Choice { id: id.into(), label: label.into(), detail: None };
    let answer = AssistantAnswer { choices: Some(vec![choice("u", "Uber"), choice("o", "Ola")]), ..said("Which app should book it?") };
    answers(&live, answer);
    live.host.release::<AssistantAsk>();
    live.settle();
    assert_eq!(titles(&live)[..2], ["Uber", "Ola"]);
    assert_eq!(picked(&live), None);
    live.host.forget();
    key(&mut live, Key::Enter);
    assert!(live.host.asked::<AssistantAsk>().is_empty(), "Enter alone never picks one");
    key(&mut live, Key::Down);
    key(&mut live, Key::Enter);
    assert_eq!(live.host.asked::<AssistantAsk>()[0].choice.as_deref(), Some("u"));
    with_mods(&mut live, Key::Enter, CTRL);
    assert!(live.host.did("BarRun")[0].contains("chat-7"), "goes on in the chat the phone keeps");
}

#[test]
fn ponshi_says_why_it_cannot_be_asked() {
    for (change, status, says) in [
        (
            (|data| data.phone.as_mut().unwrap().connected = false) as fn(&mut calm_types::bar::BarData),
            "Pixel E is away.",
            "Pixel E is away. Try again once it is back.",
        ),
        (|data| data.phone = None, "No phone paired", "No phone paired"),
        (
            |data| data.phone.as_mut().unwrap().features.retain(|feature| *feature != Feature::Assistant),
            "Turn on Assistant and chats for this computer in CalmOS on the phone.",
            "Turn on Assistant and chats for this computer in CalmOS on the phone.",
        ),
    ] {
        let mut live = bar_stage(change).open();
        live.write("tell me a story");
        key(&mut live, Key::Up);
        assert!(live.words().iter().any(|words| words == status), "{:?}", live.words());
        key(&mut live, Key::Enter);
        assert!(live.words().iter().any(|words| words == says), "{:?}", live.words());
        assert!(live.host.asked::<AssistantAsk>().is_empty());
    }
}

#[test]
fn tab_opens_a_persons_numbers_and_an_apps_shortcuts() {
    let mut live = open();
    live.host.answer::<AppShortcutsGet>(|ask| {
        assert_eq!(ask.pkg, "com.slack");
        Ok(Shortcuts { shortcuts: vec![AppShortcut { id: "new".into(), label: "New message".into() }] })
    });
    live.write("slack");
    key(&mut live, Key::Tab);
    assert_eq!(field(&live), "");
    assert_eq!(titles(&live), ["New message"]);
    key(&mut live, Key::Backspace);
    assert_eq!(field(&live), "slack", "Backspace on nothing leaves the level");
    erase(&mut live);
    live.write("ananya");
    key(&mut live, Key::Tab);
    assert!(titles(&live).len() >= 4, "two numbers, each to call and text: {:?}", titles(&live));
    with_mods(&mut live, Key::Tab, Mods::SHIFT);
    assert_eq!(field(&live), "ananya");
}

#[test]
fn a_row_can_be_pinned_and_given_a_key() {
    let mut live = open();
    live.write("slack");
    ctrl(&mut live, 'k');
    live.write("pin");
    key(&mut live, Key::Enter);
    assert!(live.shows("Slack pinned") && field(&live) == "slack");
    ctrl(&mut live, 'k');
    live.write("shortcut");
    key(&mut live, Key::Enter);
    assert!(live.shows("A key that works everywhere, so it takes over the same keys inside other apps."));
    assert_eq!(live.host.did("ShortcutRecording"), ["ShortcutRecording { on: true }"]);
    live.write("x");
    assert_eq!(field(&live), "", "a key that can't be one does nothing");
    with_mods(&mut live, Key::Command('j'), Mods { alt: true, ..CTRL });
    let saved = live.host.did("SetBarShortcut");
    assert!(saved.len() == 1 && saved[0].contains("Slack"), "{saved:?}");
    assert!(live.words().iter().any(|words| words.ends_with("runs Slack now")), "{:?}", live.words());
    assert_eq!(live.host.did("ShortcutRecording").last().unwrap(), "ShortcutRecording { on: false }");
    assert_eq!(field(&live), "slack");
}

#[test]
fn a_key_that_is_taken_keeps_listening_and_escape_or_hiding_stops() {
    for leave in [true, false] {
        let mut live = open();
        live.host.on(|_, action| match action {
            Action::SetBarShortcut { reply, .. } => {
                reply.send(Err("Ctrl Alt J is taken".into()));
                None
            }
            other => Some(other),
        });
        live.write("slack");
        ctrl(&mut live, 'k');
        live.write("shortcut");
        key(&mut live, Key::Enter);
        with_mods(&mut live, Key::Command('j'), Mods { alt: true, ..CTRL });
        assert!(live.shows("Ctrl Alt J is taken"));
        assert_eq!(live.host.did("ShortcutRecording").len(), 1);
        if leave {
            live.rt.window_focus(false);
            live.settle();
            assert_eq!(live.host.did("ShortcutRecording").len(), 2);
            live.rt.window_focus(true);
            live.settle();
        } else {
            key(&mut live, Key::Escape);
        }
        assert_eq!(live.host.did("ShortcutRecording").len(), 2);
        assert_eq!(field(&live), "slack");
    }
}

#[test]
fn history_joins_as_one_types_and_files_after_a_pause() {
    let stage = bar_stage(|_| {});
    let now = stage.now;
    let waiting = Arc::new(Mutex::new(Vec::new()));
    let asked = waiting.clone();
    stage.host.on(move |_, action| match action {
        Action::HistorySearch { query, reply } => {
            asked.lock().unwrap().push((query.text, reply));
            None
        }
        other => Some(other),
    });
    let answer = || {
        for (text, reply) in waiting.lock().unwrap().drain(..) {
            let item: HistoryItem = serde_json::from_value(serde_json::json!({
                "id": "h1", "phoneId": "fake-pixel", "phoneName": "Pixel E", "pkg": "com.whatsapp", "appName": "WhatsApp", "title": "Ananya",
                "text": format!("about {text} today"), "time": now - 90_000_000, "firstSeen": now - 90_000_000,
            }))
            .unwrap();
            reply.send(HistoryPage { items: vec![item], total: 1, ms: 1.0 });
        }
    };
    let frames = |live: &mut Live, count: usize| {
        for _ in 0..count {
            live.rt.frame(1.0 / 60.0);
        }
    };
    let mut live = stage.open();
    for letter in ["i", "n", "v", "o", "i", "c"] {
        live.rt.key(Key::Text(letter.into()).into());
        frames(&mut live, 1);
    }
    frames(&mut live, 2);
    answer();
    frames(&mut live, 2);
    assert!(live.shows("about invoic today"), "{:?}", live.words());
    live.rt.key(Key::Text("e".into()).into());
    frames(&mut live, 3);
    assert!(live.shows("about invoic today"), "the old rows stay until the new ones are there: {:?}", live.words());
    answer();
    frames(&mut live, 2);
    assert!(live.shows("about invoice today") && !live.shows("about invoic today"), "{:?}", live.words());
    assert!(live.host.asked::<FilesSearch>().is_empty(), "the phone is asked only after a pause");
    live.wait(Duration::from_millis(200));
    assert_eq!(live.host.asked::<FilesSearch>().len(), 1, "one search for the word, not one for each letter");

    let searches = live.host.did("HistorySearch").len();
    ctrl(&mut live, 'k');
    live.write("no such action");
    live.wait(Duration::from_millis(200));
    assert_eq!(live.host.did("HistorySearch").len(), searches, "a level searches only itself");

    key(&mut live, Key::Escape);
    assert!(live.shows("about invoice today"), "{:?}", live.words());
    live.select_all();
    live.rt.key(Key::Text("x".into()).into());
    frames(&mut live, 1);
    assert!(!live.shows("about invoice today"), "one letter searches nothing: {:?}", live.words());
}

#[test]
fn the_window_grows_at_once_and_shrinks_after_the_card() {
    let mut live = open();
    let full = *heights(&live.host, "ResizeBar").last().expect("the first height");
    live.host.forget();
    live.rt.key(Key::Text("qqqqzzzz".into()).into());
    for _ in 0..12 {
        live.rt.frame(1.0 / 60.0);
    }
    assert!(live.host.did("ResizeBar").is_empty(), "the card is still closing");
    live.wait(Duration::from_millis(600));
    let small = heights(&live.host, "ResizeBar");
    assert!(small.len() == 1 && small[0] < full, "{small:?} after {full}");
    live.host.forget();
    live.select_all();
    live.rt.key(Key::Backspace.into());
    live.rt.frame(1.0 / 60.0);
    live.rt.frame(1.0 / 60.0);
    assert_eq!(heights(&live.host, "ResizeBar"), [full]);
}

#[test]
fn text_is_kept_for_a_while_and_timings_go_out_as_it_hides() {
    for (away, kept) in [(5, "slack"), (600, "")] {
        let mut live = open();
        live.write("slack");
        live.rt.window_focus(false);
        live.settle();
        assert!(live.host.did("BarTimes")[0].contains("Key"));
        let later = live.rt.wall_time() + Duration::from_secs(away);
        live.rt.set_wall_time(later);
        live.rt.window_focus(true);
        let at = later.duration_since(std::time::UNIX_EPOCH).unwrap().as_millis() as i64;
        live.push(WindowKind::Bar, &PushEvent::BarShown(at));
        assert_eq!(field(&live), kept, "after {away} s");
        live.push(WindowKind::Bar, &PushEvent::BarFill("timer ".into()));
        live.write("5 min");
        assert_eq!(field(&live), "timer 5 min", "the caret waits at the end");
    }
}

#[test]
fn the_card_is_there_to_type_in_each_time_it_opens() {
    let mut live = open();
    for word in ["slack", "gmail"] {
        live.rt.window_focus(false);
        live.settle();
        let tree = live.rt.accessibility_tree();
        assert!(tree.nodes.iter().all(|(_, node)| node.author_id() != Some("bar-field")), "the hidden card is gone");
        live.rt.window_focus(true);
        let at = live.rt.wall_time().duration_since(std::time::UNIX_EPOCH).unwrap().as_millis() as i64;
        live.push(WindowKind::Bar, &PushEvent::BarShown(at));
        live.write(word);
        assert_eq!(field(&live), word, "what was there is picked, so typing replaces it");
        assert!(!titles(&live).is_empty());
    }
}

#[test]
fn opening_springs_in_and_brings_the_rows_one_after_the_other() {
    let mut live = open();
    live.rt.window_focus(false);
    live.settle();
    let at = live.rt.wall_time().duration_since(std::time::UNIX_EPOCH).unwrap().as_millis() as i64;
    live.rt.window_focus(true);
    live.rt.update(|ui, tx| ui.take_push(WindowKind::Bar, &PushEvent::BarShown(at), tx));
    let find = |live: &Live, key: &str| {
        let found = live.rt.elements().into_iter().find(|el| !el.exiting && el.key.as_deref() == Some(key));
        found.map(|el| (el.scale, el.opacity)).expect(key)
    };
    live.rt.frame(1.0 / 60.0);
    let (scale, light) = find(&live, "bar-card");
    assert!(scale < 0.98 && light < 0.5, "{scale} {light}");
    for _ in 0..5 {
        live.rt.frame(1.0 / 60.0);
    }
    assert!(find(&live, "slot-0").1 > find(&live, "slot-3").1, "the first row leads");
    for _ in 0..6 {
        live.rt.frame(1.0 / 60.0);
    }
    let (scale, light) = find(&live, "bar-card");
    assert!((scale - 1.0).abs() < 0.005 && light == 1.0, "there within 0.2 s: {scale} {light}");
}

#[test]
fn every_part_has_a_name() {
    let mut live = open();
    answers(&live, AssistantAnswer { sources: Some(vec!["https://www.example.org/a/b".into()]), ..said("Here it is.") });
    live.write("what is new");
    key(&mut live, Key::Up);
    key(&mut live, Key::Enter);
    assert!(live.shows("example.org"));
    let issues = live.a11y_audit();
    assert!(issues.is_empty(), "{issues:#?}");
    live.press("source-0");
    assert_eq!(live.host.did("OpenExternal").len(), 1);
    live.press("copy-answer");
    assert!(live.shows("Copied"));
}
