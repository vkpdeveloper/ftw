//! The share itself: asked for as the window opens, followed as the phone and the window change, let go at the end.

use std::time::Duration;

use calm_logic::shareprotection::phone_protection;
use calm_logic_input::delay::{DelayMeter, DelayNote, DelayStats};
use calm_logic_mirror::bar_look::BarLook;
use calm_logic_mirror::diagnostics::PhoneStats;
use calm_logic_mirror::frame::{FRAMED, Size, Turn, fit_screen};
use calm_logic_mirror::pause::{PAUSE_AFTER_MS, keep_awake};
use calm_logic_mirror::picture::PictureState;
use calm_logic_mirror::screenstate::{CONNECT_HINT_MS, EndReason, MirrorStage};
use calm_logic_mirror::stream::{low_latency_note, stream_target, worth_asking};
use calm_logic_mirror::switches::{Asked, add_changed, add_to_start};
use calm_logic_mirror::window::LEAVE_MS;
use calm_types::WindowKind;
use calm_types::action::{Action, Answer, MediaSinks};
use calm_types::protocol::{Feature, ScreenStarted, ScreenStats};
use calm_types::requests::{Request, ScreenKey, ScreenSet, ScreenSetAnswer, ScreenStart, ScreenWake};
use calm_types::{Millis, bridge::MirrorPrefs};
use calm_ui::Ui;
use rune::Tx;
use serde_json::Value;

use crate::state::{Awake, MIRROR, Mirror, Share, UPRIGHT, now};
use crate::watch::{Look, Watch};
use crate::{acts, hands, record, sound};

/// A new stream is asked for once the window has kept its size this long.
const SIZE_SETTLES: Duration = Duration::from_millis(500);

fn millis(ms: Millis) -> Duration {
    Duration::from_millis(ms.max(0) as u64)
}

const NO_CHANGE: ScreenSet = ScreenSet {
    max_size: None,
    bitrate: None,
    awake: None,
    low_latency: None,
    interactive: None,
    stats: None,
    paused: None,
    frame_rate60: None,
    thread_boost: None,
    thermal: None,
};

// ---- the window opens and closes

pub fn opened(ui: &mut Ui, tx: &mut Tx) {
    let later = ui.later();
    let page = ui.page_mut::<Mirror>();
    let visit = page.visit + 1;
    let watch = Watch::new(later, visit);
    let video = watch.sink();
    *page = Mirror { visit, open: true, win: page.win, scale: page.scale, watch: Some(watch), ..Mirror::default() };
    let audio = sound::sink(ui);
    ui.act(MIRROR, Action::MediaSinks(MediaSinks { video: Some(video), audio: Some(audio) }));
    ui.ask(
        MIRROR,
        |reply| Action::MirrorPrefs { reply },
        move |ui, tx, prefs: MirrorPrefs| {
            let page = ui.page_mut::<Mirror>();
            if page.visit == visit {
                page.prefs = prefs;
                page.prefs_read = true;
                // Not before: the share starts with what was chosen, and the window has its size by now.
                ask_to_share(ui);
                sync(ui, tx);
            }
        },
    );
    sync(ui, tx);
}

/// The window went. The host ends the share itself; the decoders and what waits here go now.
pub fn closed(ui: &mut Ui) {
    record::leave(ui);
    let page = ui.page_mut::<Mirror>();
    if !page.open {
        return;
    }
    *page = Mirror { visit: page.visit + 1, win: page.win, scale: page.scale, ..Mirror::default() };
    ui.act(MIRROR, Action::MediaSinks(MediaSinks::default()));
}

/// The phone fades out; the shell closes the window meanwhile.
pub fn leave(ui: &mut Ui, tx: &mut Tx) {
    record::leave(ui);
    let page = ui.page_mut::<Mirror>();
    page.leaving = true;
    let visit = page.visit;
    // In case the window went without its elements being told.
    ui.after(tx, 4 * millis(LEAVE_MS), move |ui, tx| {
        tx.live_only();
        let page = ui.page::<Mirror>();
        if page.visit == visit && page.leaving {
            closed(ui);
        }
    });
}

pub fn resized(ui: &mut Ui, tx: &mut Tx, win: Size) {
    let page = ui.page_mut::<Mirror>();
    if page.win != win && win.short() >= 1.0 {
        page.win = win;
        sync(ui, tx);
    }
}

pub fn rescaled(ui: &mut Ui, tx: &mut Tx, scale: f64) {
    let page = ui.page_mut::<Mirror>();
    if (page.scale - scale).abs() > 1e-6 {
        page.scale = scale;
        sync(ui, tx);
    }
}

/// What the system says of the window. One it never speaks of counts as seen.
pub fn window_seen(ui: &mut Ui, seen: bool, tx: &mut Tx) {
    ui.page_mut::<Mirror>().covered = !seen;
    sync(ui, tx);
}

// ---- the share

/// Asks for the picture the window will show: the phone sits upright in its frame before it says its size.
fn ask_to_share(ui: &mut Ui) {
    let page = ui.page_mut::<Mirror>();
    let target = stream_target(fit_screen(page.win, UPRIGHT, FRAMED), page.scale);
    let mut start = ScreenStart {
        max_size: Some(target.max_size),
        rotate: Some(true),
        bitrate: Some(target.bitrate),
        start_bitrate: None,
        low_latency: page.prefs.low_latency.then_some(true),
        frame_rate60: None,
        thread_boost: None,
        thermal: None,
    };
    add_to_start(&mut start, &page.prefs);
    let asked = &mut page.asked;
    asked.shares += 1;
    asked.share_waits = true;
    asked.at = now();
    asked.target = Some(target);
    asked.encoder = page.prefs.low_latency;
    asked.tests = Asked::of(&page.prefs);
    let (visit, mine) = (page.visit, asked.shares);
    ui.request_from(WindowKind::Mirror, start, None, move |ui, tx, answer| {
        let page = ui.page_mut::<Mirror>();
        if (page.visit, page.asked.shares) != (visit, mine) {
            return;
        }
        page.asked.share_waits = false;
        tx.animated();
        match answer {
            Ok(started) => {
                begin(ui, &started);
                let asked = ui.page::<Mirror>().asked.encoder;
                if let Some(why) = low_latency_note(asked, started.low_latency) {
                    acts::say_once(ui, tx, why);
                }
            }
            Err(no) => page.share.stage = MirrorStage::Ended(if no.code == "denied" { EndReason::Denied } else { EndReason::Failed }),
        }
        sync(ui, tx);
    });
}

/// The phone's answer to `screen.start`, or to `screen.resume` after a drop.
fn begin(ui: &mut Ui, started: &ScreenStarted) {
    let listed = ui.has(Feature::MirrorProtection);
    let page = ui.page_mut::<Mirror>();
    let share = &mut page.share;
    share.frame = Some(Size::new(started.width.into(), started.height.into()));
    // A taken-back share that says nothing keeps what the phone said before.
    share.protection = Some(phone_protection(started.protection, listed, share.protection));
    share.key_frames = started.key_frames == Some(true);
    share.can_encoder = started.low_latency.is_some();
    share.stage = MirrorStage::Live;
    share.control = started.control == Some(true);
    if share.control {
        share.stopped_here = false;
    }
    page.hands.control.begin(started.touch == Some(true));
}

/// The phone ended the share.
pub fn stopped(ui: &mut Ui, _tx: &mut Tx) {
    let share = &mut ui.page_mut::<Mirror>().share;
    share.stage = MirrorStage::Ended(EndReason::Stopped);
    share.control = false;
    share.stopped_here = false;
    share.screen = None;
    share.bar = None;
}

/// The connection dropped: no input goes out, and the picture waits under a note until the share is taken back.
pub fn dropped(ui: &mut Ui, _tx: &mut Tx) {
    let share = &mut ui.page_mut::<Mirror>().share;
    share.stage = MirrorStage::Reconnecting;
    share.control = false;
    share.screen = None;
}

/// Taken back on a new stream, which starts with a key frame: the decoder starts over, the last picture stays.
pub fn resumed(ui: &mut Ui, _tx: &mut Tx, started: &ScreenStarted) {
    if let Some(watch) = &ui.page::<Mirror>().watch {
        watch.decoder.restart();
    }
    begin(ui, started);
}

/// Asks the phone again after it said no or could not share, from a clean start as the window opens.
pub fn try_again(ui: &mut Ui, tx: &mut Tx) {
    let page = ui.page::<Mirror>();
    if page.share.stage.try_again().is_none() || page.asked.share_waits {
        return;
    }
    // A phone that is off or locked can't show its share prompt; turn it on first, and the prompt follows.
    if ui.has(Feature::ScreenWake) {
        ui.request_from(WindowKind::Mirror, ScreenWake {}, None, |_, _, _| {});
    }
    let page = ui.page_mut::<Mirror>();
    if let Some(watch) = &page.watch {
        watch.restart();
    }
    // The phone's page list, its shape and a turn from here outlive the share.
    let (frame, turn) = (page.share.frame, page.share.turn);
    page.share = Share { frame, turn, ..Share::default() };
    ask_to_share(ui);
    sync(ui, tx);
}

/// Turns the phone's screen on and brings up its own unlock step; the picture comes back by itself.
pub fn unlock(ui: &mut Ui, _tx: &mut Tx) {
    let asked = &mut ui.page_mut::<Mirror>().asked;
    if std::mem::replace(&mut asked.unlocking, true) {
        return;
    }
    ui.request_from(WindowKind::Mirror, ScreenWake {}, None, |ui, tx, answer| {
        ui.page_mut::<Mirror>().asked.unlocking = false;
        if let Err(no) = answer {
            let said = if no.msg.is_empty() { "The phone didn't turn its screen on." } else { &no.msg };
            acts::say(ui, tx, said);
        }
    });
}

// ---- what the decoder's threads tell

fn same_window(ui: &Ui, visit: u64) -> bool {
    ui.page::<Mirror>().visit == visit
}

pub fn need_key(ui: &mut Ui, _tx: &mut Tx, visit: u64) {
    let page = ui.page::<Mirror>();
    if !same_window(ui, visit) || !page.live() || !page.share.key_frames {
        return;
    }
    if let Some(watch) = page.watch.as_ref().filter(|_| page.timing()) {
        watch.timed().diag.asked_key();
    }
    ui.request_from(WindowKind::Mirror, ScreenKey {}, None, |_, _, _| {});
}

pub fn sized(ui: &mut Ui, tx: &mut Tx, visit: u64, size: Size) {
    if same_window(ui, visit) && ui.page::<Mirror>().share.frame != Some(size) {
        ui.page_mut::<Mirror>().share.frame = Some(size);
        tx.animated();
        sync(ui, tx);
    }
}

pub fn pictured(ui: &mut Ui, tx: &mut Tx, visit: u64, at: f64) {
    if !same_window(ui, visit) {
        return;
    }
    let page = ui.page_mut::<Mirror>();
    page.share.pictured = true;
    page.first_picture_ms.get_or_insert(at - page.asked.at);
    tx.animated();
    sync(ui, tx);
}

pub fn saw(ui: &mut Ui, tx: &mut Tx, visit: u64, picture: PictureState, top: Option<BarLook>) {
    if !same_window(ui, visit) {
        return;
    }
    let page = ui.page_mut::<Mirror>();
    page.share.picture = picture;
    page.share.top = top;
    if picture.held && page.live() {
        page.share.held_once = true;
    }
    tx.animated();
    sync(ui, tx);
}

pub fn phone_stats(ui: &mut Ui, tx: &mut Tx, stats: &ScreenStats) {
    tx.live_only();
    let page = ui.page::<Mirror>();
    let parsed = serde_json::to_value(stats).ok().and_then(|stats| PhoneStats::parse(&stats));
    if let (Some(watch), Some(stats), true) = (&page.watch, parsed, page.timing()) {
        watch.timed().diag.phone_stats(stats, now() as Millis);
    }
}

/// Gives the meter the pictures it waits for, and takes what it found.
pub fn time_pictures(ui: &mut Ui, _tx: &mut Tx, visit: u64) {
    if !same_window(ui, visit) {
        return;
    }
    let page = ui.page_mut::<Mirror>();
    let (Some(meter), Some(watch)) = (&mut page.hands.control.meter, &page.watch) else { return };
    let mut timed = watch.timed();
    for (pts, at) in std::mem::take(&mut timed.arrived) {
        meter.arrived(pts, at);
    }
    for (pts, at) in std::mem::take(&mut timed.drawn) {
        meter.drawn(pts, at);
    }
    for note in meter.take_notes() {
        match note {
            DelayNote::Changed(stats) => page.delay = stats,
            DelayNote::Clicked { total, idle } => {
                timed.diag.click(total, idle);
                watch.press_found();
            }
            DelayNote::Linked { link, awake } => timed.diag.link(link, awake),
        }
    }
    drop(timed);
    tell_delay(ui);
}

// ---- keeping the phone and the host up to date

/// Brings everything outside the window in line with what the window knows. Called after any change; it asks only
/// for what differs from the last time.
pub fn sync(ui: &mut Ui, tx: &mut Tx) {
    if !ui.page::<Mirror>().open {
        return;
    }
    tell_layout(ui);
    ask_size(ui, tx);
    time_clicks(ui);
    ask_awake(ui, tx);
    ask_pause(ui, tx);
    ask_encoder(ui, tx);
    ask_tests(ui);
    acts::ask_caps(ui);
    hands::sync(ui, tx);
    sound::sync(ui);
    record::sync(ui, tx);
    watch_picture(ui);
    slow_connect(ui, tx);
    let page = ui.page_mut::<Mirror>();
    let visible = page.live() && page.share.pictured && page.prefs_read && page.veil().is_none();
    page.share.hint_shows = page.hint_input().is_some_and(|input| page.share.hint.next(&input, visible));
    turn_device(ui, tx);
}

/// The window takes the phone's shape: upright, turned, or turned by hand.
fn tell_layout(ui: &mut Ui) {
    let page = ui.page_mut::<Mirror>();
    let now = (page.share.frame, page.share.turn);
    if page.asked.layout.replace(now) != Some(now) {
        let frame = now.0.map(|size| (size.width as u32, size.height as u32));
        ui.act(MIRROR, Action::MirrorLayout { frame, turn: now.1.degrees() });
    }
}

/// Sends a request and hands on its answer unread. An answer without what it must say is told apart from no answer.
pub fn ask_raw<R: Request>(ui: &Ui, params: R, then: impl FnOnce(&mut Ui, &mut Tx, Answer<Value>) + Send + 'static) {
    let params = serde_json::to_value(params).unwrap_or_default();
    ui.ask(MIRROR, |reply| Action::Request { t: R::T, params, tag: None, reply }, then);
}

/// Sends a `screen.set`. A phone that does not know it, or answers without a size, is not asked again.
fn set(ui: &Ui, change: ScreenSet, then: impl FnOnce(&mut Ui, &ScreenSetAnswer) + Send + 'static) {
    let (visit, share) = (ui.page::<Mirror>().visit, ui.page::<Mirror>().asked.shares);
    ask_raw(ui, change, move |ui, _, answer| {
        let page = ui.page_mut::<Mirror>();
        if (page.visit, page.asked.shares) != (visit, share) {
            return;
        }
        match answer.map(serde_json::from_value::<ScreenSetAnswer>) {
            Ok(Ok(answer)) => then(ui, &answer),
            Ok(Err(_)) => page.share.can_set = false,
            Err(no) if no.code == "unsupported" => page.share.can_set = false,
            // A phone that is away for a moment may still know it.
            Err(_) => {}
        }
    });
}

fn can_ask(page: &Mirror) -> bool {
    page.live() && page.share.can_set
}

/// A sharp stream for the window as it is now, and no more: after a resize, a move to another display, or a turn.
fn ask_size(ui: &mut Ui, tx: &mut Tx) {
    let page = ui.page::<Mirror>();
    let target = stream_target(page.layout(page.win).screen.size(), page.scale);
    let wanted = can_ask(page) && worth_asking(page.asked.target, target);
    match page.asked.target_waits {
        Some((waits, _)) if wanted && waits == target => return,
        Some((_, timer)) => ui.cancel(timer),
        None if !wanted => return,
        None => {}
    }
    let timer = wanted.then(|| {
        ui.after(tx, SIZE_SETTLES, move |ui, tx| {
            tx.live_only();
            let page = ui.page_mut::<Mirror>();
            page.asked.target_waits = None;
            if can_ask(page) {
                page.asked.target = Some(target);
                set(ui, ScreenSet { max_size: Some(target.max_size), bitrate: Some(target.bitrate), ..NO_CHANGE }, |_, _| {});
            }
        })
    });
    ui.page_mut::<Mirror>().asked.target_waits = timer.map(|timer| (target, timer));
}

/// While the person works the phone from here, a phone that can keeps less video waiting; back when idle or away.
pub fn ask_interactive(ui: &mut Ui) {
    let offered = ui.has(Feature::InteractiveVideo);
    let page = ui.page_mut::<Mirror>();
    let busy = page.controls() && page.hands.control.interacting();
    let ready = offered && can_ask(page);
    if let Some(change) = page.asked.interactive.next(ready, busy) {
        set(ui, change, |_, _| {});
    }
}

/// Keeps the phone awake while this computer controls it, when chosen; out of sight it may sleep, after the same
/// short wait as the pause.
fn ask_awake(ui: &mut Ui, tx: &mut Tx) {
    let page = ui.page::<Mirror>();
    let ready = can_ask(page) && page.share.control;
    let (awake, chosen) = (keep_awake(page.prefs.awake, page.pause()), page.prefs.awake);
    let last = page.asked.awake;
    if ready && last.is_some_and(|last| (last.awake, last.chosen) == (awake, chosen)) || !ready && last.is_none() {
        return;
    }
    if let Some(timer) = last.and_then(|last| last.waits) {
        ui.cancel(timer);
    }
    if !ready {
        ui.page_mut::<Mirror>().asked.awake = None;
        return;
    }
    let ask = move |ui: &mut Ui| set(ui, ScreenSet { awake: Some(awake), ..NO_CHANGE }, |_, _| {});
    let waits = if awake || !chosen {
        ask(ui);
        None
    } else {
        Some(ui.after(tx, millis(PAUSE_AFTER_MS), move |ui, tx| {
            tx.live_only();
            if can_ask(ui.page::<Mirror>()) {
                ask(ui);
            }
        }))
    };
    ui.page_mut::<Mirror>().asked.awake = Some(Awake { awake, chosen, waits });
}

/// Out of sight, the phone stops sending the picture after a moment; back in sight, it goes on at once.
fn ask_pause(ui: &mut Ui, tx: &mut Tx) {
    let page = ui.page_mut::<Mirror>();
    if !page.live() {
        page.asked.paused = false;
    }
    let pause = page.pause() && page.share.can_set && page.share.can_pause;
    match (pause, page.asked.pause_waits) {
        (true, None) if !page.asked.paused => {}
        (false, waits) => {
            page.asked.pause_waits = None;
            let asked = std::mem::take(&mut page.asked.paused);
            let ready = can_ask(page);
            if let Some(timer) = waits {
                ui.cancel(timer);
            }
            if asked && ready {
                set(ui, ScreenSet { paused: Some(false), ..NO_CHANGE }, |_, _| {});
            }
            return;
        }
        _ => return,
    }
    let timer = ui.after(tx, millis(PAUSE_AFTER_MS), |ui, tx| {
        tx.live_only();
        let page = ui.page_mut::<Mirror>();
        page.asked.pause_waits = None;
        page.asked.paused = true;
        set(ui, ScreenSet { paused: Some(true), ..NO_CHANGE }, |ui, answer| {
            // An older phone leaves `paused` out and keeps sending: not asked again.
            if answer.paused != Some(true) {
                let page = ui.page_mut::<Mirror>();
                page.share.can_pause = false;
                page.asked.paused = false;
            }
        });
    });
    ui.page_mut::<Mirror>().asked.pause_waits = Some(timer);
}

/// The low-latency encoder, switched from the menu during a share: the phone restarts its encoder.
fn ask_encoder(ui: &mut Ui, tx: &mut Tx) {
    let page = ui.page_mut::<Mirror>();
    let chosen = page.prefs.low_latency;
    if !page.live() || std::mem::replace(&mut page.asked.encoder, chosen) == chosen {
        return;
    }
    if page.share.can_encoder && page.share.can_set {
        set(ui, ScreenSet { low_latency: Some(chosen), ..NO_CHANGE }, |_, _| {});
    } else if let Some(why) = low_latency_note(chosen, None) {
        // An older phone: the note says why nothing changes.
        acts::say_once(ui, tx, why);
    }
}

/// The other test switches; only a phone that lists `mirrorTests` offers them.
fn ask_tests(ui: &mut Ui) {
    let offered = ui.has(Feature::MirrorTests);
    let page = ui.page_mut::<Mirror>();
    let mut change = NO_CHANGE;
    if !page.live() || !page.prefs_read || !add_changed(&mut change, page.asked.tests, &page.prefs) {
        return;
    }
    page.asked.tests = Asked::of(&page.prefs);
    if offered && page.share.can_set {
        set(ui, change, |_, _| {});
    }
}

/// The delay readout times clicks, and a newer phone sends its encoder's numbers, only while it shows.
fn time_clicks(ui: &mut Ui) {
    let page = ui.page_mut::<Mirror>();
    let timing = page.timing();
    if std::mem::replace(&mut page.asked.timing, timing) == timing {
        return;
    }
    let can_set = page.share.can_set;
    if let Some(watch) = &page.watch {
        watch.time(timing);
        if timing && !can_set {
            watch.timed().diag.phone_support(false);
        }
    }
    page.hands.control.meter = timing.then(DelayMeter::default);
    if !timing {
        page.delay = DelayStats::default();
        page.panels.delay = false;
    }
    if can_set && (timing || page.live()) {
        set(ui, ScreenSet { stats: Some(timing), ..NO_CHANGE }, move |ui, answer| {
            let page = ui.page::<Mirror>();
            if let (true, Some(watch)) = (timing, &page.watch) {
                watch.timed().diag.phone_support(answer.stats == Some(true));
            }
        });
    }
    tell_delay(ui);
}

/// Home's phone card shows the delay too; the host lets it through at most once a second.
fn tell_delay(ui: &mut Ui) {
    let page = ui.page_mut::<Mirror>();
    let ms = page.delay.total.filter(|_| page.timing());
    if std::mem::replace(&mut page.asked.delay_ms, ms) != ms {
        ui.act(MIRROR, Action::MirrorDelay { ms });
    }
}

fn watch_picture(ui: &mut Ui) {
    let page = ui.page_mut::<Mirror>();
    let veiled = page.veil().is_some();
    let Some(watch) = &page.watch else { return };
    // As the veil comes up it takes the kept still, once; blurring a still costs nothing per frame.
    if !veiled {
        page.share.still = None;
    } else if page.share.still.is_none() {
        page.share.still = watch.still();
    }
    let on = page.live() && page.share.pictured && !page.out_of_sight();
    watch.look(Look { on, top: page.top_on(), veiled, frame: page.share.frame.unwrap_or_default() });
    watch.decoder.set_turn(calm_media::Turn::from_degrees(page.share.turn.degrees().into()));
}

/// The connecting screen says what to do once the phone has been asked for a while.
fn slow_connect(ui: &mut Ui, tx: &mut Tx) {
    let page = ui.page_mut::<Mirror>();
    let asking = page.share.stage == MirrorStage::Asking;
    page.share.slow &= asking;
    match page.asked.slow_waits {
        None if asking && !page.share.slow => {
            let timer = ui.after(tx, millis(CONNECT_HINT_MS), |ui, tx| {
                let page = ui.page_mut::<Mirror>();
                page.asked.slow_waits = None;
                page.share.slow = page.share.stage == MirrorStage::Asking;
                tx.animated();
            });
            ui.page_mut::<Mirror>().asked.slow_waits = Some(timer);
        }
        Some(timer) if !asking => {
            page.asked.slow_waits = None;
            ui.cancel(timer);
        }
        _ => {}
    }
}

/// The device turns into its new shape, the way the phone turned.
fn turn_device(ui: &mut Ui, tx: &mut Tx) {
    let page = ui.page_mut::<Mirror>();
    let layout = page.layout(page.win);
    let spin = &mut page.spin;
    let was = spin.landscape.replace(layout.landscape);
    if was.is_none_or(|was| was == layout.landscape) {
        return;
    }
    let from = spin.from.take().unwrap_or(if layout.landscape { 90.0 } else { -90.0 });
    let device = layout.device.size();
    spin.angle.snap(from.to_radians());
    spin.scale.snap((device.short() / device.long().max(1.0)) as f32);
    // A value set in the same frame would take the place of the one it starts from.
    ui.after(tx, Duration::from_millis(1), |ui, tx| {
        tx.live_only();
        let spin = &ui.page::<Mirror>().spin;
        spin.angle.set(0.0);
        spin.scale.set(1.0);
    });
}

/// Turned by hand to `turn`, coming from `from` degrees.
pub fn turn_to(ui: &mut Ui, turn: Turn, from: f32) {
    let page = ui.page_mut::<Mirror>();
    page.share.turn = turn;
    page.spin.from = Some(from);
}
