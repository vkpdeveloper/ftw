//! A video that plays while it comes: the host serves it in parts on this computer, and the player reads those.
//! It fits like a photo, with its controls over its lower edge.

use std::cell::RefCell;
use std::time::Duration;

use calm_logic::format::duration_label;
use calm_types::{Action, Millis, WindowKind};
use calm_ui::icons::*;
use calm_ui::kit::media::shown;
use calm_ui::kit::menu::MenuItem;
use calm_ui::kit::{Parts, settles};
use calm_ui::{Look, TimerId, Ui, motion};
use rune::{Color, El, HasPopup, Icon, Live, Phase, Player, PlayerState, Spring, SurfaceFit, Transition, Tx, el, icon, row, tok};

use super::image::standing;
use super::zoom::fit;
use super::{BAR, Body, EDGE, ROUND, Stage, Viewer, ViewerEntry, inside, loading, put, stage_mut, taken};

/// What the keys of the player's own controls start with.
pub const KEYS: &str = "player-";
const FAILED: &str = "Could not play this video";
/// How often the player is looked at.
const TICK: Duration = Duration::from_millis(100);
/// How long the controls stay once the pointer rests.
const CONTROLS: Millis = 2500;
const KNOB: f32 = 10.0;

static FULL_SCREEN: Icon = Icon {
    name: "full-screen",
    view: 24.0,
    body: r#"<path d="M15.5 21C16.8956 21 17.5933 21 18.1611 20.8278C19.4395 20.44 20.44 19.4395 20.8278 18.1611C21 17.5933 21 16.8956 21 15.5M21 8.5C21 7.10444 21 6.40666 20.8278 5.83886C20.44 4.56046 19.4395 3.56004 18.1611 3.17224C17.5933 3 16.8956 3 15.5 3M8.5 21C7.10444 21 6.40666 21 5.83886 20.8278C4.56046 20.44 3.56004 19.4395 3.17224 18.1611C3 17.5933 3 16.8956 3 15.5M3 8.5C3 7.10444 3 6.40666 3.17224 5.83886C3.56004 4.56046 4.56046 3.56004 5.83886 3.17224C6.40666 3 7.10444 3 8.5 3" stroke="currentColor" stroke-linecap="round" stroke-linejoin="round" stroke-width="1.5" fill="none"/>"#,
};

static SPEED: Icon = Icon {
    name: "dashboard-speed-02",
    view: 24.0,
    body: r#"<circle cx="12" cy="18" r="3" stroke="currentColor" stroke-width="1.5" fill="none"/><path d="M12 15V10M22 13C22 7.47715 17.5228 3 12 3C6.47715 3 2 7.47715 2 13" stroke="currentColor" stroke-linecap="round" stroke-width="1.5" fill="none"/>"#,
};
/// As in Chromium's own controls.
const SPEEDS: [(f32, &str); 8] =
    [(0.25, "0.25"), (0.5, "0.5"), (0.75, "0.75"), (1.0, "Normal"), (1.25, "1.25"), (1.5, "1.5"), (1.75, "1.75"), (2.0, "2")];

pub struct Playing {
    player: Player,
    /// Where a hand on the line is, until it lets go.
    scrub: Option<f64>,
    /// The pointer moved over the video a moment ago.
    awake: bool,
    moved_at: Millis,
    /// A timer waits for the pointer to rest.
    rests: bool,
    tick: Option<TimerId>,
    seen: RefCell<Option<Seen>>,
    /// How much of the line is filled, and where its knob is: they move without a redraw.
    part: Live<f32>,
    knob: Live<[f32; 2]>,
    /// How far the knob can go.
    room: f32,
}

/// What the view last showed of the player, but for the line.
#[derive(PartialEq)]
struct Seen {
    state: PlayerState,
    size: Option<(u32, u32)>,
    length: f64,
    sound: Option<bool>,
    /// `None` while the controls are hidden.
    clock: Option<String>,
}

impl Playing {
    fn new(player: Player) -> Self {
        Self {
            player,
            scrub: None,
            awake: true,
            moved_at: 0,
            rests: false,
            tick: None,
            seen: RefCell::default(),
            part: Live::new(0.0),
            knob: Live::new([0.0, 0.0]),
            room: 0.0,
        }
    }

    fn length(&self) -> f64 {
        self.player.duration().filter(|length| *length > 0.0).unwrap_or(0.0)
    }

    fn at(&self) -> f64 {
        self.scrub.unwrap_or_else(|| self.player.time()).clamp(0.0, self.length())
    }

    fn now(&self, menu: bool) -> Seen {
        let state = self.player.state();
        let shows = state != PlayerState::Playing || self.awake || self.scrub.is_some() || menu;
        Seen {
            state,
            size: self.player.natural_size(),
            length: self.length(),
            sound: self.player.has_sound(),
            clock: shows.then(|| clock(self.at())),
        }
    }

    /// Keeps what the view is about to show, and says whether that is with the controls.
    fn show(&self, menu: bool) -> bool {
        let now = self.now(menu);
        let shows = now.clock.is_some();
        let showed = self.seen.replace(Some(now)).is_some_and(|seen| seen.clock.is_some());
        // The line stands still while it is hidden.
        if shows && !showed {
            self.place(false);
        }
        shows
    }

    /// Moves the line to where the player is.
    fn place(&self, glides: bool) {
        let part = (self.at() / self.length().max(1e-6)) as f32;
        let knob = [part * self.room, 0.0];
        if glides {
            self.part.set(part);
            self.knob.set(knob);
        } else {
            self.part.snap(part);
            self.knob.snap(knob);
        }
    }
}

fn clock(seconds: f64) -> String {
    duration_label((seconds * 1000.0) as i64)
}

pub fn load(ui: &mut Ui, _: &mut Tx, made: u32, entry: &ViewerEntry) {
    ui.ask(
        WindowKind::Main,
        |reply| Action::ItemStream { item: entry.item.clone(), reply },
        move |ui, tx, address| {
            let Some(address) = address else { return put(ui, made, Body::Failed(FAILED)) };
            if stage_mut(ui, made).is_none() {
                return;
            }
            let player = Player::url(address);
            // Rune starts every player silent.
            player.set_muted(false);
            player.play();
            put(ui, made, Body::Video(Playing::new(player)));
            tick(ui, tx, made);
        },
    );
}

fn playing(ui: &mut Ui, made: u32) -> Option<&mut Playing> {
    match &mut stage_mut(ui, made)?.body {
        Body::Video(video) => Some(video),
        _ => None,
    }
}

/// Follows the player while something about it moves, and draws again only for what the view does not show yet.
fn tick(ui: &mut Ui, tx: &mut Tx, made: u32) {
    let menu = ui.menu_open();
    let Some(video) = playing(ui, made) else { return tx.live_only() };
    let now = video.now(menu);
    if let PlayerState::Failed(_) = now.state {
        return put(ui, made, Body::Failed(FAILED));
    }
    if now.clock.is_some() {
        video.place(video.scrub.is_none());
    }
    if video.seen.get_mut().as_ref() == Some(&now) {
        tx.live_only();
    }
    if matches!(now.state, PlayerState::Loading | PlayerState::Playing) || video.player.is_seeking() {
        follow(ui, tx, made);
    }
}

/// Looks at the player in a moment, in place of a look still ahead.
fn follow(ui: &mut Ui, tx: &mut Tx, made: u32) {
    let next = ui.after(tx, TICK, move |ui, tx| tick(ui, tx, made));
    let ahead = playing(ui, made).and_then(|video| video.tick.replace(next));
    if let Some(ahead) = ahead {
        ui.cancel(ahead);
    }
}

fn on_show(ui: &Ui) -> Option<u32> {
    ui.page::<Viewer>().open.as_ref().map(|open| open.stage.made)
}

pub fn toggle(ui: &mut Ui, tx: &mut Tx) {
    let Some(made) = on_show(ui) else { return };
    let Some(video) = playing(ui, made) else { return };
    match video.player.state() {
        PlayerState::Playing => video.player.pause(),
        PlayerState::Ended => {
            video.player.seek(0.0);
            video.player.play();
        }
        _ => video.player.play(),
    }
    // It pauses a moment later, a little further on than it is now.
    follow(ui, tx, made);
}

pub fn set_full(ui: &mut Ui, tx: &mut Tx, on: bool) {
    if let Some(open) = &mut ui.page_mut::<Viewer>().open {
        open.full = on;
        tx.set_full_screen(on);
    }
}

fn open_speeds(ui: &mut Ui, tx: &mut Tx, made: u32) {
    ui.open_menu_under(WindowKind::Main, tx, format!("{KEYS}speed"), move |ui| {
        let Some(Body::Video(video)) = ui.page::<Viewer>().open.as_ref().map(|open| &open.stage.body) else { return vec![] };
        let now = video.player.rate();
        let item = |(rate, words): (f32, &str)| {
            let item = MenuItem::new(words).on_press(move |ui, _| {
                if let Some(video) = playing(ui, made) {
                    video.player.set_rate(rate);
                }
            });
            if rate == now { item.icon(&TICK_02) } else { item.picture(None) }
        };
        SPEEDS.map(item).into()
    });
}

fn wake(ui: &mut Ui, tx: &mut Tx, made: u32) {
    let Some(video) = playing(ui, made) else { return tx.live_only() };
    video.moved_at = tx.unix_ms();
    if std::mem::replace(&mut video.awake, true) {
        tx.live_only();
    } else {
        tx.animated();
    }
    if !std::mem::replace(&mut video.rests, true) {
        rest(ui, tx, made, CONTROLS);
    }
}

fn rest(ui: &mut Ui, tx: &mut Tx, made: u32, wait: Millis) {
    ui.after(tx, Duration::from_millis(wait.max(1) as u64), move |ui, tx| {
        let Some(video) = playing(ui, made) else { return tx.live_only() };
        let left = video.moved_at + CONTROLS - tx.unix_ms();
        if left > 0 {
            tx.live_only();
            return rest(ui, tx, made, left);
        }
        (video.rests, video.awake) = (false, false);
        tx.animated();
    });
}

fn seek(ui: &mut Ui, tx: &mut Tx, made: u32, to: f64) {
    if let Some(video) = playing(ui, made) {
        video.scrub = None;
        video.player.seek(to);
        video.place(true);
        follow(ui, tx, made);
    }
}

pub fn view(ui: &Ui, look: Look, entry: &ViewerEntry, stage: &Stage, area: (f32, f32), join: bool, full: bool) -> El {
    let video = if let Body::Video(video) = &stage.body { Some(video) } else { None };
    let shows = video.is_some_and(|video| video.show(ui.menu_open()));
    let natural = video.and_then(|video| video.player.natural_size());
    let thumb = entry.thumb.as_ref().and_then(|id| ui.image(id));
    let area = if full { area } else { inside(area) };
    let size = match (natural, &thumb) {
        (Some((w, h)), _) => Some(fit((w as f32, h as f32), area, full)),
        (None, Some(thumb)) => Some(standing(entry.size, thumb.pixels.size(), area)),
        (None, None) => video.map(|_| area),
    };
    let made = stage.made;
    let frame = size.map(|(w, h)| {
        let radius = if full { 0.0 } else { ROUND };
        let fill = || el().pin(Some(0.0), Some(0.0), Some(0.0), Some(0.0)).transition(Transition::none());
        let place = el().key("picture").size(w, h).radius(radius).clip_rounded(radius).role("group").label(entry.name());
        (if join { taken(&entry.key, place) } else { place })
            // Under the small picture until it has one of its own: Rune loads nothing for a player that is not drawn.
            .maybe(video.map(|video| fill().key("player-frame").video(&video.player, SurfaceFit::Fit).focusable(false).on_press(toggle)))
            .maybe(thumb.as_ref().filter(|_| natural.is_none()).map(|thumb| fill().child(shown(thumb, SurfaceFit::Fill))))
            .maybe(video.filter(|_| natural.is_some()).map(|video| controls(look, video, shows, made, w, full)))
    });
    let room = el()
        .key("viewer-video")
        .transition(Transition::none())
        .pin(Some(0.0), Some(0.0), Some(0.0), Some(0.0))
        .center()
        .on_pointer_move_local(move |ui: &mut Ui, _, tx| wake(ui, tx, made))
        .maybe(frame)
        .maybe(natural.is_none().then(|| loading(look, "Loading")));
    if thumb.is_none() { settles(room) } else { room }
}

/// The player's row: play, the clock, the line, sound and full screen. It goes while the video plays and the pointer
/// rests.
fn controls(look: Look, video: &Playing, shows: bool, made: u32, width: f32, full: bool) -> El {
    let player = &video.player;
    let plays = player.state() == PlayerState::Playing;
    let (at, length) = (video.at(), video.length());
    let ink = look.strip_ink();
    let button = |key: &str, glyph: &'static Icon, label: &str| {
        motion::pressable(el().key(format!("{KEYS}{key}")).size(32.0, 32.0).radius(16.0).center())
            .hover_fill(ink.alpha(0.1))
            .role("button")
            .label(label)
            .help(label)
            .child(icon(glyph, 18.0).color(ink))
    };
    let silent = player.muted() || player.volume() <= 0.0;
    let sound = player.has_sound() == Some(true) && width > 260.0;
    let time = look.text(12.0, format!("{} / {}", clock(at), clock(length))).color(ink).font_features([(*b"tnum", 1)]);
    let bar = look
        .pill_strip(row())
        .key("player-bar")
        .w((width - 2.0 * EDGE).clamp(1.0, 620.0))
        .h(BAR)
        .radius(BAR / 2.0)
        .px((BAR - 32.0) / 2.0)
        .gap(6.0)
        .center_y()
        .child(button("play", if plays { &PAUSE } else { &PLAY }, if plays { "Pause" } else { "Play" }).on_press(toggle))
        .maybe((width > 200.0).then_some(time))
        .child(line("position", "Playback position", (at, length), clock(at)).child(played(ink, video, made)).when(length > 0.0, |line| {
            line.range_step((length / 20.0).clamp(0.1, 5.0))
                .on_step(move |ui: &mut Ui, by, tx| {
                    let Some(at) = playing(ui, made).map(|video| video.at()) else { return };
                    let step = (length / 20.0).clamp(0.1, 5.0);
                    seek(ui, tx, made, (at + step * by as f64).clamp(0.0, length));
                })
                .on_set_value(move |ui: &mut Ui, to, tx| seek(ui, tx, made, to))
                .on_drag(move |ui: &mut Ui, drag, tx| {
                    let to = f64::from((drag.x / drag.w.max(1.0)).clamp(0.0, 1.0)) * length;
                    if drag.phase == Phase::Up {
                        return seek(ui, tx, made, if drag.cancelled() { f64::from(drag.data) } else { to });
                    }
                    let Some(video) = playing(ui, made) else { return };
                    if drag.phase == Phase::Down {
                        drag.data = video.player.time() as f32;
                    }
                    video.scrub = Some(to);
                    video.player.seek_fast(to);
                    video.place(false);
                    tx.instant();
                })
        }))
        .maybe(sound.then(|| {
            let (glyph, label) = if silent { (&VOLUME_OFF, "Unmute") } else { (&VOLUME_HIGH, "Mute") };
            button("mute", glyph, label).on_press(move |ui: &mut Ui| {
                if let Some(video) = playing(ui, made) {
                    video.player.set_muted(!video.player.muted());
                }
            })
        }))
        .maybe((sound && width > 420.0).then(|| {
            let volume = if player.muted() { 0.0 } else { player.volume() };
            let set = move |ui: &mut Ui, to: f64| {
                if let Some(video) = playing(ui, made) {
                    video.player.set_muted(false);
                    video.player.set_volume(to.clamp(0.0, 1.0) as f32);
                }
            };
            let words = format!("{}%", (volume * 100.0).round());
            let line = line("volume", "Volume", (f64::from(volume), 1.0), words);
            el().w(72.0).child(
                line.child(filled(ink, volume))
                    .range_step(0.1)
                    .on_step(move |ui: &mut Ui, by, _| set(ui, f64::from(volume) + 0.1 * by as f64))
                    .on_set_value(move |ui: &mut Ui, to, _| set(ui, to))
                    .on_drag(move |ui: &mut Ui, drag, _| set(ui, f64::from(drag.x / drag.w.max(1.0)))),
            )
        }))
        .maybe((width > 320.0).then(|| {
            button("speed", &SPEED, "Playback speed")
                .has_popup(HasPopup::Menu)
                .on_press(move |ui: &mut Ui, tx: &mut Tx| open_speeds(ui, tx, made))
        }))
        .child(
            button("full", &FULL_SCREEN, if full { "Leave full screen" } else { "Full screen" })
                .on_press(move |ui: &mut Ui, tx: &mut Tx| set_full(ui, tx, !full)),
        );
    row()
        .pin(Some(0.0), None, Some(0.0), Some(EDGE))
        .justify_center()
        .opacity(if shows { 1.0 } else { 0.0 })
        .opacity_motion(if shows { motion::fade_in() } else { motion::fade_out() })
        .child(bar)
}

/// What a thin line is in, with room around it for a hand.
fn line(key: &str, label: &str, (value, to): (f64, f64), words: String) -> El {
    el().key(format!("{KEYS}{key}"))
        .grow(1.0)
        .min_w(24.0)
        .h(24.0)
        .px(4.0)
        .center_y()
        .role("slider")
        .label(label)
        .range_value(value, 0.0, to.max(1e-6))
        .a11y_value(words)
}

/// A thin line filled to `part`.
fn filled(ink: Color, part: f32) -> El {
    row()
        .w_full()
        .center_y()
        .child(el().h(4.0).grow(part.max(0.0001)).radius(2.0).fill(ink))
        .child(el().size(KNOB, KNOB).radius(KNOB / 2.0).fill(ink))
        .child(el().h(4.0).grow((1.0 - part).max(0.0001)).radius(2.0).fill(ink.alpha(0.25)))
}

/// The same line filled to where the player is. It moves without a redraw, so its knob has to know how wide the line
/// is, and the line takes a new width at once rather than leave the knob behind.
fn played(ink: Color, video: &Playing, made: u32) -> El {
    let glide = tok::motion::DEFAULT;
    let strip = |right: f32| el().pin(Some(0.0), Some((KNOB - 4.0) / 2.0), Some(right), None).h(4.0).radius(2.0);
    el().w_full()
        .h(KNOB)
        .motion(Spring::NONE)
        .on_layout_tx(move |ui: &mut Ui, [_, _, width, _]: [f32; 4], tx: &mut Tx| {
            tx.live_only();
            if let Some(video) = playing(ui, made) {
                video.room = width - KNOB;
                video.place(false);
            }
        })
        .child(strip(0.0).fill(ink.alpha(0.25)))
        .child(strip(KNOB).fill(ink).origin(0.0, 0.5).live_w_frac(video.part.smooth(glide)))
        .child(el().absolute(0.0, 0.0).size(KNOB, KNOB).radius(KNOB / 2.0).fill(ink).live_offset(video.knob.smooth(glide)))
}
