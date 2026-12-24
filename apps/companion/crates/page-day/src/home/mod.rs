//! Home answers four questions: is my phone OK (the phone card), what needs me (Needs you), what is going on (Now),
//! and what do I want to do (Focus, Send and do). It fits the window and never scrolls as a page: it picks columns by
//! width and how tightly to pack by height, and only on a window too small for everything does a column scroll on
//! its own, under the phone and the dock. Texts stay on the Messages page.

mod away;
mod focus;
mod going;
mod needs;
mod phone;
mod send;

use std::collections::HashMap;
use std::time::Duration;

use calm_logic::home::{HomeDensity, deep_span_ms, home_layout};
use calm_types::bridge::OsName;
use calm_types::protocol::ShotMode;
use calm_types::{Millis, Snapshot, View};
use calm_ui::shell::PageSpec;
use calm_ui::{Look, Page, TimerId, Ui, motion, now};
use rune::{Cx, El, IntoTextStr, ScrollSpec, TextEdit, Tx, col, el, row};

pub const PAGE: PageSpec = PageSpec::new(View::Home, view);

/// What Home shows while no phone is paired: the first run, by the crate that knows pairing.
pub type Pairing = fn(&Ui, &mut Cx<Ui>) -> El;

pub struct Home {
    pairing: Pairing,
    /// The return Home already welcomed, so it does once.
    welcomed: Option<Millis>,
    here: Visit,
}

/// The room the dock takes, and air above it: a column ends there, and scrolls on under it.
const DOCK: f32 = 92.0;
/// How far a column reaches past its cards, so their shadows are not cut off.
const BLEED: f32 = 16.0;

/// What lasts while Home shows: drafts and work under way. Leaving Home drops it.
struct Visit {
    goal: TextEdit,
    minutes: u32,
    starting: bool,
    ending: bool,
    sending: TextEdit,
    /// By app.
    replies: HashMap<String, needs::Reply>,
    ringing: bool,
    answering: bool,
    copied: Option<(String, TimerId)>,
    shooting: Option<ShotMode>,
    welcome: Option<Millis>,
    /// The end of the deep session on show, and where its bar starts.
    deep: Option<(Millis, Millis)>,
}

impl Default for Visit {
    fn default() -> Self {
        Self {
            goal: TextEdit::default(),
            minutes: 25,
            starting: false,
            ending: false,
            sending: TextEdit::default(),
            replies: HashMap::new(),
            ringing: false,
            answering: false,
            copied: None,
            shooting: None,
            welcome: None,
            deep: None,
        }
    }
}

impl Home {
    pub fn new(pairing: Pairing) -> Self {
        Self { pairing, welcomed: None, here: Visit::default() }
    }
}

impl Page for Home {
    fn on_state(ui: &mut Ui, before: &Snapshot, tx: &mut Tx) {
        if ui.view != View::Home {
            return;
        }
        let was = before.phone.as_ref();
        let is = ui.phone();
        if was.map(|phone| (&phone.id, phone.connected)) != is.map(|phone| (&phone.id, phone.connected)) {
            // Away or another phone: the ring is not known to go on.
            here(ui).ringing = false;
        }
        if cards(before) != cards(&ui.snap) {
            tx.animated();
        }
        follow(ui, tx.unix_ms());
    }
}

/// Which cards and rows there are, to know when one came or went.
fn cards(snap: &Snapshot) -> impl PartialEq + use<> {
    let phone = snap.phone.as_ref().map(|phone| {
        let deep = phone.deep.as_ref().is_some_and(|deep| deep.active);
        let apps: Vec<String> = phone.notifications.iter().map(|notif| notif.pkg.clone()).collect();
        let call = phone.call.as_ref().map(|call| call.state);
        (phone.connected, deep, apps, call, phone.otp.as_ref().map(|otp| otp.time), phone.media.is_some(), phone.live_updates.len())
    });
    let transfers: Vec<_> = snap.transfers.iter().take(5).map(|transfer| (transfer.id.clone(), transfer.state)).collect();
    (phone, transfers)
}

fn here(ui: &mut Ui) -> &mut Visit {
    &mut ui.page_mut::<Home>().here
}

/// Notes a return to welcome, and where a deep session's bar starts: the phone sends only its end.
fn follow(ui: &mut Ui, now: Millis) {
    let Some(phone) = ui.phone() else { return };
    let back_from = phone.back_from;
    let ends_at = phone.deep.as_ref().filter(|deep| deep.active).and_then(|deep| deep.ends_at);
    let home = ui.page_mut::<Home>();
    if back_from.is_some() && back_from != home.welcomed {
        home.welcomed = back_from;
        home.here.welcome = back_from;
    }
    if home.here.deep.map(|(end, _)| end) != ends_at {
        home.here.deep = ends_at.map(|end| (end, end - deep_span_ms(end - now)));
    }
}

fn view(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    if ui.phone().is_none() {
        return (ui.page::<Home>().pairing)(ui, cx);
    }
    fitted(ui, cx).on_mount(|ui: &mut Ui, tx| follow(ui, tx.unix_ms())).on_unmount(|ui: &mut Ui, tx| {
        *here(ui) = Visit::default();
        tx.live_only();
    })
}

/// How tightly Home packs its cards, for the pieces below.
#[derive(Clone, Copy)]
struct Room {
    look: Look,
    density: HomeDensity,
    /// The phone is connected. Away, Focus and Send and do keep their shape, dimmed, and answer nothing.
    live: bool,
    /// How wide Focus is.
    focus: f32,
}

fn fitted(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    let (width, height) = cx.window_size();
    let height = height - if ui.snap.os == OsName::Darwin { 52.0 } else { 44.0 };
    let side = |density| match density {
        HomeDensity::Roomy => 24.0,
        HomeDensity::Short => 20.0,
        HomeDensity::Tiny => 16.0,
    };
    let density = home_layout(0.0, height).density;
    let inner = width - 2.0 * side(density);
    let columns = home_layout(inner, height).columns;
    let gap = if density == HomeDensity::Roomy { 20.0 } else { 16.0 };
    let wide = inner.min(1480.0);
    let focus = match columns {
        3 => (wide - 2.0 * gap) / 3.3,
        2 => (wide - gap) / 2.15,
        _ => wide,
    };
    let room = Room { look: ui.look(cx), density, live: ui.connected(), focus };

    let asked = needs::Needs::of(ui, now(cx, Some(Duration::from_secs(30))));
    let phone = phone::card(ui, cx, room, asked.rows);
    let mut first: Vec<El> = Vec::new();
    let mut second: Vec<El> = Vec::new();
    if room.live {
        first.extend(away::welcome(ui, room));
        first.extend(going::deep_done(ui, cx, room));
        first.extend(going::deep_running(ui, cx, room));
        first.push(needs::section(ui, room, &asked));
        first.extend(going::section(ui, room));
    } else {
        first.extend(away::routes(ui, room));
        first.push(away::still_here(ui, room));
        second.push(away::caption(ui, room));
    }
    second.extend(focus::section(ui, room));
    let third = send::section(ui, room);

    // They come up one after the other, from the top left.
    let column = |place: usize, key: &str, share: f32, cards: Vec<El>| {
        let cards = cards.into_iter().enumerate().map(|(i, card)| motion::section(card, place + i + 1).motion(motion::soft()));
        let column = col().key(key).w_full().h_full().min_h(0.0).px(BLEED).pb(DOCK).gap(gap);
        let column = column.scroll(ScrollSpec::default()).scroll_edge_fade(20.0).children(cards);
        el().grow(share).min_w(0.0).h_full().min_h(0.0).child(column)
    };
    let columns = match columns {
        3 => {
            vec![column(0, "needs-column", 1.3, first), column(1, "focus-column", 1.0, second), column(2, "send-column", 1.0, vec![third])]
        }
        2 => {
            first.push(third);
            vec![column(0, "needs-column", 1.15, first), column(1, "focus-column", 1.0, second)]
        }
        _ => {
            first.extend(second);
            first.push(third);
            vec![column(0, "needs-column", 1.0, first)]
        }
    };
    el().key("home").w_full().h_full().px(side(density)).pt(room.pick(8.0, 4.0, 0.0)).child(
        col()
            .w_full()
            .h_full()
            .max_w(1480.0)
            .mx_auto_in(inner)
            .gap(gap)
            .child(motion::section(phone, 0))
            .child(row().grow(1.0).min_h(0.0).mx(-BLEED).gap(gap - 2.0 * BLEED).children(columns)),
    )
}

/// Centres a box with a widest size.
trait Centred {
    fn mx_auto_in(self, inner: f32) -> El;
}

impl Centred for El {
    fn mx_auto_in(self, inner: f32) -> El {
        self.ml(((inner - 1480.0) / 2.0).max(0.0))
    }
}

/// What a fact says with its colour.
#[derive(Clone, Copy, PartialEq)]
enum Tone {
    Plain,
    /// Amber only for a low battery, readable on black and on white.
    Warn,
}

impl Room {
    fn roomy(self) -> bool {
        self.density == HomeDensity::Roomy
    }

    fn tiny(self) -> bool {
        self.density == HomeDensity::Tiny
    }

    fn pick<T>(self, roomy: T, short: T, tiny: T) -> T {
        match self.density {
            HomeDensity::Roomy => roomy,
            HomeDensity::Short => short,
            HomeDensity::Tiny => tiny,
        }
    }

    /// The card every section sits on.
    fn card(self, card: El) -> El {
        self.look.card(card.w_full().radius(22.0))
    }

    /// A titled part of Home.
    fn section(self, key: &str, label: impl IntoTextStr, body: El) -> El {
        let look = self.look;
        let label = look.text(13.0, label).font(look.weight(13.0, 600.0)).color(look.muted).role("heading").level(2);
        col().key(key).w_full().child(el().w_full().px(6.0).pb(self.pick(10.0, 6.0, 6.0)).child(label)).child(body)
    }

    /// [`Self::section`] for what works only with the phone here: away it keeps its shape, dimmed, and answers nothing.
    fn section_dimmed(self, key: &str, label: impl IntoTextStr, body: El) -> El {
        let section = self.section(key, label, body);
        if self.live { section } else { section.dim(0.4).inert().a11y_hidden() }
    }

    /// The padding of a row in Needs you or Now: slimmer on a short window.
    fn row(self) -> El {
        let (x, y) = self.pick((18.0, 14.0), (16.0, 10.0), (16.0, 10.0));
        row().w_full().px(x).py(y).gap(14.0).center_y()
    }

    /// Quiet words under a row's title.
    fn sub(self, words: impl IntoTextStr) -> El {
        self.look.text(13.0, words).color(self.look.muted)
    }

    /// One thing about the phone, in quiet words behind its icon: there to read, not to press.
    fn fact(self, glyph: &'static rune::Icon, words: impl IntoTextStr, tone: Tone) -> El {
        let look = self.look;
        let ink = match tone {
            Tone::Plain => look.muted,
            Tone::Warn => tinted(look, 0xf5a524, 0.62),
        };
        row().gap(6.0).center_y().child(look.icon(glyph, 16.0).color(ink)).child(look.text(13.0, words).color(ink))
    }

    /// A round badge for a row: an icon on a soft disc.
    fn badge(self, glyph: &'static rune::Icon) -> El {
        let look = self.look;
        let (side, size) = self.pick((40.0, 19.0), (32.0, 17.0), (32.0, 17.0));
        el().size(side, side).radius(side / 2.0).center().fill(look.surface).child(look.icon(glyph, size)).a11y_hidden()
    }

    /// A thin line that fills from the left.
    fn bar(self, label: &str, done: f32) -> El {
        let look = self.look;
        let part = done.clamp(0.0, 1.0);
        el().h(4.0)
            .radius(2.0)
            .clip_rounded(2.0)
            .fill(look.ink_at(0.12))
            .role("progressbar")
            .label(label)
            .range_value(f64::from(part * 100.0), 0.0, 100.0)
            .child(el().h(4.0).w_frac(part).radius(2.0).fill(look.ink_at(0.8)).frame_motion(motion::soft()))
    }

    /// A line of plain words over the sections, close to the one below it.
    fn line(self, key: &str, words: String) -> El {
        let look = self.look;
        el().key(key).w_full().px(6.0).mb(-8.0).child(look.words(14.0, words).color(look.ink_at(0.7)))
    }
}

/// A colour laid into the ink, as `color-mix(in srgb, colour share, ink)`.
fn tinted(look: Look, colour: u32, share: f32) -> rune::Color {
    calm_ui::theme::over(calm_ui::theme::rgb(colour, share), look.ink)
}
