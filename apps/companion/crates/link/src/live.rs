//! What the phone says about itself, as it stands now.

use std::sync::Arc;

use calm_core::Wire;
use calm_types::bridge::LivePhone;
use calm_types::protocol::{CallPhase, CallState, Feature, LiveUpdate, MediaState, Notif};
use serde_json::Value;

use crate::store::PairedPhone;

const MAX_NOTIFICATIONS: usize = 200;

pub fn empty_live(phone: &PairedPhone) -> LivePhone {
    LivePhone {
        id: phone.id.clone(),
        name: phone.name.clone(),
        connected: false,
        path: phone.last_path,
        relayed: None,
        tailnet_on_lan: None,
        tailnet_via: None,
        phone_wifi: None,
        lan_refused: None,
        route_held: None,
        back_from: None,
        deep_done: None,
        features: Vec::new(),
        appearance: None,
        device: None,
        media: None,
        live_updates: Vec::new(),
        deep: None,
        profile: None,
        call: None,
        otp: None,
        notifications: Vec::new(),
        sync: Default::default(),
        recent_calls: Vec::new(),
    }
}

/// Applies a phone event to the live state. False for events that are not state. A malformed one
/// shows nothing.
pub fn reduce_live(live: &mut LivePhone, message: &Wire) -> bool {
    match message.t.as_str() {
        "hello" => {
            let features: Vec<Value> = message.get("features").unwrap_or_default();
            live.features = features.iter().filter_map(|feature| Feature::parse(feature.as_str()?)).collect();
        }
        "appearance" => live.appearance = message.parse().ok(),
        "device.status" => live.device = message.parse().ok(),
        "media.state" => {
            let shown = |media: &MediaState| media.playing || media.title.as_ref().is_some_and(|title| !title.is_empty());
            live.media = message.parse().ok().filter(shown);
        }
        "live.state" => {
            let items: Vec<Value> = message.get("items").unwrap_or_default();
            live.live_updates = items.into_iter().filter_map(|item| serde_json::from_value::<LiveUpdate>(item).ok()).collect();
        }
        "deep.state" => live.deep = message.parse().ok(),
        "profile.state" => live.profile = message.parse().ok(),
        "call.state" => live.call = message.parse().ok().filter(|call: &CallState| call.state != CallPhase::Idle),
        "otp" => live.otp = message.parse().ok(),
        "notif.posted" => {
            if let Ok(notif) = message.parse::<Notif>() {
                live.notifications.retain(|known| known.key != notif.key);
                live.notifications.insert(0, Arc::new(notif));
                live.notifications.truncate(MAX_NOTIFICATIONS);
            }
        }
        "notif.removed" => {
            if let Some(key) = message.str("key") {
                live.notifications.retain(|notif| notif.key != key);
            }
        }
        _ => return false,
    }
    true
}

#[cfg(test)]
mod tests {
    use calm_types::protocol::Ringer;
    use serde_json::json;

    use super::*;

    fn heard(live: &mut LivePhone, t: &str, fields: Value) -> bool {
        reduce_live(live, &Wire::new(t, fields))
    }

    #[test]
    fn live_updates_are_replaced_whole_and_a_malformed_list_shows_none() {
        let mut live = empty_live(&PairedPhone::default());
        let ride = |status: &str| json!({ "key": "k1", "pkg": "com.ubercab", "appName": "Uber", "title": "Your ride", "status": status, "trip": true });
        for (state, shown) in [
            (json!({ "items": [ride("3 min away")] }), &["3 min away"][..]),
            (json!({ "items": [ride("Arriving now"), { "key": 3 }] }), &["Arriving now"]),
            (json!({ "items": [] }), &[]),
            (json!({ "items": [ride("3 min away")] }), &["3 min away"]),
            (json!({}), &[]),
        ] {
            assert!(heard(&mut live, "live.state", state));
            assert_eq!(live.live_updates.iter().map(|update| update.status.as_str()).collect::<Vec<_>>(), shown);
        }
    }

    #[test]
    fn a_notification_posted_again_moves_to_the_front_and_a_removed_one_goes() {
        let mut live = empty_live(&PairedPhone::default());
        let keys = |live: &LivePhone| live.notifications.iter().map(|notif| format!("{} {}", notif.key, notif.text)).collect::<Vec<_>>();
        for (key, text) in [("a", "one"), ("b", "two"), ("a", "three")] {
            heard(&mut live, "notif.posted", json!({ "key": key, "pkg": "p", "appName": "App", "title": "T", "text": text, "time": 1 }));
        }
        heard(&mut live, "notif.posted", json!({ "key": 7 }));
        assert_eq!(keys(&live), ["a three", "b two"]);
        heard(&mut live, "notif.removed", json!({ "key": "a" }));
        assert_eq!(keys(&live), ["b two"]);
        for n in 0..=MAX_NOTIFICATIONS {
            heard(
                &mut live,
                "notif.posted",
                json!({ "key": n.to_string(), "pkg": "p", "appName": "App", "title": "T", "text": "", "time": 1 }),
            );
        }
        assert_eq!((live.notifications.len(), live.notifications[0].key.as_str()), (MAX_NOTIFICATIONS, "200"));
    }

    #[test]
    fn a_value_this_version_does_not_know_does_not_lose_the_rest() {
        let mut live = empty_live(&PairedPhone::default());
        let actions = json!([{ "id": "a", "title": "Later", "semantic": "snooze" }]);
        heard(&mut live, "notif.posted", json!({ "key": "k", "pkg": "p", "title": "Sam", "text": "Hi", "time": 1, "actions": actions }));
        assert_eq!((live.notifications[0].title.as_str(), live.notifications[0].actions.len()), ("Sam", 1));
        heard(&mut live, "device.status", json!({ "battery": null, "charging": false, "ringer": "silent", "dnd": true }));
        let device = live.device.unwrap();
        assert_eq!((device.battery, device.ringer, device.dnd), (None, Ringer::Silent, true));
    }

    #[test]
    fn nothing_playing_and_no_call_clear_theirs() {
        let mut live = empty_live(&PairedPhone::default());
        heard(&mut live, "media.state", json!({ "playing": false, "title": "Song" }));
        heard(&mut live, "call.state", json!({ "state": "ringing", "number": "1" }));
        assert!(live.media.is_some() && live.call.is_some());
        heard(&mut live, "media.state", json!({ "playing": false, "title": "" }));
        heard(&mut live, "call.state", json!({ "state": "idle" }));
        assert!(live.media.is_none() && live.call.is_none());
        assert!(!heard(&mut live, "lan", json!({ "lan": [] })));
    }

    #[test]
    fn features_this_version_does_not_know_are_left_out() {
        let mut live = empty_live(&PairedPhone::default());
        let known = Feature::ALL[0];
        heard(&mut live, "hello", json!({ "features": [known.as_str(), "somethingNew", 4] }));
        assert_eq!(live.features, [known]);
    }
}
