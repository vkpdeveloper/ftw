//! The notification history as the app uses it: what reaches it from the phones, the settings it
//! follows, and what windows ask of it. Nothing in it leaves this computer, usage stats included.

use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicU32, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_core::{Peer, Refused};
use calm_logic::history::HISTORY_KEEP_DAYS;
use calm_logic::textmatch::utf16_prefix;
use calm_types::Settings;
use calm_types::bridge::{HistoryItem, HistoryPage, HistoryPhone, HistoryQuery, HistoryStats};
use calm_types::protocol::Notif;
use calm_types::requests;
use tokio::sync::Notify;
use tokio::time::sleep;

use super::{HistoryOptions, NotifHistory};
use crate::{Changed, lock};

/// How often entries past the Keep for setting are dropped while CalmOS runs.
const PRUNE_EVERY: Duration = Duration::from_secs(6 * 60 * 60);
/// Windows hear that the history changed at most this often.
const TELL_EVERY: Duration = Duration::from_secs(1);
/// Letters of a search that count.
const MAX_QUERY: usize = 200;

/// Shared: a clone is the same history.
#[derive(Clone)]
pub struct HistoryHost(Arc<Inner>);

struct Inner {
    history: NotifHistory,
    on: AtomicBool,
    keep_days: AtomicU32,
    /// Phones being asked for their log now; true when one said there is more meanwhile.
    taking: Mutex<HashMap<String, bool>>,
}

impl HistoryHost {
    /// Starts reading it from `dir`, then drops what is past Keep for. `changed` runs as a task here.
    pub fn start(dir: PathBuf, settings: &Settings, changed: Changed) -> Self {
        let news = Arc::new(Notify::new());
        let heard = news.clone();
        let history = NotifHistory::open(HistoryOptions::new(dir, Arc::new(move || heard.notify_one())));
        let (on, keep_days) = (AtomicBool::new(settings.notif_history), AtomicU32::new(keep_days(settings)));
        let host = Self(Arc::new(Inner { history, on, keep_days, taking: Mutex::default() }));
        tokio::spawn(async move {
            loop {
                news.notified().await;
                changed();
                sleep(TELL_EVERY).await;
            }
        });
        let pruned = Arc::downgrade(&host.0);
        tokio::spawn(async move {
            while let Some(inner) = pruned.upgrade() {
                inner.prune(false).await;
                drop(inner);
                sleep(PRUNE_EVERY).await;
            }
        });
        host
    }

    /// The history itself.
    pub fn history(&self) -> &NotifHistory {
        &self.0.history
    }

    /// A notification from a phone, posted or listed on connect.
    pub fn record(&self, phone: &HistoryPhone, notif: Notif) {
        if self.0.on() {
            self.0.history.record(phone, notif);
        }
    }

    /// Takes what a phone kept for this computer since it was last asked: when it connects, and when it
    /// says there is more. One round at a time for each.
    pub async fn take_log(&self, phone: &HistoryPhone, peer: &Peer) {
        let more = |value| lock(&self.0.taking).insert(phone.id.clone(), value);
        if lock(&self.0.taking).get_mut(&phone.id).map(|more| *more = true).is_some() {
            return;
        }
        loop {
            more(false);
            // The connection went, or the phone has it off: asked again when it connects or says there is more.
            let failed = self.0.take_all(phone, peer).await.is_err();
            let mut taking = lock(&self.0.taking);
            if failed || taking.get(&phone.id) != Some(&true) {
                taking.remove(&phone.id);
                return;
            }
        }
    }

    /// A code the phone found in an SMS.
    pub fn code_seen(&self, code: &str) {
        self.0.history.code_seen(code);
    }

    pub fn settings_changed(&self, settings: &Settings) {
        self.0.on.store(settings.notif_history, Ordering::Relaxed);
        let days = keep_days(settings);
        let before = self.0.keep_days.swap(days, Ordering::Relaxed);
        if before != days {
            // 0 is forever. Who keeps them for less wants the older texts gone now.
            let shorter = days > 0 && (before == 0 || days < before);
            let host = self.0.clone();
            tokio::spawn(async move { host.prune(shorter).await });
        }
    }

    pub async fn search(&self, query: HistoryQuery) -> HistoryPage {
        let text = utf16_prefix(&query.text, MAX_QUERY).to_owned();
        self.0.history.search(HistoryQuery { text, ..query }).await
    }

    /// One entry with its whole text, marked for the search `text`.
    pub async fn entry(&self, id: &str, text: &str) -> Option<HistoryItem> {
        self.0.history.entry(id, utf16_prefix(text, MAX_QUERY)).await
    }

    pub async fn stats(&self) -> HistoryStats {
        self.0.history.stats().await
    }

    pub async fn clear(&self) {
        self.0.history.clear().await;
    }

    /// Drops everything from one app.
    pub async fn forget(&self, pkg: &str) {
        self.0.history.forget(pkg).await;
    }

    /// On quit: ends when what waits is on disk, holding up this thread.
    pub fn flush(&self) {
        self.0.history.flush();
    }
}

impl Inner {
    fn on(&self) -> bool {
        self.on.load(Ordering::Relaxed)
    }

    async fn prune(&self, at_once: bool) {
        self.history.prune(self.keep_days.load(Ordering::Relaxed), at_once).await;
    }

    async fn take_all(&self, phone: &HistoryPhone, peer: &Peer) -> Result<(), Refused> {
        loop {
            let ask = |log, after, off| peer.ask(requests::NotifHistory { log, after, off });
            let took = self.history.took_from(&phone.id).await;
            if !self.on() {
                ask(None, None, Some(true)).await?;
                return Ok(());
            }
            let (log, after) = took.clone().map(|took| (took.log, took.n)).unzip();
            let page = ask(log, after, None).await?;
            // Turned off while it was on its way.
            if !self.on() {
                continue;
            }
            // Nothing new. The asking itself told the phone that all before is kept here, so it can drop it.
            if took.is_some_and(|took| took.log == page.log && page.last <= took.n) {
                return Ok(());
            }
            if !self.history.take(phone, page.log, page.items, page.last).await {
                return Ok(());
            }
        }
    }
}

fn keep_days(settings: &Settings) -> u32 {
    let days = settings.notif_history_days;
    if HISTORY_KEEP_DAYS.contains(&days) { days } else { 0 }
}
