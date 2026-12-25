//! Send and do: everything you push to the phone. A link or text, files, and the phone's camera.

use calm_types::action::SentAs;
use calm_types::protocol::{Feature, ShotMode};
use calm_types::{Action, WindowKind};
use calm_ui::icons::*;
use calm_ui::kit::Parts;
use calm_ui::{Look, Ui, motion};
use rune::{El, FileDialogOptions, Icon, Tx, col, el, row};

use super::{Home, Room, here};

const PADDING: f32 = 10.0;
/// The tiles' corners follow the card's.
const RADIUS: f32 = 22.0 - PADDING;

pub(super) fn section(ui: &Ui, room: Room) -> El {
    let look = room.look;
    let words = &ui.page::<Home>().here.sending;
    let ready = !words.text.trim().is_empty();
    let size = room.pick(36.0, 32.0, 32.0);
    let button = if ready { Look::round_button_on } else { Look::round_button };
    let button = button(look, &ARROW_UP_02, "Send to the phone", size).key("send-text").on_press(send);
    let label = "Paste a link to open it on the phone, or text to copy it there";
    let field = look.pill_field("send-field", label, words, |ui| &mut here(ui).sending);
    let field = field.small(!room.roomy()).on_submit(send).trailing(button).el();

    let offers = |feature| ui.phone().is_some_and(|phone| phone.features.contains(&feature));
    let files = offers(Feature::Files).then(|| tile(room, &FILE_01, "Send files", "Or drop them anywhere here", false).key("send-files"));
    let mut tiles: Vec<El> = files.map(|tile| tile.on_press(choose_files)).into_iter().collect();
    if offers(Feature::Camera) {
        tiles.extend(camera(ui, room));
    }
    let card = room.card(col()).padding(PADDING).gap(8.0);
    // On a tiny window the field and the tiles share one line, the tiles as named round buttons.
    let card = if room.tiny() {
        card.child(row().w_full().gap(6.0).center_y().child(el().grow(1.0).min_w(0.0).child(field)).children(tiles))
    } else {
        let grid = (!tiles.is_empty()).then(|| el().w_full().equal_columns(2).gap(8.0).children(tiles));
        card.child(field).maybe(grid)
    };
    room.section_dimmed("send", "Send and do", card)
}

fn send(ui: &mut Ui, _: &mut Tx) {
    let text = here(ui).sending.text.clone();
    if text.trim().is_empty() {
        return;
    }
    ui.ask(
        WindowKind::Main,
        |reply| Action::SendText { text, reply },
        |ui, tx, sent| {
            ui.toast(tx, if sent == SentAs::Link { "Opened on the phone" } else { "Copied on the phone" });
            here(ui).sending.clear();
        },
    );
}

fn choose_files(_: &mut Ui, tx: &mut Tx) {
    tx.open_files(FileDialogOptions::default(), |ui: &mut Ui, chosen, _| {
        if let Ok(Some(paths)) = chosen
            && !paths.is_empty()
        {
            ui.act(WindowKind::Main, Action::SendFiles { paths });
        }
    });
}

/// A photo or a scan that lands on this computer, and the live camera window.
fn camera(ui: &Ui, room: Room) -> [El; 3] {
    let folder = &ui.snap.save_to.label;
    let busy = ui.page::<Home>().here.shooting;
    let shot = |mode, key: &str, glyph, label, sub: String| {
        let waits = busy == Some(mode);
        let tile = tile(room, glyph, label, if waits { "Waiting for the phone" } else { &sub }, waits).key(key.to_owned());
        tile.on_press(move |ui: &mut Ui, tx: &mut Tx| shoot(ui, tx, mode))
    };
    let webcam = tile(room, &CAMERA_VIDEO, "Phone as webcam", "Camera for calls here", false).key("webcam");
    [
        shot(ShotMode::Photo, "take-photo", &CAMERA_01, "Take a photo", format!("Copied and saved to {folder}")),
        shot(ShotMode::Document, "scan", &FILE_SCAN, "Scan a document", format!("Saved to {folder}")),
        webcam.on_press(|ui: &mut Ui| ui.act(WindowKind::Main, Action::OpenCamera)),
    ]
}

fn shoot(ui: &mut Ui, tx: &mut Tx, mode: ShotMode) {
    if here(ui).shooting.is_some() {
        ui.toast(tx, "The phone is still waiting for the last one");
        return;
    }
    here(ui).shooting = Some(mode);
    ui.toast(tx, if mode == ShotMode::Document { "Scan the document on your phone" } else { "Take the photo on your phone" });
    ui.ask(
        WindowKind::Main,
        |reply| Action::CameraShot { mode, reply },
        |ui, tx, shot| {
            here(ui).shooting = None;
            // A finished one shows as a notification, which also reaches you if you switched apps meanwhile.
            if let Err(why) = shot {
                let known = matches!(why.code.as_str(), "denied" | "busy" | "unsupported");
                ui.toast(tx, if known { why.msg } else { "The phone could not do that".to_owned() });
            }
        },
    );
}

/// An icon, what it does, and where the result goes: a tile, one line on a short window, a round button on a tiny one.
fn tile(room: Room, glyph: &'static Icon, label: &str, sub: &str, busy: bool) -> El {
    let look = room.look;
    let paint = |el: El| {
        let el = motion::pressable(look.control(el));
        if busy { el.fill(look.strong) } else { el }
    };
    let named = |el: El| el.role("button").label(label.to_owned());
    if room.tiny() {
        let tip = if busy { sub.to_owned() } else { format!("{label}: {sub}") };
        return named(paint(el().size(40.0, 40.0).radius(20.0).center())).help(tip).child(look.icon(glyph, 18.0));
    }
    if room.roomy() {
        let words = col()
            .w_full()
            .gap(2.0)
            .child(look.words(14.0, label.to_owned()).font(look.weight(14.0, 500.0)))
            .child(look.words(12.5, sub.to_owned()).color(look.muted));
        return named(paint(col().min_w(0.0).min_h(96.0).radius(RADIUS).padding(14.0).gap(10.0)))
            .description(sub.to_owned())
            .child(look.icon(glyph, 20.0))
            .child(words);
    }
    let words = look.words(13.0, if busy { sub.to_owned() } else { label.to_owned() });
    let words = words.font(look.weight(13.0, 500.0).lh(15.0)).max_lines(2).min_w(0.0).shrink();
    let line = named(paint(row().min_w(0.0).h(44.0).radius(22.0).px(16.0).gap(10.0).center_y())).child(look.icon(glyph, 18.0)).child(words);
    if busy { line } else { line.help(sub.to_owned()) }
}
