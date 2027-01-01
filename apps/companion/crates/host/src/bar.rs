//! What Search or ask knows: its data, kept lists, exchange rates and row keys.

use std::sync::Arc;
use std::time::Duration;

use calm_core::peer::RequestOptions;
use calm_link::Store;
use calm_logic_bar::mirror::{BarMirror, Live};
use calm_logic_bar::rates::{self, RatesKeeper};
use calm_logic_bar::timing::BarTimes;
use calm_logic_host::hotkeys::BarShortcut;
use calm_types::bar::{BarData, BarPhone, Rates};
use calm_types::protocol::{Feature, SyncItem, SyncKind};
use calm_types::{PushEvent, WindowKind};
use serde_json::{Value, json};

use crate::adapters::body;
use crate::engine::{About, Engine, Here, lock, now};
use crate::phones::Paired;

pub(crate) const FILE: &str = "bar.json";
/// A list that changes often is asked again this long after the first of a burst.
const REFRESH_WAIT: Duration = Duration::from_millis(1500);

pub(crate) struct BarState {
    pub mirror: BarMirror,
    rates: RatesKeeper,
    pub times: BarTimes,
    glance_asking: bool,
}

impl BarState {
    pub fn new(about: &About, store: &Store, contacts_on: bool) -> Self {
        let read = |name: &str| store.read::<Value>(name).unwrap_or_default();
        let here = calm_logic_bar::Here::system(&about.locale);
        Self {
            mirror: BarMirror::new(about.os, here, &read(FILE), contacts_on, now()),
            rates: RatesKeeper::new(&read(rates::FILE)),
            times: BarTimes::default(),
            glance_asking: false,
        }
    }
}

/// What the bar asks the two long lists with, the same as their pages do.
pub(crate) fn list_params(t: &str) -> Value {
    json!({ "limit": if t == "calllog.list" { 200 } else { 60 } })
}

impl Engine {
    /// Something the bar shows may have changed: it gets new data a moment later, or as it opens.
    pub fn bar_changed(&self) {
        lock(&self.bar).mirror.changed(now());
        self.timers.bar.notify_one();
    }

    /// Changes what the bar keeps, and sees that it is saved and shown.
    pub fn edit_bar<R>(&self, edit: impl FnOnce(&mut BarMirror) -> R) -> R {
        let done = edit(&mut lock(&self.bar).mirror);
        self.timers.bar.notify_one();
        done
    }

    /// Runs with the focused phone as the bar sees it.
    fn with_live<R>(&self, run: impl FnOnce(&mut BarMirror, Option<Live<'_>>, Option<&Rates>) -> R) -> R {
        let focused = self.focused().map(|phone| {
            let (summary, live) = (phone.summary(), phone.live());
            let phone = BarPhone {
                relayed: phone.link.route().relayed,
                features: live.features.clone(),
                id: summary.id,
                name: summary.name,
                connected: summary.connected,
                path: summary.path,
                last_seen: summary.last_seen,
                next_try: summary.next_try,
            };
            let lists = [SyncKind::Tasks, SyncKind::Notes, SyncKind::Habits].map(|kind| self.synced(&phone.id, kind));
            (phone, live, lists)
        });
        let mut state = lock(&self.bar);
        let BarState { mirror, rates, .. } = &mut *state;
        let items = |list: &Option<Arc<calm_types::bridge::SyncedList>>| -> Vec<SyncItem> {
            list.as_ref().map(|list| list.items.clone()).unwrap_or_default()
        };
        let Some((phone, live, lists)) = &focused else { return run(mirror, None, rates.rates()) };
        let [tasks, notes, habits] = [items(&lists[0]), items(&lists[1]), items(&lists[2])];
        let live = Live {
            phone,
            device: live.device.as_ref(),
            deep: live.deep.as_ref(),
            media: live.media.as_ref(),
            profile: live.profile.as_ref(),
            otp: live.otp.as_ref(),
            call: live.call.as_ref(),
            notifications: &live.notifications,
            tasks: &tasks,
            notes: &notes,
            habits: &habits,
        };
        run(mirror, Some(live), rates.rates())
    }

    pub fn bar_data(&self) -> BarData {
        self.with_live(|mirror, live, rates| mirror.data(live, rates, now()))
    }

    /// The bar's data now, as when its window has just opened.
    pub fn send_bar_data(&self) {
        let data = self.with_live(|mirror, live, rates| mirror.send_now(live, rates, now()));
        self.push(WindowKind::Bar, PushEvent::BarData(data));
    }

    /// What changed while the bar was hidden, for just before it shows.
    pub fn catch_up_bar(&self) {
        if let Some(data) = self.with_live(|mirror, live, rates| mirror.catch_up(live, rates, now())) {
            self.push(WindowKind::Bar, PushEvent::BarData(data));
        }
    }

    /// Remembers what the phone's hello listed, for while it is away.
    pub fn keep_features(&self, phone: &Arc<Paired>, features: &[Feature]) {
        if self.still_here(phone) {
            self.edit_bar(|bar| bar.features_came(&phone.id, features));
        }
    }

    /// Keeps the bar's data and `bar.json` up to date.
    pub fn keep_bar(self: &Here) {
        self.keep(
            |timers| &timers.bar,
            |engine| {
                let shown = engine.window(WindowKind::Bar).visible;
                let (wake, due) = {
                    let state = lock(&engine.bar);
                    let wake = state.mirror.wake_at(shown);
                    (wake, wake.is_some_and(|at| at <= now()))
                };
                if due && let Some(data) = engine.with_live(|mirror, live, rates| mirror.due(live, rates, now())) {
                    engine.push(WindowKind::Bar, PushEvent::BarData(data));
                }
                let save = lock(&engine.bar).mirror.take_save();
                if save {
                    engine.parts().bar_file.later();
                }
                if due { lock(&engine.bar).mirror.wake_at(shown) } else { wake }
            },
        );
    }

    /// The keys given to rows, as the shortcut settings list them.
    pub fn bar_shortcuts(&self) -> Vec<BarShortcut> {
        let of = |key: &calm_logic_bar::keys::BarKey| BarShortcut {
            id: key.id.clone(),
            title: key.title.clone(),
            accelerator: key.accelerator.clone(),
        };
        lock(&self.bar).mirror.keys().iter().map(of).collect()
    }

    // ---- answers

    /// Keeps a phone's answer for the next start, and gives the bar what it searches.
    pub fn keep_answer(&self, phone_id: &str, t: &str, params: &Value, answer: &Value) {
        {
            // Unpaired while it was asked. Held on to until the answer is kept, so `remove_phone` drops it with the rest.
            let phones = lock(&self.phones);
            if !phones.list.iter().any(|phone| phone.id == phone_id) {
                return;
            }
            if let Value::Object(fields) = answer {
                self.parts().disk.keep_answer(phone_id, t, params, fields);
            }
        }
        let at = now();
        self.edit_bar(|bar| bar.answer(phone_id, t, params, answer, at, at));
    }

    /// Whether this is still a phone paired here, and the same pairing.
    fn still_here(&self, phone: &Arc<Paired>) -> bool {
        self.phone(&phone.id).is_some_and(|now| Arc::ptr_eq(&now, phone))
    }

    /// Asks for a list and keeps it; the next connect asks again after a failure.
    pub async fn keep_list(self: Here, phone: Arc<Paired>, peer: calm_core::peer::Peer, t: &'static str, params: Value) {
        if let Ok(answer) = self.ask_phone(&peer, t, params.clone()).await
            && self.still_here(&phone)
        {
            self.keep_answer(&phone.id, t, &params, &body(answer));
        }
    }

    /// The calls or texts the bar lists changed on the phone. A burst of changes asks once.
    pub fn refresh_bar_list(self: &Here, phone: &Arc<Paired>, t: &'static str) {
        let feature = if t == "calllog.list" { Feature::Calllog } else { Feature::Sms };
        if !phone.has(feature) {
            return;
        }
        {
            let mut watch = lock(&phone.watch);
            if watch.refreshing.contains(&t) {
                return;
            }
            watch.refreshing.push(t);
        }
        let phone = phone.clone();
        self.after(REFRESH_WAIT, move |engine| {
            lock(&phone.watch).refreshing.retain(|asked| *asked != t);
            if let Some(peer) = phone.peer().filter(|_| engine.still_here(&phone)) {
                engine.spawn(engine.clone().keep_list(phone, peer, t, list_params(t)));
            }
        });
    }

    pub fn refresh_apps(self: &Here, phone: &Arc<Paired>) {
        if let Some(peer) = phone.peer().filter(|_| phone.has(Feature::Apps)) {
            self.spawn(self.clone().keep_list(phone.clone(), peer, "apps.list", json!({})));
        }
    }

    /// Reads the phone's contacts for the bar. A change that comes meanwhile reads them once more after.
    pub fn refresh_contacts(self: &Here, phone: &Arc<Paired>) {
        if phone.peer().is_none() || !self.settings().bar_contacts || !phone.has(Feature::Contacts) {
            return;
        }
        {
            let mut watch = lock(&phone.watch);
            if let Some(again) = &mut watch.contacts {
                *again = true;
                return;
            }
            watch.contacts = Some(false);
        }
        let (engine, phone) = (self.clone(), phone.clone());
        self.spawn(async move {
            loop {
                engine.read_contacts(&phone).await;
                let mut watch = lock(&phone.watch);
                if watch.contacts != Some(true) || !engine.settings().bar_contacts || phone.peer().is_none() {
                    watch.contacts = None;
                    return;
                }
                watch.contacts = Some(false);
            }
        });
    }

    async fn read_contacts(&self, phone: &Arc<Paired>) {
        let Some(peer) = phone.peer() else { return };
        let params = lock(&self.bar).mirror.contacts_rev(&phone.id).map_or_else(|| json!({}), |rev| json!({ "rev": rev }));
        let answer = peer.request("contacts.list", params, RequestOptions::timeout(Duration::from_secs(30))).await;
        // Turned off, or the phone gone or unpaired, while it was asked.
        if let Ok(answer) = answer
            && self.settings().bar_contacts
            && phone.is_on(&peer)
            && self.still_here(phone)
        {
            self.keep_answer(&phone.id, "contacts.list", &json!({}), &body(answer));
        }
    }

    /// The next alarm and the steps, asked as the bar opens.
    pub fn refresh_glance(self: &Here) {
        let Some((phone, peer)) = self.focused_peer() else { return };
        {
            let mut state = lock(&self.bar);
            if state.glance_asking || !phone.has(Feature::Glance) || !state.mirror.glance_due(&phone.id, now()) {
                return;
            }
            state.glance_asking = true;
        }
        let engine = self.clone();
        self.spawn(async move {
            let answer = peer.request("device.glance", (), RequestOptions::timeout(Duration::from_secs(10))).await;
            lock(&engine.bar).glance_asking = false;
            if let Ok(answer) = answer {
                let at = now();
                engine.edit_bar(|bar| bar.answer(&phone.id, "device.glance", &json!({}), &body(answer), at, at));
            }
        });
    }

    // ---- exchange rates

    /// The European Central Bank's rates, asked at most once a day and used offline from then on. Nothing typed
    /// into the bar is ever sent.
    pub async fn watch_rates(self: Here) {
        tokio::time::sleep(rates::FIRST_CHECK).await;
        loop {
            let due = lock(&self.bar).rates.start(now());
            if due {
                let page = tokio::task::spawn_blocking(fetch_rates).await.ok().flatten();
                let fresh = lock(&self.bar).rates.land(page.as_deref(), now()).cloned();
                if let Some(fresh) = fresh {
                    self.write(rates::FILE, &fresh);
                    self.bar_changed();
                }
            }
            tokio::time::sleep(rates::CHECK).await;
        }
    }
}

fn fetch_rates() -> Option<String> {
    let agent: ureq::Agent = ureq::Agent::config_builder().timeout_global(Some(rates::TIMEOUT)).build().into();
    agent.get(rates::SOURCE).header("cache-control", "no-store").call().ok()?.body_mut().read_to_string().ok()
}
