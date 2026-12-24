//! CalmOS's global shortcuts, each registered on its own: Ask, the other actions, and the keys
//! given to rows from the bar.
//!
//! A shortcut is checked against the system, the skhd config and the others before it is saved,
//! then registered; the system can still refuse it when another app holds it. What reads those
//! files and talks to the system is the caller's.

use std::collections::BTreeMap;

use calm_types::Millis;
use calm_types::Settings;
use calm_types::bridge::{BarShortcutState, KeyState, OsName, ShortcutId, ShortcutState};

use crate::hotkeys::{BarShortcut, Elsewhere, OwnShortcuts, ShortcutOwner, find_holder};
use crate::shortcuts::{Holder, at_default, configured_shortcut, default_shortcut, is_default_shortcut, refusal, same_shortcut};

/// How long the shortcuts step aside for a recording at most; call `pause(false)` after it.
pub const PAUSE_MAX_MS: Millis = 60_000;

/// The system's global shortcuts.
pub trait SystemKeys {
    /// Whether the system took it.
    fn register(&mut self, accelerator: &str) -> bool;
    fn unregister(&mut self, accelerator: &str);
}

pub struct ShortcutRegistry<K> {
    os: OsName,
    keys: K,
    /// What each one is registered as now.
    active: BTreeMap<ShortcutOwner, String>,
    /// Why a shortcut that is set is not working.
    notes: BTreeMap<ShortcutOwner, String>,
    /// While Settings records a shortcut, the others step aside so their keys reach the recorder.
    paused: bool,
}

/// Every CalmOS action's shortcut as set now, for the clash check.
pub fn own_shortcuts(settings: &Settings, os: OsName) -> OwnShortcuts {
    ShortcutId::ALL.iter().map(|id| (*id, configured_shortcut(settings, *id, os).to_owned())).collect()
}

impl<K: SystemKeys> ShortcutRegistry<K> {
    pub fn new(os: OsName, keys: K) -> Self {
        Self { os, keys, active: BTreeMap::new(), notes: BTreeMap::new(), paused: false }
    }

    /// The accelerator an action is registered as.
    pub fn registered(&self, id: ShortcutId) -> Option<&str> {
        self.active.get(&ShortcutOwner::Action(id)).map(String::as_str)
    }

    /// Whose key was pressed.
    pub fn owner_of(&self, accelerator: &str) -> Option<&ShortcutOwner> {
        self.active.iter().find(|(_, held)| same_shortcut(held, accelerator, self.os)).map(|(owner, _)| owner)
    }

    /// Each action's shortcut for Settings.
    pub fn states(&self, settings: &Settings) -> BTreeMap<ShortcutId, ShortcutState> {
        let state = |id: ShortcutId| ShortcutState {
            key: self.state(&ShortcutOwner::Action(id), configured_shortcut(settings, id, self.os)),
            default: default_shortcut(id, self.os).to_owned(),
            at_default: at_default(settings, id, self.os),
        };
        ShortcutId::ALL.iter().map(|id| (*id, state(*id))).collect()
    }

    /// The bar rows' keys as Settings shows them, in the order they were set.
    pub fn bar_states(&self, bar: &[BarShortcut]) -> Vec<BarShortcutState> {
        let state = |row: &BarShortcut| self.state(&ShortcutOwner::Bar(row.id.clone()), &row.accelerator);
        bar.iter().map(|row| BarShortcutState { id: row.id.clone(), title: row.title.clone(), state: state(row) }).collect()
    }

    fn state(&self, owner: &ShortcutOwner, accelerator: &str) -> KeyState {
        KeyState { accelerator: accelerator.to_owned(), on: self.active.contains_key(owner), note: self.notes.get(owner).cloned() }
    }

    /// Registers for real; while paused it only tests that the system takes it, and lets go again.
    fn register(&mut self, accelerator: &str) -> bool {
        let ok = self.keys.register(accelerator);
        if ok && self.paused {
            self.keys.unregister(accelerator);
        }
        ok
    }

    fn release(&mut self, owner: &ShortcutOwner) -> Option<String> {
        let old = self.active.remove(owner)?;
        if !self.paused {
            self.keys.unregister(&old);
        }
        Some(old)
    }

    fn release_all(&mut self) {
        if !self.paused {
            for accelerator in self.active.values() {
                self.keys.unregister(accelerator);
            }
        }
    }

    fn note(&mut self, owner: ShortcutOwner, holder: &Holder) {
        self.notes.insert(owner, format!("Couldn't set it. {}", refusal(holder, self.os)));
    }

    /// Sets `owner`'s key to `accelerator`, or turns it off with "". Refused, with the reason, when
    /// something else holds it; the old one stays then.
    pub fn set(
        &mut self,
        owner: ShortcutOwner,
        accelerator: &str,
        own: &OwnShortcuts,
        bar: &[BarShortcut],
        elsewhere: &Elsewhere,
    ) -> Result<(), String> {
        if accelerator.is_empty() {
            self.release(&owner);
            self.notes.remove(&owner);
            return Ok(());
        }
        if self.active.get(&owner).is_some_and(|old| same_shortcut(old, accelerator, self.os)) {
            return Ok(());
        }
        if let Some(holder) = find_holder(&owner, accelerator, self.os, own, bar, elsewhere) {
            return Err(refusal(&holder, self.os));
        }
        let old = self.release(&owner);
        if !self.register(accelerator) {
            if let Some(old) = old.filter(|old| self.register(old)) {
                self.active.insert(owner, old);
            }
            return Err(refusal(&Holder::Taken, self.os));
        }
        self.notes.remove(&owner);
        self.active.insert(owner, accelerator.to_owned());
        Ok(())
    }

    /// Registers every shortcut from scratch, as at launch. Defaults never chosen by the person are
    /// checked like a new one first; the rest, and the bar rows' keys, only need the system to take
    /// them. What fails stays off, with a note saying why.
    pub fn apply_all(&mut self, settings: &Settings, bar: &[BarShortcut], elsewhere: &Elsewhere) {
        self.release_all();
        self.active.clear();
        self.notes.clear();
        let own = own_shortcuts(settings, self.os);
        // Everything the person chose first, so a default never takes their keys.
        let (defaults, chosen): (Vec<ShortcutId>, Vec<ShortcutId>) =
            ShortcutId::ALL.iter().partition(|id| is_default_shortcut(settings, **id));
        let rows = bar.iter().map(|row| (ShortcutOwner::Bar(row.id.clone()), row.accelerator.as_str(), false));
        let actions = |ids: Vec<ShortcutId>, check| ids.into_iter().map(move |id| (ShortcutOwner::Action(id), id, check));
        let in_order: Vec<(ShortcutOwner, &str, bool)> = actions(chosen, false)
            .map(|(owner, id, check)| (owner, own[&id].as_str(), check))
            .chain(rows)
            .chain(actions(defaults, true).map(|(owner, id, check)| (owner, own[&id].as_str(), check)))
            .filter(|(_, accelerator, _)| !accelerator.is_empty())
            .collect();
        for (owner, accelerator, check) in in_order {
            let holder = if check { find_holder(&owner, accelerator, self.os, &own, bar, elsewhere) } else { None };
            if let Some(holder) = holder {
                self.note(owner, &holder);
            } else if self.register(accelerator) {
                self.active.insert(owner, accelerator.to_owned());
            } else {
                self.note(owner, &Holder::Taken);
            }
        }
    }

    /// Lets every key through to Settings while it records. The caller ends it after
    /// [`PAUSE_MAX_MS`] at the latest.
    pub fn pause(&mut self, on: bool) {
        if on == self.paused {
            return;
        }
        if on {
            self.release_all();
            self.paused = true;
            return;
        }
        self.paused = false;
        for (owner, accelerator) in std::mem::take(&mut self.active) {
            if self.keys.register(&accelerator) {
                self.active.insert(owner, accelerator);
            } else {
                self.note(owner, &Holder::Taken);
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::settings::defaults_for;
    use std::collections::BTreeSet;

    #[derive(Default)]
    struct Fake {
        on: BTreeSet<String>,
        /// Held by another app.
        taken: BTreeSet<String>,
    }

    impl SystemKeys for Fake {
        fn register(&mut self, accelerator: &str) -> bool {
            !self.taken.contains(accelerator) && self.on.insert(accelerator.to_owned())
        }
        fn unregister(&mut self, accelerator: &str) {
            self.on.remove(accelerator);
        }
    }

    const ASK: ShortcutOwner = ShortcutOwner::Action(ShortcutId::Ask);
    const FIND: ShortcutOwner = ShortcutOwner::Action(ShortcutId::FindPhone);

    fn row(accelerator: &str) -> BarShortcut {
        BarShortcut { id: "app:x".into(), title: "Open X".into(), accelerator: accelerator.into() }
    }

    #[test]
    fn a_default_never_takes_a_key_the_person_gave_to_something_else() {
        let settings = defaults_for(OsName::Linux, String::new());
        let screen = default_shortcut(ShortcutId::ShowScreen, OsName::Linux);
        let bar = [row(screen)];
        let mut registry = ShortcutRegistry::new(OsName::Linux, Fake::default());
        registry.apply_all(&settings, &bar, &Elsewhere::default());
        let state = &registry.states(&settings)[&ShortcutId::ShowScreen];
        assert!(!state.key.on && state.at_default);
        assert_eq!(state.key.note.as_deref(), Some("Couldn't set it. Open X from the bar already uses this"));
        assert!(registry.bar_states(&bar)[0].state.on);
        assert_eq!(registry.owner_of(screen), Some(&ShortcutOwner::Bar("app:x".into())));
        assert!(registry.registered(ShortcutId::CopyCode).is_some());
    }

    #[test]
    fn a_refused_change_keeps_the_old_key() {
        let mut settings = defaults_for(OsName::Linux, String::new());
        settings.shortcuts.insert(ShortcutId::FindPhone, "Alt+F".into());
        let keys = Fake { taken: ["Alt+G".to_owned()].into(), ..Fake::default() };
        let mut registry = ShortcutRegistry::new(OsName::Linux, keys);
        registry.apply_all(&settings, &[], &Elsewhere::default());
        let own = own_shortcuts(&settings, OsName::Linux);
        let mut set = |accelerator: &str| registry.set(FIND, accelerator, &own, &[], &Elsewhere::default());
        assert_eq!(set("Alt+G"), Err("Another app is already using this".into()));
        assert_eq!(set("CommandOrControl+Shift+Space"), Err("Search or ask already uses this".into()));
        assert_eq!(registry.registered(ShortcutId::FindPhone), Some("Alt+F"));
        assert!(registry.keys.on.contains("Alt+F"));
        assert_eq!(registry.set(FIND, "", &own, &[], &Elsewhere::default()), Ok(()));
        assert!(!registry.keys.on.contains("Alt+F"));
    }

    #[test]
    fn while_recording_nothing_stays_registered_and_what_was_lost_is_noted() {
        let settings = defaults_for(OsName::Linux, String::new());
        let own = own_shortcuts(&settings, OsName::Linux);
        let mut registry = ShortcutRegistry::new(OsName::Linux, Fake::default());
        registry.apply_all(&settings, &[], &Elsewhere::default());
        registry.pause(true);
        assert!(registry.keys.on.is_empty());
        assert_eq!(registry.set(FIND, "Alt+F", &own, &[], &Elsewhere::default()), Ok(()));
        assert!(registry.keys.on.is_empty());
        // Another app takes Ask's key meanwhile.
        registry.keys.taken.insert(settings.shortcut.clone());
        registry.pause(false);
        assert!(registry.keys.on.contains("Alt+F"));
        assert_eq!(registry.registered(ShortcutId::Ask), None);
        assert_eq!(registry.notes[&ASK], "Couldn't set it. Another app is already using this");
    }
}
