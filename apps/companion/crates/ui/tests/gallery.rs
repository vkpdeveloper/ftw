//! Pictures of the kit, to look at: `CALMOS_SHOTS=/tmp/shots cargo test -p calm-ui --test gallery -- --ignored`.

mod common;

use calm_types::View;
use calm_types::bridge::{FileWork, Held, HeldSend, WorkKind, WorkState};
use calm_ui::shell::PageSpec;
use calm_ui::testing::Stage;
use common::*;
use serde_json::json;

fn stage(page: PageSpec) -> Stage {
    Stage::pages([page, PARTS, TEXTS, PICTURES, TALK, NOTICES, EMPTY, LOADING])
        .with(|ui| ui.install(Board { on: true, level: 0.4, ..Board::default() }))
}

#[test]
#[ignore = "writes pictures to look at"]
fn pictures_of_every_part() {
    for (name, dress) in [
        ("dark", (|s| s) as fn(Stage) -> Stage),
        ("light", Stage::light),
        ("liquid", Stage::liquid),
        ("liquid-light", |s| s.light().liquid()),
    ] {
        dress(stage(PARTS)).png(&format!("parts-{name}"));
        let open = [json!({ "type": "secondary-click", "key": "thread-t2" })];
        dress(stage(TEXTS)).png_after(&format!("menu-{name}"), &open);
        dress(stage(PARTS)).png_after(&format!("sheet-{name}"), &[json!({ "type": "click", "key": "unpair" })]);
        dress(stage(TEXTS)).png_after(&format!("phone-{name}"), &[json!({ "type": "click", "key": "phone-pill" })]);
    }
    stage(PICTURES).png("photos");
    stage(TALK).png("talk");
    let write = [json!({ "type": "click", "key": "talk-field" }), json!({ "type": "type", "text": "Somewhere" })];
    stage(TALK).png_after("talk-written", &write);
    let long = "Somewhere with a river, and a long drive to it through the hills. We leave on Friday after lunch and come back on Sunday night.\nNo tents this time.";
    let photo = calm_ui::chat::Draft { path: "/none/river.jpg".into(), name: "river.jpg".into(), size: 2_400_000, image: true };
    let notes = calm_ui::chat::Draft { path: "/none/notes.pdf".into(), name: "notes.pdf".into(), size: 48_000, image: false };
    stage(TALK)
        .with(move |ui| {
            ui.page_mut::<Board>().kind = 1;
            let compose = &mut ui.page_mut::<Board>().compose;
            compose.edit.replace_text(long);
            compose.drafts = vec![photo, notes];
        })
        .png("talk-grown");
    stage(TALK).liquid().light().png("talk-liquid");
    let send = HeldSend::NotifReply { key: "k".into(), text: "On my way".into() };
    let held = Held { send, id: "h1".into(), phone_id: "fake-pixel".into(), at: 0 };
    stage(NOTICES).snap(move |snap| snap.held.push(held)).png("notices");
    stage(EMPTY).png("empty");
    stage(LOADING).png("loading");
    stage(PARTS).narrow().png("parts-narrow");
    stage(PICTURES).narrow().light().png("photos-narrow");
    stage(TEXTS).away().png("texts-away");
    stage(EMPTY).no_phone().png("no-phone");
    let toast = [json!({ "type": "click", "key": "clear" })];
    let work = FileWork {
        id: "w1".into(),
        kind: WorkKind::Download,
        name: "holiday.mp4".into(),
        count: 1,
        progress: 0.4,
        state: WorkState::Running,
        failed: None,
        reason: None,
        note: None,
        path: None,
        to: None,
    };
    stage(PARTS).snap(move |snap| snap.work.push(work)).png_after("toast", &toast);
    stage(PARTS).png_after("tip", &[json!({ "type": "move", "key": format!("page-{}", View::Files) })]);
    stage(PARTS).png_after("found", &[json!({ "type": "click", "key": "find" }), json!({ "type": "type", "text": "sound" })]);
    stage(PARTS).png_after("keys", &[json!({ "type": "key", "name": "Tab" }), json!({ "type": "key", "name": "Tab" })]);
}
