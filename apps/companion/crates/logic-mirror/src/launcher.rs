//! The phone buttons under the mirror and the More menu beside them.
//!
//! A phone that lists `launcher` opens its home screen's own pages, which show in the mirror. Those
//! and the More menu need no control: they are what the computer may already do from its own window.
//! Back, home and recents replay input on the phone, so they come with control only. An older phone
//! keeps the old five buttons, with control only.

use calm_types::bridge::{LauncherDnd, LauncherMenuState, LauncherProfile};
use calm_types::protocol::{ControlNav, DeviceStatus, LauncherScreen, ProfileState};
use calm_types::requests::VolumeLevel;
use serde_json::Value;

use crate::frame::Size;
use crate::util::{flag, number, round};

/// The `launcher.caps` reply: the pages that open now (a profile can hide some), and whether Do not
/// disturb can change.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct LauncherCaps {
    pub screens: Vec<LauncherScreen>,
    pub dnd_access: bool,
}

impl Default for LauncherCaps {
    /// Until the phone answers: every page, and Do not disturb as it says.
    fn default() -> Self {
        Self { screens: LauncherScreen::ALL.to_vec(), dnd_access: true }
    }
}

impl LauncherCaps {
    /// Reads the reply. Pages this computer doesn't know are left out.
    pub fn parse(reply: &Value) -> Option<Self> {
        let named = reply.get("screens")?.as_array()?;
        let has = |screen: &LauncherScreen| named.iter().any(|s| s.as_str() == Some(screen.as_str()));
        Some(Self {
            screens: LauncherScreen::ALL.iter().copied().filter(has).collect(),
            dnd_access: flag(reply, "dndAccess") != Some(false),
        })
    }
}

/// A button under the phone.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum PillButton {
    /// Replays one of the phone's own buttons; needs control.
    Nav(ControlNav),
    /// Opens a page of the phone's home screen.
    Open(LauncherScreen),
    /// Opens the More menu.
    More,
}

impl PillButton {
    pub const fn label(self) -> &'static str {
        match self {
            Self::Nav(nav) => nav_label(nav),
            Self::Open(screen) => screen_label(screen),
            Self::More => "More",
        }
    }

    /// What it does on the phone.
    pub const fn tip(self) -> &'static str {
        match self {
            Self::Nav(nav) => nav_label(nav),
            Self::Open(screen) => screen_tip(screen),
            Self::More => "More for the phone",
        }
    }
}

const fn nav_label(nav: ControlNav) -> &'static str {
    match nav {
        ControlNav::Back => "Back",
        ControlNav::Home => "Home",
        ControlNav::Recents => "Recent apps",
        ControlNav::Notifications => "Notifications",
        ControlNav::QuickSettings => "Quick settings",
        ControlNav::Lock => "Lock screen",
        ControlNav::VolumeUp => "Volume up",
        ControlNav::VolumeDown => "Volume down",
    }
}

/// A page's name, in the pill, the More menu and the window's own menu.
pub const fn screen_label(screen: LauncherScreen) -> &'static str {
    match screen {
        LauncherScreen::Notifications => "Notifications",
        LauncherScreen::Apps => "All apps",
        LauncherScreen::Search => "Search",
        LauncherScreen::Tasks => "Tasks",
        LauncherScreen::Settings => "Settings",
    }
}

pub const fn screen_tip(screen: LauncherScreen) -> &'static str {
    match screen {
        LauncherScreen::Notifications => "Open notifications on the phone",
        LauncherScreen::Apps => "Open all apps on the phone",
        LauncherScreen::Search => "Open search on the phone",
        LauncherScreen::Tasks => "Open tasks on the phone",
        LauncherScreen::Settings => "Open the home screen's settings on the phone",
    }
}

/// The buttons under the phone, in order; none hides the pill. `caps` is `None` for a phone without
/// `launcher`, and the default until one with it answers. `more`: the More menu holds something.
pub fn pill_buttons(control: bool, caps: Option<&LauncherCaps>, more: bool) -> Vec<PillButton> {
    use ControlNav::{Back, Home, Notifications, QuickSettings, Recents};
    let nav = |keys: &[ControlNav]| keys.iter().copied().filter(|_| control).map(PillButton::Nav).collect::<Vec<_>>();
    let Some(caps) = caps else { return nav(&[Back, Home, Recents, Notifications, QuickSettings]) };
    let mut out = nav(&[Back, Home, Recents]);
    let pages = [LauncherScreen::Notifications, LauncherScreen::Apps];
    out.extend(pages.into_iter().filter(|s| caps.screens.contains(s)).map(PillButton::Open));
    out.extend(more.then_some(PillButton::More));
    out
}

/// Shown under Do not disturb while it is not `allowed`.
pub const DND_REASON: &str = "Allow Do not disturb access on the phone first";

/// What the More menu holds.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct MoreMenu {
    /// Labelled by [`screen_label`] and [`screen_tip`].
    pub screens: Vec<LauncherScreen>,
    /// Not `allowed` until Do not disturb access is given on the phone ([`DND_REASON`]).
    pub dnd: Option<LauncherDnd>,
    /// Only with more than one profile to pick from.
    pub profile: Option<ProfileState>,
    pub volume: bool,
}

impl MoreMenu {
    pub fn is_empty(&self) -> bool {
        *self == Self::default()
    }
}

/// The More menu. `caps` as for [`pill_buttons`]: a phone without `launcher` gets an empty one.
/// `device` and `profile` are what the phone last said, while it lists those features.
pub fn more_menu(caps: Option<&LauncherCaps>, device: Option<&DeviceStatus>, profile: Option<&ProfileState>) -> MoreMenu {
    let Some(caps) = caps else { return MoreMenu::default() };
    let pages = [LauncherScreen::Search, LauncherScreen::Tasks, LauncherScreen::Settings];
    MoreMenu {
        screens: pages.into_iter().filter(|s| caps.screens.contains(s)).collect(),
        dnd: device.map(|d| LauncherDnd { on: d.dnd, allowed: caps.dnd_access }),
        profile: profile.filter(|p| p.profiles.len() > 1).cloned(),
        volume: device.is_some(),
    }
}

/// The window menu's phone items, for what the pill and the More menu offer now.
pub fn menu_state(pill: &[PillButton], more: &MoreMenu) -> LauncherMenuState {
    let opened = pill.iter().filter_map(|b| match b {
        PillButton::Open(screen) => Some(*screen),
        _ => None,
    });
    let profiles = |state: &ProfileState| {
        let row = |p: &calm_types::protocol::Profile| LauncherProfile {
            id: p.id.clone(),
            name: p.name.chars().take(60).collect(),
            active: p.id == state.id,
        };
        state.profiles.iter().take(20).map(row).collect()
    };
    LauncherMenuState {
        screens: opened.chain(more.screens.iter().copied()).collect(),
        dnd: more.dnd.clone(),
        profiles: more.profile.as_ref().map(profiles),
    }
}

/// The `device.volume` reply; an older phone leaves `min` out.
pub fn parse_volume(reply: &Value) -> Option<VolumeLevel> {
    let (level, max) = (number(reply, "level")?, number(reply, "max")?);
    let min = number(reply, "min").unwrap_or(0.0);
    (max > min).then(|| VolumeLevel { level: level.clamp(min, max), min, max })
}

/// How full the volume is, 0..1.
pub fn volume_share(volume: &VolumeLevel) -> f64 {
    (volume.level - volume.min) / (volume.max - volume.min)
}

/// Where the More menu opens: above the pill, growing upward.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct MorePlacement {
    pub x: f64,
    /// From the window's bottom.
    pub bottom: f64,
    pub width: f64,
    pub max_height: f64,
}

/// The More menu, `width` wide, its right edge at the More button's (`anchor_right`), kept inside
/// `window`. `pill_top` is the pill's top.
pub fn more_placement(window: Size, pill_top: f64, anchor_right: f64, width: f64) -> MorePlacement {
    const GAP: f64 = 8.0;
    const MARGIN: f64 = 8.0;
    let width = width.min(window.width - 2.0 * MARGIN).max(0.0);
    MorePlacement {
        x: round((anchor_right - width).min(window.width - MARGIN - width).max(MARGIN)),
        bottom: round(window.height - pill_top + GAP),
        width,
        max_height: round(pill_top - GAP - MARGIN).max(0.0),
    }
}

/// What of the window's own controls shows.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct FrameShows {
    pub controls: bool,
    pub more: bool,
}

/// The controls show while the pointer is near or once the share has `ended`, and for as long as
/// the More menu is open. The open menu is closed only by Escape, a click elsewhere or a pick, never
/// by the pointer: tying the two together made both flicker. `more_button`: the pill holds More.
pub const fn frame_shows(pointer_near: bool, ended: bool, more_open: bool, more_button: bool) -> FrameShows {
    let more = more_open && more_button;
    FrameShows { controls: pointer_near || ended || more, more }
}

#[cfg(test)]
mod tests {
    use calm_types::protocol::{Profile, Ringer};
    use serde_json::json;

    use super::*;
    use LauncherScreen::{Apps, Notifications, Search, Settings, Tasks};

    fn device(dnd: bool) -> DeviceStatus {
        DeviceStatus { battery: Some(80), charging: false, ringer: Ringer::Normal, dnd, dnd_sync: None, dnd_show: None }
    }

    fn profiles(ids: &[&str]) -> ProfileState {
        let profile = |id: &&str| Profile { id: (*id).into(), name: id.to_uppercase() };
        ProfileState { id: ids[0].into(), name: ids[0].to_uppercase(), profiles: ids.iter().map(profile).collect() }
    }

    fn caps(screens: &[LauncherScreen]) -> LauncherCaps {
        LauncherCaps { screens: screens.to_vec(), dnd_access: true }
    }

    fn labels(buttons: &[PillButton]) -> Vec<&'static str> {
        buttons.iter().map(|b| b.label()).collect()
    }

    #[test]
    fn the_buttons_each_phone_gets() {
        let all = LauncherCaps::default();
        let no_bell = caps(&[Apps, Search, Settings]);
        for (control, caps, more, buttons) in [
            (true, None, true, &["Back", "Home", "Recent apps", "Notifications", "Quick settings"][..]),
            (false, None, true, &[]),
            (true, Some(&all), true, &["Back", "Home", "Recent apps", "Notifications", "All apps", "More"]),
            (false, Some(&all), true, &["Notifications", "All apps", "More"]),
            (false, Some(&all), false, &["Notifications", "All apps"]),
            (true, Some(&no_bell), true, &["Back", "Home", "Recent apps", "All apps", "More"]),
        ] {
            assert_eq!(labels(&pill_buttons(control, caps, more)), buttons);
        }
        // With `launcher` the bell opens the home screen's page, not the system shade.
        assert_eq!(pill_buttons(true, Some(&all), false)[3], PillButton::Open(Notifications));
        assert_eq!(pill_buttons(true, None, false)[3], PillButton::Nav(ControlNav::Notifications));
        assert_eq!(PillButton::Open(Apps).tip(), "Open all apps on the phone");
    }

    #[test]
    fn the_more_menu_holds_what_the_phone_offers() {
        let all = LauncherCaps::default();
        assert!(more_menu(None, Some(&device(true)), Some(&profiles(&["personal", "work"]))).is_empty());

        let menu = more_menu(Some(&all), Some(&device(true)), Some(&profiles(&["personal", "work"])));
        assert_eq!(menu.screens, [Search, Tasks, Settings]);
        assert_eq!(menu.dnd, Some(LauncherDnd { on: true, allowed: true }));
        assert!(menu.volume && menu.profile.is_some() && !menu.is_empty());

        // One profile is no choice.
        let menu = more_menu(Some(&all), None, Some(&profiles(&["personal"])));
        assert_eq!(menu, MoreMenu { screens: vec![Search, Tasks, Settings], ..MoreMenu::default() });
        assert!(more_menu(Some(&caps(&[Notifications, Apps])), None, None).is_empty());

        let refused = LauncherCaps { dnd_access: false, ..all };
        assert_eq!(more_menu(Some(&refused), Some(&device(false)), None).dnd, Some(LauncherDnd { on: false, allowed: false }));
    }

    #[test]
    fn the_window_menu_offers_what_the_pill_and_more_offer() {
        let all = LauncherCaps::default();
        let more = more_menu(Some(&all), Some(&device(false)), Some(&profiles(&["personal", "work"])));
        let state = menu_state(&pill_buttons(false, Some(&all), true), &more);
        assert_eq!(state.screens, [Notifications, Apps, Search, Tasks, Settings]);
        assert_eq!(state.dnd, Some(LauncherDnd { on: false, allowed: true }));
        let rows = state.profiles.unwrap();
        assert_eq!(rows[0], LauncherProfile { id: "personal".into(), name: "PERSONAL".into(), active: true });
        assert!(!rows[1].active);
    }

    #[test]
    fn the_more_menu_opens_above_the_pill_inside_the_window() {
        let at = |w, h, top, right| more_placement(Size::new(w, h), top, right, 236.0);
        assert_eq!(at(400.0, 800.0, 740.0, 300.0), MorePlacement { x: 64.0, bottom: 68.0, width: 236.0, max_height: 724.0 });
        assert_eq!(at(400.0, 800.0, 740.0, 100.0).x, 8.0);
        assert_eq!(at(200.0, 500.0, 440.0, 190.0), MorePlacement { x: 8.0, bottom: 68.0, width: 184.0, max_height: 424.0 });
    }

    #[test]
    fn caps_keep_the_pages_this_computer_knows() {
        let read = |v: Value| LauncherCaps::parse(&v);
        assert_eq!(
            read(json!({ "screens": ["search", "widgets", "apps"], "dndAccess": false })),
            Some(LauncherCaps { screens: vec![Apps, Search], dnd_access: false })
        );
        assert_eq!(read(json!({ "screens": [] })), Some(caps(&[])));
        assert_eq!(read(json!({})), None);
        assert_eq!(read(json!(null)), None);
    }

    #[test]
    fn volume() {
        let read = |v: Value| parse_volume(&v);
        assert_eq!(read(json!({ "level": 20, "max": 15 })), Some(VolumeLevel { level: 15.0, min: 0.0, max: 15.0 }));
        assert_eq!(read(json!({ "level": 1, "min": 1, "max": 1 })), None);
        assert_eq!(read(json!({ "level": "loud", "max": 15 })), None);
        assert_eq!(volume_share(&VolumeLevel { level: 4.0, min: 1.0, max: 7.0 }), 0.5);
    }

    #[test]
    fn an_open_more_menu_stays_whatever_the_pointer_does() {
        for near in [true, false] {
            assert_eq!(frame_shows(near, false, true, true), FrameShows { controls: true, more: true });
            assert_eq!(frame_shows(near, false, false, true), FrameShows { controls: near, more: false });
        }
        assert_eq!(frame_shows(false, true, false, false), FrameShows { controls: true, more: false });
        // No More button, no menu, even if it was left open.
        assert_eq!(frame_shows(false, false, true, false), FrameShows { controls: false, more: false });
    }
}
