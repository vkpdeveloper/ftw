//! The main window over a fake host: fetching, sleeping, pushes, navigation, sheets, and what a screen reader finds.

mod common;

use std::sync::Arc;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::time::Duration;

use calm_types::bridge::{Held, HeldSend};
use calm_types::protocol::{CallLogEntry, Ringer, SmsMessage};
use calm_types::requests::*;
use calm_types::{PushEvent, View, WindowKind};
use calm_ui::Ui;
use calm_ui::shell::PageSpec;
use calm_ui::testing::{Live, Stage};
use common::*;
use rune::render::Kind;
use rune::{El, Key, KeyEvent, Mods, RendererKind, Tx};

/// Newer than anything in the fixture.
const LATE: i64 = 4_000_000_000_000;

fn open(page: PageSpec) -> Live {
    stage(page).open()
}

fn stage(page: PageSpec) -> Stage {
    Stage::pages([page, PARTS, TEXTS, PICTURES, EMPTY]).with(|ui| ui.install(Board::default()))
}

#[test]
fn what_a_page_reads_first_is_fetched_without_any_input() {
    let live = open(TEXTS);
    assert_eq!(live.host.asked::<SmsThreads>().len(), 1);
    assert!(live.shows("Call me when you are free"));
}

#[test]
fn pictures_come_after_the_frame_and_only_once() {
    let mut live = open(PICTURES);
    let asked = live.host.did("Image").len();
    assert!(asked >= 12, "{asked} pictures asked for");
    live.press("page-calls");
    live.press("page-photos");
    assert_eq!(live.host.did("Image").len(), asked);
}

#[test]
fn an_idle_window_sleeps() {
    static DRAWN: AtomicUsize = AtomicUsize::new(0);
    let page = PageSpec::new(View::Messages, |ui, cx| {
        DRAWN.fetch_add(1, Ordering::SeqCst);
        (TEXTS.draw)(ui, cx)
    });
    let mut live = open(page);
    live.wait(Duration::from_secs(3));
    let drawn = DRAWN.load(Ordering::SeqCst);
    live.wait(Duration::from_secs(30));
    assert_eq!(DRAWN.load(Ordering::SeqCst), drawn);
    assert_eq!(live.next_wake(), None);
    assert!(!live.animating());
}

/// A first frame with a lens in it waits for the GPU.
#[test]
fn off_the_mac_the_dock_gets_its_lens_once_the_gpu_draws_and_stays_in_place() {
    fn dock(live: &mut Live, renderer: RendererKind) -> (usize, [f32; 4]) {
        live.rt.set_renderer_kind(renderer);
        live.settle();
        let bar = live.elements().into_iter().find(|info| info.key.as_deref() == Some("dock-bar")).expect("the dock");
        (live.effect_slots().count(), bar.rect)
    }
    let mut live = open(TEXTS);
    let (lenses, place) = dock(&mut live, RendererKind::Cpu);
    assert_eq!(lenses, 0);
    assert!(live.rt.instances().iter().all(|drawn| drawn.kind() != Some(Kind::BackdropBlur)));
    assert_eq!(dock(&mut live, RendererKind::Gpu), (1, place));

    let mut mac = stage(TEXTS).liquid().open();
    assert_eq!(dock(&mut mac, RendererKind::Cpu).0, 1);
}

#[test]
fn a_new_text_goes_into_the_list_in_place() {
    let mut live = open(TEXTS);
    live.host.forget();
    let message = SmsMessage {
        id: "m9".into(),
        thread_id: "t3".into(),
        address: "+919800000002".into(),
        body: "Running late".into(),
        time: LATE,
        out: false,
        mms: None,
        parts: None,
        recipients: None,
        name: None,
        waiting: None,
    };
    live.push(WindowKind::Main, &PushEvent::Sms { phone_id: Some("fake-pixel".into()), message: Some(message) });
    assert!(live.shows("Running late"));
    assert!(live.host.asked::<SmsThreads>().is_empty(), "the phone is not asked for the whole list");

    live.push(WindowKind::Main, &PushEvent::Sms { phone_id: Some("fake-pixel".into()), message: None });
    assert_eq!(live.host.asked::<SmsThreads>().len(), 1, "a push without the text asks again");
}

#[test]
fn a_new_call_asks_only_for_what_is_new() {
    fn calls(ui: &Ui, cx: &mut rune::Cx<Ui>) -> El {
        let look = ui.look(cx);
        let calls = ui.query(&CalllogList { before: None, after: None, limit: Some(100) });
        let numbers = calls.ready().into_iter().flat_map(|data| &data.calls).map(|call| look.text(14.0, call.call_id.clone()));
        rune::col().children(numbers.collect::<Vec<_>>())
    }
    let mut live = open(PageSpec::new(View::Calls, calls));
    let first: CalllogList = live.host.asked().remove(0);
    assert_eq!(first.after, None);
    live.host.forget();
    live.host.answer::<CalllogList>(|asked| {
        let after = asked.after.expect("asks only for the newest");
        let new: CallLogEntry =
            serde_json::from_value(serde_json::json!({ "callId": "c9", "number": "1", "type": "in", "time": LATE, "duration": 4 }))
                .unwrap();
        assert!(after > 0);
        Ok(Calls { calls: vec![new] })
    });
    live.push(WindowKind::Main, &PushEvent::Calllog);
    assert_eq!(live.host.asked::<CalllogList>().len(), 1);
    assert!(live.shows("c9") && !live.shows("c5"), "the answer stands for its whole time: a call deleted on the phone goes");
}

#[test]
fn a_page_that_breaks_says_so_and_can_try_again() {
    let mut live = Stage::pages([PARTS, EMPTY]).with(|ui| ui.install(Board { breaks: true, ..Board::default() })).open();
    assert!(live.shows("This page hit a problem"));
    assert!(live.find("page-calls").is_some(), "the rest of the window still works");
    live.rt.update(|ui, _| ui.page_mut::<Board>().breaks = false);
    live.press("retry");
    assert!(live.shows("Show notifications"));
}

#[test]
fn pages_follow_the_dock_the_host_and_what_the_phone_can_do() {
    let mut live = open(TEXTS);
    live.press("page-photos");
    assert_eq!(live.state.view, View::Photos);
    assert_eq!(live.host.did("Track").last().map(String::as_str), Some("Track(Photos)"));

    live.push(WindowKind::Main, &PushEvent::Compose { address: "1".into(), name: None, thread_id: None });
    assert_eq!(live.state.view, View::Messages);

    // A phone whose build leaves texts out: the page and its place in the dock go.
    live.state(|snap| snap.phones[0].unshared = Some(vec![calm_types::bridge::Unshared::Texts]));
    assert_eq!(live.state.view, View::Home);
    assert!(live.find("page-messages").is_none());
}

#[test]
fn a_sheet_covers_the_window_and_escape_closes_it() {
    let mut live = open(PARTS);
    live.press("unpair");
    let sheet = live.find_by_role("dialog", "Unpair Fake Pixel?").expect("the sheet is open");
    let bottom = sheet.rect[1] + sheet.rect[3];
    assert!((bottom - 728.0).abs() < 1.0, "it floats just above the window's edge, over the dock: {bottom}");
    assert_eq!(live.portal_warnings(), Vec::<String>::new());
    live.key(KeyEvent::from(Key::Escape));
    live.settle();
    assert!(live.find_by_role("dialog", "Unpair Fake Pixel?").is_err());
    live.press("page-photos");
    assert_eq!(live.state.view, View::Photos, "nothing left over takes the presses");
}

/// Frames until nothing moves, at 60 a second.
fn frames(live: &mut Live) -> usize {
    (1..200).find(|_| !live.rt.frame(1.0 / 60.0)).expect("motion ends")
}

#[test]
fn what_opens_and_closes_moves_and_is_quick_about_it() {
    let mut live = open(PARTS);
    let mut moves = |what: &str, start: &dyn Fn(&mut Live)| {
        start(&mut live);
        let took = frames(&mut live);
        // The last third is a spring coming to rest within a fraction of a point.
        assert!((5..=54).contains(&took), "{what} took {took} frames");
        live.settle();
    };
    moves("a page", &|live| live.rt.click("page-messages"));
    moves("a menu", &|live| {
        let (x, y) = live.find("thread-t2").expect("the row");
        live.secondary_down(x, y);
        live.secondary_up(x, y);
    });
    moves("a menu closing", &|live| live.key(KeyEvent::from(Key::Escape)));
    moves("a page back", &|live| live.rt.click("page-settings"));
    moves("a sheet", &|live| live.rt.click("unpair"));
    moves("a sheet closing", &|live| live.key(KeyEvent::from(Key::Escape)));
    moves("a switch", &|live| live.rt.click("switch"));
    moves("the phone's panel", &|live| live.rt.click("phone-pill"));
}

/// Every frame of a motion: what `look` sees after each one, until the window rests.
fn film<T>(live: &mut Live, look: impl Fn(&Live) -> T) -> Vec<T> {
    let mut film = Vec::new();
    while live.rt.frame(1.0 / 60.0) {
        film.push(look(live));
        assert!(film.len() < 200, "motion ends");
    }
    film
}

#[test]
fn a_new_page_can_be_read_at_once() {
    let mut live = open(TEXTS);
    live.rt.click("page-photos");
    live.rt.frame(1.0 / 60.0);
    let new = page_key(&live);
    let film = film(&mut live, |live| place(live, &new));
    let rest = film.last().copied().flatten().expect("the page is there");
    let there = film.iter().position(|at| at.is_some_and(|(x, _, solid)| (x - rest.0).abs() < 1.0 && solid > 0.95));
    assert!(there.is_some_and(|frame| frame <= 18), "in its place and solid after {there:?} frames");
}

/// How far across, how far down and how solid the element with this key is.
fn place(live: &Live, key: &str) -> Option<(f32, f32, f32)> {
    let info = live.elements().into_iter().find(|info| info.key.as_deref() == Some(key))?;
    Some((info.rect[0], info.rect[1], info.opacity))
}

fn page_key(live: &Live) -> String {
    format!("{}:{}", live.state.view, live.state.visit)
}

#[test]
fn a_page_leaves_before_the_next_one_comes_in_from_its_side() {
    let mut live = open(TEXTS);
    let old = page_key(&live);
    live.rt.click("page-photos");
    live.rt.frame(1.0 / 60.0);
    let new = page_key(&live);
    let film = film(&mut live, |live| (place(live, &old), place(live, &new)));
    for (old, new) in &film {
        let (old, new) = (old.map_or(0.0, |at| at.2), new.map_or(0.0, |at| at.2));
        assert!(old < 0.35 || new < 0.35, "two pages over each other: {old} and {new}");
    }
    let coming: Vec<_> = film.iter().filter_map(|(_, new)| *new).collect();
    assert!(coming.iter().any(|at| (0.2..0.8).contains(&at.2)), "it fades in");
    assert!(coming.iter().any(|at| at.0 > 4.0), "photos sit further along the dock, so they come from the right");
}

#[test]
fn a_sheet_travels_whole_both_ways() {
    let mut live = open(PARTS);
    let check = |film: Vec<Option<(f32, f32, f32)>>, what: &str| {
        let seen: Vec<_> = film.into_iter().flatten().filter(|at| at.1 < 730.0).collect();
        assert!(seen.len() > 4, "{what}: it travels");
        assert!(seen.iter().all(|at| at.2 > 0.99), "{what}: nothing shows through it");
    };
    live.rt.click("unpair");
    check(film(&mut live, |live| place(live, "sheet")), "opening");
    live.key(KeyEvent::from(Key::Escape));
    check(film(&mut live, |live| place(live, "sheet")), "closing");
}

#[test]
fn reduce_motion_fades_and_moves_nothing() {
    let mut live = open(PARTS);
    live.rt.set_system_reduced_motion(true);
    live.settle();
    live.rt.click("unpair");
    let film = film(&mut live, |live| place(live, "sheet"));
    let rows: Vec<_> = film.into_iter().flatten().map(|at| at.1).collect();
    assert!(!rows.is_empty() && rows.iter().all(|y| (y - rows[0]).abs() < 0.5), "{rows:?}");
}

#[test]
fn a_long_sheet_scrolls_under_the_top_and_a_press_beside_it_closes_it() {
    fn draw(ui: &Ui, cx: &mut rune::Cx<Ui>) -> El {
        let look = ui.look(cx);
        let rows = (0..60).map(move |n| look.row(format!("Row {n}")).el());
        let sheet = ui.page::<Board>().sheet.then(|| look.sheet("long", |ui: &mut Ui, _| board(ui).sheet = false).title("Long").el(rows));
        rune::el().children(sheet)
    }
    let mut live = open(PageSpec::new(View::Settings, draw));
    live.rt.update(|ui, _| board(ui).sheet = true);
    live.settle();
    let sheet = live.find_by_role("dialog", "Long").expect("the sheet");
    assert!(sheet.rect[3] <= 740.0 * 0.85 + 1.0, "{:?}", sheet.rect);
    live.pointer_down(20.0, 700.0);
    live.pointer_up(20.0, 700.0);
    live.settle();
    assert!(live.find_by_role("dialog", "Long").is_err());
}

#[test]
fn the_phones_panel_sets_the_phone() {
    let mut live = open(TEXTS);
    live.press("phone-pill");
    live.find_by_role("dialog", "Fake Pixel").expect("the panel");
    live.try_click_by_role("button", "Vibrate").unwrap();
    live.settle();
    assert_eq!(live.host.asked::<RingerSet>(), [RingerSet { mode: Ringer::Vibrate }]);
    live.try_click_by_role("button", "Find phone").unwrap();
    live.settle();
    assert_eq!(live.host.asked::<FindRing>().len(), 1);
    assert!(live.shows("Stop ringing"));
    live.key(KeyEvent::from(Key::Escape));
    live.settle();
    assert!(live.find_by_role("dialog", "Fake Pixel").is_err());
}

#[test]
fn a_toast_leaves_by_itself() {
    let mut live = open(PARTS);
    live.press("clear");
    assert!(live.shows("Cleared"));
    live.wait(Duration::from_secs(3));
    assert!(!live.shows("Cleared"));
    assert_eq!(live.next_wake(), None);
}

#[test]
fn a_menu_opens_at_the_pointer_and_runs_what_is_picked() {
    let mut live = open(TEXTS);
    let (x, y) = live.find("thread-t2").expect("the row");
    live.secondary_down(x, y);
    live.secondary_up(x, y);
    live.settle();
    assert!(live.shows("Copy name"));
    live.find_by_role("menuitem", "Copy name").expect("a menu item by name");
    live.key(KeyEvent::from(Key::Down));
    live.settle();
    let focused = live.elements().into_iter().find(|el| el.focused).expect("the first item");
    assert_eq!(focused.role, "menuitem", "the arrows go into the menu at once");
    live.try_click_by_role("menuitem", "Copy name").expect("it can be pressed");
    live.settle();
    assert!(!live.shows("Copy name"));
}

#[test]
fn the_find_key_goes_to_the_pages_search_field() {
    let mut live = open(PARTS);
    live.key(KeyEvent { key: Key::Command('f'), mods: Mods { ctrl: true, cmd: true, ..Mods::default() } });
    live.settle();
    assert!(live.elements().iter().any(|el| el.focused && el.role == "textbox"));
}

#[test]
fn a_loading_answer_a_refusal_and_a_retry() {
    let stage = stage(TEXTS);
    stage.host.hold::<SmsThreads>();
    let host = Arc::clone(&stage.host);
    let mut live = stage.open();
    assert!(live.find_by_role("status", "Loading…").is_ok());
    host.refuse::<SmsThreads>("busy", "Not now");
    host.release::<SmsThreads>();
    live.settle();
    assert!(live.shows("Not now"));
}

#[test]
fn coming_back_to_the_window_asks_again_for_what_is_old() {
    let mut live = open(TEXTS);
    live.host.forget();
    let come_back = |live: &mut Live| {
        live.rt.window_focus(false);
        live.settle();
        live.rt.window_focus(true);
        live.settle();
    };
    come_back(&mut live);
    assert!(live.host.asked::<SmsThreads>().is_empty(), "a fresh answer stands");
    live.wait(Duration::from_secs(120));
    come_back(&mut live);
    assert_eq!(live.host.asked::<SmsThreads>().len(), 1);
}

#[test]
fn a_timer_runs_once_in_order_and_not_when_cancelled() {
    let mut live = open(EMPTY);
    let note = |words: &'static str| move |ui: &mut Ui, _: &mut Tx| ui.page_mut::<Board>().sent.push(words.into());
    live.rt.update(|ui, tx| {
        ui.after(tx, Duration::from_millis(900), note("late"));
        ui.after(tx, Duration::from_millis(200), note("early"));
        let dropped = ui.after(tx, Duration::from_millis(500), note("dropped"));
        ui.cancel(dropped);
    });
    live.wait(Duration::from_millis(300));
    assert_eq!(live.state.page::<Board>().sent, ["early"]);
    live.wait(Duration::from_secs(5));
    assert_eq!(live.state.page::<Board>().sent, ["early", "late"]);
    assert_eq!(live.next_wake(), None);
}

#[test]
fn a_timer_draws_unless_all_that_ran_changed_nothing() {
    static DRAWN: AtomicUsize = AtomicUsize::new(0);
    let page = PageSpec::new(View::Messages, |ui, cx| {
        DRAWN.fetch_add(1, Ordering::SeqCst);
        (TEXTS.draw)(ui, cx)
    });
    let mut live = open(page);
    live.wait(Duration::from_secs(3));
    let mut draws = |timers: &[fn(&mut Tx)]| {
        let drawn = DRAWN.load(Ordering::SeqCst);
        live.rt.update(|ui, tx| {
            for &timer in timers {
                ui.after(tx, Duration::from_millis(200), move |_, tx| timer(tx));
            }
            tx.live_only();
        });
        live.wait(Duration::from_secs(1));
        DRAWN.load(Ordering::SeqCst) > drawn
    };
    let quiet: fn(&mut Tx) = Tx::live_only;
    let loud: fn(&mut Tx) = |_| {};
    assert!(!draws(&[quiet]));
    assert!(draws(&[loud]));
    assert!(draws(&[quiet, loud]) && draws(&[loud, quiet]), "a quiet one hides nothing of another");
}

#[test]
fn the_composer_sends_on_return_only_with_something_to_send() {
    let mut live = open(TALK);
    live.press("talk-field");
    let press = |live: &mut Live, mods: Mods| {
        live.key(KeyEvent { key: Key::Enter, mods });
        live.settle();
    };
    press(&mut live, Mods::default());
    assert!(live.state.page::<Board>().sent.is_empty(), "nothing written");
    live.write("one");
    press(&mut live, Mods { shift: true, ..Mods::default() });
    live.write("two");
    live.rt.update(|ui, _| ui.page_mut::<Board>().busy = true);
    live.settle();
    press(&mut live, Mods::default());
    assert!(live.state.page::<Board>().sent.is_empty(), "an answer is on its way");
    live.rt.update(|ui, _| ui.page_mut::<Board>().busy = false);
    live.settle();
    press(&mut live, Mods::default());
    assert_eq!(live.state.page::<Board>().sent, ["one\ntwo"]);
    assert_eq!(live.state.page::<Board>().compose.edit.text, "");
}

#[test]
fn a_reply_that_waits_can_be_let_go() {
    let send = HeldSend::NotifReply { key: "k".into(), text: "On my way".into() };
    let held = Held { send, id: "h1".into(), phone_id: "fake-pixel".into(), at: 0 };
    let mut live = stage(NOTICES).snap(move |snap| snap.held.push(held)).open();
    assert!(live.shows("On my way") && live.shows("Waits for Fake Pixel"));
    live.press("drop");
    assert_eq!(live.host.did("HeldDrop").len(), 1);
}

#[test]
fn a_screen_reader_finds_names_for_everything() {
    for page in [PARTS, TEXTS, PICTURES, TALK, NOTICES, EMPTY] {
        let live = open(page);
        let issues = live.a11y_audit();
        assert!(issues.is_empty(), "{}: {issues:#?}", page.view);
    }
    let live = open(PARTS);
    for (role, name) in [
        ("navigation", "Pages"),
        ("button", "Messages"),
        ("button", "Search or ask"),
        ("switch", "Show notifications"),
        ("slider", "Sound"),
        ("textbox", "Search settings"),
        ("heading", "Settings"),
    ] {
        live.find_by_role(role, name).unwrap_or_else(|why| panic!("{role} {name}: {why:?}"));
    }
}
