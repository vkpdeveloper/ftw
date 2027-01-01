use std::sync::Arc;
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::Duration;

use calm_types::View;
use calm_types::protocol::Feature;
use calm_types::requests::*;
use calm_ui::testing::{Live, Stage};
use rune::{Key, KeyEvent, Mods, PointerButton};
use serde_json::{Value, json};

use crate::{ROOT, click_with, double, file, has, held, key, listed, menu, named, reads_well, stage};

const SHIFT: Mods = Mods { shift: true, ..Mods::NONE };
const CTRL: Mods = Mods { cmd: true, ctrl: true, ..Mods::NONE };
const ALT: Mods = Mods { alt: true, ..Mods::NONE };

fn open() -> Live {
    stage(View::Files).open()
}

fn downloads() -> Live {
    let mut live = open();
    double(&mut live, &file("Download"));
    live
}

pub fn entry(path: &str, size: u64) -> Value {
    let path = format!("{ROOT}/{path}");
    let name = path.rsplit('/').next().unwrap_or_default();
    json!({ "name": name, "path": path, "dir": !name.contains('.'), "size": size, "modified": 1_760_000_000_000_i64 })
}

pub fn trash(stage: &Stage, names: &'static [&str]) {
    stage.host.answer_json("files.trashed", move |_| {
        let items: Vec<Value> = names
            .iter()
            .map(|name| {
                let mut item = entry(name, 1000);
                item["id"] = json!(format!("id-{name}"));
                item["deleted"] = json!(1_760_000_000_000_i64);
                item
            })
            .collect();
        Ok(json!({ "items": items }))
    });
}

#[test]
fn folders_open_and_every_way_back_works() {
    let mut live = open();
    assert_eq!(listed(&live), ["DCIM", "Documents", "Download", "Music", "Pictures"]);
    double(&mut live, &file("Download"));
    assert_eq!(listed(&live), ["Invoices", "archive.bin", "notes.txt", "trip.csv"]);

    live.key(KeyEvent { key: Key::Left, mods: ALT });
    live.settle();
    assert_eq!(listed(&live).len(), 5, "alt and left goes back");
    held(&mut live, Key::Command(']'));
    assert!(has(&live, &file("Download/notes.txt")));
    live.button_down(600.0, 300.0, PointerButton::Back);
    live.button_up(600.0, 300.0, PointerButton::Back);
    live.settle();
    assert!(has(&live, &file("Music")), "the mouse's back button");
    live.press("Forward");

    held(&mut live, Key::Up);
    assert!(live.shows("1 of 5 selected"), "up picks the folder it came from: {:?}", live.words());
    key(&mut live, Key::Enter);
    assert!(has(&live, &file("Download/notes.txt")), "which Enter opens again");
    live.press("crumb-0");
    assert!(has(&live, &file("Music")));
}

#[test]
fn a_file_is_fetched_when_the_pointer_rests_on_it_or_presses_it() {
    let mut live = downloads();
    live.host.forget();
    let (x, y) = live.find(&file("Download/archive.bin")).expect("it is listed");
    live.pointer_move(x, y);
    live.frame(1.0 / 60.0);
    assert!(live.host.did("ItemPrefetch").is_empty());
    live.wait(Duration::from_millis(200));
    let fetched = live.host.did("ItemPrefetch");
    assert!(fetched.len() == 1 && fetched[0].contains("archive.bin"), "{fetched:?}");

    let (x, y) = live.find(&file("Download/trip.csv")).expect("it is listed");
    live.pointer_move(x, y);
    live.pointer_down(x, y);
    live.frame(1.0 / 60.0);
    let fetched = live.host.did("ItemPrefetch");
    assert!(fetched.len() == 2 && fetched[1].contains("trip.csv"), "{fetched:?}");
}

#[test]
fn the_headings_sort_and_the_other_way_round_the_second_time() {
    let mut live = downloads();
    live.press("sort-Size");
    assert_eq!(listed(&live), ["Invoices", "archive.bin", "trip.csv", "notes.txt"]);
    live.press("sort-Size");
    assert_eq!(listed(&live), ["Invoices", "notes.txt", "trip.csv", "archive.bin"]);
}

#[test]
fn rows_are_picked_with_the_mouse_and_with_keys() {
    let mut live = downloads();
    live.press(&file("Download/archive.bin"));
    click_with(&mut live, &file("Download/trip.csv"), SHIFT);
    assert!(live.shows("3 of 4 selected"));
    click_with(&mut live, &file("Download/notes.txt"), CTRL);
    assert!(live.shows("2 of 4 selected"));
    held(&mut live, Key::Command('c'));
    let copied = live.host.did("ItemCopyFiles").join("");
    assert!(copied.contains("archive.bin") && copied.contains("trip.csv") && !copied.contains("notes.txt"), "{copied}");

    key(&mut live, Key::Escape);
    assert!(live.shows("4 items"));
    key(&mut live, Key::Down);
    assert!(live.shows("1 of 4 selected"));
    held(&mut live, Key::Command('a'));
    assert!(live.shows("4 of 4 selected"));
    held(&mut live, Key::Command('c'));
    assert!(live.shows("Use Download for folders"));
}

#[test]
fn the_arrows_go_by_line_in_the_grid() {
    let mut live = open();
    live.press("Grid");
    key(&mut live, Key::Down);
    key(&mut live, Key::Right);
    key(&mut live, Key::Enter);
    assert_eq!(live.host.asked::<FilesList>().last().map(|list| list.path.clone()), Some(format!("{ROOT}/Documents")));
}

#[test]
fn a_name_changes_with_enter_and_stays_with_escape() {
    let mut live = downloads();
    let row = file("Download/notes.txt");
    live.host.answer_json("files.rename", |_| Ok(json!({ "entry": entry("Download/list.txt", 35) })));
    menu(&mut live, &row, "Rename");
    // The part before the ending is picked, so typing replaces just that.
    live.write("other");
    key(&mut live, Key::Escape);
    assert!(live.host.asked::<FilesRename>().is_empty());
    assert!(live.shows("notes.txt"));
    // Nothing is left of it: the page has its keys again.
    key(&mut live, Key::Escape);
    assert!(live.shows("4 items"));

    menu(&mut live, &row, "Rename");
    live.write("list");
    key(&mut live, Key::Enter);
    let asked = live.host.asked::<FilesRename>();
    assert_eq!((asked.len(), asked[0].name.as_str()), (1, "list.txt"), "once, though the field then lost the focus too");
}

#[test]
fn a_new_folder_comes_with_its_name_ready_to_change() {
    let mut live = downloads();
    let made = Arc::new(AtomicU64::new(0));
    let count = made.clone();
    live.host.answer_json("files.mkdir", move |params| {
        count.fetch_add(1, Ordering::SeqCst);
        Ok(json!({ "entry": entry(&format!("Download/{}", params["name"].as_str().unwrap_or_default()), 0) }))
    });
    let count = made.clone();
    live.host.answer_json("files.list", move |_| {
        let mut entries = vec![entry("Download/notes.txt", 35)];
        if count.load(Ordering::SeqCst) > 0 {
            entries.push(entry("Download/New folder", 0));
        }
        Ok(json!({ "path": format!("{ROOT}/Download"), "entries": entries }))
    });
    live.press("new-folder");
    assert!(has(&live, "rename"), "{:?}", live.words());
    live.write("Bills");
    live.press("sort-Name");
    assert_eq!(live.host.asked::<FilesRename>()[0].name, "Bills", "leaving the field keeps the name");
}

#[test]
fn the_trash_takes_at_once_and_gives_back() {
    let mut live = downloads();
    live.host.answer_json("files.trash", |_| {
        let mut item = entry("Download/notes.txt", 35);
        item["id"] = json!("t1");
        item["deleted"] = json!(1);
        Ok(json!({ "items": [item] }))
    });
    live.host.answer_json("files.restore", |_| Ok(json!({ "entries": [entry("Download/notes.txt", 35)] })));
    live.press(&file("Download/notes.txt"));
    key(&mut live, Key::Delete);
    assert_eq!(live.host.asked::<FilesTrash>()[0].paths, [format!("{ROOT}/Download/notes.txt")]);
    assert!(live.shows("Moved notes.txt to Trash"));
    named(&mut live, "button", "Undo");
    assert_eq!(live.host.asked::<FilesRestore>()[0].ids, ["t1"]);
    assert!(live.shows("Put back notes.txt"));
    held(&mut live, Key::Command('z'));
    assert_eq!(live.host.asked::<FilesRestore>().len(), 1, "undone already");
}

#[test]
fn only_the_trash_itself_asks_before_it_is_for_good() {
    let stage = stage(View::Files);
    trash(&stage, &["old.txt", "older.txt"]);
    stage.host.answer_json("files.trashEmpty", |_| Ok(json!({ "deleted": 2 })));
    let mut live = stage.open();
    named(&mut live, "button", "Trash");
    assert!(live.shows("2 items. Deleted for good after 30 days"));
    live.press("file:id-old.txt");
    key(&mut live, Key::Delete);
    assert!(live.shows("Delete old.txt?") && live.host.asked::<FilesTrashEmpty>().is_empty());
    reads_well(&live);
    live.press("erase");
    assert_eq!(live.host.asked::<FilesTrashEmpty>()[0].ids.as_deref(), Some(&["id-old.txt".to_owned()][..]));

    live.press("foot-Empty Trash");
    assert!(live.shows("Empty the Trash?") && live.shows("2 items will be removed from the phone for good."));
    live.press("erase");
    assert_eq!(live.host.asked::<FilesTrashEmpty>()[1].ids, None);
}

#[test]
fn a_phone_without_a_trash_deletes_after_asking() {
    let mut live = stage(View::Files)
        .snap(|snap| {
            let phone = snap.phone.as_mut().expect("a phone");
            phone.features.retain(|feature| !matches!(feature, Feature::FilesManager | Feature::FilesSearch));
        })
        .open();
    assert!(!live.shows("Recents") && !live.shows("Trash"));
    double(&mut live, &file("Download"));
    live.press(&file("Download/notes.txt"));
    live.press("foot-Delete");
    live.host.answer_json("files.delete", |_| Ok(json!({ "deleted": 1 })));
    live.press("erase");
    assert_eq!(live.host.asked::<FilesDelete>()[0].paths, [format!("{ROOT}/Download/notes.txt")]);
}

#[test]
fn typing_filters_at_once_and_then_the_whole_phone_answers() {
    let mut live = open();
    held(&mut live, Key::Command('f'));
    live.write("no");
    assert!(live.shows("Looking on the whole phone…"));
    live.wait(Duration::from_millis(400));
    assert_eq!(live.host.asked::<FilesSearch>().len(), 1);
    assert_eq!(listed(&live), ["notes.txt"]);
    assert!(live.shows("Download"), "with where it is");
    reads_well(&live);
    menu(&mut live, &file("Download/notes.txt"), "Show in its folder");
    assert!(live.shows("1 of 4 selected"), "{:?}", live.words());
    assert_eq!(listed(&live).len(), 4);

    held(&mut live, Key::Command('f'));
    live.write("zzz");
    live.wait(Duration::from_millis(400));
    assert!(live.shows("No matches"));
    key(&mut live, Key::Escape);
    assert_eq!(listed(&live).len(), 4, "Escape clears what was typed");
}

#[test]
fn storage_is_counted_once_for_each_folder() {
    let mut live = open();
    live.press(&format!("meter-{ROOT}"));
    assert_eq!(live.host.asked::<FilesUsage>().len(), 1);
    assert!(live.shows("DCIM") && live.shows("used of"));
    reads_well(&live);
    named(&mut live, "button", "Recents");
    live.press(&format!("meter-{ROOT}"));
    assert_eq!(live.host.asked::<FilesUsage>().len(), 1);
    named(&mut live, "button", "Count again");
    assert_eq!(live.host.asked::<FilesUsage>().len(), 2);
    double(&mut live, &file("DCIM"));
    assert_eq!(live.host.asked::<FilesUsage>()[2].path, format!("{ROOT}/DCIM"));
}

#[test]
fn a_folder_that_is_gone_says_so_and_leads_home() {
    let mut live = open();
    live.host.refuse::<FilesList>("not_found", "It was moved or deleted.");
    named(&mut live, "button", "Pictures");
    assert!(live.shows("This folder is gone") && live.shows("It was moved or deleted."));
    live.press("unpin");
    assert!(!has(&live, &format!("side-Folder(\"{ROOT}/Pictures\")")));
    live.press("go-home");
    assert_eq!(listed(&live).len(), 5);
}

#[test]
fn pins_go_on_and_off_the_sidebar() {
    let mut live = open();
    menu(&mut live, &file("Music"), "Pin to sidebar");
    assert!(live.shows("Music is in the sidebar"));
    named(&mut live, "button", "Music");
    assert!(live.shows("This folder is empty"));
    let side = format!("side-Folder(\"{ROOT}/Music\")");
    menu(&mut live, &side, "Remove from sidebar");
    assert!(!has(&live, &side));
}

#[test]
fn ten_thousand_files_draw_only_what_is_seen() {
    for grid in [false, true] {
        let stage = stage(View::Files);
        stage.host.answer_json("files.list", |_| {
            let entries: Vec<Value> = (0..10_000).map(|i| entry(&format!("IMG_{i}.jpg"), 1000 + i)).collect();
            Ok(json!({ "path": ROOT, "entries": entries }))
        });
        let mut live = stage.with(move |ui| ui.prefs.set("calmos.filesView", grid.then(|| "grid".into()))).open();
        assert!(live.shows("10000 items"));
        let rows = listed(&live).len();
        assert!((8..120).contains(&rows), "{rows} drawn");
        let pictures = live.host.did("Image").len();
        assert!(pictures < 150, "{pictures} small pictures asked for");
        key(&mut live, Key::Down);
        key(&mut live, Key::Up);
        assert_eq!(listed(&live)[0], "IMG_0.jpg");
        for _ in 0..40 {
            live.wheel(600.0, 400.0, -3000.0);
            live.frame(1.0 / 60.0);
        }
        live.settle();
        let rows = listed(&live);
        assert!(rows.len() < 160 && !rows.contains(&"IMG_0.jpg".to_owned()), "{} drawn", rows.len());
    }
}

#[test]
fn every_place_reads_well_aloud() {
    for place in ["", "Recents", "Trash", "Download"] {
        let mut live = open();
        if !place.is_empty() {
            named(&mut live, "button", place);
        }
        reads_well(&live);
        live.press("Grid");
        reads_well(&live);
    }
    reads_well(&stage(View::Files).narrow().open());
    reads_well(&stage(View::Files).away().open());
}

#[test]
fn another_phone_starts_afresh() {
    let mut live = downloads();
    live.state(|snap| snap.phone.as_mut().expect("a phone").id = "another".into());
    assert_eq!(listed(&live).len(), 5);
}
