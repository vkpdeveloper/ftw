//! The phone screen window's choices, as kept in `mirror.json`.

use calm_types::bridge::{MirrorPrefs, MirrorSize};
use serde_json::{Map, Value};

use crate::frame::{MAX_SHARE, MIN_SHARE, size_share};
use crate::util::{flag, number, text};

/// The saved file's name.
pub const PREFS_FILE: &str = "mirror.json";

const MEDIUM_SHARE: f64 = 0.68;

pub const DEFAULT_PREFS: MirrorPrefs = MirrorPrefs {
    on_top: false,
    all_desktops: true,
    size: MirrorSize::Medium,
    share: MEDIUM_SHARE,
    framed: true,
    awake: true,
    sound: true,
    sound_level: 1.0,
    mute_phone: true,
    delay: false,
    low_latency: false,
    frame_rate60: false,
    thread_boost: false,
    thermal: false,
    protection_hint: true,
};

/// Choices as saved, with anything missing or broken back to its default.
pub fn read_prefs(raw: &Value) -> MirrorPrefs {
    let d = DEFAULT_PREFS;
    let on = |key, default| flag(raw, key).unwrap_or(default);
    let size = text(raw, "size").and_then(MirrorSize::parse).unwrap_or(d.size);
    MirrorPrefs {
        on_top: on("onTop", d.on_top),
        all_desktops: on("allDesktops", d.all_desktops),
        size,
        // A named size uses its own share, whatever was saved beside it.
        share: size_share(size).unwrap_or_else(|| number(raw, "share").map_or(d.share, |s| s.clamp(MIN_SHARE, MAX_SHARE))),
        framed: on("framed", d.framed),
        awake: on("awake", d.awake),
        sound: on("sound", d.sound),
        sound_level: number(raw, "soundLevel").map_or(d.sound_level, |l| l.clamp(0.0, 1.0)),
        mute_phone: on("mutePhone", d.mute_phone),
        delay: on("delay", d.delay),
        low_latency: on("lowLatency", d.low_latency),
        frame_rate60: on("frameRate60", d.frame_rate60),
        thread_boost: on("threadBoost", d.thread_boost),
        thermal: on("thermal", d.thermal),
        protection_hint: on("protectionHint", d.protection_hint),
    }
}

/// One change to the choices, from the window's menu, its buttons or a resize by hand.
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum PrefChange {
    OnTop(bool),
    AllDesktops(bool),
    /// A named size, with its own share.
    Size(MirrorSize),
    /// Resized by hand to this share of the work area's height.
    Custom(f64),
    Framed(bool),
    Awake(bool),
    Sound(bool),
    SoundLevel(f64),
    MutePhone(bool),
    Delay(bool),
    LowLatency(bool),
    FrameRate60(bool),
    ThreadBoost(bool),
    Thermal(bool),
    ProtectionHint(bool),
}

/// The choices after `change`.
pub fn changed(prefs: &MirrorPrefs, change: PrefChange) -> MirrorPrefs {
    let mut next = prefs.clone();
    match change {
        PrefChange::OnTop(on) => next.on_top = on,
        PrefChange::AllDesktops(on) => next.all_desktops = on,
        PrefChange::Size(size) => {
            next.size = size;
            next.share = size_share(size).unwrap_or(next.share);
        }
        PrefChange::Custom(share) => {
            next.size = MirrorSize::Custom;
            next.share = share.clamp(MIN_SHARE, MAX_SHARE);
        }
        PrefChange::Framed(on) => next.framed = on,
        PrefChange::Awake(on) => next.awake = on,
        PrefChange::Sound(on) => next.sound = on,
        PrefChange::SoundLevel(level) => next.sound_level = level.clamp(0.0, 1.0),
        PrefChange::MutePhone(on) => next.mute_phone = on,
        PrefChange::Delay(on) => next.delay = on,
        PrefChange::LowLatency(on) => next.low_latency = on,
        PrefChange::FrameRate60(on) => next.frame_rate60 = on,
        PrefChange::ThreadBoost(on) => next.thread_boost = on,
        PrefChange::Thermal(on) => next.thermal = on,
        PrefChange::ProtectionHint(on) => next.protection_hint = on,
    }
    next
}

/// The choices after a patch from Settings > Phone screen: the everyday ones only, checked as a
/// saved file is. A size there is a named one; custom comes only from a resize by hand.
pub fn with_settings<'a>(prefs: &MirrorPrefs, patch: impl IntoIterator<Item = (&'a String, &'a Value)>) -> MirrorPrefs {
    let mut merged = match serde_json::to_value(prefs) {
        Ok(Value::Object(map)) => map,
        _ => Map::new(),
    };
    for (key, value) in patch {
        let taken = match key.as_str() {
            "size" => value.as_str().and_then(MirrorSize::parse).and_then(size_share).is_some(),
            "onTop" | "allDesktops" | "framed" | "awake" | "sound" | "mutePhone" => true,
            _ => false,
        };
        if taken {
            merged.insert(key.clone(), value.clone());
        }
    }
    read_prefs(&Value::Object(merged))
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;

    #[test]
    fn nothing_saved_or_broken_values_give_the_defaults() {
        for raw in [
            json!(null),
            json!("junk"),
            json!({}),
            json!({ "size": "huge", "onTop": "yes", "delay": "on", "soundLevel": "loud", "mutePhone": 1 }),
        ] {
            assert_eq!(read_prefs(&raw), DEFAULT_PREFS);
        }
    }

    #[test]
    fn saved_choices_come_back_under_the_electron_apps_names() {
        let saved = json!({
            "onTop": true, "allDesktops": false, "size": "large", "share": 0.4, "framed": false, "awake": false, "sound": false,
            "soundLevel": 0.5, "mutePhone": false, "delay": true, "lowLatency": true, "frameRate60": true, "threadBoost": false,
            "thermal": true, "protectionHint": false,
        });
        let prefs = read_prefs(&saved);
        // A named size uses its own share.
        assert_eq!((prefs.size, prefs.share), (MirrorSize::Large, 0.88));
        let mut written = serde_json::to_value(&prefs).unwrap();
        written["share"] = json!(0.4);
        assert_eq!(written, saved);
    }

    #[test]
    fn a_custom_share_and_the_sound_level_stay_within_limits() {
        assert_eq!(read_prefs(&json!({ "size": "custom", "share": 5 })).share, MAX_SHARE);
        assert_eq!(read_prefs(&json!({ "size": "custom", "share": "big" })).share, DEFAULT_PREFS.share);
        assert_eq!(read_prefs(&json!({ "soundLevel": 3 })).sound_level, 1.0);
        assert_eq!(read_prefs(&json!({ "soundLevel": -1 })).sound_level, 0.0);
    }

    #[test]
    fn settings_change_only_the_everyday_choices_and_named_sizes() {
        let patch = |value: Value| with_settings(&DEFAULT_PREFS, value.as_object().unwrap());
        let large = patch(json!({ "size": "large", "onTop": true, "delay": true, "protectionHint": false }));
        assert_eq!(large, MirrorPrefs { size: MirrorSize::Large, share: 0.88, on_top: true, ..DEFAULT_PREFS });
        assert_eq!(patch(json!({ "size": "custom", "share": 0.9 })), DEFAULT_PREFS);
        assert_eq!(patch(json!({ "framed": "no" })), DEFAULT_PREFS);
        // A size resized by hand stays when something else changes.
        let custom = changed(&DEFAULT_PREFS, PrefChange::Custom(0.5));
        let next = with_settings(&custom, json!({ "awake": false }).as_object().unwrap());
        assert_eq!(next, MirrorPrefs { awake: false, ..custom });
    }
}
