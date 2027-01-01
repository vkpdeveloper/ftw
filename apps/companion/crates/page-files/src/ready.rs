//! Phone files that already have a copy on this computer, so a drag out of the window can start with them.

use std::collections::{HashMap, HashSet, VecDeque};
use std::path::{Path, PathBuf};
use std::sync::mpsc;
use std::time::Duration;

use calm_types::bridge::{OsName, PhoneItem};
use calm_types::{Action, Snapshot, WindowKind};
use calm_ui::{Later, Page, Ui};
use rune::{DragItem, PromisedFile, Tx};

/// Files small enough to fetch on hover, so a drag can start right away.
pub const PREFETCH_MAX: u64 = 64 * 1024 * 1024;
/// The pointer rests on a file this long before it is fetched, so crossing a page of them fetches none.
pub const HOVER_WAIT: Duration = Duration::from_millis(150);
/// Hovering starts no other fetch while this many are on their way.
const AT_ONCE: usize = 2;
/// Files nobody asked for yet take up to this much of the disk.
const EARLY_MAX: u64 = 500 * 1024 * 1024;

#[derive(Default)]
pub struct Ready {
    copies: HashMap<String, PathBuf>,
    /// Being fetched since the pointer rested on them or pressed them.
    coming: HashSet<String>,
    /// Under the pointer, for when one of those has come.
    next: Option<PhoneItem>,
    /// Fetched before anyone asked for them, oldest first, with their sizes.
    early: VecDeque<(PathBuf, u64)>,
}

impl Ready {
    /// One more was fetched early. Gives back the oldest ones that no longer fit, which no drag can take from now on.
    fn came_early(&mut self, path: PathBuf, size: u64) -> Vec<PathBuf> {
        self.early.retain(|(known, _)| *known != path);
        self.early.push_back((path, size));
        let mut total: u64 = self.early.iter().map(|(_, size)| size).sum();
        let mut gone = Vec::new();
        while total > EARLY_MAX
            && let Some((path, size)) = self.early.pop_front()
        {
            total -= size;
            self.copies.retain(|_, copy| *copy != path);
            gone.push(path);
        }
        gone
    }
}

impl Page for Ready {
    fn on_state(ui: &mut Ui, before: &Snapshot, _: &mut Tx) {
        if before.phone.as_ref().map(|phone| &phone.id) != ui.phone().map(|phone| &phone.id) {
            let ready = ui.page_mut::<Self>();
            // The files of the phone before are still on the disk.
            *ready = Self { early: std::mem::take(&mut ready.early), ..Self::default() };
        }
    }
}

/// A file that changed is another copy.
fn id_of(item: &PhoneItem) -> String {
    match item {
        PhoneItem::Photo { id, .. } => format!("photo:{id}"),
        PhoneItem::Video { id, .. } => format!("video:{id}"),
        PhoneItem::File(file) => format!("file:{}:{}:{}", file.path, file.size, file.modified),
    }
}

fn name_of(item: &PhoneItem) -> &str {
    match item {
        PhoneItem::Photo { name, .. } | PhoneItem::Video { name, .. } => name,
        PhoneItem::File(file) => &file.name,
    }
}

fn is_folder(item: &PhoneItem) -> bool {
    matches!(item, PhoneItem::File(file) if file.dir)
}

fn is_big(item: &PhoneItem) -> bool {
    matches!(item, PhoneItem::File(file) if file.size > PREFETCH_MAX)
}

/// The pointer rests on it, or on nothing to fetch. What is already on its way comes all the same: a drag may wait for it.
pub fn hovered(ui: &mut Ui, item: Option<PhoneItem>) {
    let ready = ui.page_mut::<Ready>();
    if ready.coming.len() >= AT_ONCE {
        ready.next = item;
    } else if let Some(item) = item {
        prefetch(ui, item);
    }
}

/// Fetches it quietly, once. A press starts here, past the limit for hovering: a drag may follow at once.
pub fn prefetch(ui: &mut Ui, item: PhoneItem) {
    let id = id_of(&item);
    let ready = ui.page_mut::<Ready>();
    if ready.copies.contains_key(&id) || !ready.coming.insert(id.clone()) {
        return;
    }
    ui.ask(
        WindowKind::Main,
        |reply| Action::ItemPrefetch { item, reply },
        move |ui, tx, came| {
            tx.live_only();
            let ready = ui.page_mut::<Ready>();
            ready.coming.remove(&id);
            let next = ready.next.take();
            if let Some((path, size)) = came {
                ready.copies.insert(id, path.clone());
                let paths = ready.came_early(path, size);
                if !paths.is_empty() {
                    ui.act(WindowKind::Main, Action::ItemsForget { paths });
                }
            }
            hovered(ui, next);
        },
    );
}

/// They are on this computer: where.
fn learn(ui: &mut Ui, items: Vec<PhoneItem>) {
    let of = items.clone();
    ui.ask(
        WindowKind::Main,
        |reply| Action::ItemsLocal { items: of, reply },
        move |ui, tx, paths| {
            tx.live_only();
            let ready = ui.page_mut::<Ready>();
            let paths = paths.unwrap_or_default();
            for (at, item) in items.iter().enumerate() {
                if let Some(path) = paths.get(at) {
                    ready.copies.insert(id_of(item), path.clone());
                }
            }
        },
    );
}

/// Fetches what a drag wanted, so the next one has it. The work pill says when.
pub fn get_ready(ui: &Ui, items: Vec<PhoneItem>) {
    let of = items.clone();
    ui.ask(
        WindowKind::Main,
        |reply| Action::ItemsReady { items: of, reply },
        move |ui, tx, here| {
            tx.live_only();
            if here {
                learn(ui, items);
            }
        },
    );
}

/// A folder's copy grows old: the next drag asks again.
pub fn forget_folders(ui: &mut Ui, items: &[PhoneItem]) {
    let ready = ui.page_mut::<Ready>();
    for item in items.iter().filter(|item| is_folder(item)) {
        ready.copies.remove(&id_of(item));
    }
}

/// This computer can take a drag of files that are not here yet, and gets them once they are dropped.
fn promises(ui: &Ui) -> bool {
    ui.snap.os == OsName::Darwin
}

/// What a drag of these carries out of the window. `None` when they are still on the phone and this computer can't
/// wait for them.
pub fn drag_item(ui: &Ui, items: &[PhoneItem]) -> Option<DragItem> {
    let ready = ui.page::<Ready>();
    let here: Option<Vec<_>> = items.iter().map(|item| ready.copies.get(&id_of(item))).collect();
    match here {
        Some(paths) if !paths.is_empty() => {
            ui.act(WindowKind::Main, Action::ItemsKeep { items: items.to_vec() });
            Some(paths.into_iter().fold(DragItem::new(), DragItem::file))
        }
        _ if promises(ui) && !items.is_empty() => {
            Some(items.iter().fold(DragItem::new(), |drag, item| drag.promised_file(promise(ui.later(), item.clone()))))
        }
        _ => None,
    }
}

/// [`drag_item`] for a page that has no drag of its own: what is not here yet is fetched for the next try.
pub fn drag_or_fetch(ui: &Ui, item: &PhoneItem) -> Option<DragItem> {
    let drag = drag_item(ui, std::slice::from_ref(item));
    if drag.is_none() {
        get_ready(ui, vec![item.clone()]);
    }
    drag
}

pub fn all_here(ui: &Ui, items: &[PhoneItem]) -> bool {
    let ready = ui.page::<Ready>();
    items.iter().all(|item| ready.copies.contains_key(&id_of(item)))
}

/// A drag that carried promises ended without a taker: Finder takes files that are still on the phone, many other
/// apps only take ones that are here.
pub fn landed_nowhere(ui: &mut Ui, tx: &mut Tx, items: Vec<PhoneItem>) {
    if items.iter().any(|item| is_folder(item) || is_big(item)) {
        ui.toast(tx, "Drop folders and big files on the desktop or in a Finder window");
    } else {
        get_ready(ui, items);
    }
}

fn promise(later: Later, item: PhoneItem) -> PromisedFile {
    let folder = is_folder(&item);
    let name = name_of(&item).to_owned();
    let size = if let PhoneItem::File(file) = &item { file.size } else { 0 };
    let promise = PromisedFile::new(name, move |dest: &Path| {
        let (send, receive) = mpsc::channel();
        later(Box::new(move |ui: &mut Ui, tx: &mut Tx| {
            tx.live_only();
            ui.ask(
                WindowKind::Main,
                |reply| Action::ItemsLocal { items: vec![item], reply },
                move |_, tx, paths| {
                    tx.live_only();
                    let _ = send.send(paths);
                },
            );
        }));
        let from = receive.recv().ok().flatten().and_then(|paths| paths.into_iter().next());
        let from = from.ok_or_else(|| std::io::Error::other("the phone did not send it"))?;
        copy_all(&from, dest)
    });
    let promise = if folder { promise.mime(PromisedFile::FOLDER_MIME) } else { promise };
    if size > 0 { promise.size_hint(size) } else { promise }
}

fn copy_all(from: &Path, to: &Path) -> std::io::Result<()> {
    if !from.is_dir() {
        return std::fs::copy(from, to).map(drop);
    }
    std::fs::create_dir_all(to)?;
    for entry in std::fs::read_dir(from)? {
        let entry = entry?;
        copy_all(&entry.path(), &to.join(entry.file_name()))?;
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_oldest_files_fetched_early_make_room_for_new_ones() {
        let mut ready = Ready::default();
        let mut comes = |name: &str, size| {
            ready.copies.insert(name.into(), name.into());
            ready.came_early(name.into(), size)
        };
        assert!(comes("a", EARLY_MAX / 2).is_empty());
        assert!(comes("b", EARLY_MAX / 2).is_empty(), "as much as fits");
        assert!(comes("a", EARLY_MAX / 2).is_empty(), "the same file counts once");
        assert_eq!(comes("c", 1), [PathBuf::from("b")]);
        assert_eq!(comes("d", EARLY_MAX), [PathBuf::from("a"), PathBuf::from("c")]);
        assert!(ready.copies.len() == 1 && ready.copies.contains_key("d"), "{:?}", ready.copies);
    }

    #[test]
    fn a_promised_folder_is_written_with_everything_in_it() {
        let base = std::env::temp_dir().join(format!("calmos-ready-{}", std::process::id()));
        let (from, to) = (base.join("from"), base.join("to"));
        std::fs::create_dir_all(from.join("inner")).unwrap();
        std::fs::write(from.join("a.txt"), "a").unwrap();
        std::fs::write(from.join("inner/b.txt"), "b").unwrap();
        copy_all(&from, &to).unwrap();
        assert_eq!(std::fs::read_to_string(to.join("a.txt")).unwrap(), "a");
        assert_eq!(std::fs::read_to_string(to.join("inner/b.txt")).unwrap(), "b");
        std::fs::remove_dir_all(base).unwrap();
    }
}
