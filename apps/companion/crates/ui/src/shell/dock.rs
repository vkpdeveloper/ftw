//! The phone's dock, laid flat: one bar of glass over the page. Left: the Search or ask pill (its right-click menu
//! opens Assistant) and the phone screen button. Middle: the pages on Cmd 1 to 9 as icons, named by their tooltips,
//! with a bubble that glides to the one showing. Right: Settings, which the bubble reaches too.

use calm_logic::buildshares::hidden_views;
use calm_logic::dock::{DockItem, MENU_PAGES, SETTINGS_ITEM, dock_items, dock_tip, off_label};
use calm_logic::notifseen::has_new_notifs;
use calm_logic_host::accelerator::shortcut_text;
use calm_types::bridge::ShortcutId;
use calm_types::protocol::Feature;
use calm_types::{Action, View, WindowKind};
use rune::{Color, Cx, El, Icon, Side, Tx, el, row};

use crate::icons::{
    AI_BRAIN_01, CALL_02, CLOCK_01, DASHBOARD_SQUARE_01, FOLDER_01, IMAGE_01, INBOX, MESSAGE_01, PLANT_01, SETTINGS_02, SMART_PHONE_01,
    TASK_DONE_01,
};
use crate::kit::Parts;
use crate::kit::menu::MenuItem;
use crate::{Look, Ui, motion};

/// Below this the words of the Ask pill go, and only its icon stays.
const NARROW: f32 = 920.0;
/// The bar, and what lies in it.
const HEIGHT: f32 = 58.0;
const INSIDE: f32 = 46.0;
const RECORDING: u32 = 0xff5a50;

fn icon_of(view: View) -> &'static Icon {
    match view {
        View::Home => &PLANT_01,
        View::Notifications => &INBOX,
        View::Messages => &MESSAGE_01,
        View::Calls => &CALL_02,
        View::Photos => &IMAGE_01,
        View::Files => &FOLDER_01,
        View::Apps => &DASHBOARD_SQUARE_01,
        View::Lists => &TASK_DONE_01,
        View::Time => &CLOCK_01,
        View::Chats => &AI_BRAIN_01,
        View::Settings => &SETTINGS_02,
    }
}

pub(super) fn view(ui: &Ui, look: Look, cx: &Cx<Ui>) -> El {
    let paired = !ui.snap.phones.is_empty();
    // Pages this phone's build can't fill at all (Messages and Files on the Play build) leave the dock.
    let items = dock_items(&hidden_views(ui.unshared()), paired);
    let pages = row()
        .key("dock-pages")
        .role("navigation")
        .label("Pages")
        .gap(2.0)
        .center_y()
        .children(items.iter().map(|item| page_button(ui, look, item)))
        .child(line(look))
        .child(page_button(ui, look, &SETTINGS_ITEM));
    let bar = look
        .dock_surface(row())
        .key("dock-bar")
        .h(HEIGHT)
        .px((HEIGHT - INSIDE) / 2.0)
        .radius(HEIGHT / 2.0)
        .gap(4.0)
        .center_y()
        .child(ask_pill(ui, look, paired, cx.window_width() <= NARROW))
        .maybe(screen_button(ui, look))
        .child(line(look))
        .child(pages);
    let under = row().key("dock").pin(Some(0.0), None, Some(0.0), Some(0.0)).paint_order(30).justify_center().px(16.0).pb(14.0).pt(44.0);
    let under = match look.glass {
        Some(_) => under.maybe(look.scroll_edge()),
        None => under.linear_gradient(0.0, [(0.0, look.bg), (0.45, look.bg), (1.0, look.bg.alpha(0.0))]),
    };
    under.child(bar)
}

fn line(look: Look) -> El {
    el().w(1.0).h(22.0).mx(4.0).fill(look.ink_at(0.1)).a11y_hidden()
}

fn ask_pill(ui: &Ui, look: Look, paired: bool, narrow: bool) -> El {
    let keys = ui.snap.shortcuts.get(&ShortcutId::Ask).map(|ask| ask.key.accelerator.as_str()).filter(|keys| !keys.is_empty());
    // Without its words it is one more icon, and only the page that shows is lit.
    let pill = if narrow { row().hover_fill(look.surface) } else { look.control(row()) };
    let pill = pill.key("ask").role("button").label("Search or ask").h(INSIDE).radius(INSIDE / 2.0).gap(10.0).center_y();
    let pill = pill.child(look.icon(&AI_BRAIN_01, 20.0).color(look.ink_at(0.6)));
    let pill = if narrow {
        pill.w(INSIDE).justify_center().help("Search or ask").help_side(Side::Top)
    } else {
        pill.pl(17.0).pr(13.0).child(look.text(14.0, "Search or ask").color(look.muted)).when(true, |pill| match keys {
            Some(keys) => pill
                .shortcut_hint(shortcut_text(keys, ui.snap.os))
                .child(el().pl(8.0).a11y_hidden().child(look.quiet_keys(keys, ui.snap.os))),
            None => pill,
        })
    };
    if !paired {
        return pill.disabled(true).dim(0.5);
    }
    motion::pressable(pill).on_press(|ui: &mut Ui| ui.act(WindowKind::Main, Action::OpenBar)).on_secondary_press(|ui: &mut Ui, at, tx| {
        ui.open_menu(WindowKind::Main, tx, at, |ui| {
            let keys = MENU_PAGES.iter().find(|page| page.view == View::Chats).map_or("", |page| page.accelerator);
            vec![
                MenuItem::new("Open Assistant")
                    .icon(&AI_BRAIN_01)
                    .note(shortcut_text(keys, ui.snap.os))
                    .on_press(|ui, _| ui.go(View::Chats, false)),
            ]
        });
    })
}

/// Opens the phone's screen, or brings it to the front. Shown while the phone can share its screen or the window
/// is open; a red dot while it records.
fn screen_button(ui: &Ui, look: Look) -> Option<El> {
    let mirror = &ui.snap.mirror;
    if !ui.has(Feature::Screen) && !mirror.open {
        return None;
    }
    let label = if mirror.open { "Bring phone screen to front" } else { "Show phone screen" };
    let recording = mirror.recording_since.is_some();
    let chord = ui
        .snap
        .shortcuts
        .get(&ShortcutId::ShowScreen)
        .filter(|state| state.key.on)
        .map(|state| shortcut_text(&state.key.accelerator, ui.snap.os));
    let button =
        el().hover_fill(look.surface).key("screen").role("button").size(INSIDE, INSIDE).radius(INSIDE / 2.0).center().hover_group();
    let ink = if mirror.open { look.ink } else { look.ink_at(0.6) };
    Some(
        motion::pressable(button)
            .label(if recording { format!("{label}, recording") } else { label.to_owned() })
            .help(chord.map_or_else(|| label.to_owned(), |keys| format!("{label} {keys}")))
            .help_side(Side::Top)
            .child(look.icon(&SMART_PHONE_01, 20.0).color(ink).group_color(look.ink).group_scale(motion::LIFT_ICON))
            .maybe(recording.then(|| el().pin(None, Some(12.0), Some(12.0), None).size(8.0, 8.0).radius(4.0).fill(Color::srgb(RECORDING))))
            .on_press(|ui: &mut Ui| ui.act(WindowKind::Main, Action::OpenMirror)),
    )
}

/// One page: a plain button marked as the current page while it shows. It is as tall as the dock, so every tooltip
/// sits at one height; what shows is the 44 circle inside.
fn page_button(ui: &Ui, look: Look, item: &DockItem) -> El {
    let (view, off) = (item.page.view, item.off);
    let on = ui.view == view;
    let bubble = on.then(|| {
        look.thumb(el().pin(Some(0.0), Some(0.0), Some(0.0), Some(0.0)).radius(22.0))
            .key("bubble")
            .matched("dock-bubble")
            .matched_in_place()
            .matched_motion(motion::quick())
    });
    let glyph = look
        .icon(icon_of(view), 21.0)
        .dim(if on {
            1.0
        } else if off {
            0.25
        } else {
            0.6
        })
        .opacity_motion(motion::fade_in())
        .scale(if on { 1.0 } else { 0.94 })
        .scale_motion(motion::quick())
        .group_scale(if off { 1.0 } else { motion::LIFT_ICON })
        .group_press_scale(motion::PRESS_ICON);
    el().key(format!("page-{view}"))
        .role("button")
        .label(if off { off_label(item.page.label) } else { item.page.label.to_owned() })
        .help(dock_tip(item, |keys| shortcut_text(keys, ui.snap.os)))
        .help_side(Side::Top)
        .size(44.0, HEIGHT)
        .hover_motion(motion::quick(), motion::quick())
        .center()
        .hover_group()
        .no_focus_ring()
        .when(on, |button| button.current(rune::Current::Page))
        .child(
            el().key("circle")
                .size(44.0, 44.0)
                .radius(22.0)
                .center()
                .focus_ring(2.0, 2.0, look.ink_at(0.55))
                .maybe(bubble)
                .child(glyph)
                .maybe(has_dot(ui, view).then(|| {
                    motion::fade(el().key("dot")).pin(None, Some(8.0), Some(8.0), None).size(6.0, 6.0).radius(3.0).fill(look.ink)
                })),
        )
        // Dimmed until a phone is paired; a click opens pairing, on Home.
        .on_press(move |ui: &mut Ui, _: &mut Tx| ui.go(if off { View::Home } else { view }, false))
}

/// Notifications: some came since the page was last open. Messages: a text not read yet.
fn has_dot(ui: &Ui, view: View) -> bool {
    match view {
        View::Notifications => {
            let notifs = ui.phone().into_iter().flat_map(|phone| &phone.notifications).map(|notif| &**notif);
            ui.view != view && has_new_notifs(notifs, ui.notifs_seen_at())
        }
        // Same request, cache and read marks as the Messages page, so the dot and the list agree.
        View::Messages => ui.has(Feature::Sms) && ui.threads().ready().is_some_and(|data| data.threads.iter().any(|thread| thread.unread)),
        _ => false,
    }
}
