//! The app menu, the shortcuts that work inside CalmOS's own windows, and Help > Copy diagnostics.

use std::collections::BTreeMap;

use calm_logic::buildshares::hidden_views;
use calm_types::bridge::{OsName, ShortcutId, Snapshot, View};
use calm_types::protocol::Feature;

use crate::menu::MenuItem;
use crate::shortcuts::shortcut_label;
use crate::traymenu::{deep_lengths, screen_label};
use crate::updates::{UpdateDo, UpdateItem};

/// The View menu in dock order, each with the key that opens it with Command (Ctrl elsewhere): the
/// nine pages on 1 to 9, Assistant on 0.
pub const MENU_PAGES: [(View, &str, char); 10] = [
    (View::Home, "Home", '1'),
    (View::Notifications, "Notifications", '2'),
    (View::Messages, "Messages", '3'),
    (View::Calls, "Calls", '4'),
    (View::Photos, "Photos", '5'),
    (View::Files, "Phone files", '6'),
    (View::Apps, "Apps", '7'),
    (View::Lists, "Lists", '8'),
    (View::Time, "Screen time", '9'),
    (View::Chats, "Assistant", '0'),
];

pub const SETTINGS_ACCELERATOR: &str = "CmdOrCtrl+,";
/// The CalmOS website, as the first run links it.
pub const CALMOS_SITE: &str = "https://calmos.app";

/// The phone screen window's own keys.
pub mod mirror_keys {
    pub const SAVE: &str = "CmdOrCtrl+S";
    pub const COPY: &str = "CmdOrCtrl+Shift+C";
    pub const RECORD: &str = "CmdOrCtrl+Shift+R";
    pub const ROTATE: &str = "CmdOrCtrl+R";
    pub const ON_TOP: &str = "CmdOrCtrl+Shift+T";
}

/// The View menu's pages without `hidden` ones, as view, label and accelerator. The rest keep their
/// keys.
pub fn menu_pages(hidden: &[View]) -> impl Iterator<Item = (View, &'static str, String)> {
    MENU_PAGES.into_iter().filter(|(view, ..)| !hidden.contains(view)).map(|(view, label, key)| (view, label, format!("CmdOrCtrl+{key}")))
}

/// The shortcut that opens `view` inside CalmOS.
pub fn page_accelerator(view: View) -> Option<String> {
    if view == View::Settings {
        return Some(SETTINGS_ACCELERATOR.into());
    }
    menu_pages(&[]).find(|(page, ..)| *page == view).map(|(.., accelerator)| accelerator)
}

/// The keys that work while a CalmOS window is in front, as label and accelerator, for the
/// read-only list in Settings.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct InAppShortcuts {
    pub main: Vec<(&'static str, String)>,
    pub phone_screen: [(&'static str, &'static str); 5],
}

pub fn in_app_shortcuts(hidden: &[View]) -> InAppShortcuts {
    let pages = menu_pages(hidden).map(|(_, label, accelerator)| (label, accelerator));
    InAppShortcuts {
        main: pages.chain([("Settings", SETTINGS_ACCELERATOR.into()), ("Search the page", "CmdOrCtrl+F".into())]).collect(),
        phone_screen: [
            ("Save screenshot", mirror_keys::SAVE),
            ("Copy screenshot", mirror_keys::COPY),
            ("Record video", mirror_keys::RECORD),
            ("Rotate", mirror_keys::ROTATE),
            ("Always on top", mirror_keys::ON_TOP),
        ],
    }
}

/// What the system or the text field in front does itself.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Role {
    About,
    Hide,
    HideOthers,
    ShowAll,
    Quit,
    Undo,
    Redo,
    Cut,
    Copy,
    Paste,
    PastePlain,
    Delete,
    SelectAll,
    Minimize,
    Zoom,
    BringAllToFront,
    CloseWindow,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum AppCommand {
    Role(Role),
    Open(View),
    Update(UpdateDo),
    Screen,
    FindPhone,
    SendClipboard,
    Photo,
    DeepStart(u32),
    DeepEnd,
    Website,
    WhatsNew,
    CopyDiagnostics,
}

pub type AppItem = MenuItem<AppCommand>;

fn role(label: &str, role: Role, accelerator: &str) -> AppItem {
    let item = AppItem::item(label, AppCommand::Role(role));
    if accelerator.is_empty() { item } else { item.takes(accelerator) }
}

fn edit_menu(os: OsName) -> Vec<AppItem> {
    let mac = os == OsName::Darwin;
    let mut items = vec![
        role("Undo", Role::Undo, "CommandOrControl+Z"),
        role("Redo", Role::Redo, if os == OsName::Win32 { "Control+Y" } else { "Shift+CommandOrControl+Z" }),
        AppItem::separator(),
        role("Cut", Role::Cut, "CommandOrControl+X"),
        role("Copy", Role::Copy, "CommandOrControl+C"),
        role("Paste", Role::Paste, "CommandOrControl+V"),
    ];
    if mac {
        items.push(role("Paste and Match Style", Role::PastePlain, "Command+Alt+Shift+V"));
    }
    items.push(role("Delete", Role::Delete, ""));
    if !mac {
        items.push(AppItem::separator());
    }
    items.push(role("Select All", Role::SelectAll, "CommandOrControl+A"));
    items
}

fn window_menu(os: OsName) -> Vec<AppItem> {
    let mut items = vec![role("Minimize", Role::Minimize, "CommandOrControl+M"), role("Zoom", Role::Zoom, "")];
    if os == OsName::Darwin {
        items.extend([AppItem::separator(), role("Bring All to Front", Role::BringAllToFront, "")]);
    } else {
        items.push(role("Close", Role::CloseWindow, "CommandOrControl+W"));
    }
    items
}

/// CalmOS, Edit, View, Phone, Window and Help, each a submenu. The View menu lists the pages in dock
/// order on Cmd 1 to 9 and Assistant on Cmd 0; Settings is in the CalmOS menu on Cmd comma. The
/// Phone menu follows the phone in use, as the tray does. Windows and Linux show the same under Alt.
pub fn app_menu(snap: &Snapshot, update: &UpdateItem, mirror_front: bool, shortcuts: &BTreeMap<ShortcutId, String>) -> Vec<AppItem> {
    use AppCommand as Do;
    let os = snap.os;
    let mac = os == OsName::Darwin;
    let key = |id: ShortcutId| shortcuts.get(&id).map(String::as_str);

    let update = match update.does {
        Some(UpdateDo::Check) => AppItem::item("Check for updates…", Do::Update(UpdateDo::Check)),
        Some(does) => AppItem::item(update.label.as_str(), Do::Update(does)),
        None => AppItem::status(update.label.as_str()),
    };
    let mut calmos = vec![
        role("About CalmOS", Role::About, ""),
        update,
        AppItem::separator(),
        AppItem::item("Settings…", Do::Open(View::Settings)).takes(SETTINGS_ACCELERATOR),
        AppItem::separator(),
    ];
    if mac {
        calmos.extend([
            role("Hide CalmOS", Role::Hide, "Command+H"),
            role("Hide Others", Role::HideOthers, "Command+Alt+H"),
            role("Show All", Role::ShowAll, ""),
            AppItem::separator(),
        ]);
    }
    calmos.push(match os {
        OsName::Darwin => role("Quit CalmOS", Role::Quit, "Command+Q"),
        OsName::Linux => role("Quit", Role::Quit, "CommandOrControl+Q"),
        OsName::Win32 => role("Exit", Role::Quit, ""),
    });

    let live = snap.phone.as_ref();
    let here = live.is_some_and(|p| p.connected);
    let unshared = live.and_then(|p| snap.phones.iter().find(|s| s.id == p.id)).and_then(|s| s.unshared.as_deref());
    let hidden = hidden_views(unshared.unwrap_or_default());
    let view = menu_pages(&hidden).map(|(view, label, accelerator)| AppItem::item(label, Do::Open(view)).takes(accelerator));

    let has = |feature: Feature| here && live.is_some_and(|p| p.features.contains(&feature));
    let phone_item = |label: &str, command, id| AppItem::item(label, command).enabled_if(here).shows(key(id));
    let open = snap.mirror.open;
    let mut phone = vec![
        phone_item(screen_label(open, mirror_front), Do::Screen, ShortcutId::ShowScreen).enabled_if(here || open),
        phone_item("Find my phone", Do::FindPhone, ShortcutId::FindPhone),
        phone_item("Send clipboard", Do::SendClipboard, ShortcutId::SendClipboard),
    ];
    if has(Feature::Camera) {
        phone.push(phone_item("Take a photo", Do::Photo, ShortcutId::Photo));
    }
    if has(Feature::Deep) {
        let active = live.and_then(|p| p.deep.as_ref()).is_some_and(|d| d.active);
        phone.push(if active {
            AppItem::item("End deep mode", Do::DeepEnd)
        } else {
            AppItem::submenu("Start deep mode", deep_lengths(Do::DeepStart, key(ShortcutId::Deep)))
        });
    }

    let help = vec![
        AppItem::item("CalmOS website", Do::Website),
        AppItem::item("What's new", Do::WhatsNew),
        AppItem::separator(),
        AppItem::item("Copy diagnostics", Do::CopyDiagnostics),
    ];
    vec![
        AppItem::submenu("CalmOS", calmos),
        AppItem::submenu("Edit", edit_menu(os)),
        AppItem::submenu("View", view.collect()),
        AppItem::submenu("Phone", phone),
        AppItem::submenu("Window", window_menu(os)),
        AppItem::submenu("Help", help),
    ]
}

/// What Copy diagnostics needs besides the snapshot.
#[derive(Clone, Copy, Debug)]
pub struct Machine<'a> {
    pub os_version: &'a str,
    pub arch: &'a str,
    /// What the login keychain said last (macOS).
    pub keychain: Option<&'a str>,
    /// The tray's update item, or why this copy does not update itself.
    pub update: &'a str,
}

/// Help > Copy diagnostics: plain lines to paste into a bug report. Names, versions and states
/// only; no keys, addresses or messages.
pub fn diagnostics_text(snap: &Snapshot, machine: Machine<'_>) -> String {
    let focused = snap.phone.as_ref().map(|p| p.name.as_str());
    let mut lines = vec![
        format!("CalmOS {}", snap.version),
        format!("System: {} {} ({})", snap.os, machine.os_version, machine.arch),
        format!("Look: {}", snap.settings.look),
        format!("Updates: {}", machine.update),
        if snap.phones.is_empty() { "Phones: none paired".into() } else { format!("Phones: {}", snap.phones.len()) },
    ];
    for phone in &snap.phones {
        let state = match (phone.connected, phone.path) {
            (true, Some(path)) => format!("connected over {path}"),
            (true, None) => "connected".into(),
            (false, _) => "away".into(),
        };
        let kinds: Vec<&str> = phone.unshared.iter().flatten().map(|kind| kind.as_str()).collect();
        let unshared = if kinds.is_empty() { String::new() } else { format!(", can't share {}", kinds.join(", ")) };
        let in_use = if focused == Some(&phone.name) { " (in use)" } else { "" };
        lines.push(format!("  {}{in_use}: {state}{unshared}", phone.name));
    }
    if let Some(phone) = snap.phone.as_ref().filter(|p| !p.features.is_empty()) {
        let features: Vec<&str> = phone.features.iter().map(|f| f.as_str()).collect();
        lines.push(format!("Features: {}", features.join(", ")));
    }
    lines.extend(machine.keychain.filter(|k| !k.is_empty()).map(|k| format!("Login keychain: {k}")));
    lines.push("Shortcuts:".into());
    for (id, state) in &snap.shortcuts {
        let key = &state.key;
        let set = match (key.accelerator.as_str(), key.on) {
            ("", _) => "off".to_owned(),
            (accelerator, true) => accelerator.to_owned(),
            (accelerator, false) => format!("{accelerator} (not working)"),
        };
        let note = key.note.as_ref().map(|n| format!(" ({n})")).unwrap_or_default();
        lines.push(format!("  {}: {set}{note}", shortcut_label(*id)));
    }
    lines.join("\n") + "\n"
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testing::{phone, snapshot, summary};
    use calm_types::bridge::{LivePhone, Unshared};
    use calm_types::protocol::DeepState;

    #[test]
    fn hidden_pages_leave_and_the_rest_keep_their_keys() {
        let pages: Vec<_> = menu_pages(&hidden_views(&[Unshared::Texts, Unshared::Phonefiles])).collect();
        assert!(!pages.iter().any(|(view, ..)| matches!(view, View::Messages | View::Files)));
        assert!(pages.contains(&(View::Calls, "Calls", "CmdOrCtrl+4".into())));
        for (view, want) in [(View::Messages, "CmdOrCtrl+3"), (View::Chats, "CmdOrCtrl+0"), (View::Settings, "CmdOrCtrl+,")] {
            assert_eq!(page_accelerator(view).as_deref(), Some(want));
        }
        let main = in_app_shortcuts(&[View::Messages]).main;
        assert!(!main.iter().any(|(label, _)| *label == "Messages"));
        assert!(main.contains(&("Assistant", "CmdOrCtrl+0".into())));
    }

    #[test]
    fn the_phone_menu_follows_the_phone_in_use() {
        let update = UpdateItem { label: "Check for updates".into(), does: Some(UpdateDo::Check) };
        let menu = |phone: Option<LivePhone>, mirror_open: bool| {
            let mut snap = snapshot(phone);
            snap.mirror.open = mirror_open;
            let menus = app_menu(&snap, &update, false, &BTreeMap::new());
            assert_eq!(crate::menu::labels(&menus), ["CalmOS", "Edit", "View", "Phone", "Window", "Help"]);
            menus[3].items().iter().map(|item| (item.label.clone(), item.enabled)).collect::<Vec<_>>()
        };
        let rows = |list: &[(&str, bool)]| list.iter().map(|(label, on)| ((*label).to_owned(), *on)).collect::<Vec<_>>();
        let here = [("Show phone screen", true), ("Find my phone", true), ("Send clipboard", true), ("Take a photo", true)];
        assert_eq!(menu(Some(phone()), false), rows(&[&here[..], &[("Start deep mode", true)]].concat()));
        let deep = DeepState { active: true, goal: None, ends_at: None, started_at: None };
        assert_eq!(menu(Some(LivePhone { deep: Some(deep), ..phone() }), false), rows(&[&here[..], &[("End deep mode", true)]].concat()));
        // An open phone screen window can still be brought back while the phone is away.
        let away = LivePhone { connected: false, ..phone() };
        assert_eq!(
            menu(Some(away), true),
            rows(&[("Bring phone screen to front", true), ("Find my phone", false), ("Send clipboard", false)])
        );
    }

    #[test]
    fn diagnostics_list_versions_and_states_in_plain_lines() {
        let mut snap = snapshot(Some(LivePhone { name: "Nord 6".into(), features: vec![Feature::Device, Feature::Screen], ..phone() }));
        let mut work = summary("b", "Work phone", false);
        work.unshared = Some(vec![Unshared::Texts, Unshared::Calllog]);
        snap.phones.push(work);
        let machine = Machine {
            os_version: "15.1",
            arch: "arm64",
            keychain: Some("Phone has no unlock key for this Mac"),
            update: "Check for updates",
        };
        let text = diagnostics_text(&snap, machine);
        for line in [
            "CalmOS 1.2.3",
            "System: linux 15.1 (arm64)",
            "Phones: 2",
            "  Nord 6 (in use): connected over lan",
            "  Work phone: away, can't share texts, calllog",
            "Features: device, screen",
            "Login keychain: Phone has no unlock key for this Mac",
        ] {
            assert!(text.lines().any(|l| l == line), "{line}\n{text}");
        }
    }
}
