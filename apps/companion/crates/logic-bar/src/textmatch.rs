//! Folding, words and typo distance: how typed text is compared with everything the bar finds.

pub use calm_logic::textmatch::{fold, words};

/// The words of `text`, folded, each once.
pub(crate) fn distinct_words(text: &str) -> Vec<String> {
    let mut out: Vec<String> = Vec::new();
    for word in words(text) {
        if !out.contains(&word) {
            out.push(word);
        }
    }
    out
}

pub(crate) fn has_letter(word: &[char]) -> bool {
    word.iter().any(|c| c.is_alphabetic())
}

/// Typed text folded, with its spaces squeezed to one each.
pub(crate) fn squeeze(text: &str) -> String {
    fold(text).split_whitespace().collect::<Vec<_>>().join(" ")
}

/// At most the first `max` letters of `text`.
pub(crate) fn clip(text: &str, max: usize) -> &str {
    text.char_indices().nth(max).map_or(text, |(at, _)| &text[..at])
}

/// How far a typed word is from another, whole and from the best start of it.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Distance {
    pub whole: usize,
    pub start: usize,
}

/// Optimal string alignment (one swap of neighbours counts once), in rows kept between calls so
/// scoring thousands of words allocates nothing.
#[derive(Default)]
pub struct Typos {
    before: Vec<usize>,
    last: Vec<usize>,
    row: Vec<usize>,
}

impl Typos {
    /// The distances from `typed` to `word`, each past `max` as `max + 1`; None when both are.
    pub fn distance(&mut self, typed: &[char], word: &[char], max: usize) -> Option<Distance> {
        let n = typed.len();
        let m = word.len().min(n + max);
        for row in [&mut self.before, &mut self.last, &mut self.row] {
            if row.len() <= m {
                row.resize(m + 1, 0);
            }
        }
        for (j, cell) in self.last[..=m].iter_mut().enumerate() {
            *cell = j;
        }
        for i in 1..=n {
            self.row[0] = i;
            let mut least = i;
            let a = typed[i - 1];
            for j in 1..=m {
                let b = word[j - 1];
                let mut v = (self.last[j - 1] + usize::from(a != b)).min(self.last[j] + 1).min(self.row[j - 1] + 1);
                if i > 1 && j > 1 && a == word[j - 2] && typed[i - 2] == b {
                    v = v.min(self.before[j - 2] + 1);
                }
                self.row[j] = v;
                least = least.min(v);
            }
            if least > max {
                return None;
            }
            std::mem::swap(&mut self.before, &mut self.last);
            std::mem::swap(&mut self.last, &mut self.row);
        }
        let over = max + 1;
        let whole = if word.len() <= n + max { self.last[word.len()].min(over) } else { over };
        let from = n.saturating_sub(max).max(1);
        let start = self.last[..=m].iter().skip(from).min().map_or(over, |v| (*v).min(over));
        (whole <= max || start <= max).then_some(Distance { whole, start })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn accents_go_and_hindi_words_stay_whole() {
        assert_eq!(words("Café-Noir, ﬁnd 2"), ["cafe", "noir", "find", "2"]);
        assert_eq!(words("नमस्ते दोस्त"), ["नमस्ते", "दोस्त"]);
    }

    #[test]
    fn typos_are_counted_whole_and_from_the_start() {
        let distance = |a: &str, b: &str| Typos::default().distance(&a.chars().collect::<Vec<_>>(), &b.chars().collect::<Vec<_>>(), 2);
        assert_eq!(distance("flihgt", "flight").map(|d| d.whole), Some(1));
        assert_eq!(distance("instgr", "instagram").map(|d| (d.whole, d.start)), Some((3, 1)));
        assert_eq!(distance("zebra", "phone"), None);
    }
}
