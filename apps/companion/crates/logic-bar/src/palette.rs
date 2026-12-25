//! One flat index of rows (commands, phone apps, pages, answers, notes, chats and more), matched and
//! ranked on every keystroke in the bar itself, so typing never waits on the host or the phone.
//!
//! Every row's words are numbers into one word list, so a typed word is scored once against each
//! distinct word and a row's match is a few array reads.

use std::collections::{HashMap, HashSet};
use std::sync::Arc;

use calm_types::Millis;
use calm_types::bar::PaletteMemory;

use crate::memory::{pinned_for, prefix_key, recency};
use crate::row::PaletteRow;
use crate::textmatch::{Typos, distinct_words, fold, has_letter, squeeze, words};

/// How well a typed word matches a row's word.
const EXACT: f32 = 1.0;
const PREFIX: f32 = 0.75;
const INITIALS: f32 = 0.7;
const TYPO1: f32 = 0.5;
const TYPO2: f32 = 0.35;
const TYPO1_PREFIX: f32 = 0.4;
const TYPO2_PREFIX: f32 = 0.3;

/// Words longer than this take no part in typo matching.
const MAX_FUZZY_LEN: usize = 24;
/// Typed words kept with their scores over the word list; a keystroke usually repeats all but the last.
const TERM_CACHE: usize = 24;
const MAX_TERMS: usize = 8;
/// A row that needs the phone, while it is away, keeps its order among those but comes after every other row.
const AWAY_SINK: f64 = 1e-3;

#[derive(Clone, Copy, Debug)]
pub struct RankContext<'a> {
    /// The phone is connected now; rows that need it sink while it is not.
    pub phone_here: bool,
    pub memory: &'a PaletteMemory,
    pub now: Millis,
    pub limit: usize,
}

#[derive(Clone, Debug)]
pub struct Ranked {
    pub row: Arc<PaletteRow>,
    pub score: f64,
    /// Matched only with a typo forgiven.
    pub close: bool,
}

/// The rows that change only when the phone's data does, ready to search.
#[derive(Default)]
pub struct Palette {
    rows: Vec<Arc<PaletteRow>>,
    by_id: HashMap<String, usize>,
    /// Every distinct word's letters, one after another; word `w` is `letters[word_start[w]..word_start[w + 1]]`.
    letters: Vec<char>,
    word_start: Vec<u32>,
    /// Row `i`'s words are `row_words[row_start[i]..row_start[i + 1]]`.
    row_words: Vec<u32>,
    row_start: Vec<u32>,
    initials: Vec<String>,
    titles: Vec<String>,
    /// The latest typed words, newest last.
    terms: Vec<(String, Vec<f32>)>,
    typos: Typos,
}

impl Palette {
    /// Starts over with `rows`: a row's place in the list breaks ties, and an id seen before is left out.
    pub fn build(&mut self, rows: impl IntoIterator<Item = PaletteRow>) {
        *self = Self { typos: std::mem::take(&mut self.typos), word_start: vec![0], row_start: vec![0], ..Self::default() };
        let mut word_ids: HashMap<String, u32> = HashMap::new();
        for row in rows {
            if self.by_id.contains_key(&row.id) {
                continue;
            }
            self.by_id.insert(row.id.clone(), self.rows.len());
            let title_words = split_words(&row.title);
            self.initials.push(if title_words.len() > 1 {
                title_words.iter().filter_map(|w| w.chars().next()).collect()
            } else {
                String::new()
            });
            self.titles.push(fold(&row.title));
            let first = self.row_words.len();
            for word in title_words.into_iter().chain(row.keywords.as_deref().map(split_words).unwrap_or_default()) {
                let id = *word_ids.entry(word).or_insert_with_key(|word| {
                    self.letters.extend(word.chars());
                    self.word_start.push(self.letters.len() as u32);
                    self.word_start.len() as u32 - 2
                });
                if !self.row_words[first..].contains(&id) {
                    self.row_words.push(id);
                }
            }
            self.row_start.push(self.row_words.len() as u32);
            self.rows.push(Arc::new(row));
        }
    }

    pub fn len(&self) -> usize {
        self.rows.len()
    }

    pub fn is_empty(&self) -> bool {
        self.rows.is_empty()
    }

    /// A row by its id, from the last build.
    pub fn find(&self, id: &str) -> Option<&Arc<PaletteRow>> {
        self.by_id.get(id).map(|at| &self.rows[*at])
    }

    /// The best rows for `text`, best first, with `made` (rows from the text itself, which bring
    /// their own score) among them. Hidden rows never show.
    pub fn search(&mut self, text: &str, made: Vec<PaletteRow>, ctx: RankContext<'_>) -> Vec<Ranked> {
        let mut out: Vec<Ranked> = self
            .rank(text, ctx)
            .into_iter()
            .map(|hit| Ranked { row: Arc::clone(&self.rows[hit.at]), score: hit.score, close: hit.worst <= TYPO1 })
            .collect();
        for row in made {
            let score = row.score.unwrap_or(0.5) * if row.on_phone && !ctx.phone_here { AWAY_SINK } else { 1.0 };
            insert_top(&mut out, Ranked { row: Arc::new(row), score, close: false }, ctx.limit, |r| r.score);
        }
        out
    }

    fn rank(&mut self, text: &str, ctx: RankContext<'_>) -> Vec<Hit> {
        let mut terms = distinct_words(text);
        terms.truncate(MAX_TERMS);
        if terms.is_empty() || self.rows.is_empty() {
            return Vec::new();
        }
        for term in &terms {
            self.score_term(term);
        }
        // The cache holds more than the terms of one query, so each is still in it.
        let scores: Vec<&[f32]> = terms.iter().filter_map(|term| Some(self.terms.iter().find(|(t, _)| t == term)?.1.as_slice())).collect();
        let phrase = squeeze(text);
        let whole = phrase.replace(' ', "");
        let by_initials = terms.len() == 1 && whole.chars().nth(1).is_some();
        let prefix = prefix_key(text);
        let pinned = pinned_for(ctx.memory, &prefix, ctx.now);
        let hidden: HashSet<&str> = ctx.memory.hidden.iter().map(String::as_str).collect();
        let mut top: Vec<Hit> = Vec::with_capacity(ctx.limit + 1);
        for (at, row) in self.rows.iter().enumerate() {
            let own = &self.row_words[self.row_start[at] as usize..self.row_start[at + 1] as usize];
            let mut worst = f32::INFINITY;
            let mut sum = 0.0;
            for score in &scores {
                let best = own.iter().map(|word| score[*word as usize]).fold(0.0, f32::max);
                worst = worst.min(best);
                sum += best;
                if best == 0.0 {
                    break;
                }
            }
            // "dnd" for Do not disturb: the first letters of the title's words.
            if worst == 0.0 && by_initials && self.initials[at] == whole {
                worst = INITIALS;
                sum = INITIALS;
            }
            if worst == 0.0 || hidden.contains(row.id.as_str()) {
                continue;
            }
            // A small lift for the typed words being the start of the title, and for the other words' matches.
            let worst_score = f64::from(worst);
            let mut score = worst_score + 0.02 * (f64::from(sum) / scores.len() as f64 - worst_score);
            if self.titles[at].starts_with(&phrase) {
                score += 0.03;
            }
            score *= row.kind.weight() * recency(ctx.memory, &row.id, &prefix, ctx.now) * row.boost;
            if pinned == Some(row.id.as_str()) {
                score += 100.0;
            }
            if row.on_phone && !ctx.phone_here {
                score *= AWAY_SINK;
            }
            insert_top(&mut top, Hit { at, score, worst }, ctx.limit, |hit| hit.score);
        }
        top
    }

    /// Scores `term` against every word in the list, unless a recent keystroke did.
    fn score_term(&mut self, term: &str) {
        if let Some(at) = self.terms.iter().position(|(t, _)| t == term) {
            let known = self.terms.remove(at);
            self.terms.push(known);
            return;
        }
        let typed: Vec<char> = term.chars().collect();
        let n = typed.len();
        let letters = has_letter(&typed);
        let fuzzy = letters && (3..=MAX_FUZZY_LEN).contains(&n);
        let short = letters && (2..=3).contains(&n);
        let max = if n >= 6 { 2 } else { 1 };
        let mut out = vec![0.0; self.word_start.len() - 1];
        for (score, bounds) in out.iter_mut().zip(self.word_start.windows(2)) {
            let word = &self.letters[bounds[0] as usize..bounds[1] as usize];
            *score = if word.starts_with(&typed) {
                if word.len() == n { EXACT } else { PREFIX }
            } else if short && word.len() > n && word[0] == typed[0] && in_order(&typed, word) {
                // "ig" for Instagram, "yt" for YouTube: the letters in order from the word's first.
                INITIALS
            } else if fuzzy && word.len() <= MAX_FUZZY_LEN && word.len() + max >= n {
                match self.typos.distance(&typed, word, max) {
                    Some(d) if d.whole == 1 => TYPO1,
                    Some(d) if d.whole == 2 && max == 2 => TYPO2,
                    Some(d) if d.start == 1 => TYPO1_PREFIX,
                    Some(d) if d.start == 2 && max == 2 => TYPO2_PREFIX,
                    _ => 0.0,
                }
            } else {
                0.0
            };
        }
        self.terms.push((term.to_owned(), out));
        if self.terms.len() > TERM_CACHE {
            self.terms.remove(0);
        }
    }
}

struct Hit {
    at: usize,
    score: f64,
    worst: f32,
}

/// Words, with "WhatsApp" also as "whats" and "app", so its initials and parts match.
fn split_words(text: &str) -> Vec<String> {
    let mut out = words(text);
    let bytes = text.as_bytes();
    let mut parts = Vec::new();
    let mut at = 0;
    while at < bytes.len() {
        let end = at + 1 + bytes[at + 1..].iter().take_while(|b| b.is_ascii_lowercase()).count();
        if bytes[at].is_ascii_uppercase() && end > at + 1 {
            parts.push(text[at..end].to_ascii_lowercase());
        }
        at = end;
    }
    if parts.len() > 1 {
        out.append(&mut parts);
    }
    out
}

/// Whether every letter of `typed` comes in `word`, in order.
fn in_order(typed: &[char], word: &[char]) -> bool {
    let mut left = word.iter();
    typed.iter().all(|c| left.any(|w| w == c))
}

/// Keeps `top` as the best `limit` items, best first; equal scores keep the order they came in.
fn insert_top<T>(top: &mut Vec<T>, item: T, limit: usize, score: impl Fn(&T) -> f64) {
    let own = score(&item);
    if top.len() >= limit && top.last().is_none_or(|last| own <= score(last)) {
        return;
    }
    let at = top.iter().rposition(|other| score(other) >= own).map_or(0, |i| i + 1);
    top.insert(at, item);
    top.truncate(limit);
}

#[cfg(test)]
mod tests {
    use calm_types::bar::MemoryChange;

    use super::*;
    use crate::memory::{PIN_PICKS, change_memory};
    use crate::row::{Glyph, RowKind};
    use crate::testing::{NOW, utc};

    fn row(id: &str, title: &str, kind: RowKind) -> PaletteRow {
        PaletteRow::new(id, kind, title, Glyph::Page)
    }

    fn apps() -> Vec<PaletteRow> {
        let mut rows: Vec<_> = [
            ("app:wa", "WhatsApp"),
            ("app:ig", "Instagram"),
            ("app:yt", "YouTube"),
            ("app:maps", "Maps"),
            ("app:mail", "Mail"),
            ("app:music", "Music"),
            ("app:settings", "Settings"),
        ]
        .map(|(id, title)| row(id, title, RowKind::App))
        .into();
        rows.push(PaletteRow { keywords: Some("dnd quiet focus".into()), ..row("cmd:dnd", "Do not disturb on", RowKind::Command) });
        rows.push(PaletteRow { keywords: Some("find locate lost".into()), ..row("cmd:ring", "Ring my phone", RowKind::Command) });
        rows.push(row("n:1", "Mail from Sam", RowKind::Notification));
        rows
    }

    fn find(rows: Vec<PaletteRow>, text: &str, memory: &PaletteMemory, phone_here: bool, limit: usize) -> Vec<Ranked> {
        let mut palette = Palette::default();
        palette.build(rows);
        palette.search(text, vec![], RankContext { phone_here, memory, now: NOW, limit })
    }

    fn ids(ranked: &[Ranked]) -> Vec<&str> {
        ranked.iter().map(|r| r.row.id.as_str()).collect()
    }

    fn first(text: &str, memory: &PaletteMemory) -> String {
        find(apps(), text, memory, true, 30).first().map(|r| r.row.id.clone()).unwrap_or_default()
    }

    #[test]
    fn what_typed_words_find_first() {
        for (text, id) in [
            ("mail", "app:mail"),
            ("insta", "app:ig"),
            ("set", "app:settings"),
            ("dnd", "cmd:dnd"),
            ("ig", "app:ig"),
            ("yt", "app:yt"),
            ("wa", "app:wa"),
            ("instgram", "app:ig"),
            ("whatsap", "app:wa"),
            ("youtbe", "app:yt"),
            ("locate", "cmd:ring"),
            ("quiet", "cmd:dnd"),
            ("ring phone", "cmd:ring"),
            // Every word has to match somewhere.
            ("ring zebra", ""),
            ("", ""),
            ("qqqqqq", ""),
        ] {
            assert_eq!(first(text, &PaletteMemory::default()), id, "{text}");
        }
        let typo = find(apps(), "instgram", &PaletteMemory::default(), true, 30);
        assert!(typo[0].close);
    }

    #[test]
    fn an_app_comes_before_a_notification_that_matches_as_well() {
        let rows = vec![row("n:x", "Maps", RowKind::Notification), row("app:maps", "Maps", RowKind::App)];
        assert_eq!(ids(&find(rows, "maps", &PaletteMemory::default(), true, 30)), ["app:maps", "n:x"]);
    }

    #[test]
    fn picks_for_a_prefix_lift_a_row_and_enough_of_them_pin_it_there() {
        let pick = |memory: &PaletteMemory, id: &str, prefix: &str, ago| {
            change_memory(memory, &MemoryChange::Pick { id: id.into(), prefix: prefix.into(), at: NOW - ago }, &utc())
        };
        let none = PaletteMemory::default();
        assert_ne!(first("m", &none), "app:music");
        assert_eq!(first("m", &pick(&none, "app:music", "m", 1000)), "app:music");
        let mut memory = none;
        for i in 0..PIN_PICKS {
            memory = pick(&memory, "n:1", "ma", i64::from(i) * 1000);
        }
        assert_eq!(first("ma", &memory), "n:1");
        // Only for that prefix.
        assert_eq!(first("mail", &memory), "app:mail");
    }

    #[test]
    fn rows_that_need_the_phone_sink_while_it_is_away() {
        let rows = || vec![PaletteRow { on_phone: true, ..row("app:maps", "Maps", RowKind::App) }, row("page:maps", "Maps", RowKind::Page)];
        let none = PaletteMemory::default();
        assert_eq!(ids(&find(rows(), "maps", &none, true, 30))[0], "app:maps");
        assert_eq!(ids(&find(rows(), "maps", &none, false, 30))[0], "page:maps");
    }

    #[test]
    fn hidden_rows_never_show_and_the_limit_keeps_the_best() {
        let memory = change_memory(&PaletteMemory::default(), &MemoryChange::Hide { id: "app:mail".into() }, &utc());
        assert!(!ids(&find(apps(), "mail", &memory, true, 30)).contains(&"app:mail"));
        let many = (0..100).map(|i| row(&format!("r{i}"), &format!("Note {i}"), RowKind::Note)).collect();
        assert_eq!(ids(&find(many, "note", &memory, true, 3)), ["r0", "r1", "r2"]);
    }

    #[test]
    fn rows_made_from_the_text_merge_in_by_score_and_a_repeated_id_keeps_the_first() {
        let mut palette = Palette::default();
        palette.build([row("app:maps", "Maps", RowKind::App), row("app:maps", "Maps again", RowKind::App)]);
        assert_eq!((palette.len(), palette.find("app:maps").map(|r| r.title.as_str())), (1, Some("Maps")));
        let made = vec![PaletteRow { score: Some(50.0), ..row("q:calc", "42", RowKind::Calc) }];
        let memory = PaletteMemory::default();
        let found = palette.search("maps", made, RankContext { phone_here: true, memory: &memory, now: NOW, limit: 30 });
        assert_eq!(ids(&found), ["q:calc", "app:maps"]);
    }
}
