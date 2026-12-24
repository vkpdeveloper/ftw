use std::time::Duration;

use calm_types::{Action, WindowKind};
use calm_ui::{ACTION_TOAST, Toast, Ui};
use rune::Tx;

use super::page;

/// Clearing more than this many gets a longer Undo.
const MANY: usize = 10;
const MANY_UNDO: Duration = Duration::from_millis(6000);

/// Hides them now, and clears them on the phone once the toast's Undo is gone.
pub fn dismiss(ui: &mut Ui, tx: &mut Tx, keys: Vec<String>, words: String) {
    let wait = if keys.len() > MANY { MANY_UNDO } else { ACTION_TOAST };
    for key in &keys {
        let gone = key.clone();
        let timer = ui.after(tx, wait, move |ui, _| {
            page(ui).going.remove(&gone);
            ui.act(WindowKind::Main, Action::NotifDismiss { key: gone });
        });
        if let Some(was) = page(ui).going.insert(key.clone(), timer) {
            ui.cancel(was);
        }
    }
    let undo = move |ui: &mut Ui, tx: &mut Tx| {
        for key in &keys {
            if let Some(timer) = page(ui).going.remove(key) {
                ui.cancel(timer);
            }
        }
        tx.animated();
    };
    ui.show_toast(tx, Toast::new(words).action("Undo", undo).stays(wait));
}
