//! The list itself, its headings above and the strip that floats over its end.

use std::rc::Rc;

use calm_logic::filenav::{Place, crumbs_of, folder_label, root_of};
use calm_logic::filepins::toggle_pin;
use calm_logic::format::bytes_label;
use calm_types::protocol::StorageRoot;
use calm_ui::icons::*;
use calm_ui::kit::{Parts, Skeleton};
use calm_ui::{Look, Ui, motion, now};
use rune::{Curve, Cx, Easing, El, GrowthSpec, ScrollFade, ScrollSpec, Transition, Tx, col, el, row};

use super::list::{Listed, Rows, SortKey, State, filter_of};
use super::parts::{Cells, ROW, TILE_WORDS, digits, foot_button, ring, section_label};
use super::storage::{self, UsageLoad};
use super::work::items_label;
use super::{
    Files, MARGIN, NARROW, SIDE, SIDE_GAP, VIEW_KEY, WIDEST, change_pins, clear_selection, drag, folder, go_folder, home, looking, manager,
    picked, pins, place, work,
};
use crate::viewer;

/// Room right of the rows, for the scrollbar.
pub const RIGHT: f32 = 12.0;
/// The strip above the dock, and the buttons in it.
pub const STRIP: f32 = 44.0;
const BUTTON: f32 = 34.0;
/// What the dock and the strip cover of the list's end.
const UNDER: f32 = 142.0;
const TILE: f32 = 124.0;
/// Beside a tile, and under it.
const TILE_GAPS: (f32, f32) = (16.0, 20.0);

type Run = Box<dyn Fn(&mut Ui, &mut Tx)>;

pub fn is_grid(ui: &Ui) -> bool {
    ui.prefs.get(VIEW_KEY) == Some("grid") && !matches!(place(ui), Place::Usage(_))
}

/// A folder's storage use that nothing has asked the phone for since it stopped holding.
pub fn uncounted(ui: &Ui, path: &str) -> bool {
    matches!(ui.page::<Files>().usage.load(ui, path), UsageLoad::Loading)
}

pub fn side_title(at: &Place) -> &'static str {
    match at {
        Place::Recent => "Recents",
        Place::Trash => "Trash",
        _ => "",
    }
}

pub fn view(ui: &Ui, cx: &mut Cx<Ui>, look: Look, roots: &[StorageRoot], list: &Listed) -> El {
    let window = cx.window_size().0;
    let beside = if window <= NARROW { 0.0 } else { SIDE + SIDE_GAP };
    let width = window.min(WIDEST) - 2.0 * MARGIN - beside;
    let usage = matches!(place(ui), Place::Usage(_));
    let grid = is_grid(ui);
    let wide = window > 620.0;
    // Right on the canvas: the files are what the page is for.
    col()
        .key("panel")
        .w_full()
        .grow(1.0)
        .min_h(0.0)
        .min_w(0.0)
        .maybe((!grid && !usage).then(|| headings(ui, look, wide)))
        .child(body(ui, cx, look, roots, list, grid, wide, width))
        // A drop would land in the folder that is open. Clear of the strip that says so.
        .maybe(drag::into_here(ui).then(|| {
            let whole = el().key("into-here").pin(Some(-6.0), Some(-6.0), Some(RIGHT - 6.0), Some(UNDER)).radius(20.0).a11y_hidden();
            motion::fade(ring(whole.fill(look.ink_at(0.03)), 2.0, look.ink_at(0.6)))
        }))
}

fn headings(ui: &Ui, look: Look, wide: bool) -> El {
    let at = place(ui);
    let sort = ui.page::<Files>().sorts.of(&at);
    let head = |label: &'static str, key: SortKey| {
        let on = sort.key == key;
        let ink = if on { look.ink_at(0.8) } else { look.muted };
        let button = row()
            .key(format!("sort-{label}"))
            .min_w(24.0)
            .h_full()
            .gap(4.0)
            .center_y()
            .hover_group()
            .role("button")
            .label(format!("Sort by {}", label.to_lowercase()))
            .child(look.text(12.0, label).color(ink).group_color(look.ink_at(0.8)))
            .maybe(on.then(|| look.icon(if sort.desc { &ARROW_DOWN_01 } else { &ARROW_UP_01 }, 13.0).color(ink)));
        button.on_press(move |ui: &mut Ui, _: &mut Tx| {
            let at = place(ui);
            ui.page_mut::<Files>().sorts.press(&at, key);
        })
    };
    let when = match at {
        Place::Recent => "Date added",
        Place::Trash => "Date deleted",
        _ => "Date modified",
    };
    let line = row()
        .w_full()
        .h(36.0)
        .px(12.0)
        .gap(16.0)
        .border_sides([0.0, 0.0, 1.0, 0.0], look.ink_at(0.07))
        .child(row().grow(1.0).min_w(0.0).h_full().child(head("Name", SortKey::Name)))
        .maybe(wide.then(|| row().w(132.0).h_full().child(head(when, SortKey::When))))
        .child(row().w(76.0).h_full().justify_end().child(head("Size", SortKey::Size)));
    el().key("headings").w_full().pr(RIGHT).child(line)
}

#[expect(clippy::too_many_arguments, reason = "one place draws it")]
fn body(ui: &Ui, cx: &mut Cx<Ui>, look: Look, roots: &[StorageRoot], list: &Listed, grid: bool, wide: bool, width: f32) -> El {
    let at = place(ui);
    let usage = if let Place::Usage(path) = &at { Some(path.clone()) } else { None };
    let rows = &list.rows;
    let looking = looking(ui) && !filter_of(ui.page::<Files>()).is_empty();
    let loading = list.state == State::Loading;
    let name = match &at {
        Place::Folder(path) | Place::Usage(path) => crumbs_of(roots, path).pop().map(|crumb| crumb.name).unwrap_or_default(),
        _ => side_title(&at).into(),
    };
    let mut parts: Vec<El> = vec![];
    if let Some(path) = &usage
        && let UsageLoad::Ready(of) = ui.page::<Files>().usage.load(ui, path)
    {
        let root = roots.iter().find(|root| root.path == *path);
        parts.push(storage::head(ui, look, root, &of, path));
    }
    if loading && usage.is_some() {
        parts.push(look.empty("Adding up what is on the phone", "It looks at every file, so a full phone can take a minute.", None));
        parts.push(look.skeleton(Skeleton::Rows, 4));
    } else if loading {
        parts.push(if grid { look.skeleton(Skeleton::Tiles, 12) } else { look.skeleton(Skeleton::Rows, 8) });
    }
    if let (State::Failed(why), false) = (&list.state, list.stale) {
        parts.push(failed(ui, look, roots, &at, why));
    }
    if list.state == State::Ready && !list.stale && rows.rows.is_empty() && !looking {
        parts.push(nothing(ui, look, &at));
    }
    let cells = Cells {
        look,
        now: now(cx, None),
        thumbs: manager(ui) && list.at != Place::Trash,
        drops: matches!(at, Place::Folder(_) | Place::Recent),
        wide,
    };
    for (index, (title, range)) in rows.sections.iter().enumerate().filter(|(_, (_, range))| !range.is_empty()) {
        let cells =
            if grid { tiles(ui, cells, rows, range.start, range.len(), width) } else { lines(cells, rows, range.start, range.len()) };
        let group = col().key(format!("group-{index}")).w_full();
        parts.push(match title {
            Some(title) => group.role("group").label(title.clone()).child(section_label(look, title, index == 0)).child(cells),
            None => group.child(cells),
        });
    }
    if looking {
        parts.push(look.text(13.0, "Looking on the whole phone…").color(look.muted).px(12.0).py(16.0));
    }
    let turn = ui.page::<Files>().turn;
    let list_el = col()
        // The rows' own place: another one starts at its top, and only once its rows are there.
        .key(format!("list-{:?}-{grid}", list.at))
        .pin(Some(0.0), Some(0.0), Some(0.0), Some(0.0))
        .scroll(ScrollSpec::default())
        .when(grid, |el| el.scroll_fade(ScrollFade::strength(20.0).with_end(ScrollFade::strength(0.0))))
        // What the arrows pick stays clear of the dock.
        .scroll_margin(UNDER)
        .pr(RIGHT)
        .pb(UNDER)
        .role("listbox")
        .multiselectable(true)
        // One stop for Tab, however many rows.
        .focus_group()
        .label(name)
        .on_background_press(|ui: &mut Ui, tx: &mut Tx| {
            tx.blur();
            clear_selection(ui);
        })
        .opacity(if list.stale { 0.5 } else { 1.0 })
        .opacity_motion(motion::fade_in())
        .children(parts);
    // Further in comes from the right, back out from the left, as in a column of the Finder.
    el().key("body").w_full().grow(1.0).min_h(0.0).child_exit(step(-14.0 * turn, 0.0)).child(
        list_el
            .transition(step(if turn == 0.0 { 0.0 } else { 26.0 * turn }, if turn == 0.0 { 10.0 } else { 0.0 }))
            .transition_motion(motion::sheet(), Curve::tween(0.08, Easing::EASE_IN))
            .transition_opacity_motion(motion::fade_in(), Curve::tween(0.07, Easing::EASE_IN)),
    )
}

fn step(x: f32, y: f32) -> Transition {
    Transition::offset(x, y).combined(Transition::opacity())
}

fn lines(cells: Cells, rows: &Rc<Rows>, from: usize, count: usize) -> El {
    let (names, of) = (rows.clone(), rows.clone());
    let list = col().key("rows").w_full().growth(GrowthSpec::default()).virtual_rows_version(rows.version).virtual_rows(
        count,
        ROW,
        move |_: &Ui, i| super::cell_key(&names.rows[from + i].key).into(),
        move |ui: &Ui, i| {
            let picked = |at: Option<usize>| {
                at.filter(|at| *at < count).is_some_and(|at| ui.page::<Files>().selected.contains(&of.rows[from + at].key))
            };
            cells.row(ui, &of.rows[from + i], [picked(i.checked_sub(1)), picked(Some(i + 1))])
        },
    );
    el().w_full().pt(4.0).child(list)
}

fn tiles(ui: &Ui, cells: Cells, rows: &Rc<Rows>, from: usize, count: usize, width: f32) -> El {
    let across = ((width + TILE_GAPS.0) / (TILE + TILE_GAPS.0)).floor().max(1.0);
    let side = ((width - TILE_GAPS.0 * (across - 1.0)) / across).floor();
    ui.page::<Files>().across.set(across as usize);
    let (names, of) = (rows.clone(), rows.clone());
    let grid = el()
        .key("tiles")
        .w_full()
        .growth(GrowthSpec::default())
        .gaps(TILE_GAPS.1, TILE_GAPS.0)
        .virtual_rows_version(rows.version)
        .virtual_grid(
            count,
            (side, side + TILE_WORDS),
            move |_: &Ui, i| super::cell_key(&names.rows[from + i].key).into(),
            move |ui: &Ui, i| cells.tile(ui, &of.rows[from + i], side),
        );
    el().w_full().pt(8.0).child(grid)
}

fn failed(ui: &Ui, look: Look, roots: &[StorageRoot], at: &Place, why: &calm_types::bridge::Refused) -> El {
    let gone = why.code == "not_found";
    let actions = if let Place::Usage(path) = at {
        let path = path.clone();
        look.pill("Try again").key("usage-again").on_press(move |ui: &mut Ui, _: &mut Tx| storage::count(ui, &path))
    } else {
        let top = home(roots);
        let label = format!("Go to {}", roots.first().map(|root| root.name.as_str()).unwrap_or_default());
        let pinned = folder(ui).filter(|path| gone && pins(ui).contains(path));
        row().gap(8.0).child(look.pill(label).key("go-home").on_press(move |ui: &mut Ui, tx: &mut Tx| go_folder(ui, tx, &top))).maybe(
            pinned.map(|path| {
                let unpin = move |ui: &mut Ui, _: &mut Tx| change_pins(ui, |pins| toggle_pin(pins, &path));
                look.pill("Remove from sidebar").key("unpin").on_press(unpin)
            }),
        )
    };
    look.empty(if gone { "This folder is gone" } else { "Could not open this" }, &why.msg, Some(actions))
}

fn nothing(ui: &Ui, look: Look, at: &Place) -> El {
    let (title, body) = match at {
        _ if !filter_of(ui.page::<Files>()).is_empty() => {
            let all = ui.has(calm_types::protocol::Feature::FilesSearch);
            ("No matches", if all { "Nothing on the phone has that in its name." } else { "" })
        }
        Place::Trash => ("Trash is empty", "What you delete waits here for 30 days, so you can put it back."),
        Place::Recent => ("Nothing new yet", ""),
        Place::Usage(_) => ("Nothing in here takes space", ""),
        Place::Folder(_) => ("This folder is empty", "Drop files here, or copy them in Finder and paste."),
    };
    look.empty(title, body, None)
}

/// The strip has something to say or to offer: files are picked or carried, or the Trash can be emptied.
pub fn strip_shows(ui: &Ui, list: &Listed) -> bool {
    let trash = place(ui) == Place::Trash && !list.rows.rows.is_empty();
    let any_picked = ui.page::<Files>().selected.iter().any(|key| list.rows.index(key).is_some());
    // The viewer covers the page.
    !viewer::is_open(ui) && (trash || drag::dragging(ui).is_some() || any_picked)
}

/// What can be done with what is picked, floating above the dock.
pub fn strip(ui: &Ui, look: Look, roots: &[StorageRoot], list: &Listed, window: f32) -> Option<El> {
    if !strip_shows(ui, list) {
        return None;
    }
    let picked = picked(ui);
    let words = strip_words(ui, roots, &picked, list.rows.rows.len());
    let named = window > 1000.0;
    let mut buttons = vec![];
    let mut add = |glyph, label, run: Run| buttons.push(foot_button(look, glyph, label, named, run));
    // What is picked when it is pressed, which can be more than when this was drawn.
    let entries = |ui: &Ui| super::entries_of(&super::picked(ui));
    if place(ui) == Place::Trash {
        if picked.is_empty() {
            if !list.rows.rows.is_empty() {
                add(&DELETE_02, "Empty Trash", Box::new(work::ask_empty));
            }
        } else {
            add(
                &UNDO_02,
                "Put back",
                Box::new(|ui, tx| {
                    let ids = super::picked(ui).iter().map(|row| row.key.clone()).collect();
                    work::put_back(ui, tx, ids);
                }),
            );
            add(
                &DELETE_02,
                "Delete for good",
                Box::new(|ui, tx| {
                    let rows = super::picked(ui);
                    work::ask_erase(ui, tx, &rows);
                }),
            );
        }
    } else if drag::dragging(ui).is_none() {
        add(&DOWNLOAD_04, "Download", Box::new(move |ui, _| work::download(ui, entries(ui))));
        if ui.can_copy_files() && picked.iter().all(|row| !row.entry.dir) {
            add(&COPY_01, "Copy", Box::new(move |ui, tx| work::copy(ui, tx, &entries(ui))));
        }
        if let [one] = picked.as_slice() {
            let one = one.clone();
            if one.entry.dir {
                let (glyph, label) = if pins(ui).contains(&one.entry.path) { (&PIN_OFF, "Unpin") } else { (&PIN, "Pin") };
                let entry = one.entry.clone();
                add(glyph, label, Box::new(move |ui, tx| work::pin(ui, tx, &entry)));
            }
            add(&PENCIL_EDIT_02, "Rename", Box::new(move |ui, tx| work::rename_start(ui, tx, &one.key, &one.entry)));
        }
        let label = if manager(ui) { "Move to Trash" } else { "Delete" };
        add(&DELETE_02, label, Box::new(move |ui, tx| work::remove(ui, tx, entries(ui))));
    }
    let bare = buttons.is_empty();
    let words = words.map(|words| {
        let words = digits(look.text(13.5, words)).color(look.strip_ink()).min_w(0.0).shrink();
        el().min_w(0.0).shrink().pl(14.0).pr(if bare { 14.0 } else { 6.0 }).child(words)
    });
    let strip = row().key("foot").h(STRIP).max_w((window - 2.0 * MARGIN).max(1.0)).px((STRIP - BUTTON) / 2.0).radius(STRIP / 2.0);
    // Not in the time of a double click, or it would flash whenever a folder is opened.
    let strip = motion::toast(look.pill_strip(strip.gap(4.0).center_y())).enter_delay(0.2).maybe(words).children(buttons);
    let place = row().key("strip").pin(Some(0.0), None, Some(0.0), Some(86.0)).justify_center().child(drag::page_target(strip));
    // Over the dock's fade, as toasts are, and under a sheet.
    Some(el().key("strip-place").absolute(0.0, 0.0).size(0.0, 0.0).portal("over-page", place))
}

/// How many files there are, and what room is left.
pub fn count_words(ui: &Ui, roots: &[StorageRoot], list: &Listed) -> String {
    let count = list.rows.rows.len();
    if list.state != State::Ready || list.stale {
        return String::new();
    }
    let more = match place(ui) {
        Place::Trash if count > 0 => ". Deleted for good after 30 days".into(),
        Place::Folder(path) => root_of(roots, &path).map(|root| format!(", {} free", bytes_label(root.free))).unwrap_or_default(),
        _ => String::new(),
    };
    format!("{}{more}", items_label(count))
}

fn strip_words(ui: &Ui, roots: &[StorageRoot], picked: &[Rc<super::Row>], count: usize) -> Option<String> {
    let at = place(ui);
    if let Some(kind) = drag::dragging(ui) {
        return Some(match (drag::aimed(ui), &at) {
            (Some(drag::TRASH_DROP), _) => "Drop to move to Trash".into(),
            (Some(aimed), _) => format!("Drop into {}, or hold to open it", folder_label(roots, aimed)),
            (None, Place::Folder(open)) if drag::into_here(ui) => {
                let verb = if kind == drag::Kind::Computer { "add to" } else { "move to" };
                format!("Drop to {verb} {}", folder_label(roots, open))
            }
            _ => "Hold over a folder to open it".into(),
        });
    }
    if picked.is_empty() {
        return None;
    }
    let size: u64 = picked.iter().map(|row| row.entry.size).sum();
    let size = if size > 0 { format!(", {}", bytes_label(size)) } else { String::new() };
    Some(format!("{} of {count} selected{size}", picked.len()))
}
