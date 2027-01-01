use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_types::bridge::PhoneItem;
use calm_types::protocol::Feature;
use calm_types::requests::PhotosRecent;
use calm_types::{Action, View};
use calm_ui::testing::Live;
use serde_json::{Value, json};

use crate::{has, menu, reads_well, stage};

pub fn many(count: usize) -> Value {
    let photos: Vec<Value> = (0..count)
        .map(|i| json!({ "id": format!("n{i}"), "name": format!("IMG_{i}.jpg"), "time": 1_760_000_000_000_i64 - i as i64, "width": 1600, "height": 1200, "size": 2_000_000 }))
        .collect();
    json!({ "photos": photos })
}

#[test]
fn thousands_of_photos_draw_only_what_is_seen() {
    let stage = stage(View::Photos);
    stage.host.answer_json("photos.recent", |_| Ok(many(5000)));
    let mut live = stage.open();
    let tiles = |live: &calm_ui::testing::Live| {
        live.elements().iter().filter(|el| el.key.as_deref().is_some_and(|key| key.starts_with('n'))).count()
    };
    assert!((12..90).contains(&tiles(&live)), "{} drawn", tiles(&live));
    for _ in 0..60 {
        live.wheel(500.0, 400.0, -2000.0);
        live.frame(1.0 / 60.0);
    }
    live.settle();
    assert!(!has(&live, "n0") && tiles(&live) < 120, "{} drawn", tiles(&live));
    let asked = live.host.did("Image").len();
    assert!(asked < 2500, "{asked} small pictures asked for on the way");
}

#[test]
fn more_photos_come_while_the_first_stay_up() {
    let stage = stage(View::Photos);
    stage.host.answer_json("photos.recent", |params| Ok(many(params["limit"].as_u64().unwrap_or(0) as usize)));
    let mut live = stage.open();
    reads_well(&live);
    for _ in 0..30 {
        live.wheel(500.0, 400.0, -400.0);
        live.frame(1.0 / 60.0);
    }
    live.settle();
    live.host.hold::<PhotosRecent>();
    live.press("photos-more");
    assert!(has(&live, "n59"), "the shorter list stays");
    live.host.release::<PhotosRecent>();
    live.settle();
    assert_eq!(live.host.asked::<PhotosRecent>().last().and_then(|ask| ask.limit), Some(120));
}

#[test]
fn a_tile_saves_and_its_menu_copies() {
    let mut live = stage(View::Photos).open();
    live.press("save-p1");
    assert!(live.host.did("ItemSave")[0].contains("p1") && !has(&live, "viewer"));
    menu(&mut live, "p1", "Copy image");
    assert_eq!(live.host.did("ItemCopyImage").len(), 1);
}

fn point_at(live: &mut Live, key: &str) -> (f32, f32) {
    let (x, y) = live.find(key).unwrap_or_else(|| panic!("no {key}"));
    live.pointer_move(x, y);
    live.frame(1.0 / 60.0);
    (x, y)
}

fn rest_on(live: &mut Live, key: &str) {
    point_at(live, key);
    live.wait(Duration::from_millis(200));
}

#[test]
fn a_photo_is_fetched_once_the_pointer_rests_on_it_and_two_at_a_time() {
    let stage = stage(View::Photos);
    stage.host.answer_json("photos.recent", |_| Ok(many(12)));
    let mut live = stage.open();
    let coming = Arc::new(Mutex::new(Vec::new()));
    let held = coming.clone();
    live.host.on(move |_, action| match action {
        Action::ItemPrefetch { reply, .. } => {
            held.lock().unwrap().push(reply);
            None
        }
        other => Some(other),
    });
    let fetched = |live: &Live| live.host.did("ItemPrefetch");
    let comes = |live: &mut Live| {
        let first = coming.lock().unwrap().remove(0);
        first.send(Some((PathBuf::from("/photo.jpg"), 1)));
        live.settle();
    };

    for key in ["n0", "n1", "n2", "n3", "n4"] {
        point_at(&mut live, key);
        live.frame(0.1);
    }
    assert!(fetched(&live).is_empty(), "crossing photos fetches none");

    for key in ["n0", "n1", "n2"] {
        rest_on(&mut live, key);
    }
    assert_eq!(fetched(&live).len(), 2, "the third waits");
    comes(&mut live);
    assert!(fetched(&live).len() == 3 && fetched(&live)[2].contains("n2"), "{:?}", fetched(&live));

    rest_on(&mut live, "n3");
    live.pointer_move(1.0, 1.0);
    live.settle();
    comes(&mut live);
    assert_eq!(fetched(&live).len(), 3, "the pointer left the one that waited");

    rest_on(&mut live, "n3");
    let (x, y) = point_at(&mut live, "n4");
    live.pointer_down(x, y);
    live.frame(1.0 / 60.0);
    assert!(fetched(&live).len() == 5 && fetched(&live)[4].contains("n4"), "a press waits for nothing: {:?}", fetched(&live));
}

#[test]
fn photos_fetched_early_make_room_for_new_ones_and_are_fetched_again() {
    let stage = stage(View::Photos);
    stage.host.answer_json("photos.recent", |_| Ok(many(12)));
    let mut live = stage.open();
    live.host.on(|_, action| match action {
        Action::ItemPrefetch { item: PhoneItem::Photo { id, .. }, reply } => {
            reply.send(Some((format!("/{id}.jpg").into(), 200 * 1024 * 1024)));
            None
        }
        other => Some(other),
    });
    let mut rest = |key| {
        rest_on(&mut live, key);
        live.settle();
        (live.host.did("ItemPrefetch").len(), live.host.did("ItemsForget"))
    };
    assert_eq!(rest("n0"), (1, vec![]));
    assert_eq!(rest("n1"), (2, vec![]));
    let (fetched, gone) = rest("n2");
    assert!(fetched == 3 && gone.len() == 1 && gone[0].contains("/n0.jpg") && !gone[0].contains("/n1.jpg"), "{gone:?}");
    assert_eq!(rest("n1").0, 3, "it is still here");
    assert_eq!(rest("n0").0, 4, "it is not");
}

#[test]
fn it_says_why_there_are_no_photos() {
    let off = stage(View::Photos)
        .snap(|snap| snap.phone.as_mut().expect("a phone").features.retain(|feature| *feature != Feature::Photos))
        .open();
    assert!(off.shows("Photos are off on the phone"));
    let denied = stage(View::Photos);
    denied.host.refuse::<PhotosRecent>("denied", "");
    let mut live = denied.open();
    assert!(live.shows("Photos are not shared"));
    live.host.answer_json("photos.recent", |_| Ok(many(3)));
    live.press("photos-again");
    assert!(has(&live, "n2"));
}
