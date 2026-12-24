//! Settings > Phone screen: the window's everyday choices, the same ones its own menu has.

use calm_logic_mirror::audio::{MUTE_HELP, MUTE_LABEL};
use calm_types::action::SettingsPatch;
use calm_types::bridge::{MirrorPrefs, MirrorSize, OsName};
use calm_types::{Action, WindowKind};
use calm_ui::kit::{Choice, Row};
use calm_ui::{Look, Ui};
use rune::El;
use serde_json::Value;

use super::{here, here_mut, hold};
use crate::parts::told_waiting;

#[derive(Default)]
pub struct Screen {
    pub prefs: Option<MirrorPrefs>,
}

pub fn read(ui: &mut Ui) {
    ui.ask(
        WindowKind::Main,
        |reply| Action::MirrorPrefs { reply },
        |ui, tx, prefs| {
            hold(ui, tx);
            here_mut(ui).screen.prefs = Some(prefs);
        },
    );
}

/// Shows the change at once, then what the host kept.
fn set(ui: &mut Ui, pref: &str, value: impl Into<Value>) {
    let patch = SettingsPatch::from([(pref.to_owned(), value.into())]);
    let prefs = &mut here_mut(ui).screen.prefs;
    if let Some(changed) = prefs.as_ref().and_then(|prefs| with(prefs, &patch)) {
        *prefs = Some(changed);
    }
    ui.ask(WindowKind::Main, |reply| Action::MirrorSetPrefs { patch, reply }, |ui, _, prefs| here_mut(ui).screen.prefs = Some(prefs));
}

fn with(prefs: &MirrorPrefs, patch: &SettingsPatch) -> Option<MirrorPrefs> {
    let mut prefs = serde_json::to_value(prefs).ok()?;
    prefs.as_object_mut()?.extend(patch.clone());
    serde_json::from_value(prefs).ok()
}

fn pref_switch(look: Look, label: &str, pref: &'static str, on: bool) -> El {
    look.switch(on, label).key(format!("screen-{pref}")).on_press(move |ui: &mut Ui| set(ui, pref, !on))
}

fn toggle(look: Look, label: &str, pref: &'static str, on: bool) -> Row {
    look.row(label).trailing(pref_switch(look, label, pref, on))
}

pub fn section(ui: &Ui, look: Look) -> El {
    let Some(prefs) = &here(ui).screen.prefs else { return look.group("Phone screen", Vec::<El>::new()) };
    let custom = prefs.size == MirrorSize::Custom;
    let sizes =
        [Choice::new(MirrorSize::Small, "Small"), Choice::new(MirrorSize::Medium, "Medium"), Choice::new(MirrorSize::Large, "Large")];
    let size = look.row("Default size").trailing(look.segmented(
        "mirror-size",
        "Default size",
        (!custom).then_some(prefs.size),
        sizes,
        |ui, _, size| set(ui, "size", size.as_str()),
    ));
    let mut rows = vec![
        if custom { size.detail("Resized by hand. Pick one to go back to it.") } else { size }.el(),
        toggle(look, "Always on top", "onTop", prefs.on_top).el(),
    ];
    // Only macOS puts the window on every desktop.
    if ui.snap.os == OsName::Darwin {
        rows.push(
            toggle(look, "Show on all desktops", "allDesktops", prefs.all_desktops).detail("Off keeps it on the desktop it opened on").el(),
        );
    }
    rows.extend([
        toggle(look, "Show frame", "framed", prefs.framed).detail("The phone's frame around its screen").el(),
        toggle(look, "Keep phone awake while controlling", "awake", prefs.awake).el(),
        toggle(look, "Play phone audio here", "sound", prefs.sound).detail("When the phone can send its sound").el(),
        told_waiting(look, !prefs.sound, MUTE_LABEL, MUTE_HELP, Some(pref_switch(look, MUTE_LABEL, "mutePhone", prefs.mute_phone))),
    ]);
    look.group("Phone screen", rows)
}
