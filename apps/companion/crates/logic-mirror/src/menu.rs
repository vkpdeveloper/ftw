//! The phone screen window's options menu, as plain data with a typed command on each pick.

use calm_types::bridge::{LauncherMenuState, MirrorDo, MirrorMenuState, MirrorPrefs, MirrorSize};

use crate::audio::{MUTE_HELP, MUTE_LABEL, MUTE_UNSUPPORTED, SOUND_LEVELS};
use crate::frame::NAMED_SIZES;
use crate::launcher::screen_label;
use crate::prefs::PrefChange;
use crate::shortcuts::Shortcut;
use crate::switches::MirrorTest;

/// What a pick does.
#[derive(Clone, Debug, PartialEq)]
pub enum MenuCommand {
    /// Saves a choice.
    Set(PrefChange),
    /// Goes to the window's own page.
    Do(MirrorDo),
    /// Closes the window, which stops the share.
    Close,
}

/// The mark beside an item.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Mark {
    None,
    Check(bool),
    /// One of a group.
    Radio(bool),
}

#[derive(Clone, Debug, PartialEq)]
pub struct MenuPick {
    pub label: String,
    pub mark: Mark,
    pub enabled: bool,
    /// Shown beside the item; the window takes the key itself.
    pub shortcut: Option<Shortcut>,
    /// A line under the item where the system's menus have one, and its tooltip.
    pub help: Option<&'static str>,
    pub command: MenuCommand,
}

#[derive(Clone, Debug, PartialEq)]
pub enum MenuItem {
    Pick(MenuPick),
    Submenu { label: &'static str, enabled: bool, items: Vec<MenuItem> },
    Separator,
}

impl MenuPick {
    fn new(label: impl Into<String>, command: MenuCommand) -> Self {
        Self { label: label.into(), mark: Mark::None, enabled: true, shortcut: None, help: None, command }
    }

    fn does(label: impl Into<String>, what: MirrorDo) -> Self {
        Self::new(label, MenuCommand::Do(what))
    }

    /// A choice that is `on` now; a pick turns it over.
    fn toggle(label: impl Into<String>, on: bool, change: impl Fn(bool) -> PrefChange) -> Self {
        Self::new(label, MenuCommand::Set(change(!on))).mark(Mark::Check(on))
    }

    fn mark(self, mark: Mark) -> Self {
        Self { mark, ..self }
    }

    fn enabled(self, enabled: bool) -> Self {
        Self { enabled, ..self }
    }

    fn shortcut(self, shortcut: Shortcut) -> Self {
        Self { shortcut: Some(shortcut), ..self }
    }

    fn help(self, help: &'static str) -> Self {
        Self { help: Some(help), ..self }
    }
}

impl From<MenuPick> for MenuItem {
    fn from(pick: MenuPick) -> Self {
        Self::Pick(pick)
    }
}

fn submenu(label: &'static str, items: Vec<MenuItem>) -> MenuItem {
    MenuItem::Submenu { label, enabled: true, items }
}

/// Advanced (the delay readout and the test switches) shows when its key is `held` as the menu
/// opens, and also while any of it is on, so it can always be turned off again.
pub fn shows_advanced(held: bool, prefs: &MirrorPrefs) -> bool {
    held || prefs.delay || prefs.low_latency || MirrorTest::ALL.iter().any(|test| test.chosen(prefs))
}

/// The options menu for what the window shows now. `desktops`: the system can keep the window on
/// every desktop ([`crate::window::WindowFloat::all_desktops`]).
pub fn options_menu(state: &MirrorMenuState, prefs: &MirrorPrefs, desktops: bool) -> Vec<MenuItem> {
    let recording = state.recording == Some(true);
    let mut menu: Vec<MenuItem> = vec![MenuPick::toggle("Always on top", prefs.on_top, PrefChange::OnTop).shortcut(Shortcut::OnTop).into()];
    if desktops {
        menu.push(MenuPick::toggle("Show on all desktops", prefs.all_desktops, PrefChange::AllDesktops).into());
    }
    menu.push(submenu("Size", sizes(prefs)));
    menu.push(MenuPick::does("Rotate", MirrorDo::Rotate).enabled(state.live).shortcut(Shortcut::Rotate).into());
    if state.turned {
        menu.push(MenuPick::does("Undo rotation", MirrorDo::Unrotate).into());
    }
    menu.push(MenuPick::toggle("Show frame", prefs.framed, PrefChange::Framed).into());
    menu.push(MenuItem::Separator);
    if state.control {
        menu.push(MenuPick::does("Stop controlling", MirrorDo::Stop).into());
    } else if state.take_control == Some(true) && state.live {
        menu.push(MenuPick::does("Take control", MirrorDo::Take).into());
    }
    menu.push(MenuPick::toggle("Keep phone awake while controlling", prefs.awake, PrefChange::Awake).enabled(state.control).into());
    if state.sound == Some(true) {
        menu.extend(sound(state, prefs));
    }
    if let Some(phone) = state.phone.as_ref().filter(|_| state.live) {
        menu.extend(phone_pages(phone));
    }
    menu.extend([
        MenuItem::Separator,
        MenuPick::does("Save screenshot", MirrorDo::Save).enabled(state.live).shortcut(Shortcut::Save).into(),
        MenuPick::does("Copy screenshot", MirrorDo::Copy).enabled(state.live).shortcut(Shortcut::Copy).into(),
        MenuPick::does(if recording { "Stop recording" } else { "Record video" }, MirrorDo::Record)
            .enabled(state.live || recording)
            .shortcut(Shortcut::Record)
            .into(),
        MenuItem::Separator,
    ]);
    if shows_advanced(state.advanced == Some(true), prefs) {
        menu.push(submenu("Advanced", advanced(state, prefs)));
    }
    menu.push(MenuPick::does("Keyboard and mouse…", MirrorDo::Keys).into());
    menu.push(MenuPick::new("Stop showing phone screen", MenuCommand::Close).into());
    menu
}

fn sizes(prefs: &MirrorPrefs) -> Vec<MenuItem> {
    let label = |size| match size {
        MirrorSize::Small => "Small",
        MirrorSize::Medium => "Medium",
        MirrorSize::Large => "Large",
        MirrorSize::Custom => "Custom",
    };
    NAMED_SIZES
        .iter()
        .map(|&(size, _)| MenuPick::new(label(size), MenuCommand::Set(PrefChange::Size(size))).mark(Mark::Check(prefs.size == size)).into())
        .collect()
}

/// Playing the phone's audio here and its volume, for a phone that can send its sound.
fn sound(state: &MirrorMenuState, prefs: &MirrorPrefs) -> Vec<MenuItem> {
    let mut items = vec![MenuItem::Separator, MenuPick::toggle("Play phone audio here", prefs.sound, PrefChange::Sound).into()];
    if state.mute == Some(true) {
        let help = if state.mute_unsupported == Some(true) { MUTE_UNSUPPORTED } else { MUTE_HELP };
        items.push(MenuPick::toggle(MUTE_LABEL, prefs.mute_phone, PrefChange::MutePhone).enabled(prefs.sound).help(help).into());
    }
    let level = |level: f64| {
        MenuPick::new(format!("{:.0}%", level * 100.0), MenuCommand::Set(PrefChange::SoundLevel(level)))
            .mark(Mark::Radio((prefs.sound_level - level).abs() < 0.01))
            .into()
    };
    items.push(MenuItem::Submenu { label: "Volume here", enabled: prefs.sound, items: SOUND_LEVELS.map(level).to_vec() });
    items
}

/// The phone's own pages, Do not disturb and profiles, as the page offers them under the phone.
fn phone_pages(phone: &LauncherMenuState) -> Vec<MenuItem> {
    let mut items: Vec<MenuItem> = phone.screens.iter().map(|&s| MenuPick::does(screen_label(s), MirrorDo::Open(s)).into()).collect();
    let mut toggles = Vec::new();
    if let Some(dnd) = &phone.dnd {
        toggles.push(MenuItem::Pick(if dnd.allowed {
            MenuPick::does("Do not disturb", MirrorDo::Dnd).mark(Mark::Check(dnd.on))
        } else {
            MenuPick::does("Allow Do not disturb on the phone", MirrorDo::Dnd)
        }));
    }
    if let Some(profiles) = &phone.profiles {
        let row = |p: &calm_types::bridge::LauncherProfile| {
            MenuPick::does(p.name.clone(), MirrorDo::Profile(p.id.clone())).mark(Mark::Radio(p.active)).into()
        };
        toggles.push(submenu("Profile", profiles.iter().map(row).collect()));
    }
    if !items.is_empty() && !toggles.is_empty() {
        items.push(MenuItem::Separator);
    }
    items.extend(toggles);
    if items.is_empty() { items } else { vec![MenuItem::Separator, submenu("Phone", items)] }
}

/// The delay readout, its stats, and the test switches.
fn advanced(state: &MirrorMenuState, prefs: &MirrorPrefs) -> Vec<MenuItem> {
    let mut items = vec![
        MenuPick::toggle("Show delay", prefs.delay, PrefChange::Delay).into(),
        MenuPick::does("Copy delay stats", MirrorDo::Stats).enabled(prefs.delay && state.live).into(),
        MenuItem::Separator,
        MenuPick::toggle("Low-latency encoder (test)", prefs.low_latency, PrefChange::LowLatency).into(),
    ];
    if state.tests == Some(true) {
        items.extend(MirrorTest::ALL.iter().map(|test| MenuPick::toggle(test.label(), test.chosen(prefs), |on| test.change(on)).into()));
    }
    items
}

#[cfg(test)]
mod tests {
    use calm_types::bridge::{LauncherDnd, LauncherProfile};
    use calm_types::protocol::LauncherScreen;

    use super::*;
    use crate::prefs::DEFAULT_PREFS;

    const IDLE: MirrorMenuState = MirrorMenuState {
        live: false,
        control: false,
        turned: false,
        sound: None,
        mute: None,
        mute_unsupported: None,
        recording: None,
        tests: None,
        take_control: None,
        advanced: None,
        phone: None,
    };

    /// "Label" for an item, "Label >" for a submenu, "-" for a line.
    fn outline(items: &[MenuItem]) -> Vec<String> {
        items
            .iter()
            .map(|item| match item {
                MenuItem::Pick(pick) => pick.label.clone(),
                MenuItem::Submenu { label, .. } => format!("{label} >"),
                MenuItem::Separator => "-".into(),
            })
            .collect()
    }

    fn pick<'a>(items: &'a [MenuItem], label: &str) -> &'a MenuPick {
        items
            .iter()
            .find_map(|i| {
                matches!(i, MenuItem::Pick(p) if p.label == label).then(|| if let MenuItem::Pick(p) = i { p } else { unreachable!() })
            })
            .expect(label)
    }

    fn sub<'a>(items: &'a [MenuItem], name: &str) -> &'a [MenuItem] {
        items
            .iter()
            .find_map(|i| if let MenuItem::Submenu { label, items, .. } = i { (*label == name).then_some(&items[..]) } else { None })
            .expect(name)
    }

    #[test]
    fn an_idle_window_offers_what_needs_no_phone() {
        let menu = options_menu(&IDLE, &DEFAULT_PREFS, false);
        assert_eq!(
            outline(&menu),
            [
                "Always on top",
                "Size >",
                "Rotate",
                "Show frame",
                "-",
                "Keep phone awake while controlling",
                "-",
                "Save screenshot",
                "Copy screenshot",
                "Record video",
                "-",
                "Keyboard and mouse…",
                "Stop showing phone screen",
            ]
        );
        for label in ["Rotate", "Keep phone awake while controlling", "Save screenshot", "Copy screenshot", "Record video"] {
            assert!(!pick(&menu, label).enabled, "{label}");
        }
        assert_eq!(pick(&menu, "Always on top").command, MenuCommand::Set(PrefChange::OnTop(true)));
        assert_eq!(pick(&menu, "Show frame").command, MenuCommand::Set(PrefChange::Framed(false)));
        assert_eq!(pick(sub(&menu, "Size"), "Medium").mark, Mark::Check(true));
        assert!(outline(&options_menu(&IDLE, &DEFAULT_PREFS, true)).contains(&"Show on all desktops".into()));
    }

    #[test]
    fn a_controlled_phone_with_sound_and_pages() {
        let state = MirrorMenuState {
            live: true,
            control: true,
            turned: true,
            sound: Some(true),
            mute: Some(true),
            recording: Some(true),
            phone: Some(LauncherMenuState {
                screens: vec![LauncherScreen::Apps],
                dnd: Some(LauncherDnd { on: true, allowed: false }),
                profiles: Some(vec![LauncherProfile { id: "w".into(), name: "Work".into(), active: true }]),
            }),
            ..IDLE
        };
        let menu = options_menu(&state, &DEFAULT_PREFS, false);
        let shown = outline(&menu);
        for label in ["Undo rotation", "Stop controlling", "Play phone audio here", "Volume here >", "Phone >", "Stop recording"] {
            assert!(shown.contains(&label.into()), "{label}");
        }
        assert_eq!(pick(&menu, MUTE_LABEL).help, Some(MUTE_HELP));
        assert_eq!(outline(sub(&menu, "Volume here"))[0], "25%");
        assert_eq!(pick(sub(&menu, "Volume here"), "100%").mark, Mark::Radio(true));
        let phone = sub(&menu, "Phone");
        assert_eq!(outline(phone), ["All apps", "-", "Allow Do not disturb on the phone", "Profile >"]);
        assert_eq!(pick(sub(phone, "Profile"), "Work").command, MenuCommand::Do(MirrorDo::Profile("w".into())));

        // An older phone, seen but not controlled.
        let state = MirrorMenuState { control: false, take_control: Some(true), sound: None, phone: None, ..state };
        let shown = outline(&options_menu(&state, &DEFAULT_PREFS, false));
        assert!(shown.contains(&"Take control".into()) && !shown.contains(&"Phone >".into()));
    }

    #[test]
    fn advanced_hides_until_its_key_is_held_or_something_in_it_is_on() {
        assert!(!shows_advanced(false, &DEFAULT_PREFS));
        assert!(shows_advanced(true, &DEFAULT_PREFS));
        for prefs in [
            MirrorPrefs { delay: true, ..DEFAULT_PREFS },
            MirrorPrefs { low_latency: true, ..DEFAULT_PREFS },
            MirrorPrefs { thermal: true, ..DEFAULT_PREFS },
        ] {
            assert!(shows_advanced(false, &prefs));
        }
        let state = MirrorMenuState { advanced: Some(true), ..IDLE };
        let menu = options_menu(&state, &DEFAULT_PREFS, false);
        assert_eq!(outline(sub(&menu, "Advanced")), ["Show delay", "Copy delay stats", "-", "Low-latency encoder (test)"]);
        let state = MirrorMenuState { tests: Some(true), ..state };
        let menu = options_menu(&state, &DEFAULT_PREFS, false);
        assert_eq!(pick(sub(&menu, "Advanced"), MirrorTest::Thermal.label()).command, MenuCommand::Set(PrefChange::Thermal(true)));
    }
}
