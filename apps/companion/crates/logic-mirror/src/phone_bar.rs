//! What the phone says its own status bar shows (`screen.statusBar`), read field by field so one bad
//! one never costs the rest, with every app icon sent so far.

use std::collections::{BTreeMap, HashMap};
use std::hash::Hash;

use calm_types::protocol::{Ringer, ScreenStatusBar};
use serde_json::Value;

use crate::util::{flag, number, round, text};

/// The phone's status bar as the window keeps it.
pub type PhoneBar = ScreenStatusBar;

/// Only these characters, `1..=most` of them.
fn plain(text: &str, most: usize, also: &str) -> bool {
    (1..=most).contains(&text.len()) && text.chars().all(|c| c.is_ascii_alphanumeric() || also.contains(c))
}

fn is_package(name: &str) -> bool {
    plain(name, 200, "_.")
}

fn is_png(base64: &str) -> bool {
    let body = base64.strip_suffix("==").or_else(|| base64.strip_suffix('=')).unwrap_or(base64);
    base64.len() <= 64_000 && plain(body, 64_000, "+/")
}

/// Reads a `screen.statusBar`: unknown fields and wrong types are left out. `None` when it is not an
/// object. The window puts it through [`keep_icons`].
pub fn parse_phone_bar(message: &Value) -> Option<PhoneBar> {
    message.as_object()?;
    let level = |key| number(message, key).map(|v| round(v).clamp(0.0, 4.0) as i32);
    let words = |key, most, also| text(message, key).filter(|t| plain(t, most, also)).map(str::to_owned);
    let apps = message.get("apps").and_then(Value::as_array);
    let icons: BTreeMap<_, _> = message
        .get("icons")
        .and_then(Value::as_object)
        .into_iter()
        .flatten()
        .filter_map(|(pkg, png)| Some((pkg, png.as_str()?)))
        .filter(|(pkg, png)| is_package(pkg) && is_png(png))
        .map(|(pkg, png)| (pkg.clone(), png.to_owned()))
        .collect();
    Some(PhoneBar {
        h24: flag(message, "h24"),
        zone: words("zone", 64, "_+-/"),
        offset: number(message, "offset").filter(|v| v.abs() <= 18.0 * 60.0).map(|v| round(v) as i32),
        battery: number(message, "battery").map(|v| round(v).clamp(0.0, 100.0) as i32),
        charging: flag(message, "charging"),
        ringer: text(message, "ringer").and_then(Ringer::parse),
        dnd: flag(message, "dnd"),
        wifi: flag(message, "wifi"),
        wifi_level: level("wifiLevel"),
        cell: level("cell"),
        cell_type: words("cellType", 5, "+"),
        data: flag(message, "data"),
        no_sim: flag(message, "noSim"),
        airplane: flag(message, "airplane"),
        bluetooth: flag(message, "bluetooth"),
        bt_connected: flag(message, "btConnected"),
        vpn: flag(message, "vpn"),
        alarm: flag(message, "alarm"),
        apps: apps.map(|apps| apps.iter().filter_map(Value::as_str).filter(|p| is_package(p)).take(8).map(str::to_owned).collect()),
        icons: (!icons.is_empty()).then_some(icons),
    })
}

/// The new bar with the icons of the one before it: the phone sends each app's icon only once, so all
/// are kept for the whole share and dropped when it ends.
pub fn keep_icons(mut bar: PhoneBar, previous: Option<PhoneBar>) -> PhoneBar {
    if let Some(mut icons) = previous.and_then(|p| p.icons) {
        icons.extend(bar.icons.take().into_iter().flatten());
        bar.icons = Some(icons);
    }
    bar
}

/// Bars from a phone whose share is still being set up: it sends its first one as soon as its reply
/// to `screen.start` or `screen.resume` is out, so that can come in before the share is taken here.
/// `P` names a session with a phone; bars from one with no request waiting are not kept.
#[derive(Clone, Debug)]
pub struct EarlyBars<P> {
    waiting: HashMap<P, (usize, Option<PhoneBar>)>,
}

impl<P> Default for EarlyBars<P> {
    fn default() -> Self {
        Self { waiting: HashMap::new() }
    }
}

impl<P: Eq + Hash> EarlyBars<P> {
    /// A share request to `peer` went out.
    pub fn wait(&mut self, peer: P) {
        self.waiting.entry(peer).or_default().0 += 1;
    }

    /// Keeps a bar from `peer` when a share request to it waits. True when it did.
    pub fn keep(&mut self, peer: &P, message: &Value) -> bool {
        let Some((_, bar)) = self.waiting.get_mut(peer) else { return false };
        if let Some(next) = parse_phone_bar(message) {
            *bar = Some(keep_icons(next, bar.take()));
        }
        true
    }

    /// The share on `peer` was taken: what came early, to show now.
    pub fn take(&mut self, peer: &P) -> Option<PhoneBar> {
        self.waiting.get_mut(peer)?.1.take()
    }

    /// A share request to `peer` ended, taken or not. Once none waits, its bar is dropped.
    pub fn done(&mut self, peer: &P) {
        if let Some((requests, _)) = self.waiting.get_mut(peer) {
            *requests -= 1;
            if *requests == 0 {
                self.waiting.remove(peer);
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;

    fn bar(message: Value) -> PhoneBar {
        parse_phone_bar(&message).unwrap()
    }

    fn icons(bar: &PhoneBar) -> Vec<(&str, &str)> {
        bar.icons.iter().flatten().map(|(pkg, png)| (pkg.as_str(), png.as_str())).collect()
    }

    #[test]
    fn known_fields_of_the_right_type_are_kept() {
        let read = bar(json!({
            "h24": true, "zone": "Asia/Kolkata", "offset": 330, "battery": 87.4, "charging": "yes", "ringer": "vibrate",
            "wifi": true, "wifiLevel": 7, "cell": -2, "cellType": "5G", "data": false,
            "apps": ["com.whatsapp", 42, "bad pkg!"],
            "icons": { "com.whatsapp": "iVBORw0KGgo=", "x y": "abc", "com.b": "<svg>", "com.c": "==" },
            "extra": 1,
        }));
        let expected = PhoneBar {
            h24: Some(true),
            zone: Some("Asia/Kolkata".into()),
            offset: Some(330),
            battery: Some(87),
            ringer: Some(Ringer::Vibrate),
            wifi: Some(true),
            wifi_level: Some(4),
            cell: Some(0),
            cell_type: Some("5G".into()),
            data: Some(false),
            apps: Some(vec!["com.whatsapp".into()]),
            icons: Some([("com.whatsapp".into(), "iVBORw0KGgo=".into())].into()),
            ..bar(json!({}))
        };
        assert_eq!(read, expected);
        let odd = bar(json!({ "offset": 5000, "wifiLevel": 2.6, "cell": "3", "cellType": "LTE Advanced", "zone": "no zone" }));
        assert_eq!(odd, PhoneBar { wifi_level: Some(3), ..bar(json!({})) });
        assert_eq!(parse_phone_bar(&json!(null)), None);
        assert_eq!(parse_phone_bar(&json!("x")), None);
    }

    #[test]
    fn icons_sent_before_are_kept_as_each_comes_once() {
        let first = bar(json!({ "icons": { "a.b": "AAAA" } }));
        let second = keep_icons(bar(json!({ "icons": { "c.d": "BBBB" } })), Some(first));
        assert_eq!(icons(&second), [("a.b", "AAAA"), ("c.d", "BBBB")]);
        // A newer icon wins, and a bar with none keeps them all.
        let third = keep_icons(bar(json!({ "icons": { "a.b": "CCCC" } })), Some(second));
        assert_eq!(icons(&keep_icons(bar(json!({})), Some(third))), [("a.b", "CCCC"), ("c.d", "BBBB")]);
    }

    #[test]
    fn a_bar_that_comes_before_the_share_is_taken_shows_once_it_is() {
        let mut early = EarlyBars::default();
        assert!(!early.keep(&"phone", &json!({ "battery": 50 })));
        early.wait("phone");
        assert!(!early.keep(&"other", &json!({ "battery": 50 })));
        assert!(early.keep(&"phone", &json!({ "battery": 50, "icons": { "a.b": "AAAA" } })));
        assert!(early.keep(&"phone", &json!({ "battery": 51, "icons": { "c.d": "BBBB" } })));
        // Junk keeps what came before.
        early.keep(&"phone", &json!("junk"));
        let taken = early.take(&"phone").unwrap();
        assert_eq!((taken.battery, icons(&taken).len()), (Some(51), 2));
        assert_eq!(early.take(&"phone"), None);
        early.done(&"phone");
        assert!(!early.keep(&"phone", &json!({ "battery": 52 })));
    }

    #[test]
    fn early_bars_last_as_long_as_a_request_waits() {
        let mut early = EarlyBars::default();
        early.wait("a");
        early.wait("a");
        early.wait("b");
        early.keep(&"a", &json!({ "battery": 10 }));
        early.keep(&"b", &json!({ "battery": 90 }));
        early.done(&"a");
        assert_eq!(early.take(&"a").unwrap().battery, Some(10));
        early.keep(&"a", &json!({ "battery": 11 }));
        early.done(&"a");
        // A request that failed drops what came early; a later one starts clean.
        early.wait("a");
        assert_eq!(early.take(&"a"), None);
        assert_eq!(early.take(&"b").unwrap().battery, Some(90));
    }
}
