//! The main window around its pages: the title row with the phone, the page area, the dock, toasts, the drop
//! overlay and the Find key. Pages plug in through [`PageSpec`], so the shell knows none of them.
//!
//! ```ignore
//! ui.install(Shell::new([PageSpec::new(View::Home, home::view), PageSpec::new(View::Files, files::view).find(kit::focus_find)])
//!     .lift(View::Files, files::toast_lift)
//!     .overlay(pairing::youre_set));
//! ui.start(None);
//! // the main window's view is `shell::main_view`
//! ```

mod dock;
mod header;
mod phone;
mod work;

use calm_logic::listkeys::{KeyPress, is_find_key};
use calm_types::bridge::OsName;
use calm_types::protocol::Feature;
use calm_types::{Action, PushEvent, Snapshot, View, WindowKind};
use rune::{Cx, El, Key, KeyEvent, Transition, Tx, col, el, panic_boundary};

use crate::kit::{Parts, toast_host};
use crate::{Look, Page, Ui, motion};

/// A page of the main window. `draw` returns the page's whole area: it is as wide and tall as the window below the
/// title row, and scrolls by itself ([`Look::page`] does both).
#[derive(Clone, Copy)]
pub struct PageSpec {
    pub view: View,
    pub draw: fn(&Ui, &mut Cx<Ui>) -> El,
    /// What Cmd F (Ctrl F) does here; [`crate::kit::focus_find`] for a page with a search field.
    pub find: Option<fn(&mut Ui, &mut Tx)>,
}

impl PageSpec {
    pub const fn new(view: View, draw: fn(&Ui, &mut Cx<Ui>) -> El) -> Self {
        Self { view, draw, find: None }
    }

    #[must_use]
    pub const fn find(mut self, find: fn(&mut Ui, &mut Tx)) -> Self {
        self.find = Some(find);
        self
    }
}

type Lift = fn(&Ui) -> f32;
type Overlay = fn(&Ui, &mut Cx<Ui>) -> Option<El>;

/// The shell's own state, in a slot like any page's.
#[derive(Default)]
pub struct Shell {
    pages: Vec<PageSpec>,
    overlays: Vec<Overlay>,
    lifts: Vec<(View, Lift)>,
    /// Counts presses on Try again, so the page that failed is built again.
    retries: u32,
    dropping: bool,
    phone: phone::Panel,
    chat: Option<Option<String>>,
}

impl Shell {
    pub fn new(pages: impl IntoIterator<Item = PageSpec>) -> Self {
        Self { pages: pages.into_iter().collect(), ..Self::default() }
    }

    /// Something over every page, drawn while it returns an element: a sheet that can come up anywhere.
    #[must_use]
    pub fn overlay(mut self, draw: Overlay) -> Self {
        self.overlays.push(draw);
        self
    }

    /// How far toasts rise on a page that has a strip of its own above the dock, 0 while it has none.
    #[must_use]
    pub fn lift(mut self, view: View, by: fn(&Ui) -> f32) -> Self {
        self.lifts.push((view, by));
        self
    }

    fn spec(&self, view: View) -> Option<PageSpec> {
        self.pages.iter().find(|page| page.view == view).copied()
    }
}

impl Page for Shell {
    fn on_push(ui: &mut Ui, window: WindowKind, event: &PushEvent, tx: &mut Tx) {
        if window != WindowKind::Main {
            return;
        }
        // The page a push is about hears it too, in its own `on_push`, and shows what was picked.
        let (view, afresh) = match event {
            PushEvent::Navigate(view) => (*view, false),
            PushEvent::NotifFocus { .. } => (View::Notifications, false),
            PushEvent::Compose { .. } => (View::Messages, false),
            PushEvent::HistoryShow(_) => (View::Notifications, true),
            PushEvent::ListShow(_) => (View::Lists, true),
            PushEvent::ChatOpen(chat) => {
                ui.open_chat_next(chat.clone());
                (View::Chats, true)
            }
            PushEvent::Otp { code, app_name } => return ui.toast(tx, format!("{code} copied, from {app_name}")),
            PushEvent::HeldSent { phone_name, .. } => return ui.toast(tx, format!("Sent when {phone_name} came back")),
            _ => return,
        };
        tx.animated();
        ui.go(view, afresh);
    }

    fn on_state(ui: &mut Ui, before: &Snapshot, tx: &mut Tx) {
        if ui.view == View::Notifications {
            ui.mark_notifs_seen(tx);
        }
        phone::follow(ui, before);
    }
}

impl Ui {
    /// The chat the Assistant opens on next, `None` inside for a new one. Go to [`View::Chats`] afresh after it.
    pub fn open_chat_next(&mut self, chat: Option<String>) {
        self.page_mut::<Shell>().chat = Some(chat);
    }

    /// Takes what [`Ui::open_chat_next`] left, once.
    pub fn take_chat_to_open(&mut self) -> Option<Option<String>> {
        self.page_mut::<Shell>().chat.take()
    }

    fn can_drop(&self) -> bool {
        self.has(Feature::Files)
    }
}

/// The main window's view.
pub fn main_view(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    ui.frame(cx, WindowKind::Main, |look, cx| {
        let shell = ui.page::<Shell>();
        let lift = shell.lifts.iter().find(|(view, _)| *view == ui.view).map_or(0.0, |(_, by)| by(ui));
        let window = look
            .canvas(el().key("window").w_full().h_full())
            .child(find_key(ui.snap.os == OsName::Darwin))
            .child(col().w_full().h_full().child(header::view(ui, look, cx)).child(page_area(ui, look, cx, shell)))
            .child(dock::view(ui, look, cx))
            .child(toast_host(ui, look, work::view(ui, look), lift))
            .children(shell.overlays.iter().filter_map(|draw| draw(ui, cx)))
            .maybe(phone::panel(ui, look, cx))
            .maybe(shell.dropping.then(|| drop_overlay(ui, look)));
        // Files takes drops itself, into the folder that is open. An open chat takes the ones over it.
        if ui.view == View::Files { window } else { window.on_drop_files(send_dropped).on_drop_hover(show_dropping) }
    })
}

/// Hears the Find key wherever focus is.
fn find_key(mac: bool) -> El {
    el().key("find-key").absolute(0.0, 0.0).size(0.0, 0.0).key_layer(move |ui: &mut Ui, event: &KeyEvent, tx| {
        let Key::Command(key) = event.key else { return false };
        let mods = event.mods;
        // Off the Mac `cmd` is Ctrl itself.
        let mut letter = [0; 4];
        let press = KeyPress {
            key: key.encode_utf8(&mut letter),
            meta: if mac { mods.cmd } else { mods.logo },
            ctrl: mods.ctrl,
            alt: mods.alt,
            shift: mods.shift,
        };
        let find = ui.page::<Shell>().spec(ui.view).and_then(|page| page.find);
        match find.filter(|_| is_find_key(press, mac)) {
            Some(find) => {
                find(ui, tx);
                true
            }
            None => false,
        }
    })
}

fn page_area(ui: &Ui, look: Look, cx: &mut Cx<Ui>, shell: &Shell) -> El {
    let content = match shell.spec(ui.view) {
        Some(page) => {
            let visit = (ui.view, ui.visit, shell.retries);
            panic_boundary("page-content", visit, || (page.draw)(ui, cx), |_| page_problem(look))
        }
        None => el(),
    };
    let page = el()
        .key(format!("{}:{}", ui.view, ui.visit))
        .pin(Some(0.0), Some(0.0), Some(0.0), Some(0.0))
        .when(ui.view == View::Notifications, |page| {
            page.on_mount(|ui: &mut Ui, tx| {
                ui.mark_notifs_seen(tx);
                tx.live_only();
            })
        })
        .child(el().w_full().h_full().child(content));
    el().key("pages")
        .role("main")
        .w_full()
        .grow(1.0)
        .min_h(0.0)
        .clip_y()
        .child_exit(motion::page_leaves(ui.turn))
        .child(motion::page(page, ui.turn))
}

/// What a page that failed shows in its place: never a blank window.
fn page_problem(look: Look) -> El {
    let retry = look.pill("Try again").key("retry").on_press(|ui: &mut Ui| ui.page_mut::<Shell>().retries += 1);
    let words = look.empty("This page hit a problem", "The rest of CalmOS still works. Try again, or open another page.", Some(retry));
    el().w_full().h_full().px(24.0).pb(128.0).pt(8.0).child(words)
}

fn show_dropping(ui: &mut Ui, over: bool, tx: &mut Tx) {
    ui.page_mut::<Shell>().dropping = over;
    tx.animated();
}

fn send_dropped(ui: &mut Ui, paths: &[std::path::PathBuf], tx: &mut Tx) {
    show_dropping(ui, false, tx);
    if ui.can_drop() && !paths.is_empty() {
        ui.act(WindowKind::Main, Action::SendFiles { paths: paths.to_vec() });
    }
}

fn drop_overlay(ui: &Ui, look: Look) -> El {
    let words = if ui.can_drop() { format!("Drop to send to {}", ui.phone_name()) } else { "Connect your phone to send files".into() };
    let card = el().key("dropping").pin(Some(12.0), Some(12.0), Some(12.0), Some(12.0)).paint_order(55).radius(28.0).center();
    let card = if look.glass.is_some() { look.panel(card) } else { card.fill(look.bg.alpha(0.85)) };
    card.border(2.0, look.ink_at(0.4))
        .border_dash(6.0, 4.0)
        .transition(Transition::scale(0.985).combined(Transition::opacity()))
        .transition_motion(motion::fade_in(), motion::fade_out())
        .child(look.display(26.0, words))
}
