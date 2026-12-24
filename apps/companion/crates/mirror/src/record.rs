//! Recording the picture and the phone's sound to a video. It is saved by itself when the share ends or the window
//! closes.

use std::sync::mpsc::sync_channel;
use std::time::Duration;

use calm_logic_mirror::recording::{CANT_START, RecordStep, Recording};
use calm_logic_mirror::screenstate::MirrorStage;
use calm_media::Recorder;
use calm_types::Millis;
use calm_types::action::{Action, Reply};
use calm_types::bridge::RecordingExt;
use calm_ui::Ui;
use rune::Tx;

use crate::acts;
use crate::state::{MIRROR, Mirror};

#[derive(Default)]
pub struct Record {
    pub state: Recording,
    recorder: Option<Recorder>,
}

/// A share that is being taken back goes on being recorded.
fn shares(page: &Mirror) -> bool {
    matches!(page.share.stage, MirrorStage::Live | MirrorStage::Reconnecting)
}

pub fn toggle(ui: &mut Ui, tx: &mut Tx) {
    let page = ui.page_mut::<Mirror>();
    let live = page.live() && page.share.pictured;
    match page.record.state.toggle(live, page.share.frame.unwrap_or_default()) {
        Some(RecordStep::Start) => start(ui),
        Some(RecordStep::Stop { closing }) => finish(ui, closing),
        None => return,
    }
    tx.animated();
}

/// The window goes: the host says it was saved, as no one sees a note here.
pub fn leave(ui: &mut Ui) {
    if let Some(RecordStep::Stop { closing }) = ui.page_mut::<Mirror>().record.state.stop(true) {
        finish(ui, closing);
    }
}

/// The share ended: what was recorded is saved.
pub fn sync(ui: &mut Ui, tx: &mut Tx) {
    let page = ui.page_mut::<Mirror>();
    if !shares(page)
        && let Some(RecordStep::Stop { closing }) = page.record.state.stop(false)
    {
        finish(ui, closing);
        tx.animated();
    }
}

fn start(ui: &mut Ui) {
    let visit = ui.page::<Mirror>().visit;
    ui.ask(
        MIRROR,
        |reply| Action::MirrorRecord { ext: RecordingExt::Mp4, reply },
        move |ui, tx, ready| {
            let same = ui.page::<Mirror>().visit == visit;
            if !ready {
                if same {
                    ui.page_mut::<Mirror>().record.state.failed();
                    acts::say(ui, tx, CANT_START);
                }
                return;
            }
            let page = ui.page_mut::<Mirror>();
            if !same || !page.record.state.started(shares(page), tx.unix_ms()) {
                // The share or the window ended meanwhile.
                ui.act(MIRROR, Action::MirrorRecordEnd { keep: false, tell: false, reply: Reply::none() });
                return;
            }
            begin(ui, tx);
        },
    );
}

fn begin(ui: &mut Ui, tx: &mut Tx) {
    tx.animated();
    let (chunks, failed) = (ui.later(), ui.later());
    let write = move |bytes| {
        let (sender, written) = sync_channel(1);
        chunks(Box::new(move |ui, tx| {
            tx.live_only();
            ui.act(
                MIRROR,
                Action::MirrorRecordChunk {
                    bytes,
                    reply: Reply::new(move |ok| {
                        let _ = sender.send(ok);
                    }),
                },
            );
        }));
        // On the recorder's own thread. A host that went drops the reply, which ends the wait.
        written.recv().unwrap_or(false)
    };
    let on_fail = move || {
        failed(Box::new(|ui, tx| {
            if let Some(RecordStep::Stop { closing }) = ui.page_mut::<Mirror>().record.state.stop(false) {
                finish(ui, closing);
                tx.animated();
            }
        }));
    };
    let page = ui.page_mut::<Mirror>();
    let player = page.sound.player.as_ref();
    let sound = player.and_then(|player| player.format());
    let with_sound = sound.is_some();
    let recorder = Recorder::start(sound, write, on_fail);
    if let Some(watch) = &page.watch {
        watch.decoder.record(Some(recorder.clone()));
    }
    if let Some(player) = player.filter(|_| with_sound) {
        player.record(Some(recorder.clone()));
    }
    page.record.recorder = Some(recorder);
}

fn finish(ui: &mut Ui, closing: bool) {
    let later = ui.later();
    let page = ui.page_mut::<Mirror>();
    if let Some(watch) = &page.watch {
        watch.decoder.record(None);
    }
    if let Some(player) = &page.sound.player {
        player.record(None);
    }
    let Some(recorder) = page.record.recorder.take() else { return };
    let visit = page.visit;
    recorder.stop(move |whole| {
        later(Box::new(move |ui, _| {
            ui.ask(
                MIRROR,
                |reply| Action::MirrorRecordEnd { keep: whole, tell: closing, reply },
                move |ui, tx, folder| {
                    if ui.page::<Mirror>().visit == visit {
                        saved(ui, tx, folder);
                    }
                },
            );
        }));
    });
}

fn saved(ui: &mut Ui, tx: &mut Tx, folder: Option<String>) {
    let now: Millis = tx.unix_ms();
    let record = &mut ui.page_mut::<Mirror>().record.state;
    let trouble = record.saved(folder, now);
    let until = record.note_until();
    tx.animated();
    if let Some(trouble) = trouble {
        acts::say(ui, tx, trouble);
    }
    if let Some(until) = until {
        ui.after(tx, Duration::from_millis((until - now).max(0) as u64), move |ui, tx| {
            let record = &mut ui.page_mut::<Mirror>().record.state;
            if record.note_until() == Some(until) {
                record.close_note();
                tx.animated();
            }
        });
    }
}

/// Shows the last recording in its folder.
pub fn show(ui: &mut Ui) {
    ui.page_mut::<Mirror>().record.state.close_note();
    ui.act(MIRROR, Action::MirrorRecordShow);
}
