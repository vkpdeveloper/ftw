//! The phone in the title row, as a button: it opens a small panel with the battery and route, the ringer, Do not
//! disturb, Show phone screen and Find phone, and with several phones paired, which one CalmOS acts on.

use std::time::Duration;

use calm_logic::home::{SLOWER_ROUTE_TIP, away_tick, battery_line, phone_pill_text, route_long};
use calm_logic::pairing::phone_choices;
use calm_types::bridge::{LivePhone, PathKind};
use calm_types::protocol::{DeviceStatus, Feature, Ringer};
use calm_types::requests::{DndSet, FindRing, Request, RingerSet};
use calm_types::{Action, Snapshot, View, WindowKind};
use rune::{Align, Cx, El, HasPopup, Icon, Side, Tx, col, el, row};

use super::Shell;
use crate::icons::{ARROW_DOWN_01, LOCATE, SMART_PHONE_01, STOP, TICK_02};
use crate::kit::{Choice, Parts};
use crate::{Look, Ui, motion, now};

const PILL: &str = "phone-pill";

#[derive(Default)]
pub(super) struct Panel {
    open: bool,
    /// Kept while the panel is closed: the phone rings on, so Stop ringing stays.
    ringing: bool,
}

fn panel_of(ui: &mut Ui) -> &mut Panel {
    &mut ui.page_mut::<Shell>().phone
}

pub(super) fn follow(ui: &mut Ui, before: &Snapshot) {
    let of = |snap: &Snapshot| snap.phone.as_ref().map(|phone| (phone.id.clone(), phone.connected));
    if of(before) != of(&ui.snap) {
        panel_of(ui).ringing = false;
    }
}

/// On Home the phone card says all this, so there it shows only when there are several phones to pick from.
fn shown(ui: &Ui) -> Option<&LivePhone> {
    ui.phone().filter(|phone| !phone.name.is_empty() && (ui.view != View::Home || ui.snap.phones.len() > 1))
}

pub(super) fn pill(ui: &Ui, look: Look) -> Option<El> {
    let phone = shown(ui)?;
    let profile = phone.profile.as_ref().map(|profile| profile.name.as_str());
    let words = phone_pill_text(&phone.name, phone.connected, phone.path, phone.device.as_ref(), profile);
    let ink = if look.glass.is_some() { look.ink_at(0.7) } else { look.muted };
    let button = row()
        .key(PILL)
        .role("button")
        .label(&*words)
        .has_popup(HasPopup::Dialog)
        .expanded(ui.page::<Shell>().phone.open)
        .no_window_drag()
        .hover_group()
        .min_w(0.0)
        .min_h(24.0)
        .shrink()
        .gap(8.0)
        .center_y()
        .radius(15.0)
        .child(el().size(6.0, 6.0).radius(3.0).fill(if phone.connected { look.ink } else { look.ink_at(0.3) }))
        .child(look.text(12.5, words).color(ink).group_color(look.ink).min_w(0.0).shrink())
        .child(look.icon(&ARROW_DOWN_01, 12.0).color(ink.alpha(ink.a * 0.6)).group_color(look.ink));
    let button = if look.glass.is_some() { look.control(button.py(6.0).pl(10.0).pr(12.0)) } else { button };
    Some(
        button
            .on_press(|ui: &mut Ui| panel_of(ui).open ^= true)
            // It goes with the page it was on, and the panel with it.
            .on_unmount(|ui: &mut Ui, tx| {
                panel_of(ui).open = false;
                tx.live_only();
            }),
    )
}

pub(super) fn panel(ui: &Ui, look: Look, cx: &Cx<Ui>) -> Option<El> {
    let phone = shown(ui).filter(|_| ui.page::<Shell>().phone.open)?;
    let device = phone.device.as_ref().filter(|_| phone.connected);
    let panel = look.panel(col()).key("phone-panel").w(300.0).padding(6.0).gap(4.0).radius(16.0).role("dialog").label(&*phone.name);
    Some(
        motion::popover(panel, 1.0, 0.0)
            .anchored(PILL, Side::Bottom, Align::End, 8.0)
            .anchored_margin(8.0)
            .modal_tx(true, |ui: &mut Ui, _| panel_of(ui).open = false)
            .focus_return(PILL)
            .maybe(choices(ui, look, phone))
            .child(status(ui, look, cx, phone))
            .maybe(device.map(|device| sound(look, device)))
            .maybe(actions(ui, look)),
    )
}

/// Rows for the hairlines between the panel's parts.
fn part(look: Look, sides: [f32; 4]) -> El {
    col().w_full().border_sides(sides, look.ink_at(0.08))
}

fn line(look: Look, key: String, words: &str, glyph: Option<&'static Icon>) -> El {
    row()
        .key(key)
        .w_full()
        .h(36.0)
        .px(12.0)
        .gap(10.0)
        .center_y()
        .radius(10.0)
        .no_focus_ring()
        .hover_fill(look.ink_at(0.09))
        .focus_fill(look.ink_at(0.09))
        .label(words)
        .maybe(glyph.map(|glyph| look.icon(glyph, 16.0).color(look.ink_at(0.7))))
        .child(look.text(13.5, words).grow(1.0).min_w(0.0))
}

fn choices(ui: &Ui, look: Look, phone: &LivePhone) -> Option<El> {
    let choices = phone_choices(&ui.snap.phones, Some(&phone.id));
    if choices.is_empty() {
        return None;
    }
    let rows = choices.into_iter().map(|choice| {
        let (id, checked) = (choice.id, choice.checked);
        let mark =
            if checked { look.icon(&TICK_02, 15.0).color(look.ink_at(0.7)) } else { look.text(12.5, "Use this phone").color(look.muted) };
        line(look, format!("phone-{id}"), &choice.label, None).role("radio").checked(checked).child(mark).on_press(move |ui: &mut Ui| {
            if !checked {
                let patch = [("phoneChoice".to_owned(), id.clone().into())].into();
                ui.act(WindowKind::Main, Action::SetSettings { patch });
            }
        })
    });
    Some(part(look, [0.0, 0.0, 1.0, 0.0]).key("phones").pb(4.0).role("radiogroup").label("Phone in use").children(rows))
}

fn status(ui: &Ui, look: Look, cx: &Cx<Ui>, phone: &LivePhone) -> El {
    let quiet = |words: String| look.words(12.5, words).color(look.muted).w_full();
    let words = col().w_full().px(12.0).pb(4.0).pt(8.0).child(look.text(15.0, &*phone.name).font(look.weight(15.0, 500.0)));
    if phone.connected {
        let relayed = phone.relayed == Some(true);
        let route = quiet(route_long(phone.path, relayed).to_owned());
        let slower = relayed && phone.path == Some(PathKind::Tailscale);
        return words
            .child(if slower { route.help(SLOWER_ROUTE_TIP) } else { route })
            .maybe(phone.device.as_ref().and_then(|device| Some(quiet(battery_line(device.battery?, device.charging)))));
    }
    let away = ui.snap.phones.iter().find(|summary| summary.id == phone.id);
    let next_try = away.and_then(|away| away.next_try);
    let tick = away_tick(true, next_try, cx.unix_ms(), None).map(|ms| Duration::from_millis(ms.unsigned_abs()));
    words.child(quiet(calm_logic::format::away_line(&phone.name, away.and_then(|away| away.last_seen), next_try, now(cx, tick))))
}

fn sound(look: Look, device: &DeviceStatus) -> El {
    let ringers = [Choice::new(Ringer::Normal, "Ring"), Choice::new(Ringer::Vibrate, "Vibrate"), Choice::new(Ringer::Silent, "Silent")];
    let dnd = device.dnd;
    col()
        .w_full()
        .gap(8.0)
        .px(6.0)
        .pb(4.0)
        .child(look.segmented_even("ringer", "Ringer", device.ringer, ringers, |ui, _, mode| ask(ui, RingerSet { mode })))
        .child(
            row()
                .w_full()
                .gap(12.0)
                .px(6.0)
                .center_y()
                .child(look.text(13.5, "Do not disturb").grow(1.0).min_w(0.0))
                .child(look.switch(dnd, "Do not disturb").key("dnd").on_press(move |ui: &mut Ui| ask(ui, DndSet { on: !dnd }))),
        )
}

fn ask<R: Request>(ui: &Ui, params: R) {
    ui.request(params, |ui, tx, done| {
        if let Err(why) = done {
            ui.fail(tx, &why, Some(R::T));
        }
    });
}

fn actions(ui: &Ui, look: Look) -> Option<El> {
    let (screen, find) = (ui.has(Feature::Screen), ui.has(Feature::Device));
    if !screen && !find {
        return None;
    }
    let ringing = ui.page::<Shell>().phone.ringing;
    let (words, glyph) = if ringing { ("Stop ringing", &STOP) } else { ("Find phone", &LOCATE) };
    Some(
        part(look, [1.0, 0.0, 0.0, 0.0])
            .pt(4.0)
            .maybe(screen.then(|| {
                line(look, "show-screen".into(), "Show phone screen", Some(&SMART_PHONE_01)).role("button").on_press(|ui: &mut Ui| {
                    ui.act(WindowKind::Main, Action::OpenMirror);
                    panel_of(ui).open = false;
                })
            }))
            .maybe(find.then(|| {
                line(look, "find-phone".into(), words, Some(glyph))
                    .role("button")
                    .on_press(move |ui: &mut Ui, _: &mut Tx| ring(ui, !ringing))
            })),
    )
}

fn ring(ui: &mut Ui, on: bool) {
    panel_of(ui).ringing = on;
    ui.request(FindRing { on }, |ui, tx, done| {
        if let Err(why) = done {
            panel_of(ui).ringing = false;
            ui.fail(tx, &why, Some(FindRing::T));
        }
    });
}
