//! Settings > This computer, and About.

use calm_logic_host::updates::about_version;
use calm_types::bridge::{Look as LookName, OsName, UpdateStatus};
use calm_types::{Action, WindowKind};
use calm_ui::kit::{Choice, Parts};
use calm_ui::{Look, Ui};
use rune::{El, Tx, row};

use super::shortcuts::quiet_button;
use crate::parts::{chevron, set, setting_switch, toggle, told};

pub fn section(ui: &Ui, look: Look) -> El {
    let snap = &ui.snap;
    let settings = &snap.settings;
    let mac = snap.os == OsName::Darwin;
    let mut rows = vec![
        toggle(look, "Open at login", "startAtLogin", settings.start_at_login).el(),
        toggle(look, "Share clipboard", "clipboardSync", settings.clipboard_sync).detail("Copy on one, paste on the other").el(),
    ];
    rows.push(if mac {
        look.row("Send to phone from Finder").detail("Use Open With > CalmOS, or drop files on the Dock icon").el()
    } else {
        let how = if snap.os == OsName::Win32 {
            "Right-click a file, then Send to > Phone (CalmOS)"
        } else {
            "Adds Send to phone to Files, Dolphin and Nemo"
        };
        let label = "Send to phone in right-click menus";
        told(look, label, how, Some(setting_switch(look, label, "sendToMenus", settings.send_to_menus)))
    });
    rows.push(save_to(ui, look));
    if mac {
        let looks = [Choice::new(LookName::Liquid, "Glass"), Choice::new(LookName::Paper, "Solid")];
        rows.push(
            look.row("Look")
                .trailing(look.segmented("look", "Look", settings.look, looks, |ui, _, look| set(ui, "look", look.as_str())))
                .el(),
        );
        let dock = "Show in the Dock only while the window is open";
        rows.push(toggle(look, dock, "hideDockInBackground", settings.hide_dock_in_background).el());
    }
    rows.extend(snap.notes.tray.as_deref().map(|note| told(look, "Menu bar icon", note, None)));
    rows.extend(snap.notes.activity.as_deref().map(|note| told(look, "Screen time", note, None)));
    look.group("This computer", rows)
}

/// One folder for screenshots, recordings, photos, scans and files from the phone.
fn save_to(ui: &Ui, look: Look) -> El {
    let folder = &ui.snap.save_to;
    let words = if folder.missing {
        format!("The folder you chose isn't there now, so things go to {} meanwhile", folder.label)
    } else {
        format!("{}. Screenshots, recordings, photos, scans and files from the phone.", folder.label)
    };
    let reset = (folder.chosen || folder.missing).then(|| {
        quiet_button(look, "Reset").key("save-reset").help("Back to Downloads/CalmOS").on_press(|ui: &mut Ui, tx: &mut Tx| {
            ui.act(WindowKind::Main, Action::ResetSaveFolder);
            ui.toast(tx, "Saving to Downloads/CalmOS");
        })
    });
    let show = look.pill("Show").key("save-show").on_press(|ui: &mut Ui| ui.act(WindowKind::Main, Action::ShowSaveFolder));
    let change = look.pill("Change…").key("save-change").on_press(|ui: &mut Ui| {
        ui.ask(WindowKind::Main, |reply| Action::ChooseSaveFolder { reply }, |_, _, _| {});
    });
    let buttons = row().gap(8.0).center_y().maybe(reset).child(show).child(change);
    told(look, "Save to", words, Some(buttons)).key("save-to").help(folder.path.clone())
}

/// The version and its update state with Check, what's new, this computer's ID, and diagnostics for a bug report.
pub fn about(ui: &Ui, look: Look) -> Vec<El> {
    let snap = &ui.snap;
    let act = |action: fn() -> Action| move |ui: &mut Ui| ui.act(WindowKind::Main, action());
    let line = about_version(&snap.version, &snap.update);
    let version = look.row(line.title);
    let version = match line.sub {
        Some(sub) => version.detail(sub),
        None => version,
    };
    let version = match line.button {
        Some(button) => {
            let ready = matches!(snap.update, UpdateStatus::Ready { .. });
            version.trailing(look.pill_on(button.label, ready).key("update").press_if(button.enabled, act(|| Action::UpdateCheck)))
        }
        None => version,
    };
    let computer = look.row("This computer").trailing(look.text(13.5, snap.desktop_name.clone()).color(look.ink_at(0.6)));
    let computer = if snap.fingerprint.is_empty() {
        computer
    } else {
        computer.detail(format!("Computer ID {}, matches the one on your phone", in_fours(&snap.fingerprint)))
    };
    let news = look.row("What's new").trailing(chevron(look)).on_press(act(|| Action::WhatsNew)).el().key("whats-new");
    let diagnostics = look
        .row("Copy diagnostics")
        .detail("Versions and states for a bug report, nothing personal")
        .on_press(act(|| Action::CopyDiagnostics));
    vec![look.group("About", [version.el(), news, computer.el()]), look.group("Advanced", [diagnostics.el().key("diagnostics")])]
}

/// `ab12cd34` as `ab12 cd34`, the way the phone shows it.
fn in_fours(id: &str) -> String {
    let letters: Vec<char> = id.chars().collect();
    letters.chunks(4).map(String::from_iter).collect::<Vec<_>>().join(" ")
}
