//! Now: what plays, live updates and files on their way. And a deep session while it runs.

use std::path::PathBuf;
use std::time::Duration;

use calm_logic::format::bytes_label;
use calm_logic::home::deep_done_line;
use calm_logic::time::local;
use calm_types::bridge::{Direction, ImageId, Transfer, TransferState};
use calm_types::protocol::{Feature, LiveUpdate, MediaAction, MediaState};
use calm_types::requests::{DeepEnd, MediaControl};
use calm_types::{Action, Millis, WindowKind};
use calm_ui::icons::*;
use calm_ui::kit::Parts;
use calm_ui::{Ui, motion, now};
use rune::{Cx, El, TextStyle, col, el, row, text};

use super::phone::button;
use super::{Home, Room, here};
use crate::parts::ruled;

/// How long the line about a finished deep session stays.
const DEEP_DONE_SHOWN: Millis = 6000;

/// Hidden when nothing goes on.
pub(super) fn section(ui: &Ui, room: Room) -> Option<El> {
    let phone = ui.phone()?;
    let playing = phone.media.as_ref().filter(|_| ui.has(Feature::Media));
    let updates: &[LiveUpdate] = if ui.has(Feature::Notifications) { &phone.live_updates } else { &[] };
    // Failed sends sit in Needs you, with Try again; the rest of the latest few, failed receives too, show here.
    let stopped = |transfer: &&Transfer| transfer.direction == Direction::Out && transfer.state == TransferState::Failed;
    let transfers: Vec<_> = ui.snap.transfers.iter().take(5).filter(|transfer| !stopped(transfer)).take(3).collect();
    if playing.is_none() && updates.is_empty() && transfers.is_empty() {
        return None;
    }
    let playing = playing.map(|media| now_playing(ui, room, media, &phone.name).key("playing"));
    let updates = updates.iter().map(|item| update_row(ui, room, item).key(format!("live-{}", item.key)));
    let transfers = transfers.into_iter().map(|transfer| transfer_row(ui, room, transfer).key(format!("transfer-{}", transfer.id)));
    let rows = playing.into_iter().chain(updates).chain(transfers).enumerate().map(|(i, row)| motion::row(row, i));
    Some(room.section("now", "Now", room.card(col().clip_rounded(22.0)).children(ruled(room.look, rows))))
}

/// A row's title over its quiet line, both cut to one line.
fn about(room: Room, size: f32, title: String, sub: String) -> El {
    col().grow(1.0).min_w(0.0).child(room.look.text(size, title).w_full()).child(room.sub(sub).w_full())
}

fn joined(parts: [Option<&str>; 2]) -> String {
    parts.into_iter().flatten().filter(|part| !part.is_empty()).collect::<Vec<_>>().join(" · ")
}

/// What stands before a row's words: as wide as the art of what plays, so all the words start on one line.
fn lead(room: Room, shown: El) -> El {
    el().w(art_side(room)).center().shrink_by(0.0).child(shown)
}

fn art_side(room: Room) -> f32 {
    room.pick(56.0, 44.0, 40.0)
}

fn update_row(ui: &Ui, room: Room, item: &LiveUpdate) -> El {
    room.row()
        .child(lead(room, room.look.phone_image(ui, &ImageId::AppIcon(item.pkg.clone()), 9.0).size(32.0, 32.0)))
        .child(about(room, 14.5, item.title.clone(), joined([Some(&item.status), Some(&item.app_name)])))
        .maybe(item.percent.map(|percent| room.bar(&item.title, percent as f32 / 100.0).w(90.0)))
}

fn now_playing(ui: &Ui, room: Room, media: &MediaState, on: &str) -> El {
    let look = room.look;
    let side = art_side(room);
    let art = match &media.art {
        Some(art) => look.phone_image(ui, &ImageId::Art(art.clone()), 14.0).size(side, side),
        None => el().size(side, side).radius(14.0).fill(look.surface).center().child(look.text(16.0, "♪").color(look.muted)).a11y_hidden(),
    };
    let state = format!("{} on {on}", if media.playing { "Playing" } else { "Paused" });
    let control = |button: El, key: &str, action: MediaAction| {
        button.key(format!("media-{key}")).on_press(move |ui: &mut Ui| {
            ui.request(MediaControl { action }, |ui, tx, answer| {
                if answer.is_err() {
                    ui.toast(tx, "The phone did not respond");
                }
            });
        })
    };
    let (glyph, label, action) = if media.playing { (&PAUSE, "Pause", MediaAction::Pause) } else { (&PLAY, "Play", MediaAction::Play) };
    let (step, main) = if room.tiny() { (34.0, 38.0) } else { (38.0, 44.0) };
    let volume = |glyph, label, key, action| (!room.tiny()).then(|| control(look.round_button(glyph, label, 32.0), key, action));
    room.row()
        .child(art)
        .child(about(room, 15.0, media.title.clone().unwrap_or_else(|| "Unknown".into()), joined([media.artist.as_deref(), Some(&state)])))
        .child(
            row()
                .gap(6.0)
                .center_y()
                .maybe(volume(&VOLUME_LOW, "Volume down", "quieter", MediaAction::VolumeDown))
                .child(control(look.round_button(&PREVIOUS, "Previous", step), "previous", MediaAction::Prev))
                .child(control(look.round_button_on(glyph, label, main), "play", action))
                .child(control(look.round_button(&NEXT, "Next", step), "next", MediaAction::Next))
                .maybe(volume(&VOLUME_HIGH, "Volume up", "louder", MediaAction::VolumeUp)),
        )
}

fn transfer_row(ui: &Ui, room: Room, transfer: &Transfer) -> El {
    let look = room.look;
    let coming = transfer.direction == Direction::In;
    let size = bytes_label(transfer.size);
    let sub = match transfer.state {
        TransferState::Running => {
            format!("{}, {} of {size}", if coming { "Receiving" } else { "Sending" }, bytes_label(transfer.done))
        }
        TransferState::Failed => {
            let why = transfer.reason.as_deref().unwrap_or("the phone went away");
            format!("{}, {why}", if coming { "Did not arrive" } else { "Did not send" })
        }
        TransferState::Done if coming => format!("Saved in {}, {size}", ui.snap.save_to.label),
        TransferState::Done => format!("Sent, {size}"),
    };
    let end = match (transfer.state, &transfer.path) {
        (TransferState::Running, _) => {
            let part = if transfer.size == 0 { 0.0 } else { transfer.done as f32 / transfer.size as f32 };
            Some(room.bar(&transfer.name, part).w(90.0))
        }
        (TransferState::Done, Some(path)) if coming && !path.is_empty() => {
            let path = PathBuf::from(path);
            Some(
                look.pill("Show in folder")
                    .key(format!("folder-{}", transfer.id))
                    .on_press(move |ui: &mut Ui| ui.act(WindowKind::Main, Action::OpenDownload { path: path.clone() })),
            )
        }
        _ => None,
    };
    room.row()
        .child(lead(room, look.icon(&FILE_01, 20.0).color(look.muted)).a11y_hidden())
        .child(about(room, 14.5, transfer.name.clone(), sub))
        .maybe(end)
}

/// While deep mode runs it takes the top of the page: the goal, what is left, and the way out.
pub(super) fn deep_running(ui: &Ui, cx: &mut Cx<Ui>, room: Room) -> Option<El> {
    let look = room.look;
    let deep = ui.phone()?.deep.as_ref().filter(|deep| deep.active && ui.has(Feature::Deep))?;
    let goal = deep.goal.clone().filter(|goal| !goal.is_empty()).unwrap_or_else(|| "Focus".into());
    let size = room.pick(28.0, 22.0, 22.0);
    let rest = "and the apps you chose stay closed on both screens.";
    let about = match deep.ends_at {
        Some(end) => format!("Notifications wait here until {}, {rest}", local().hour_minute(end)),
        None => format!("Notifications wait here, {rest}"),
    };
    let end = button(room, Some(&STOP), "End deep mode", None, false).key("deep-end");
    let end = end.press_if(!ui.page::<Home>().here.ending, |ui: &mut Ui| {
        here(ui).ending = true;
        ui.request(DeepEnd {}, |ui, tx, answer| {
            here(ui).ending = false;
            if let Err(why) = answer {
                ui.fail(tx, &why, None);
            }
        });
    });
    let (x, y) = room.pick((26.0, 24.0), (20.0, 16.0), (20.0, 16.0));
    let card = room
        .card(col())
        .px(x)
        .py(y)
        .gap(6.0)
        .child(text(goal).font(look.display_style(size).lh(size * 1.375)).color(look.ink).wrap().w_full())
        .children(deep.ends_at.map(|end| countdown(ui, cx, room, end)))
        .child(look.words(13.0, about).color(look.muted).w_full())
        .child(row().mt(room.pick(12.0, 6.0, 6.0)).child(end));
    Some(room.section("deep", "Deep mode", card))
}

/// Ticks every second, only while deep mode runs.
fn countdown(ui: &Ui, cx: &mut Cx<Ui>, room: Room, end: Millis) -> El {
    let look = room.look;
    let now = now(cx, Some(Duration::from_secs(1)));
    let left = (end - now).max(0);
    let start = ui.page::<Home>().here.deep.map_or(now, |(_, start)| start);
    let done = (now - start) as f32 / (end - start).max(1) as f32;
    let size = room.pick(64.0, 44.0, 44.0);
    let clock = format!("{}:{:02}", left / 60_000, left % 60_000 / 1000);
    let style = TextStyle { weight: 300.0, ..look.mono(size).lh(size * 1.1).tracking(-0.025 * size) };
    col().w_full().child(text(clock).font(style).color(look.ink).role("timer")).child(room.bar("Time gone", done).w_full().mt(8.0).mb(6.0))
}

/// One line for a few seconds when a deep session ends, on either device: "50 min of deep work."
pub(super) fn deep_done(ui: &Ui, cx: &mut Cx<Ui>, room: Room) -> Option<El> {
    let done = ui.phone()?.deep_done.as_ref()?;
    let until = done.at + DEEP_DONE_SHOWN;
    if until <= cx.unix_ms() {
        return None;
    }
    cx.wake_at_unix(until);
    Some(room.line("deep-done", deep_done_line(done.minutes)))
}
