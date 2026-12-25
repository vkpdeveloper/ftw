//! Text matching shared by the notification history and the bar's search.

use unicode_normalization::UnicodeNormalization;
use unicode_normalization::char::is_combining_mark;

/// Lowercase, compatibility forms folded and Latin accents dropped ("Café" is "cafe"). Other
/// scripts keep their marks, so Hindi words stay whole.
pub fn fold(text: &str) -> String {
    if text.is_ascii() {
        return text.to_ascii_lowercase();
    }
    text.nfkd().filter(|c| !matches!(c, '\u{300}'..='\u{36f}')).collect::<String>().to_lowercase()
}

/// Letters, numbers and the marks that belong to them.
pub fn is_word_char(c: char) -> bool {
    c.is_alphanumeric() || (!c.is_ascii() && is_combining_mark(c))
}

pub fn is_letter(c: char) -> bool {
    c.is_alphabetic() && !c.is_numeric() && (c.is_ascii() || !is_combining_mark(c))
}

/// The words of `text`, folded.
pub fn words(text: &str) -> Vec<String> {
    fold(text).split(|c| !is_word_char(c)).filter(|word| !word.is_empty()).map(str::to_owned).collect()
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Distance {
    /// To the whole of `b`.
    pub whole: usize,
    /// To the closest start of `b`, `prefix_len` characters long.
    pub prefix: usize,
    pub prefix_len: usize,
}

/// Optimal string alignment distance between `a` and `b`, and between `a` and any start of `b` at
/// least as long as `a` less `max`. Anything over `max` comes back as `max + 1`.
pub fn bounded_distance(a: &[char], b: &[char], max: usize) -> Distance {
    let n = a.len();
    let m = b.len().min(n + max);
    let over = max + 1;
    // Three rows: two back for transpositions.
    let mut before = vec![0; m + 1];
    let mut prev: Vec<usize> = (0..=m).collect();
    let mut cur = vec![0; m + 1];
    for i in 1..=n {
        cur[0] = i;
        let mut least = i;
        for j in 1..=m {
            let cost = usize::from(a[i - 1] != b[j - 1]);
            let mut v = (prev[j] + 1).min(cur[j - 1] + 1).min(prev[j - 1] + cost);
            if i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1] {
                v = v.min(before[j - 2] + 1);
            }
            cur[j] = v;
            least = least.min(v);
        }
        if least > max {
            return Distance { whole: over, prefix: over, prefix_len: 0 };
        }
        std::mem::swap(&mut before, &mut prev);
        std::mem::swap(&mut prev, &mut cur);
    }
    let whole = if b.len() <= n + max { prev[b.len()].min(over) } else { over };
    let mut prefix = over;
    let mut prefix_len = 0;
    for (j, &distance) in prev.iter().enumerate().skip(n.saturating_sub(max).max(1)) {
        if distance < prefix {
            prefix = distance;
            prefix_len = j;
        }
    }
    Distance { whole, prefix, prefix_len }
}

/// The order a person expects of names: by letter, then plain before accented, then lowercase first.
pub fn by_name(a: &str, b: &str) -> std::cmp::Ordering {
    fold(a).cmp(&fold(b)).then_with(|| a.to_lowercase().cmp(&b.to_lowercase())).then_with(|| b.cmp(a))
}

/// The first `max` UTF-16 units of `text`, the measure the phone and the Electron app cut by, without half a character.
pub fn utf16_prefix(text: &str, max: usize) -> &str {
    let mut units = 0;
    for (at, c) in text.char_indices() {
        units += c.len_utf16();
        if units > max {
            return &text[..at];
        }
    }
    text
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn folds_case_accents_and_compatibility_forms_but_keeps_other_scripts_whole() {
        assert_eq!(fold("Café"), "cafe");
        assert_eq!(fold("ﬁne Ｗｉｄｅ"), "fine wide");
        assert_eq!(words("Hello, wörld! 42"), ["hello", "world", "42"]);
        assert_eq!(words("नमस्ते दुनिया"), ["नमस्ते", "दुनिया"]);
    }

    #[test]
    fn distances_count_swaps_once_and_stop_at_the_limit() {
        let d = |a: &str, b: &str, max| bounded_distance(&a.chars().collect::<Vec<_>>(), &b.chars().collect::<Vec<_>>(), max);
        assert_eq!(d("abcd", "abdc", 2).whole, 1);
        assert_eq!(d("invoce", "invoice", 1).whole, 1);
        assert_eq!(d("kitten", "sitting", 2), Distance { whole: 3, prefix: 2, prefix_len: 6 });
        assert_eq!(d("meet", "meeting", 1), Distance { whole: 2, prefix: 0, prefix_len: 4 });
        assert_eq!(d("abcd", "wxyz", 1), Distance { whole: 2, prefix: 2, prefix_len: 0 });
    }

    #[test]
    fn names_sort_as_a_person_reads_them() {
        let mut names = ["zoom", "Éclair", "eclair", "Zoom", "Amazon", "bank"];
        names.sort_by(|a, b| by_name(a, b));
        assert_eq!(names, ["Amazon", "bank", "eclair", "Éclair", "zoom", "Zoom"]);
    }

    #[test]
    fn cuts_by_utf16_units_without_half_a_character() {
        assert_eq!(utf16_prefix("ab😀c", 3), "ab");
        assert_eq!(utf16_prefix("ab😀c", 4), "ab😀");
        assert_eq!(utf16_prefix("abc", 9), "abc");
    }
}
