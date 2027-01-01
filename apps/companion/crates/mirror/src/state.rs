//! Everything the window knows, in one place. `session::sync` turns it into what the phone and the host are asked.

use std::sync::LazyLock;
use std::time::Instant;

use calm_logic::shareprotection::{HintInput, PhoneProtection, ProtectionHint};
use calm_logic_input::delay::DelayStats;
use calm_logic_input::interactive::InteractiveAsk;
use calm_logic_mirror::bar_look::BarLook;
use calm_logic_mirror::frame::{Chrome, FrameLayout, Size, Turn, frame_layout};
use calm_logic_mirror::launcher::{LauncherCaps, MoreMenu, PillButton, more_menu, pill_buttons};
use calm_logic_mirror::pause::should_pause;
use calm_logic_mirror::phone_bar::PhoneBar;
use calm_logic_mirror::picture::PictureState;
use calm_logic_mirror::prefs::DEFAULT_PREFS;
use calm_logic_mirror::screenstate::{MirrorCover, MirrorStage, ScreenState, VeilNote, hidden_note, mirror_cover, offers_unlock};
use calm_logic_mirror::stream::StreamTarget;
use calm_logic_mirror::switches::Asked;
use calm_types::bridge::MirrorDo;
use calm_types::bridge::MirrorPrefs;
use calm_types::protocol::Feature;
use calm_types::requests::VolumeLevel;
use calm_types::{PushEvent, Snapshot, WindowKind};
use calm_ui::{Page, TimerId, Ui};
use rune::{Live, Pixels, Tx};

use crate::files::Files;
use crate::hands::Hands;
use crate::record::Record;
use crate::sound::Sound;
use crate::watch::Watch;
use crate::{acts, session, sound};

pub const MIRROR: WindowKind = WindowKind::Mirror;
pub const MAC: bool = cfg!(target_os = "macos");

/// Milliseconds on one steady clock, shared by the events, the decoder's threads and the timers.
pub fn now() -> f64 {
    static START: LazyLock<Instant> = LazyLock::new(Instant::now);
    // Never 0, so "a moment ago" is a time too.
    START.elapsed().as_secs_f64() * 1000.0 + 60_000.0
}

/// The window's state, in the shared [`Ui`].
pub struct Mirror {
    /// Counts the times the window opened; what was asked for an earlier one is not heard.
    pub(crate) visit: u64,
    pub(crate) open: bool,
    /// The window's size and the display's pixels per point.
    pub(crate) win: Size,
    pub(crate) scale: f64,
    /// Minimized or hidden, as the host says.
    pub(crate) hidden: bool,
    /// Covered whole or on another desktop, as the system says. On Wayland nothing else tells of a minimized window.
    pub(crate) covered: bool,
    pub(crate) leaving: bool,
    pub(crate) prefs: MirrorPrefs,
    /// The saved choices are in: phone sound waits for them, so a sound turned off never starts.
    pub(crate) prefs_read: bool,

    pub(crate) share: Share,
    pub(crate) asked: AskedOf,
    pub(crate) watch: Option<Watch>,

    pub(crate) hands: Hands,
    pub(crate) sound: Sound,
    pub(crate) record: Record,
    pub(crate) files: Files,
    pub(crate) panels: Panels,
    pub(crate) note: Option<Note>,
    pub(crate) notes: u64,
    /// Lines said once in this window.
    pub(crate) said: Vec<String>,
    pub(crate) delay: DelayStats,
    /// From the first ask to the first picture.
    pub(crate) first_picture_ms: Option<f64>,
    pub(crate) spin: Spin,
}

/// What the phone said about the share, and what became of it here.
pub(crate) struct Share {
    pub stage: MirrorStage,
    pub frame: Option<Size>,
    pub turn: Turn,
    /// The first picture is drawn: the connecting screen gives way to it.
    pub pictured: bool,
    pub control: bool,
    /// Control was stopped from here, not on the phone: a phone that lists `controlResume` gives it back.
    pub stopped_here: bool,
    /// The phone sends a key frame when asked; older ones are waited for.
    pub key_frames: bool,
    /// False once the phone said it does not know `screen.set`.
    pub can_set: bool,
    /// False once the phone left `paused` out of its reply: it can't pause the picture.
    pub can_pause: bool,
    /// The phone switches its low-latency encoder on and off during a share.
    pub can_encoder: bool,
    pub screen: Option<Shown>,
    pub bar: Option<PhoneBar>,
    pub picture: PictureState,
    /// The bar to draw over a blank top.
    pub top: Option<BarLook>,
    pub caps: Option<LauncherCaps>,
    pub protection: Option<PhoneProtection>,
    pub hint: ProtectionHint,
    pub hint_shows: bool,
    pub held_once: bool,
    pub hint_closed: bool,
    /// The phone has been asked for a while, so the connecting screen says what to do.
    pub slow: bool,
    /// The picture the veil blurs, taken as it comes up.
    pub still: Option<Pixels>,
}

/// The phone's `screen.state`.
#[derive(Clone, Debug, Default, PartialEq)]
pub(crate) struct Shown {
    pub shown: bool,
    pub reason: Option<String>,
    pub paused: bool,
}

/// What was asked last, so each thing is asked once.
#[derive(Default)]
pub(crate) struct AskedOf {
    /// Only the newest ask to share counts, and only one waits at a time.
    pub shares: u64,
    pub share_waits: bool,
    pub at: f64,
    pub unlocking: bool,
    pub target: Option<StreamTarget>,
    pub target_waits: Option<(StreamTarget, TimerId)>,
    pub encoder: bool,
    pub tests: Asked,
    pub interactive: InteractiveAsk,
    pub awake: Option<Awake>,
    pub paused: bool,
    pub pause_waits: Option<TimerId>,
    pub layout: Option<(Option<Size>, Turn)>,
    pub delay_ms: Option<f64>,
    pub timing: bool,
    pub caps_for: Option<Option<String>>,
    pub slow_waits: Option<TimerId>,
}

/// `screen.set` `awake`, or the wait before it.
#[derive(Clone, Copy, PartialEq)]
pub(crate) struct Awake {
    pub awake: bool,
    pub chosen: bool,
    pub waits: Option<TimerId>,
}

#[derive(Default)]
pub(crate) struct Panels {
    pub more: bool,
    /// The pointer is on the More panel, so a press there does not close it.
    pub on_more: bool,
    /// Or on its button, which answers the press itself.
    pub on_toggle: bool,
    pub keys: bool,
    pub delay: bool,
    pub volume: Option<VolumeLevel>,
}

pub(crate) struct Note {
    pub id: u64,
    pub words: String,
}

/// The turn of the device on its way to rest: radians, and the size it starts from.
pub(crate) struct Spin {
    pub angle: Live<f32>,
    pub scale: Live<f32>,
    /// Which way the next change of shape turns, in degrees: set by a turn from here; the phone's own is guessed.
    pub from: Option<f32>,
    pub landscape: Option<bool>,
}

impl Default for Share {
    fn default() -> Self {
        Self {
            stage: MirrorStage::Asking,
            frame: None,
            turn: Turn::None,
            pictured: false,
            control: false,
            stopped_here: false,
            key_frames: false,
            can_set: true,
            can_pause: true,
            can_encoder: false,
            screen: None,
            bar: None,
            picture: PictureState::default(),
            top: None,
            caps: None,
            protection: None,
            hint: ProtectionHint::default(),
            hint_shows: false,
            held_once: false,
            hint_closed: false,
            slow: false,
            still: None,
        }
    }
}

impl Default for Spin {
    fn default() -> Self {
        Self { angle: Live::new(0.0), scale: Live::new(1.0), from: None, landscape: None }
    }
}

impl Default for Mirror {
    fn default() -> Self {
        Self {
            visit: 0,
            open: false,
            win: Size::new(360.0, 720.0),
            scale: 1.0,
            hidden: false,
            covered: false,
            leaving: false,
            prefs: DEFAULT_PREFS,
            prefs_read: false,
            share: Share::default(),
            asked: AskedOf::default(),
            watch: None,
            hands: Hands::default(),
            sound: Sound::default(),
            record: Record::default(),
            files: Files::default(),
            panels: Panels::default(),
            note: None,
            notes: 0,
            said: Vec::new(),
            delay: DelayStats::default(),
            first_picture_ms: None,
            spin: Spin::default(),
        }
    }
}

/// A phone's screen before the phone said its own.
pub(crate) const UPRIGHT: Size = Size::new(1080.0, 2400.0);

impl Mirror {
    pub(crate) fn live(&self) -> bool {
        self.share.stage == MirrorStage::Live
    }

    pub(crate) fn controls(&self) -> bool {
        self.live() && self.share.control
    }

    /// Why the phone hides its screen now, if it does.
    pub(crate) fn cover(&self) -> Option<MirrorCover> {
        let hidden = self.share.screen.as_ref().and_then(|screen| {
            let state = ScreenState { shown: screen.shown, reason: screen.reason.as_deref(), paused: screen.paused };
            hidden_note(state, self.share.picture)
        });
        mirror_cover(self.share.stage, hidden, self.share.pictured)
    }

    pub(crate) fn veil(&self) -> Option<VeilNote> {
        match self.cover() {
            Some(MirrorCover::Note(note)) => Some(note),
            _ => None,
        }
    }

    /// The picture's size as shown, turned by hand or not.
    pub(crate) fn shown(&self) -> Size {
        self.share.turn.shown(self.share.frame.unwrap_or(UPRIGHT))
    }

    pub(crate) fn chrome(&self) -> Chrome {
        Chrome::of(self.prefs.framed)
    }

    pub(crate) fn layout(&self, win: Size) -> FrameLayout {
        frame_layout(win, self.shown(), self.chrome())
    }

    /// A blank top where the phone's status bar should be may get one drawn: upright and live only.
    pub(crate) fn top_on(&self) -> bool {
        self.live() && self.share.pictured && self.veil().is_none() && self.share.turn == Turn::None && !self.shown().landscape()
    }

    pub(crate) fn out_of_sight(&self) -> bool {
        self.hidden || self.covered
    }

    /// Out of sight, the phone stops sending the picture, unless it is being recorded; its sound plays on.
    pub(crate) fn pause(&self) -> bool {
        should_pause(self.live(), self.out_of_sight(), self.record.state.elapsed(0).is_some())
    }

    /// Clicks are timed only while the readout shows.
    pub(crate) fn timing(&self) -> bool {
        self.live() && self.prefs.delay
    }

    pub(crate) fn hint_input(&self) -> Option<HintInput> {
        Some(HintInput {
            phone: self.share.protection?,
            held_once: self.share.held_once,
            closed: self.share.hint_closed,
            never_again: !self.prefs.protection_hint,
        })
    }
}

/// What the phone's home screen offers now, from the snapshot and what it said it can open.
pub(crate) fn more_of(ui: &Ui) -> MoreMenu {
    let page = ui.page::<Mirror>();
    if !page.live() || !ui.has(Feature::Launcher) {
        return more_menu(None, None, None);
    }
    let phone = ui.phone();
    let device = phone.filter(|_| ui.has(Feature::Device)).and_then(|phone| phone.device.as_ref());
    let profile = phone.filter(|_| ui.has(Feature::Profiles)).and_then(|phone| phone.profile.as_ref());
    more_menu(page.share.caps.as_ref(), device, profile)
}

pub(crate) fn pill_of(ui: &Ui, more: &MoreMenu) -> Vec<PillButton> {
    let page = ui.page::<Mirror>();
    if !page.live() {
        return Vec::new();
    }
    let caps = page.share.caps.as_ref().filter(|_| ui.has(Feature::Launcher));
    pill_buttons(page.share.control, caps, !more.is_empty())
}

pub(crate) fn can_unlock(ui: &Ui) -> bool {
    let page = ui.page::<Mirror>();
    offers_unlock(page.veil(), page.share.stage, ui.has(Feature::ScreenWake))
}

/// The phone gives control back after it was stopped from here.
pub(crate) fn can_take(ui: &Ui) -> bool {
    let share = &ui.page::<Mirror>().share;
    ui.page::<Mirror>().live() && !share.control && share.stopped_here && ui.has(Feature::ControlResume)
}

impl Page for Mirror {
    fn on_push(ui: &mut Ui, window: WindowKind, event: &PushEvent, tx: &mut Tx) {
        if window != MIRROR {
            return;
        }
        let page = ui.page_mut::<Mirror>();
        match event {
            PushEvent::MirrorPrefs(prefs) => page.prefs = prefs.clone(),
            PushEvent::MirrorShown(shown) => page.hidden = !shown,
            PushEvent::MirrorDo(what) => return do_it(ui, tx, what),
            PushEvent::VideoStop => {
                session::stopped(ui, tx);
                sound::ended(ui);
            }
            PushEvent::MirrorReconnecting => {
                session::dropped(ui, tx);
                sound::ended(ui);
            }
            PushEvent::MirrorResumed(started) => session::resumed(ui, tx, started),
            PushEvent::ScreenState { shown, reason, paused } => {
                page.share.screen = Some(Shown { shown: *shown, reason: reason.clone(), paused: *paused });
            }
            PushEvent::ControlState(on) => {
                // Stopped on the phone while this computer controlled it: that holds until a new share.
                if !on && page.share.control {
                    page.share.stopped_here = false;
                }
                page.share.control = *on;
            }
            PushEvent::StatusBar(bar) => {
                let before = page.share.bar.take();
                page.share.bar = Some(calm_logic_mirror::phone_bar::keep_icons(bar.clone(), before));
            }
            PushEvent::ScreenStats(stats) => return session::phone_stats(ui, tx, stats),
            PushEvent::AudioState { on, reason, rate, channels } => {
                sound::state(ui, tx, *on, reason.as_deref(), *rate, *channels);
            }
            PushEvent::AudioMute(mute) => sound::mute(ui, tx, *mute),
            _ => return,
        }
        tx.animated();
        session::sync(ui, tx);
    }

    fn on_state(ui: &mut Ui, _before: &Snapshot, tx: &mut Tx) {
        if ui.page::<Mirror>().open {
            session::sync(ui, tx);
        }
    }
}

fn do_it(ui: &mut Ui, tx: &mut Tx, what: &MirrorDo) {
    tx.animated();
    acts::run(ui, tx, what);
    session::sync(ui, tx);
}
