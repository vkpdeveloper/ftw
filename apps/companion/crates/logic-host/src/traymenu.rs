//! The tray menu: what it shows for a phone that is missing, away or here.

use std::collections::BTreeMap;

use calm_logic::home::WIFI;
use calm_logic::time::Local;
use calm_types::bridge::{PathKind, PhoneSummary, ShortcutId, Snapshot};
use calm_types::protocol::{Feature, Notif, Ringer};
use calm_types::{Millis, bridge::OsName};

use crate::clock::{tomorrow_morning, until};
use crate::menu::{MenuItem, tidy};
use crate::updates::{UpdateDo, UpdateItem};

/// Minutes deep mode can be started for. The first is what its shortcut starts.
pub const DEEP_LENGTHS: [u32; 3] = [25, 50, 90];
/// Copy last code shows in the tray this long after the code came.
pub const CODE_FRESH_MS: Millis = 10 * 60_000;

const RECENT: usize = 5;
const RECENT_CHARS: usize = 40;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum PauseLength {
    Hour,
    Tomorrow,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum TrayCommand {
    Open,
    /// Home asks to pair while no phone is paired.
    Pair,
    Settings,
    Update(UpdateDo),
    Quit,
    Ask,
    CopyCode,
    Screen,
    ScreenStop,
    Record,
    Ringer(Ringer),
    Dnd,
    DeepStart(u32),
    DeepEnd,
    Pause(PauseLength),
    Resume,
    SendClipboard,
    Photo,
    FindPhone,
    Mic,
    Headset,
    Notification(String),
    ChoosePhone(String),
}

pub type TrayItem = MenuItem<TrayCommand>;

/// What the tray needs besides the snapshot.
#[derive(Clone, Debug)]
pub struct TrayInputs<'a> {
    /// This computer can use the phone as its mic, and does now.
    pub mic_supported: bool,
    pub mic_on: bool,
    /// The phone can play this computer's sound, and does now.
    pub headset_supported: bool,
    pub headset_on: bool,
    /// Do not disturb as the tray shows it.
    pub dnd: bool,
    /// Banners from the phone are held back until then; 0 when not paused.
    pub paused_until: Millis,
    /// The phone screen window is visible, not minimized and focused.
    pub mirror_front: bool,
    pub update: &'a UpdateItem,
    /// The global shortcuts registered now, shown beside their items.
    pub shortcuts: &'a BTreeMap<ShortcutId, String>,
}

/// One phone in a "Phone" menu.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PhoneChoice {
    pub id: String,
    pub label: String,
    pub checked: bool,
}

/// The "Phone" menu's rows, only when there is more than one phone to choose from.
pub fn phone_choices(phones: &[PhoneSummary], focused: Option<&str>) -> Vec<PhoneChoice> {
    if phones.len() < 2 {
        return Vec::new();
    }
    let choice = |p: &PhoneSummary| PhoneChoice {
        id: p.id.clone(),
        label: if p.connected { p.name.clone() } else { format!("{}, away", p.name) },
        checked: focused == Some(p.id.as_str()),
    };
    phones.iter().map(choice).collect()
}

fn path_name(path: PathKind) -> &'static str {
    match path {
        PathKind::Lan => WIFI,
        PathKind::Tailscale => "Tailscale",
        PathKind::Usb => "USB",
        PathKind::Relay => "Relay",
    }
}

/// "Pixel 9 · 82% · Wi-Fi", or "Pixel 9 is away, trying again…".
pub fn tray_status(snap: &Snapshot) -> String {
    let Some(phone) = &snap.phone else { return "No phone paired".into() };
    if !phone.connected {
        return format!("{} is away, trying again…", phone.name);
    }
    let battery = phone.device.as_ref().and_then(|d| d.battery).map(|level| format!("{level}%"));
    let path = phone.path.map(|p| path_name(p).to_owned());
    [Some(phone.name.clone()), battery, path].into_iter().flatten().collect::<Vec<_>>().join(" · ")
}

pub fn tray_tooltip(snap: &Snapshot) -> String {
    format!("CalmOS: {}", tray_status(snap))
}

/// When a pause started `now` ends: an hour on, or tomorrow at 8:00 in this computer's time.
pub fn pause_end(length: PauseLength, now: Millis, local: &Local) -> Millis {
    match length {
        PauseLength::Hour => now + 60 * 60_000,
        PauseLength::Tomorrow => tomorrow_morning(local, now),
    }
}

/// The pause kept in pause.json (`{"until": ms}`), or 0 when it is missing, broken or already over.
pub fn saved_pause(text: Option<&str>, now: Millis) -> Millis {
    let saved = text.and_then(|t| serde_json::from_str::<serde_json::Value>(t).ok());
    let until = saved.and_then(|v| v.get("until")?.as_f64()).unwrap_or(0.0) as Millis;
    if until > now { until } else { 0 }
}

/// The phone screen item: open it, hide it when it is in front, or bring it back.
pub fn screen_label(open: bool, front: bool) -> &'static str {
    match (open, front) {
        (false, _) => "Show phone screen",
        (true, true) => "Hide phone screen",
        (true, false) => "Bring phone screen to front",
    }
}

/// "Messages: Sam, see you at 3", cut to fit a menu.
pub fn notif_menu_label(notif: &Notif, os: OsName) -> String {
    let said = if notif.title.is_empty() { &notif.text } else { &notif.title };
    let words = said.split_whitespace().collect::<Vec<_>>().join(" ");
    let label = if words.is_empty() { notif.app_name.clone() } else { format!("{}: {words}", notif.app_name) };
    let cut = if label.chars().count() > RECENT_CHARS {
        let kept: String = label.chars().take(RECENT_CHARS - 1).collect();
        format!("{}…", kept.trim_end())
    } else {
        label
    };
    // Windows and Linux read & as a menu access key.
    if os == OsName::Darwin { cut } else { cut.replace('&', "&&") }
}

fn fresh_code(snap: &Snapshot, now: Millis) -> Option<(&str, Millis)> {
    let otp = snap.phone.as_ref()?.otp.as_ref()?;
    let ends = otp.time + CODE_FRESH_MS;
    (now < ends).then_some((otp.code.as_str(), ends))
}

/// The code, the pause and deep mode run out on their own: when the menu needs building again.
pub fn tray_refresh_at(snap: &Snapshot, paused_until: Millis, now: Millis) -> Option<Millis> {
    let deep = snap.phone.as_ref().and_then(|p| p.deep.as_ref()).filter(|d| d.active).and_then(|d| d.ends_at);
    let code = fresh_code(snap, now).map(|(_, ends)| ends);
    [code, Some(paused_until), deep].into_iter().flatten().filter(|at| *at > now).min().map(|at| at + 50)
}

pub fn tray_menu(snap: &Snapshot, inputs: &TrayInputs<'_>, now: Millis, local: &Local) -> Vec<TrayItem> {
    use TrayCommand as Do;
    let item = |label: &str, command| TrayItem::item(label, command);
    let key = |id: ShortcutId| inputs.shortcuts.get(&id).map(String::as_str);
    let update = match inputs.update.does {
        Some(does) => item(&inputs.update.label, Do::Update(does)),
        None => TrayItem::status(inputs.update.label.as_str()),
    };
    let status = TrayItem::status(tray_status(snap));
    let Some(phone) = &snap.phone else {
        return vec![
            status,
            TrayItem::separator(),
            item("Pair a phone…", Do::Pair),
            item("Open CalmOS", Do::Open),
            TrayItem::separator(),
            update,
            item("Quit CalmOS", Do::Quit),
        ];
    };
    let here = phone.connected;
    let has = |feature: Feature| here && phone.features.contains(&feature);
    let mirror = &snap.mirror;
    let mut items = vec![status];

    // With several phones, Phone picks the one everything here acts on.
    let choices = phone_choices(&snap.phones, Some(&phone.id));
    if !choices.is_empty() {
        let choices = choices.into_iter().map(|c| TrayItem::radio(c.label, c.checked, Do::ChoosePhone(c.id)));
        items.push(TrayItem::submenu("Phone", choices.collect()));
    }
    // The code is kept here, so it can be copied while the phone is away.
    if let Some((code, _)) = fresh_code(snap, now) {
        items.push(item(&format!("Copy code {code}"), Do::CopyCode).shows(key(ShortcutId::CopyCode)));
    }

    items.push(TrayItem::separator());
    // The bar works while the phone is away too: rows that need it say so.
    items.push(item("Search or ask…", Do::Ask).shows(key(ShortcutId::Ask)));
    if here || mirror.open {
        items.push(item(screen_label(mirror.open, inputs.mirror_front), Do::Screen).shows(key(ShortcutId::ShowScreen)));
    }
    if mirror.open {
        if mirror.recording_since.is_some() {
            items.push(item("Stop recording", Do::Record));
        } else if mirror.live {
            items.push(item("Record phone screen", Do::Record).shows(key(ShortcutId::Record)));
        }
        items.push(item("Stop showing phone screen", Do::ScreenStop));
    }

    items.push(TrayItem::separator());
    let device = has(Feature::Device);
    if let Some(now) = phone.device.as_ref().filter(|_| device).map(|d| d.ringer) {
        let modes = [(Ringer::Normal, "Ring"), (Ringer::Vibrate, "Vibrate"), (Ringer::Silent, "Silent")];
        items.push(TrayItem::submenu("Ringer", modes.map(|(mode, label)| TrayItem::radio(label, mode == now, Do::Ringer(mode))).into()));
    }
    // Without the phone this computer still keeps its own Do not disturb.
    let dnd = if device { "Do not disturb" } else { "Do not disturb on this computer" };
    items.push(TrayItem::checkbox(dnd, inputs.dnd, Do::Dnd).shows(key(ShortcutId::Dnd)));
    if has(Feature::Deep) {
        items.push(match phone.deep.as_ref().filter(|d| d.active) {
            Some(deep) => {
                let on = deep.ends_at.map_or("on".into(), |ends| format!("until {}", until(local, ends, now)));
                item(&format!("Deep mode {on} · End"), Do::DeepEnd)
            }
            None => TrayItem::submenu("Start deep mode", deep_lengths(Do::DeepStart, key(ShortcutId::Deep))),
        });
    }
    let pause_key = key(ShortcutId::Pause);
    items.push(if inputs.paused_until > now {
        let until = until(local, inputs.paused_until, now);
        item(&format!("Notifications paused until {until} · Resume"), Do::Resume).shows(pause_key)
    } else {
        let lengths =
            vec![item("1 hour", Do::Pause(PauseLength::Hour)).shows(pause_key), item("Until tomorrow", Do::Pause(PauseLength::Tomorrow))];
        TrayItem::submenu("Pause notifications", lengths)
    });

    items.push(TrayItem::separator());
    if here {
        items.push(item("Send clipboard to phone", Do::SendClipboard).shows(key(ShortcutId::SendClipboard)));
        if has(Feature::Camera) {
            items.push(item("Take a photo with the phone", Do::Photo).shows(key(ShortcutId::Photo)));
        }
        if inputs.mic_on {
            items.push(item("Stop using the phone as mic", Do::Mic));
        } else if has(Feature::Mic) && inputs.mic_supported {
            items.push(item("Use the phone as mic", Do::Mic));
        }
        if inputs.headset_on {
            items.push(item("Stop playing sound on the phone", Do::Headset));
        } else if has(Feature::Headset) && inputs.headset_supported {
            items.push(item("Play sound on the phone", Do::Headset));
        }
        items.push(item("Find my phone", Do::FindPhone).shows(key(ShortcutId::FindPhone)));
    }
    if !phone.notifications.is_empty() {
        let mut recent: Vec<&Notif> = phone.notifications.iter().map(AsRef::as_ref).collect();
        recent.sort_by_key(|n| std::cmp::Reverse(n.time));
        let recent = recent.into_iter().take(RECENT);
        let rows = recent.map(|n| item(&notif_menu_label(n, snap.os), Do::Notification(n.key.clone()))).collect();
        items.push(TrayItem::submenu("Recent notifications", rows));
    }

    items.push(TrayItem::separator());
    items.push(item("Open CalmOS", Do::Open).shows(key(ShortcutId::Open)));
    items.push(item("Settings…", Do::Settings));
    items.push(update);
    items.push(item("Quit CalmOS", Do::Quit));
    tidy(items)
}

/// "25 min", "50 min" and "90 min", the shortcut's own length with its key.
pub(crate) fn deep_lengths<C>(start: impl Fn(u32) -> C, key: Option<&str>) -> Vec<MenuItem<C>> {
    let length = |minutes: u32| {
        let shown = if minutes == DEEP_LENGTHS[0] { key } else { None };
        MenuItem::item(format!("{minutes} min"), start(minutes)).shows(shown)
    };
    DEEP_LENGTHS.map(length).into()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::menu::{MenuKind, labels};
    use crate::testing::{notif, phone, snapshot, summary};
    use calm_logic::time::{fix, local};
    use calm_types::bridge::LivePhone;
    use calm_types::protocol::{DeepState, Otp};

    /// The tray at 3:15 PM on a Sunday, with every shortcut set to its own name.
    fn menu(snap: &Snapshot, change: impl FnOnce(&mut TrayInputs<'_>, Millis)) -> Vec<TrayItem> {
        let _fixed = fix("en-US", "Asia/Kolkata");
        let shortcuts = ShortcutId::ALL.iter().map(|id| (*id, id.to_string())).collect();
        let update = UpdateItem { label: "Check for updates".into(), does: Some(UpdateDo::Check) };
        let mut inputs = TrayInputs {
            mic_supported: false,
            mic_on: false,
            headset_supported: false,
            headset_on: false,
            dnd: false,
            paused_until: 0,
            mirror_front: false,
            update: &update,
            shortcuts: &shortcuts,
        };
        change(&mut inputs, now());
        tray_menu(snap, &inputs, now(), &local())
    }

    fn now() -> Millis {
        local().moment(2026, 12, 13, 15, 15)
    }

    fn plain(phone: LivePhone) -> Vec<TrayItem> {
        menu(&snapshot(Some(phone)), |_, _| ())
    }

    fn starting<'a>(items: &'a [TrayItem], start: &str) -> &'a TrayItem {
        items.iter().find(|item| item.label.starts_with(start)).unwrap_or_else(|| panic!("no {start}"))
    }

    fn code() -> Option<Otp> {
        let _fixed = fix("en-US", "Asia/Kolkata");
        Some(Otp { code: "123456".into(), app_name: "Bank".into(), time: now() - 60_000 })
    }

    #[test]
    fn with_no_phone_it_is_short_and_offers_pairing() {
        let items = menu(&snapshot(None), |_, _| ());
        assert_eq!(labels(&items), ["No phone paired", "-", "Pair a phone…", "Open CalmOS", "-", "Check for updates", "Quit CalmOS"]);
    }

    #[test]
    fn with_a_phone_here_it_groups_what_it_does() {
        let items = plain(phone());
        let want = [
            "Pixel 9 · 82% · Wi-Fi",
            "-",
            "Search or ask…",
            "Show phone screen",
            "-",
            "Ringer",
            "Do not disturb",
            "Start deep mode",
            "Pause notifications",
            "-",
            "Send clipboard to phone",
            "Take a photo with the phone",
            "Find my phone",
            "-",
            "Open CalmOS",
            "Settings…",
            "Check for updates",
            "Quit CalmOS",
        ];
        assert_eq!(labels(&items), want);
        let ringer: Vec<_> =
            starting(&items, "Ringer").items().iter().map(|i| (i.label.as_str(), i.kind == MenuKind::Radio(true))).collect();
        assert_eq!(ringer, [("Ring", false), ("Vibrate", true), ("Silent", false)]);
        for (label, shortcut) in [("Search or ask…", "ask"), ("Do not disturb", "dnd"), ("Find my phone", "findPhone")] {
            assert_eq!(starting(&items, label).key.as_ref().map(|key| key.accelerator.as_str()), Some(shortcut));
        }
        assert_eq!(labels(starting(&items, "Start deep mode").items()), ["25 min", "50 min", "90 min"]);
    }

    #[test]
    fn while_the_phone_is_away_what_works_here_stays() {
        let away = LivePhone { connected: false, otp: code(), notifications: vec![notif("a", "Messages", "Sam", 1).into()], ..phone() };
        let items = plain(away);
        let want = [
            "Pixel 9 is away, trying again…",
            "Copy code 123456",
            "-",
            "Search or ask…",
            "-",
            "Do not disturb on this computer",
            "Pause notifications",
            "-",
            "Recent notifications",
            "-",
            "Open CalmOS",
            "Settings…",
            "Check for updates",
            "Quit CalmOS",
        ];
        assert_eq!(labels(&items), want);
        assert_eq!(labels(starting(&items, "Recent").items()), ["Messages: Sam"]);
    }

    #[test]
    fn what_cannot_work_is_hidden_not_greyed() {
        let bare = plain(LivePhone { features: vec![], ..phone() });
        for label in ["Ringer", "Start deep mode", "Take a photo with the phone"] {
            assert!(!labels(&bare).contains(&label));
        }
        starting(&bare, "Do not disturb on this computer");
        for items in [bare, plain(phone()), plain(LivePhone { connected: false, ..phone() })] {
            assert!(!items[0].enabled && items[1..].iter().all(|item| item.enabled || item.is_separator()));
        }
    }

    #[test]
    fn several_phones_get_a_picker_under_the_status() {
        let mut snap = snapshot(Some(phone()));
        snap.phones.push(summary("b", "Nord 6", false));
        let items = menu(&snap, |_, _| ());
        assert_eq!(labels(&items)[..3], ["Pixel 9 · 82% · Wi-Fi", "Phone", "-"]);
        let rows: Vec<_> = items[1].items().iter().map(|i| (i.label.as_str(), i.kind == MenuKind::Radio(true))).collect();
        assert_eq!(rows, [("Pixel 9", true), ("Nord 6, away", false)]);
    }

    #[test]
    fn deep_mode_and_a_pause_say_when_they_end() {
        let deep = |ends_at| Some(DeepState { active: true, goal: None, ends_at, started_at: None });
        let ends = {
            let _fixed = fix("en-US", "Asia/Kolkata");
            now() + 60 * 60_000
        };
        assert_eq!(starting(&plain(LivePhone { deep: deep(Some(ends)), ..phone() }), "Deep").label, "Deep mode until 4:15 PM · End");
        assert_eq!(starting(&plain(LivePhone { deep: deep(None), ..phone() }), "Deep").label, "Deep mode on · End");
        let snap = snapshot(Some(phone()));
        let paused = |length| menu(&snap, |inputs, now| inputs.paused_until = pause_end(length, now, &local()));
        assert_eq!(starting(&paused(PauseLength::Hour), "Notifications").label, "Notifications paused until 4:15 PM · Resume");
        assert_eq!(starting(&paused(PauseLength::Tomorrow), "Notifications").label, "Notifications paused until 8:00 AM tomorrow · Resume");
        let over = menu(&snap, |inputs, now| inputs.paused_until = now - 1);
        assert_eq!(starting(&over, "Pause").items().len(), 2);
    }

    #[test]
    fn the_phone_screen_items_say_what_a_click_does() {
        let open = |live, recording: bool, front| {
            let mut snap = snapshot(Some(phone()));
            snap.mirror.open = true;
            snap.mirror.live = live;
            snap.mirror.recording_since = recording.then_some(1);
            labels(&menu(&snap, |inputs, _| inputs.mirror_front = front)).iter().map(|l| (*l).to_owned()).collect::<Vec<_>>()
        };
        assert_eq!(open(true, false, true)[3..6], ["Hide phone screen", "Record phone screen", "Stop showing phone screen"]);
        assert_eq!(open(false, false, false)[3..5], ["Bring phone screen to front", "Stop showing phone screen"]);
        assert_eq!(open(false, true, false)[4], "Stop recording");
    }

    #[test]
    fn a_saved_pause_comes_back_only_while_it_runs() {
        for (text, want) in [(r#"{"until":2000}"#, 2000), (r#"{"until":500}"#, 0), (r#"{"until":"soon"}"#, 0), ("{", 0)] {
            assert_eq!(saved_pause(Some(text), 1000), want);
        }
        assert_eq!(saved_pause(None, 1000), 0);
    }

    #[test]
    fn a_long_notification_is_cut_and_keeps_its_ampersand() {
        let sam = notif("a", "Messages", "Sam & Kim,\n see you at the old station at three", 1);
        let label = notif_menu_label(&sam, OsName::Darwin);
        assert!(label.starts_with("Messages: Sam & Kim, see") && label.ends_with('…') && label.chars().count() <= RECENT_CHARS);
        assert!(notif_menu_label(&sam, OsName::Linux).contains("Sam && Kim"));
    }
}
