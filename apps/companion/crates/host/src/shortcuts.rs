//! The global shortcuts of quick actions and of rows in Search or ask.

use calm_logic_bar::keys::{BarKey, MAX_BAR_KEYS, keyable, with_bar_key, without_bar_key};
use calm_logic_host::hotkeys::ShortcutOwner;
use calm_logic_host::shortcuts::default_shortcut;
use calm_logic_host::usage::UsageSource;
use calm_types::action::BarKeyRow;
use calm_types::bridge::{ShortcutId, UsageFeature};

use crate::engine::{Engine, lock, now};

impl Engine {
    pub async fn set_shortcut(&self, id: ShortcutId, accelerator: &str, source: UsageSource) -> Result<(), String> {
        let accelerator = accelerator.trim();
        self.parts().shortcuts.set(ShortcutOwner::Action(id), accelerator, &self.settings(), &self.bar_shortcuts()).await?;
        self.edit_settings(|settings| {
            if id == ShortcutId::Ask {
                accelerator.clone_into(&mut settings.shortcut);
            } else {
                settings.shortcuts.insert(id, accelerator.into());
            }
        });
        self.used(UsageFeature::ShortcutChanged, source);
        self.changed();
        Ok(())
    }

    /// Back to the one it came with; only Ask's is written down, the others follow the default of their version.
    pub async fn reset_shortcut(&self, id: ShortcutId) -> Result<(), String> {
        let accelerator = default_shortcut(id, self.about.os);
        self.parts().shortcuts.set(ShortcutOwner::Action(id), accelerator, &self.settings(), &self.bar_shortcuts()).await?;
        self.edit_settings(|settings| {
            if id == ShortcutId::Ask {
                accelerator.clone_into(&mut settings.shortcut);
            } else {
                settings.shortcuts.remove(&id);
            }
        });
        self.changed();
        Ok(())
    }

    fn set_bar_keys(&self, keys: Vec<BarKey>) {
        self.edit_bar(|bar| bar.set_keys(keys, now()));
        self.changed();
    }

    /// A row's own key. Without `row` it only moves to another shortcut.
    pub async fn set_bar_shortcut(&self, id: &str, accelerator: &str, row: Option<BarKeyRow>, source: UsageSource) -> Result<(), String> {
        if !keyable(id) {
            return Err("This shortcut does not work here".into());
        }
        let accelerator = accelerator.trim();
        let owner = ShortcutOwner::Bar(id.into());
        let keys = lock(&self.bar).mirror.keys().to_vec();
        if accelerator.is_empty() {
            self.parts().shortcuts.set(owner, "", &self.settings(), &self.bar_shortcuts()).await?;
            self.set_bar_keys(without_bar_key(&keys, id));
            return Ok(());
        }
        let key = match row {
            Some(row) => BarKey::new(id, accelerator, row),
            None => keys.iter().find(|key| key.id == id).map(|key| BarKey { accelerator: accelerator.into(), ..key.clone() }),
        };
        let key = key.ok_or("This row can’t have a shortcut")?;
        if with_bar_key(&keys, key.clone()).is_none() {
            return Err(format!("Up to {MAX_BAR_KEYS} rows can have a shortcut"));
        }
        self.parts().shortcuts.set(owner, accelerator, &self.settings(), &self.bar_shortcuts()).await?;
        // Read again: another key may have been set meanwhile.
        let keys = lock(&self.bar).mirror.keys().to_vec();
        if let Some(keys) = with_bar_key(&keys, key) {
            self.set_bar_keys(keys);
        }
        self.used(UsageFeature::ShortcutChanged, source);
        Ok(())
    }

    /// Gives back every key a row has.
    pub async fn clear_bar_keys(&self) {
        let keys = lock(&self.bar).mirror.keys().to_vec();
        for key in keys {
            // Clearing one never fails.
            let _ = self.parts().shortcuts.set(ShortcutOwner::Bar(key.id), "", &self.settings(), &self.bar_shortcuts()).await;
        }
        self.set_bar_keys(Vec::new());
    }
}
