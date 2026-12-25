//! The cards that open over the window: More for the phone, the numbers behind the delay, and the keys.

use calm_logic_mirror::frame::Rect;
use calm_logic_mirror::launcher::{DND_REASON, MoreMenu, MorePlacement, more_placement, screen_label, screen_tip, volume_share};
use calm_logic_mirror::parts::ChromeLayout;
use calm_logic_mirror::shortcuts::keyboard_help;
use calm_types::bridge::LauncherDnd;
use calm_types::protocol::{Feature, LauncherScreen, ProfileState};
use calm_types::requests::VolumeLevel;
use calm_ui::{Parts, Ui, icons, motion, now};
use rune::{Align, Curve, Cx, Drag, Easing, El, Icon, Key, KeyEvent, Phase, ScrollSpec, Side, Tx, col, el, row, spacer, text};
use std::time::Duration;

use crate::chrome::{card, delay, delay_rect, small, tabular};
use crate::state::{MAC, Mirror};
use crate::window::Scene;
use crate::{acts, hands};

const MORE_WIDTH: f64 = 248.0;
const DELAY_CARD: f64 = 300.0;
const KEYS_CARD: f64 = 300.0;
const KEYS_TOP: f64 = 52.0;
const CLOSE_KEYS: &str = "close-keys";

pub fn panels(scene: &Scene, cx: &Cx<Ui>, places: &ChromeLayout, more: &MoreMenu, more_shows: bool) -> Vec<El> {
    let page = scene.page;
    let mut panels = Vec::new();
    if page.timing() {
        let chip = delay_rect(scene, places);
        let shows = page.hands.near || page.hands.on_buttons || page.panels.more;
        panels.push(delay(scene, chip, shows).key("delay-chip"));
        if page.panels.delay {
            panels.push(numbers(scene, cx, chip));
        }
    }
    if more_shows {
        let place = more_placement(scene.win, places.nav.y, places.nav.right(), MORE_WIDTH);
        panels.push(more_panel(scene, more, &place));
    }
    if page.panels.keys {
        panels.push(keys(scene));
    }
    panels
}

fn above(card: El, place: &MorePlacement) -> El {
    card.pin(Some(place.x as f32), None, None, Some(place.bottom as f32)).w(place.width as f32).max_h(place.max_height as f32)
}

/// A press elsewhere closes the More panel; one on its own button is the button's to answer.
pub fn pressed_beside(ui: &mut Ui, tx: &mut Tx) {
    let panels = &mut ui.page_mut::<Mirror>().panels;
    if panels.more && !panels.on_more && !panels.on_toggle {
        panels.more = false;
        tx.animated();
    }
}

// ---- the delay's numbers and the keys

fn line(scene: &Scene, label: &str, value: &str, numbers: bool) -> El {
    let style = scene.look.style(11.5).lh(17.5);
    let style = if numbers { tabular(style) } else { style };
    row()
        .w_full()
        .gap(10.0)
        .child(text(label).font(style).color(scene.skin.quiet))
        .child(spacer())
        .child(text(value).font(style).color(scene.skin.ink).wrap().align(Align::End).min_w(0.0).shrink())
}

fn scroller(key: &'static str) -> El {
    col().key(key).w_full().shrink().min_h(0.0).scroll(ScrollSpec::default())
}

/// The numbers behind the readout, with a way to copy them. It stays while the pointer is on the screen.
fn numbers(scene: &Scene, cx: &Cx<Ui>, chip: Rect) -> El {
    now(cx, Some(Duration::from_millis(500)));
    let place = more_placement(scene.win, chip.y, chip.right(), DELAY_CARD);
    let rows = acts::stats(scene.ui);
    let close = |ui: &mut Ui, _: &mut Tx| ui.page_mut::<Mirror>().panels.delay = false;
    let actions = row()
        .justify_end()
        .gap(4.0)
        .child(small(scene, "Copy stats", 26.0).key("copy-stats").on_press(acts::copy_stats))
        .child(small(scene, "Close", 26.0).key("close-delay").on_press(close));
    motion::popover(above(card(scene, 20.0), &place), 1.0, 1.0)
        .key("delay-panel")
        .role("dialog")
        .label("Delay details")
        .pt(14.0)
        .px(14.0)
        .pb(12.0)
        .gap(10.0)
        .child(scroller("delay-rows").gap(3.0).children(rows.iter().map(|row| line(scene, row.label, &row.value, true))))
        .child(actions)
}

/// The window's keys and what control does, in the middle of the window. Escape or Close puts it away.
fn keys(scene: &Scene) -> El {
    let win = scene.win;
    let width = KEYS_CARD.min(win.width - 24.0);
    let sections = keyboard_help(MAC, scene.ui.has(Feature::Pinch));
    let sections = sections.iter().map(|section| {
        col()
            .w_full()
            .gap(4.0)
            .child(text(section.title).font(scene.look.weight(13.0, 600.0).lh(18.0)).color(scene.skin.ink).role("heading"))
            .child(col().w_full().gap(3.0).children(section.rows.iter().map(|row| line(scene, &row.keys, row.does, false))))
    });
    let close = small(scene, "Close", 26.0)
        .key(CLOSE_KEYS)
        .on_mount(|_: &mut Ui, tx: &mut Tx| tx.focus(CLOSE_KEYS, false))
        .on_press(|ui: &mut Ui, _: &mut Tx| ui.page_mut::<Mirror>().panels.keys = false);
    motion::popover(card(scene, 20.0), 0.5, 0.0)
        .key("keys-panel")
        .absolute(((win.width - width) / 2.0).round() as f32, KEYS_TOP as f32)
        .w(width as f32)
        .max_h((win.height - KEYS_TOP * 2.0).max(120.0) as f32)
        .role("dialog")
        .label("Keyboard and mouse")
        .pt(14.0)
        .px(14.0)
        .pb(12.0)
        .gap(12.0)
        .child(scroller("keys-rows").gap(10.0).children(sections))
        .child(row().justify_end().child(close))
}

// ---- more for the phone

/// The home screen's Search, Tasks and Settings, Do not disturb, the profile, and the media volume. Only what the phone
/// offers this computer shows. Escape or a press elsewhere closes it.
fn more_panel(scene: &Scene, menu: &MoreMenu, place: &MorePlacement) -> El {
    let volume = scene.page.panels.volume.as_ref().filter(|_| menu.volume);
    let pages =
        (!menu.screens.is_empty()).then(|| row().w_full().gap(4.0).children(menu.screens.iter().map(|&screen| page_tile(scene, screen))));
    let rows = scroller("more-rows")
        .gap(4.0)
        .maybe(pages)
        .maybe(menu.dnd.as_ref().map(|dnd| dnd_row(scene, dnd)))
        .maybe(menu.profile.as_ref().map(|profile| profile_row(scene, profile)))
        .maybe(volume.map(|volume| volume_row(scene, volume)));
    let panel = above(card(scene, 22.0), place).on_hover_change(|ui: &mut Ui, on, tx: &mut Tx| {
        ui.page_mut::<Mirror>().panels.on_more = on;
        hands::over_buttons(ui, on, tx);
    });
    motion::popover(panel, 1.0, 1.0).key("more-panel").role("dialog").label("More for the phone").padding(8.0).child(rows)
}

fn page_tile(scene: &Scene, screen: LauncherScreen) -> El {
    let skin = scene.skin;
    let icon = match screen {
        LauncherScreen::Search => &icons::SEARCH_01,
        LauncherScreen::Tasks => &icons::TASK_01,
        LauncherScreen::Settings => &icons::SETTINGS_02,
        LauncherScreen::Notifications => &icons::NOTIFICATION_03,
        LauncherScreen::Apps => &icons::DASHBOARD_SQUARE_01,
    };
    let label = screen_label(screen);
    motion::pressable(col().grow(1.0).min_w(0.0).shrink().items_center().gap(6.0).pt(12.0).px(4.0).pb(10.0).radius(14.0))
        .key(label)
        .role("button")
        .label(label)
        .help(screen_tip(screen))
        .help_side(Side::Top)
        .help_delay(0.4)
        .fill(skin.ink_at(0.06))
        .hover_fill(skin.ink_at(0.12))
        .on_focus_change(hands::button_focused)
        .child(scene.look.icon(icon, 20.0).color(skin.ink).icon_stroke_scale(1.2))
        .child(text(label).font(scene.look.style(12.5).lh(16.0)).color(skin.ink).truncate())
        .on_press(move |ui: &mut Ui, tx: &mut Tx| acts::open_target(ui, tx, screen))
}

fn more_row(scene: &Scene, icon: &'static Icon) -> El {
    let icon = scene.look.icon(icon, 16.0).color(scene.skin.quiet).icon_stroke_scale(1.2);
    row()
        .w_full()
        .min_h(36.0)
        .items_center()
        .gap(8.0)
        .pt(2.0)
        .pr(4.0)
        .pb(2.0)
        .pl(8.0)
        .child(el().size(18.0, 22.0).center().a11y_hidden().child(icon))
}

fn dnd_row(scene: &Scene, dnd: &LauncherDnd) -> El {
    let (look, skin) = (scene.look, scene.skin);
    let words = col()
        .grow(1.0)
        .min_w(0.0)
        .shrink()
        .child(text("Do not disturb").font(look.style(13.0).lh(18.0)).color(skin.ink).wrap())
        .maybe((!dnd.allowed).then(|| text(DND_REASON).font(look.style(11.5).lh(15.0)).color(skin.quiet).wrap()));
    let answer = if dnd.allowed {
        look.switch(dnd.on, "Do not disturb").key("dnd").on_focus_change(hands::button_focused)
    } else {
        small(scene, "Allow", 26.0).key("dnd").help("Open Do not disturb access on the phone").help_side(Side::Top).help_delay(0.4)
    };
    more_row(scene, &icons::MOON_02).child(words).child(answer.on_press(acts::toggle_dnd))
}

fn profile_row(scene: &Scene, state: &ProfileState) -> El {
    let skin = scene.skin;
    let chips = state.profiles.iter().map(|profile| {
        let (on, id) = (profile.id == state.id, profile.id.clone());
        let (fill, over, ink) =
            if on { (skin.ink, skin.ink, skin.chip.alpha(1.0)) } else { (skin.ink_at(0.07), skin.ink_at(0.13), skin.ink) };
        motion::pressable(el().h(26.0).px(12.0).radius(13.0).center().max_w(150.0))
            .key(format!("profile-{id}"))
            .role("button")
            .label(&profile.name)
            .checked(on)
            .fill(fill)
            .hover_fill(over)
            .on_focus_change(hands::button_focused)
            .child(text(&profile.name).font(scene.look.weight(12.0, 550.0)).color(ink).truncate())
            .on_press(move |ui: &mut Ui, tx: &mut Tx| acts::switch_profile(ui, tx, &id))
    });
    more_row(scene, &icons::USER_SWITCH)
        .role("group")
        .label("Profile")
        .child(row().grow(1.0).min_w(0.0).shrink().flex_wrap().gap(4.0).children(chips))
}

/// The media volume: a step down, the level (a click or the arrow keys set it), a step up.
fn volume_row(scene: &Scene, volume: &VolumeLevel) -> El {
    let skin = scene.skin;
    let step = |key: &'static str, label: &'static str, icon, by: i32, on: bool| {
        let button = motion::pressable(el().size(26.0, 26.0).radius(13.0).center())
            .key(key)
            .role("button")
            .label(label)
            .help(label)
            .help_side(Side::Top)
            .help_delay(0.4)
            .on_focus_change(hands::button_focused)
            .child(scene.look.icon(icon, 14.0).color(skin.ink).icon_stroke_scale(2.0 / 1.5));
        if on {
            button.hover_fill(skin.ink_at(0.1)).on_press(move |ui: &mut Ui, tx: &mut Tx| {
                acts::step_volume(ui, by);
                tx.live_only();
            })
        } else {
            button.disabled(true).dim(0.35)
        }
    };
    let VolumeLevel { level, min, max, .. } = *volume;
    let filled = el().h(8.0).w_frac(volume_share(volume) as f32).fill(skin.ink_at(0.78)).frame_motion(Curve::tween(0.16, Easing::EASE_OUT));
    let slider = el()
        .key("volume")
        .grow(1.0)
        .h(22.0)
        .items_center()
        .role("slider")
        .label("Media volume")
        .range_value(level, min, max)
        .focusable(true)
        .on_focus_change(hands::button_focused)
        .child(el().w_full().h(8.0).radius(4.0).clip_rounded(4.0).fill(skin.ink_at(0.12)).child(filled))
        .on_drag(move |ui: &mut Ui, drag: &mut Drag, tx: &mut Tx| {
            if drag.phase == Phase::Up && !drag.cancelled() && drag.w > 0.0 {
                let share = f64::from(drag.x / drag.w).clamp(0.0, 1.0);
                acts::set_volume(ui, (min + share * (max - min)).round());
            }
            tx.live_only();
        })
        .on_key(|ui: &mut Ui, event: &KeyEvent, tx: &mut Tx| {
            let by = match event.key {
                Key::Right | Key::Up => 1,
                Key::Left | Key::Down => -1,
                _ => return false,
            };
            acts::step_volume(ui, by);
            tx.live_only();
            true
        });
    more_row(scene, &icons::VOLUME_HIGH)
        .gap(4.0)
        .child(step("media-down", "Volume down", &icons::MINUS_SIGN, -1, level > min))
        .child(slider)
        .child(step("media-up", "Volume up", &icons::PLUS_SIGN, 1, level < max))
}
