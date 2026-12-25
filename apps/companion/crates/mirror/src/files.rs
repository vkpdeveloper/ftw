//! Pictures out of the window and files into it: screenshots, the handle that drags one out, and files let go over
//! the phone.

use std::path::{Path, PathBuf};
use std::thread;

use calm_logic_mirror::drop::{DropPhone, DropVerdict, Dropped, SHOT_FAILED, ScreenDrag, drop_result_line, drop_verdict};
use calm_types::action::Action;
use calm_ui::Ui;
use rune::Tx;

use crate::state::{MIRROR, Mirror};
use crate::watch::pixels;
use crate::{acts, hands};

#[derive(Default)]
pub struct Files {
    pub drag: ScreenDrag,
    shot: Shot,
    shots: u64,
}

/// The screenshot taken as the handle is pressed, so the drag starts while the button is still held.
#[derive(Default)]
enum Shot {
    #[default]
    None,
    /// The drag may start before the picture is there; it goes out as soon as it is.
    Coming {
        id: u64,
        wanted: bool,
    },
    Ready(Vec<u8>),
}

/// The picture as shown, turned as the window turns it, as a PNG. `None` while there is nothing to take.
fn take(ui: &Ui, then: impl FnOnce(&mut Ui, &mut Tx, Option<Vec<u8>>) + Send + 'static) {
    let page = ui.page::<Mirror>();
    let later = ui.later();
    let turn = calm_media::Turn::from_degrees(page.share.turn.degrees().into());
    let Some(watch) = page.watch.as_ref().filter(|_| page.live()) else { return };
    watch.decoder.picture(None, move |picture| {
        // Packing a full picture takes a while, and this is the decoder's thread.
        thread::spawn(move || {
            let png = picture.and_then(|picture| pixels(picture.turned(turn)).to_png().ok());
            later(Box::new(move |ui, tx| then(ui, tx, png)));
        });
    });
}

/// Saves the screen as a picture, or copies it. The host says where it went.
pub fn shoot(ui: &mut Ui, _tx: &mut Tx, copy: bool) {
    take(ui, move |ui, tx, png| {
        let trouble = if copy { "The screenshot could not be copied." } else { "The screenshot could not be saved." };
        let Some(png) = png else { return acts::say(ui, tx, trouble) };
        tx.live_only();
        ui.ask(
            MIRROR,
            |reply| Action::MirrorShot { png, copy, reply },
            move |ui, tx, done| {
                if !done {
                    acts::say(ui, tx, trouble);
                }
            },
        );
    });
}

// ---- the screenshot dragged out

pub fn handle_pressed(ui: &mut Ui, x: f32, y: f32) {
    let files = &mut ui.page_mut::<Mirror>().files;
    files.drag.press(x.into(), y.into());
    files.shots += 1;
    let id = files.shots;
    files.shot = Shot::Coming { id, wanted: false };
    take(ui, move |ui, tx, png| {
        let files = &mut ui.page_mut::<Mirror>().files;
        let Shot::Coming { id: coming, wanted } = files.shot else { return };
        if coming != id {
            return;
        }
        files.shot = png.map_or(Shot::None, Shot::Ready);
        if wanted {
            drag_out(ui, tx);
        }
    });
}

/// The pointer moved anywhere over the window.
pub fn pointer_moved(ui: &mut Ui, tx: &mut Tx, x: f32, y: f32, down: bool) {
    let files = &mut ui.page_mut::<Mirror>().files;
    if !files.drag.moved(x.into(), y.into(), down) {
        return;
    }
    match &mut files.shot {
        Shot::Coming { wanted, .. } => *wanted = true,
        Shot::None | Shot::Ready(_) => drag_out(ui, tx),
    }
}

fn drag_out(ui: &mut Ui, tx: &mut Tx) {
    let files = &mut ui.page_mut::<Mirror>().files;
    let Shot::Ready(png) = std::mem::take(&mut files.shot) else {
        files.drag.failed();
        return acts::say(ui, tx, SHOT_FAILED);
    };
    // The system's drag takes the pointer from here.
    ui.ask(
        MIRROR,
        |reply| Action::MirrorDragShot { png, reply },
        |ui, tx, done| {
            if !done {
                ui.page_mut::<Mirror>().files.drag.failed();
                acts::say(ui, tx, SHOT_FAILED);
            }
        },
    );
}

pub fn handle_released(ui: &mut Ui, tx: &mut Tx, cancelled: bool) {
    hands::let_go(ui);
    let click = ui.page_mut::<Mirror>().files.drag.released();
    if click && !cancelled {
        shoot(ui, tx, false);
    }
}

// ---- files from this computer

pub fn verdict(ui: &Ui) -> DropVerdict {
    drop_verdict(ui.phone().map(DropPhone::of))
}

pub fn over(ui: &mut Ui, over: bool) {
    ui.page_mut::<Mirror>().files.drag.files_over(over);
}

pub fn dropped(ui: &mut Ui, tx: &mut Tx, paths: &[PathBuf]) {
    let verdict = verdict(ui);
    let names = paths.iter().filter_map(|path: &PathBuf| Path::new(path).file_name()?.to_str());
    match ui.page_mut::<Mirror>().files.drag.dropped(names, &verdict) {
        Dropped::OwnShot => {}
        Dropped::Refused(line) => acts::say(ui, tx, line),
        Dropped::Send if paths.is_empty() => {}
        Dropped::Send => {
            let paths = paths.to_vec();
            ui.ask(
                MIRROR,
                |reply| Action::MirrorSendFiles { paths, reply },
                |ui, tx, result| {
                    let line = drop_result_line(&result, ui.phone_name());
                    acts::say(ui, tx, &line);
                },
            );
        }
    }
}
