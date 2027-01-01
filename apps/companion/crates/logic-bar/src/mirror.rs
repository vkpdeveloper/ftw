//! What the bar knows of the phone: one [`BarData`] built from what this computer already gets from
//! the phone (its live state, the lists the host keeps, the synced lists) and the bar's own memory.
//!
//! A state machine with no timers of its own. The host tells it what came and that something
//! changed; [`BarMirror::wake_at`] says when to ask [`BarMirror::due`] for data to send, once for a
//! burst of changes, so the bar rebuilds its index off the keystroke path. What changes while the bar
//! is hidden waits for [`BarMirror::catch_up`], as it opens. After any call, [`BarMirror::take_save`]
//! says whether `bar.json` has to be written.

use std::collections::{BTreeMap, HashMap, HashSet};
use std::sync::Arc;

use calm_types::Millis;
use calm_types::bar::*;
use calm_types::bridge::OsName;
use calm_types::protocol::*;
use serde::de::DeserializeOwned;
use serde::{Deserialize, Serialize};
use serde_json::Value;

use crate::bar::{CODE_FRESH_MS, RING_SHOWN_MS, empty_bar_data};
use crate::here::Here;
use crate::keys::{BarKey, clean_bar_keys};
use crate::memory::{change_memory, clean_memory, prune};
use crate::textmatch::clip;
use crate::words::number_key;

/// The bar gets new data this long after the first of a burst of changes.
const SEND_DELAY_MS: i64 = 250;
/// device.glance is asked again when the bar opens after this.
const GLANCE_FRESH_MS: i64 = 60_000;
/// The torch's state from the last system.run is trusted this long.
const TORCH_KNOWN_MS: i64 = 15 * 60_000;

// The bar's lists are capped, so the index stays small whatever the phone holds.
const MAX_APPS: usize = 600;
const MAX_CHATS: usize = 300;
const MAX_NOTES: usize = 800;
const MAX_TASKS: usize = 800;
const MAX_HABITS: usize = 100;
const MAX_CONTACTS: usize = 5000;
const MAX_CALLS: usize = 60;
const MAX_THREADS: usize = 300;

/// The phone the bar acts on, as it is now.
#[derive(Clone, Copy, Debug)]
pub struct Live<'a> {
    pub phone: &'a BarPhone,
    pub device: Option<&'a DeviceStatus>,
    pub deep: Option<&'a DeepState>,
    pub media: Option<&'a MediaState>,
    pub profile: Option<&'a ProfileState>,
    pub otp: Option<&'a Otp>,
    pub call: Option<&'a CallState>,
    /// The notifications in its shade.
    pub notifications: &'a [Arc<Notif>],
    pub tasks: &'a [SyncItem],
    pub notes: &'a [SyncItem],
    pub habits: &'a [SyncItem],
}

/// `bar.json`: the bar's memory, the keys given to rows and, per phone, what it listed last.
#[derive(Clone, Debug, Default, PartialEq, Serialize)]
pub struct BarFile {
    pub memory: PaletteMemory,
    pub features: BTreeMap<String, Vec<Feature>>,
    pub keys: Vec<BarKey>,
}

impl BarFile {
    /// Only the shapes it may have. A feature this version doesn't know is left out.
    pub fn read(raw: &Value) -> Self {
        let known = |list: &Value| Some(list.as_array()?.iter().filter_map(|f| Feature::parse(f.as_str()?)).collect());
        let features = raw["features"].as_object().into_iter().flatten();
        Self {
            memory: clean_memory(&raw["memory"]),
            features: features.filter_map(|(id, list)| Some((id.clone(), known(list)?))).collect(),
            keys: clean_bar_keys(&raw["keys"]),
        }
    }
}

/// Answers per phone that the bar searches.
#[derive(Debug, Default)]
struct Kept {
    apps: Vec<PhoneApp>,
    chats: Vec<ChatSummary>,
    last_photo: Option<BarPhoto>,
    screen_time: Option<BarScreenTime>,
    contacts: Vec<BarContact>,
    /// The revision of `contacts`; None while none are kept.
    contacts_rev: Option<String>,
    calls: Vec<BarCall>,
    threads: Vec<BarThread>,
}

/// What is known of a phone in memory only.
#[derive(Debug, Default)]
struct Seen {
    device_at: Millis,
    media_at: Millis,
    glance: Option<BarGlance>,
    torch: Option<(bool, Millis)>,
}

#[derive(Debug)]
pub struct BarMirror {
    os: OsName,
    here: Here,
    file: BarFile,
    unsaved: bool,
    /// Search contacts from the bar is on; while off, no contacts are kept.
    contacts_on: bool,
    kept: HashMap<String, Kept>,
    seen: HashMap<String, Seen>,
    ringing_since: Option<Millis>,
    send_at: Option<Millis>,
    /// The bar holds something it has to let go of, so the next data goes to it while it is hidden too.
    at_once: bool,
    sent: Option<Arc<BarData>>,
}

impl BarMirror {
    /// `saved` is what `bar.json` holds, `Value::Null` when there is none.
    pub fn new(os: OsName, here: Here, saved: &Value, contacts_on: bool, now: Millis) -> Self {
        let file = BarFile::read(saved);
        Self {
            os,
            here,
            file: BarFile { memory: prune(file.memory, now), ..file },
            unsaved: false,
            contacts_on,
            kept: HashMap::new(),
            seen: HashMap::new(),
            ringing_since: None,
            send_at: None,
            at_once: false,
            sent: None,
        }
    }

    /// What `bar.json` should hold.
    pub fn file(&self) -> &BarFile {
        &self.file
    }

    /// Whether `bar.json` has to be written, asked once per change.
    pub fn take_save(&mut self) -> bool {
        std::mem::take(&mut self.unsaved)
    }

    /// Something the bar shows changed: it gets new data a moment later, once for a burst of changes.
    pub fn changed(&mut self, now: Millis) {
        self.send_at.get_or_insert(now + SEND_DELAY_MS);
    }

    /// Something the bar holds is gone: it lets go of it at once, also while it is hidden.
    fn gone(&mut self, now: Millis) {
        self.send_at = Some(now);
        self.at_once = true;
    }

    /// The windows have a new state, with this phone in it. The bar holds nothing of another one.
    pub fn state_came(&mut self, phone_id: Option<&str>, now: Millis) {
        let held = self.sent.as_ref().and_then(|data| data.phone.as_ref());
        if held.is_some_and(|phone| Some(phone.id.as_str()) != phone_id) {
            self.gone(now);
        } else {
            self.changed(now);
        }
    }

    /// When to call [`BarMirror::due`] next. While the bar is not `shown`, a change waits until it opens.
    pub fn wake_at(&self, shown: bool) -> Option<Millis> {
        if !shown && !self.at_once {
            return None;
        }
        let ring_ends = self.ringing_since.map(|at| at + RING_SHOWN_MS);
        self.send_at.into_iter().chain(ring_ends).min()
    }

    /// The data to send the bar, if it is time and it is not what the bar has already: most state
    /// changes (a transfer's progress) are not the bar's.
    pub fn due(&mut self, live: Option<Live<'_>>, rates: Option<&Rates>, now: Millis) -> Option<Arc<BarData>> {
        // The row goes back to Ring my phone by itself after a while.
        if self.ringing_since.is_some_and(|at| now >= at + RING_SHOWN_MS) {
            self.ringing_since = None;
            self.send_at = Some(now);
        }
        if self.send_at.is_none_or(|at| now < at) {
            return None;
        }
        self.catch_up(live, rates, now)
    }

    /// The data to send as the hidden bar opens, if something changed since it last got any.
    pub fn catch_up(&mut self, live: Option<Live<'_>>, rates: Option<&Rates>, now: Millis) -> Option<Arc<BarData>> {
        self.send_at.take()?;
        self.at_once = false;
        let data = self.data(live, rates, now);
        if self.sent.as_deref() == Some(&data) {
            return None;
        }
        Some(self.keep_sent(data))
    }

    /// The data to send now, as when the bar window has just loaded.
    pub fn send_now(&mut self, live: Option<Live<'_>>, rates: Option<&Rates>, now: Millis) -> Arc<BarData> {
        self.send_at = None;
        self.at_once = false;
        let data = self.data(live, rates, now);
        self.keep_sent(data)
    }

    fn keep_sent(&mut self, data: BarData) -> Arc<BarData> {
        let data = Arc::new(data);
        self.sent = Some(Arc::clone(&data));
        data
    }

    /// The phone sent its device status, the same as before or not: "as of" counts from here. The
    /// status itself comes with [`Live`].
    pub fn device_came(&mut self, phone_id: &str, now: Millis) {
        self.seen(phone_id).device_at = now;
        self.changed(now);
    }

    /// The phone sent what it plays.
    pub fn media_came(&mut self, phone_id: &str, now: Millis) {
        self.seen(phone_id).media_at = now;
        self.changed(now);
    }

    /// The phone's hello listed these: they count for it while it is away.
    pub fn features_came(&mut self, phone_id: &str, features: &[Feature]) {
        if !features.is_empty() && self.file.features.get(phone_id).is_none_or(|last| last != features) {
            self.file.features.insert(phone_id.to_owned(), features.to_vec());
            self.unsaved = true;
        }
    }

    fn seen(&mut self, phone_id: &str) -> &mut Seen {
        self.seen.entry(phone_id.to_owned()).or_default()
    }

    /// A phone's answer to the request `t`, from any window, the host's own asks, or the answers kept
    /// on disk from earlier runs (so the bar searches apps and chats before the phone is back). The
    /// lists the bar searches are taken from it; anything else is let by. `at` is when it came.
    pub fn answer(&mut self, phone_id: &str, t: &str, params: &Value, answer: &Value, at: Millis, now: Millis) {
        // Only a list from the newest one on says what is recent.
        let from_newest = params["before"].is_null() && params["after"].is_null();
        let kept = self.kept.entry(phone_id.to_owned()).or_default();
        match t {
            "apps.list" => {
                let Some(mut apps) = list::<PhoneApp>(&answer["apps"]) else { return };
                apps.truncate(MAX_APPS);
                kept.apps = apps;
            }
            "chats.list" => {
                let Some(mut chats) = list::<ChatSummary>(&answer["chats"]) else { return };
                chats.sort_by_key(|c| std::cmp::Reverse(c.updated));
                chats.truncate(MAX_CHATS);
                kept.chats = chats;
            }
            "photos.recent" if from_newest => {
                let photos = answer["photos"].as_array().into_iter().flatten();
                let photo = photos.filter(|p| p["kind"] != "video").find_map(|p| BarPhoto::deserialize(p).ok());
                let Some(photo) = photo else { return };
                kept.last_photo = Some(photo);
            }
            "screentime.days" => {
                let Some(days) = list::<ScreenTimeDay>(&answer["days"]) else { return };
                if let Some(today) = today_screen_time(days, &self.here, now, at) {
                    kept.screen_time = Some(today);
                }
            }
            "contacts.list" => {
                // "unchanged" says the list kept here is still current.
                let (Some(rev), Some(contacts)) = (answer["rev"].as_str(), list(&answer["contacts"])) else { return };
                if !self.contacts_on || answer["unchanged"] == true {
                    return;
                }
                kept.contacts = clean_contacts(contacts);
                kept.contacts_rev = Some(rev.to_owned());
            }
            "calllog.list" if from_newest => {
                let Some(calls) = list(&answer["calls"]) else { return };
                kept.calls = clean_calls(calls);
            }
            "sms.threads" => {
                let Some(threads) = answer["threads"].as_array() else { return };
                kept.threads = clean_threads(threads);
            }
            "system.run" => {
                let Some(on) = answer["torch"].as_bool() else { return };
                self.seen(phone_id).torch = Some((on, at));
            }
            "device.glance" => {
                let next_alarm = answer["nextAlarm"].as_f64().filter(|at| *at > 0.0).map(|at| at as Millis);
                let steps = answer["steps"].as_f64().filter(|steps| *steps >= 0.0).map(|steps| steps.round() as i64);
                self.seen(phone_id).glance = Some(BarGlance { next_alarm, steps, at });
            }
            _ => return,
        }
        self.changed(now);
    }

    /// The revision of the contacts kept for the phone, to send with contacts.list; None while nothing is kept.
    pub fn contacts_rev(&self, phone_id: &str) -> Option<&str> {
        self.kept.get(phone_id)?.contacts_rev.as_deref()
    }

    /// Whether contacts.changed's `rev` means contacts.list should be asked again.
    pub fn contacts_stale(&self, phone_id: &str, rev: Option<&str>) -> bool {
        self.contacts_on && (rev.is_none() || rev != self.contacts_rev(phone_id))
    }

    /// Search contacts from the bar was turned on or off; off, every phone's contacts go.
    pub fn set_contacts_on(&mut self, on: bool, now: Millis) {
        self.contacts_on = on;
        if !on {
            for kept in self.kept.values_mut() {
                kept.contacts.clear();
                kept.contacts_rev = None;
            }
            return self.gone(now);
        }
        self.changed(now);
    }

    /// Whether device.glance should be asked as the bar opens: never asked, or asked over a minute ago.
    pub fn glance_due(&self, phone_id: &str, now: Millis) -> bool {
        self.seen.get(phone_id).and_then(|s| s.glance.as_ref()).is_none_or(|g| now - g.at > GLANCE_FRESH_MS)
    }

    /// Find my phone started or stopped ringing from this computer.
    pub fn set_ringing(&mut self, on: bool, now: Millis) {
        self.ringing_since = on.then_some(now);
        self.changed(now);
    }

    pub fn ringing(&self, now: Millis) -> bool {
        self.ringing_since.is_some_and(|at| now - at < RING_SHOWN_MS)
    }

    pub fn remember(&mut self, change: &MemoryChange, now: Millis) {
        let memory = change_memory(&self.file.memory, change, &self.here);
        if memory != self.file.memory {
            self.file.memory = memory;
            self.unsaved = true;
            self.changed(now);
        }
    }

    /// An unpaired phone leaves nothing here.
    pub fn forget(&mut self, phone_id: &str, now: Millis) {
        self.kept.remove(phone_id);
        self.seen.remove(phone_id);
        self.unsaved |= self.file.features.remove(phone_id).is_some();
        self.gone(now);
    }

    /// The keys given to rows from the bar, in the order they were set.
    pub fn keys(&self) -> &[BarKey] {
        &self.file.keys
    }

    pub fn set_keys(&mut self, keys: Vec<BarKey>, now: Millis) {
        self.file.keys = keys;
        self.unsaved = true;
        self.changed(now);
    }

    /// The cache was cleared: the answers go too.
    pub fn clear_answers(&mut self, now: Millis) {
        self.kept.clear();
        self.gone(now);
    }

    /// The bar's data now. With no phone it is still data, so the bar stays typeable.
    pub fn data(&self, live: Option<Live<'_>>, rates: Option<&Rates>, now: Millis) -> BarData {
        let base = BarData {
            rates: rates.cloned(),
            memory: self.file.memory.clone(),
            keys: self.file.keys.iter().map(|k| (k.id.clone(), k.accelerator.clone())).collect(),
            ..empty_bar_data(self.os)
        };
        let Some(live) = live else { return base };
        let id = live.phone.id.as_str();
        let connected = live.phone.connected;
        let mut phone = live.phone.clone();
        // While connected the phone's list counts; while away, what it listed last.
        if !connected && let Some(last) = self.file.features.get(id) {
            phone.features.clone_from(last);
        }
        let (no_answers, nothing_seen) = (Kept::default(), Seen::default());
        let kept = self.kept.get(id).unwrap_or(&no_answers);
        let seen = self.seen.get(id).unwrap_or(&nothing_seen);
        let text = |item: &SyncItem, key: &str| item.fields.get(key).and_then(Value::as_str).unwrap_or_default().to_owned();
        let is = |item: &SyncItem, key: &str| item.fields.get(key) == Some(&Value::Bool(true));
        let task = |t: &SyncItem| BarTask {
            id: t.id.clone(),
            text: text(t, "text"),
            done: is(t, "done"),
            date: Some(text(t, "date")).filter(|d| !d.is_empty()),
        };
        BarData {
            phone: Some(phone),
            device: live.device.cloned(),
            device_at: seen.device_at,
            deep: live.deep.cloned(),
            media: live.media.map(|m| BarMedia {
                playing: m.playing,
                title: m.title.clone(),
                artist: m.artist.clone(),
                app_name: m.app_name.clone(),
            }),
            media_at: seen.media_at,
            profile: live.profile.cloned(),
            otp: live.otp.filter(|otp| now - otp.time < CODE_FRESH_MS).cloned(),
            ringing: connected && self.ringing(now),
            call: live.call.cloned(),
            apps: kept.apps.clone(),
            screen_time: kept.screen_time.clone(),
            notifications: live.notifications.len(),
            tasks: live.tasks.iter().take(MAX_TASKS).map(task).collect(),
            notes: live.notes.iter().take(MAX_NOTES).map(|n| BarNote { id: n.id.clone(), text: text(n, "text") }).collect(),
            habits: live
                .habits
                .iter()
                .take(MAX_HABITS)
                .map(|h| BarHabit { id: h.id.clone(), name: text(h, "name"), done_today: is(h, "doneToday") })
                .collect(),
            chats: kept.chats.clone(),
            last_photo: kept.last_photo.clone(),
            contacts: kept.contacts.clone(),
            calls: kept.calls.clone(),
            threads: kept.threads.clone(),
            replies: replyable(live.notifications),
            glance: seen.glance.clone(),
            torch: seen.torch.filter(|(_, at)| connected && now - at < TORCH_KNOWN_MS).map(|(on, _)| on),
            ..base
        }
    }
}

/// The items of an answer's list that read as `T`; None when it is no list.
fn list<T: DeserializeOwned>(raw: &Value) -> Option<Vec<T>> {
    Some(raw.as_array()?.iter().filter_map(|item| T::deserialize(item).ok()).collect())
}

/// The notifications that take a reply, newest first.
fn replyable(notifications: &[Arc<Notif>]) -> Vec<BarReplyable> {
    let mut out: Vec<BarReplyable> = notifications
        .iter()
        .filter(|n| n.can_reply)
        .map(|n| {
            let mut senders: Vec<String> = Vec::new();
            for message in n.messages.iter().flatten() {
                if !message.sender.is_empty() && !senders.contains(&message.sender) {
                    senders.push(message.sender.clone());
                }
            }
            BarReplyable {
                key: n.key.clone(),
                pkg: n.pkg.clone(),
                app_name: n.app_name.clone(),
                title: n.title.clone(),
                senders,
                time: n.time,
            }
        })
        .collect();
    out.sort_by_key(|n| std::cmp::Reverse(n.time));
    out
}

/// A contacts.list list as the bar keeps it; past the cap, starred and often-called ones stay, in the phone's order.
fn clean_contacts(raw: Vec<PhoneContact>) -> Vec<BarContact> {
    let mut contacts: Vec<BarContact> = raw
        .into_iter()
        .map(|c| BarContact {
            id: c.id,
            name: clip(&c.name, 200).to_owned(),
            numbers: c.numbers.into_iter().filter(|n| !n.trim().is_empty()).take(20).collect(),
            starred: c.starred,
            times: c.times_contacted.filter(|t| *t > 0),
            last: c.last_contacted.filter(|t| *t > 0),
        })
        .filter(|c| !c.numbers.is_empty())
        .collect();
    if contacts.len() > MAX_CONTACTS {
        let mut order: Vec<usize> = (0..contacts.len()).collect();
        order.sort_by_key(|i| std::cmp::Reverse((contacts[*i].starred, contacts[*i].times)));
        let stay: HashSet<usize> = order.into_iter().take(MAX_CONTACTS).collect();
        let mut at = 0..;
        contacts.retain(|_| at.next().is_some_and(|i| stay.contains(&i)));
    }
    contacts
}

/// A calllog.list answer as the bar keeps it: the newest call per number, newest first; private numbers left out.
fn clean_calls(mut raw: Vec<CallLogEntry>) -> Vec<BarCall> {
    raw.sort_by_key(|c| std::cmp::Reverse(c.time));
    let mut seen = HashSet::new();
    raw.into_iter()
        .filter(|c| {
            let key = number_key(&c.number);
            c.hidden != Some(true) && !key.is_empty() && seen.insert(key)
        })
        .take(MAX_CALLS)
        .map(|c| BarCall { number: clip(c.number.trim(), 60).to_owned(), name: named(c.name.as_deref()), kind: c.kind, time: c.time })
        .collect()
}

fn named(name: Option<&str>) -> Option<String> {
    name.map(str::trim).filter(|n| !n.is_empty()).map(|n| clip(n, 200).to_owned())
}

/// An sms.threads answer as the bar keeps it, newest first. Read by hand: older phones send the id as a number.
fn clean_threads(raw: &[Value]) -> Vec<BarThread> {
    let read = |t: &Value| {
        let thread_id = t["threadId"].as_str().map(str::to_owned).or_else(|| Some(t["threadId"].as_i64()?.to_string()))?;
        let group = t["group"] == true;
        let names = || {
            let names = t["names"].as_array()?.iter().filter_map(Value::as_str).filter(|n| !n.trim().is_empty());
            Some(names.collect::<Vec<_>>().join(", "))
        };
        Some(BarThread {
            thread_id,
            address: clip(t["address"].as_str()?, 300).to_owned(),
            name: named(t["name"].as_str()).or_else(|| named(names().filter(|_| group).as_deref())),
            snippet: clip(t["snippet"].as_str().unwrap_or_default(), 300).to_owned(),
            time: t["time"].as_f64().unwrap_or_default() as Millis,
            unread: t["unread"] == true,
            group: group.then_some(true),
        })
    };
    let mut threads: Vec<BarThread> = raw.iter().filter_map(read).collect();
    threads.sort_by_key(|t| std::cmp::Reverse(t.time));
    threads.truncate(MAX_THREADS);
    threads
}

/// Today's screen time from a screentime.days answer: its total and top three apps. None without today.
fn today_screen_time(days: Vec<ScreenTimeDay>, here: &Here, now: Millis, at: Millis) -> Option<BarScreenTime> {
    let today = here.wall(now).date().to_string();
    let mut apps = days.into_iter().find(|d| d.date == today)?.apps;
    apps.retain(|a| a.minutes > 0.0);
    apps.sort_by(|a, b| b.minutes.total_cmp(&a.minutes));
    let minutes = apps.iter().map(|a| a.minutes).sum();
    Some(BarScreenTime { minutes, top: apps.into_iter().take(3).map(|a| BarTimeApp { label: a.label, minutes: a.minutes }).collect(), at })
}

#[cfg(test)]
mod tests;
