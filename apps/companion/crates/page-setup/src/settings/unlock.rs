//! Settings > Phone as a remote, the unlock part: Unlock with phone, Approve sudo on my phone, and admin prompts.
//! Each is off until set up here and turned on for this Mac on the phone.

use calm_types::action::Secret;
use calm_types::bridge::{NearbyKind, Outcome, UnlockStatus};
use calm_types::{Action, Reply, WindowKind};
use calm_ui::kit::Parts;
use calm_ui::{Look, Ui, motion};
use rune::{El, TextEdit, Tx, col, el, row};

use super::{here, here_mut};
use crate::parts::{prose, toggle, told_waiting};

/// The password is held only while its sheet is open, and dropped as soon as the host has answered.
#[derive(Default)]
pub struct Unlock {
    asking: bool,
    password: TextEdit,
    working: bool,
}

const UNLOCK: &str = "Unlock this Mac with my phone";
const SUDO: &str = "Approve sudo on my phone";
const ADMIN: &str = "Admin prompts with my phone";

fn unlock_words(status: &UnlockStatus, nearby_off: bool) -> String {
    if status.unlock_on {
        if let Some(note) = &status.note {
            return note.clone();
        }
        return if nearby_off {
            "Turn on Nearby on your phone too, so this Mac knows it is close by".into()
        } else {
            format!("When you sit down with {} close by", phone(status))
        };
    }
    if status.phone_offers_unlock {
        "Types your password for you when your phone is close by, over USB or the same Wi-Fi".into()
    } else {
        "First turn on Unlock this computer for this Mac on your phone, in Settings > Computers".into()
    }
}

fn sudo_words(status: &UnlockStatus) -> String {
    if status.sudo_on {
        format!("sudo in Terminal shows the command on {} first. Your password still works.", phone(status))
    } else if status.phone_offers_sudo {
        "Approve sudo in Terminal with your fingerprint on the phone".into()
    } else {
        "First turn on Approve admin commands for this Mac on your phone, in Settings > Computers".into()
    }
}

fn admin_words(status: &UnlockStatus) -> String {
    if status.auth_stale {
        "Unlock with phone was turned off or moved to another phone, so admin prompts ask for your password. Turn this off and on again to use the phone.".into()
    } else if status.auth_on {
        format!(
            "Admin prompts in System Settings, Finder and installers ask {} for your fingerprint first. Your password still works. Keychain prompts still ask for the password.",
            phone(status)
        )
    } else if status.unlock_on {
        "Answer \"… is trying to modify system settings\" with your fingerprint. Keychain prompts still ask for the password.".into()
    } else {
        "First set up Unlock this Mac with my phone".into()
    }
}

fn phone(status: &UnlockStatus) -> &str {
    status.phone_name.as_deref().unwrap_or("your phone")
}

pub fn section(ui: &Ui, look: Look) -> Option<El> {
    let status = &ui.snap.unlock;
    if !status.unlock_supported && !status.sudo_supported {
        return None;
    }
    let working = here(ui).unlock.working;
    let switch = |label: &'static str, words: String, on: bool, waits: bool, key: &str, press: fn(&mut Ui, &mut Tx)| {
        told_waiting(look, waits, label, words, Some(look.switch(on, label).key(key.to_owned()).on_press(press)))
    };
    let mut rows: Vec<El> = Vec::new();
    if status.unlock_supported {
        let words = unlock_words(status, ui.snap.nearby.state == NearbyKind::PhoneOff);
        let waits = !status.unlock_on && !status.phone_offers_unlock;
        rows.push(switch(UNLOCK, words, status.unlock_on, waits, "unlock-switch", press_unlock));
    }
    if status.unlock_on {
        let first = toggle(look, "Ask on phone first", "unlockAskFirst", ui.snap.settings.unlock_ask_first);
        let first = first.detail("Each unlock waits for your fingerprint on the phone").el();
        rows.push(motion::row(first.key("unlock-first"), 0));
    }
    if status.sudo_supported {
        let waits = (!status.sudo_on && !status.phone_offers_sudo) || working;
        rows.push(switch(SUDO, sudo_words(status), status.sudo_on, waits, "sudo-switch", press_sudo));
    }
    if status.auth_supported {
        let waits = (!status.auth_on && !status.auth_stale && !status.unlock_on) || working;
        let on = status.auth_on || status.auth_stale;
        rows.push(switch(ADMIN, admin_words(status), on, waits, "admin-switch", press_admin));
    }
    if status.auth_on
        && let Some(words) = status.auth_problem.as_ref().or(status.auth_last.as_ref())
    {
        let update = status.auth_problem.as_ref().is_some_and(|problem| problem.contains("Press Update"));
        let fix = (status.auth_fix == Some(true)).then(|| {
            look.pill(if update { "Update" } else { "Fix" }).key("admin-fix").on_press(|ui: &mut Ui| {
                if !here(ui).unlock.working {
                    run(ui, |reply| Action::AuthInstall { reply });
                }
            })
        });
        let words = look.words(12.5, words.clone()).color(look.muted).grow(1.0).min_w(0.0);
        rows.push(row().w_full().gap(12.0).center_y().px(18.0).pb(12.0).pt(12.0).child(words).maybe(fix));
    }
    Some(look.group("Unlock with phone", rows))
}

fn press_unlock(ui: &mut Ui, tx: &mut Tx) {
    if ui.snap.unlock.unlock_on {
        ui.ask(WindowKind::Main, |reply| Action::UnlockForget { reply }, |ui, tx, ()| ui.toast(tx, "Your password is typed by hand again"));
    } else if ui.snap.unlock.phone_offers_unlock {
        here_mut(ui).unlock.asking = true;
    } else {
        ui.toast(tx, "Turn on Unlock this computer for this Mac on your phone first");
    }
}

fn press_sudo(ui: &mut Ui, tx: &mut Tx) {
    let status = &ui.snap.unlock;
    if here(ui).unlock.working {
        return;
    }
    if status.sudo_on {
        run(ui, |reply| Action::SudoUninstall { reply });
    } else if status.phone_offers_sudo {
        run(ui, |reply| Action::SudoInstall { reply });
    } else {
        ui.toast(tx, "Turn on Approve admin commands for this Mac on your phone first");
    }
}

fn press_admin(ui: &mut Ui, tx: &mut Tx) {
    let status = &ui.snap.unlock;
    if here(ui).unlock.working {
        return;
    }
    if status.auth_on || status.auth_stale {
        run(ui, |reply| Action::AuthUninstall { reply });
    } else if status.unlock_on {
        run(ui, |reply| Action::AuthInstall { reply });
    } else {
        ui.toast(tx, "Set up Unlock this Mac with my phone first");
    }
}

/// One install or removal at a time, and what came of it in a toast.
fn run(ui: &mut Ui, action: impl FnOnce(Reply<Outcome>) -> Action) {
    here_mut(ui).unlock.working = true;
    ui.ask(WindowKind::Main, action, |ui, tx, outcome| {
        here_mut(ui).unlock.working = false;
        ui.toast(tx, outcome.message);
    });
}

pub fn close(ui: &mut Ui) {
    let unlock = &mut here_mut(ui).unlock;
    (unlock.asking, unlock.password) = (false, TextEdit::default());
}

fn set_up(ui: &mut Ui, _: &mut Tx) {
    let unlock = &mut here_mut(ui).unlock;
    if unlock.password.text.is_empty() || std::mem::replace(&mut unlock.working, true) {
        return;
    }
    let password = Secret(unlock.password.text.clone());
    ui.ask(
        WindowKind::Main,
        |reply| Action::UnlockSetup { password, reply },
        |ui, tx, outcome| {
            let unlock = &mut here_mut(ui).unlock;
            (unlock.working, unlock.password) = (false, TextEdit::default());
            unlock.asking &= !outcome.ok;
            ui.toast(tx, outcome.message);
        },
    );
}

pub fn sheet(ui: &Ui, look: Look) -> Option<El> {
    let unlock = &here(ui).unlock;
    if !unlock.asking {
        return None;
    }
    let edit = &unlock.password;
    let ready = !edit.text.is_empty() && !unlock.working;
    let about = [
        "Type the password you use to unlock this Mac. It stays on this Mac, locked with a key only your phone holds.",
        "Unlocking works over USB or the same Wi-Fi, with the phone close by and unlocked by you in the last few minutes. After a restart, type it once yourself.",
    ];
    let about = col().w_full().gap(12.0).px(4.0).children(about.map(|words| prose(look, 14.0, words).color(look.muted)));
    let input = look
        .field_input(edit, look.style(14.5), "unlock-password", "Login password", |ui| &mut here_mut(ui).unlock.password)
        // Enter in a secure field that is not one line writes a line break into the password.
        .single_line()
        .secure()
        .on_mount(|_: &mut Ui, tx| {
            tx.live_only();
            tx.focus_when_shown("unlock-password", false);
        })
        .on_submit(set_up)
        .h_full()
        .grow(1.0)
        .min_w(0.0);
    let field = look.field_box(row().w_full().mt(16.0).h(48.0).radius(24.0).px(20.0).center_y(), edit.focused).child(input);
    let buttons = row()
        .w_full()
        .mt(20.0)
        .gap(8.0)
        .justify_end()
        .child(look.ghost_button("Cancel").key("unlock-cancel").on_press(|ui: &mut Ui| close(ui)))
        .child(look.solid_button(if unlock.working { "Setting up…" } else { "Set up" }).key("unlock-set-up").press_if(ready, set_up));
    Some(look.sheet("unlock-sheet", |ui, _| close(ui)).title("Unlock with phone").el([about, field, el().w_full().child(buttons)]))
}
