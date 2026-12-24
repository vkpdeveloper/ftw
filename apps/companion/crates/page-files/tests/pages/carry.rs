//! Files on the move: dragged about the page, dropped and pasted from this computer.

use std::path::PathBuf;
use std::time::Duration;

use calm_types::Action;
use calm_types::View;
use calm_types::bridge::{Named, NamedAt};
use calm_types::requests::*;
use calm_ui::testing::{FakeHost, Live};
use rune::Key;
use serde_json::json;

use crate::browser::entry;
use crate::{ROOT, double, file, has, held, listed, reads_well, stage};

fn grab(live: &mut Live, key: &str) {
    let (x, y) = live.find(key).unwrap_or_else(|| panic!("no {key}"));
    live.pointer_move(x, y);
    live.pointer_down(x, y);
    live.pointer_move(x + 4.0, y + 4.0);
    live.pointer_move(x + 12.0, y + 8.0);
    live.settle();
}

fn carry_to(live: &mut Live, key: &str) -> (f32, f32) {
    let (x, y) = live.find(key).unwrap_or_else(|| panic!("no {key}"));
    live.pointer_move(x, y);
    // Not until it rests: held long enough, a folder opens.
    for _ in 0..6 {
        live.frame(1.0 / 60.0);
    }
    (x, y)
}

fn side(name: &str) -> String {
    if name == "Trash" { "side-Trash".into() } else { format!("side-Folder(\"{ROOT}/{name}\")") }
}

fn moves(live: &Live) {
    live.host.answer_json("files.move", |params| {
        let name = params["paths"][0].as_str().and_then(|path| path.rsplit('/').next()).unwrap_or_default();
        let to = params["to"].as_str().unwrap_or_default().trim_start_matches(ROOT).trim_start_matches('/');
        Ok(json!({ "entries": [entry(&format!("{to}/{name}"), 1)] }))
    });
}

#[test]
fn a_file_dropped_on_a_folder_moves_there() {
    let mut live = stage(View::Files).open();
    moves(&live);
    double(&mut live, &file("Download"));
    grab(&mut live, &file("Download/notes.txt"));
    assert!(live.shows("Hold over a folder to open it"), "{:?}", live.words());
    let (x, y) = carry_to(&mut live, &file("Download/Invoices"));
    assert!(live.shows("Drop into Invoices, or hold to open it"));
    live.pointer_up(x, y);
    live.settle();
    let asked = live.host.asked::<FilesMove>();
    assert_eq!((asked.len(), asked[0].to.as_str()), (1, &*format!("{ROOT}/Download/Invoices")));
    assert!(live.shows("Moved notes.txt to Invoices"), "{:?}", live.words());
}

#[test]
fn holding_over_a_folder_opens_it_and_letting_go_nowhere_comes_back() {
    let mut live = stage(View::Files).open();
    moves(&live);
    double(&mut live, &file("Download"));
    grab(&mut live, &file("Download/notes.txt"));
    let (x, y) = carry_to(&mut live, &side("Documents"));
    live.wait(Duration::from_millis(800));
    assert!(has(&live, &file("Documents/readme.md")), "{:?}", live.words());
    live.key(Key::Escape.into());
    live.settle();
    assert!(has(&live, &file("Download/notes.txt")), "a drag given up goes back to where it began");
    live.pointer_up(x, y);
    live.settle();

    grab(&mut live, &file("Download/notes.txt"));
    carry_to(&mut live, &side("Documents"));
    live.wait(Duration::from_millis(800));
    let (x, y) = carry_to(&mut live, "foot");
    assert!(live.shows("Drop to move to Documents"));
    live.pointer_up(x, y);
    live.settle();
    assert_eq!(live.host.asked::<FilesMove>()[0].to, format!("{ROOT}/Documents"));
}

#[test]
fn the_trash_takes_a_drop_but_a_folder_not_itself() {
    let mut live = stage(View::Files).open();
    grab(&mut live, &file("Music"));
    let (x, y) = carry_to(&mut live, &file("Music"));
    live.pointer_up(x, y);
    live.settle();
    assert!(live.host.asked::<FilesMove>().is_empty());

    grab(&mut live, &file("Music"));
    let (x, y) = carry_to(&mut live, &side("Trash"));
    assert!(live.shows("Drop to move to Trash"));
    live.pointer_up(x, y);
    live.settle();
    assert_eq!(live.host.asked::<FilesTrash>()[0].paths, [format!("{ROOT}/Music")]);
}

fn named(path: &str, dir: bool) -> NamedAt {
    let name = path.rsplit('/').next().unwrap_or_default().to_owned();
    NamedAt { named: Named { name, dir, size: 10, modified: 1 }, path: path.into() }
}

/// This computer has these files, and the clipboard holds them.
pub fn computer(host: &FakeHost, paths: &'static [&str]) {
    host.on(move |_, action| match action {
        Action::LocalFiles { reply, .. } => {
            reply.send(paths.iter().map(|path| named(path, false)).collect());
            None
        }
        Action::ClipboardFiles { reply } => {
            reply.send(paths.iter().map(PathBuf::from).collect());
            None
        }
        other => Some(other),
    });
}

#[test]
fn files_from_the_computer_land_in_the_open_folder() {
    let mut live = stage(View::Files).open();
    computer(&live.host, &["/home/me/new.txt"]);
    let paths = vec![PathBuf::from("/home/me/new.txt")];
    let list = live.find("panel");
    live.drag_files(paths.clone(), list);
    live.settle();
    assert!(live.shows("Drop to add to Internal storage"), "{:?}", live.words());
    live.drop_files(paths.clone(), list);
    live.settle();
    let sent = live.host.did("FilesUpload");
    assert!(sent.len() == 1 && sent[0].contains("new.txt") && sent[0].contains("replace: []"), "{sent:?}");

    crate::named(&mut live, "button", "Recents");
    live.drop_files(paths, list);
    live.settle();
    assert!(live.shows("Open a folder to add files to it"));
    assert_eq!(live.host.did("FilesUpload").len(), 1);
}

#[test]
fn a_name_that_is_taken_asks_and_a_folder_never_replaces() {
    let mut live = stage(View::Files).open();
    double(&mut live, &file("Download"));
    computer(&live.host, &["/home/me/notes.txt", "/home/me/trip.csv", "/home/me/fresh.txt"]);
    held(&mut live, Key::Command('v'));
    assert!(live.host.did("FilesUpload").is_empty());
    assert!(live.shows("notes.txt") && live.shows("Continue"), "{:?}", live.words());
    reads_well(&live);
    live.press("pick-0/Replace");
    live.press("clash-continue");
    let sent = live.host.did("FilesUpload");
    assert!(sent[0].contains("replace: [\"/home/me/notes.txt\"]"), "{sent:?}");
    assert!(sent[0].contains("fresh.txt"));
}

#[test]
fn pasting_needs_files_and_a_folder() {
    let mut live = stage(View::Files).open();
    held(&mut live, Key::Command('v'));
    assert!(live.shows("Copy files first, then paste them here"));
    crate::named(&mut live, "button", "Recents");
    held(&mut live, Key::Command('v'));
    assert!(live.shows("Open a folder to paste into it"));
    assert!(!listed(&live).is_empty());
}
