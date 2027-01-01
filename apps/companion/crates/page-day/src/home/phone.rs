//! The phone, as the title of Home: is it OK, at a look, with the two things people do most.

use std::time::Duration;

use calm_logic::home::{SLOWER_ROUTE_TIP, StatusInput, away_tick, battery_line, battery_low, phone_status_line};
use calm_logic::time::local;
use calm_logic_host::accelerator::shortcut_text;
use calm_logic_mirror::summary::{delay_words, elapsed_words, sharing_for};
use calm_types::bridge::{MirrorHomeDo, PathKind, ShortcutId};
use calm_types::protocol::{Feature, Ringer};
use calm_types::requests::FindRing;
use calm_types::{Action, WindowKind};
use calm_ui::icons::*;
use calm_ui::kit::Parts;
use calm_ui::{Ui, motion, now};
use rune::{Cx, El, Icon, Tx, col, el, row, text};

use super::{Home, Room, Tone, here, tinted};
use crate::parts::press_when;

pub(super) const RINGERS: [(Ringer, &str, &Icon); 3] =
    [(Ringer::Normal, "Ring", &NOTIFICATION_03), (Ringer::Vibrate, "Vibrate", &VIBRATE), (Ringer::Silent, "Silent", &NOTIFICATION_OFF_03)];

pub(super) fn card(ui: &Ui, cx: &mut Cx<Ui>, room: Room, needs: usize) -> El {
    let look = room.look;
    let Some(phone) = ui.phone() else { return el() };
    let connected = phone.connected;
    let summary = ui.snap.phones.iter().find(|summary| summary.id == phone.id);
    let next_try = summary.and_then(|summary| summary.next_try);
    // Away, it is drawn when the countdown to the next try says something new; connected, or away and trying now, a
    // minute is enough.
    let tick = away_tick(!connected, next_try, cx.unix_ms(), Some(60_000));
    let now = now(cx, tick.map(|ms| Duration::from_millis(ms.unsigned_abs())));
    // Only the phone the screen window shows has its share on this card.
    let mirror = &ui.snap.mirror;
    let sharing = connected && sharing_for(mirror, Some(&phone.id));
    let device = phone.device.as_ref();
    let relayed = phone.relayed == Some(true);
    let mut status = phone_status_line(
        &StatusInput {
            connected,
            path: phone.path,
            relayed,
            sharing,
            needs,
            deep_until: phone.deep.as_ref().filter(|deep| deep.active).and_then(|deep| deep.ends_at),
            last_seen: summary.and_then(|summary| summary.last_seen),
            next_try,
            now,
        },
        |at| local().hour_minute(at),
    );
    let has_device = ui.has(Feature::Device);
    if room.tiny()
        && has_device
        && let Some(device) = device
        && let Some(battery) = device.battery
    {
        status = format!("{status} · {}", battery_line(battery, device.charging));
    }

    let mut facts = Vec::new();
    if !connected {
        let battery = device.and_then(|device| device.battery);
        facts.extend(battery.map(|battery| room.fact(&BATTERY_FULL, format!("Last seen at {battery}%"), Tone::Plain)));
    } else {
        if let Some(ms) = mirror.delay_ms.filter(|_| sharing) {
            facts.push(room.fact(&TOUCH_INTERACTION_01, delay_words(ms), Tone::Plain));
        }
        if let Some(device) = device.filter(|_| has_device) {
            if let Some(battery) = device.battery {
                let low = battery_low(battery, device.charging);
                let glyph = match (device.charging, low) {
                    (true, _) => &BATTERY_CHARGING_01,
                    (_, true) => &BATTERY_LOW,
                    _ => &BATTERY_FULL,
                };
                let tone = if low { Tone::Warn } else { Tone::Plain };
                facts.push(room.fact(glyph, battery_line(battery, device.charging), tone));
            }
            let ringer = RINGERS.iter().find(|(mode, ..)| *mode == device.ringer).unwrap_or(&RINGERS[0]);
            facts.push(room.fact(ringer.2, ringer.1, Tone::Plain));
            if !sharing {
                facts.push(room.fact(&MOON_02, format!("Do not disturb {}", if device.dnd { "on" } else { "off" }), Tone::Plain));
            }
        }
        if let Some(profile) = phone.profile.as_ref().filter(|_| ui.has(Feature::Profiles)) {
            facts.push(room.fact(&USER, profile.name.clone(), Tone::Plain));
        }
    }

    let line = look.text(13.0, status).color(look.ink_at(0.7)).min_w(0.0).shrink();
    let line = if connected && relayed && phone.path == Some(PathKind::Tailscale) { line.help(SLOWER_ROUTE_TIP) } else { line };
    let dot = el().size(8.0, 8.0).radius(4.0).fill(if connected { look.ink } else { look.ink_at(0.3) });
    let size = room.pick(42.0, 34.0, 28.0);
    let name = text(phone.name.clone()).font(look.display_style(size).lh(size * 1.05)).color(look.ink).truncate().role("heading").level(1);
    let about = col()
        .grow(1.0)
        .shrink()
        .flex_basis(room.pick(440.0, 380.0, 280.0))
        .min_w(0.0)
        .gap(room.pick(12.0, 8.0, 6.0))
        .child(row().w_full().gap(8.0).center_y().child(dot).child(line))
        .child(name)
        // On a tiny window the facts give way: Focus right below shows the ringer, Do not disturb and profile, the
        // status line the battery.
        .maybe((!facts.is_empty() && !room.tiny()).then(|| row().w_full().flex_wrap().gaps(6.0, 20.0).children(facts)))
        .maybe(sharing.then(|| mirror_toggles(ui, cx, room)));
    let ringing = ui.page::<Home>().here.ringing;
    let buttons = match (connected, sharing) {
        (false, _) => vec![
            button(room, Some(&ARROW_RIGHT_01), "Try now", None, true)
                .key("try-now")
                .on_press(|ui: &mut Ui| ui.act(WindowKind::Main, Action::TryNow)),
        ],
        (true, true) => mirror_buttons(room, ringing),
        (true, false) => phone_buttons(ui, room, ringing),
    };
    let (down, y) = room.pick((20.0, 8.0), (12.0, 4.0), (10.0, 0.0));
    row()
        .key("phone-card")
        .w_full()
        .role("region")
        .label("Phone")
        .flex_wrap()
        .center_y()
        .gaps(down, 28.0)
        .px(6.0)
        .py(y)
        .child(about)
        .child(row().flex_wrap().center_y().gap(10.0).children(buttons))
}

/// A big pill for the phone card: solid for the main action, else a quiet one. `more` is fainter words after it.
pub(super) fn button(room: Room, glyph: Option<&'static Icon>, label: &str, more: Option<String>, solid: bool) -> El {
    let look = room.look;
    let h = room.pick(44.0, 40.0, 40.0);
    let ink = if solid { look.bg } else { look.ink };
    let pill = motion::pressable(row().h(h).px(18.0).radius(h / 2.0).center().gap(8.0)).role("button");
    let pill = if solid { pill.fill(look.ink).hover_brightness(0.92) } else { look.control(pill) };
    pill.maybe(glyph.map(|glyph| look.icon(glyph, 17.0).color(ink)))
        .child(look.text(14.0, label).font(look.weight(14.0, 500.0)).color(ink))
        .maybe(more.map(|more| look.text(14.0, more).color(ink.alpha(0.55))))
}

/// Find phone, or Stop ringing while it rings.
fn ring_button(room: Room, ringing: bool, solid: bool) -> El {
    let (glyph, label) = if ringing { (&STOP, "Stop ringing") } else { (&LOCATE, "Find phone") };
    button(room, Some(glyph), label, None, solid).key("ring").on_press(move |ui: &mut Ui| {
        here(ui).ringing = !ringing;
        ui.request(FindRing { on: !ringing }, |ui, tx, answer| {
            if let Err(why) = answer {
                here(ui).ringing = false;
                ui.fail(tx, &why, None);
            }
        });
    })
}

fn phone_buttons(ui: &Ui, room: Room, ringing: bool) -> Vec<El> {
    let has_screen = ui.has(Feature::Screen);
    // The global shortcut, while it works, so it can be learned from the button.
    let chord = ui.snap.shortcuts.get(&ShortcutId::ShowScreen).filter(|state| state.key.on && !state.key.accelerator.is_empty());
    let chord = chord.map(|state| shortcut_text(&state.key.accelerator, ui.snap.os));
    let show = has_screen.then(|| {
        button(room, Some(&SMART_PHONE_01), "Show phone screen", chord, true)
            .key("show-screen")
            .on_press(|ui: &mut Ui| ui.act(WindowKind::Main, Action::OpenMirror))
    });
    show.into_iter().chain(ui.has(Feature::Device).then(|| ring_button(room, ringing, !has_screen))).collect()
}

/// While the phone screen window is open: back to it, or stop showing it; Stop ringing stays while the phone rings.
fn mirror_buttons(room: Room, ringing: bool) -> Vec<El> {
    let front =
        button(room, Some(&SQUARE_ARROW_UP_02), "Bring to front", None, true).key("mirror-front").on_press(mirror(MirrorHomeDo::Front));
    let stop = button(room, Some(&STOP), "Stop", None, false).key("mirror-stop").on_press(mirror(MirrorHomeDo::Stop));
    [front, stop].into_iter().chain(ringing.then(|| ring_button(room, ringing, false))).collect()
}

fn mirror(what: MirrorHomeDo) -> impl Fn(&mut Ui, &mut Tx) + 'static {
    move |ui, _| ui.act(WindowKind::Main, Action::MirrorHome(what))
}

/// Control, Sound and Recording of the phone screen window, each saying what it is: View only is plain words, as
/// there is nothing to press.
fn mirror_toggles(ui: &Ui, cx: &Cx<Ui>, room: Room) -> El {
    let summary = &ui.snap.mirror;
    let since = summary.recording_since;
    let now = now(cx, since.map(|_| Duration::from_secs(1)));
    let control = if summary.control {
        Some(toggle(room, &TOUCH_INTERACTION_01, "Stop control", true, false).key("mirror-control").on_press(mirror(MirrorHomeDo::Control)))
    } else {
        summary.live.then(|| room.fact(&VIEW, "View only", Tone::Plain).pr(8.0))
    };
    // The saved choice, as the window's speaker button shows it; the press flips that choice.
    let sound = ui.has(Feature::MirrorAudio).then(|| {
        let (glyph, label) = if summary.sound_choice { (&VOLUME_HIGH, "Audio on") } else { (&VOLUME_OFF, "Audio off") };
        toggle(room, glyph, label, summary.sound_choice, false).key("mirror-sound").on_press(mirror(MirrorHomeDo::Sound))
    });
    let (glyph, label) = match since {
        Some(since) => (&STOP, format!("Recording {}", elapsed_words(now - since))),
        None => (&RECORD, "Record".to_owned()),
    };
    let can = summary.live || since.is_some();
    let record = toggle(room, glyph, &label, since.is_some(), true).key("mirror-record");
    let record = press_when(record, can, mirror(MirrorHomeDo::Record)).when(!can, |el| el.dim(0.4));
    row().w_full().flex_wrap().gap(8.0).center_y().maybe(control).maybe(sound).child(record)
}

/// A pressed-or-not pill for the phone screen's state; red only for a recording.
fn toggle(room: Room, glyph: &'static Icon, label: &str, on: bool, red: bool) -> El {
    let look = room.look;
    let h = room.pick(38.0, 32.0, 32.0);
    let pill = motion::pressable(row().h(h).px(16.0).radius(h / 2.0).center().gap(8.0)).role("button").checked(on);
    let (pill, ink) = match (on, red) {
        (false, _) => (look.control(pill), look.ink),
        (true, true) => (pill.fill(calm_ui::theme::rgb(0xff5a50, 0.2)), tinted(look, 0xff5a50, 0.6)),
        (true, false) => (pill.fill(look.ink), look.bg),
    };
    pill.child(look.icon(glyph, 16.0).color(ink)).child(look.text(13.5, label.to_owned()).font(look.weight(13.5, 500.0)).color(ink))
}
