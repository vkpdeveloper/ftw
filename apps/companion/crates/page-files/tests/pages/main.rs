//! The pages in a window without a screen: what a person does, and what the host is asked.

mod browser;
mod carry;
mod photos;
mod shots;
mod viewer;

use calm_page_files::{PAGES, install, toast_lift};
use calm_types::View;
use calm_ui::shell::{Shell, main_view};
use calm_ui::testing::{Live, Stage};
use rune::{Key, KeyEvent, Mods, PhysicalInput};

pub const ROOT: &str = "/storage/emulated/0";

pub fn stage(view: View) -> Stage {
    Stage::window(main_view).with(move |ui| {
        ui.install(Shell::new(PAGES).lift(View::Files, toast_lift).overlay(calm_page_files::viewer::layer));
        install(ui);
        ui.view = view;
    })
}

pub fn file(path: &str) -> String {
    format!("file:{ROOT}/{path}")
}

pub fn has(live: &Live, key: &str) -> bool {
    live.elements().iter().any(|el| el.key.as_deref() == Some(key) && !el.exiting)
}

pub fn double(live: &mut Live, key: &str) {
    live.click(key);
    live.click(key);
    live.settle();
}

pub fn key(live: &mut Live, key: Key) {
    live.key(KeyEvent::from(key));
    live.settle();
}

/// With Ctrl held, as off the Mac.
pub fn held(live: &mut Live, key: Key) {
    live.key(KeyEvent { key, mods: Mods { cmd: true, ctrl: true, ..Mods::NONE } });
    live.settle();
}

pub fn click_with(live: &mut Live, key: &str, mods: Mods) {
    live.physical_input(PhysicalInput::Modifiers(mods));
    live.click(key);
    live.physical_input(PhysicalInput::Modifiers(Mods::NONE));
    live.settle();
}

/// The menu of a row, and one of its lines.
pub fn menu(live: &mut Live, key: &str, item: &str) {
    let (x, y) = live.find(key).unwrap_or_else(|| panic!("no {key}"));
    live.secondary_down(x, y);
    live.secondary_up(x, y);
    live.settle();
    named(live, "menuitem", item);
}

/// Presses what a screen reader calls `name`.
#[track_caller]
pub fn named(live: &mut Live, role: &str, name: &str) {
    if let Err(why) = live.try_click_by_role(role, name) {
        panic!("{role} {name}: {why:?}\n{:#?}", live.words());
    }
    live.settle();
}

/// The files up in the list, from top to bottom.
pub fn listed(live: &Live) -> Vec<String> {
    let all = live.elements();
    let mut rows: Vec<_> = all.iter().filter(|el| el.role == "option" && !el.exiting).collect();
    rows.sort_by(|a, b| (a.rect[1], a.rect[0]).partial_cmp(&(b.rect[1], b.rect[0])).expect("numbers"));
    rows.into_iter().filter_map(|el| Some(el.key.as_ref()?.rsplit('/').next()?.to_owned())).collect()
}

/// What a screen reader finds wrong with what is up.
#[track_caller]
pub fn reads_well(live: &Live) {
    let wrong = live.a11y_audit();
    assert!(wrong.is_empty(), "{wrong:#?}");
}
