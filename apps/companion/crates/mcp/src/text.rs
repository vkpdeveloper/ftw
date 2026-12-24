//! Text as the phone app and agents have always seen it: JavaScript's spaces, numbers and quotes.

use calm_logic::textmatch::utf16_prefix;
use serde_json::{Value, json};

pub(crate) type Fields = serde_json::Map<String, Value>;

/// What `\s` matches in JavaScript.
pub(crate) fn is_space(c: char) -> bool {
    (c.is_whitespace() && c != '\u{85}') || c == '\u{feff}'
}

/// One line, single spaces, none at the ends.
pub(crate) fn squash(text: &str) -> String {
    text.split(is_space).filter(|word| !word.is_empty()).collect::<Vec<_>>().join(" ")
}

pub(crate) fn trim(text: &str) -> &str {
    text.trim_matches(is_space)
}

pub(crate) fn quoted(text: &str) -> String {
    Value::from(text).to_string()
}

pub(crate) fn curly(text: &str) -> String {
    format!("“{text}”")
}

/// At most `max` characters, the last a "…" when it was cut.
pub(crate) fn short(text: &str, max: usize) -> String {
    let clean = squash(text);
    if clean.chars().count() <= max {
        return clean;
    }
    clean.chars().take(max - 1).chain(['…']).collect()
}

/// `text` cut to `max` UTF-16 units, the last a "…" when it was cut.
pub(crate) fn clipped(text: &str, max: usize) -> String {
    if units(text) <= max { text.to_owned() } else { format!("{}…", utf16_prefix(text, max - 1)) }
}

/// Length in UTF-16 units, as every limit an agent is told counts.
pub(crate) fn units(text: &str) -> usize {
    text.encode_utf16().count()
}

/// A number as JavaScript writes it.
pub(crate) fn number_text(value: f64) -> String {
    if value != 0.0 && value.abs() < 1e-6 { format!("{value:e}") } else { format!("{}", value + 0.0) }
}

/// A number for the wire: whole ones as integers, which is how the phone reads them.
pub(crate) fn number(value: f64) -> Value {
    #[expect(clippy::cast_possible_truncation, reason = "checked to be whole and in range")]
    if value.fract() == 0.0 && value.abs() < 9e15 { json!(value as i64) } else { json!(value) }
}

/// JavaScript's `Math.round`: halves go up.
#[expect(clippy::cast_possible_truncation, reason = "screen sizes, times and counts")]
pub(crate) fn round(value: f64) -> i64 {
    (value + 0.5).floor() as i64
}

pub(crate) fn encode_component(text: &str) -> String {
    use std::fmt::Write;
    let mut out = String::with_capacity(text.len());
    for byte in text.bytes() {
        if byte.is_ascii_alphanumeric() || b"-_.!~*'()".contains(&byte) {
            out.push(char::from(byte));
        } else {
            let _ = write!(out, "%{byte:02X}");
        }
    }
    out
}

/// Reads the phone's answers and the agent's checked arguments, where any field may be missing or odd.
pub(crate) trait Read {
    fn text(&self, key: &str) -> Option<&str>;
    fn num(&self, key: &str) -> Option<f64>;
    /// `true`, and nothing else.
    fn is(&self, key: &str) -> bool;
    fn flag(&self, key: &str) -> Option<bool>;
    fn items(&self, key: &str) -> Vec<&Fields>;
    fn fields(&self, key: &str) -> Option<&Fields>;
    /// Text, or a number as text, or nothing.
    fn said(&self, key: &str) -> String;
    /// The number, or 0.
    fn count(&self, key: &str) -> f64;
}

impl Read for Fields {
    fn text(&self, key: &str) -> Option<&str> {
        self.get(key)?.as_str()
    }

    fn num(&self, key: &str) -> Option<f64> {
        self.get(key)?.as_f64()
    }

    fn is(&self, key: &str) -> bool {
        self.flag(key) == Some(true)
    }

    fn flag(&self, key: &str) -> Option<bool> {
        self.get(key)?.as_bool()
    }

    fn items(&self, key: &str) -> Vec<&Fields> {
        self.get(key).and_then(Value::as_array).map(|list| list.iter().filter_map(Value::as_object).collect()).unwrap_or_default()
    }

    fn fields(&self, key: &str) -> Option<&Fields> {
        self.get(key)?.as_object()
    }

    fn said(&self, key: &str) -> String {
        match self.get(key) {
            Some(Value::String(text)) => text.clone(),
            Some(Value::Number(n)) => n.as_f64().map(number_text).unwrap_or_default(),
            _ => String::new(),
        }
    }

    fn count(&self, key: &str) -> f64 {
        self.num(key).unwrap_or(0.0)
    }
}

/// The object a `json!` literal makes.
pub(crate) fn fields(value: Value) -> Fields {
    match value {
        Value::Object(fields) => fields,
        _ => Fields::new(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn numbers_read_as_javascript_writes_them() {
        for (value, text) in [(3.0, "3"), (-0.0, "0"), (0.5, "0.5"), (1.2e-7, "1.2e-7"), (12.3456, "12.3456")] {
            assert_eq!(number_text(value), text);
        }
        assert_eq!(number(300.0).to_string(), "300");
        assert_eq!((round(2.5), round(-2.5)), (3, -2));
    }

    #[test]
    fn long_text_ends_in_an_ellipsis_within_its_limit() {
        assert_eq!(short(" a \n b ", 9), "a b");
        assert_eq!(short("abcdef", 4), "abc…");
        assert_eq!(clipped("ab😀cd", 4), "ab…");
    }

    #[test]
    fn link_parts_are_escaped_as_browsers_do() {
        assert_eq!(encode_component("what is 2+2 (é)"), "what%20is%202%2B2%20(%C3%A9)");
    }
}
