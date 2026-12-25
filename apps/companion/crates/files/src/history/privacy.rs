//! Sign-in codes never go into the notification history readable.
//!
//! CalmOS treats a one-time code as something that lives for minutes: the phone keeps the last one for
//! ten minutes and never the message, this computer copies it and wipes it from the clipboard again,
//! and the tray offers it for ten minutes. A history kept for a year must not turn those codes into a
//! list anyone at the computer can search, so before a notification is kept, every code in it is
//! replaced with dots and the entry is marked: the message stays findable ("Your bank code"), the code
//! does not.
//!
//! Two rules, both on this computer:
//! - codes the phone just sent as `otp` (it found them in an SMS) are hidden wherever they show, in any
//!   notification, for ten minutes;
//! - a text that announces a code ("OTP", "verification code", "<#>", "is your code", Hindi forms) has
//!   the code-like tokens near that cue hidden, the way the phone's OtpParser finds them, leaving
//!   amounts and account endings be.

use std::sync::LazyLock;

use calm_logic::textmatch::is_letter;
use calm_types::Millis;
use regex::Regex;

pub const CODE_MASK: &str = "••••••";

/// How long a code from the phone is looked for in new notifications, as the phone keeps it.
pub const CODE_FRESH_MS: Millis = 10 * 60_000;

/// Any case; `\b` and `\d` are ASCII's, as the phone and the Electron app have them.
fn pattern(text: &str) -> Regex {
    let text = text.replace(r"\b", r"(?-u:\b)").replace(r"\d", "[0-9]");
    Regex::new(&format!("(?i){text}")).expect("the pattern is right")
}

static STRONG_CUES: LazyLock<[Regex; 8]> = LazyLock::new(|| {
    [
        r"\bO\.?T\.?P\.?s?\b",
        r"\bone[\s-]*time[\s-]*(?:password|passcode|pass\s+code|pin|code)\b",
        r"\b(?:verification|verify|security|secret|login|log[\s-]?in|sign[\s-]?in|auth|authentication|authori[sz]ation|confirmation|activation|access|2fa|two[\s-]?factor)\s+(?:code|pin)\b",
        r"\bpass\s*code\b|\btemporary\s+password\b",
        r"\b(?:login|log\s*in|sign\s*in|secret)\s+pin\b",
        r"\b(?:use|enter)\s+(?:the\s+)?(?:code\s+)?\S+\s+to\s+(?:verify|log|sign|confirm|complete|continue|reset)",
        "<#>",
        r"ओटीपी|ओ\.टी\.पी|वन\s*टाइम\s*पासवर्ड|सत्यापन\s*कोड|गुप्त\s*कोड|पासकोड",
    ]
    .map(pattern)
});
static WEAK_CUES: LazyLock<Regex> = LazyLock::new(|| pattern(r"\bcodes?\b|कोड"));
const STRONG_REACH: usize = 120;
const WEAK_REACH: usize = 40;

/// "No OTP needed" announces no code.
static NONE_BEFORE: LazyLock<Regex> = LazyLock::new(|| pattern(r"\b(?:no|without)\s+$"));
static NONE_AFTER: LazyLock<Regex> = LazyLock::new(|| pattern(r"^[\s-]*(?:not\s+(?:required|needed)|free\b|less\b)"));

/// Words before "code" that make it something other than a sign-in code.
static NOT_A_CODE_WORDS: LazyLock<Regex> = LazyLock::new(|| {
    pattern(
        r"\b(?:promo|coupon|referral|refer|discount|voucher|gift|offer|reward|cashback|booking|tracking|order|product|item|postal|zip|area|std|country|ifsc|swift|branch|qr|bar|error|status|reason|response|plan|scheme|dress|hsn|invite)\b[^.]{0,20}$",
    )
});

/// Words right before a number that make it an amount, an account, a reference or a phone number.
static NOT_A_CODE_BEFORE: LazyLock<Regex> = LazyLock::new(|| {
    pattern(
        r"(?:\b(?:rs|inr|usd|eur|gbp|amt|amount|bal|balance|avl|limit|emi|a/c|ac|acct|account|card|ending(?:\s+(?:with|in))?|ends(?:\s+(?:with|in))?|no|number|ref|reference|txn|utr|rrn|order|id|awb|tracking|pnr|call|dial|helpline|care|toll[\s-]?free|ph|phone|mob|mobile|whatsapp|flight|train|seat|room|flat|x{2,})|[*₹$#])[\s.:#-]*$",
    )
});
static NOT_A_CODE_AFTER: LazyLock<Regex> = LazyLock::new(|| {
    pattern(
        r"^\s*(?:rs\b|inr\b|rupees|/-|mins?\b|minutes|hrs?\b|hours?\b|secs?\b|seconds|days?\b|months?\b|years?\b|kms?\b|kg\b|gb\b|mb\b|%|points|pts\b|am\b|pm\b)",
    )
});

/// A year after a month ("Dec 2026") is a date.
static YEAR: LazyLock<Regex> = LazyLock::new(|| pattern(r"^(?:19|20)\d\d$"));
static MONTH_BEFORE: LazyLock<Regex> =
    LazyLock::new(|| pattern(r"\b(?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\.?\s*,?\s*(?:\d{1,2}\s*,?\s*)?$"));

struct Cue {
    start: usize,
    end: usize,
    reach: usize,
}

fn cues_in(text: &str) -> Vec<Cue> {
    let strong = STRONG_CUES.iter().flat_map(|cue| cue.find_iter(text));
    let strong = strong.filter(|cue| !NONE_BEFORE.is_match(&text[..cue.start()]) && !NONE_AFTER.is_match(&text[cue.end()..]));
    let weak = WEAK_CUES.find_iter(text).filter(|cue| !NOT_A_CODE_WORDS.is_match(last_chars(&text[..cue.start()], 30)));
    let cue = |reach| move |found: regex::Match<'_>| Cue { start: found.start(), end: found.end(), reach };
    strong.map(cue(STRONG_REACH)).chain(weak.map(cue(WEAK_REACH))).collect()
}

fn last_chars(text: &str, count: usize) -> &str {
    text.char_indices().rev().nth(count - 1).map_or(text, |(at, _)| &text[at..])
}

/// How long the code token at the start of `text` is: "482913", "482-913", "482 913", "G-482913", or
/// a 4 to 8 character code of capital letters and at least two digits.
fn token_len(text: &str) -> Option<usize> {
    let bytes = text.as_bytes();
    let run = |from: usize, fits: fn(&u8) -> bool| bytes[from..].iter().take_while(|byte| fits(byte)).count();
    let prefix = run(0, u8::is_ascii_uppercase);
    if (1..=3).contains(&prefix) && bytes.get(prefix) == Some(&b'-') {
        let after = prefix + 1;
        if let Some(len) = bare_token_len(&text[after..]) {
            return Some(after + len);
        }
    }
    bare_token_len(text)
}

fn bare_token_len(text: &str) -> Option<usize> {
    let bytes = text.as_bytes();
    let digits = |from: usize| bytes[from..].iter().take_while(|byte| byte.is_ascii_digit()).count();
    // Not the start of a longer word or number.
    let ends = |end: usize| {
        let mut rest = text[end..].chars();
        let next = rest.next();
        let number = rest.next().is_some_and(|c| c.is_ascii_digit());
        next.is_none_or(|c| !(is_letter(c) || c.is_numeric() || matches!(c, '_' | '@') || number && ".,:/- ".contains(c)))
    };
    let first = digits(0);
    if (3..=4).contains(&first) && matches!(bytes.get(first), Some(b'-' | b' ')) {
        let second = digits(first + 1);
        let end = first + 1 + second;
        if (3..=4).contains(&second) && ends(end) {
            return Some(end);
        }
    }
    let mixed = bytes.iter().take_while(|byte| byte.is_ascii_uppercase() || byte.is_ascii_digit()).count();
    let digits_in = bytes[..mixed].iter().filter(|byte| byte.is_ascii_digit()).count();
    ((4..=8).contains(&mixed) && digits_in >= 2 && ends(mixed)).then_some(mixed)
}

/// Where the code-like tokens near a cue sit in `text`.
fn code_spans(text: &str) -> Vec<(usize, usize)> {
    let cues = cues_in(text);
    let mut spans = Vec::new();
    if cues.is_empty() {
        return spans;
    }
    let between = |start: usize, end: usize| text[start..end].chars().map(char::len_utf16).sum::<usize>();
    let distance = |cue: &Cue, start: usize, end: usize| {
        if end <= cue.start {
            between(end, cue.start)
        } else if start >= cue.end {
            between(cue.end, start)
        } else {
            0
        }
    };
    let (mut after, mut before) = (0, [None, None]);
    for (start, c) in text.char_indices() {
        let [earlier, last] = before;
        before = [last, Some(c)];
        let joined = |c: char| is_letter(c) || c.is_numeric() || ".,/*#₹$+@_-".contains(c);
        let in_number = last == Some(' ') && earlier.is_some_and(|c: char| c.is_ascii_digit());
        if start < after || !c.is_ascii_alphanumeric() || last.is_some_and(joined) || in_number {
            continue;
        }
        let Some(len) = token_len(&text[start..]) else { continue };
        let end = start + len;
        after = end;
        let near = cues.iter().any(|cue| distance(cue, start, end) <= cue.reach);
        let year = YEAR.is_match(&text[start..end]) && MONTH_BEFORE.is_match(&text[..start]);
        let other = NOT_A_CODE_BEFORE.is_match(last_chars(&text[..start], 24)) || NOT_A_CODE_AFTER.is_match(&text[end..]);
        if near && !year && !other {
            spans.push((start, end));
        }
    }
    spans
}

/// Codes to hide wherever they show.
pub struct KnownCodes(Option<Regex>);

impl KnownCodes {
    /// "482913" is also written "482 913" or "482-913"; all three are hidden.
    pub fn new<'a>(codes: impl IntoIterator<Item = &'a str>) -> Self {
        let mut forms = Vec::new();
        for code in codes {
            let plain: Vec<_> = code.chars().filter(|c| !c.is_whitespace() && *c != '-').collect();
            if plain.len() >= 3 {
                forms.push(regex::escape(code));
                forms.push(plain.iter().map(|c| regex::escape(&c.to_string())).collect::<Vec<_>>().join(r"[\s-]?"));
            }
        }
        let pattern = forms.join("|");
        Self((!forms.is_empty()).then(|| Regex::new(&pattern).ok()).flatten())
    }

    fn hide(&self, text: &str) -> Option<String> {
        let codes = self.0.as_ref()?;
        let part_of_word = |c: Option<char>| c.is_some_and(|c| is_letter(c) || c.is_numeric());
        let (mut out, mut kept, mut from) = (String::new(), 0, 0);
        while let Some(found) = codes.find_at(text, from) {
            if part_of_word(text[..found.start()].chars().next_back()) || part_of_word(text[found.end()..].chars().next()) {
                from = found.start() + text[found.start()..].chars().next().map_or(1, char::len_utf8);
                continue;
            }
            out += &text[kept..found.start()];
            out += CODE_MASK;
            (kept, from) = (found.end(), found.end());
        }
        (kept > 0).then(|| out + &text[kept..])
    }
}

pub struct Hidden {
    pub text: String,
    /// Whether anything was hidden.
    pub hid: bool,
}

/// `text` with every sign-in code in it replaced by [`CODE_MASK`]: the `known` codes the phone just
/// sent, and code-like tokens near a word that announces a code.
pub fn hide_codes(text: &str, known: &KnownCodes) -> Hidden {
    let masked = known.hide(text);
    let mut hid = masked.is_some();
    let mut text = masked.unwrap_or_else(|| text.to_owned());
    for (start, end) in code_spans(&text).into_iter().rev() {
        text.replace_range(start..end, CODE_MASK);
        hid = true;
    }
    Hidden { text, hid }
}

/// Codes the phone sent lately, kept in memory only and forgotten after [`CODE_FRESH_MS`].
#[derive(Default)]
pub struct RecentCodes(Vec<(String, Millis)>);

impl RecentCodes {
    pub fn add(&mut self, code: &str, now: Millis) {
        self.0.retain(|(had, _)| had != code);
        self.0.push((code.to_owned(), now));
    }

    pub fn known(&mut self, now: Millis) -> KnownCodes {
        self.0.retain(|(_, at)| now - at < CODE_FRESH_MS);
        KnownCodes::new(self.0.iter().map(|(code, _)| code.as_str()))
    }
}
