//! What the buttons, the menus and the shortcuts do.

use std::time::Duration;

use calm_logic_mirror::diagnostics::Snapshot as Numbers;
use calm_logic_mirror::frame::Turn;
use calm_logic_mirror::launcher::{LauncherCaps, PillButton, menu_state, parse_volume};
use calm_logic_mirror::shortcuts::{Held, advanced_held};
use calm_logic_mirror::stats_text::{DelayParts, RouteFacts, StatsRow, route_line, stats_rows, stats_text};
use calm_types::WindowKind;
use calm_types::action::Action;
use calm_types::bridge::{MirrorDo, MirrorMenuState, Refused};
use calm_types::protocol::{Feature, LauncherScreen, LauncherTarget, PhoneMuteState};
use calm_types::requests::{ControlResume, ControlStop, DeviceVolume, DndSet, LauncherCapsGet, LauncherOpen, ProfileSet};
use calm_types::{Millis, bridge::LivePhone};
use calm_ui::Ui;
use rune::{Mods, Tx};

use crate::state::{MAC, MIRROR, Mirror, Note, can_take, more_of, now, pill_of};
use crate::{files, hands, record, session};

/// How long a note stays.
const NOTE_STAYS: Duration = Duration::from_secs(4);

/// A short line on the screen that goes after a few seconds.
pub fn say(ui: &mut Ui, tx: &mut Tx, words: &str) {
    let page = ui.page_mut::<Mirror>();
    page.notes += 1;
    let id = page.notes;
    page.note = Some(Note { id, words: words.to_owned() });
    if !page.said.iter().any(|said| said == words) {
        page.said.push(words.to_owned());
    }
    tx.animated();
    ui.after(tx, NOTE_STAYS, move |ui, tx| {
        let page = ui.page_mut::<Mirror>();
        if page.note.as_ref().is_some_and(|note| note.id == id) {
            page.note = None;
            tx.animated();
        }
    });
}

/// Says a line only once per window.
pub fn say_once(ui: &mut Ui, tx: &mut Tx, words: &str) {
    if !ui.page::<Mirror>().said.iter().any(|said| said == words) {
        say(ui, tx, words);
    }
}

pub fn failed(ui: &mut Ui, tx: &mut Tx, no: &Refused) {
    say(ui, tx, if no.msg.is_empty() { "The phone could not do that" } else { &no.msg });
}

/// From the options menu and the shell.
pub fn run(ui: &mut Ui, tx: &mut Tx, what: &MirrorDo) {
    match what {
        MirrorDo::Rotate => {
            let turn = ui.page::<Mirror>().share.turn.next();
            session::turn_to(ui, turn, -90.0);
        }
        MirrorDo::Unrotate => session::turn_to(ui, Turn::None, 90.0),
        MirrorDo::Save => files::shoot(ui, tx, false),
        MirrorDo::Copy => files::shoot(ui, tx, true),
        MirrorDo::Record => record::toggle(ui, tx),
        MirrorDo::Stats => copy_stats(ui, tx),
        MirrorDo::Stop => stop_control(ui, tx),
        MirrorDo::Take => take_control(ui, tx),
        MirrorDo::Keys => {
            let panels = &mut ui.page_mut::<Mirror>().panels;
            panels.more = false;
            panels.keys = true;
        }
        MirrorDo::Menu => open_menu(ui, tx.mods(), None),
        MirrorDo::Leave => session::leave(ui, tx),
        MirrorDo::Dnd => toggle_dnd(ui, tx),
        MirrorDo::Open(screen) => open_screen(ui, tx, target_of(*screen)),
        MirrorDo::Profile(id) => switch_profile(ui, tx, id),
    }
}

// ---- control

pub fn stop_control(ui: &mut Ui, tx: &mut Tx) {
    let share = &mut ui.page_mut::<Mirror>().share;
    share.control = false;
    share.stopped_here = true;
    tx.animated();
    session::sync(ui, tx);
    ui.request_from(WindowKind::Mirror, ControlStop {}, None, |ui, tx, answer| {
        // An older phone has nothing to stop from here.
        if answer.is_err_and(|no| no.code == "unsupported") {
            say(ui, tx, "Control is off here. Tap the pill on the phone to clear it there too.");
        }
    });
}

pub fn take_control(ui: &mut Ui, _tx: &mut Tx) {
    let visit = ui.page::<Mirror>().visit;
    ui.request_from(WindowKind::Mirror, ControlResume {}, None, move |ui, tx, answer| {
        let page = ui.page_mut::<Mirror>();
        if page.visit != visit {
            return;
        }
        match answer {
            Ok(answer) if answer.control == Some(true) => {
                page.share.stopped_here = false;
                page.share.control = true;
                tx.animated();
                session::sync(ui, tx);
            }
            Ok(_) => say(ui, tx, "The phone shares its screen view only right now."),
            Err(no) => {
                // Stopped on the phone meanwhile: that holds until a new share.
                if no.code == "denied" {
                    page.share.stopped_here = false;
                }
                failed(ui, tx, &no);
            }
        }
    });
}

// ---- the phone's home screen

const fn target_of(screen: LauncherScreen) -> LauncherTarget {
    match screen {
        LauncherScreen::Notifications => LauncherTarget::Notifications,
        LauncherScreen::Apps => LauncherTarget::Apps,
        LauncherScreen::Search => LauncherTarget::Search,
        LauncherScreen::Tasks => LauncherTarget::Tasks,
        LauncherScreen::Settings => LauncherTarget::Settings,
    }
}

/// What the phone can open is asked as the share starts, and again when its profile changes, as pages can differ.
pub fn ask_caps(ui: &mut Ui) {
    let ready = ui.page::<Mirror>().live() && ui.has(Feature::Launcher);
    let profile = ui.phone().and_then(|phone| phone.profile.as_ref()).map(|profile| profile.id.clone());
    let page = ui.page_mut::<Mirror>();
    let wanted = ready.then_some(profile);
    if page.asked.caps_for == wanted {
        return;
    }
    page.asked.caps_for = wanted;
    if ready {
        load_caps(ui);
    } else {
        page.share.caps = None;
        page.panels.more = false;
    }
}

fn load_caps(ui: &mut Ui) {
    let visit = ui.page::<Mirror>().visit;
    session::ask_raw(ui, LauncherCapsGet {}, move |ui, tx, answer| {
        let page = ui.page_mut::<Mirror>();
        if let (true, true, Ok(answer)) = (page.visit == visit, page.live(), answer) {
            page.share.caps = LauncherCaps::parse(&answer);
            tx.animated();
        }
    });
}

pub fn press_pill(ui: &mut Ui, tx: &mut Tx, button: PillButton) {
    match button {
        PillButton::Nav(nav) => hands::nav(ui, tx, nav, false),
        PillButton::Open(screen) => open_screen(ui, tx, target_of(screen)),
        PillButton::More => {
            let panels = &mut ui.page_mut::<Mirror>().panels;
            panels.more = !panels.more;
            if panels.more {
                // A click in the panel that also closed it left the pointer "over" it.
                panels.on_more = false;
                load_caps(ui);
                read_volume(ui);
            }
        }
    }
}

pub fn open_target(ui: &mut Ui, tx: &mut Tx, screen: LauncherScreen) {
    open_screen(ui, tx, target_of(screen));
}

fn open_screen(ui: &mut Ui, tx: &mut Tx, screen: LauncherTarget) {
    ui.page_mut::<Mirror>().panels.more = false;
    tx.animated();
    ui.request_from(WindowKind::Mirror, LauncherOpen { screen }, None, move |ui, tx, answer| match answer {
        Ok(_) if screen == LauncherTarget::DndAccess => say(ui, tx, "Allow Do not disturb on the phone, then try again."),
        Ok(_) => {}
        Err(no) => failed(ui, tx, &no),
    });
}

pub fn toggle_dnd(ui: &mut Ui, tx: &mut Tx) {
    let Some(dnd) = more_of(ui).dnd else { return };
    if !dnd.allowed {
        return open_screen(ui, tx, LauncherTarget::DndAccess);
    }
    ui.request_from(WindowKind::Mirror, DndSet { on: !dnd.on }, None, |ui, tx, answer| {
        if let Err(no) = answer {
            failed(ui, tx, &no);
        }
    });
}

pub fn switch_profile(ui: &mut Ui, _tx: &mut Tx, id: &str) {
    let known = more_of(ui).profile.is_some_and(|state| state.id != id && state.profiles.iter().any(|profile| profile.id == id));
    if known {
        ui.request_from(WindowKind::Mirror, ProfileSet { profile_id: id.to_owned() }, None, |ui, tx, answer| {
            if let Err(no) = answer {
                failed(ui, tx, &no);
            }
        });
    }
}

/// The volume as it is now, read each time the More menu opens.
fn read_volume(ui: &mut Ui) {
    ui.page_mut::<Mirror>().panels.volume = None;
    if more_of(ui).volume {
        session::ask_raw(ui, DeviceVolume { step: None, level: None }, |ui, tx, answer| {
            ui.page_mut::<Mirror>().panels.volume = answer.ok().and_then(|answer| parse_volume(&answer));
            tx.animated();
        });
    }
}

pub fn step_volume(ui: &mut Ui, step: i32) {
    change_volume(ui, DeviceVolume { step: Some(step), level: None });
}

pub fn set_volume(ui: &mut Ui, level: f64) {
    change_volume(ui, DeviceVolume { step: None, level: Some(level) });
}

fn change_volume(ui: &mut Ui, change: DeviceVolume) {
    session::ask_raw(ui, change, |ui, tx, answer| match answer {
        Ok(answer) => {
            ui.page_mut::<Mirror>().panels.volume = parse_volume(&answer);
            tx.animated();
        }
        Err(no) => failed(ui, tx, &no),
    });
}

// ---- the options menu

/// The menu is a window of its own, as this one has no room for it. `at` is in the window; the pointer else.
pub fn open_menu(ui: &mut Ui, mods: Mods, at: Option<(f32, f32)>) {
    let more = more_of(ui);
    let pill = pill_of(ui, &more);
    let phone = ui.has(Feature::Launcher);
    let (sound, mute, tests, take) =
        (ui.has(Feature::MirrorAudio), ui.has(Feature::MirrorAudioMute), ui.has(Feature::MirrorTests), can_take(ui));
    let page = ui.page_mut::<Mirror>();
    page.panels.more = false;
    let live = page.live();
    let state = MirrorMenuState {
        live,
        control: page.share.control,
        turned: page.share.turn != Turn::None,
        sound: Some(live && sound),
        mute: Some(mute),
        mute_unsupported: Some(page.sound.mute == Some(PhoneMuteState::Unsupported)),
        recording: Some(page.record.state.elapsed(0).is_some()),
        tests: Some(tests),
        take_control: Some(take),
        advanced: Some(advanced_held(held(mods), MAC)),
        phone: (live && phone).then(|| menu_state(&pill, &more)),
    };
    ui.act(MIRROR, Action::MirrorMenu { state, at });
}

pub const fn held(mods: Mods) -> Held {
    Held { meta: mods.logo, ctrl: mods.ctrl, shift: mods.shift, alt: mods.alt }
}

// ---- the numbers behind the delay readout

/// The panel's rows as they are now.
pub fn stats(ui: &Ui) -> Vec<StatsRow> {
    stats_rows(&numbers(ui.page::<Mirror>()), parts(ui.page::<Mirror>()), route(ui.phone()).as_deref())
}

fn numbers(page: &Mirror) -> Numbers {
    page.watch.as_ref().map(|watch| watch.timed().diag.snapshot(now() as Millis)).unwrap_or_default()
}

fn parts(page: &Mirror) -> DelayParts {
    DelayParts { link: page.delay.link, phone: page.delay.phone, desktop: page.delay.desktop }
}

fn route(phone: Option<&LivePhone>) -> Option<String> {
    phone.and_then(|phone| Some(route_line(phone.path?, RouteFacts::of(phone))))
}

pub fn copy_stats(ui: &mut Ui, tx: &mut Tx) {
    let page = ui.page::<Mirror>();
    if !page.timing() {
        return say(ui, tx, "Turn on Show delay to time the mirror first.");
    }
    let snapshot = numbers(page);
    let mut text = stats_text(&stats_rows(&snapshot, parts(page), route(ui.phone()).as_deref()), snapshot.phone.support);
    if let Some(ms) = page.first_picture_ms {
        text += &format!("\nFirst picture after asking: {} ms (counts any OK on the phone)", ms.round());
    }
    // The host adds how the phone is reached, for a delay that comes from the way there.
    ui.ask(
        MIRROR,
        |reply| Action::Stats { reply },
        move |_, tx, more: [String; 3]| {
            let blocks: Vec<&str> =
                std::iter::once(text.as_str()).chain(more.iter().map(String::as_str)).filter(|text| !text.is_empty()).collect();
            tx.copy_then(blocks.join("\n\n"), |ui: &mut Ui, copied, tx| {
                say(ui, tx, if copied.is_ok() { "Delay stats copied" } else { "The stats could not be copied" });
            });
        },
    );
}
