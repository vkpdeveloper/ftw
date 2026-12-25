//! The computer's settings: how they start, how a saved file is read back, and what a window may
//! change. Reading and writing the file itself is the caller's.

use calm_logic::banners::BANNER_KEEP_S;
use calm_types::Settings;
use calm_types::action::SettingsPatch;
use calm_types::bridge::{BannerCorner, BannerDisplay, Look, NearbyRange, OsName, ShortcutId};
use serde::Serialize;
use serde_json::{Map, Value, json};

use crate::shortcuts::ASK_DEFAULT;

/// How long a new notification history is kept. A settings.json from before holds its own choice.
pub const HISTORY_DEFAULT_DAYS: u32 = 90;
/// Days the notification history can be kept; 0 is forever.
pub const HISTORY_KEEP_DAYS: [u32; 4] = [0, 365, 90, 30];
pub const NEARBY_GRACE_S: [u32; 4] = [15, 30, 60, 120];

/// Settings only Passwords and SSH keys used; they leave the file on the next save.
const RETIRED: [&str; 3] = ["secretsWithPhone", "secretApprover", "sshWithPhone"];

pub const fn this_os() -> OsName {
    if cfg!(target_os = "macos") {
        OsName::Darwin
    } else if cfg!(target_os = "windows") {
        OsName::Win32
    } else {
        OsName::Linux
    }
}

/// `bytes` random bytes as hex, from the system's generator.
pub fn random_hex(bytes: usize) -> String {
    let mut held = vec![0; bytes];
    getrandom::fill(&mut held).expect("the system has no random numbers");
    held.iter().map(|b| format!("{b:02x}")).collect()
}

/// A new computer's settings, with a new token for the browser extension.
pub fn default_settings() -> Settings {
    defaults_for(this_os(), random_hex(16))
}

pub fn defaults_for(os: OsName, extension_token: String) -> Settings {
    Settings {
        clipboard_sync: true,
        start_at_login: false,
        notif_pictures: true,
        shortcut: ASK_DEFAULT.into(),
        shortcuts: Default::default(),
        blocked_apps: Vec::new(),
        blocked_sites: Vec::new(),
        extension_token,
        phone_remote: true,
        nearby_lock: false,
        nearby_grace_s: 30,
        nearby_range: NearbyRange::Room,
        hide_dock_in_background: false,
        share_usage: true,
        look: if os == OsName::Darwin { Look::Liquid } else { Look::Paper },
        send_to_menus: true,
        notif_history: true,
        notif_history_days: HISTORY_DEFAULT_DAYS,
        phone_choice: Some(String::new()),
        banner_show: true,
        banner_keep_s: 6,
        // Windows keeps its own notifications in the bottom corner, so CalmOS's go there too.
        banner_corner: if os == OsName::Win32 { BannerCorner::Bottom } else { BannerCorner::Top },
        banner_display: BannerDisplay::Pointer,
        banner_muted: Default::default(),
        bar_contacts: true,
        battery_low_banner: true,
        battery_full_banner: true,
        save_folder: String::new(),
        agents_on: false,
        agents: Vec::new(),
        unlock_with_phone: false,
        unlock_ask_first: false,
        sudo_with_phone: false,
        admin_prompts_with_phone: false,
        headset_auto: false,
    }
}

fn fields(settings: &Settings) -> Map<String, Value> {
    match serde_json::to_value(settings) {
        Ok(Value::Object(fields)) => fields,
        _ => unreachable!("settings are plain data"),
    }
}

/// What can be kept of a saved value: entries this version can't read are left out of a list or a
/// map, so one odd shortcut doesn't lose the others.
fn readable(key: &str, value: Value) -> Value {
    match (key, value) {
        ("shortcuts", Value::Object(set)) => {
            Value::Object(set.into_iter().filter(|(id, key)| ShortcutId::parse(id).is_some() && key.is_string()).collect())
        }
        ("bannerMuted", Value::Object(apps)) => Value::Object(apps.into_iter().filter(|(_, name)| name.is_string()).collect()),
        ("blockedApps" | "blockedSites", Value::Array(names)) => Value::Array(names.into_iter().filter(Value::is_string).collect()),
        ("agents", Value::Array(agents)) => Value::Array(agents.into_iter().filter_map(readable_agent).collect()),
        (_, value) => value,
    }
}

/// An agent for an app this version doesn't know keeps its key; only the app is forgotten.
fn readable_agent(mut agent: Value) -> Option<Value> {
    let reads = |agent: &Value| serde_json::from_value::<calm_types::bridge::AgentToken>(agent.clone()).is_ok();
    if !reads(&agent) {
        agent.as_object_mut()?.remove("app");
    }
    reads(&agent).then_some(agent)
}

/// `settings` with each of `changes` that can be read. The rest are returned.
fn overlay(settings: &Settings, changes: impl IntoIterator<Item = (String, Value)>) -> (Settings, Map<String, Value>) {
    let mut kept = settings.clone();
    let mut all = fields(settings);
    let mut others = Map::new();
    for (key, value) in changes {
        if !all.contains_key(&key) {
            others.insert(key, value);
            continue;
        }
        let old = all.insert(key.clone(), readable(&key, value));
        match serde_json::from_value(Value::Object(all.clone())) {
            Ok(read) => kept = read,
            Err(_) => {
                all.extend(old.map(|old| (key, old)));
            }
        }
    }
    (kept, others)
}

/// Settings as a file holds them: with the fields this version doesn't know, so an older CalmOS
/// that opens a newer one's file doesn't lose them.
#[derive(Clone, Debug, PartialEq)]
pub struct SavedSettings {
    pub settings: Settings,
    others: Map<String, Value>,
}

impl SavedSettings {
    /// Reads a saved file over `defaults`: missing fields and ones that can't be read keep their
    /// default, retired ones are dropped. A missing or broken file gives the defaults. Save what
    /// comes back, so a new token is kept.
    pub fn read(text: Option<&str>, defaults: Settings) -> Self {
        let Some(Ok(Value::Object(saved))) = text.map(serde_json::from_str) else {
            return Self { settings: defaults, others: Map::new() };
        };
        let current = saved.into_iter().filter(|(key, _)| !RETIRED.contains(&key.as_str()));
        let (settings, others) = overlay(&defaults, current);
        Self { settings, others }
    }

    /// The file's text, as the Electron app writes it.
    pub fn write(&self) -> String {
        let mut all = fields(&self.settings);
        all.extend(self.others.clone());
        let mut out = Vec::new();
        let pretty = serde_json::ser::PrettyFormatter::with_indent(b" ");
        let written = all.serialize(&mut serde_json::Serializer::with_formatter(&mut out, pretty));
        written.ok().and_then(|()| String::from_utf8(out).ok()).expect("settings are plain data")
    }
}

/// Settings that only take one of a few values.
fn allowed_values(key: &str) -> Option<Value> {
    Some(match key {
        "look" => json!(Look::ALL),
        "nearbyRange" => json!(NearbyRange::ALL),
        "nearbyGraceS" => json!(NEARBY_GRACE_S),
        "notifHistoryDays" => json!(HISTORY_KEEP_DAYS),
        "bannerKeepS" => json!(BANNER_KEEP_S),
        "bannerCorner" => json!(BannerCorner::ALL),
        "bannerDisplay" => json!(BannerDisplay::ALL),
        _ => return None,
    })
}

/// Settings a window never sets directly: each changes only through its own action, which checks it.
const OWN_ACTIONS: [&str; 4] = ["agents", "unlockWithPhone", "sudoWithPhone", "adminPromptsWithPhone"];

/// Settings that are checked or picked by the person first, so a window's patch never sets them: a
/// shortcut through its own check, muted apps from their banner, the save folder from the system's
/// picker.
const PICKED: [&str; 4] = ["shortcut", "shortcuts", "bannerMuted", "saveFolder"];

/// Whether `value` has the same shape as the default `like`: same type, and for lists, all strings.
fn same_type(value: &Value, like: &Value) -> bool {
    match (value, like) {
        (Value::Array(items), Value::Array(_)) => items.iter().all(Value::is_string),
        (Value::Bool(_), Value::Bool(_)) | (Value::Number(_), Value::Number(_)) => true,
        (Value::String(_), Value::String(_)) | (Value::Object(_), Value::Object(_)) => true,
        _ => false,
    }
}

/// The part of a settings change from a window that can be kept: keys the defaults have, with a
/// value of the default's type (and one of the allowed values where there is a list). Anything else
/// is dropped.
pub fn clean_settings_patch(patch: &SettingsPatch, defaults: &Settings) -> SettingsPatch {
    let defaults = fields(defaults);
    let keeps = |key: &str, value: &Value| {
        !OWN_ACTIONS.contains(&key)
            && defaults.get(key).is_some_and(|like| same_type(value, like))
            && allowed_values(key).is_none_or(|choices| choices.as_array().is_some_and(|c| c.contains(value)))
    };
    patch.iter().filter(|(key, value)| keeps(key, value)).map(|(key, value)| (key.clone(), value.clone())).collect()
}

/// Settings after a window's change. What a window may not set, or can't be read, stays as it was.
pub fn apply_settings_patch(settings: &Settings, patch: &SettingsPatch) -> Settings {
    let clean = clean_settings_patch(patch, &defaults_for(this_os(), String::new()));
    overlay(settings, clean.into_iter().filter(|(key, _)| !PICKED.contains(&key.as_str()))).0
}

#[cfg(test)]
mod tests {
    use super::*;
    use calm_types::bridge::AgentAppId;

    fn defaults() -> Settings {
        defaults_for(OsName::Linux, "abc".into())
    }

    fn patch(value: Value) -> SettingsPatch {
        value.as_object().unwrap().clone().into_iter().collect()
    }

    #[test]
    fn a_missing_or_broken_file_gives_the_defaults() {
        for text in [None, Some(""), Some("{\"look\":"), Some("[]"), Some("null")] {
            assert_eq!(SavedSettings::read(text, defaults()).settings, defaults(), "{text:?}");
        }
        assert_ne!(default_settings().extension_token, default_settings().extension_token);
        assert_eq!(default_settings().extension_token.len(), 32);
    }

    #[test]
    fn an_old_file_keeps_its_choices_and_gets_new_defaults() {
        let saved = r#"{"shareUsage": false, "extensionToken": "kept", "notifHistoryDays": 0, "shortcuts": {"dnd": "", "later": "Alt+L"},
            "secretsWithPhone": true, "secretApprover": "touchid", "look": "neon", "nearbyGraceS": "soon", "bannerKeepS": 10,
            "blockedSites": ["x.com", 3], "fromTheFuture": {"a": 1},
            "agents": [
                {"id": "1", "name": "One", "hash": "h", "createdAt": 5, "app": "claude", "installed": true},
                {"id": "2", "name": "Two", "hash": "h", "createdAt": 5, "app": "unheard-of"}, {"id": "3"}]}"#;
        let read = SavedSettings::read(Some(saved), defaults());
        let s = &read.settings;
        assert!(!s.share_usage);
        assert_eq!((s.extension_token.as_str(), s.notif_history_days, s.banner_keep_s), ("kept", 0, 10));
        assert_eq!((s.look, s.nearby_grace_s), (Look::Paper, 30));
        assert_eq!(s.shortcuts, [(ShortcutId::Dnd, String::new())].into());
        assert_eq!(s.blocked_sites, ["x.com"]);
        assert_eq!(s.agents.iter().map(|a| a.app).collect::<Vec<_>>(), [Some(AgentAppId::Claude), None]);

        let written = read.write();
        assert!(written.starts_with("{\n \""), "one space of indent, as the Electron app writes");
        assert!(written.contains("fromTheFuture") && !written.contains("secret"));
        assert_eq!(SavedSettings::read(Some(&written), defaults()), read);
    }

    #[test]
    fn only_known_keys_of_the_right_type_and_value_are_kept() {
        let clean = |value: Value| clean_settings_patch(&patch(value), &defaults());
        for (from, kept) in [
            (
                json!({ "clipboardSync": false, "shortcut": "Alt+Space", "blockedSites": ["x.com"], "look": "liquid" }),
                json!({ "clipboardSync": false, "shortcut": "Alt+Space", "blockedSites": ["x.com"], "look": "liquid" }),
            ),
            (json!({ "batteryLowBanner": false, "batteryFullBanner": "no" }), json!({ "batteryLowBanner": false })),
            (
                json!({ "clipboardSync": "yes", "startAtLogin": null, "shortcut": 5, "blockedApps": ["ok", 3], "blockedSites": "x.com",
                    "extensionToken": ["abc"], "look": "neon", "somethingElse": true, "shareUsage": false }),
                json!({ "shareUsage": false }),
            ),
            (json!({ "nearbyRange": "any", "nearbyGraceS": 60 }), json!({ "nearbyRange": "any", "nearbyGraceS": 60 })),
            (json!({ "nearbyRange": "far", "nearbyGraceS": 1 }), json!({})),
            (json!({ "notifHistory": false, "notifHistoryDays": 90 }), json!({ "notifHistory": false, "notifHistoryDays": 90 })),
            (json!({ "notifHistoryDays": 7 }), json!({})),
            (json!({ "notifHistoryDays": "30" }), json!({})),
            (json!({ "bannerKeepS": 0, "bannerCorner": "bottom" }), json!({ "bannerKeepS": 0, "bannerCorner": "bottom" })),
            (json!({ "bannerKeepS": 7, "bannerCorner": "left", "bannerDisplay": 2 }), json!({})),
            // Only through their own actions.
            (json!({ "agents": [], "agentsOn": true }), json!({ "agentsOn": true })),
            (json!({ "unlockWithPhone": true, "sudoWithPhone": true, "unlockAskFirst": true }), json!({ "unlockAskFirst": true })),
            (json!({ "secretsWithPhone": true, "secretApprover": "touchid", "sshWithPhone": true }), json!({})),
        ] {
            assert_eq!(clean(from), patch(kept));
        }
    }

    #[test]
    fn a_windows_change_never_sets_what_the_person_picks_elsewhere() {
        let before = defaults();
        let change = json!({ "saveFolder": "/etc", "shortcut": "Alt+K", "shortcuts": { "dnd": "Alt+D" }, "bannerMuted": { "a": "A" }, "headsetAuto": true });
        assert_eq!(apply_settings_patch(&before, &patch(change)), Settings { headset_auto: true, ..before });
    }
}
