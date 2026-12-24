//! Which windows get the state as it changes.
//!
//! A hidden or minimized window (main in the tray, the bar, the call card, the banners) gets nothing
//! while it is out of sight, only a mark that it is behind, and the newest state once it shows again.
//! During a transfer the state changes up to ten times a second; a window nobody sees should not
//! draw each one.

use std::collections::{HashMap, HashSet};

use calm_types::bridge::{Snapshot, WindowKind};
use calm_types::protocol::Feature;

/// The few parts a hidden window still acts on: main warms its lists when a phone connects, drops
/// the answers of a phone that was unpaired and asks again for what a page shows when its phone comes
/// back. Everything else waits until the window shows.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct WakeKey {
    phones: Vec<String>,
    phone: Option<String>,
    connected: bool,
    features: Vec<Feature>,
}

impl WakeKey {
    pub fn of(snap: &Snapshot) -> Self {
        let connected = snap.phone.as_ref().filter(|phone| phone.connected);
        Self {
            phones: snap.phones.iter().map(|phone| phone.id.clone()).collect(),
            phone: snap.phone.as_ref().map(|phone| phone.id.clone()),
            connected: connected.is_some(),
            features: connected.map(|phone| phone.features.clone()).unwrap_or_default(),
        }
    }
}

#[derive(Debug, Default)]
pub struct StateFanout {
    behind: HashSet<WindowKind>,
    /// The wake key of the last state each window got.
    keys: HashMap<WindowKind, WakeKey>,
}

impl StateFanout {
    /// Which of the open `windows` get a new state: those on screen (visible and not minimized), and
    /// hidden ones whose wake key moved. The rest are marked behind.
    pub fn send(&mut self, key: &WakeKey, windows: impl IntoIterator<Item = (WindowKind, bool)>) -> Vec<WindowKind> {
        let mut to = Vec::new();
        for (window, on_screen) in windows {
            if on_screen || self.keys.get(&window) != Some(key) {
                self.got(window, key.clone());
                to.push(window);
            } else {
                self.behind.insert(window);
            }
        }
        to
    }

    /// Whether a window about to show, or just shown, missed a state: give it the newest and say so
    /// with [`Self::got`].
    pub fn is_behind(&self, window: WindowKind) -> bool {
        self.behind.contains(&window)
    }

    /// The window has a state with this key, sent to it as it showed or read by it as it opened.
    pub fn got(&mut self, window: WindowKind, key: WakeKey) {
        self.behind.remove(&window);
        self.keys.insert(window, key);
    }

    /// The window closed. One opened later starts with nothing.
    pub fn closed(&mut self, window: WindowKind) {
        self.behind.remove(&window);
        self.keys.remove(&window);
    }
}

#[cfg(test)]
mod tests {
    use std::sync::Arc;

    use super::*;
    use crate::testing::{notif, phone, snapshot};
    use WindowKind::{Bar, Call, Main};

    fn away() -> WakeKey {
        WakeKey::default()
    }

    #[test]
    fn a_hidden_window_gets_nothing_until_it_shows() {
        let mut out = StateFanout::default();
        for window in [Main, Bar, Call] {
            out.got(window, away());
        }
        for _ in 0..3 {
            assert_eq!(out.send(&away(), [(Main, true), (Bar, false), (Call, false)]), [Main]);
        }
        assert!(!out.is_behind(Main) && out.is_behind(Call));
        out.got(Call, away());
        assert!(!out.is_behind(Call) && out.is_behind(Bar));
        out.closed(Bar);
        assert!(!out.is_behind(Bar));
    }

    #[test]
    fn a_hidden_window_gets_the_first_state_and_one_for_each_move_of_the_wake_key() {
        let mut out = StateFanout::default();
        assert_eq!(out.send(&away(), [(Main, false)]), [Main]);
        assert!(out.send(&away(), [(Main, false)]).is_empty());
        let connected = WakeKey { connected: true, ..away() };
        assert_eq!(out.send(&connected, [(Main, false)]), [Main]);
        assert!(out.send(&connected, [(Main, false)]).is_empty());
        assert!(out.is_behind(Main));
    }

    #[test]
    fn the_wake_key_moves_on_connect_features_switch_and_unpairing_only() {
        let base = snapshot(Some(phone()));
        let changed = |change: fn(&mut Snapshot)| {
            let mut snap = base.clone();
            change(&mut snap);
            WakeKey::of(&snap)
        };
        let moved = [
            WakeKey::of(&base),
            changed(|s| s.phone.as_mut().unwrap().connected = false),
            changed(|s| s.phone.as_mut().unwrap().features.push(Feature::Mic)),
            changed(|s| s.phone.as_mut().unwrap().id = "b".into()),
            changed(|s| {
                s.phone = None;
                s.phones.clear();
            }),
        ];
        for (i, key) in moved.iter().enumerate() {
            assert!(!moved[..i].contains(key), "{i}");
        }
        let busy = changed(|s| s.phone.as_mut().unwrap().notifications.push(Arc::new(notif("x", "App", "Hi", 1))));
        assert_eq!(busy, moved[0]);
    }
}
