//! Banners in the corner: the newest card on top with the rest stacked behind it. Pointing at the stack fans it out,
//! never more than fit on the screen (the rest stay as the "N more" count), with Clear all, which closes the stack
//! here only; the phone keeps them.
//!
//! Each banner leaves after its time or stays until closed. Hovering the stack or typing a reply holds them all, and
//! letting go gives each its full time again. In the bottom corner the stack grows upwards.
//! Only the cards take the pointer: everywhere else clicks go to the apps below.

mod card;
mod view;

use std::time::Duration;

use calm_logic::banners::{Timed, banners_due};
use calm_types::bridge::{Banner, BannerDo, OpenWhere, OsName};
use calm_types::{Action, PushEvent, WindowKind};
use calm_ui::{Page, TimerId, Ui};
use rune::{TextEdit, Tx};

use crate::{Focus, Layer, Place, WindowSpec};

pub use view::view;

/// The one reply field, on the card being answered.
const REPLY: &str = "banner-reply";
/// Long enough for a card to leave and the stack to close up, so the shrinking window never cuts them off.
const SHRINK: Duration = Duration::from_millis(420);
/// Clear room the window keeps beyond the cards. A card arriving, or opening its actions or reply field, grows the
/// stack by less than this, so the window is big enough before it catches up.
const ROOM: f32 = 100.0;
/// The tallest card (two lines of text) with the gap under it, used to cap how many fit on the screen.
const CARD_MAX: f32 = 126.0;
/// Padding around the stack and the Clear all row.
const CHROME: f32 = 80.0;
const FRAME: Duration = Duration::from_millis(16);

/// How the banners want their window. It is hidden while there are none (`Action::BannerHeight { height: 0.0 }`).
/// The cards are marked `El::hit()`, so a window made with `OverlayInput::Regions` lets other clicks through by itself.
pub fn spec(_liquid: bool) -> WindowSpec {
    WindowSpec {
        kind: WindowKind::Banner,
        title: "Banners",
        size: (400.0, 120.0),
        min_size: None,
        glass_radius: None,
        system_shadow: false,
        bare: true,
        layer: Layer::AboveAll,
        focus: Focus::WhenAsked,
        place: Place::Edge,
        overlay: true,
        click_through: true,
        kept: true,
    }
}

pub fn install(ui: &mut Ui) {
    // Windows starts in the bottom corner, the rest at the top; each banner then says where it sits.
    let bottom = ui.snap.os == OsName::Win32;
    ui.install(BannerWindow { bottom, ..BannerWindow::default() });
}

/// How a card that leaves goes.
#[derive(Clone, Copy, Default, PartialEq)]
enum Goes {
    /// Out to the side: closed, answered or out of time.
    #[default]
    Away,
    /// Up behind the first one, as the stack closes.
    Tucked,
    /// Down to the edges that peek out: a newer one lies on it now.
    Under,
}

struct Shown {
    banner: Box<Banner>,
    /// Its time, from when it came or was last let go.
    timed: Timed,
    /// A reply that was begun and left.
    draft: String,
    sending: bool,
}

#[derive(Default)]
pub(crate) struct BannerWindow {
    /// Newest first.
    list: Vec<Shown>,
    /// The pointer is on the stack, and on this card of it.
    hover: bool,
    card: Option<String>,
    replying: Option<String>,
    reply: TextEdit,
    expanded: bool,
    goes: Goes,
    /// The corner the newest banner was placed in; kept while the last one leaves.
    bottom: bool,
    timer: Option<TimerId>,
    /// The height the cards need, and the one the window was last asked to have.
    wanted: f32,
    reported: f32,
    shrink: Option<TimerId>,
}

impl BannerWindow {
    fn held(&self) -> bool {
        self.hover || self.replying.is_some()
    }

    fn shown(&self, id: &str) -> Option<&Shown> {
        self.list.iter().find(|shown| shown.banner.id == id)
    }

    fn shown_mut(&mut self, id: &str) -> Option<&mut Shown> {
        self.list.iter_mut().find(|shown| shown.banner.id == id)
    }

    /// How many cards the fanned out stack shows.
    fn fanned(&self) -> usize {
        self.list.len().min(fit())
    }

    fn visible(&self) -> usize {
        if self.expanded { self.fanned() } else { self.list.len().min(1) }
    }
}

/// How many cards fit on the smallest screen there is, beside its taskbar or menu bar.
fn fit() -> usize {
    let heights = rune::displays().into_iter().map(|display| (f64::from(display.work_area().1.1) / display.scale.max(0.5)) as f32);
    let screen = heights.reduce(f32::min).unwrap_or(900.0);
    (((screen - ROOM - CHROME) / CARD_MAX).floor() as usize).max(1)
}

impl Page for BannerWindow {
    fn on_push(ui: &mut Ui, _: WindowKind, event: &PushEvent, tx: &mut Tx) {
        match event {
            PushEvent::Banner(banner) => {
                let timed = Timed { id: banner.id.clone(), at: tx.unix_ms(), life: banner.life.map(|life| life as i64) };
                let page = ui.page_mut::<BannerWindow>();
                page.bottom = banner.bottom;
                page.goes = Goes::Under;
                let draft = page.shown_mut(&banner.id).map(|old| std::mem::take(&mut old.draft)).unwrap_or_default();
                page.list.retain(|shown| shown.banner.id != banner.id);
                page.list.insert(0, Shown { banner: banner.clone(), timed, draft, sending: false });
                changed(ui, tx);
            }
            PushEvent::BannerGone(id) => remove(ui, tx, |shown| shown.banner.id == *id),
            PushEvent::BannerReply(id) => {
                // Reply to the latest notification: that card comes to the top with its reply field open.
                let page = ui.page_mut::<BannerWindow>();
                if let Some(at) = page.list.iter().position(|shown| shown.banner.id == *id) {
                    page.list[..=at].rotate_right(1);
                }
                answer(ui, tx, Some(id.clone()));
            }
            _ => {}
        }
    }
}

/// Takes cards away here; what the host should do about them is the caller's.
fn remove(ui: &mut Ui, tx: &mut Tx, gone: impl Fn(&Shown) -> bool) {
    let page = ui.page_mut::<BannerWindow>();
    page.goes = Goes::Away;
    page.list.retain(|shown| !gone(shown));
    if let Some(first) = page.list.first() {
        page.bottom = first.banner.bottom;
    }
    changed(ui, tx);
}

/// Runs after every change to the list or to what holds it.
fn changed(ui: &mut Ui, tx: &mut Tx) {
    let page = ui.page_mut::<BannerWindow>();
    if page.card.as_deref().is_some_and(|id| page.shown(id).is_none()) {
        page.card = None;
    }
    if page.replying.as_deref().is_some_and(|id| page.shown(id).is_none()) {
        page.replying = None;
        page.reply.replace_text("");
        ui.act(WindowKind::Banner, Action::BannerFocus { on: false });
    }
    if ui.page::<BannerWindow>().list.is_empty() {
        point(ui, tx, false);
    }
    fan(ui, tx);
    rearm(ui, tx);
    // A push alone would land without its entrance.
    tx.animated();
}

/// Waits for the next banner whose time runs out.
fn rearm(ui: &mut Ui, tx: &mut Tx) {
    let page = ui.page_mut::<BannerWindow>();
    if let Some(timer) = page.timer.take() {
        ui.cancel(timer);
    }
    let page = ui.page::<BannerWindow>();
    if page.held() {
        return;
    }
    let now = tx.unix_ms();
    let timed: Vec<_> = page.list.iter().map(|shown| shown.timed.clone()).collect();
    let (gone, next) = banners_due(&timed, now);
    let Some(due) = (if gone.is_empty() { next } else { Some(now) }) else { return };
    let timer = ui.after(tx, Duration::from_millis((due - now).max(0) as u64), |ui, tx| {
        let page = ui.page_mut::<BannerWindow>();
        page.timer = None;
        let timed: Vec<_> = page.list.iter().map(|shown| shown.timed.clone()).collect();
        let (gone, _) = banners_due(&timed, tx.unix_ms());
        for id in &gone {
            tell(ui, id, BannerDo::Close);
        }
        remove(ui, tx, |shown| gone.contains(&shown.banner.id.as_str()));
    });
    ui.page_mut::<BannerWindow>().timer = Some(timer);
}

/// Fans the stack out while it is held, once the window has made room, so no card slides in cut off.
fn fan(ui: &mut Ui, tx: &mut Tx) {
    let page = ui.page_mut::<BannerWindow>();
    let wants = page.held() && page.list.len() > 1;
    if !wants {
        if page.expanded {
            page.goes = Goes::Tucked;
        }
        page.expanded = false;
        return;
    }
    if page.expanded {
        return;
    }
    let height = page.reported + page.fanned() as f32 * CARD_MAX + CHROME;
    report(ui, height);
    ui.after(tx, FRAME, |ui, tx| {
        let page = ui.page_mut::<BannerWindow>();
        if page.held() && page.list.len() > 1 {
            page.expanded = true;
            page.goes = Goes::Away;
            tx.animated();
        }
    });
}

fn report(ui: &mut Ui, height: f32) {
    let page = ui.page_mut::<BannerWindow>();
    page.reported = height;
    if let Some(timer) = page.shrink.take() {
        ui.cancel(timer);
    }
    ui.act(WindowKind::Banner, Action::BannerHeight { height });
}

/// The stack took this height: the window grows at once and shrinks only after what left is gone.
fn laid_out(ui: &mut Ui, height: f32, tx: &mut Tx) {
    let page = ui.page_mut::<BannerWindow>();
    page.wanted = if page.list.is_empty() { 0.0 } else { height + ROOM };
    follow(ui, tx);
    tx.live_only();
}

fn follow(ui: &mut Ui, tx: &mut Tx) {
    let page = ui.page_mut::<BannerWindow>();
    if let Some(timer) = page.shrink.take() {
        ui.cancel(timer);
    }
    let page = ui.page::<BannerWindow>();
    let wanted = page.wanted;
    if wanted > page.reported {
        report(ui, wanted);
    } else if wanted < page.reported && !(page.bottom && page.hover) {
        // In the bottom corner a window that shrinks takes the cards from under the pointer's last place, as `pointed` says.
        let timer = ui.after(tx, SHRINK, move |ui, _| report(ui, wanted));
        ui.page_mut::<BannerWindow>().shrink = Some(timer);
    }
}

/// The pointer came onto the stack or left it.
fn point(ui: &mut Ui, tx: &mut Tx, on: bool) {
    let page = ui.page_mut::<BannerWindow>();
    if page.hover == on {
        return;
    }
    hold(ui, tx, |page| page.hover = on);
    ui.act(WindowKind::Banner, Action::BannerMouse { on });
    if !on {
        follow(ui, tx);
    }
}

/// The stack says the pointer came or went. In the bottom corner the window grows upwards under a still pointer, which
/// then counts as gone from the cards until it moves: there only a move off them, or out of the window, is believed.
fn pointed(ui: &mut Ui, tx: &mut Tx, on: bool) {
    if on || !ui.page::<BannerWindow>().bottom {
        point(ui, tx, on);
    }
}

/// Changes what holds the banners. Letting go gives each its full time again.
fn hold(ui: &mut Ui, tx: &mut Tx, change: impl FnOnce(&mut BannerWindow)) {
    let page = ui.page_mut::<BannerWindow>();
    let held = page.held();
    change(page);
    if held && !page.held() {
        let now = tx.unix_ms();
        for shown in &mut page.list {
            shown.timed.at = now;
        }
    }
    if held != page.held() {
        fan(ui, tx);
        rearm(ui, tx);
        tx.animated();
    }
}

/// Opens the reply field on a card, or closes it.
fn answer(ui: &mut Ui, tx: &mut Tx, id: Option<String>) {
    let on = id.is_some();
    hold(ui, tx, |page| {
        let text = std::mem::take(&mut page.reply.text);
        if let Some(old) = page.replying.take()
            && let Some(shown) = page.shown_mut(&old)
        {
            shown.draft = text;
        }
        let draft = id.as_deref().and_then(|id| page.shown_mut(id)).map(|shown| std::mem::take(&mut shown.draft));
        page.reply.replace_text(draft.unwrap_or_default());
        page.reply.set_caret(page.reply.text.len());
        page.replying = id;
    });
    ui.act(WindowKind::Banner, Action::BannerFocus { on });
    if on {
        tx.focus_when_shown(REPLY, false);
    }
    changed(ui, tx);
}

fn tell(ui: &Ui, id: &str, what: BannerDo) {
    let id = id.to_owned();
    ui.ask(WindowKind::Banner, |reply| Action::Banner { id, what, reply }, |_, _, _| {});
}

/// Closes a card, doing what was asked of it.
fn finish(ui: &mut Ui, tx: &mut Tx, id: &str, what: BannerDo) {
    tell(ui, id, what);
    remove(ui, tx, |shown| shown.banner.id == id);
}

fn clear_all(ui: &mut Ui, tx: &mut Tx) {
    for shown in &ui.page::<BannerWindow>().list {
        tell(ui, &shown.banner.id, BannerDo::Close);
    }
    remove(ui, tx, |_| true);
}

/// Sends an answer; the card leaves once the phone has it, and stays with the words when it does not.
fn send(ui: &mut Ui, id: &str, words: &str) {
    let words = words.trim().to_owned();
    let Some(shown) = ui.page_mut::<BannerWindow>().shown_mut(id) else { return };
    if words.is_empty() || shown.sending {
        return;
    }
    shown.sending = true;
    let id = id.to_owned();
    let asked = id.clone();
    ui.ask(
        WindowKind::Banner,
        |reply| Action::Banner { id: asked, what: BannerDo::Reply(words), reply },
        move |ui, tx, sent| {
            if sent {
                finish(ui, tx, &id, BannerDo::Close);
            } else if let Some(shown) = ui.page_mut::<BannerWindow>().shown_mut(&id) {
                shown.sending = false;
            }
        },
    );
}

fn send_typed(ui: &mut Ui, _: &mut Tx) {
    let page = ui.page::<BannerWindow>();
    if let Some(id) = page.replying.clone() {
        let words = page.reply.text.clone();
        send(ui, &id, &words);
    }
}

fn open_at(ui: &mut Ui, tx: &mut Tx, id: &str, target: OpenWhere) {
    let Some(rich) = ui.page::<BannerWindow>().shown(id).and_then(|shown| shown.banner.rich.as_ref()) else { return };
    let (phone_id, key) = (rich.phone_id.clone(), rich.notif.key.clone());
    ui.ask(WindowKind::Banner, |reply| Action::NotifOpen { phone_id, key, target, reply }, |_, _, _| {});
    finish(ui, tx, id, BannerDo::Close);
}
