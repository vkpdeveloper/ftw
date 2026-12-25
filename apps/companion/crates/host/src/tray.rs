//! The tray icon's menu and macOS' app menu, made again when something in them changed.

use std::collections::BTreeMap;

use calm_link::Store;
use calm_logic::time::local;
use calm_logic_host::appmenu::{AppItem, app_menu};
use calm_logic_host::traymenu::{TrayInputs, saved_pause, tray_menu, tray_refresh_at, tray_tooltip};
use calm_types::Millis;
use calm_types::bridge::{OsName, ShortcutId};

use crate::adapters::{headset_supported, mic_supported};
use crate::engine::{Engine, lock, now};
use crate::shell::Tray;

/// What the app last got.
#[derive(Default)]
pub(crate) struct Menus {
    tray: Option<Tray>,
    app: Option<Vec<AppItem>>,
    /// The state the clock turns next, such as a pause running out.
    at: Option<Millis>,
}

/// When banners show again; 0 when they do.
pub(crate) fn read_pause(store: &Store) -> Millis {
    let text = std::fs::read_to_string(store.path("pause.json")).ok();
    saved_pause(text.as_deref(), now())
}

impl Engine {
    /// The shortcuts that work, as the menus print them.
    fn working_shortcuts(&self) -> BTreeMap<ShortcutId, String> {
        let states = self.parts().shortcuts.states(&self.settings(), &self.bar_shortcuts()).0;
        states.into_iter().filter(|(_, state)| state.key.on).map(|(id, state)| (id, state.key.accelerator)).collect()
    }

    pub fn refresh_menus(&self) {
        let snap = self.newest();
        let parts = self.parts();
        let (update, shortcuts) = (parts.updates.item(), self.working_shortcuts());
        let (paused_until, now, mirror_front) = (*lock(&self.paused_until), now(), self.mirror_in_front());
        let inputs = TrayInputs {
            mic_supported: mic_supported(self.about.os),
            mic_on: parts.mic.active(),
            headset_supported: headset_supported(self.about.os),
            headset_on: parts.headset.active(),
            dnd: self.dnd_on(),
            paused_until,
            mirror_front,
            update: &update,
            shortcuts: &shortcuts,
        };
        let tray = Tray { tooltip: tray_tooltip(&snap), items: tray_menu(&snap, &inputs, now, &local()) };
        let app = (self.about.os == OsName::Darwin).then(|| app_menu(&snap, &update, mirror_front, &shortcuts));
        let (tray, app) = {
            let mut menus = lock(&self.menus);
            menus.at = tray_refresh_at(&snap, paused_until, now);
            let tray = (menus.tray.as_ref() != Some(&tray)).then_some(tray);
            let app = app.filter(|app| menus.app.as_ref() != Some(app));
            if let Some(tray) = &tray {
                menus.tray = Some(tray.clone());
            }
            if let Some(app) = &app {
                menus.app = Some(app.clone());
            }
            (tray, app)
        };
        if let Some(tray) = tray {
            self.shell.tray(tray);
        }
        if let Some(app) = app {
            self.shell.app_menu(app);
        }
        self.timers.tray.notify_one();
    }

    /// The system ticked an item that did not change after all: the menu goes out again as it is.
    pub fn refresh_tray(&self) {
        lock(&self.menus).tray = None;
        self.changed();
    }

    /// Runs with [`Engine::keep`]: the menus again when the clock alone changed them.
    pub fn tray_due(&self) -> Option<Millis> {
        let mut menus = lock(&self.menus);
        if menus.at.is_some_and(|at| at <= now()) {
            menus.at = None;
            drop(menus);
            // A pause that ran out is over for the windows too.
            self.changed();
            self.refresh_menus();
            return None;
        }
        menus.at
    }
}
