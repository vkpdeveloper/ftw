//! The in-memory search over the history: a word list with, for every word, the entries it appears in
//! (postings, newest last), a bigram index over the words for typos, and the entries newest first for
//! an empty search. Most people never search, so the words wait for the first search that has some, and
//! are kept up with what comes in from then on.

use std::cmp::{Ordering, Reverse};
use std::collections::{BTreeSet, HashMap};
use std::sync::Arc;
use std::time::Instant;

use calm_logic::textmatch::{bounded_distance, fold, is_letter, is_word_char, words};
use calm_types::Millis;
use calm_types::bridge::{HistoryItem, HistoryMarks, HistoryPage, HistoryQuery};

use super::disk::{DELETED, StoredEntry};

/// How well a word matches. A search ranks entries whose every word matched exactly or as a prefix
/// first, then the ones that needed a typo forgiven (close matches); newest first within each, so
/// results group by day.
const EXACT: f32 = 1.0;
const PREFIX: f32 = 0.75;
const TYPO: [f32; 2] = [0.5, 0.35];
const TYPO_PREFIX: [f32; 2] = [0.4, 0.3];

/// Words longer than this take no part in typo matching (links, hashes).
const MAX_FUZZY_LEN: usize = 24;
/// The word list is sorted again once this many words came in since.
const FRESH_MAX: usize = 2048;
/// Words of a search that count.
const MAX_TERMS: usize = 8;

/// All of a matching word is marked.
const WHOLE: usize = usize::MAX;

type Gram = [char; 2];
/// Folded word to how many of its characters to mark, for the words a search matched.
type MarkedWords = HashMap<Arc<str>, usize>;
/// `[start, end)` in characters.
type Marks = Vec<(usize, usize)>;

struct Doc {
    entry: Arc<StoredEntry>,
    pkg: u32,
    phone: u32,
    /// Skipped until [`HistoryIndex::shed_dropped`] lets go of it.
    dropped: bool,
}

/// What a running search knows of an entry; all zero between searches.
#[derive(Clone, Copy, Default)]
struct Score {
    best: f32,
    /// Words matched exactly or as a prefix.
    good: u16,
    round: u16,
}

struct Expansion {
    quality: f32,
    /// How many characters of a matching word to highlight.
    mark: usize,
}

#[derive(Default)]
pub struct HistoryIndex {
    docs: Vec<Doc>,
    dropped: usize,
    pkgs: HashMap<Arc<str>, u32>,
    phones: HashMap<Arc<str>, u32>,
    /// Entries oldest first, so a new one usually goes at the end.
    by_time: Vec<u32>,

    /// A search had words: all below is filled, and kept up with the entries.
    has_words: bool,
    words: HashMap<Arc<str>, u32>,
    vocab: Vec<Arc<str>>,
    /// For each word, the entries it is in, in the order they came.
    postings: Vec<Vec<u32>>,
    grams: HashMap<Gram, Vec<u32>>,
    /// Word ids in word order, and the ones that came since that sort.
    sorted: Vec<u32>,
    fresh: Vec<u32>,

    scores: Vec<Score>,
    /// For each word while expanding a term: bigrams shared with it, and with its start.
    shared: Vec<[u8; 2]>,
}

fn grams_of(word: &str) -> Vec<Gram> {
    let padded: Vec<_> = ['\u{2}'].into_iter().chain(word.chars()).chain(['\u{3}']).collect();
    padded.windows(2).map(|pair| [pair[0], pair[1]]).collect()
}

fn id_of(ids: &mut HashMap<Arc<str>, u32>, key: &Arc<str>) -> u32 {
    let next = ids.len() as u32;
    *ids.entry(key.clone()).or_insert(next)
}

fn terms_of(text: &str) -> Vec<String> {
    let mut terms = Vec::new();
    for word in words(text) {
        if terms.len() < MAX_TERMS && !terms.contains(&word) {
            terms.push(word);
        }
    }
    terms
}

fn words_of(entry: &StoredEntry) -> BTreeSet<String> {
    let texts = [Some(&*entry.app), Some(&entry.ti), entry.s.as_deref(), Some(&entry.tx), entry.u.as_deref()];
    texts.into_iter().flatten().flat_map(words).collect()
}

impl HistoryIndex {
    pub fn new(entries: Vec<StoredEntry>) -> Self {
        let mut index = Self::default();
        for entry in entries {
            index.insert(entry);
        }
        index.sort_by_time();
        index
    }

    /// Lets go of the dropped entries once they are a quarter of all, and says whether it did: the rest
    /// is numbered anew then, in the same order, and the next search with words reads them again.
    pub fn shed_dropped(&mut self) -> bool {
        if self.dropped == 0 || self.dropped * 4 < self.docs.len() {
            return false;
        }
        let mut docs = std::mem::take(&mut self.docs);
        docs.retain(|doc| !doc.dropped);
        docs.shrink_to_fit();
        let (pkgs, phones) = (std::mem::take(&mut self.pkgs), std::mem::take(&mut self.phones));
        *self = Self { docs, pkgs, phones, ..Self::default() };
        self.sort_by_time();
        true
    }

    /// Entries kept, the dropped ones not counted.
    pub fn len(&self) -> usize {
        self.docs.len() - self.dropped
    }

    /// Entry numbers in use run from 0 to this less one, dropped ones included.
    pub fn numbers(&self) -> u32 {
        self.docs.len() as u32
    }

    /// Every entry still kept, in the order they came.
    pub fn entries(&self) -> impl Iterator<Item = &Arc<StoredEntry>> {
        self.docs.iter().filter(|doc| !doc.dropped).map(|doc| &doc.entry)
    }

    /// The entry numbered `doc`, `None` once dropped.
    pub fn entry(&self, doc: u32) -> Option<&Arc<StoredEntry>> {
        self.docs.get(doc as usize).filter(|doc| !doc.dropped).map(|doc| &doc.entry)
    }

    pub fn newest_first(&self) -> impl Iterator<Item = (u32, &Arc<StoredEntry>)> {
        self.by_time.iter().rev().filter_map(|doc| Some((*doc, self.entry(*doc)?)))
    }

    /// The entries posted or sent at exactly `time`, oldest first.
    pub fn at(&self, time: Millis) -> impl Iterator<Item = (u32, &Arc<StoredEntry>)> {
        let start = self.by_time.partition_point(|doc| self.time(*doc) < time);
        let end = self.after(time);
        self.by_time[start..end].iter().filter_map(|doc| Some((*doc, self.entry(*doc)?)))
    }

    /// Adds one entry; returns its number.
    pub fn add(&mut self, entry: StoredEntry) -> u32 {
        let time = entry.t;
        let doc = self.insert(entry);
        // Most come in newer than anything kept: they go at the end.
        let at = self.after(time);
        self.by_time.insert(at, doc);
        if self.fresh.len() > FRESH_MAX {
            self.settle_words();
        }
        doc
    }

    pub fn remove(&mut self, doc: u32) {
        let doc = &mut self.docs[doc as usize];
        if !doc.dropped {
            doc.dropped = true;
            self.dropped += 1;
        }
    }

    /// Swaps an entry for a newer reading of it, at the same time: it is found by its new words only.
    pub fn replace(&mut self, doc: u32, entry: StoredEntry) {
        if self.has_words {
            let (before, after) = (words_of(&self.docs[doc as usize].entry), words_of(&entry));
            for word in before.difference(&after) {
                if let Some(word) = self.words.get(word.as_str()) {
                    self.postings[*word as usize].retain(|posted| *posted != doc);
                }
            }
            for word in after.difference(&before) {
                let word = self.word_id(word);
                self.postings[word as usize].push(doc);
            }
        }
        self.docs[doc as usize].entry = Arc::new(entry);
    }

    pub fn search(&mut self, query: &HistoryQuery) -> HistoryPage {
        let started = Instant::now();
        let (items, total) = self.find(query).unwrap_or_default();
        HistoryPage { items, total, ms: started.elapsed().as_secs_f64() * 1000.0 }
    }

    /// The entry numbered `doc` with its whole text, marked for the search `text`.
    pub fn whole(&mut self, doc: u32, text: &str) -> Option<HistoryItem> {
        let terms = terms_of(text);
        if !terms.is_empty() {
            self.ready_words();
        }
        let expanded: Vec<_> = terms.iter().map(|term| self.expand(term)).collect();
        let marks = (!expanded.is_empty()).then(|| self.marked_words(&expanded));
        Some(item(self.entry(doc)?, marks.as_ref(), true))
    }

    /// A page of what matches, and how many do. `None` for a filter not in the history.
    fn find(&mut self, query: &HistoryQuery) -> Option<(Vec<HistoryItem>, usize)> {
        let offset = query.offset.unwrap_or(0);
        let limit = query.limit.unwrap_or(50).clamp(1, 200);
        let id = |ids: &HashMap<Arc<str>, u32>, wanted: &Option<String>| match wanted.as_deref().filter(|id| !id.is_empty()) {
            Some(wanted) => ids.get(wanted).map(|id| Some(*id)),
            None => Some(None),
        };
        let pkg = id(&self.pkgs, &query.pkg)?;
        let phone = id(&self.phones, &query.phone_id)?;
        let keep = |doc: &Doc| !doc.dropped && pkg.is_none_or(|pkg| pkg == doc.pkg) && phone.is_none_or(|phone| phone == doc.phone);

        let terms = terms_of(&query.text);
        if terms.is_empty() {
            let kept = || self.by_time.iter().rev().map(|doc| &self.docs[*doc as usize]).filter(|doc| keep(doc));
            let items = kept().skip(offset).take(limit).map(|doc| item(&doc.entry, None, false)).collect();
            return Some((items, kept().count()));
        }

        self.ready_words();
        let expanded: Vec<_> = terms.iter().map(|term| self.expand(term)).collect();
        // The rarest term first, so the candidates start small.
        let mut order: Vec<_> = expanded.iter().collect();
        order.sort_by_key(|words| words.keys().map(|word| self.postings[*word as usize].len()).sum::<usize>());

        self.scores.resize(self.docs.len(), Score::default());
        let (mut candidates, mut first_round) = (Vec::new(), Vec::new());
        for (round, words) in order.into_iter().enumerate() {
            let round = round as u16;
            let mut touched = Vec::new();
            for (word, Expansion { quality, .. }) in words {
                for doc in &self.postings[*word as usize] {
                    let score = &mut self.scores[*doc as usize];
                    // Past the first term, only entries that matched every term so far count.
                    if round > 0 && score.round != round {
                        continue;
                    }
                    if score.best == 0.0 {
                        touched.push(*doc);
                    }
                    score.best = score.best.max(*quality);
                }
            }
            for doc in &touched {
                let score = &mut self.scores[*doc as usize];
                score.good += u16::from(score.best >= PREFIX);
                score.best = 0.0;
                score.round = round + 1;
            }
            if round == 0 {
                first_round.clone_from(&touched);
            }
            candidates = touched;
        }

        candidates.retain(|doc| keep(&self.docs[*doc as usize]));
        let total = candidates.len();
        let close = |doc: u32| usize::from(self.scores[doc as usize].good) < terms.len();
        let better = |a: &u32, b: &u32| {
            let rank = |doc: u32| (close(doc), Reverse(self.time(doc)), Reverse(doc));
            rank(*a).cmp(&rank(*b))
        };
        keep_first(&mut candidates, offset.saturating_add(limit), better);
        let marks = self.marked_words(&expanded);
        let page = candidates.iter().skip(offset).map(|doc| {
            let item = item(&self.docs[*doc as usize].entry, Some(&marks), false);
            HistoryItem { close: close(*doc).then_some(true), ..item }
        });
        let items = page.collect();
        // Clean for the next search: every later candidate was a first-round one.
        for doc in first_round {
            self.scores[doc as usize] = Score::default();
        }
        Some((items, total))
    }

    /// Every word `term` matches, with how well.
    fn expand(&mut self, term: &str) -> HashMap<u32, Expansion> {
        let mut out = HashMap::new();
        let letters: Vec<_> = term.chars().collect();
        let typed = letters.len();
        // Prefix: a range of the sorted words, and the few that came since.
        let from = self.sorted.partition_point(|word| &*self.vocab[*word as usize] < term);
        let starts = |word: &&u32| self.vocab[**word as usize].starts_with(term);
        for word in self.sorted[from..].iter().take_while(starts).chain(self.fresh.iter().filter(starts)) {
            out.insert(*word, Expansion { quality: PREFIX, mark: typed });
        }
        if let Some(exact) = self.words.get(term) {
            out.insert(*exact, Expansion { quality: EXACT, mark: WHOLE });
        }

        // Typos: one from 4 letters, two from 8. Numbers must be typed right.
        let max = match typed {
            0..4 => 0,
            4..8 => 1,
            _ => 2,
        };
        if max == 0 || typed > MAX_FUZZY_LEN || !term.contains(is_letter) {
            return out;
        }
        let grams = grams_of(term);
        // Each typo spoils at most three bigrams (a swap of two letters).
        let need_whole = grams.len().saturating_sub(3 * max).max(1);
        let need_start = (grams.len() - 1).saturating_sub(3 * max).max(2);
        self.shared.resize(self.vocab.len(), [0; 2]);
        let mut touched = Vec::new();
        for (at, gram) in grams.iter().enumerate() {
            let in_start = u8::from(at + 1 < grams.len());
            for word in self.grams.get(gram).into_iter().flatten() {
                let shared = &mut self.shared[*word as usize];
                if shared[0] == 0 {
                    touched.push(*word);
                }
                shared[0] += 1;
                shared[1] += in_start;
            }
        }
        let mut word = Vec::new();
        for id in touched {
            let [whole, start] = std::mem::take(&mut self.shared[id as usize]).map(usize::from);
            if whole < need_whole && start < need_start {
                continue;
            }
            word.clear();
            word.extend(self.vocab[id as usize].chars());
            let whole_fits = whole >= need_whole && word.len().abs_diff(typed) <= max;
            let start_fits = start >= need_start && word.len() + max >= typed;
            if !whole_fits && !start_fits || out.contains_key(&id) {
                continue;
            }
            // Not the same word nor a start of it, or it would be in already.
            let distance = bounded_distance(&letters, &word, max);
            if (1..=max).contains(&distance.whole) {
                out.insert(id, Expansion { quality: TYPO[distance.whole - 1], mark: WHOLE });
            } else if start_fits && (1..=max).contains(&distance.prefix) {
                out.insert(id, Expansion { quality: TYPO_PREFIX[distance.prefix - 1], mark: distance.prefix_len });
            }
        }
        out
    }

    fn marked_words(&self, expanded: &[HashMap<u32, Expansion>]) -> MarkedWords {
        let mut marks = MarkedWords::new();
        for (word, Expansion { mark, .. }) in expanded.iter().flatten() {
            let had = marks.entry(self.vocab[*word as usize].clone()).or_default();
            *had = (*had).max(*mark);
        }
        marks
    }

    /// Adds the entry, but not yet by time.
    fn insert(&mut self, entry: StoredEntry) -> u32 {
        let doc = self.docs.len() as u32;
        if self.has_words {
            self.post(doc, &entry);
        }
        let (pkg, phone) = (id_of(&mut self.pkgs, &entry.pkg), id_of(&mut self.phones, &entry.p));
        self.docs.push(Doc { entry: Arc::new(entry), pkg, phone, dropped: false });
        doc
    }

    /// Lists the entry under each of its words.
    fn post(&mut self, doc: u32, entry: &StoredEntry) {
        let texts = [Some(&*entry.app), Some(&entry.ti), entry.s.as_deref(), Some(&entry.tx), entry.u.as_deref()];
        for word in texts.into_iter().flatten().flat_map(words) {
            let word = self.word_id(&word);
            let posted = &mut self.postings[word as usize];
            if posted.last() != Some(&doc) {
                posted.push(doc);
            }
        }
    }

    /// Before a search with words: reads them from every entry the first time.
    fn ready_words(&mut self) {
        if !self.has_words {
            self.has_words = true;
            for doc in 0..self.numbers() {
                if let Some(entry) = self.entry(doc).cloned() {
                    self.post(doc, &entry);
                }
            }
            // Lists grown one push at a time keep spare room.
            self.postings.iter_mut().for_each(Vec::shrink_to_fit);
        }
        self.settle_words();
    }

    fn word_id(&mut self, word: &str) -> u32 {
        if let Some(id) = self.words.get(word) {
            return *id;
        }
        let id = self.vocab.len() as u32;
        let shared: Arc<str> = word.into();
        self.words.insert(shared.clone(), id);
        self.vocab.push(shared);
        self.postings.push(Vec::new());
        if word.contains(is_letter) && (3..=MAX_FUZZY_LEN).contains(&word.chars().count()) {
            for gram in BTreeSet::from_iter(grams_of(word)) {
                self.grams.entry(gram).or_default().push(id);
            }
        }
        self.fresh.push(id);
        id
    }

    /// Folds the words that came in since into the sorted list.
    fn settle_words(&mut self) {
        if !self.fresh.is_empty() {
            self.sorted.append(&mut self.fresh);
            // Merges the long sorted run with the new one.
            self.sorted.sort_by(|a, b| self.vocab[*a as usize].cmp(&self.vocab[*b as usize]));
        }
    }

    fn sort_by_time(&mut self) {
        let docs = &self.docs;
        self.by_time = (0..docs.len() as u32).collect();
        // Stable: equal times keep the order they came in.
        self.by_time.sort_by_key(|doc| docs[*doc as usize].entry.t);
    }

    fn time(&self, doc: u32) -> Millis {
        self.docs[doc as usize].entry.t
    }

    /// Where in `by_time` the first entry later than `time` is.
    fn after(&self, time: Millis) -> usize {
        if self.by_time.last().is_none_or(|last| self.time(*last) <= time) {
            return self.by_time.len();
        }
        self.by_time.partition_point(|doc| self.time(*doc) <= time)
    }
}

/// Leaves the first `count` of `items` in order, without sorting them all.
fn keep_first(items: &mut Vec<u32>, count: usize, order: impl Fn(&u32, &u32) -> Ordering) {
    if count < items.len() {
        items.select_nth_unstable_by(count, &order);
        items.truncate(count);
    }
    items.sort_unstable_by(order);
}

fn item(entry: &StoredEntry, marks: Option<&MarkedWords>, whole: bool) -> HistoryItem {
    let marked = |text: Option<&str>| Some(mark_text(text?, marks?));
    let some = |marks: Option<Marks>| marks.filter(|marks| !marks.is_empty());
    let mut in_text = marked(Some(&entry.tx)).unwrap_or_default();
    let mut text = None;
    if !whole && let Some(cut) = snippet(&entry.tx, &in_text) {
        (text, in_text) = (Some(cut.0), cut.1);
    }
    HistoryItem {
        id: entry.id.clone(),
        phone_id: entry.p.to_string(),
        phone_name: entry.pn.to_string(),
        pkg: entry.pkg.to_string(),
        app_name: entry.app.to_string(),
        title: entry.ti.clone(),
        sender: entry.s.clone().filter(|sender| !sender.is_empty()),
        cut: text.is_some().then_some(true),
        text: text.unwrap_or_else(|| entry.tx.clone()),
        time: entry.t,
        first_seen: entry.f,
        code_hidden: (entry.c == Some(1)).then_some(true),
        gone: entry.d.map(|gone| if gone == DELETED { "deleted" } else { "removed" }.to_owned()),
        sub_text: entry.u.clone().filter(|text| !text.is_empty()),
        close: None,
        marks: marks.is_some().then(|| HistoryMarks {
            title: some(marked(Some(&entry.ti))),
            sender: some(marked(entry.s.as_deref())),
            text: some(Some(in_text)),
            app_name: some(marked(Some(&entry.app))),
            sub_text: some(marked(entry.u.as_deref())),
        }),
    }
}

/// Where the matched words sit in `text`, as it is shown.
fn mark_text(text: &str, words: &MarkedWords) -> Marks {
    let (mut marks, mut at) = (Vec::new(), 0);
    let mut rest = text;
    while let Some(from) = rest.find(is_word_char) {
        at += rest[..from].chars().count();
        rest = &rest[from..];
        let (word, after) = rest.split_at(rest.find(|c| !is_word_char(c)).unwrap_or(rest.len()));
        let len = word.chars().count();
        if let Some(marked) = words.get(fold(word).as_str()) {
            marks.push((at, at + len.min(*marked)));
        }
        at += len;
        rest = after;
    }
    marks
}

const SNIPPET_MAX: usize = 360;
const SNIPPET_LEAD: usize = 40;

/// A long text cut to show its first match, with the marks moved along. `None` when it fits whole.
fn snippet(text: &str, marks: &Marks) -> Option<(String, Marks)> {
    if text.len() <= SNIPPET_MAX {
        return None;
    }
    let all: Vec<_> = text.chars().collect();
    if all.len() <= SNIPPET_MAX {
        return None;
    }
    let first = marks.first().map_or(0, |mark| mark.0);
    let mut start = if first > SNIPPET_MAX - 80 { first - SNIPPET_LEAD } else { 0 };
    if start > 0
        && let Some(back) = all[..=start].iter().rev().take(20).position(|c| *c == ' ')
    {
        start = start - back + 1;
    }
    let end = all.len().min(start + SNIPPET_MAX);
    let lead = if start > 0 { "…" } else { "" };
    let tail = if end < all.len() { "…" } else { "" };
    let shown: String = all[start..end].iter().collect();
    let moved = |at: usize| at - start + usize::from(start > 0);
    let marks = marks.iter().filter(|mark| mark.0 >= start && mark.1 <= end).map(|mark| (moved(mark.0), moved(mark.1)));
    Some((format!("{lead}{shown}{tail}"), marks.collect()))
}

#[cfg(test)]
#[path = "index_tests.rs"]
mod tests;
