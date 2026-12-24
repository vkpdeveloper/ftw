//! A phone and a snapshot for this crate's tests.

use calm_types::Millis;
use calm_types::bridge::*;
use calm_types::protocol::*;

use crate::settings::defaults_for;

pub fn notif(key: &str, app: &str, title: &str, time: Millis) -> Notif {
    Notif {
        key: key.into(),
        pkg: format!("com.{}", app.to_lowercase()),
        app_name: app.into(),
        title: title.into(),
        text: String::new(),
        time,
        can_reply: false,
        actions: vec![],
        messages: None,
        silent: false,
        dnd_silenced: None,
        can_open: None,
        sub_text: None,
        category: None,
        color: None,
        picture: None,
        avatar: None,
        progress: None,
        conversation: None,
        replies: None,
        lines: None,
    }
}

/// "Pixel 9", connected over Wi-Fi at 82%, sharing everything the menus ask about.
pub fn phone() -> LivePhone {
    LivePhone {
        id: "a".into(),
        name: "Pixel 9".into(),
        connected: true,
        path: Some(PathKind::Lan),
        relayed: None,
        tailnet_on_lan: None,
        tailnet_via: None,
        phone_wifi: None,
        lan_refused: None,
        route_held: None,
        back_from: None,
        deep_done: None,
        features: vec![Feature::Device, Feature::Deep, Feature::Camera],
        appearance: None,
        device: Some(DeviceStatus {
            battery: Some(82),
            charging: false,
            ringer: Ringer::Vibrate,
            dnd: false,
            dnd_sync: None,
            dnd_show: None,
        }),
        media: None,
        live_updates: vec![],
        deep: None,
        profile: None,
        call: None,
        otp: None,
        notifications: vec![],
        sync: Default::default(),
        recent_calls: vec![],
    }
}

pub fn summary(id: &str, name: &str, connected: bool) -> PhoneSummary {
    PhoneSummary {
        id: id.into(),
        name: name.into(),
        path: connected.then_some(PathKind::Lan),
        last_seen: None,
        connected,
        next_try: None,
        unshared: None,
    }
}

pub fn snapshot(phone: Option<LivePhone>) -> Snapshot {
    Snapshot {
        os: OsName::Linux,
        desktop_name: "Desk".into(),
        keys_available: true,
        phones: phone.iter().map(|p| summary(&p.id, &p.name, p.connected)).collect(),
        candidates: vec![],
        pairing: None,
        phone,
        settings: defaults_for(OsName::Linux, String::new()),
        nearby: NearbyStatus { state: NearbyKind::Unsupported, reason: None, near: false, phone_name: None },
        unlock: UnlockStatus {
            unlock_supported: false,
            sudo_supported: false,
            unlock_on: false,
            sudo_on: false,
            auth_supported: false,
            auth_on: false,
            auth_stale: false,
            auth_problem: None,
            auth_fix: None,
            auth_last: None,
            phone_name: None,
            phone_offers_unlock: false,
            phone_offers_sudo: false,
            note: None,
        },
        transfers: vec![],
        work: vec![],
        drop: None,
        shortcuts: Default::default(),
        bar_shortcuts: vec![],
        notes: Notes { tray: None, shortcut: None, activity: None, keys: None, usb: None },
        version: "1.2.3".into(),
        fingerprint: "f".into(),
        extension_connected: false,
        usage_phone_off: false,
        mirror: MirrorSummary {
            open: false,
            phone_id: None,
            live: false,
            control: false,
            sound: false,
            sound_choice: false,
            recording_since: None,
            delay_ms: None,
        },
        routes: vec![],
        route_hint: None,
        held: vec![],
        update: UpdateStatus::Idle { checked: None },
        save_to: SaveTo { label: "Downloads/CalmOS".into(), path: "/d/CalmOS".into(), chosen: false, missing: false },
        agent_server: AgentServerStatus { on: false, error: None, url: String::new() },
        plain_glass: false,
        relay: RelayStatus { email: None, signing_in: false, error: None, other_account: None },
    }
}
