//! Home while the phone is away: how it is looked for and what still works. And the line that welcomes it back.

use calm_logic::home::{TEXT_APPS, WIFI, arrived_since, away_keeps_line, welcome_line};
use calm_types::bridge::PathKind;
use calm_ui::Ui;
use calm_ui::icons::*;
use calm_ui::kit::Parts;
use rune::{El, Icon, col, row};

use super::{Home, Room};
use crate::parts::ruled;

fn route_info(path: PathKind) -> (String, &'static str, &'static Icon) {
    match path {
        PathKind::Lan => (format!("Same {WIFI}"), "Looks for it on this network", &WIFI_01),
        PathKind::Tailscale => ("Tailscale".into(), "Reaches it from anywhere when both are signed in", &GLOBAL),
        PathKind::Usb => ("USB cable".into(), "Fastest, needs USB debugging on", &USB),
        PathKind::Relay => ("Relay".into(), "Reaches it from anywhere when both are signed in with Google", &CLOUD_SERVER),
    }
}

/// Each route CalmOS tries and what it found the last time.
pub(super) fn routes(ui: &Ui, room: Room) -> Option<El> {
    let look = room.look;
    let rows = ui.snap.routes.iter().map(|route| {
        let (title, about, glyph) = route_info(route.path);
        room.row()
            .key(format!("route-{title}"))
            .child(look.icon(glyph, 18.0).color(look.ink_at(0.7)))
            .child(col().grow(1.0).min_w(0.0).child(look.text(14.5, title)).child(room.sub(about).w_full()))
            .child(look.text(13.0, route.result.clone()).color(look.muted).shrink_by(0.0))
    });
    let hint = ui.snap.route_hint.as_ref().filter(|hint| !hint.is_empty()).map(|hint| {
        let title = look.text(13.0, "Things to check").font(look.weight(13.0, 600.0)).color(look.muted);
        room.row().child(col().w_full().gap(2.0).child(title).child(look.words(14.0, hint.clone())))
    });
    let mut rows = rows.chain(hint).peekable();
    rows.peek()?;
    let card = room.card(col().clip_rounded(22.0)).children(ruled(look, rows));
    Some(room.section("routes", "How CalmOS is looking for it", card))
}

/// What still works here, and replies that wait for the phone.
pub(super) fn still_here(ui: &Ui, room: Room) -> El {
    let look = room.look;
    let phone = ui.phone();
    let name = phone.map(|phone| phone.name.as_str()).filter(|name| !name.is_empty()).unwrap_or("the phone");
    let features = phone.map(|phone| phone.features.as_slice()).unwrap_or_default();
    let quiet = |words: String| look.words(13.0, words).color(look.muted);
    let held = match ui.snap.held.len() {
        0 => None,
        1 => Some("1 reply waits to send when it's back.".to_owned()),
        many => Some(format!("{many} replies wait to send when it's back.")),
    };
    let card = room
        .card(col())
        .px(20.0)
        .py(18.0)
        .gap(6.0)
        .child(look.words(15.0, away_keeps_line(features, ui.unshared())))
        .child(quiet("Screen time and Settings work without the phone.".to_owned()))
        .maybe(held.map(quiet));
    room.section("still-here", format!("While {name} is away"), card)
}

/// Over the dimmed cards.
pub(super) fn caption(ui: &Ui, room: Room) -> El {
    let name = ui.phone().map_or("the phone", |phone| phone.name.as_str());
    let words = room.look.words(13.0, format!("These come back when {name} reconnects")).color(room.look.muted);
    row().key("away-caption").w_full().px(6.0).mb(-8.0).child(words)
}

/// After a long away, the first Home view says what came in meanwhile, until Home is left.
pub(super) fn welcome(ui: &Ui, room: Room) -> Option<El> {
    let phone = ui.phone()?;
    let shown = ui.page::<Home>().here.welcome.filter(|shown| Some(*shown) == phone.back_from)?;
    let count = arrived_since(phone.notifications.iter().map(|notif| &**notif), shown, TEXT_APPS);
    Some(room.line("welcome", welcome_line(count, &phone.name)?))
}
