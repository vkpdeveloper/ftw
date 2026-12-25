//! Every page and window of the other crates, in one place.

use calm_types::View;
use calm_ui::Ui;
use calm_ui::shell::{PageSpec, Shell};
use rune::Tx;

use crate::{bench, windows};

pub fn pages() -> Vec<PageSpec> {
    let mut pages = Vec::from(calm_page_day::PAGES);
    pages.extend(calm_page_talk::PAGES);
    pages.extend(calm_page_files::PAGES);
    pages.push(calm_page_setup::PAGE);
    pages
}

/// Gives every page and window its state, before the first frame.
pub fn install(ui: &mut Ui) {
    let mut shell = Shell::new(pages()).lift(View::Files, calm_page_files::toast_lift).overlay(calm_page_files::viewer::layer);
    for overlay in calm_page_setup::OVERLAYS {
        shell = shell.overlay(overlay);
    }
    ui.install(shell);
    calm_page_day::install(ui, calm_page_setup::pairing);
    calm_page_talk::install(ui);
    calm_page_setup::install(ui);
    calm_page_files::install(ui);
    calm_windows::install(ui);
    calm_mirror::install(ui);
    ui.install(crate::popup::Popup::default());
}

/// Every window's turn, before it draws.
pub fn poll(ui: &mut Ui, now: f64, tx: &mut Tx) -> bool {
    let changed = windows::take_turn(ui, tx);
    bench::follow(ui);
    ui.poll(now, tx) || changed
}
