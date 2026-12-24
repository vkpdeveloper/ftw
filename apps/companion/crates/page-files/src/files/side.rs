//! The bar over the list, and the places beside it: a side list, or pills in a narrow window.

use calm_logic::filenav::{Crumb, Place, crumbs_of, root_of, where_label};
use calm_logic::filepins::{pin_labels, toggle_pin};
use calm_logic::format::bytes_label;
use calm_types::WindowKind;
use calm_types::protocol::StorageRoot;
use calm_ui::icons::*;
use calm_ui::kit::menu::MenuItem;
use calm_ui::kit::{Choice, Parts};
use calm_ui::{Look, Ui, motion};
use rune::{Current, El, Icon, PointerPress, ScrollFade, ScrollSpec, Tx, col, el, row};

use super::drag::{self, TRASH_DROP};
use super::list::Listed;
use super::panel::{count_words, side_title};
use super::parts::{aim, digits};
use super::{
    Files, MARGIN, SIDE, SIDE_GAP, VIEW_KEY, back, change_pins, clear_query, forward, go, go_folder, home, manager, nav, pins, place,
    search, searches, work,
};

/// What the dock covers of the side list's end.
const UNDER_DOCK: f32 = 96.0;

pub fn toolbar(ui: &Ui, look: Look, roots: &[StorageRoot], list: &Listed, window: f32) -> El {
    let (nav, at) = (nav(ui), place(ui));
    let usage = matches!(at, Place::Usage(_));
    let path = match &at {
        Place::Folder(path) | Place::Usage(path) => {
            let mut crumbs = crumbs_of(roots, path);
            if usage && roots.len() == 1 {
                crumbs[0].name = "Storage".into();
            }
            crumb_row(ui, look, crumbs, usage)
        }
        _ => row().h(26.0).child(look.text(15.0, side_title(&at)).font(look.weight(15.0, 600.0)).px(8.0)),
    };
    let count = digits(look.text(12.0, count_words(ui, roots, list)).font(look.style(12.0).lh(16.0))).color(look.muted).px(8.0);
    let path = col()
        .key("where")
        .grow(1.0)
        .min_w(0.0)
        .child(path.key("path").role("navigation").label("Folder path").w_full().min_w(0.0).center_y())
        .child(count.w_full());
    let arrows = row()
        .key("arrows")
        .gap(4.0)
        .center_y()
        .child(nav_button(look, &ARROW_LEFT_01, "Back", nav.can_go_back(), back))
        .child(nav_button(look, &ARROW_RIGHT_01, "Forward", nav.can_go_forward(), forward));
    row()
        .key("files-bar")
        .w_full()
        .h(48.0)
        .gap(12.0)
        .center_y()
        .child(arrows)
        .child(path)
        .maybe((!usage).then(|| tools(ui, look, &at, window)))
}

fn nav_button(look: Look, glyph: &'static Icon, label: &'static str, on: bool, run: fn(&mut Ui, &mut Tx)) -> El {
    let button = el().key(label).size(36.0, 36.0).radius(18.0).center().role("button").label(label).help(label);
    if on {
        let button = motion::pressable(button).hover_fill(look.ink_at(0.08)).child(look.icon(glyph, 20.0));
        button.on_press(move |ui: &mut Ui, tx: &mut Tx| run(ui, tx))
    } else {
        button.disabled(true).child(look.icon(glyph, 20.0).color(look.ink_at(0.25)))
    }
}

/// The way down to this folder. A deep one keeps its first and its last two, with the rest behind the dots.
fn crumb_row(ui: &Ui, look: Look, crumbs: Vec<Crumb>, usage: bool) -> El {
    let names = |crumbs: &[Crumb]| crumbs.iter().map(|crumb| crumb.name.as_str()).collect::<Vec<_>>().join(" / ");
    let whole: Vec<(Crumb, String)> = if crumbs.len() > 4 {
        let (rest, last) = crumbs.split_at(crumbs.len() - 2);
        let dots = Crumb { name: "…".into(), path: rest[rest.len() - 1].path.clone() };
        let tip = names(&rest[1..]);
        let named = |crumb: &Crumb| (crumb.clone(), crumb.name.clone());
        std::iter::once(named(&crumbs[0])).chain([(dots, tip)]).chain(last.iter().map(named)).collect()
    } else {
        crumbs.into_iter().map(|crumb| (crumb.clone(), crumb.name)).collect()
    };
    let count = whole.len();
    row().children(whole.into_iter().enumerate().map(|(at, (crumb, tip))| {
        let last = at + 1 == count;
        let aimed = !last && drag::aimed(ui) == Some(&crumb.path);
        let ink = if last { look.ink } else { look.ink_at(0.55) };
        let path = crumb.path.clone();
        // They give way together, and each keeps its first letters: four of these fit in the narrowest window.
        let least = (crumb.name.chars().count() as f32 * 7.0 + 34.0).min(60.0);
        let button = el()
            .key(format!("crumb-{at}"))
            .min_w(0.0)
            .shrink()
            .h(26.0)
            .px(8.0)
            .radius(13.0)
            .center_y()
            .role("button")
            .label(crumb.name.clone())
            .help(tip)
            .maybe(aimed.then(|| aim(look, 13.0)))
            .when(!aimed, |el| el.hover_fill(look.ink_at(0.07)))
            .child(look.text(15.0, crumb.name).font(look.weight(15.0, if last { 600.0 } else { 400.0 })).color(ink).min_w(0.0).shrink())
            .on_press(move |ui: &mut Ui, tx: &mut Tx| {
                go(ui, tx, if usage { Place::Usage(path.clone()) } else { Place::Folder(path.clone()) })
            });
        let button = if usage || last { button } else { drag::target(button, &crumb.path) };
        row()
            .key(format!("{at}:{}", crumb.path))
            .center_y()
            .shrink()
            .min_w(least)
            .maybe((at > 0).then(|| look.icon(&ARROW_RIGHT_01, 14.0).color(look.ink_at(0.3))))
            .child(button)
    }))
}

fn tools(ui: &Ui, look: Look, at: &Place, window: f32) -> El {
    let page = ui.page::<Files>();
    let hint = if searches(ui) { "Search the phone" } else { "Filter this list" };
    let mut field = look
        .pill_field("find", hint, &page.query, |ui| &mut ui.page_mut::<Files>().query)
        .icon(&SEARCH_01)
        .small(true)
        .find()
        .on_change(search);
    if !page.query.text.is_empty() {
        let clear = el()
            .key("clear")
            .size(32.0, 32.0)
            .radius(16.0)
            .center()
            .hover_fill(look.ink_at(0.08))
            .role("button")
            .label("Clear")
            .child(look.icon(&CANCEL_01, 14.0).color(look.ink_at(0.6)).icon_stroke_scale(1.33))
            .on_press(|ui: &mut Ui, _: &mut Tx| clear_query(ui));
        field = field.trailing(clear);
    }
    row()
        .key("tools")
        .gap(8.0)
        .center_y()
        .child(view_switch(ui, look))
        .maybe(
            matches!(at, Place::Folder(_))
                .then(|| look.round_button(&FOLDER_ADD, "New folder", 40.0).key("new-folder").on_press(work::new_folder)),
        )
        .child(el().key("find-place").w(if window > 1000.0 { 240.0 } else { 176.0 }).child(field.el()))
}

fn view_switch(ui: &Ui, look: Look) -> El {
    let grid = ui.prefs.get(VIEW_KEY) == Some("grid");
    let options = [Choice::new(false, "List").icon(&LIST_VIEW), Choice::new(true, "Grid").icon(&GRID_VIEW)];
    look.segmented_icons("files-view", "View", grid, options, |ui, _, grid| {
        ui.page_mut::<Files>().turn = 0.0;
        ui.prefs.set(VIEW_KEY, Some(if grid { "grid" } else { "list" }.into()));
    })
}

/// Narrow windows hide the side list; its places stay reachable as pills.
pub fn pills(ui: &Ui, look: Look, roots: &[StorageRoot]) -> El {
    let at = place(ui);
    let mut all: Vec<(Place, String)> = vec![];
    let manager = manager(ui);
    if manager {
        all.push((Place::Recent, "Recents".into()));
    }
    all.extend(roots.iter().map(|root| (Place::Folder(root.path.clone()), root.name.clone())));
    all.extend(pin_labels(&pins(ui)).into_iter().map(|pin| {
        let label = if let Some(inside) = pin.inside { format!("{inside} / {}", pin.name) } else { pin.name };
        (Place::Folder(pin.path), label)
    }));
    if manager {
        all.push((Place::Trash, "Trash".into()));
        all.extend(roots.first().map(|root| (Place::Usage(root.path.clone()), "Storage".into())));
    }
    let line = row()
        .key("places")
        .w_full()
        .h(36.0)
        .gap(8.0)
        .pr(24.0)
        .scroll_x()
        .scroll_x_wheel(true)
        .scroll_fade(ScrollFade::strength(24.0))
        .scroll_margin(24.0);
    line.role("group").label("Places").children(all.into_iter().map(|(to, label)| {
        look.pill_on(label, to == at).key(format!("pill-{to:?}")).on_press(move |ui: &mut Ui, tx: &mut Tx| go(ui, tx, to.clone()))
    }))
}

struct Side<'a> {
    icon: &'static Icon,
    label: &'a str,
    /// The folder it is in, to tell two of one name apart.
    inside: Option<String>,
    title: Option<String>,
    to: Place,
    drop: Option<&'a str>,
}

/// Half a line's height, so its ends are round.
const ITEM: f32 = 18.0;
const PADDING: f32 = 6.0;

/// Glides to the place that is open.
fn chosen(look: Look) -> El {
    look.thumb(el().key("chosen").pin(Some(0.0), Some(0.0), Some(0.0), Some(0.0)).radius(ITEM))
        .matched("files-place")
        .matched_in_place()
        .matched_motion(motion::quick())
}

fn item(ui: &Ui, look: Look, side: Side) -> El {
    let active = place(ui) == side.to;
    let aimed = side.drop.is_some() && drag::aimed(ui) == side.drop;
    let ink = if active { look.ink } else { look.ink_at(0.65) };
    let name = look.text(13.5, side.label.to_owned()).font(look.weight(13.5, if active { 600.0 } else { 400.0 }));
    let to = side.to.clone();
    let line = row()
        .key(format!("side-{:?}", side.to))
        .w_full()
        .h(36.0)
        .px(12.0)
        .gap(12.0)
        .radius(ITEM)
        .center_y()
        .hover_group()
        .role("button")
        .when(active, |el| el.current(Current::Page).child(chosen(look)))
        .when(!active && !aimed, |el| el.hover_fill(look.ink_at(0.05)))
        .when(side.title.is_some(), |el| el.help(side.title.unwrap_or_default()))
        .maybe(aimed.then(|| aim(look, ITEM)))
        .child(look.icon(side.icon, 18.0).key("icon").a11y_hidden().color(ink).group_color(look.ink))
        .child(name.key("name").color(ink).group_color(look.ink).min_w(0.0).shrink())
        .maybe(side.inside.map(|inside| look.text(12.0, inside).key("inside").color(look.muted).min_w(0.0).shrink()))
        .on_press(move |ui: &mut Ui, tx: &mut Tx| go(ui, tx, to.clone()));
    match side.drop {
        Some(path) => drag::target(line, path),
        None => line,
    }
}

pub fn places(ui: &Ui, look: Look, roots: &[StorageRoot]) -> El {
    let (manager, top) = (manager(ui), home(roots));
    let plain = |icon, label, to, drop| item(ui, look, Side { icon, label, inside: None, title: None, to, drop });
    let mut all: Vec<El> = vec![];
    if manager {
        all.push(plain(&CLOCK_01, "Recents", Place::Recent, None));
    }
    for root in roots {
        let glyph = if root.path == top { &SMART_PHONE_01 } else { &SD_CARD };
        all.push(plain(glyph, &root.name, Place::Folder(root.path.clone()), Some(&root.path)));
        if root.path != top {
            continue;
        }
        for pin in pin_labels(&pins(ui)) {
            let path = pin.path.clone();
            let side = Side {
                icon: &FOLDER_01,
                label: &pin.name,
                inside: pin.inside,
                title: Some(where_label(roots, &format!("{}/", pin.path))),
                to: Place::Folder(pin.path.clone()),
                drop: Some(&pin.path),
            };
            all.push(item(ui, look, side).on_secondary_press(move |ui: &mut Ui, at, tx: &mut Tx| pin_menu(ui, tx, at, path.clone())));
        }
    }
    if manager {
        all.push(plain(&DELETE_02, "Trash", Place::Trash, Some(TRASH_DROP)));
    }
    all.push(el().w_full().px(12.0).py(8.0).child(el().w_full().h(1.0).fill(look.ink_at(0.08))));
    all.extend(roots.iter().map(|root| meter(ui, look, roots, root)));
    let places = all.into_iter().enumerate().map(|(i, place)| motion::row(place, i));
    let list = look.card(col().w_full().gap(2.0).radius(ITEM + PADDING).padding(PADDING)).children(places);
    // As wide as the room on both sides of it, or the card's shadow would be cut.
    col()
        .key("side")
        .w(SIDE + MARGIN + SIDE_GAP / 2.0)
        .ml(-MARGIN)
        .pl(MARGIN)
        .pr(SIDE_GAP / 2.0)
        .pb(UNDER_DOCK)
        .grow(1.0)
        .min_h(0.0)
        .scroll(ScrollSpec::default())
        .role("complementary")
        .child(list)
}

fn pin_menu(ui: &mut Ui, tx: &mut Tx, at: PointerPress, path: String) {
    ui.open_menu(WindowKind::Main, tx, at, move |_| {
        let (open, unpin) = (path.clone(), path.clone());
        vec![
            MenuItem::new("Open").on_press(move |ui, tx| go_folder(ui, tx, &open)),
            MenuItem::new("Remove from sidebar").on_press(move |ui, _| change_pins(ui, |pins| toggle_pin(pins, &unpin))),
        ]
    });
}

/// How full a storage is; on a phone that can say, a click shows what takes the space.
fn meter(ui: &Ui, look: Look, roots: &[StorageRoot], root: &StorageRoot) -> El {
    let used = if root.total == 0 { 0.0 } else { 1.0 - root.free as f32 / root.total as f32 };
    let active = matches!(place(ui), Place::Usage(path) if root_of(roots, &path) == Some(root));
    let name = if roots.len() > 1 { root.name.clone() } else { "Storage".into() };
    let (ink, weight) = if active { (look.ink, 600.0) } else { (look.ink_at(0.65), 400.0) };
    let line = el().w_full().h(4.0).radius(2.0).clip_rounded(2.0).fill(look.ink_at(0.12));
    let meter = col()
        .key(format!("meter-{}", root.path))
        .w_full()
        .px(12.0)
        .py(10.0)
        .radius(ITEM)
        .when(active, |el| el.current(Current::Page).child(chosen(look)))
        .child(
            row()
                .key("name")
                .w_full()
                .gap(12.0)
                .center_y()
                .child(look.icon(&CHART_RING, 18.0).color(ink))
                .child(look.text(13.5, name).font(look.weight(13.5, weight)).color(ink).grow(1.0).min_w(0.0)),
        )
        .child(el().key("line").w_full().pt(10.0).child(line.child(el().h_full().radius(2.0).w_frac(used).fill(look.ink_at(0.7)))))
        .child(
            look.text(11.5, format!("{} free of {}", bytes_label(root.free), bytes_label(root.total)))
                .key("free")
                .color(look.muted)
                .w_full()
                .pt(6.0),
        );
    if !manager(ui) {
        return meter;
    }
    let path = root.path.clone();
    meter
        .role("button")
        .when(!active, |el| el.hover_fill(look.ink_at(0.05)))
        .on_press(move |ui: &mut Ui, tx: &mut Tx| go(ui, tx, Place::Usage(path.clone())))
}
