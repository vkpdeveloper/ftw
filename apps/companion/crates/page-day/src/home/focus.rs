//! Focus: what reaches you. Deep mode, the phone's sound, Do not disturb and the profile.

use calm_logic::home::DEEP_LENGTHS;
use calm_types::protocol::{DeviceStatus, Feature, ProfileState};
use calm_types::requests::{DeepStart, DndSet, ProfileSet, Request, RingerSet};
use calm_ui::Ui;
use calm_ui::icons::*;
use calm_ui::kit::{Choice, Parts};
use rune::{El, Tx, col, el, row};

use super::phone::RINGERS;
use super::{Home, Room, here};
pub(super) fn section(ui: &Ui, room: Room) -> Option<El> {
    let look = room.look;
    let phone = ui.phone()?;
    // What the phone offers, connected or not: away, the cards keep their shape.
    let offers = |feature| phone.features.contains(&feature);
    let deep = offers(Feature::Deep) && !phone.deep.as_ref().is_some_and(|deep| deep.active);
    let device = phone.device.as_ref().filter(|_| offers(Feature::Device));
    let profile = phone.profile.as_ref().filter(|profile| offers(Feature::Profiles) && profile.profiles.len() > 1);
    if !deep && device.is_none() && profile.is_none() {
        return None;
    }
    let (gap, padding) = room.pick((16.0, 18.0), (12.0, 16.0), (12.0, 16.0));
    let rule = deep && (device.is_some() || profile.is_some());
    let card = room
        .card(col())
        .padding(padding)
        .gap(gap)
        .maybe(deep.then(|| deep_start(ui, room)))
        .maybe(rule.then(|| el().w_full().h(1.0).fill(look.ink_at(0.07))))
        .children(device.into_iter().flat_map(|device| [ringer(room, device), quiet(room, device)]))
        .children(profile.map(|profile| profiles(room, profile)));
    Some(room.section_dimmed("focus", "Focus", card))
}

fn deep_start(ui: &Ui, room: Room) -> El {
    let look = room.look;
    let home = &ui.page::<Home>().here;
    let head = row()
        .w_full()
        .px(2.0)
        .gap(12.0)
        .items_baseline()
        .justify_between()
        .child(look.text(15.0, "Deep mode").font(look.weight(15.0, 500.0)).shrink_by(0.0))
        .child(room.sub("Holds notifications, closes chosen apps").min_w(0.0).shrink());
    let goal = look
        .pill_field("deep-goal", "What will you work on?", &home.goal, |ui| &mut here(ui).goal)
        .prose()
        .on_submit(start)
        .small(!room.roomy());
    let lengths = DEEP_LENGTHS.map(|minutes| Choice::new(minutes, format!("{minutes} min")));
    let length = segments(room, "deep-length", "How long", home.minutes, lengths, |ui, _, minutes| here(ui).minutes = minutes);
    let button = if room.roomy() { look.solid_button("Start") } else { look.small_solid_button("Start") };
    let button = button.key("deep-start").press_if(!home.starting, start);
    col()
        .w_full()
        .gap(room.pick(10.0, 8.0, 8.0))
        .child(head)
        .child(goal.el())
        .child(row().w_full().gap(8.0).center_y().child(el().grow(1.0).min_w(0.0).child(length)).child(button))
}

fn start(ui: &mut Ui, _: &mut Tx) {
    let home = here(ui);
    if std::mem::replace(&mut home.starting, true) {
        return;
    }
    let goal = Some(home.goal.text.trim().to_owned()).filter(|goal| !goal.is_empty());
    let minutes = home.minutes;
    ui.request(DeepStart { goal, minutes }, |ui, tx, answer| {
        here(ui).starting = false;
        match answer {
            Ok(_) => here(ui).goal.clear(),
            Err(why) => ui.fail(tx, &why, None),
        }
    });
}

/// Sends one setting to the phone. The phone's own state shows the change.
fn set<R: Request>(ui: &mut Ui, change: R) {
    ui.request(change, |ui, tx, answer| {
        if let Err(why) = answer {
            ui.fail(tx, &why, None);
        }
    });
}

fn ringer(room: Room, device: &DeviceStatus) -> El {
    let options = RINGERS.map(|(mode, label, glyph)| Choice { icon: room.roomy().then_some(glyph), ..Choice::new(mode, label) });
    let choices = segments(room, "ringer", "Ringer", device.ringer, options, |ui, _, mode| set(ui, RingerSet { mode }));
    labeled(room, "Ringer", choices)
}

fn quiet(room: Room, device: &DeviceStatus) -> El {
    let look = room.look;
    let on = device.dnd;
    let about = if device.dnd_sync == Some(false) { "Only the phone goes quiet" } else { "This computer goes quiet too" };
    let switch = look.switch(on, "Do not disturb").key("dnd").on_press(move |ui: &mut Ui| set(ui, DndSet { on: !on }));
    row()
        .w_full()
        .gap(12.0)
        .center_y()
        .child(look.icon(&MOON_02, 18.0).color(look.ink_at(0.7)))
        .child(
            col()
                .grow(1.0)
                .min_w(0.0)
                .child(look.text(15.0, "Do not disturb").font(look.weight(15.0, 500.0)))
                .child(room.sub(about).w_full()),
        )
        .child(switch)
}

fn profiles(room: Room, profile: &ProfileState) -> El {
    let ids: Vec<String> = profile.profiles.iter().map(|profile| profile.id.clone()).collect();
    let on = ids.iter().position(|id| *id == profile.id).unwrap_or(usize::MAX);
    let options = profile.profiles.iter().enumerate().map(|(i, profile)| Choice::new(i, profile.name.clone()));
    let choices = segments(room, "profile", "Profile", on, options, move |ui, _, i| set(ui, ProfileSet { profile_id: ids[i].clone() }));
    labeled(room, "Profile", choices)
}

/// The kit's segmented control, as tall as the window has room for.
fn segments<T: Copy + PartialEq + 'static>(
    room: Room,
    key: &str,
    label: &str,
    value: T,
    options: impl IntoIterator<Item = Choice<T>>,
    change: impl Fn(&mut Ui, &mut Tx, T) + 'static,
) -> El {
    let look = room.look;
    if room.roomy() {
        look.segmented_tall(key, label, value, options, change)
    } else {
        look.segmented_even(key, label, value, options, change)
    }
    .w_full()
}

/// A setting's name over its choices, or beside them on a short window where they still have room.
fn labeled(room: Room, label: &'static str, choices: El) -> El {
    let look = room.look;
    let name = look.text(15.0, label).font(look.weight(15.0, 500.0)).px(2.0).a11y_hidden();
    if !room.roomy() && room.focus - 32.0 >= 280.0 {
        let choices = el().grow(1.0).min_w(0.0).child(choices);
        return row().w_full().gap(12.0).center_y().child(name.w(62.0).shrink_by(0.0)).child(choices);
    }
    col().w_full().gap(room.pick(8.0, 6.0, 6.0)).child(name).child(choices)
}
