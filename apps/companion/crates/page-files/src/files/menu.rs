//! The right-click menu of a row or tile.

use std::rc::Rc;

use calm_logic::filenav::Place;
use calm_types::{Action, WindowKind};
use calm_ui::Ui;
use calm_ui::item_menu::ItemMenu;
use calm_ui::kit::menu::MenuItem;
use rune::{PointerPress, Tx};

use super::list::{Row, file_item, listed};
use super::{Files, entries_of, go, go_folder, manager, picked, pins, place, select_only, show_in_folder, work};

/// It acts on the selection when the row is in it, like Finder; otherwise it selects just that row.
pub fn open_for(ui: &mut Ui, tx: &mut Tx, at: PointerPress, key: &str) {
    if ui.page::<Files>().renaming.is_some() || listed(ui).rows.get(key).is_none() {
        return;
    }
    if !ui.page::<Files>().selected.contains(key) {
        select_only(ui, key);
    }
    let targets = picked(ui);
    ui.open_menu(WindowKind::Main, tx, at, move |ui| items(ui, &targets));
}

fn many(count: usize, one: &str, all: impl FnOnce(usize) -> String) -> String {
    if count > 1 { all(count) } else { one.to_owned() }
}

fn items(ui: &Ui, targets: &[Rc<Row>]) -> Vec<MenuItem> {
    let at = place(ui);
    let count = targets.len();
    let rows = targets.to_vec();
    if at == Place::Trash {
        let ids: Vec<String> = targets.iter().map(|row| row.key.clone()).collect();
        return vec![
            MenuItem::new(many(count, "Put back", |n| format!("Put back {n} items")))
                .on_press(move |ui, tx| work::put_back(ui, tx, ids.clone())),
            MenuItem::separator(),
            MenuItem::new("Delete for good").on_press(move |ui, tx| work::ask_erase(ui, tx, &rows)),
        ];
    }
    let entries = entries_of(targets);
    let files = !entries.is_empty() && entries.iter().all(|entry| !entry.dir);
    let one = if let [one] = targets { Some(one.clone()) } else { None };
    let dir = one.as_ref().filter(|row| row.entry.dir).map(|row| row.entry.clone());
    let mut items = vec![];
    if let Some(dir) = dir.clone() {
        items.push(MenuItem::new("Open").on_press(move |ui, tx| go_folder(ui, tx, &dir.path)));
    }
    if files {
        let entries = entries.clone();
        items.push(MenuItem::new("Open on computer").on_press(move |ui, _| {
            for entry in &entries {
                let item = file_item(entry);
                ui.ask(WindowKind::Main, |reply| Action::ItemOpen { item, reply }, |_, _, _| {});
            }
        }));
        // The kit keeps Open with to itself; it is the second in the menu it makes for one file.
        items.extend(one.as_ref().map(|row| ItemMenu::new(&file_item(&row.entry)).items(ui).swap_remove(1)));
    }
    if let Some(row) = one.clone().filter(|row| row.away || matches!(at, Place::Usage(_))) {
        items.push(MenuItem::new("Show in its folder").on_press(move |ui, tx| show_in_folder(ui, tx, &row.entry)));
    }
    if files || one.is_some() {
        items.push(MenuItem::separator());
    }
    let (down, copied, gone) = (entries.clone(), entries.clone(), entries);
    items.push(
        MenuItem::new(many(count, "Download", |n| format!("Download {n} items"))).on_press(move |ui, _| work::download(ui, down.clone())),
    );
    if files && ui.can_copy_files() {
        items.push(MenuItem::new(many(count, "Copy", |n| format!("Copy {n} files"))).on_press(move |ui, tx| work::copy(ui, tx, &copied)));
    }
    if let Some(row) = one {
        items.push(MenuItem::new("Rename").on_press(move |ui, tx| work::rename_start(ui, tx, &row.key, &row.entry)));
    }
    if let Some(dir) = dir {
        let label = if pins(ui).contains(&dir.path) { "Remove from sidebar" } else { "Pin to sidebar" };
        let path = dir.path.clone();
        items.push(MenuItem::new(label).on_press(move |ui, tx| work::pin(ui, tx, &dir)));
        if manager(ui) && !matches!(at, Place::Usage(_)) {
            items.push(MenuItem::new("See what takes space").on_press(move |ui, tx| go(ui, tx, Place::Usage(path.clone()))));
        }
    }
    items.push(MenuItem::separator());
    let label = if manager(ui) {
        many(count, "Move to Trash", |n| format!("Move {n} items to Trash"))
    } else {
        many(count, "Delete", |n| format!("Delete {n} items"))
    };
    items.push(MenuItem::new(label).on_press(move |ui, tx| work::remove(ui, tx, gone.clone())));
    items
}
