//! Every menu CalmOS shows, in one form: the engine's data on one side, and on the other the system's menus, the
//! kit's menu inside a window, or [`crate::popup`].

use std::collections::BTreeMap;

use calm_host::ShellEvent;
use calm_logic_host::accelerator::shortcut_text;
use calm_logic_host::appmenu::{AppCommand, AppItem, Role, app_menu};
use calm_logic_host::menu::{MenuItem as HostItem, MenuKind};
use calm_logic_host::updates::{UpdateRun, update_item};
use calm_logic_mirror::menu::{Mark, MenuItem as MirrorItem};
use calm_types::bridge::{OsName, Snapshot, UpdateStatus};
use calm_ui::icons::TICK_02;
use calm_ui::{MenuItem as KitItem, Ui};
use rune::{PopupItem, PopupMenu, Shortcut, TrayItem, Tx};

use crate::keys;

#[derive(Clone, Debug, PartialEq)]
pub enum Does {
    Tell(ShellEvent),
    Role(Role),
}

#[derive(Clone, Debug, PartialEq)]
pub enum Entry {
    Line,
    Item(Item),
    Sub { label: String, enabled: bool, items: Vec<Entry> },
}

#[derive(Clone, Debug, PartialEq)]
pub struct Item {
    pub label: String,
    /// `None` for an item that is no choice.
    pub mark: Option<bool>,
    pub enabled: bool,
    /// As the person reads it.
    pub key: Option<String>,
    /// The same for the system's menus, which write it themselves.
    pub hint: Option<Shortcut>,
    /// The shortcut the menu takes itself.
    pub takes: Option<String>,
    pub does: Option<Does>,
}

/// The tray's, a banner's or the app's menu.
pub fn entries<C: Clone>(items: &[HostItem<C>], os: OsName, does: &impl Fn(C) -> Does) -> Vec<Entry> {
    let each = items.iter().map(|item| {
        let mark = match &item.kind {
            MenuKind::Separator => return Entry::Line,
            MenuKind::Submenu(items) => {
                return Entry::Sub { label: item.label.clone(), enabled: item.enabled, items: entries(items, os, does) };
            }
            MenuKind::Plain => None,
            MenuKind::Checkbox(on) | MenuKind::Radio(on) => Some(*on),
        };
        Entry::Item(Item {
            label: item.label.clone(),
            mark,
            enabled: item.enabled,
            key: item.key.as_ref().map(|key| shortcut_text(&key.accelerator, os)),
            hint: item.key.as_ref().and_then(|key| keys::global(&key.accelerator)),
            takes: item.key.as_ref().filter(|key| key.taken).map(|key| key.accelerator.clone()),
            does: item.command.clone().map(does),
        })
    });
    each.collect()
}

/// The phone screen window's options.
pub fn mirror_entries(items: &[MirrorItem], os: OsName) -> Vec<Entry> {
    let each = items.iter().map(|item| match item {
        MirrorItem::Separator => Entry::Line,
        MirrorItem::Submenu { label, enabled, items } => {
            Entry::Sub { label: (*label).into(), enabled: *enabled, items: mirror_entries(items, os) }
        }
        MirrorItem::Pick(pick) => Entry::Item(Item {
            label: pick.label.clone(),
            mark: match pick.mark {
                Mark::None => None,
                Mark::Check(on) | Mark::Radio(on) => Some(on),
            },
            enabled: pick.enabled,
            key: pick.shortcut.map(|shortcut| shortcut.label(os == OsName::Darwin)),
            hint: pick.shortcut.and_then(|shortcut| keys::global(&shortcut.label(false).replace("Ctrl", "CmdOrCtrl"))),
            takes: None,
            does: Some(Does::Tell(ShellEvent::MirrorMenu(pick.command.clone()))),
        }),
    });
    each.collect()
}

pub fn app_entries(items: &[AppItem], os: OsName) -> Vec<Entry> {
    entries(items, os, &|command| match command {
        AppCommand::Role(role) => Does::Role(role),
        command => Does::Tell(ShellEvent::AppMenu(command)),
    })
}

/// The app menu off the Mac, where Alt shows it. The engine only sends it on the Mac, whose menu bar always does.
pub fn app_menu_now(snap: &Snapshot, mirror_front: bool) -> Vec<Entry> {
    let on = snap.shortcuts.iter().filter(|(_, state)| state.key.on);
    let shortcuts: BTreeMap<_, _> = on.map(|(id, state)| (*id, state.key.accelerator.clone())).collect();
    let (run, ready) = match &snap.update {
        UpdateStatus::Checking => (UpdateRun::Checking, None),
        UpdateStatus::Downloading { version } => (UpdateRun::Downloading(version.clone()), None),
        UpdateStatus::Ready { version } => (UpdateRun::Idle, Some(version.as_str())),
        UpdateStatus::Idle { .. } | UpdateStatus::Off { .. } => (UpdateRun::Idle, None),
    };
    app_entries(&app_menu(snap, &update_item(&run, ready), mirror_front, &shortcuts), snap.os)
}

/// What the shortcut pressed does, from any item of the menu that takes it.
pub fn taken<'a>(entries: &'a [Entry], pressed: &impl Fn(&str) -> bool) -> Option<&'a Does> {
    entries.iter().find_map(|entry| match entry {
        Entry::Line => None,
        Entry::Sub { items, .. } => taken(items, pressed),
        Entry::Item(item) => item.takes.as_deref().filter(|key| item.enabled && pressed(key)).and(item.does.as_ref()),
    })
}

// ---- the system's menus

/// The tray's items. Each id is a place in `picks`.
pub fn tray(entries: &[Entry], picks: &mut Vec<Does>) -> Vec<TrayItem> {
    let each = entries.iter().map(|entry| match entry {
        Entry::Line => TrayItem::Separator,
        Entry::Sub { label, enabled, items } => TrayItem::submenu(label, tray(items, picks)).enabled(*enabled),
        Entry::Item(item) => {
            let id = pick_id(item, picks);
            let made = match item.mark {
                Some(on) => TrayItem::check(id, &item.label, on),
                None => TrayItem::action(id, &item.label),
            };
            let made = made.enabled(item.enabled && item.does.is_some());
            match &item.hint {
                Some(key) => made.key_equivalent(key.clone()),
                None => made,
            }
        }
    });
    each.collect()
}

pub fn popup(entries: &[Entry], picks: &mut Vec<Does>) -> PopupMenu {
    entries.iter().fold(PopupMenu::new(), |menu, entry| match entry {
        Entry::Line => menu.separator(),
        Entry::Sub { label, enabled, items } => menu.submenu_enabled(label, popup(items, picks), *enabled),
        Entry::Item(item) => {
            let made = PopupItem::new(pick_id(item, picks), &item.label).enabled(item.enabled && item.does.is_some());
            let made = made.checked(item.mark == Some(true));
            menu.item(match &item.hint {
                Some(key) => made.key_equivalent(key.clone()),
                None => made,
            })
        }
    })
}

fn pick_id(item: &Item, picks: &mut Vec<Does>) -> String {
    match &item.does {
        Some(does) => {
            picks.push(does.clone());
            (picks.len() - 1).to_string()
        }
        None => String::from("words"),
    }
}

pub fn picked<'a>(picks: &'a [Does], id: &str) -> Option<&'a Does> {
    picks.get(id.parse::<usize>().ok()?)
}

/// The Mac's menu bar. Rune's own menus already have what the system or a text field does.
pub fn menu_bar(entries: &[Entry]) -> Vec<rune::MenuItem<Ui>> {
    let mut out = Vec::new();
    for (place, menu) in entries.iter().enumerate() {
        let Entry::Sub { label, items, .. } = menu else { continue };
        for item in items {
            let made = match item {
                Entry::Item(Item { does: Some(Does::Role(Role::About)), .. }) => continue,
                Entry::Item(Item { does: Some(Does::Role(_)), .. }) | Entry::Line => continue,
                item => bar_item(item),
            };
            // The first menu is the app's own.
            out.push(if place == 0 { made } else { made.menu(label) });
        }
    }
    out
}

fn bar_item(entry: &Entry) -> rune::MenuItem<Ui> {
    match entry {
        Entry::Line => rune::MenuItem::separator(),
        Entry::Sub { label, enabled, items } => rune::MenuItem::submenu(label, items.iter().map(bar_item)).enabled(*enabled),
        Entry::Item(item) => {
            let does = item.does.clone();
            let made = rune::MenuItem::with_action(&item.label, move |ui: &mut Ui, tx: &mut Tx| {
                if let Some(does) = &does {
                    crate::windows::run(ui, tx, does);
                }
            });
            let made = made.enabled(item.enabled && item.does.is_some());
            match &item.hint {
                Some(key) => made.key_equivalent(key.clone()),
                None => made,
            }
        }
    }
}

// ---- inside a window

/// For [`Ui::open_menu`], which opens submenus one level deep: a menu further in goes under its own name.
pub fn kit(entries: &[Entry]) -> Vec<KitItem> {
    kit_level(entries, true)
}

fn kit_level(entries: &[Entry], top: bool) -> Vec<KitItem> {
    let marked = entries.iter().any(|entry| matches!(entry, Entry::Item(Item { mark: Some(_), .. })));
    let mut out = Vec::new();
    for entry in entries {
        match entry {
            Entry::Line => out.push(KitItem::separator()),
            Entry::Sub { label, items, enabled: true } if top => out.push(KitItem::sub(label, kit_level(items, false))),
            Entry::Sub { label, enabled: false, .. } => out.push(KitItem::new(label).disabled(true)),
            Entry::Sub { label, items, .. } => {
                out.push(KitItem::words(label));
                out.extend(kit_level(items, false));
            }
            Entry::Item(item) => {
                let made = KitItem::new(&item.label).disabled(!item.enabled || item.does.is_none());
                let made = match item.mark {
                    Some(true) => made.icon(&TICK_02),
                    _ if marked => made.picture(None),
                    _ => made,
                };
                let made = item.key.iter().fold(made, |made, key| made.note(key));
                out.push(match item.does.clone() {
                    Some(does) => made.on_press(move |ui: &mut Ui, tx: &mut Tx| crate::windows::run(ui, tx, &does)),
                    None => made,
                });
            }
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use calm_logic_host::traymenu::TrayCommand;

    fn sample() -> Vec<Entry> {
        let items = [
            HostItem::status("Nord 6: here"),
            HostItem::separator(),
            HostItem::submenu("Pause", vec![HostItem::checkbox("For an hour", true, TrayCommand::Settings)]),
            HostItem::item("Open CalmOS", TrayCommand::Open),
        ];
        entries(&items, OsName::Linux, &|command| Does::Tell(ShellEvent::Tray(command)))
    }

    #[test]
    fn a_pick_in_the_tray_does_what_its_item_says() {
        let mut picks = Vec::new();
        let items = tray(&sample(), &mut picks);
        let TrayItem::Submenu { items: inner, .. } = &items[2] else { panic!("{items:?}") };
        let (TrayItem::Check { id: pause, checked: true, .. }, TrayItem::Action { id: open, .. }) = (&inner[0], &items[3]) else {
            panic!("{items:?}")
        };
        assert_eq!(picked(&picks, pause), Some(&Does::Tell(ShellEvent::Tray(TrayCommand::Settings))));
        assert_eq!(picked(&picks, open), Some(&Does::Tell(ShellEvent::Tray(TrayCommand::Open))));
        assert_eq!(picked(&picks, "words"), None);
        assert!(matches!(&items[0], TrayItem::Action { enabled: false, .. }));
    }

    #[test]
    fn a_shortcut_works_from_inside_a_submenu_unless_its_item_is_off() {
        let item = |on| HostItem::item("Settings…", TrayCommand::Settings).takes("CmdOrCtrl+,").enabled_if(on);
        let menu = |on| entries(&[HostItem::submenu("CalmOS", vec![item(on)])], OsName::Linux, &|c| Does::Tell(ShellEvent::Tray(c)));
        assert!(taken(&menu(true), &|key| key == "CmdOrCtrl+,").is_some());
        assert!(taken(&menu(false), &|key| key == "CmdOrCtrl+,").is_none());
        assert!(taken(&menu(true), &|_| false).is_none());
    }
}
