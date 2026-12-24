//! Pictures to hold against the Electron app: `CALMOS_SHOTS=<folder> cargo test -p calm-page-files -- --ignored`.

use calm_types::bridge::ItemText;
use calm_types::requests::{FilesList, FilesUsage};
use calm_types::{Action, View};
use calm_ui::testing::Stage;
use serde_json::{Value, json};

use crate::browser::{entry, trash};
use crate::carry::computer;
use crate::{ROOT, file, stage};

#[test]
#[ignore = "writes pictures"]
fn pages() {
    for (view, name) in [(View::Photos, "photos"), (View::Files, "files")] {
        stage(view).png(&format!("{name}-dark-normal"));
        stage(view).narrow().png(&format!("{name}-dark-small"));
        stage(view).light().png(&format!("{name}-light-normal"));
        stage(view).light().narrow().png(&format!("{name}-light-small"));
    }
}

#[test]
#[ignore = "writes pictures"]
fn grid() {
    let grid = |stage: calm_ui::testing::Stage| stage.with(|ui| ui.prefs.set("calmos.filesView", Some("grid".into())));
    grid(stage(View::Files)).png("files-grid-dark-normal");
    grid(stage(View::Files)).light().narrow().png("files-grid-light-small");
}

#[test]
#[ignore = "writes pictures"]
fn viewer() {
    let open = [json!({ "type": "click", "key": "p1" })];
    stage(View::Photos).png_after("viewer-dark-normal", &open);
    stage(View::Photos).light().png_after("viewer-light-normal", &open);
    stage(View::Photos).narrow().png_after("viewer-dark-small", &open);
    stage(View::Photos).light().narrow().png_after("viewer-light-small", &open);
}

fn click(key: &str) -> Value {
    json!({ "type": "click", "key": key })
}

fn double(key: &str) -> Value {
    json!({ "type": "double-click", "key": key })
}

fn press(name: &str) -> Value {
    json!({ "type": "key", "name": name })
}

fn held(name: &str) -> Value {
    json!({ "type": "key", "name": name, "cmd": true })
}

fn files(set_up: impl Fn(&Stage)) -> Stage {
    let stage = stage(View::Files);
    set_up(&stage);
    stage
}

/// Every state a person can meet in Files, dark at the usual size and light in a small window.
#[test]
#[ignore = "writes pictures"]
fn files_states() {
    let none = |_: &Stage| {};
    let bin = |stage: &Stage| trash(stage, &["old.txt", "Trip photos", "IMG_2041.jpg"]);
    let gone = |stage: &Stage| stage.host.refuse::<FilesList>("not_found", "It was moved or deleted.");
    let empty = |stage: &Stage| stage.host.answer_json("files.list", |params| Ok(json!({ "path": params["path"], "entries": [] })));
    let one = |stage: &Stage| computer(&stage.host, &["/home/me/notes.txt"]);
    let many = |stage: &Stage| computer(&stage.host, &["/home/me/notes.txt", "/home/me/trip.csv", "/home/me/archive.bin"]);
    let long = |stage: &Stage| {
        stage.host.answer_json("files.list", |params| {
            let names = [
                "Holiday/A folder with a name that goes on for much longer than any place has room to show it in full",
                "Holiday/IMG_20260101_120000_a_very_long_name_for_a_photo_from_the_first_day_of_the_year_edited.jpg",
            ];
            Ok(json!({ "path": params["path"], "entries": names.map(|name| entry(name, 12_345_678)) }))
        });
    };
    let deep = "Holiday/A folder with a name that goes on for much longer than any place has room to show it in full";
    let (recents, bin_side) = ("side-Recent", "side-Trash");
    let meter = format!("meter-{ROOT}");
    let (down, notes) = (file("Download"), file("Download/notes.txt"));
    type SetUp<'a> = &'a dyn Fn(&Stage);
    let scenes: Vec<(&str, SetUp, Vec<Value>)> = vec![
        ("recents", &none, vec![click(recents)]),
        ("trash", &bin, vec![click(bin_side), click("file:id-old.txt")]),
        ("trash-empty", &none, vec![click(bin_side)]),
        ("trash-ask", &bin, vec![click(bin_side), click("foot-Empty Trash")]),
        ("usage", &none, vec![click(&meter)]),
        ("counting", &|stage| stage.host.hold::<FilesUsage>(), vec![click(&meter)]),
        ("search", &none, vec![held("f"), json!({ "type": "type", "text": "no" }), press("Down"), press("Down"), press("Down")]),
        ("no-matches", &none, vec![held("f"), json!({ "type": "type", "text": "zzz" }), press("Down")]),
        ("picked", &none, vec![double(&down), held("a")]),
        ("menu", &none, vec![double(&down), json!({ "type": "secondary-click", "key": notes })]),
        ("menu-folder", &none, vec![json!({ "type": "secondary-click", "key": down })]),
        ("rename", &none, vec![double(&down), click(&notes), click("foot-Rename")]),
        (
            "drag",
            &none,
            vec![double(&down), json!({ "type": "down", "key": notes }), json!({ "type": "move", "key": file("Download/Invoices") })],
        ),
        ("clash-one", &one, vec![double(&down), held("v")]),
        ("clash-many", &many, vec![double(&down), held("v")]),
        ("gone", &gone, vec![click("files-bar")]),
        ("empty", &empty, vec![click("files-bar")]),
        ("loading", &|stage| stage.host.hold::<FilesList>(), vec![click("files-bar")]),
        ("long", &long, vec![double(&file(deep)), double(&file(deep))]),
    ];
    for (name, set_up, steps) in &scenes {
        // The side list is not there in a small window.
        let small: Vec<Value> = steps
            .iter()
            .map(|step| match step["key"].as_str() {
                Some(key) if key.starts_with("side-") => click(&key.replace("side-", "pill-")),
                Some(key) if key.starts_with("meter-") => click(&format!("pill-Usage(\"{ROOT}\")")),
                _ => step.clone(),
            })
            .collect();
        files(set_up).png_after(&format!("files-{name}-dark"), steps);
        files(set_up).light().narrow().png_after(&format!("files-{name}-light-small"), &small);
    }
}

#[test]
#[ignore = "writes pictures"]
fn other_states() {
    for (view, name) in [(View::Photos, "photos"), (View::Files, "files")] {
        stage(view).away().png(&format!("{name}-away-dark"));
        stage(view).liquid().png(&format!("{name}-liquid"));
        stage(view).light().snap(|snap| snap.phone.as_mut().expect("a phone").features.clear()).png(&format!("{name}-off-light"));
    }
    let stage_with = |answers: fn(Action) -> Option<Action>| {
        let stage = stage(View::Photos);
        stage.host.on(move |_, action| answers(action));
        stage
    };
    let failing = |action| match action {
        Action::ItemStream { reply, .. } => {
            reply.send(None);
            None
        }
        other => Some(other),
    };
    stage_with(failing).png_after("viewer-video-failed", &[click("video:1")]);
    stage(View::Photos).png_after("viewer-video-loading", &[click("video:1")]);
    let mut text = stage(View::Files);
    text = text.light();
    text.host.on(|_, action| match action {
        Action::ItemText { reply, .. } => {
            reply.send(Some(ItemText { text: "Milk and bread\n".repeat(60), cut: true }));
            None
        }
        other => Some(other),
    });
    text.png_after("viewer-text-light", &[double(&file("Download")), double(&file("Download/notes.txt"))]);
}
