//! Settings > Shortcuts: every global shortcut can be set, changed or turned off, with the reason when one can't be
//! saved, and the keys that work while CalmOS is in front.

use std::collections::{BTreeMap, BTreeSet};

use calm_logic::buildshares::hidden_views;
use calm_logic_host::accelerator::shortcut_keys;
use calm_logic_host::appmenu::in_app_shortcuts;
use calm_logic_host::shortcuts::shortcut_label;
use calm_types::bridge::{KeyState, OsName, ShortcutId, ShortcutState};
use calm_types::{Action, WindowKind};
use calm_ui::icons::CANCEL_01;
use calm_ui::kit::Parts;
use calm_ui::{Look, Ui, motion};
use rune::{El, Tx, col, el, row};

use super::{here, here_mut};
use crate::parts::{detail, row_of, told};
use crate::recorder::{self, Recorded};

/// Whose key it is: one of CalmOS's own actions, or a row of the bar by its id.
#[derive(Clone, Debug, PartialEq, Eq, PartialOrd, Ord)]
enum Owner {
    Own(ShortcutId),
    Bar(String),
}

impl Owner {
    fn key(&self) -> String {
        match self {
            Self::Own(id) => format!("shortcut-{id}"),
            Self::Bar(id) => format!("shortcut-bar:{id}"),
        }
    }
}

#[derive(Default)]
pub struct Shortcuts {
    recording: Option<Owner>,
    refused: BTreeMap<Owner, String>,
    saving: BTreeSet<Owner>,
}

/// While a row records, CalmOS's own shortcuts step aside so their keys reach it.
fn record(ui: &mut Ui, owner: Owner) {
    let shortcuts = &mut here_mut(ui).shortcuts;
    shortcuts.refused.remove(&owner);
    if shortcuts.recording.replace(owner).is_none() {
        ui.act(WindowKind::Main, Action::ShortcutRecording { on: true });
    }
}

pub fn stop(ui: &mut Ui) {
    if here_mut(ui).shortcuts.recording.take().is_some() {
        ui.act(WindowKind::Main, Action::ShortcutRecording { on: false });
    }
}

/// Sets it to `accelerator`, or puts its default back with none.
fn save(ui: &mut Ui, owner: Owner, accelerator: Option<String>) {
    here_mut(ui).shortcuts.saving.insert(owner.clone());
    let answered = {
        let owner = owner.clone();
        move |ui: &mut Ui, _: &mut Tx, outcome: Result<(), String>| {
            let shortcuts = &mut here_mut(ui).shortcuts;
            shortcuts.saving.remove(&owner);
            match outcome {
                Ok(()) => shortcuts.refused.remove(&owner),
                Err(reason) => shortcuts.refused.insert(owner, reason),
            };
        }
    };
    ui.ask(
        WindowKind::Main,
        |reply| match (owner, accelerator) {
            (Owner::Own(id), Some(accelerator)) => Action::SetShortcut { id, accelerator, reply },
            (Owner::Own(id), None) => Action::ResetShortcut { id, reply },
            (Owner::Bar(id), accelerator) => Action::SetBarShortcut { id, accelerator: accelerator.unwrap_or_default(), row: None, reply },
        },
        answered,
    );
}

/// Hears the new keys while a row records. Typing in the search still types.
pub fn keys(ui: &Ui) -> Option<El> {
    let here = here(ui);
    let owner = here.shortcuts.recording.clone().filter(|_| !here.query.focused)?;
    Some(recorder::layer("record-keys", move |ui, _, recorded| {
        if let Recorded::Keys(accelerator) = recorded {
            save(ui, owner.clone(), Some(accelerator));
        }
        stop(ui);
    }))
}

pub fn section(ui: &Ui, look: Look) -> Vec<El> {
    let snap = &ui.snap;
    let own = ShortcutId::ALL.iter().filter_map(|id| {
        let state = snap.shortcuts.get(id)?;
        Some(shortcut_row(ui, look, Owner::Own(*id), shortcut_label(*id), &state.key, Some(state)))
    });
    let mut own: Vec<El> = own.collect();
    own.extend(snap.notes.shortcut.as_deref().map(|note| told(look, "Shortcut permission", note, None)));
    let mut groups = vec![look.group("Keyboard shortcuts", own)];
    if !snap.bar_shortcuts.is_empty() {
        let bar = snap.bar_shortcuts.iter().map(|bar| shortcut_row(ui, look, Owner::Bar(bar.id.clone()), &bar.title, &bar.state, None));
        groups.push(look.group("From the bar", bar));
    }
    let everywhere = "A shortcut here works everywhere, so it takes over the same keys inside other apps.";
    groups.push(col().w_full().px(6.0).pt(8.0).child(detail(look, everywhere)));
    groups.push(in_calmos(ui, look));
    groups
}

fn shortcut_row(ui: &Ui, look: Look, owner: Owner, label: &str, state: &KeyState, own: Option<&ShortcutState>) -> El {
    let shortcuts = &here(ui).shortcuts;
    let key = owner.key();
    let recording = shortcuts.recording.as_ref() == Some(&owner);
    let free = !shortcuts.saving.contains(&owner);
    let words = if let Some(refused) = shortcuts.refused.get(&owner) {
        Some(detail(look, refused.as_str()).color(look.ink_at(0.7)))
    } else if recording {
        Some(detail(look, "Press the new keys, or Esc"))
    } else if let Some(note) = &state.note {
        Some(detail(look, note.as_str()))
    } else {
        state.accelerator.is_empty().then(|| detail(look, "Off"))
    };
    let start = {
        let owner = owner.clone();
        move |ui: &mut Ui| record(ui, owner.clone())
    };
    let trailing = if recording {
        look.pill_on("Press keys", true).key(format!("{key}-stop")).on_press(|ui: &mut Ui, _: &mut Tx| stop(ui))
    } else {
        // Shows only when it would change something.
        let reset = own.filter(|own| !own.at_default).map(|own| {
            let owner = owner.clone();
            let back = if own.default.is_empty() { "Back to off, as it came" } else { "Back to the shortcut it came with" };
            quiet_button(look, "Reset")
                .key(format!("{key}-reset"))
                .help(back)
                .press_if(free, move |ui: &mut Ui| save(ui, owner.clone(), None))
        });
        let buttons = row().gap(6.0).center_y().maybe(reset);
        if state.accelerator.is_empty() {
            buttons.child(look.pill("Set").key(format!("{key}-set")).press_if(free, start))
        } else {
            let (off, tip) = if own.is_some() { ("Turn off", "Turn off") } else { ("Remove", "Remove") };
            let change = motion::pressable(el())
                .key(format!("{key}-change"))
                .radius(8.0)
                .padding(4.0)
                .hover_group()
                .role("button")
                .label(format!("Change the {label} shortcut, {}", shortcut_keys(&state.accelerator, ui.snap.os).join(" ")))
                .child(look.keys(&state.accelerator, ui.snap.os).group_opacity(if state.on { 1.0 } else { 0.45 }, 0.7))
                .press_if(free, start);
            let cross = motion::pressable(el())
                .key(format!("{key}-off"))
                .size(28.0, 28.0)
                .radius(14.0)
                .center()
                .hover_group()
                .hover_fill(look.surface)
                .role("button")
                .label(format!("{off} the {label} shortcut"))
                .help(tip)
                .child(look.icon(&CANCEL_01, 13.0).color(look.muted).group_color(look.ink))
                .press_if(free, move |ui: &mut Ui| save(ui, owner.clone(), Some(String::new())));
            buttons.child(change).child(cross)
        }
    };
    let title = look.text(15.0, label.to_owned());
    row_of(None, [Some(title), words].into_iter().flatten(), Some(trailing)).key(key)
}

/// Words that work as a button, as Reset does beside a pill.
pub fn quiet_button(look: Look, label: &str) -> El {
    motion::pressable(el().px(4.0))
        .hover_group()
        .role("button")
        .label(label)
        .child(look.text(13.0, label.to_owned()).color(look.ink_at(0.6)).group_color(look.ink))
}

/// The keys that work while CalmOS is in front: read only, so people can learn them.
fn in_calmos(ui: &Ui, look: Look) -> El {
    let keys = in_app_shortcuts(&hidden_views(ui.unshared()));
    let os = ui.snap.os;
    let main = key_list(look, os, keys.main.iter().map(|(label, accelerator)| (*label, accelerator.as_str())));
    let title = el().w_full().px(18.0).pt(12.0).child(detail(look, "In the phone screen window"));
    let screen = col().w_full().child(title).child(key_list(look, os, keys.phone_screen));
    look.group("In CalmOS", [main, screen])
}

fn key_list<'a>(look: Look, os: OsName, keys: impl IntoIterator<Item = (&'a str, &'a str)>) -> El {
    el().w_full().auto_fill_columns(220.0).gaps(0.0, 24.0).px(18.0).py(10.0).children(keys.into_iter().map(|(label, accelerator)| {
        row()
            .min_h(36.0)
            .gap(12.0)
            .center_y()
            .child(look.text(14.0, label.to_owned()).grow(1.0).min_w(0.0))
            .child(look.quiet_keys(accelerator, os))
    }))
}
