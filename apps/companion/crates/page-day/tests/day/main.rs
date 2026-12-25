//! The pages in a window without a screen: what a person does, and what the host is asked.

mod apps_time;
mod calls;
mod home;
mod lists;
mod shots;

use calm_types::View;
use calm_ui::Ui;
use calm_ui::testing::{Live, Stage};
use rune::{Cx, El, Key, KeyEvent, el, text};

fn pairing(_: &Ui, _: &mut Cx<Ui>) -> El {
    el().key("pairing").child(text("Pair a phone"))
}

/// One page of the crate with the fake phone. It is early afternoon there whenever the test runs: the phone's tasks
/// belong to the day before until 04:00, and the sample data is made for now.
pub fn stage(view: View) -> Stage {
    let ahead = 14 - (calm_logic::time::now() / 3_600_000) % 24;
    // These zones are named the other way round: GMT-5 is five hours ahead.
    std::mem::forget(calm_logic::time::fix("en-IN", &format!("Etc/GMT{:+}", -ahead)));
    let page = calm_page_day::PAGES.into_iter().find(|page| page.view == view).expect("a page of this crate");
    Stage::page(page).with(|ui| calm_page_day::install(ui, pairing))
}

/// Whether an element with this key is there to stay.
pub fn has(live: &Live, key: &str) -> bool {
    live.elements().iter().any(|info| info.key.as_deref() == Some(key) && !info.exiting)
}

pub fn escape(live: &mut Live) {
    live.key(KeyEvent::from(Key::Escape));
    live.settle();
}

pub fn enter(live: &mut Live) {
    live.key(KeyEvent::from(Key::Enter));
    live.settle();
}

/// Presses a button by its name: a toast's or a menu's.
pub fn button(live: &mut Live, role: &str, name: &str) {
    live.try_click_by_role(role, name).unwrap_or_else(|why| panic!("{role} {name}: {why:?}"));
    live.settle();
}

/// What a screen reader finds wrong with the page.
pub fn reads_well(view: View) {
    let live = stage(view).open();
    let wrong = live.a11y_audit();
    assert!(wrong.is_empty(), "{view}: {wrong:#?}");
}
