use std::path::PathBuf;
use std::sync::Arc;
use std::time::Duration;

use calm_types::bridge::{ImageId, ItemText};
use calm_types::{Action, Host, Reply, View, WindowKind};
use calm_ui::testing::Live;
use rune::Key;
use serde_json::json;

use crate::browser::entry;
use crate::{double, file, has, key, menu, named, reads_well, stage};

/// The full photos are on this computer already, as one picture.
pub fn with_photos(live: &Live, name: &str) -> PathBuf {
    let path = std::env::temp_dir().join(format!("calmos-viewer-{}-{name}.png", std::process::id()));
    let (to, image) = (path.clone(), ImageId::PhotoThumb("full".into()));
    let written = Reply::new(move |bytes: Option<Arc<[u8]>>| {
        std::fs::write(to, bytes.expect("the fake host draws one")).expect("a picture to look at");
    });
    live.host.act(WindowKind::Main, Action::Image { phone_id: String::new(), image, reply: written });
    let local = path.clone();
    live.host.on(move |_, action| match action {
        Action::ItemsLocal { items, reply } => {
            reply.send(Some(vec![local.clone(); items.len()]));
            None
        }
        other => Some(other),
    });
    path
}

/// The photo is read on a thread of its own.
pub fn until(live: &mut Live, there: impl Fn(&Live) -> bool) {
    for _ in 0..500 {
        live.settle();
        if there(live) {
            return;
        }
        std::thread::sleep(Duration::from_millis(4));
    }
    panic!("it never came: {:?}", live.words());
}

fn wide(live: &Live) -> f32 {
    let all = live.elements();
    all.iter().find(|el| el.key.as_deref() == Some("full")).map_or(0.0, |el| el.rect[2] * el.scale)
}

#[test]
fn a_photo_opens_steps_and_closes() {
    let mut live = stage(View::Photos).open();
    let path = with_photos(&live, "steps");
    live.press("p1");
    until(&mut live, |live| has(live, "full"));
    assert!(live.shows("1 of 19") && !has(&live, "viewer-previous"));
    reads_well(&live);
    key(&mut live, Key::Right);
    assert!(live.shows("2 of 19"));
    key(&mut live, Key::Left);
    live.press("viewer-next");
    live.press("viewer-next");
    assert!(live.shows("3 of 19"));
    until(&mut live, |live| has(live, "full"));
    key(&mut live, Key::Escape);
    assert!(!has(&live, "viewer") && has(&live, "p1"));
    std::fs::remove_file(path).expect("ours to remove");
}

#[test]
fn a_click_zooms_in_where_it_is_and_another_goes_back() {
    let mut live = stage(View::Photos).open();
    let path = with_photos(&live, "zoom");
    live.press("p1");
    until(&mut live, |live| has(live, "full"));
    let before = wide(&live);
    live.press("viewer-photo");
    assert!(wide(&live) > before * 1.5, "{} from {before}", wide(&live));
    // The wheel is for the photo then, not for stepping.
    live.wheel(540.0, 400.0, 40.0);
    live.settle();
    assert!(live.shows("1 of 19"));
    live.press("viewer-photo");
    assert!((wide(&live) - before).abs() < 1.0, "{} from {before}", wide(&live));
    std::fs::remove_file(path).expect("ours to remove");
}

#[test]
fn what_cannot_be_shown_can_be_opened_on_the_computer() {
    let mut live = stage(View::Photos).open();
    live.host.on(|_, action| match action {
        Action::ItemStream { reply, .. } => {
            reply.send(None);
            None
        }
        other => Some(other),
    });
    live.press("video:1");
    assert!(live.shows("Could not play this video"));
    reads_well(&live);
    live.press("viewer-open");
    assert!(live.host.did("ItemOpen")[0].contains("video:1"));
}

/// Rune loads nothing for a player that is not drawn, so it is there before the video says its size: only then does it
/// find out that nothing answers.
#[test]
fn a_video_loads_with_or_without_its_small_picture() {
    for picture in [true, false] {
        let stage = stage(View::Photos);
        stage.host.on(move |_, action| match action {
            Action::ItemStream { reply, .. } => {
                reply.send(Some("http://127.0.0.1:9/video".into()));
                None
            }
            Action::Image { reply, .. } if !picture => {
                reply.send(None);
                None
            }
            other => Some(other),
        });
        let mut live = stage.open();
        live.press("video:1");
        assert!(live.shows("Could not play this video"), "with a small picture: {picture}");
    }
}

#[test]
fn text_reads_in_place_and_a_deleted_file_makes_way_for_the_next() {
    let mut live = stage(View::Files).open();
    live.host.on(|_, action| match action {
        Action::ItemText { reply, .. } => {
            reply.send(Some(ItemText { text: "Milk and bread".into(), cut: false }));
            None
        }
        other => Some(other),
    });
    double(&mut live, &file("Download"));
    live.press(&file("Download/notes.txt"));
    key(&mut live, Key::Text(" ".into()));
    assert!(live.shows("Milk and bread") && live.shows("2 of 3"), "Space opens the picked file");
    key(&mut live, Key::Right);
    assert!(live.shows("3 of 3"));
    key(&mut live, Key::Left);
    reads_well(&live);
    live.host.answer_json("files.trash", |params| {
        let mut gone = entry("Download/notes.txt", 35);
        assert_eq!(params["paths"][0], gone["path"]);
        gone["id"] = json!("gone");
        gone["deleted"] = json!(1_760_000_000_000_i64);
        Ok(json!({ "items": [gone] }))
    });
    live.host.answer_json("files.list", |params| {
        Ok(json!({ "path": params["path"], "entries": [entry("Download/archive.bin", 9), entry("Download/trip.csv", 9)] }))
    });
    menu(&mut live, "viewer-text", "Delete");
    live.settle();
    assert!(live.shows("trip.csv") && live.shows("2 of 2"), "{:?}", live.words());
    key(&mut live, Key::Text(" ".into()));
    assert!(!has(&live, "viewer"), "Space closes what is not a video");
}

#[test]
fn saving_a_file_that_is_there_already_asks() {
    let mut live = stage(View::Files).open();
    live.host.on(|_, action| match action {
        Action::SavedNames { reply, .. } => {
            reply.send(vec![calm_types::bridge::Named { name: "archive.bin".into(), dir: false, size: 1, modified: 1 }]);
            None
        }
        other => Some(other),
    });
    double(&mut live, &file("Download"));
    double(&mut live, &file("Download/archive.bin"));
    assert!(live.shows("No preview"));
    let save = live.elements().into_iter().filter_map(|el| el.label).find(|label| label.starts_with("Save to")).expect("a button to save");
    named(&mut live, "button", &save);
    assert!(live.host.did("ItemSave").is_empty() && live.shows("archive.bin"));
    live.press("clash-Keep both");
    assert_eq!(live.host.did("ItemSave").len(), 1, "{:?}", live.words());
}
