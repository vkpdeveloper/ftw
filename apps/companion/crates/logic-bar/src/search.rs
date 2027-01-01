//! A search the bar asks while typing (the phone's files, the notification history): only after a
//! few characters and a short pause, and only the answer to what is typed now lands. The window owns
//! the timer; this says what to ask and whether an answer still counts.

use std::collections::HashSet;
use std::sync::Arc;

use crate::row::PaletteRow;

#[derive(Clone, Debug)]
pub struct LatestAsk {
    /// Fewer typed characters than this ask nothing.
    min_chars: usize,
    seq: u64,
}

/// A search to send once typing has paused, if [`LatestAsk::is_current`] still says so then, and
/// again before its answer lands.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Ask {
    /// The text exactly as typed: the phone's files are kept with it ([`crate::bar::Found`]).
    pub text: String,
    pub query: String,
    seq: u64,
}

impl LatestAsk {
    pub fn new(min_chars: usize) -> Self {
        Self { min_chars, seq: 0 }
    }

    /// The text changed: what was waiting or asked before no longer lands.
    pub fn typed(&mut self, text: &str) -> Option<Ask> {
        self.seq += 1;
        let query = text.trim();
        (query.chars().count() >= self.min_chars).then(|| Ask { text: text.to_owned(), query: query.to_owned(), seq: self.seq })
    }

    /// Nothing waiting or asked lands any more (the bar hid).
    pub fn cancel(&mut self) {
        self.seq += 1;
    }

    pub fn is_current(&self, ask: &Ask) -> bool {
        ask.seq == self.seq
    }
}

/// Rows that landed later, below the ones on screen, each id once.
pub fn merge_below(mut shown: Vec<Arc<PaletteRow>>, later: Vec<Arc<PaletteRow>>) -> Vec<Arc<PaletteRow>> {
    let mut seen: HashSet<String> = shown.iter().map(|r| r.id.clone()).collect();
    shown.extend(later.into_iter().filter(|row| seen.insert(row.id.clone())));
    shown
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::row::{Glyph, RowKind};

    #[test]
    fn only_the_latest_text_is_asked_and_lands() {
        let mut search = LatestAsk::new(2);
        assert_eq!(search.typed("i"), None);
        let first = search.typed("inv").unwrap();
        assert!(search.is_current(&first));
        let second = search.typed("invoice ").unwrap();
        assert_eq!((second.text.as_str(), second.query.as_str()), ("invoice ", "invoice"));
        assert!(!search.is_current(&first) && search.is_current(&second));
        search.cancel();
        assert!(!search.is_current(&second));
    }

    #[test]
    fn rows_that_land_go_below_the_ones_shown_each_once() {
        let rows = |ids: &[&str]| ids.iter().map(|id| Arc::new(PaletteRow::new(*id, RowKind::File, *id, Glyph::File))).collect::<Vec<_>>();
        let merged = merge_below(rows(&["a", "b"]), rows(&["b", "c", "c"]));
        assert_eq!(merged.iter().map(|r| r.id.as_str()).collect::<Vec<_>>(), ["a", "b", "c"]);
    }
}
