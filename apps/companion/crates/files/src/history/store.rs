//! The history as its thread has it: what is kept, what each notification said last, and what waits to
//! be written.

use std::collections::{HashMap, HashSet};
use std::time::{Duration, Instant};

use base64::Engine;
use base64::prelude::BASE64_URL_SAFE_NO_PAD;
use calm_logic::textmatch::by_name;
use calm_types::Millis;
use calm_types::bridge::{HistoryApp, HistoryItem, HistoryPage, HistoryPhone, HistoryQuery, HistoryStats};
use calm_types::protocol::LoggedNotif;
use serde::Serialize;
use sha2::{Digest, Sha256};

use super::disk::{self, DELETED, Disk, Done, Loaded, Op, REMOVED, StoredEntry, line};
use super::index::HistoryIndex;
use super::privacy::{CODE_FRESH_MS, KnownCodes, RecentCodes, hide_codes};
use super::read::{Reading, ReadingKey, is_deleted_note, readings};
use super::{HistoryOptions, Took};

const DAY_MS: Millis = 24 * 60 * 60_000;
/// Lines in the log before it is folded into the base.
const COMPACT_AFTER: usize = 20_000;
const COMPACT_DELAY: Duration = Duration::from_secs(2);
/// Notifications whose last post is remembered, to see what the next one leaves out.
const SHOWN_MAX: usize = 500;

/// One reading of the last post of a notification, with the id it is kept under.
#[derive(Clone)]
struct Shown {
    id: String,
    title: String,
    time: Millis,
    sent: bool,
    sender: Option<String>,
    me: bool,
    note: bool,
}

struct Said {
    entry: StoredEntry,
    shown: Shown,
}

pub struct Store {
    index: HistoryIndex,
    /// Entry id to its number in the index.
    ids: HashMap<String, u32>,
    /// By phone id.
    taken: HashMap<String, Took>,
    codes: RecentCodes,
    /// What each notification said when it last came, by phone and key, and when that was; in memory only.
    shown: HashMap<(String, String), (u64, Vec<Shown>)>,
    posts: u64,
    now: std::sync::Arc<dyn Fn() -> Millis + Send + Sync>,
    delay: Duration,
    disk: Disk,
    pending: Vec<String>,
    log_lines: usize,
    /// The log drops entries whose texts are still in the files.
    drops_in_log: bool,
    /// When the base was last written.
    rewritten: Millis,
    write_at: Option<Instant>,
    compact_at: Option<Instant>,
    /// Something was kept, dropped or changed since this was last cleared.
    pub touched: bool,
}

impl Store {
    pub fn load(options: HistoryOptions) -> Self {
        let (Loaded { entries, taken, log_lines, log_heavy, drops_in_log, rewritten }, disk) = disk::open(options.dir);
        let index = HistoryIndex::new(entries);
        let compact_at = (log_lines > COMPACT_AFTER || log_heavy).then(|| Instant::now() + COMPACT_DELAY);
        Self {
            ids: ids_of(&index),
            index,
            taken,
            codes: RecentCodes::default(),
            shown: HashMap::new(),
            posts: 0,
            now: options.now,
            delay: options.delay,
            disk,
            pending: Vec::new(),
            log_lines,
            drops_in_log,
            rewritten,
            write_at: None,
            compact_at,
            touched: false,
        }
    }

    pub fn record(&mut self, phone: &HistoryPhone, notif: &LoggedNotif) {
        let now = (self.now)();
        let codes = self.codes.known(now);
        let said = said(phone, notif, &codes, now);
        if said.is_empty() {
            return;
        }
        let place = (phone.id.clone(), notif.key.clone());
        let before = self.shown.remove(&place).map(|(_, before)| before).unwrap_or_default();
        for Said { entry, shown } in &said {
            if shown.note {
                continue;
            }
            match self.find(&entry.id) {
                None => self.keep(entry.clone()),
                // Back in the notification after all.
                Some((doc, had)) if had.d == Some(REMOVED) => {
                    let back = StoredEntry { d: None, ..had.clone() };
                    self.change(doc, back);
                }
                Some(_) => {}
            }
        }
        for note in self.mark_gone(&phone.id, &notif.pkg, &before, &said) {
            self.keep(note);
        }
        self.posts += 1;
        self.shown.insert(place, (self.posts, said.into_iter().map(|said| said.shown).collect()));
        if self.shown.len() > SHOWN_MAX
            && let Some(oldest) = self.shown.iter().min_by_key(|(_, (post, _))| *post).map(|(place, _)| place.clone())
        {
            self.shown.remove(&oldest);
        }
    }

    /// Marks the entries that `said`, a new post of a notification, says are gone since `before`, its
    /// last one. Returns the notes about a deleted message that no entry here goes with, to be kept as
    /// they are.
    fn mark_gone(&mut self, phone_id: &str, pkg: &str, before: &[Shown], said: &[Said]) -> Vec<StoredEntry> {
        let now: HashSet<_> = said.iter().map(|said| said.entry.id.as_str()).collect();
        let mut left: Vec<_> = before.iter().filter(|had| !had.note && !now.contains(had.id.as_str())).collect();
        let mut unplaced = Vec::new();
        let place = |note: &Said| (note.shown.sent, note.shown.time, note.shown.sender.clone());
        let mut slots: Vec<Vec<&Said>> = Vec::new();
        for note in said.iter().filter(|said| said.shown.note) {
            match slots.iter_mut().find(|slot| place(slot[0]) == place(note)) {
                Some(slot) => slot.push(note),
                None => slots.push(vec![note]),
            }
        }
        for slot in slots {
            let Shown { time, sent, .. } = slot[0].shown;
            // A chat app leaves a deleted message's time and sender as they were, so its entry is found by them, also after a restart.
            let there = if sent { self.originals(phone_id, pkg, &slot[0].entry, &now) } else { Vec::new() };
            let mut open: Vec<_> = there.iter().filter(|(_, gone)| *gone != Some(DELETED)).map(|(id, _)| id).collect();
            let mut due = slot.len().saturating_sub(there.len() - open.len());
            while due > 0
                && let Some(id) = open.pop()
            {
                self.mark(id, DELETED);
                if let Some(at) = left.iter().position(|had| had.id == *id) {
                    left.remove(at);
                }
                due -= 1;
            }
            for note in &slot[slot.len() - due..] {
                // It was here last time too, and was dealt with then.
                if before.iter().any(|had| had.note && had.id == note.shown.id) {
                    continue;
                }
                // Not found by its time, it goes with the newest message that left as it came, if it can have taken that one's place.
                let swapped = !sent || said.len() == before.len();
                let last = left.iter().rposition(|had| swapped && had.title == note.shown.title && had.time <= time);
                if let Some(last) = last {
                    self.mark(&left.remove(last).id, DELETED);
                } else if !self.ids.contains_key(&note.entry.id) {
                    unplaced.push(note.entry.clone());
                }
            }
        }
        for gone in left {
            if !gone.sent || gone.me {
                continue;
            }
            // Read or too many to show, messages leave oldest first. One that left while an older one stayed was taken out,
            // unless new words came in its place: then it was edited, and both are kept.
            let older_stayed = before.iter().any(|had| had.sent && !had.note && had.time < gone.time && now.contains(had.id.as_str()));
            let same_place = |said: &Said| said.shown.sent && said.shown.time == gone.time && said.shown.sender == gone.sender;
            if older_stayed && !said.iter().any(same_place) {
                self.mark(&gone.id, REMOVED);
            }
        }
        unplaced
    }

    fn mark(&mut self, id: &str, gone: u8) {
        if let Some((doc, entry)) = self.find(id)
            && entry.d != Some(gone)
            && entry.d != Some(DELETED)
        {
            let marked = StoredEntry { d: Some(gone), ..entry.clone() };
            self.change(doc, marked);
        }
    }

    /// The entries `note` may have taken the place of, with their marks: same time, app and sender, and
    /// no longer in the notification.
    fn originals(&self, phone_id: &str, pkg: &str, note: &StoredEntry, now: &HashSet<&str>) -> Vec<(String, Option<u8>)> {
        let there = self.index.at(note.t).map(|(_, entry)| entry).filter(|entry| {
            let same_sender = note.s.is_none() || entry.s == note.s;
            let same_app = *entry.p == *phone_id && *entry.pkg == *pkg;
            same_app && same_sender && !now.contains(entry.id.as_str()) && !is_deleted_note(&entry.tx)
        });
        // A chat's title can change ("Family (3 messages)"); the same person and moment still say which it was.
        let there: Vec<_> = there.collect();
        let any_title = there.iter().all(|entry| entry.ti != note.ti);
        there.into_iter().filter(|entry| any_title || entry.ti == note.ti).map(|entry| (entry.id.clone(), entry.d)).collect()
    }

    fn find(&self, id: &str) -> Option<(u32, &StoredEntry)> {
        let doc = *self.ids.get(id)?;
        Some((doc, self.index.entry(doc)?))
    }

    fn keep(&mut self, entry: StoredEntry) {
        self.append(&entry);
        let id = entry.id.clone();
        let doc = self.index.add(entry);
        self.ids.insert(id, doc);
    }

    /// The entry numbered `doc` reads `next` from now on; same id, so the line written replaces the one before.
    fn change(&mut self, doc: u32, next: StoredEntry) {
        self.append(&next);
        self.index.replace(doc, next);
    }

    fn append(&mut self, entry: &StoredEntry) {
        self.touched = true;
        self.pending.push(line(entry));
        self.write_at.get_or_insert_with(|| Instant::now() + self.delay);
    }

    pub fn took_from(&self, phone_id: &str) -> Option<Took> {
        self.taken.get(phone_id).cloned()
    }

    pub fn set_taken(&mut self, phone_id: String, took: Took) {
        self.taken.insert(phone_id, took);
    }

    pub fn take(&mut self, phone: &HistoryPhone, took: Took, items: &[LoggedNotif], done: Done) {
        for item in items {
            self.record(phone, item);
        }
        if self.taken.get(&phone.id).is_none_or(|had| had.log != took.log || had.n < took.n) {
            self.pending.push(line(&Op::Took { p: phone.id.clone(), log: took.log, n: took.n }));
        }
        self.write(done);
    }

    pub fn code_seen(&mut self, code: &str) {
        if code.trim().is_empty() {
            return;
        }
        let now = (self.now)();
        self.codes.add(code, now);
        let known = KnownCodes::new([code]);
        let mut changed = false;
        // Entries are numbered in the order they came, so the recent ones are at the end.
        for doc in (0..self.index.numbers()).rev() {
            let Some(entry) = self.index.entry(doc).cloned() else { continue };
            if now - entry.f > CODE_FRESH_MS {
                break;
            }
            let (title, text) = (hide_codes(&entry.ti, &known), hide_codes(&entry.tx, &known));
            if !title.hid && !text.hid {
                continue;
            }
            changed = true;
            let id = entry_id(&(&entry.id, &title.text, &text.text));
            let next = StoredEntry { id, ti: title.text, tx: text.text, c: Some(1), ..(*entry).clone() };
            self.ids.remove(&entry.id);
            if self.ids.contains_key(&next.id) {
                // The same entry, already kept without the code: the readable one goes.
                self.append(&StoredEntry { id: entry.id.clone(), ..next });
                self.index.remove(doc);
            } else {
                self.ids.insert(next.id.clone(), doc);
                self.change(doc, next);
            }
        }
        if changed {
            // The readable line may already be on disk: write the base again soon, without it.
            self.compact_soon();
        }
    }

    pub fn search(&mut self, query: &HistoryQuery) -> HistoryPage {
        self.index.search(query)
    }

    pub fn entry(&mut self, id: &str, text: &str) -> Option<HistoryItem> {
        self.index.whole(*self.ids.get(id)?, text)
    }

    pub fn stats(&self, bytes: u64) -> HistoryStats {
        let (mut apps, mut phones) = (HashMap::new(), Vec::<HistoryPhone>::new());
        for (_, entry) in self.index.newest_first() {
            // Named as in its newest entry.
            let app = || HistoryApp { pkg: entry.pkg.to_string(), app_name: entry.app.to_string(), count: 0 };
            apps.entry(&entry.pkg).or_insert_with(app).count += 1;
            if !phones.iter().any(|phone| *phone.id == *entry.p) {
                phones.push(HistoryPhone { id: entry.p.to_string(), name: entry.pn.to_string() });
            }
        }
        let mut apps: Vec<_> = apps.into_values().collect();
        apps.sort_by(|a, b| b.count.cmp(&a.count).then_with(|| by_name(&a.app_name, &b.app_name)));
        HistoryStats { count: self.index.len(), bytes, apps, phones, loading: false }
    }

    pub fn clear(&mut self, done: Done) {
        self.drop_entries(&Op::Clear);
        self.compact(done);
    }

    pub fn forget(&mut self, pkg: String, done: Done) {
        self.drop_entries(&Op::Forget { pkg });
        self.compact(done);
    }

    pub fn prune(&mut self, days: u32, at_once: bool, done: Done) {
        let now = (self.now)();
        let op = Op::Prune { before: now - Millis::from(days) * DAY_MS };
        let drops = days > 0 && self.index.entries().any(|entry| op.drops(entry));
        if drops {
            self.drop_entries(&op);
        }
        // Something expires nearly every day: a line in the log drops it, and one rewrite a day takes the
        // texts off the disk. A base from later than now means the clock was set back.
        let rewritten_lately = (0..DAY_MS).contains(&(now - self.rewritten));
        if self.drops_in_log && (at_once || !rewritten_lately) {
            self.compact(done);
        } else if drops {
            self.write(done);
        }
    }

    /// Drops them here, and in the log with the next write.
    fn drop_entries(&mut self, op: &Op) {
        if *op == Op::Clear {
            self.index = HistoryIndex::default();
            self.ids.clear();
        } else {
            let index = &mut self.index;
            self.ids.retain(|_, doc| {
                let drops = index.entry(*doc).is_some_and(|entry| op.drops(entry));
                if drops {
                    index.remove(*doc);
                }
                !drops
            });
            if self.index.shed_dropped() {
                self.ids = ids_of(&self.index);
            }
        }
        self.touched = true;
        // In the log first, so a crash before compaction still drops them.
        self.pending.push(line(op));
        self.drops_in_log = true;
    }

    /// Has what waits appended to the log; `done` is told once it is on disk.
    pub fn write(&mut self, done: Done) {
        self.write_at = None;
        self.log_lines += self.pending.len();
        self.disk.append(std::mem::take(&mut self.pending), done);
        if self.disk.take_compact_failed() || self.log_lines > COMPACT_AFTER {
            self.compact_soon();
        }
    }

    pub fn compact(&mut self, done: Done) {
        self.write(Box::new(|_| {}));
        self.compact_at = None;
        self.log_lines = 0;
        self.drops_in_log = false;
        self.rewritten = (self.now)();
        let took = |(phone, took): (&String, &Took)| Op::Took { p: phone.clone(), log: took.log.clone(), n: took.n };
        self.disk.compact(self.index.entries().cloned().collect(), self.taken.iter().map(took).collect(), done);
    }

    fn compact_soon(&mut self) {
        self.compact_at.get_or_insert_with(|| Instant::now() + COMPACT_DELAY);
    }

    /// When [`Self::do_due`] has something to do.
    pub fn due(&self) -> Option<Instant> {
        self.write_at.into_iter().chain(self.compact_at).min()
    }

    pub fn do_due(&mut self) {
        let due = |at: Option<Instant>| at.is_some_and(|at| at <= Instant::now());
        if due(self.compact_at) {
            self.compact(Box::new(|_| {}));
        } else if due(self.write_at) {
            self.write(Box::new(|_| {}));
        }
    }
}

/// Each entry's number by its id, for an index with nothing dropped.
fn ids_of(index: &HistoryIndex) -> HashMap<String, u32> {
    index.entries().zip(0..).map(|(entry, doc)| (entry.id.clone(), doc)).collect()
}

/// What `notif` says, as it is kept: with its codes hidden.
fn said(phone: &HistoryPhone, notif: &LoggedNotif, codes: &KnownCodes, now: Millis) -> Vec<Said> {
    let sub = hide_codes(notif.sub_text.as_deref().unwrap_or(""), codes);
    let hidden = sub.hid || notif.code_hidden == Some(true);
    let app = if notif.app_name.is_empty() { &notif.pkg } else { &notif.app_name };
    let read = readings(notif, now).into_iter().map(|reading| {
        let Reading { title, sender, text, time, sent, me, note, key } = reading;
        let (title, text) = (hide_codes(&title, codes), hide_codes(&text, codes));
        // Ids are made from what is kept, never from a code that was hidden.
        let id = match key {
            ReadingKey::Message { thread } => entry_id(&(&phone.id, &notif.pkg, thread, sender.as_deref().unwrap_or(""), &text.text, time)),
            ReadingKey::Line { nth } => entry_id(&(&phone.id, "line", &notif.key, nth, &title.text, &text.text)),
            ReadingKey::Whole => entry_id(&(&phone.id, &notif.key, &title.text, &text.text)),
        };
        let shown = Shown { id: id.clone(), title: title.text.clone(), time, sent, sender: sender.clone(), me, note };
        let entry = StoredEntry {
            id,
            p: phone.id.as_str().into(),
            pn: phone.name.as_str().into(),
            pkg: notif.pkg.as_str().into(),
            app: app.as_str().into(),
            ti: title.text,
            s: sender,
            tx: text.text,
            t: time,
            f: now,
            c: (title.hid || text.hid || hidden).then_some(1),
            u: Some(sub.text.clone()).filter(|text| !text.is_empty()),
            d: None,
        };
        Said { entry, shown }
    });
    read.collect()
}

/// A short stable id for what makes an entry the same.
fn entry_id(parts: &impl Serialize) -> String {
    let hash = Sha256::digest(line(parts));
    // 12 bytes are 16 letters.
    BASE64_URL_SAFE_NO_PAD.encode(&hash[..12])
}
