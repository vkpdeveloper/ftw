//! Anonymous usage stats, sent to the same PostHog project as the phone. Every event goes through
//! [`Usage::track`]; nothing else talks to PostHog.
//!
//! Privacy rules:
//! - Properties are ids from fixed lists, counts and durations, plus the app version, OS and CPU
//!   arch. Never message text, contact names or numbers, file names or paths, photos, notification or
//!   clipboard text, app names, or the phone's or computer's name. [`allowed`] drops any other key and
//!   any value that is not a short id or a number.
//! - `$geoip_disable` on every event, no person profiles.
//! - On by default. Off on this computer, or off on any paired phone, and nothing is sent, not even
//!   queued events: each event goes out on its own.
//!
//! One person across devices: until a phone tells us its id, events use a random id made on this
//! computer. When a phone with Share anonymous usage on sends its id (in `hello`), this computer
//! aliases its own id to it once, so the events from before pairing join the same person, then sends
//! everything under the phone's id. Every event says `platform: "desktop"`, the phone's say `android`.

use std::collections::{BTreeMap, HashMap};

use calm_logic::time::Local;
use calm_types::Millis;
use calm_types::bridge::{PathKind, UsageFeature};
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value, json};

use crate::settings::random_hex;

/// The phone's project (app/build.gradle). A public key that can only send events.
pub const POSTHOG_KEY: &str = "phc_znSpaWKL6qC7Y4oSRyHw5eyBBfef4G2a7h9bEiMC8mo7";
pub const POSTHOG_HOST: &str = "https://us.i.posthog.com";

const OPEN_GAP_MS: Millis = 30 * 60_000;
/// The same feature from the same place counts once in this window.
const REPEAT_GAP_MS: Millis = 5 * 60_000;

macro_rules! ids {
    ($($(#[$m:meta])* pub enum $name:ident { $($v:ident = $s:literal),* $(,)? })*) => {$(
        $(#[$m])*
        #[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
        pub enum $name { $($v),* }
        impl $name {
            pub const fn as_str(self) -> &'static str { match self { $(Self::$v => $s),* } }
        }
    )*};
}

ids! {
    /// Where a feature was reached from: a window, the tray, the global shortcut, the other device, or a
    /// file manager or browser menu.
    pub enum UsageSource {
        Main = "main", Bar = "bar", Call = "call", Mirror = "mirror", Camera = "camera", Banner = "banner", Tray = "tray",
        Shortcut = "shortcut", Phone = "phone", Computer = "computer", Drop = "drop", Menu = "menu",
    }
    pub enum PairFailReason {
        Cancelled = "cancelled", NotOpen = "not_open", Unreachable = "unreachable", Declined = "declined", Timeout = "timeout",
        Closed = "closed", Other = "other",
    }
    pub enum ErrorKind { RequestFailed = "request_failed", NoKeyring = "no_keyring" }
}

#[derive(Clone, Debug, PartialEq)]
pub enum UsageEvent {
    /// The main window was shown.
    AppOpened,
    /// Once per local day while CalmOS runs.
    DailyActive,
    PairingStarted,
    PairingFinished,
    PairingFailed(PairFailReason),
    PhoneConnected(PathKind),
    PhoneDisconnected {
        minutes: u64,
    },
    FeatureUsed(UsageFeature, UsageSource),
    Error {
        kind: ErrorKind,
        code: Option<String>,
        /// A protocol message type.
        request: Option<String>,
    },
}

impl UsageEvent {
    fn name(&self) -> &'static str {
        match self {
            Self::AppOpened => "app_opened",
            Self::DailyActive => "daily_active",
            Self::PairingStarted => "pairing_started",
            Self::PairingFinished => "pairing_finished",
            Self::PairingFailed(_) => "pairing_failed",
            Self::PhoneConnected(_) => "phone_connected",
            Self::PhoneDisconnected { .. } => "phone_disconnected",
            Self::FeatureUsed(..) => "feature_used",
            Self::Error { .. } => "error",
        }
    }

    fn properties(&self) -> Value {
        match self {
            Self::PairingFailed(reason) => json!({ "reason": reason.as_str() }),
            Self::PhoneConnected(path) => json!({ "path": path }),
            Self::PhoneDisconnected { minutes } => json!({ "minutes": minutes }),
            Self::FeatureUsed(feature, source) => json!({ "feature": feature, "source": source.as_str() }),
            Self::Error { kind, code, request } => json!({ "kind": kind.as_str(), "code": code, "request": request }),
            Self::AppOpened | Self::DailyActive | Self::PairingStarted | Self::PairingFinished => json!({}),
        }
    }
}

const PROPERTY_KEYS: [&str; 14] = [
    "feature",
    "source",
    "reason",
    "path",
    "minutes",
    "kind",
    "code",
    "request",
    "platform",
    "app_version",
    "os",
    "arch",
    "$geoip_disable",
    "$process_person_profile",
];

/// Ids and versions only: no spaces, slashes or anything long enough to carry text.
fn is_short_id(value: &str) -> bool {
    (1..=40).contains(&value.len()) && value.bytes().all(|b| b.is_ascii_alphanumeric() || matches!(b, b'_' | b'.' | b'-'))
}

/// A PostHog anonymous id: a UUID or similar, nothing else.
fn is_distinct_id(id: &str) -> bool {
    (8..=64).contains(&id.len()) && id.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-')
}

/// Drops any key we do not own and any value that could carry content.
pub fn allowed(properties: Value) -> Map<String, Value> {
    let Value::Object(mut properties) = properties else { return Map::new() };
    properties.retain(|key, value| {
        PROPERTY_KEYS.contains(&key.as_str())
            && match value {
                Value::Bool(_) | Value::Number(_) => true,
                Value::String(text) => is_short_id(text),
                _ => false,
            }
    });
    properties
}

/// What a phone said in its hello: its switch, and its id while the switch is on.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PhoneUsage {
    pub share: bool,
    pub id: Option<String>,
}

/// The phone's usage fields from a hello, or `None` when it sent none (an older phone).
pub fn phone_usage_of(hello: &Value) -> Option<PhoneUsage> {
    let usage = hello.get("usage")?;
    let share = usage.get("share")?.as_bool()?;
    let id = usage.get("id").and_then(Value::as_str).filter(|id| share && is_distinct_id(id));
    Some(PhoneUsage { share, id: id.map(Into::into) })
}

/// Kept in usage.json. App state only, never sent.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct UsageFile {
    /// Made on first run; the id before any phone.
    pub local_id: String,
    /// Who events are sent as: `local_id`, then the latest phone's id.
    #[serde(default)]
    pub distinct_id: String,
    /// The latest id a phone sent. Adopted on the next event that may be sent.
    #[serde(default)]
    pub phone_id: Option<String>,
    /// True once `local_id` was aliased to a phone's id. PostHog takes an id as an alias only once.
    #[serde(default)]
    pub aliased: bool,
    /// Each paired phone's switch, by phone fingerprint.
    #[serde(default)]
    pub phones: BTreeMap<String, bool>,
    #[serde(default)]
    pub last_open_at: Millis,
    #[serde(default)]
    pub last_active_day: String,
}

impl UsageFile {
    pub fn fresh() -> Self {
        // A random (version 4) UUID.
        let hex = random_hex(16);
        let variant = ['8', '9', 'a', 'b'][usize::from(hex.as_bytes()[16]) % 4];
        let local_id = format!("{}-{}-4{}-{variant}{}-{}", &hex[..8], &hex[8..12], &hex[13..16], &hex[17..20], &hex[20..]);
        Self {
            distinct_id: local_id.clone(),
            local_id,
            phone_id: None,
            aliased: false,
            phones: BTreeMap::new(),
            last_open_at: 0,
            last_active_day: String::new(),
        }
    }

    /// Reads usage.json; a missing or broken one starts over with a new id.
    pub fn read(text: Option<&str>) -> Self {
        let Some(mut file) = text.and_then(|text| serde_json::from_str::<Self>(text).ok()) else { return Self::fresh() };
        if file.distinct_id.is_empty() {
            file.distinct_id.clone_from(&file.local_id);
        }
        file
    }
}

/// Where events go, and where the file is kept. Send each event at once, so turning the switch off
/// leaves nothing queued to go out later.
pub trait UsageSink {
    fn capture(&mut self, distinct_id: &str, event: &'static str, properties: Map<String, Value>);
    fn alias(&mut self, distinct_id: &str, alias: &str);
    fn save(&mut self, file: &UsageFile);
}

/// This app and computer, said with every event.
#[derive(Clone, Debug)]
pub struct UsageBase {
    pub app_version: String,
    pub os: String,
    pub arch: String,
}

pub struct Usage<S> {
    pub sink: S,
    file: UsageFile,
    base: UsageBase,
    /// This computer's own switch (Share anonymous usage). Off also where nothing may be sent, such as a
    /// development build.
    pub switch_on: bool,
    last_use: HashMap<(UsageFeature, UsageSource), Millis>,
}

impl<S: UsageSink> Usage<S> {
    pub fn new(sink: S, file: UsageFile, base: UsageBase, switch_on: bool) -> Self {
        Self { sink, file, base, switch_on, last_use: HashMap::new() }
    }

    /// On here, and no paired phone has its switch off.
    pub fn enabled(&self) -> bool {
        self.switch_on && !self.phone_off()
    }

    pub fn phone_off(&self) -> bool {
        self.file.phones.values().any(|on| !on)
    }

    /// A phone's hello. Without usage fields (an older phone) nothing changes.
    pub fn phone_said(&mut self, fingerprint: &str, usage: Option<PhoneUsage>) {
        let Some(usage) = usage else { return };
        self.file.phones.insert(fingerprint.into(), usage.share);
        self.file.phone_id = usage.id.or(self.file.phone_id.take());
        self.sink.save(&self.file);
    }

    /// An unpaired phone's switch no longer counts. The id stays: it is still the same person.
    pub fn phone_forgotten(&mut self, fingerprint: &str) {
        if self.file.phones.remove(fingerprint).is_some() {
            self.sink.save(&self.file);
        }
    }

    pub fn track(&mut self, event: UsageEvent, now: Millis) {
        if !self.enabled() {
            return;
        }
        if let UsageEvent::FeatureUsed(feature, source) = event {
            let last = self.last_use.get(&(feature, source));
            if last.is_some_and(|last| now - last < REPEAT_GAP_MS) {
                return;
            }
            self.last_use.insert((feature, source), now);
        }
        self.adopt_phone_id();
        let mut properties = allowed(event.properties());
        properties.extend(allowed(json!({
            "platform": "desktop",
            "app_version": self.base.app_version,
            "os": self.base.os,
            "arch": self.base.arch,
            "$geoip_disable": true,
            "$process_person_profile": false,
        })));
        self.sink.capture(&self.file.distinct_id, event.name(), properties);
    }

    /// The main window came up.
    pub fn opened(&mut self, now: Millis) {
        if self.enabled() && now - self.file.last_open_at >= OPEN_GAP_MS {
            self.file.last_open_at = now;
            self.sink.save(&self.file);
            self.track(UsageEvent::AppOpened, now);
        }
    }

    /// Call at launch and every hour or so.
    pub fn tick(&mut self, now: Millis, local: &Local) {
        let today = local.date(now).to_string();
        if self.enabled() && self.file.last_active_day != today {
            self.file.last_active_day = today;
            self.sink.save(&self.file);
            self.track(UsageEvent::DailyActive, now);
        }
    }

    /// Moves to the phone's id. The first time, the local id is aliased to it so PostHog merges this
    /// computer's earlier events into the phone's person. Later phones (rare: a second phone, or a
    /// reinstall) are switched to without an alias, because an id can only be merged away once.
    fn adopt_phone_id(&mut self) {
        let Some(target) = self.file.phone_id.clone().filter(|id| *id != self.file.distinct_id) else { return };
        if !self.file.aliased {
            self.sink.alias(&target, &self.file.local_id);
        }
        self.file.distinct_id = target;
        self.file.aliased = true;
        self.sink.save(&self.file);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use UsageEvent::*;
    use calm_logic::time::{fix, local};

    const PHONE_ID: &str = "019a6f2e-1c2b-7d3e-8f40-123456789abc";
    const NOW: Millis = 1_794_000_000_000;

    #[derive(Default)]
    struct Recorder {
        /// The id each event went out under, and the event, or `alias <id>`.
        sent: Vec<(String, String)>,
        last: Map<String, Value>,
        saved: Option<UsageFile>,
    }

    impl UsageSink for Recorder {
        fn capture(&mut self, id: &str, event: &'static str, properties: Map<String, Value>) {
            self.sent.push((id.into(), event.into()));
            self.last = properties;
        }
        fn alias(&mut self, id: &str, alias: &str) {
            self.sent.push((id.into(), format!("alias {alias}")));
        }
        fn save(&mut self, file: &UsageFile) {
            self.saved = Some(file.clone());
        }
    }

    fn usage(file: UsageFile) -> Usage<Recorder> {
        let base = UsageBase { app_version: "0.1.0".into(), os: "macos".into(), arch: "arm64".into() };
        Usage::new(Recorder::default(), file, base, true)
    }

    fn sharing(id: &str) -> Option<PhoneUsage> {
        Some(PhoneUsage { share: true, id: Some(id.into()) })
    }

    const OFF: Option<PhoneUsage> = Some(PhoneUsage { share: false, id: None });

    fn sent(usage: &Usage<Recorder>) -> Vec<(&str, &str)> {
        usage.sink.sent.iter().map(|(id, event)| (id.as_str(), event.as_str())).collect()
    }

    #[test]
    fn events_move_to_the_phones_id_after_one_alias_that_survives_a_restart() {
        let file = UsageFile::fresh();
        let id = file.local_id.clone();
        let mut first = usage(file);
        first.track(PairingStarted, NOW);
        // An older phone says nothing, and changes nothing.
        first.phone_said("a", phone_usage_of(&json!({ "t": "hello", "v": 1 })));
        first.track(DailyActive, NOW);
        first.phone_said("a", sharing(PHONE_ID));
        first.track(PairingFinished, NOW);
        let alias = format!("alias {id}");
        assert_eq!(
            sent(&first),
            [(id.as_str(), "pairing_started"), (&id, "daily_active"), (PHONE_ID, &alias), (PHONE_ID, "pairing_finished")]
        );

        let saved = serde_json::to_string(first.sink.saved.as_ref().unwrap()).unwrap();
        let mut again = usage(UsageFile::read(Some(&saved)));
        again.track(PhoneConnected(PathKind::Lan), NOW);
        // A second phone is switched to without another alias.
        let other = "019a6f2e-0000-7000-8000-000000000002";
        again.phone_said("b", sharing(other));
        again.track(PhoneDisconnected { minutes: 3 }, NOW);
        assert_eq!(sent(&again), [(PHONE_ID, "phone_connected"), (other, "phone_disconnected")]);
    }

    #[test]
    fn every_event_says_it_came_from_the_desktop() {
        let mut usage = usage(UsageFile::fresh());
        usage.track(FeatureUsed(UsageFeature::Photos, UsageSource::Main), NOW);
        let want = json!({ "feature": "photos", "source": "main", "platform": "desktop", "app_version": "0.1.0", "os": "macos", "arch": "arm64",
            "$geoip_disable": true, "$process_person_profile": false });
        assert_eq!(Value::Object(usage.sink.last), want);
    }

    #[test]
    fn nothing_is_sent_while_a_phone_or_this_computer_is_off() {
        let _fixed = fix("en-US", "UTC");
        let mut first = usage(UsageFile::fresh());
        first.phone_said("a", OFF);
        first.track(DailyActive, NOW);
        first.opened(NOW);
        first.tick(NOW, &local());
        assert!(first.phone_off() && first.sink.sent.is_empty());

        // Off stays off across a restart, before the phone connects again.
        let mut again = usage(first.sink.saved.clone().unwrap());
        again.track(DailyActive, NOW);
        assert!(again.sink.sent.is_empty());
        again.phone_said("a", sharing(PHONE_ID));
        again.track(DailyActive, NOW);
        assert_eq!(again.sink.sent.len(), 2, "the alias goes out now, then the event");

        // Unpairing an off phone lets the computer send again, unless its own switch is off.
        again.phone_said("b", OFF);
        again.phone_forgotten("b");
        assert!(again.enabled());
        again.switch_on = false;
        again.track(DailyActive, NOW);
        assert_eq!(again.sink.sent.len(), 2);
    }

    #[test]
    fn repeats_count_once() {
        let _fixed = fix("en-US", "UTC");
        let mut usage = usage(UsageFile::fresh());
        let photos = |source| FeatureUsed(UsageFeature::Photos, source);
        for (source, at) in [(UsageSource::Main, 0), (UsageSource::Main, 1), (UsageSource::Tray, 1), (UsageSource::Main, REPEAT_GAP_MS)] {
            usage.track(photos(source), NOW + at);
        }
        assert_eq!(usage.sink.sent.len(), 3);
        usage.sink.sent.clear();

        let minutes = |m: i64| NOW + m * 60_000;
        usage.tick(minutes(0), &local());
        usage.tick(minutes(1), &local());
        for m in [0, 10, 35] {
            usage.opened(minutes(m));
        }
        usage.tick(minutes(35 + 24 * 60), &local());
        assert_eq!(
            sent(&usage).iter().map(|(_, event)| *event).collect::<Vec<_>>(),
            ["daily_active", "app_opened", "app_opened", "daily_active"]
        );
    }

    #[test]
    fn no_content_leaves_the_computer() {
        let said = json!({ "feature": "photos", "text": "hey are we still on for tonight", "name": "Pixel 9", "path": "/Users/someone/passport.pdf",
            "code": "denied", "request": "sms.send", "minutes": 12, "reason": "see you at 8 pm", "$set": { "email": "a@b.c" }, "$ip": "1.2.3.4" });
        let kept = json!({ "feature": "photos", "code": "denied", "request": "sms.send", "minutes": 12 });
        assert_eq!(Value::Object(allowed(said)), kept);

        let of = |usage: Value| phone_usage_of(&json!({ "usage": usage }));
        assert_eq!(of(json!({ "share": true, "id": "Sam’s phone" })), Some(PhoneUsage { share: true, id: None }));
        assert_eq!(of(json!({ "share": true, "id": PHONE_ID })), sharing(PHONE_ID));
        assert_eq!(of(json!({ "share": "yes" })), None);
        assert!(is_distinct_id(&UsageFile::fresh().local_id));
    }
}
