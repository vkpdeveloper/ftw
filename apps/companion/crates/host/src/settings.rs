//! Settings from the pages, and what each change does here at once.

use std::collections::BTreeMap;
use std::path::Path;
use std::sync::Arc;

use calm_files::sendto::set_send_menus;
use calm_logic_host::settings::{apply_settings_patch, clean_settings_patch, default_settings};
use calm_types::action::SettingsPatch;
use calm_types::bridge::{OsName, Settings};
use calm_types::protocol::Feature;

use crate::adapters::DeviceLink;
use crate::engine::{Engine, Here, lock, now};
use crate::shell::Choose;
use calm_types::WindowKind;

pub(crate) const PREFS: &str = "prefs.json";
/// These have actions of their own.
const ELSEWHERE: [&str; 4] = ["shortcut", "shortcuts", "bannerMuted", "saveFolder"];

/// What pages kept with `Action::KeepPref`.
pub(crate) fn read_prefs(profile: &Path) -> BTreeMap<String, String> {
    let text = std::fs::read_to_string(profile.join(PREFS)).unwrap_or_default();
    serde_json::from_str(&text).unwrap_or_default()
}

impl Engine {
    pub fn keep_pref(&self, key: String, value: Option<String>) {
        let prefs = {
            let mut prefs = lock(&self.prefs);
            match value {
                Some(value) => drop(prefs.insert(key, value)),
                None => drop(prefs.remove(&key)),
            }
            prefs.clone()
        };
        self.write(PREFS, &prefs);
    }

    pub fn set_settings(self: &Here, patch: &SettingsPatch) {
        let mut patch = clean_settings_patch(patch, &default_settings());
        patch.retain(|key, _| !ELSEWHERE.contains(&key.as_str()));
        if patch.is_empty() {
            return;
        }
        let before = self.settings();
        self.edit_settings(|settings| *settings = apply_settings_patch(settings, &patch));
        let after = self.settings();
        self.settings_changed(&patch, &before, &after);
        self.changed();
    }

    fn settings_changed(self: &Here, patch: &SettingsPatch, before: &Settings, after: &Arc<Settings>) {
        let parts = self.parts();
        if patch.contains_key("startAtLogin") {
            let (engine, on) = (self.clone(), after.start_at_login);
            self.spawn(async move {
                let Some(program) = engine.about.program.first() else { return };
                if let Err(error) = calm_system::system::set_start_at_login(&*engine.machine, on, program.as_ref()).await {
                    eprintln!("start at login: {error}");
                }
            });
        }
        if before.clipboard_sync != after.clipboard_sync {
            self.clip_wake.notify_one();
            for phone in self.paired() {
                phone.link.say_hello();
            }
        }
        if patch.contains_key("extensionToken") {
            parts.deep.drop_extensions();
        }
        if patch.contains_key("hideDockInBackground") && self.about.os == OsName::Darwin {
            if after.hide_dock_in_background { self.dock_to_background() } else { self.shell.dock(true) }
        }
        if before.look != after.look && self.about.os == OsName::Darwin {
            self.look_changed();
        }
        if before.send_to_menus != after.send_to_menus {
            let engine = self.clone();
            let on = after.send_to_menus;
            self.spawn(async move { set_send_menus(on, &engine.about.program, engine.about.packaged).await });
        }
        if before.bar_contacts != after.bar_contacts {
            self.bar_contacts_changed(after.bar_contacts);
        }
        parts.history.settings_changed(after);
        if before.notif_history != after.notif_history {
            for phone in self.paired().iter().filter(|phone| phone.has(Feature::NotifHistory)) {
                self.take_notif_log(phone);
            }
        }
        parts.deep.settings_changed();
        parts.nearby.poke();
        if before.agents_on != after.agents_on {
            self.apply_agent_server();
        }
        if before.share_usage != after.share_usage {
            lock(&self.usage).switch_on = after.share_usage;
        }
        if after.headset_auto && !before.headset_auto && !parts.headset.active() {
            let ready = self.focused().into_iter().chain(self.paired());
            let ready = ready.into_iter().find(|phone| parts.headset.can_start(Some(&DeviceLink::of(self, phone))));
            if let Some(phone) = ready {
                self.auto_start_headset(&phone, true);
            }
        }
    }

    /// Off, the contacts leave this computer at once.
    fn bar_contacts_changed(self: &Here, on: bool) {
        self.edit_bar(|bar| bar.set_contacts_on(on, now()));
        let phones = self.paired();
        if on {
            for phone in &phones {
                self.refresh_contacts(phone);
            }
            return;
        }
        let ids: Vec<String> = phones.iter().map(|phone| phone.id.clone()).collect();
        let engine = self.clone();
        self.spawn(async move { engine.parts().disk.drop_kind("contacts.list", &ids).await });
    }

    // ---- the save folder

    /// Asks the disk on a thread of its own: a network drive that went can take a minute to answer.
    pub(crate) fn look_at_save_folder(self: &Here) {
        let engine = self.clone();
        self.spawn(async move {
            let folder = engine.parts().save_folder.clone();
            if tokio::task::spawn_blocking(move || folder.look()).await.unwrap_or_default() {
                engine.changed();
            }
        });
    }

    fn set_save_folder(self: &Here, path: &str) {
        self.edit_settings(|settings| path.clone_into(&mut settings.save_folder));
        self.parts().save_folder.choose(path);
        self.changed();
        self.look_at_save_folder();
    }

    pub async fn choose_save_folder(self: &Here) -> bool {
        let start = self.parts().save_folder.seen().path.into();
        let chosen = self.shell.choose(WindowKind::Main, Choose::Folder { title: "Save to", button: "Choose", start }).await;
        if let Some(folder) = &chosen {
            self.set_save_folder(&folder.to_string_lossy());
        }
        chosen.is_some()
    }

    pub fn reset_save_folder(self: &Here) {
        self.set_save_folder("");
    }
}
