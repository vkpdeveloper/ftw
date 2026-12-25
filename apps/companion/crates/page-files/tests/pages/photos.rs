use calm_types::View;
use calm_types::protocol::Feature;
use calm_types::requests::PhotosRecent;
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
