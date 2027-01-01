//! What the window does with what the person and the phone do.

use std::path::PathBuf;
use std::time::Duration;

use calm_logic::shareprotection::PROTECTION_TITLE;
use calm_logic_mirror::frame::{Size, Turn};
use calm_types::PushEvent;
use calm_types::bridge::{DropProgress, MirrorDo, MirrorPrefs};
use calm_types::protocol::{ControlNav, InputOp};
use calm_types::requests::{
    ControlInput, ControlNavPress, ControlPinchDown, ControlResume, ControlStop, ControlTouchDown, DeviceVolume, DndSet, LauncherOpen,
    ProfileSet, ScreenKey, ScreenSet, ScreenStart, ScreenWake,
};
use calm_ui::testing::PRIMARY;
use rune::{Ime, Key, KeyEvent, MagnifyEvent, Mods, WheelEvent};
use serde_json::json;

use super::phone::{Phone, quiet_prefs, stage, started, stream};
use crate::hands::{FIRST_BUTTON, SCREEN};

const NONE: Mods = Mods::NONE;
const PRIMARY_SHIFT: Mods = Mods { shift: true, ..PRIMARY };

fn text(words: &str) -> Key {
    Key::Text(words.into())
}

/// Presses and answers, all pictures in place: a share that goes on.
fn live() -> Phone {
    let mut phone = Phone::open();
    // Only the shape of the window is about the picture itself, so this share needs none.
    phone.set(|page| page.share.pictured = true);
    phone.live.host.forget();
    phone
}

fn navs(phone: &Phone) -> Vec<ControlNav> {
    phone.live.host.asked::<ControlNavPress>().into_iter().map(|press| press.action).collect()
}

fn paused(phone: &Phone) -> Vec<bool> {
    phone.live.host.asked::<ScreenSet>().into_iter().filter_map(|set| set.paused).collect()
}

fn focused(phone: &Phone) -> Option<String> {
    phone.live.elements().into_iter().find(|el| el.focused).and_then(|el| el.key)
}

fn typed(phone: &Phone) -> String {
    let ops = phone.live.host.asked::<ControlInput>().into_iter().flat_map(|input| input.ops);
    ops.map(|op| match op {
        InputOp::Text { text, .. } => text,
        other => format!("[{other:?}]"),
    })
    .collect()
}

#[test]
fn it_asks_to_share_and_again_after_a_no() {
    let (stage, video) = stage(MirrorPrefs { low_latency: true, ..quiet_prefs() }, started(320, 704));
    stage.host.refuse::<ScreenStart>("denied", "");
    stage.host.answer_json("screen.wake", |_| Ok(json!({ "on": true })));
    let mut phone = Phone::on(stage, video);
    let asked = phone.live.host.asked::<ScreenStart>();
    assert_eq!(asked.len(), 1);
    assert!(asked[0].max_size.is_some_and(|size| size > 500) && asked[0].rotate == Some(true), "{asked:?}");
    assert_eq!(asked[0].low_latency, Some(true), "it starts with what was chosen");
    assert!(phone.live.find("try-again").is_some(), "{:?}", phone.live.words());
    assert!(phone.live.find_by_role("textbox", "Type on the phone").is_err());

    phone.live.host.answer_json("screen.start", |_| Ok(started(320, 704)));
    phone.live.press("try-again");
    assert_eq!(phone.live.host.asked::<ScreenWake>().len(), 1);
    assert_eq!(phone.live.host.asked::<ScreenStart>().len(), 2);
    assert!(phone.page().controls());
    assert!(phone.live.find("try-again").is_none());
    let shapes = phone.live.host.did("MirrorLayout");
    assert!(shapes.last().unwrap().contains("(320, 704)"), "{shapes:?}");
}

#[test]
fn control_stops_here_and_comes_back() {
    let mut phone = live();
    phone.near();
    phone.live.host.answer_json("control.resume", |_| Ok(json!({ "control": true })));
    phone.live.press("stop-control");
    assert_eq!(phone.live.host.asked::<ControlStop>().len(), 1);
    assert!(phone.live.find("Back").is_none() && phone.live.find("stop-control").is_none());
    phone.live.press("take-control");
    assert_eq!(phone.live.host.asked::<ControlResume>().len(), 1);
    assert!(phone.live.find("Back").is_some());

    // Stopped on the phone: that holds until a new share.
    phone.push(PushEvent::ControlState(false));
    assert!(phone.live.find("take-control").is_none() && phone.live.shows("View only"));
}

#[test]
fn the_side_keys_repeat_only_for_volume() {
    let mut phone = live();
    for (label, action, repeats) in
        [("Volume up", ControlNav::VolumeUp, true), ("Volume down", ControlNav::VolumeDown, true), ("Lock screen", ControlNav::Lock, false)]
    {
        phone.live.host.forget();
        let (x, y) = phone.live.find(label).unwrap_or_else(|| panic!("no {label}"));
        phone.live.pointer_down(x, y);
        phone.live.frame(1.0 / 60.0);
        assert_eq!(phone.page().hands.holding, Some(action));
        assert_eq!(navs(&phone), [action], "pressed at once");
        phone.live.wait(Duration::from_secs(2));
        assert_eq!(navs(&phone).len() > 3, repeats, "{label}: {:?}", navs(&phone));
        phone.live.pointer_up(x, y);
        phone.live.settle();
        assert_eq!(phone.page().hands.holding, None);
        let so_far = navs(&phone).len();
        phone.live.wait(Duration::from_secs(1));
        assert_eq!(navs(&phone).len(), so_far, "{label} let go");
    }
}

#[test]
fn keys_go_to_the_phone_and_shortcuts_stay() {
    let mut phone = live();
    assert_eq!(focused(&phone).as_deref(), Some(SCREEN), "the phone has the keyboard from the start");
    for letter in ["h", " ", "i"] {
        phone.key(text(letter), NONE);
    }
    phone.until("the letters went out", |phone| typed(phone) == "h i");
    phone.key(Key::Escape, NONE);
    assert_eq!(navs(&phone), [ControlNav::Back]);

    phone.key(Key::Command('t'), PRIMARY_SHIFT);
    assert_eq!(phone.live.host.did("MirrorOnTop").len(), 1);
    assert_eq!(typed(&phone), "h i", "a shortcut types nothing");

    // F6 goes to the window's buttons, and Escape back to the phone.
    phone.key(Key::Function(6), NONE);
    assert_eq!(focused(&phone).as_deref(), Some(FIRST_BUTTON));
    assert!(phone.page().hands.on_buttons);
    phone.key(Key::Escape, NONE);
    assert!(!phone.page().hands.on_buttons);
    assert_eq!(navs(&phone).len(), 1, "that Escape was the window's");
    phone.key(text("o"), NONE);
    phone.until("typing goes on", |phone| typed(phone) == "h io");
    phone.key(Key::Tab, NONE);
    phone.until("Tab is the phone's too", |phone| typed(phone).contains("key: Tab"));
    assert_eq!(focused(&phone).as_deref(), Some(SCREEN));
}

#[test]
fn an_input_method_sends_words_once_they_are_done() {
    let mut phone = live();
    phone.live.rt.hooks.on_ime = Some(crate::on_ime);
    phone.live.ime(Ime::Preedit("にほ".into(), None, Vec::new()));
    phone.live.settle();
    assert!(phone.live.shows("にほ"));
    assert_eq!(typed(&phone), "");
    phone.live.ime(Ime::Preedit(String::new(), None, Vec::new()));
    phone.live.ime(Ime::Commit("日本".into()));
    phone.live.settle();
    phone.until("the words went out", |phone| typed(phone) == "日本");
    assert!(!phone.live.shows("にほ"));
}

#[test]
fn right_and_middle_clicks_and_the_wheel_work_the_phone() {
    let mut phone = live();
    let screen = phone.screen();
    let (x, y) = ((screen.x + screen.width / 2.0) as f32, (screen.y + screen.height / 2.0) as f32);
    phone.live.pointer_move(x, y);
    phone.live.secondary_down(x, y);
    phone.live.secondary_up(x, y);
    phone.live.settle();
    assert_eq!(navs(&phone), [ControlNav::Back]);
    assert!(phone.live.host.did("MirrorMenu").is_empty(), "a right click on the screen is the phone's");

    phone.live.wheel_event(WheelEvent::new(0.0, 30.0).at(x, y));
    phone.live.settle();
    let down = phone.live.host.asked::<ControlTouchDown>();
    assert_eq!(down.len(), 1, "one finger follows the wheel");
    phone.until("the finger lifts", |phone| phone.live.host.did("ControlTouch").last().is_some_and(|touch| touch.contains("Up")));

    let commits = phone.live.present_view_commits();
    for _ in 0..4 {
        phone.live.magnify_event(MagnifyEvent::new(0.1).at(x, y));
        phone.live.frame(1.0 / 60.0);
    }
    assert_eq!(phone.live.present_view_commits(), commits, "a pinch commits nothing");
    assert_eq!(phone.live.host.asked::<ControlPinchDown>().len(), 1);

    // Around the phone, a right click opens the options.
    phone.live.secondary_down(4.0, 40.0);
    phone.live.secondary_up(4.0, 40.0);
    phone.live.settle();
    let menus = phone.live.host.did("MirrorMenu");
    assert_eq!(menus.len(), 1);
    assert!(menus[0].contains("live: true") && menus[0].contains("control: true"), "{menus:?}");
}

#[test]
fn more_for_the_phone() {
    let mut phone = live();
    let screen = phone.screen();
    phone.near();
    phone.live.host.answer_json("profile.set", |_| Ok(json!({})));
    phone.live.press("More");
    assert!(phone.live.find("more-panel").is_some());
    phone.live.press("media-up");
    assert_eq!(phone.live.host.asked::<DeviceVolume>().last(), Some(&DeviceVolume { step: Some(1), level: None }));
    phone.live.press("dnd");
    assert_eq!(phone.live.host.asked::<DndSet>(), [DndSet { on: true }]);
    let mut profiles = phone.live.elements().into_iter().filter_map(|el| el.key).filter(|key| key.starts_with("profile-"));
    phone.live.press(&profiles.next_back().expect("another profile"));
    assert_eq!(phone.live.host.asked::<ProfileSet>().len(), 1);
    assert!(phone.live.find("more-panel").is_some(), "presses in it leave it open");
    phone.live.press("Tasks");
    assert_eq!(phone.live.host.asked::<LauncherOpen>().len(), 1);
    assert!(phone.live.find("more-panel").is_none());
    phone.live.pointer_move(screen.x as f32 + 40.0, screen.y as f32 + 60.0);
    phone.until("the buttons hide again", |phone| !phone.page().hands.near);
    phone.near();

    // A press beside it, Escape, and its own button close it.
    for close in 0..3 {
        phone.live.press("More");
        assert!(phone.live.find("more-panel").is_some(), "{close}");
        match close {
            0 => {
                phone.live.pointer_move(screen.x as f32 + 40.0, screen.y as f32 + 60.0);
                phone.live.pointer_down(screen.x as f32 + 40.0, screen.y as f32 + 60.0);
                phone.live.pointer_up(screen.x as f32 + 40.0, screen.y as f32 + 60.0);
                phone.live.settle();
            }
            1 => phone.key(Key::Escape, NONE),
            _ => phone.live.press("More"),
        }
        assert!(phone.live.find("more-panel").is_none(), "{close}");
    }
}

#[test]
fn a_hidden_screen_says_why_and_a_drop_waits_for_the_phone() {
    let mut phone = live();
    phone.live.host.answer_json("screen.wake", |_| Ok(json!({ "on": true })));
    phone.push(PushEvent::ScreenState { shown: false, reason: Some("off".into()), paused: false });
    phone.live.press("unlock");
    assert_eq!(phone.live.host.asked::<ScreenWake>().len(), 1);
    phone.push(PushEvent::ScreenState { shown: true, reason: None, paused: false });
    assert!(phone.live.find("unlock").is_none());

    phone.push(PushEvent::MirrorReconnecting);
    assert!(phone.live.shows("Reconnecting") && !phone.page().controls());
    phone.key(text("x"), NONE);
    assert_eq!(typed(&phone), "", "nothing goes out meanwhile");
    phone.push(PushEvent::MirrorResumed(serde_json::from_value(started(320, 704)).unwrap()));
    assert!(!phone.live.shows("Reconnecting") && phone.page().controls());
    assert!(phone.live.host.asked::<ScreenStart>().is_empty());
    assert_eq!(focused(&phone).as_deref(), Some(SCREEN), "the keyboard is back on the phone");
}

#[test]
fn out_of_sight_the_phone_stops_sending() {
    let mut phone = live();
    phone.push(PushEvent::MirrorShown(false));
    assert!(paused(&phone).is_empty(), "a short look away changes nothing");
    phone.live.wait(Duration::from_secs(10));
    assert_eq!(paused(&phone), [true]);
    phone.push(PushEvent::MirrorShown(true));
    assert_eq!(paused(&phone), [true, false]);
}

#[test]
fn covered_by_other_windows_the_phone_stops_sending() {
    let mut phone = live();
    phone.live.wait(Duration::from_secs(10));
    assert!(paused(&phone).is_empty(), "a window the system says nothing of is seen");
    phone.seen(false);
    assert!(paused(&phone).is_empty(), "a short look away changes nothing");
    phone.live.wait(Duration::from_secs(10));
    assert_eq!(paused(&phone), [true]);
    phone.push(PushEvent::MirrorShown(false));
    phone.push(PushEvent::MirrorShown(true));
    assert_eq!(paused(&phone), [true], "back from a minimize, other windows still cover it");
    phone.seen(true);
    assert_eq!(paused(&phone), [true, false]);
}

#[test]
fn a_recording_keeps_a_covered_phone_sending() {
    let mut phone = live();
    phone.set(|page| {
        page.record.state.toggle(true, Size::new(320.0, 704.0));
        assert!(page.record.state.started(true, 0));
    });
    phone.seen(false);
    phone.live.wait(Duration::from_secs(10));
    assert!(paused(&phone).is_empty());
}

#[test]
fn files_go_to_the_phone() {
    let mut phone = live();
    let screen = phone.screen();
    let at = Some(((screen.x + 50.0) as f32, (screen.y + 90.0) as f32));
    let files = vec![PathBuf::from("/tmp/notes.pdf")];
    phone.live.drag_files(files.clone(), at);
    phone.live.settle();
    assert!(phone.live.shows("Drop to send to Fake Pixel"));
    phone.live.drop_files(files, at);
    phone.live.settle();
    assert!(!phone.live.shows("Drop to send"));
    assert!(phone.live.host.did("MirrorSendFiles")[0].contains("notes.pdf"));

    let going = DropProgress { name: "notes.pdf".into(), index: 0, count: 1, done: 10, size: 100, install: None, installing: None };
    phone.live.state(|snap| snap.drop = Some(going));
    assert!(phone.live.shows("notes.pdf"));
    phone.live.press("stop-sending");
    assert_eq!(phone.live.host.did("MirrorCancelDrop").len(), 1);
}

#[test]
fn the_protection_hint_shows_once_and_can_go_for_good() {
    for (button, for_good) in [("hint-close", false), ("hint-never", true)] {
        let mut phone = live();
        phone.set(|page| {
            page.share.protection = Some(calm_logic::shareprotection::PhoneProtection::On);
            page.share.held_once = true;
        });
        assert!(phone.live.shows(PROTECTION_TITLE));
        phone.live.press(button);
        assert!(!phone.live.shows(PROTECTION_TITLE));
        assert_eq!(phone.live.host.did("MirrorHideProtectionHint").len(), usize::from(for_good));
    }
}

#[test]
fn a_recording_is_written_and_shown() {
    let Some(units) = stream("testsrc2=size=320x704:rate=60", 30) else { return };
    let mut phone = Phone::open();
    phone.show(&units[..6]);
    phone.near();
    phone.key(text("R"), PRIMARY_SHIFT);
    assert!(phone.live.find("record-badge").is_some());
    phone.push(PushEvent::MirrorDo(MirrorDo::Stop));
    phone.send(&units);
    phone.near();
    phone.live.press("record-badge");
    phone.until("it is saved", |phone| phone.live.find("show-recording").is_some());
    assert!(phone.live.find("record-badge").is_none());
    phone.live.press("show-recording");
    assert_eq!(phone.live.host.did("MirrorRecordShow").len(), 1);
    assert!(phone.live.find("show-recording").is_none());
}

#[test]
fn the_phone_turns_on_a_spring() {
    let mut phone = live();
    phone.live.key(KeyEvent { key: Key::Command('r'), mods: PRIMARY });
    phone.live.frame(1.0 / 60.0);
    assert_eq!(phone.page().share.turn, Turn::Quarter);
    let mut angles = Vec::new();
    for _ in 0..90 {
        angles.push(phone.live.rt.presented_pose("device").unwrap().rotation());
        phone.live.frame(1.0 / 60.0);
    }
    assert!(angles[0].abs() > 1.0, "it starts from the old way up: {angles:?}");
    assert!(angles[89].abs() < 0.02, "{angles:?}");
    assert!(angles.windows(2).all(|pair| (pair[0] - pair[1]).abs() < 0.4), "no jumps: {angles:?}");
    phone.live.settle();
    let turns = phone.live.host.did("MirrorLayout");
    assert!(turns.last().unwrap().contains("90"), "{turns:?}");
}

#[test]
fn a_click_is_timed_while_the_delay_shows() {
    let Some(units) = stream("testsrc2=size=320x704:rate=60", 12) else { return };
    let mut phone = Phone::with(MirrorPrefs { delay: true, ..quiet_prefs() }, started(320, 704));
    phone.show(&units[..4]);
    // The finger goes down at the time of the next picture.
    phone.live.host.answer_json("control.touch", |_| Ok(json!({ "ptsUs": 4 * 1_000_000 / 60 })));
    let screen = phone.screen();
    let (x, y) = ((screen.x + 100.0) as f32, (screen.y + 200.0) as f32);
    phone.live.pointer_move(x, y);
    phone.live.pointer_down(x, y);
    phone.live.pointer_up(x, y);
    phone.live.settle();
    assert_eq!(phone.live.host.asked::<ControlTouchDown>()[0].time, Some(true));
    phone.send(&units[4..6]);
    phone.until("the click is timed", |phone| phone.page().delay.clicks == 1);
    assert!(phone.live.shows("Fast") || phone.live.shows("OK") || phone.live.shows("Slow"));
    assert!(phone.live.host.did("MirrorDelay").last().unwrap().contains("Some"));

    // Pictures after it cost no commit again.
    let commits = phone.live.present_view_commits();
    for unit in &units[6..] {
        phone.send(std::slice::from_ref(unit));
        phone.live.frame(1.0 / 60.0);
    }
    assert!(phone.live.present_view_commits() - commits <= 1);

    phone.near();
    phone.live.press("delay");
    assert!(phone.live.shows("Link round trip"));
    phone.live.press("close-delay");
    assert!(!phone.live.shows("Link round trip"));
}

#[test]
fn a_broken_stream_asks_for_a_whole_picture() {
    let Some(units) = stream("testsrc2=size=320x704:rate=60", 8) else { return };
    let mut phone = Phone::open();
    phone.show(&units[..3]);
    phone.lose(&units[3]);
    phone.until("a key frame is asked for", |phone| phone.live.host.asked::<ScreenKey>().len() == 1);
}

/// The frame's buttons are as small as they are drawn on purpose; everything else about them has to be right.
fn audit(phone: &Phone) -> Vec<rune::A11yIssue> {
    phone.live.a11y_audit().into_iter().filter(|issue| issue.rule != rune::A11yAuditRule::SmallTarget).collect()
}

#[test]
fn anyone_can_find_their_way() {
    let mut phone = live();
    phone.near();
    phone.live.press("More");
    assert_eq!(audit(&phone), []);
    phone.push(PushEvent::MirrorDo(MirrorDo::Keys));
    assert_eq!(audit(&phone), []);
    phone.push(PushEvent::VideoStop);
    assert_eq!(audit(&phone), []);
}

#[test]
fn a_closed_window_lets_go_of_everything() {
    let mut phone = live();
    phone.push(PushEvent::MirrorDo(MirrorDo::Leave));
    assert!(phone.page().leaving);
    phone.live.wait(Duration::from_secs(2));
    assert!(phone.page().watch.is_none());
    assert!(!phone.has_sink());
}
