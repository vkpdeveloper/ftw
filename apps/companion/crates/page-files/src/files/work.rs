//! What the page does to files: copy here, send there, move, rename, delete, put back.

use std::path::PathBuf;
use std::rc::Rc;
use std::time::Duration;

use calm_logic::clashes::Going;
use calm_logic::filemove::{MoveAsk, Moving};
use calm_logic::filenav::{Place, can_move_to, folder_label, parent_of};
use calm_logic::filepins::{move_pins, toggle_pin};
use calm_types::bridge::{Named, NamedAt, Refused};
use calm_types::protocol::{Feature, PhoneEntry};
use calm_types::requests::{
    Deleted, FilesDelete, FilesList, FilesMkdir, FilesRename, FilesRestore, FilesRoots, FilesTrash, FilesTrashEmpty, FilesTrashed, Request,
};
use calm_types::{Action, WindowKind};
use calm_ui::Toast;
use calm_ui::{Look, Ui};
use rune::{El, TextEdit, Tx, row};

use super::clashes::{Trash, ask};
use super::list::{Row, State, file_item, listed};
use super::{
    Files, Renaming, change_pins, clear_query, clear_selection, folder, manager, phone_id, pick_when_listed, place, reload, roots,
    select_only,
};

/// Undo stays up longer than a plain toast.
const UNDO: Duration = Duration::from_secs(8);

/// What the sheet asks about before it is gone for good.
#[derive(Clone, Debug, PartialEq)]
pub struct Erasing {
    entries: Vec<PhoneEntry>,
    /// In the Trash.
    ids: Option<Vec<String>>,
    all: bool,
}

pub fn items_label(count: usize) -> String {
    if count == 1 { "1 item".into() } else { format!("{count} items") }
}

pub fn named(entries: &[PhoneEntry]) -> String {
    if let [one] = entries { one.name.clone() } else { items_label(entries.len()) }
}

fn say(ui: &mut Ui, tx: &mut Tx, why: Refused) {
    ui.toast(tx, if why.msg.is_empty() { "Could not do that".into() } else { why.msg });
}

/// These changed: what shows of them asks again now, the rest once it shows.
fn refresh(ui: &mut Ui, types: &[&str]) {
    ui.refresh_shown(Some(types), true);
}

fn trash_of(ui: &Ui) -> Option<Trash> {
    // The phone lets a file that arrived take the place of one with its name.
    ui.has(Feature::FilesReplace).then_some(Trash::Phone)
}

/// What is in a phone folder now. Nothing when it can't be read: then nothing is replaced either, and both are kept.
fn in_folder(ui: &Ui, path: &str, then: impl FnOnce(&mut Ui, &mut Tx, Vec<PhoneEntry>) + Send + 'static) {
    ui.request(FilesList { path: path.to_owned() }, move |ui, tx, answer| {
        then(ui, tx, answer.map(|list| list.entries).unwrap_or_default());
    });
}

fn split<T>(going: Vec<Going<T>>, path: impl Fn(&T) -> String) -> (Vec<T>, Vec<String>) {
    let replace = going.iter().filter(|one| one.replace).map(|one| path(&one.item)).collect();
    (going.into_iter().map(|one| one.item).collect(), replace)
}

/// What this computer's folder for files from the phone already has of these names.
fn saved_names(ui: &Ui, entries: &[PhoneEntry], then: impl FnOnce(&mut Ui, &mut Tx, Vec<Named>) + Send + 'static) {
    let names = entries.iter().map(|entry| entry.name.clone()).collect();
    ui.ask(WindowKind::Main, |reply| Action::SavedNames { names, reply }, then);
}

pub fn download(ui: &mut Ui, entries: Vec<PhoneEntry>) {
    if entries.is_empty() {
        return;
    }
    let phone = phone_id(ui);
    saved_names(ui, &entries.clone(), move |ui, tx, there| {
        let to = ui.snap.save_to.label.clone();
        ask(ui, tx, phone, entries, &there, to, Some(Trash::Computer), |ui, _, going| {
            let (entries, replace) = split(going, |entry| entry.path.clone());
            ui.ask(WindowKind::Main, |reply| Action::FilesDownload { entries, replace, reply }, |_, _, _| {});
        });
    });
}

/// The one the viewer shows, which is here already.
pub fn save_shown(ui: &mut Ui, _: &mut Tx, entry: PhoneEntry) {
    let phone = phone_id(ui);
    let entries = vec![entry];
    saved_names(ui, &entries.clone(), move |ui, tx, there| {
        let to = ui.snap.save_to.label.clone();
        ask(ui, tx, phone, entries, &there, to, Some(Trash::Computer), |ui, _, going| {
            for Going { item, replace } in going {
                let item = file_item(&item);
                ui.ask(WindowKind::Main, |reply| Action::ItemSave { item, replace, reply }, |_, _, _| {});
            }
        });
    });
}

pub fn copy(ui: &mut Ui, tx: &mut Tx, entries: &[PhoneEntry]) {
    if entries.iter().any(|entry| entry.dir) {
        return ui.toast(tx, "Use Download for folders");
    }
    ui.copy_items(WindowKind::Main, entries.iter().map(file_item).collect());
}

pub fn upload(ui: &mut Ui, _: &mut Tx, paths: Vec<PathBuf>, to: String) {
    if paths.is_empty() {
        return;
    }
    let phone = phone_id(ui);
    let of = paths.clone();
    ui.ask(
        WindowKind::Main,
        |reply| Action::LocalFiles { paths: of, reply },
        move |ui, _, files: Vec<NamedAt>| {
            // One that can't be read here still goes along, to be counted as not sent.
            let lost: Vec<PathBuf> =
                paths.into_iter().filter(|path| !files.iter().any(|file| file.path == path.to_string_lossy())).collect();
            in_folder(ui, &to.clone(), move |ui, tx, there| {
                let label = folder_label(&roots(ui), &to);
                let trash = trash_of(ui);
                if files.is_empty() {
                    return send(ui, to, label, lost, vec![]);
                }
                ask(ui, tx, phone, files, &there, label.clone(), trash, move |ui, _, going| {
                    let (files, replace) = split(going, |file| file.path.clone());
                    let paths = files.into_iter().map(|file| PathBuf::from(file.path)).chain(lost).collect();
                    send(ui, to, label, paths, replace);
                });
            });
        },
    );
}

fn send(ui: &mut Ui, folder: String, label: String, paths: Vec<PathBuf>, replace: Vec<String>) {
    ui.ask(
        WindowKind::Main,
        |reply| Action::FilesUpload { folder, paths, label, replace, reply },
        |ui, _, _| {
            ui.page_mut::<Files>().usage.forget();
            refresh(ui, &[FilesList::T, FilesRoots::T, FilesTrashed::T]);
        },
    );
}

/// "New folder", then "New folder 2" and so on.
fn free_folder_name<'a>(taken: impl Iterator<Item = &'a str>) -> String {
    let taken: std::collections::HashSet<String> = taken.map(str::to_lowercase).collect();
    let names = std::iter::once("New folder".to_owned()).chain((2..).map(|n| format!("New folder {n}")));
    names.into_iter().find(|name| !taken.contains(&name.to_lowercase())).unwrap_or_default()
}

pub fn new_folder(ui: &mut Ui, _: &mut Tx) {
    let Some(path) = folder(ui) else { return };
    // Every name counts, also one the filter or its dot keeps out of sight.
    let calm_ui::Load::Ready(list) = ui.query(&FilesList { path: path.clone() }) else { return };
    if listed(ui).state != State::Ready {
        return;
    }
    let name = free_folder_name(list.entries.iter().map(|entry| entry.name.as_str()));
    let life = ui.page::<Files>().life;
    ui.request(FilesMkdir { path, name }, move |ui, tx, answer| match answer {
        Err(why) => say(ui, tx, why),
        Ok(made) if ui.page::<Files>().life == life => {
            clear_query(ui);
            pick_when_listed(ui, vec![made.entry.path.clone()]);
            reload(ui, tx);
            select_only(ui, &made.entry.path);
            rename_start(ui, tx, &made.entry.path, &made.entry);
        }
        Ok(_) => {}
    });
}

/// Turns the name into a field, with the part before the ending picked.
pub fn rename_start(ui: &mut Ui, _: &mut Tx, key: &str, entry: &PhoneEntry) {
    let dot = if entry.dir { None } else { entry.name.rfind('.').filter(|dot| *dot > 0) };
    let mut edit = TextEdit::new(entry.name.clone());
    edit.set_selection(0, dot.unwrap_or(entry.name.len()));
    ui.page_mut::<Files>().renaming = Some(Renaming { key: key.to_owned(), edit });
}

/// Enter ends it and so does losing the focus after: only the first finds it still on.
pub fn rename_done(ui: &mut Ui) {
    let Some(Renaming { key, edit }) = ui.page_mut::<Files>().renaming.take() else { return };
    let Some(Row { entry, .. }) = listed(ui).rows.get(&key).cloned() else { return };
    let name = edit.text.trim().to_owned();
    if name.is_empty() || *edit.text == *entry.name {
        return;
    }
    ui.request(FilesRename { path: entry.path.clone(), name }, move |ui, tx, answer| match answer {
        Err(why) => say(ui, tx, why),
        Ok(now) => {
            let to = now.entry.path;
            change_pins(ui, |pins| _ = move_pins(pins, &entry.path, &to));
            ui.page_mut::<Files>().usage.forget();
            ui.page_mut::<Files>().selected = std::collections::HashSet::from([to.clone()]);
            pick_when_listed(ui, vec![to]);
            reload(ui, tx);
        }
    });
}

pub fn move_to(ui: &mut Ui, tx: &mut Tx, entries: Vec<PhoneEntry>, to: String) {
    if !manager(ui) {
        return ui.toast(tx, "Update CalmOS on the phone to move files here");
    }
    if !can_move_to(&entries, &to) {
        return;
    }
    // One that is in there already stays as it is.
    let coming: Vec<PhoneEntry> = entries.into_iter().filter(|entry| parent_of(&entry.path) != to).collect();
    let phone = phone_id(ui);
    in_folder(ui, &to.clone(), move |ui, tx, there| {
        let (label, trash) = (folder_label(&roots(ui), &to), trash_of(ui));
        ask(ui, tx, phone, coming, &there, label, trash, move |ui, tx, going| {
            let replaced = going.iter().filter(|one| one.replace).count();
            let moving = Moving::new(going, &to);
            step(ui, tx, moving, to, replaced);
        });
    });
}

/// Each step waits for the answer to the one before.
fn step(ui: &mut Ui, tx: &mut Tx, mut moving: Moving, to: String, replaced: usize) {
    match moving.next() {
        None => moved(ui, tx, moving, &to, replaced),
        Some(MoveAsk::Move(ask)) => ui.request(ask, move |ui, tx, answer| {
            moving.moved(answer);
            step(ui, tx, moving, to, replaced);
        }),
        Some(MoveAsk::Replace(ask)) => ui.request(ask, move |ui, tx, answer| {
            moving.replaced(answer);
            step(ui, tx, moving, to, replaced);
        }),
    }
}

fn moved(ui: &mut Ui, tx: &mut Tx, moving: Moving, to: &str, replaced: usize) {
    let done = match moving.done() {
        Ok(done) => done,
        Err(why) => return say(ui, tx, why),
    };
    let old = match replaced {
        0 => "",
        1 => ", old one in Trash",
        _ => ", old ones in Trash",
    };
    let words = if done.failed > 0 {
        format!("{} could not be moved", items_label(done.failed))
    } else if done.kept > 0 {
        format!("Moved, but {} could not replace the old one", items_label(done.kept))
    } else {
        format!("Moved {} to {}{old}", named(&done.entries), folder_label(&roots(ui), to))
    };
    ui.toast(tx, words);
    change_pins(ui, |pins| done.went.iter().for_each(|(from, at)| _ = move_pins(pins, from, at)));
    ui.page_mut::<Files>().usage.forget();
    if folder(ui).as_deref() == Some(to) {
        pick_when_listed(ui, done.entries.into_iter().map(|entry| entry.path).collect());
    }
    refresh(ui, &[FilesList::T, FilesTrashed::T]);
    reload_other(ui, tx);
}

/// [`reload`] after a [`refresh`] of the folders and the Trash, which must not be asked twice.
fn reload_other(ui: &mut Ui, tx: &mut Tx) {
    if matches!(place(ui), Place::Recent) || !super::filter_of(ui.page::<Files>()).is_empty() {
        reload(ui, tx);
    }
}

pub fn pin(ui: &mut Ui, tx: &mut Tx, entry: &PhoneEntry) {
    let was = super::pins(ui).contains(&entry.path);
    change_pins(ui, |pins| toggle_pin(pins, &entry.path));
    ui.toast(tx, if was { format!("{} is off the sidebar", entry.name) } else { format!("{} is in the sidebar", entry.name) });
}

pub fn undo(ui: &mut Ui, tx: &mut Tx) -> bool {
    let Some(ids) = ui.page_mut::<Files>().undoable.take() else { return false };
    put_back(ui, tx, ids);
    true
}

pub fn put_back(ui: &mut Ui, _: &mut Tx, ids: Vec<String>) {
    ui.page_mut::<Files>().undoable = None;
    ui.request(FilesRestore { ids }, |ui, tx, answer| {
        clear_selection(ui);
        match answer {
            Err(why) => say(ui, tx, why),
            Ok(back) => {
                let words = match back.failed.unwrap_or(0) {
                    0 => format!("Put back {}", named(&back.entries)),
                    failed => format!("{} could not be put back", items_label(failed as usize)),
                };
                ui.toast(tx, words);
                ui.page_mut::<Files>().usage.forget();
                if folder(ui).is_some() {
                    pick_when_listed(ui, back.entries.into_iter().map(|entry| entry.path).collect());
                }
                refresh(ui, &[FilesList::T, FilesTrashed::T]);
                reload_other(ui, tx);
            }
        }
    });
}

/// To the Trash at once, with Undo. A phone without one deletes for good, so that asks first.
pub fn remove(ui: &mut Ui, tx: &mut Tx, entries: Vec<PhoneEntry>) {
    if entries.is_empty() {
        return;
    }
    if !manager(ui) {
        ui.page_mut::<Files>().confirm = Some(Erasing { entries, ids: None, all: false });
        return tx.animated();
    }
    let paths = entries.iter().map(|entry| entry.path.clone()).collect();
    ui.request(FilesTrash { paths }, move |ui, tx, answer| {
        match answer {
            Err(why) => say(ui, tx, why),
            Ok(gone) => {
                let ids: Vec<String> = gone.items.iter().map(|item| item.id.clone()).collect();
                let items: Vec<PhoneEntry> = gone.items.into_iter().map(|item| item.entry).collect();
                let failed = gone.failed.unwrap_or(0);
                let words = match failed {
                    0 => format!("Moved {} to Trash", named(&items)),
                    _ => format!("Moved {} to Trash, {failed} stayed", items_label(items.len())),
                };
                ui.page_mut::<Files>().undoable = Some(ids.clone());
                ui.show_toast(tx, Toast::new(words).action("Undo", move |ui, tx| put_back(ui, tx, ids.clone())).stays(UNDO));
                let counted = matches!(place(ui), Place::Usage(_)) && failed == 0;
                let usage = &mut ui.page_mut::<Files>().usage;
                if counted { usage.removed(&entries) } else { usage.forget() }
            }
        }
        tx.animated();
        clear_selection(ui);
        reload(ui, tx);
    });
}

pub fn ask_erase(ui: &mut Ui, tx: &mut Tx, rows: &[Rc<Row>]) {
    let ids = rows.iter().map(|row| row.key.clone()).collect();
    ui.page_mut::<Files>().confirm = Some(Erasing { entries: super::entries_of(rows), ids: Some(ids), all: false });
    tx.animated();
}

pub fn ask_empty(ui: &mut Ui, tx: &mut Tx) {
    let entries = match ui.query(&FilesTrashed {}) {
        calm_ui::Load::Ready(gone) => gone.items.iter().map(|item| item.entry.clone()).collect(),
        _ => vec![],
    };
    ui.page_mut::<Files>().confirm = Some(Erasing { entries, ids: None, all: true });
    tx.animated();
}

/// Gone for good: from the Trash, or on a phone that has none.
fn erase(ui: &mut Ui, tx: &mut Tx) {
    let Some(what) = ui.page_mut::<Files>().confirm.take() else { return };
    tx.animated();
    let done = |ui: &mut Ui, tx: &mut Tx, answer: Result<Deleted, Refused>| {
        match answer {
            Err(why) => say(ui, tx, why),
            Ok(gone) => {
                ui.toast(tx, format!("Deleted {}", items_label(gone.deleted as usize)));
                ui.page_mut::<Files>().undoable = None;
                ui.page_mut::<Files>().usage.forget();
                refresh(ui, &[FilesRoots::T]);
            }
        }
        tx.animated();
        clear_selection(ui);
        reload(ui, tx);
    };
    match what {
        Erasing { all: true, .. } => ui.request(FilesTrashEmpty { ids: None }, done),
        Erasing { ids: Some(ids), .. } => ui.request(FilesTrashEmpty { ids: Some(ids) }, done),
        Erasing { entries, .. } => ui.request(FilesDelete { paths: entries.into_iter().map(|entry| entry.path).collect() }, done),
    }
}

pub fn confirm_sheet(ui: &Ui, look: Look) -> Option<El> {
    fn close(ui: &mut Ui, tx: &mut Tx) {
        ui.page_mut::<Files>().confirm = None;
        tx.animated();
    }
    let asked = ui.page::<Files>().confirm.as_ref()?;
    let count = items_label(asked.entries.len());
    let title = match asked.entries.as_slice() {
        _ if asked.all => "Empty the Trash?".into(),
        [one] => format!("Delete {}?", one.name),
        _ => format!("Delete {count}?"),
    };
    let words = if asked.all {
        format!("{count} will be removed from the phone for good.")
    } else {
        "Removed from the phone for good. You can’t undo this.".into()
    };
    let buttons = row()
        .w_full()
        .gap(8.0)
        .justify_end()
        .child(look.ghost_button("Cancel").key("erase-cancel").on_press(close))
        .child(look.solid_button(if asked.all { "Empty Trash" } else { "Delete" }).key("erase").on_press(erase));
    Some(look.sheet("confirm-erase", close).title(title).el([look.words(14.0, words).color(look.ink_at(0.6)).px(4.0).pb(20.0), buttons]))
}

/// The clipboard's files into the open folder.
pub fn paste(ui: &mut Ui, tx: &mut Tx) {
    let Some(to) = folder(ui) else { return ui.toast(tx, "Open a folder to paste into it") };
    let life = ui.page::<Files>().life;
    ui.ask(
        WindowKind::Main,
        |reply| Action::ClipboardFiles { reply },
        move |ui, tx, paths: Vec<PathBuf>| {
            // Gone to another phone meanwhile: it was never meant for that one.
            if ui.page::<Files>().life != life {
                return;
            }
            if paths.is_empty() {
                return ui.toast(tx, "Copy files first, then paste them here");
            }
            upload(ui, tx, paths, to);
        },
    );
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_new_folder_gets_the_first_name_that_is_free() {
        assert_eq!(free_folder_name(["Music"].into_iter()), "New folder");
        assert_eq!(free_folder_name(["new FOLDER", "New folder 3"].into_iter()), "New folder 2");
    }
}
