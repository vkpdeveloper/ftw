//! Small helpers the modules share.

use serde_json::Value;

/// Half up, as the phone and the Electron app round, so both sides land on the same pixel.
pub(crate) fn round(value: f64) -> f64 {
    (value + 0.5).floor()
}

/// "12.4": ties go up, as `toFixed` mostly does and Rust's own formatting does not.
pub(crate) fn one_decimal(value: f64) -> String {
    format!("{:.1}", round(value * 10.0) / 10.0)
}

pub(crate) fn number(map: &Value, key: &str) -> Option<f64> {
    map.get(key).and_then(Value::as_f64).filter(|v| v.is_finite())
}

pub(crate) fn flag(map: &Value, key: &str) -> Option<bool> {
    map.get(key).and_then(Value::as_bool)
}

pub(crate) fn text<'a>(map: &'a Value, key: &str) -> Option<&'a str> {
    map.get(key).and_then(Value::as_str)
}

/// This computer's local calendar time, passed in by whoever holds the clock.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct LocalTime {
    pub year: i32,
    pub month: u32,
    pub day: u32,
    pub hour: u32,
    pub minute: u32,
    pub second: u32,
}

impl LocalTime {
    /// "2026-12-12 at 14.03.22": sorts by time, with no characters a file name can't hold.
    pub(crate) fn file_stamp(self) -> String {
        let Self { year, month, day, hour, minute, second } = self;
        format!("{year}-{month:02}-{day:02} at {hour:02}.{minute:02}.{second:02}")
    }
}
