//! Phone answers, kept and shown at once while a fresh one loads (`src/renderer/lib/cache.ts`).
//!
//! A view reads one with `ui.query(&SmsThreads { limit: Some(60) })`. Reading marks it as shown in the window
//! being drawn; what came on screen and is not fresh is fetched right after the frame ([`Ui::frame`]).

use std::any::Any;
use std::cell::{Cell, RefCell};
use std::collections::{HashMap, HashSet};
use std::rc::Rc;
use std::sync::Arc;
use std::time::{Duration, Instant};

use calm_types::Snapshot;
use calm_types::action::CachedAnswer;
use calm_types::bridge::Refused;
use calm_types::requests::{Request, SmsThreads};
use calm_types::{Action, Reply, WindowKind};
use serde_json::Value;

use crate::Ui;

/// Mount and focus refreshes skip answers younger than this; pushes and actions never do.
pub const FRESH: Duration = Duration::from_secs(5);
/// Answers kept that no window shows; past it, the ones shown longest ago go first.
pub const MAX_UNSHOWN: usize = 256;

#[derive(Clone, Debug)]
pub enum Load<T> {
    Loading,
    Ready(Rc<T>),
    Failed(Refused),
}

impl<T> Load<T> {
    pub fn ready(&self) -> Option<&Rc<T>> {
        match self {
            Self::Ready(data) => Some(data),
            _ => None,
        }
    }
    pub fn failed(&self) -> Option<&Refused> {
        match self {
            Self::Failed(why) => Some(why),
            _ => None,
        }
    }
}

#[derive(Clone, PartialEq, Eq, Hash, Debug)]
struct Key {
    phone: String,
    t: &'static str,
    params: String,
}

struct Entry {
    data: Option<Rc<dyn Any>>,
    /// The phone's hash of `data`, unless it changed here since.
    hash: Option<String>,
    error: Option<Refused>,
    /// When the last answer arrived; `None` marks it out of date.
    at: Option<Instant>,
    inflight: bool,
    /// Fetch once more when the current one ends: something changed while it ran.
    again: bool,
    /// Fetch once more when the current one ends, if one of these still misses something then.
    missing: Vec<Missing>,
    /// Bumps on local writes, so an answer asked for before the write cannot undo it.
    version: u32,
    fetch: fn(&mut Ui, &Key),
    /// The window that showed it last, which asks.
    window: WindowKind,
    /// When it was last shown, or fetched ahead of that.
    used: Instant,
    /// Most pages open with it, so it is never let go.
    keep: bool,
}

impl Entry {
    fn new<R: Request>() -> Self {
        Self {
            data: None,
            hash: None,
            error: None,
            at: None,
            inflight: false,
            again: false,
            missing: Vec::new(),
            version: 0,
            fetch: run::<R>,
            window: WindowKind::Main,
            used: Instant::now(),
            keep: false,
        }
    }
    fn fresh(&self, now: Instant) -> bool {
        self.at.is_some_and(|at| now.saturating_duration_since(at) < FRESH)
    }
}

type Want = (Key, fn() -> Entry, WindowKind);
type Missing = Box<dyn Fn(&Ui) -> bool>;

/// One request's params, its answer so far, and whether a view shows it.
pub type Standing<R> = (R, Option<Rc<<R as Request>::Answer>>, bool);

type SeedKey = (String, String, String);

/// The host's saved answer, let go once it is read.
struct Seed {
    kept: Option<Arc<CachedAnswer>>,
    read: Option<Rc<dyn Any>>,
}

/// What one window shows: read by its last frame, and by the one before it.
#[derive(Default)]
struct Shown {
    now: HashSet<Key>,
    before: HashSet<Key>,
}

pub struct Queries {
    entries: HashMap<Key, Entry>,
    /// Answers from an earlier run, read when first shown, until this run has its own.
    seeds: RefCell<HashMap<SeedKey, Seed>>,
    window: Cell<WindowKind>,
    shown: RefCell<HashMap<WindowKind, Shown>>,
    /// How far a test has let time go by.
    #[cfg(feature = "testing")]
    pub(crate) ahead: Duration,
    /// Came on screen and not asked for yet.
    wants: RefCell<Vec<Want>>,
}

impl Default for Queries {
    fn default() -> Self {
        Self {
            entries: HashMap::new(),
            seeds: RefCell::default(),
            window: Cell::new(WindowKind::Main),
            shown: RefCell::default(),
            #[cfg(feature = "testing")]
            ahead: Duration::ZERO,
            wants: RefCell::default(),
        }
    }
}

pub(crate) fn params_of<R: Request>(params: &R) -> Value {
    serde_json::to_value(params).expect("request params are plain data")
}

pub(crate) fn parse<R: Request>(data: Value) -> Result<R::Answer, Refused> {
    serde_json::from_value(data).map_err(|_| Refused { code: "failed".into(), msg: "The phone did not respond".into() })
}

fn key<R: Request>(phone: &str, params: &R) -> Key {
    Key { phone: phone.into(), t: R::T, params: params_of(params).to_string() }
}

impl Key {
    fn seed(&self) -> SeedKey {
        (self.phone.clone(), self.t.to_owned(), self.params.clone())
    }
}

impl Queries {
    #[cfg(not(feature = "testing"))]
    fn now(&self) -> Instant {
        Instant::now()
    }
    #[cfg(feature = "testing")]
    fn now(&self) -> Instant {
        Instant::now() + self.ahead
    }

    /// A window's view starts: what it reads from here on is what it shows.
    pub(crate) fn begin(&self, window: WindowKind) {
        self.window.set(window);
        let mut shown = self.shown.borrow_mut();
        let shown = shown.entry(window).or_default();
        shown.before = std::mem::take(&mut shown.now);
    }

    pub(crate) fn has_wants(&self) -> bool {
        !self.wants.borrow().is_empty()
    }

    fn mark(&self, key: Key, entry: fn() -> Entry) {
        let mut shown = self.shown.borrow_mut();
        let shown = shown.entry(self.window.get()).or_default();
        if shown.now.insert(key.clone()) && !shown.before.contains(&key) {
            self.wants.borrow_mut().push((key, entry, self.window.get()));
        }
    }

    fn shows(&self, key: &Key) -> bool {
        self.shown.borrow().values().any(|shown| shown.now.contains(key))
    }

    /// The window is gone: its answers are not kept fresh for it any more.
    pub fn window_closed(&mut self, window: WindowKind) {
        self.shown.borrow_mut().remove(&window);
    }

    fn load<R: Request>(&self, key: &Key) -> Load<R::Answer> {
        if let Some(entry) = self.entries.get(key) {
            if let Some(why) = &entry.error {
                return Load::Failed(why.clone());
            }
            if let Some(data) = entry.data.clone().and_then(|data| data.downcast().ok()) {
                return Load::Ready(data);
            }
        }
        let mut seeds = self.seeds.borrow_mut();
        let Some(seed) = seeds.get_mut(&key.seed()) else { return Load::Loading };
        if let Some(kept) = seed.kept.take() {
            seed.read = serde_json::from_str::<R::Answer>(kept.data.get()).ok().map(|data| Rc::new(data) as Rc<dyn Any>);
        }
        match seed.read.clone().and_then(|data| data.downcast().ok()) {
            Some(data) => Load::Ready(data),
            None => Load::Loading,
        }
    }

    /// Answers kept from an earlier run: shown right away, and out of date so the phone is asked again.
    pub fn seed(&mut self, answers: Vec<Arc<CachedAnswer>>) {
        let seeds = self.seeds.get_mut();
        for answer in answers {
            let key = (answer.phone_id.clone(), answer.t.clone(), answer.params.to_string());
            seeds.insert(key, Seed { kept: Some(answer), read: None });
        }
        for (key, _) in self.entries.iter().filter(|(_, entry)| entry.data.is_some()) {
            seeds.remove(&key.seed());
        }
    }

    /// Lets go of what was shown longest ago, past [`MAX_UNSHOWN`]. Called whenever something new is shown or
    /// fetched ahead, so what shows now is marked before anything can come after it.
    fn trim(&mut self) {
        let now = Instant::now();
        let windows = self.shown.get_mut();
        let mut idle = Vec::new();
        for (key, entry) in &mut self.entries {
            if windows.values().any(|shown| shown.now.contains(key) || shown.before.contains(key)) {
                entry.used = now;
            } else if !entry.inflight && !entry.keep {
                idle.push((entry.used, key.clone()));
            }
        }
        idle.sort_unstable_by_key(|(used, _)| *used);
        let over = idle.len().saturating_sub(MAX_UNSHOWN);
        for (_, key) in idle.drain(..over) {
            self.entries.remove(&key);
        }
    }

    /// Drops everything from phones no longer paired.
    pub(crate) fn retain(&mut self, snap: &Snapshot) {
        let paired = |id: &str| snap.phones.iter().any(|phone| phone.id == id);
        self.entries.retain(|key, _| paired(&key.phone));
        self.seeds.get_mut().retain(|(phone, ..), _| paired(phone));
    }
}

/// Messages asks once more to mark a thread read with each new list, so after a refusal the list must come whole.
fn needs_whole(ui: &Ui, key: &Key) -> bool {
    key.t == SmsThreads::T && ui.reads.refused(&key.phone)
}

fn run<R: Request>(ui: &mut Ui, key: &Key) {
    let Ok(mut params) = serde_json::from_str::<Value>(&key.params) else { return };
    let whole = needs_whole(ui, key);
    let entry = ui.queries.entries.entry(key.clone()).or_insert_with(Entry::new::<R>);
    if entry.inflight {
        entry.again = true;
        return;
    }
    entry.inflight = true;
    let have = entry.hash.clone().filter(|_| !whole);
    if let Some(have) = &have {
        params["have"] = have.clone().into();
    }
    let failed = entry.error.is_some();
    // A retry after an error shows the last good data while it runs.
    if entry.data.is_some() {
        entry.error = None;
    }
    let (version, window) = (entry.version, entry.window);
    let key = key.clone();
    let later = ui.later();
    let reply = Reply::new(move |outcome: Result<Value, Refused>| {
        let answer = outcome.and_then(|data| {
            if have.is_some() && data["same"] == true {
                return Ok(None);
            }
            let hash = data["hash"].as_str().map(str::to_owned);
            parse::<R>(data).map(|data| Some((data, hash)))
        });
        later(Box::new(move |ui, tx| {
            let (now, whole) = (ui.queries.now(), needs_whole(ui, &key));
            let Some(entry) = ui.queries.entries.get_mut(&key) else { return };
            entry.inflight = false;
            let mut again = std::mem::take(&mut entry.again);
            let missing = std::mem::take(&mut entry.missing);
            if entry.version != version {
                again = true;
            } else {
                entry.at = Some(now);
                match answer {
                    Ok(Some((data, hash))) => {
                        entry.data = Some(Rc::new(data));
                        entry.hash = hash;
                        entry.error = None;
                        ui.queries.seeds.get_mut().remove(&key.seed());
                    }
                    // A read was refused meanwhile, or the phone was unpaired and paired again and `data` is gone.
                    Ok(None) if entry.hash != have || whole => again = true,
                    // `data` is drawn again in place of the error.
                    Ok(None) if failed => {}
                    Ok(None) => tx.live_only(),
                    Err(why) => entry.error = Some(why),
                }
            }
            if again || missing.iter().any(|missing| missing(ui)) {
                run::<R>(ui, &key);
            }
            if key.t == SmsThreads::T {
                ui.prune_reads(&key.phone);
            }
        }));
    });
    ui.act(window, Action::Request { t: R::T, params, tag: None, reply });
}

impl Ui {
    /// The current phone's answer to `params`, for a view: the last one at once, a fresh one when it comes.
    /// Call it outside `memo`, so a page that is showing always counts as showing.
    pub fn query<R: Request>(&self, params: &R) -> Load<R::Answer> {
        let Some(phone) = self.phone() else { return Load::Loading };
        let key = key(&phone.id, params);
        let load = self.queries.load::<R>(&key);
        self.queries.mark(key, Entry::new::<R>);
        load
    }

    /// Fetches what came on screen since the last frame and is not fresh.
    pub(crate) fn settle_queries(&mut self) {
        let wants = std::mem::take(&mut *self.queries.wants.borrow_mut());
        if wants.is_empty() {
            return;
        }
        for (key, entry, window) in wants {
            self.queries.entries.entry(key.clone()).or_insert_with(entry).window = window;
            self.revalidate(&key, false);
        }
        self.queries.trim();
    }

    fn revalidate(&mut self, key: &Key, force: bool) {
        let connected = self.phone().is_some_and(|phone| phone.connected && phone.id == key.phone);
        let Some(entry) = self.queries.entries.get(key).filter(|_| connected) else { return };
        if force || !(entry.inflight || entry.fresh(self.queries.now())) {
            (entry.fetch)(self, key);
        }
    }

    /// Fetches again even if the answer is fresh, for Try again and after a change.
    pub fn reload<R: Request>(&mut self, params: &R) {
        let Some(phone) = self.phone().filter(|phone| phone.connected).map(|phone| phone.id.clone()) else { return };
        run::<R>(self, &key(&phone, params));
    }

    /// [`Ui::reload`] while `missing` something the phone has soon. With a fetch on its way that is looked at when it
    /// ends, as it may bring it.
    pub fn reload_while<R: Request>(&mut self, params: &R, missing: impl Fn(&Ui) -> bool + 'static) {
        let Some(phone) = self.phone().filter(|phone| phone.connected).map(|phone| phone.id.clone()) else { return };
        let key = key(&phone, params);
        if let Some(entry) = self.queries.entries.get_mut(&key).filter(|entry| entry.inflight) {
            entry.missing.push(Box::new(missing));
        } else if missing(self) {
            run::<R>(self, &key);
        }
    }

    /// Fetched before a view asks, unless it is fresh.
    pub fn warm<R: Request>(&mut self, params: &R) {
        let Some(phone) = self.phone().map(|phone| phone.id.clone()) else { return };
        let key = key(&phone, params);
        self.queries.entries.entry(key.clone()).or_insert_with(Entry::new::<R>).used = Instant::now();
        self.revalidate(&key, false);
        self.queries.trim();
    }

    /// [`Ui::warm`] for a list most pages open with: it stays for as long as the phone is paired.
    pub(crate) fn warm_and_keep<R: Request>(&mut self, params: &R) {
        let Some(phone) = self.phone().map(|phone| phone.id.clone()) else { return };
        self.queries.entries.entry(key(&phone, params)).or_insert_with(Entry::new::<R>).keep = true;
        self.warm(params);
    }

    /// Refreshes what is on screen; `types` limits it to those requests, and out of sight ones become out of date.
    pub fn refresh_shown(&mut self, types: Option<&[&str]>, force: bool) {
        let Some(phone) = self.phone().filter(|phone| phone.connected).map(|phone| phone.id.clone()) else { return };
        let keys: Vec<Key> = self
            .queries
            .entries
            .keys()
            .filter(|key| key.phone == phone && types.is_none_or(|types| types.contains(&key.t)))
            .cloned()
            .collect();
        for key in keys {
            if force && let Some(entry) = self.queries.entries.get_mut(&key) {
                entry.at = None;
            }
            if self.queries.shows(&key) {
                self.revalidate(&key, force);
            }
        }
    }

    /// Puts data in place right away, for a change this computer just made.
    pub fn write_query<R: Request>(&mut self, params: &R, update: impl FnOnce(Option<&R::Answer>) -> R::Answer) {
        let Some(phone) = self.phone().map(|phone| phone.id.clone()) else { return };
        let key = key(&phone, params);
        let before = self.queries.load::<R>(&key);
        let next = update(before.ready().map(|data| &**data));
        let now = self.queries.now();
        self.queries.seeds.get_mut().remove(&key.seed());
        let entry = self.queries.entries.entry(key).or_insert_with(Entry::new::<R>);
        entry.version += 1;
        entry.at = Some(now);
        entry.data = Some(Rc::new(next));
        entry.hash = None;
        entry.error = None;
    }

    /// This phone's answers to one request as they stand, with their params and whether a view shows each.
    pub fn answers<R: Request + serde::de::DeserializeOwned>(&self) -> Vec<Standing<R>> {
        let Some(phone) = self.phone() else { return Vec::new() };
        self.queries
            .entries
            .keys()
            .filter(|key| key.phone == phone.id && key.t == R::T)
            .filter_map(|key| {
                let params = serde_json::from_str(&key.params).ok()?;
                Some((params, self.queries.load::<R>(key).ready().cloned(), self.queries.shows(key)))
            })
            .collect()
    }
}
