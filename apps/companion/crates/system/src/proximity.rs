//! Nearby (`proximity` in docs/companion-protocol-remote.md): the phone's rotating beacon, and when its coming and
//! going means dial now or lock. The rules, with their time passed in; [`crate::nearby`] runs them.

use std::collections::BTreeSet;

use calm_types::Millis;
use calm_types::bridge::NearbyRange;
use hmac::{Hmac, KeyInit, Mac};
use serde_json::Value;
use sha2::Sha256;

/// The token changes every minute (the phone's alarm, see LinkProximity.kt).
pub const EPOCH_MS: Millis = 60_000;
pub const TOKEN_BYTES: usize = 12;
const COMPANY_ID: u32 = 0xffff;
/// A phone seen again after this long counts as just arrived, for a quick dial.
const ARRIVED_AFTER_MS: Millis = 15_000;
/// No heartbeat from the scanner for this long: it is not listening.
pub const SCANNER_SILENT_MS: Millis = 15_000;
/// A reading this strong is Close by.
pub const CLOSE_DBM: i32 = -65;

/// The 16-bit service UUID newer phones list in the beacon beside the token
/// (0000ca1e-0000-1000-8000-00805f9b34fb), and say in their `proximity.key` reply, so a scanner can ask the
/// Bluetooth stack for this beacon alone.
pub const BEACON_SERVICE: &str = "ca1e";

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ScanMode {
    /// Every reading keeps coming: the walk-away lock and Unlock with phone follow the signal closely.
    Continuous,
    /// Only has to notice a phone that is away coming back: listens a few seconds out of every twelve and takes one
    /// reading per phone.
    Burst,
}

/// How the scanner listens.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct ScanPlan {
    pub mode: ScanMode,
    /// Every keyed phone lists [`BEACON_SERVICE`]: the scan then asks for that service alone, so other devices'
    /// advertisements never wake anything.
    pub by_service: bool,
}

pub struct ScanNeeds<'a> {
    /// Phones whose beacon key this computer holds.
    pub keyed: &'a [&'a str],
    /// Of those, the ones whose beacon lists [`BEACON_SERVICE`].
    pub tagged: &'a BTreeSet<String>,
    /// Lock when my phone walks away is on.
    pub lock: bool,
    /// Unlock with phone is set up and the computer is locked.
    pub unlock: bool,
    /// A keyed phone is not connected, so its arrival is worth a quick dial.
    pub away: bool,
}

pub fn scan_plan(needs: &ScanNeeds) -> Option<ScanPlan> {
    let mode = match needs {
        ScanNeeds { keyed: [], .. } => return None,
        ScanNeeds { lock: true, .. } | ScanNeeds { unlock: true, .. } => ScanMode::Continuous,
        ScanNeeds { away: true, .. } => ScanMode::Burst,
        _ => return None,
    };
    Some(ScanPlan { mode, by_service: needs.keyed.iter().all(|id| needs.tagged.contains(*id)) })
}

/// macOS: CoreBluetooth from JavaScript for Automation. Prints the lines [`parse_scan_line`] reads: only
/// manufacturer data of company 0xFFFF with a 12-byte token, and only the strongest reading of each token per flush,
/// so the app hears from it every few seconds at most whatever is around.
pub fn mac_scanner(plan: ScanPlan) -> String {
    include_str!("../scripts/scan-mac.js")
        .replace("@BURST@", if plan.mode == ScanMode::Burst { "true" } else { "false" })
        .replace("@SERVICE@", if plan.by_service { BEACON_SERVICE } else { "" })
}

type HmacSha256 = Hmac<Sha256>;

fn token_mac(key: &[u8; 32], epoch: i64) -> HmacSha256 {
    let mut mac = HmacSha256::new_from_slice(key).expect("HMAC takes a key of any length");
    mac.update(b"calmos-near");
    mac.update(&epoch.max(0).to_be_bytes());
    mac
}

/// One phone's beacon key, how far the phone's clock is ahead of ours, and the newest period heard from it. A token
/// counts only for the phone's current period or one either side (its alarm can change the token late, and the
/// clocks are known only to a second or so), and never for a period older than one already heard. So a recorded
/// beacon is no good once the phone has moved on, and two periods (about two minutes) after it was sent at the
/// latest.
pub struct BeaconKey {
    pub key: zeroize::Zeroizing<[u8; 32]>,
    /// Phone time minus our time, learned with the key.
    pub offset: Millis,
    newest: i64,
}

impl BeaconKey {
    pub fn new(key: [u8; 32], offset: Millis) -> Self {
        Self { key: key.into(), offset, newest: i64::MIN }
    }

    /// True when `payload` is this phone's token now; then nothing older counts again.
    pub fn accept(&mut self, payload: &[u8], now: Millis) -> bool {
        if payload.len() != TOKEN_BYTES {
            return false;
        }
        let epoch = now.saturating_add(self.offset).div_euclid(EPOCH_MS);
        let heard = [epoch, epoch - 1, epoch + 1]
            .into_iter()
            .find(|e| *e >= self.newest && token_mac(&self.key, *e).verify_truncated_left(payload).is_ok());
        self.newest = heard.unwrap_or(self.newest);
        heard.is_some()
    }
}

/// Phone time minus ours, from the phone's `now` in its `proximity.key` reply, taken halfway between asking and the
/// answer. 0 when the phone sent none.
pub fn clock_offset(phone_now: &Value, sent_at: Millis, received_at: Millis) -> Millis {
    phone_now.as_f64().map_or(0, |now| (now - (sent_at + received_at) as f64 / 2.0).round() as Millis)
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum ScanLine {
    Ready,
    Tick,
    Off(String),
    Advert(Advert),
}

/// One reading of a beacon that may be ours.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Advert {
    pub payload: Vec<u8>,
    pub rssi: i32,
}

/// One line from a scanner helper: `READY`, `TICK`, `OFF <reason>`, or
/// `ADV <company id hex> <payload hex> <rssi>`. Only company 0xFFFF matters.
pub fn parse_scan_line(line: &str) -> Option<ScanLine> {
    let parts: Vec<&str> = line.split_whitespace().collect();
    match parts[..] {
        ["READY", ..] => Some(ScanLine::Ready),
        ["TICK", ..] => Some(ScanLine::Tick),
        ["OFF"] => Some(ScanLine::Off("bluetooth".into())),
        ["OFF", ref reason @ ..] => Some(ScanLine::Off(reason.join(" "))),
        ["ADV", company, payload, rssi, ..] if u32::from_str_radix(company, 16) == Ok(COMPANY_ID) => {
            Some(ScanLine::Advert(Advert { payload: unhex(payload)?, rssi: rssi.parse().ok()? }))
        }
        _ => None,
    }
}

fn unhex(text: &str) -> Option<Vec<u8>> {
    let digits: Option<Vec<u8>> = text.chars().map(|c| c.to_digit(16).map(|d| d as u8)).collect();
    let digits = digits.filter(|d| !d.is_empty() && d.len().is_multiple_of(2))?;
    Some(digits.chunks(2).map(|pair| pair[0] << 4 | pair[1]).collect())
}

/// BlueZ devices from `busctl --json=short call org.bluez / org.freedesktop.DBus.ObjectManager GetManagedObjects`:
/// whether an adapter is powered, and each device's 0xFFFF manufacturer data and RSSI.
pub fn parse_bluez(json: &str) -> (bool, Vec<Advert>) {
    let root: Value = serde_json::from_str(json).unwrap_or_default();
    let Some(objects) = root["data"][0].as_object() else { return (false, Vec::new()) };
    let powered = objects.values().any(|o| o["org.bluez.Adapter1"]["Powered"]["data"] == true);
    let adverts = objects.values().filter_map(|object| {
        let device = &object["org.bluez.Device1"];
        let rssi = device["RSSI"]["data"].as_i64()?;
        let bytes = device["ManufacturerData"]["data"][COMPANY_ID.to_string()]["data"].as_array()?;
        let payload = bytes.iter().map(|b| b.as_u64().and_then(|b| b.try_into().ok())).collect::<Option<_>>()?;
        Some(Advert { payload, rssi: rssi as i32 })
    });
    (powered, adverts.collect())
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct NearOptions {
    pub grace: Millis,
    /// Readings weaker than this do not count as near; `None`: any reading does.
    pub min_rssi: Option<i32>,
}

pub fn near_options(grace_s: u32, range: NearbyRange) -> NearOptions {
    let grace_s = if [15, 30, 60, 120].contains(&grace_s) { grace_s } else { 30 };
    let min_rssi = match range {
        NearbyRange::Close => Some(CLOSE_DBM),
        NearbyRange::Room => Some(-80),
        NearbyRange::Any => None,
    };
    NearOptions { grace: Millis::from(grace_s) * 1000, min_rssi }
}

#[derive(Clone, Copy)]
pub struct LockContext {
    /// Lock when my phone walks away.
    pub enabled: bool,
    /// Since when the scanner has been listening without a gap; `None` while it is not.
    pub listening_since: Option<Millis>,
    /// Time since the last keyboard or mouse input.
    pub idle: Millis,
    /// The connected phone says its beacon is off.
    pub phone_off: bool,
}

/// One phone's comings and goings. Near on any reading at the chosen distance; away once none has come for the whole
/// grace time. The lock is armed by a near reading and disarmed when it fires, so it fires once per walk away.
#[derive(Default)]
pub struct NearTracker {
    last_near: Option<Millis>,
    armed: bool,
}

impl NearTracker {
    /// A reading of this phone's beacon. True when it just arrived, after being away.
    pub fn reading(&mut self, now: Millis, rssi: i32, options: NearOptions) -> bool {
        if options.min_rssi.is_some_and(|min| rssi < min) {
            return false;
        }
        let arrived = self.last_near.is_none_or(|last| now - last > ARRIVED_AFTER_MS);
        self.last_near = Some(now);
        self.armed = true;
        arrived
    }

    pub fn is_near(&self, now: Millis, options: NearOptions) -> bool {
        self.last_near.is_some_and(|last| now - last < options.grace)
    }

    pub fn should_lock(&self, now: Millis, options: NearOptions, context: LockContext) -> bool {
        let gone_for = |since: Option<Millis>| since.is_some_and(|since| now - since >= options.grace);
        context.enabled
            && self.armed
            && !context.phone_off
            && gone_for(context.listening_since)
            && gone_for(self.last_near)
            && context.idle >= options.grace
    }

    pub fn disarm(&mut self) {
        self.armed = false;
    }
}

#[cfg(test)]
pub(crate) fn beacon_token(key: &[u8; 32], epoch: i64) -> Vec<u8> {
    token_mac(key, epoch).finalize().into_bytes()[..TOKEN_BYTES].to_vec()
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;
    use crate::fakes::hex;

    fn key() -> [u8; 32] {
        std::array::from_fn(|i| i as u8)
    }

    const PERIOD: i64 = 2_900_000;
    const START: Millis = PERIOD * EPOCH_MS;

    #[test]
    fn the_token_matches_the_phone() {
        // The test vector in docs/companion-protocol-remote.md.
        assert_eq!(hex(&beacon_token(&key(), PERIOD)), "cd0b4706aae58489955b1cd4");
    }

    #[test]
    fn a_token_is_good_for_its_period_and_one_either_side_and_only_for_its_key() {
        let accepts = |period, by: [u8; 32]| BeaconKey::new(key(), 0).accept(&beacon_token(&by, period), START + 1000);
        assert!(accepts(PERIOD, key()) && accepts(PERIOD - 1, key()) && accepts(PERIOD + 1, key()));
        assert!(!accepts(PERIOD - 2, key()) && !accepts(PERIOD, [7; 32]));
        assert!(!BeaconKey::new(key(), 0).accept(&[0; 5], START));
        assert!(!BeaconKey::new(key(), 0).accept(&[], START));
    }

    #[test]
    fn a_recorded_token_is_no_good_two_periods_on_or_once_a_newer_one_was_heard() {
        let recorded = beacon_token(&key(), PERIOD);
        let mut late = BeaconKey::new(key(), 0);
        assert!(late.accept(&recorded, START + 5000));
        assert!(late.accept(&recorded, START + 2 * EPOCH_MS - 1));
        assert!(!late.accept(&recorded, START + 2 * EPOCH_MS));

        let mut moved = BeaconKey::new(key(), 0);
        let next = beacon_token(&key(), PERIOD + 1);
        assert!(moved.accept(&recorded, START + 1000));
        assert!(moved.accept(&next, START + EPOCH_MS + 1000));
        assert!(!moved.accept(&recorded, START + EPOCH_MS + 2000));
        // The same period again is the phone still sending it.
        assert!(moved.accept(&next, START + EPOCH_MS + 3000));
    }

    #[test]
    fn the_phones_clock_learned_with_the_key_picks_the_period() {
        // The phone is five minutes ahead of this computer.
        let ahead = 5 * 60_000;
        let ours = START - ahead + 1000;
        assert!(!BeaconKey::new(key(), 0).accept(&beacon_token(&key(), PERIOD), ours));
        assert!(BeaconKey::new(key(), ahead).accept(&beacon_token(&key(), PERIOD), ours));
        assert_eq!(clock_offset(&json!(10_000 + ahead), 9000, 11_000), ahead);
        assert_eq!(clock_offset(&Value::Null, 9000, 11_000), 0);
        assert_eq!(clock_offset(&json!("1"), 9000, 11_000), 0);
    }

    #[test]
    fn scanner_lines() {
        let advert = Advert { payload: crate::fakes::unhex("cd0b4706aae58489955b1cd4"), rssi: -61 };
        for (line, want) in [
            ("READY", Some(ScanLine::Ready)),
            ("TICK\r", Some(ScanLine::Tick)),
            ("OFF unauthorized", Some(ScanLine::Off("unauthorized".into()))),
            ("OFF", Some(ScanLine::Off("bluetooth".into()))),
            ("ADV ffff cd0b4706aae58489955b1cd4 -61", Some(ScanLine::Advert(advert))),
            ("ADV 004c 0215aa -40", None),
            ("ADV ffff zz -40", None),
            ("ADV ffff aab -40", None),
            ("ADV ffff aabb", None),
            ("[bluetooth]# nonsense", None),
            ("", None),
        ] {
            assert_eq!(parse_scan_line(line), want, "{line:?}");
        }
    }

    #[test]
    fn bluez_devices_with_our_manufacturer_data() {
        let json = json!({ "type": "a{oa{sa{sv}}}", "data": [{
            "/org/bluez/hci0": { "org.bluez.Adapter1": { "Powered": { "type": "b", "data": true } } },
            "/org/bluez/hci0/dev_5A_11_22_33_44_55": { "org.bluez.Device1": {
                "RSSI": { "type": "n", "data": -58 },
                "ManufacturerData": { "type": "a{qv}", "data": { "65535": { "type": "ay", "data": [1, 2, 3] } } },
            } },
            "/org/bluez/hci0/dev_AA": { "org.bluez.Device1": {
                "RSSI": { "type": "n", "data": -40 }, "ManufacturerData": { "type": "a{qv}", "data": { "76": { "type": "ay", "data": [9] } } },
            } },
            "/org/bluez/hci0/dev_BB": { "org.bluez.Device1": {
                "RSSI": { "type": "n", "data": -40 }, "ManufacturerData": { "type": "a{qv}", "data": { "65535": { "type": "ay", "data": [1, 256] } } },
            } },
        }] });
        assert_eq!(parse_bluez(&json.to_string()), (true, vec![Advert { payload: vec![1, 2, 3], rssi: -58 }]));
        assert_eq!(parse_bluez("not json"), (false, vec![]));
    }

    const ROOM: NearOptions = NearOptions { grace: 30_000, min_rssi: Some(-80) };
    const LISTENING: LockContext = LockContext { enabled: true, listening_since: Some(0), idle: 600_000, phone_off: false };

    #[test]
    fn one_weak_or_missed_reading_never_locks_and_the_whole_grace_time_away_does() {
        let mut t = NearTracker::default();
        let start = 100_000;
        assert!(t.reading(start, -60, ROOM));
        // A weak reading is not near, but it does not count against it either.
        assert!(!t.reading(start + 5000, -95, ROOM));
        assert!(!t.should_lock(start + 29_000, ROOM, LISTENING));
        assert!(t.is_near(start + 29_000, ROOM));
        assert!(t.should_lock(start + 30_000, ROOM, LISTENING));
    }

    #[test]
    fn the_lock_fires_once_then_waits_for_the_phone_to_come_back() {
        let mut t = NearTracker::default();
        t.reading(0, -50, ROOM);
        assert!(t.should_lock(60_000, ROOM, LISTENING));
        t.disarm();
        assert!(!t.should_lock(120_000, ROOM, LISTENING));
        assert!(t.reading(130_000, -50, ROOM));
        assert!(t.should_lock(170_000, ROOM, LISTENING));
    }

    #[test]
    fn no_lock_while_someone_types_or_the_scanner_was_not_listening_or_the_phone_said_off() {
        let mut t = NearTracker::default();
        t.reading(0, -50, ROOM);
        for context in [
            LockContext { idle: 2000, ..LISTENING },
            LockContext { listening_since: None, ..LISTENING },
            LockContext { listening_since: Some(45_000), ..LISTENING },
            LockContext { phone_off: true, ..LISTENING },
            LockContext { enabled: false, ..LISTENING },
        ] {
            assert!(!t.should_lock(60_000, ROOM, context));
        }
        assert!(!NearTracker::default().should_lock(60_000, ROOM, LISTENING));
    }

    #[test]
    fn a_phone_seen_again_after_a_while_has_just_arrived() {
        let mut t = NearTracker::default();
        assert!(t.reading(0, -50, ROOM));
        assert!(!t.reading(2000, -50, ROOM));
        assert!(t.reading(40_000, -50, ROOM));
    }

    #[test]
    fn distance_and_grace_choices() {
        assert_eq!(near_options(60, NearbyRange::Close), NearOptions { grace: 60_000, min_rssi: Some(-65) });
        assert_eq!(near_options(30, NearbyRange::Room), ROOM);
        assert_eq!(near_options(7, NearbyRange::Any), NearOptions { grace: 30_000, min_rssi: None });
        assert!(NearTracker::default().reading(0, -99, near_options(15, NearbyRange::Any)));
    }

    #[test]
    fn when_and_how_the_scanner_listens() {
        let tagged = BTreeSet::from(["a".to_owned()]);
        let none = BTreeSet::new();
        let base = ScanNeeds { keyed: &["a"], tagged: &tagged, lock: false, unlock: false, away: false };
        let plan = |mode, by_service| Some(ScanPlan { mode, by_service });
        for (needs, want) in [
            // Nothing listens without a key, or with every keyed phone connected and no lock or unlock waiting.
            (ScanNeeds { keyed: &[], lock: true, unlock: true, away: true, ..base }, None),
            (ScanNeeds { ..base }, None),
            (ScanNeeds { away: true, ..base }, plan(ScanMode::Burst, true)),
            (ScanNeeds { lock: true, ..base }, plan(ScanMode::Continuous, true)),
            (ScanNeeds { unlock: true, ..base }, plan(ScanMode::Continuous, true)),
            (ScanNeeds { lock: true, away: true, ..base }, plan(ScanMode::Continuous, true)),
            // An older phone: every device is listened to, as before.
            (ScanNeeds { away: true, keyed: &["a", "old"], ..base }, plan(ScanMode::Burst, false)),
            (ScanNeeds { away: true, tagged: &none, ..base }, plan(ScanMode::Burst, false)),
        ] {
            assert_eq!(scan_plan(&needs), want);
        }
    }

    #[test]
    fn the_mac_helper_filters_by_service_and_takes_duplicates_only_when_listening_all_the_time() {
        let burst = mac_scanner(ScanPlan { mode: ScanMode::Burst, by_service: true });
        for part in ["var BURST = true", "var SERVICE = 'ca1e'", "kCBScanOptionAllowDuplicates: !BURST", "manager.stopScan"] {
            assert!(burst.contains(part), "{part}");
        }
        let all = mac_scanner(ScanPlan { mode: ScanMode::Continuous, by_service: false });
        // Only our 14 bytes (company 0xFFFF and the 12-byte token) are printed.
        for part in ["var BURST = false", "var SERVICE = ''", "data.length !== 14", "text.slice(0, 4) !== 'ffff'"] {
            assert!(all.contains(part), "{part}");
        }
        // A heartbeat at least every burst plus gap, so a scanner in bursts never reads as silent.
        let waits: i64 = ["wait(3)", "wait(9)"].iter().filter(|w| burst.contains(**w)).map(|w| w[5..6].parse::<i64>().unwrap()).sum();
        assert_eq!(waits, 12);
        assert!(waits * 1000 < SCANNER_SILENT_MS);
    }
}
