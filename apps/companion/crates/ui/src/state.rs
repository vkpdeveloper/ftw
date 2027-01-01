//! The one state every window draws from. Rune has a single state type per app, so each page keeps
//! its own struct in a typed slot here: `ui.page::<Home>()`, `ui.page_mut::<Home>()`.

use std::any::{Any, TypeId};
use std::cell::RefCell;
use std::collections::HashMap;
use std::rc::Rc;
use std::sync::Arc;

use calm_logic::buildshares::land_on;
use calm_logic::lastpage::{LAST_PAGE_KEY, start_page};
use calm_logic::reads::Reads;
use calm_types::bridge::{LivePhone, Refused, Unshared, UsageFeature};
use calm_types::protocol::Feature;
use calm_types::requests::Request;
use calm_types::{Action, Host, PushEvent, Reply, Snapshot, View, WindowKind};
use rune::{Cx, Tx};

use crate::chat::ChatParts;
use crate::images::Images;
use crate::item_menu::OpenWith;
use crate::kit::menu::OpenMenu;
use crate::prefs::Prefs;
use crate::query::Queries;
use crate::theme::Look;
use crate::timers::Timers;
use crate::toast::Toasts;

/// A change to run on the UI thread.
pub type Change = Box<dyn FnOnce(&mut Ui, &mut Tx) + Send>;
/// Runs a change on the UI thread and draws again. The app gives [`rune::AppHandle::update`]; tests give a queue.
pub type Later = Arc<dyn Fn(Change) + Send + Sync>;

/// What a control does when it is used.
pub(crate) type Run = Rc<dyn Fn(&mut Ui, &mut Tx)>;

/// One page's or window's own state.
pub trait Page: Any + Sized {
    /// Something the host sent to this page's window.
    fn on_push(_ui: &mut Ui, _window: WindowKind, _event: &PushEvent, _tx: &mut Tx) {}
    /// The snapshot changed from `before` to `ui.snap`.
    fn on_state(_ui: &mut Ui, _before: &Snapshot, _tx: &mut Tx) {}
}

struct Slot {
    state: Box<dyn Any>,
    on_push: fn(&mut Ui, WindowKind, &PushEvent, &mut Tx),
    on_state: fn(&mut Ui, &Snapshot, &mut Tx),
}

pub struct Ui {
    pub snap: Arc<Snapshot>,
    pub view: View,
    /// Bumped to open a view afresh on what was picked, even when it is the view showing.
    pub visit: u32,
    pub queries: Queries,
    pub prefs: Prefs,
    /// Which way the last page change went along the dock: -1, 0 or 1.
    pub(crate) turn: f32,
    pub(crate) images: Images,
    pub(crate) timers: Timers,
    pub(crate) toasts: Toasts,
    pub(crate) reads: Reads,
    pub(crate) read_here: RefCell<Option<crate::push::ReadHere>>,
    pub(crate) menu: Option<OpenMenu>,
    pub(crate) open_with: Option<OpenWith>,
    pub(crate) chat: ChatParts,
    pub(crate) font: Option<&'static str>,
    pub(crate) calllog: crate::push::CalllogRun,
    host: Arc<dyn Host>,
    later: Later,
    pages: HashMap<TypeId, Slot>,
    order: Vec<TypeId>,
}

impl Ui {
    pub fn new(snap: Arc<Snapshot>, host: Arc<dyn Host>, later: Later) -> Self {
        Self {
            snap,
            view: View::Home,
            visit: 0,
            queries: Queries::default(),
            prefs: Prefs::default(),
            turn: 0.0,
            images: Images::default(),
            timers: Timers::default(),
            toasts: Toasts::default(),
            reads: Reads::default(),
            read_here: RefCell::default(),
            menu: None,
            open_with: None,
            chat: ChatParts::default(),
            font: None,
            calllog: Default::default(),
            host,
            later,
            pages: HashMap::new(),
            order: Vec::new(),
        }
    }

    /// Every page adds its state once, before the first frame.
    pub fn install<P: Page>(&mut self, page: P) {
        let id = TypeId::of::<P>();
        if self.pages.insert(id, Slot { state: Box::new(page), on_push: P::on_push, on_state: P::on_state }).is_none() {
            self.order.push(id);
        }
    }

    pub fn page<P: Page>(&self) -> &P {
        self.pages.get(&TypeId::of::<P>()).and_then(|slot| slot.state.downcast_ref()).expect("page installed before the first frame")
    }

    pub fn page_mut<P: Page>(&mut self) -> &mut P {
        self.pages.get_mut(&TypeId::of::<P>()).and_then(|slot| slot.state.downcast_mut()).expect("page installed before the first frame")
    }

    /// Asks the host for something, with no answer needed.
    pub fn act(&self, from: WindowKind, action: Action) {
        self.host.act(from, action);
    }

    /// Asks the host for something and runs `then` here with the answer:
    /// `ui.ask(Main, |reply| Action::CacheSize { reply }, |ui, tx, bytes| ..)`.
    pub fn ask<T: Send + 'static>(
        &self,
        from: WindowKind,
        action: impl FnOnce(Reply<T>) -> Action,
        then: impl FnOnce(&mut Ui, &mut Tx, T) + Send + 'static,
    ) {
        let later = self.later.clone();
        let reply = Reply::new(move |value| later(Box::new(move |ui, tx| then(ui, tx, value))));
        self.host.act(from, action(reply));
    }

    /// Sends one request to the phone from the main window, past the cache. The answer is parsed off the UI thread.
    pub fn request<R: Request>(&self, params: R, then: impl FnOnce(&mut Ui, &mut Tx, Result<R::Answer, Refused>) + Send + 'static) {
        self.request_from(WindowKind::Main, params, None, then);
    }

    /// [`Ui::request`] for a window other than the main one: the phone's picture goes to the window that asked for it.
    /// `tag` names the [`PushEvent::Delta`] and [`PushEvent::Step`] a streamed answer arrives in.
    pub fn request_from<R: Request>(
        &self,
        from: WindowKind,
        params: R,
        tag: Option<String>,
        then: impl FnOnce(&mut Ui, &mut Tx, Result<R::Answer, Refused>) + Send + 'static,
    ) {
        let later = self.later.clone();
        let reply = Reply::new(move |outcome: Result<serde_json::Value, Refused>| {
            let answer = outcome.and_then(crate::query::parse::<R>);
            later(Box::new(move |ui, tx| then(ui, tx, answer)));
        });
        self.host.act(from, Action::Request { t: R::T, params: crate::query::params_of(&params), tag, reply });
    }

    /// For work on another thread that ends in a change here.
    pub fn later(&self) -> Later {
        self.later.clone()
    }

    pub fn phone(&self) -> Option<&LivePhone> {
        self.snap.phone.as_ref()
    }

    pub fn connected(&self) -> bool {
        self.phone().is_some_and(|phone| phone.connected)
    }

    /// The phone's name for a sentence that starts with it.
    pub fn phone_name(&self) -> &str {
        self.phone().map(|phone| phone.name.as_str()).filter(|name| !name.is_empty()).unwrap_or("The phone")
    }

    /// The connected phone offers this.
    pub fn has(&self, feature: Feature) -> bool {
        self.phone().is_some_and(|phone| phone.connected && phone.features.contains(&feature))
    }

    /// The look for the window being drawn. [`Ui::frame`] hands it to the window's view.
    pub fn look(&self, cx: &Cx<Ui>) -> Look {
        Look::of(&self.snap, cx.system_dark(), cx.system_reduced_transparency())
    }

    /// What the phone in view's build of CalmOS can't share at all; known while it is away too.
    pub fn unshared(&self) -> &[Unshared] {
        let Some(phone) = self.phone() else { return &[] };
        let summary = self.snap.phones.iter().find(|summary| summary.id == phone.id);
        summary.and_then(|summary| summary.unshared.as_deref()).unwrap_or_default()
    }

    /// Opens a page of the main window. `afresh` mounts it again even when it is showing. A page that can't work
    /// now (no phone paired, or its build leaves it out) opens Home.
    pub fn go(&mut self, view: View, afresh: bool) {
        let view = self.landing(view);
        if view != self.view {
            self.turn = (place(view) - place(self.view)).signum() as f32;
            self.menu = None;
            self.view = view;
            self.opened_page();
        } else if afresh {
            self.turn = 0.0;
        }
        self.visit += u32::from(afresh);
    }

    /// The first page of a run: the one asked for, else the one left last time, with what the phone said last time on
    /// it while it is asked again. Call it once, after `prefs` is loaded.
    pub fn start(&mut self, asked: Option<&str>) {
        self.ask(WindowKind::Main, |reply| Action::CachedAnswers { reply }, |ui, _, answers| ui.queries.seed(answers));
        self.view = self.landing(start_page(asked, self.prefs.get(LAST_PAGE_KEY)));
        self.opened_page();
    }

    fn landing(&self, view: View) -> View {
        let without_phone = matches!(view, View::Home | View::Time | View::Settings);
        if self.snap.phones.is_empty() && !without_phone { View::Home } else { land_on(view, self.unshared()) }
    }

    fn opened_page(&mut self) {
        self.prefs.set(LAST_PAGE_KEY, Some(self.view.as_str().to_owned()));
        if let Some(feature) = UsageFeature::parse(self.view.as_str()) {
            self.act(WindowKind::Main, Action::Track(feature));
        }
    }

    pub fn take_state(&mut self, snap: Arc<Snapshot>, tx: &mut Tx) {
        let before = std::mem::replace(&mut self.snap, snap);
        self.queries.retain(&self.snap);
        // The answer it was made from may just have gone.
        self.read_here.get_mut().take();
        self.follow_phone(&before, tx);
        if self.landing(self.view) != self.view {
            self.go(View::Home, false);
        }
        for id in self.order.clone() {
            let on_state = self.pages[&id].on_state;
            on_state(self, &before, tx);
        }
    }

    pub fn take_push(&mut self, window: WindowKind, event: &PushEvent, tx: &mut Tx) {
        self.follow_push(window, event);
        for id in self.order.clone() {
            let on_push = self.pages[&id].on_push;
            on_push(self, window, event, tx);
        }
    }

    /// For `AppSpec::poll(Ui::poll)`: runs due timers, puts the phone's font in place, and asks for what came on
    /// screen. True when something a view shows changed.
    pub fn poll(&mut self, _now: f64, tx: &mut Tx) -> bool {
        let font = crate::theme::sync_font(self, tx);
        let ran = self.run_timers(tx);
        self.settle();
        font || ran
    }

    /// Asks for the answers and images the last frame read for the first time.
    pub(crate) fn settle(&mut self) {
        self.settle_queries();
        self.settle_images();
    }
}

/// The page order a page change follows, left to right in the dock. Assistant opens from the pill at its left.
fn place(view: View) -> i32 {
    const ORDER: [View; 11] = [
        View::Chats,
        View::Home,
        View::Notifications,
        View::Messages,
        View::Calls,
        View::Photos,
        View::Files,
        View::Apps,
        View::Lists,
        View::Time,
        View::Settings,
    ];
    ORDER.iter().position(|v| *v == view).unwrap_or(0) as i32
}
