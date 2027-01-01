//! Drags: phone files from this page, into its folders or out of the window, and files from this computer onto it.
//! Held over a folder it opens, as deep as you like, and the page goes back to where it was if the drag leaves.

use std::path::PathBuf;
use std::time::Duration;

use calm_logic::filenav::{Nav, can_move_to};
use calm_logic::springload::{SpringLoad, Sprung};
use calm_types::bridge::PhoneItem;
use calm_types::protocol::PhoneEntry;
use calm_types::requests::FilesStat;
use calm_types::{Action, Millis, WindowKind};
use calm_ui::TimerId;
use calm_ui::{Look, Ui};
use rune::{DragItem, DragOutcome, DragPayload, El, PayloadDragOutcome, PointerEvent, Tx, row, text};

use super::list::{file_item, listed};
use super::{Files, arrive, entries_of, folder, go_folder, manager, nav, picked, select_only, work};
use crate::ready;

/// Where a drop on the side list's Trash lands; no path of the phone looks like it.
pub const TRASH_DROP: &str = "trash:";

/// Phone files dragged inside this page.
struct Phoned(Vec<PhoneEntry>);

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Kind {
    Computer,
    Phone,
}

#[derive(Default)]
pub struct Drag {
    spring: SpringLoad,
    /// The phone files being dragged from here, until they land or the drag ends.
    own: Option<Vec<PhoneEntry>>,
    /// What is over the page.
    over: Option<Kind>,
    /// Where the page was when the drag came, to go back to if it leaves without a drop.
    from: Option<Nav>,
    timer: Option<(Millis, TimerId)>,
}

fn drag(ui: &mut Ui) -> &mut Drag {
    &mut ui.page_mut::<Files>().drag
}

/// The folder under the drag.
pub fn aimed(ui: &Ui) -> Option<&str> {
    ui.page::<Files>().drag.spring.target()
}

pub fn dragging(ui: &Ui) -> Option<Kind> {
    ui.page::<Files>().drag.over
}

/// A drop would land in the folder that is open.
pub fn into_here(ui: &Ui) -> bool {
    let drag = &ui.page::<Files>().drag;
    drag.over.is_some() && drag.spring.target().is_none() && folder(ui).is_some_and(|open| can_land(drag, &open))
}

fn can_land(drag: &Drag, folder: &str) -> bool {
    match (&drag.own, drag.over) {
        (Some(own), Some(Kind::Phone)) => can_move_to(own, folder),
        _ => true,
    }
}

// ---- where it starts -----------------------------------------------------------

/// The selection when the row is in it, like Finder; otherwise that row alone.
fn carried(ui: &Ui, key: &str) -> Vec<PhoneEntry> {
    if ui.page::<Files>().selected.contains(key) {
        entries_of(&picked(ui))
    } else {
        listed(ui).rows.get(key).map(|row| row.entry.clone()).into_iter().collect()
    }
}

fn items(entries: &[PhoneEntry]) -> Vec<PhoneItem> {
    entries.iter().map(file_item).collect()
}

/// Lets a row or tile be dragged. What is in the Trash stays there until it is put back.
pub fn source(ui: &Ui, look: Look, el: El, key: &str) -> El {
    if super::place(ui) == calm_logic::filenav::Place::Trash {
        return el;
    }
    let of = key.to_owned();
    let el = el.drag_out(move |ui: &Ui| out(ui, &of)).on_drag_end(|ui: &mut Ui, outcome, tx| out_ended(ui, tx, outcome));
    // An older phone moves nothing, so its files only go out of the window.
    if !manager(ui) {
        let of = key.to_owned();
        return el.on_drag_start(move |ui: &mut Ui, _| {
            let entries = carried(ui, &of);
            drag(ui).own = Some(entries);
        });
    }
    let (of, named, started) = (key.to_owned(), key.to_owned(), key.to_owned());
    el.on_drag_payload(move |ui: &Ui| Some(DragPayload::new(Phoned(carried(ui, &of)))))
        .drag_preview(move |ui: &Ui| {
            // A folder that opened under the drag no longer lists what is carried.
            let words = match &ui.page::<Files>().drag.own {
                Some(own) => work::named(own),
                None => work::named(&carried(ui, &named)),
            };
            let words = text(words).font(look.weight(13.0, 500.0)).color(look.bg).truncate();
            row().max_w(260.0).px(16.0).py(8.0).radius(18.0).fill(look.ink).child(words.min_w(0.0).shrink())
        })
        .drag_preview_opacity(1.0)
        .drag_ghost_offset(12.0, -18.0)
        .on_payload_drag_start(move |ui: &mut Ui, payload, _| {
            let entries = payload.downcast_ref::<Phoned>().map(|Phoned(entries)| entries.clone());
            if !ui.page::<Files>().selected.contains(&started) {
                select_only(ui, &started);
            }
            drag(ui).own = entries;
        })
        .on_payload_drag_end(|ui: &mut Ui, outcome, tx| ended(ui, tx, outcome))
}

/// What leaves the window. Files that are still on the phone are fetched for the next try when this computer can't
/// wait for them.
fn out(ui: &Ui, key: &str) -> Option<DragItem> {
    let own = ui.page::<Files>().drag.own.clone().unwrap_or_else(|| carried(ui, key));
    let items = items(&own);
    let out = ready::drag_item(ui, &items);
    if out.is_none() && !manager(ui) {
        ready::get_ready(ui, items);
    }
    out
}

/// The drag inside the window is over. One let go outside it wanted the files there.
fn ended(ui: &mut Ui, tx: &mut Tx, outcome: PayloadDragOutcome) {
    if outcome == PayloadDragOutcome::HandedOff {
        return;
    }
    let own = drag(ui).own.take();
    if outcome != PayloadDragOutcome::Dropped {
        give_up(ui, tx);
        if let (PayloadDragOutcome::ReleasedOutside { .. }, Some(own)) = (outcome, own) {
            ready::get_ready(ui, items(&own));
        }
    }
}

fn out_ended(ui: &mut Ui, tx: &mut Tx, outcome: DragOutcome) {
    let Some(own) = drag(ui).own.take() else { return };
    let items = items(&own);
    if outcome == DragOutcome::NotAccepted && !ready::all_here(ui, &items) {
        ready::landed_nowhere(ui, tx, items.clone());
    }
    ready::forget_folders(ui, &items);
}

/// Back to where the drag began.
fn give_up(ui: &mut Ui, tx: &mut Tx) {
    let from = settle(ui).1;
    if let Some(from) = from {
        arrive(ui, tx, from, -1.0);
    }
}

/// Nothing is over the page any more: the folder it was over, and where the page was before.
fn settle(ui: &mut Ui) -> (Option<String>, Option<Nav>) {
    let drag = drag(ui);
    drag.over = None;
    let done = (drag.spring.end(), drag.from.take());
    if let Some((_, timer)) = drag.timer.take() {
        ui.cancel(timer);
    }
    done
}

// ---- where it goes -------------------------------------------------------------

/// The whole page: a drop beside every folder goes into the open one.
pub fn page_target(el: El) -> El {
    lands(el, None)
}

/// A folder, or the Trash.
pub fn target(el: El, path: &str) -> El {
    lands(el, Some(path.to_owned()))
}

fn takes(ui: &Ui, own: Option<&[PhoneEntry]>, at: Option<&str>) -> bool {
    if ui.page::<Files>().clash.is_some() {
        return false;
    }
    match at {
        None => true,
        Some(TRASH_DROP) => own.is_some(),
        // Not into itself or something in it.
        Some(at) => !own.is_some_and(|own| {
            own.iter().any(|entry| entry.dir && at.strip_prefix(&entry.path).is_some_and(|rest| rest.is_empty() || rest.starts_with('/')))
        }),
    }
}

fn lands(el: El, at: Option<String>) -> El {
    let (phoned, came, over, moved) = (at.clone(), at.clone(), at.clone(), at);
    el.accepts_payload(move |ui: &Ui, payload| {
        payload.downcast_ref::<Phoned>().is_some_and(|Phoned(own)| takes(ui, Some(own), phoned.as_deref()))
    })
    .on_payload_hover(move |ui: &mut Ui, hover, tx| match hover.point().filter(|_| !hover.left()) {
        Some(point) => hovered(ui, tx, over.as_deref(), point, Kind::Phone),
        None => left(ui, tx),
    })
    .on_payload_drop_as(|ui: &mut Ui, _: &Phoned, _, tx| landed(ui, tx, &[]))
    .accepts_drag(move |ui: &Ui, _: &[PathBuf]| takes(ui, ui.page::<Files>().drag.own.as_deref(), came.as_deref()))
    .on_drop_hover(|ui: &mut Ui, inside, tx| if inside { tx.live_only() } else { left(ui, tx) })
    .on_drop_move(move |ui: &mut Ui, point, tx| {
        let kind = if drag(ui).own.is_some() { Kind::Phone } else { Kind::Computer };
        hovered(ui, tx, moved.as_deref(), point, kind);
    })
    .on_drop_files(|ui: &mut Ui, paths, tx| landed(ui, tx, paths))
}

fn hovered(ui: &mut Ui, tx: &mut Tx, at: Option<&str>, point: PointerEvent, kind: Kind) {
    // The old rows are still up while a folder loads; they are not where the drop would go.
    let at = at.filter(|_| !listed(ui).stale);
    let here = nav(ui);
    let drag = drag(ui);
    let before = (drag.over, drag.spring.target().map(str::to_owned));
    drag.from.get_or_insert(here);
    drag.over = Some(kind);
    let point = (f64::from(point.window_x), f64::from(point.window_y));
    drag.spring.over(at, point, at != Some(TRASH_DROP), tx.unix_ms());
    if (before.0, before.1.as_deref()) == (drag.over, drag.spring.target()) {
        tx.live_only();
    }
    arm(ui, tx);
}

fn left(ui: &mut Ui, tx: &mut Tx) {
    if drag(ui).over.is_none() {
        return tx.live_only();
    }
    drag(ui).spring.leave(tx.unix_ms());
    arm(ui, tx);
}

/// Sets the timer for what the spring does next.
fn arm(ui: &mut Ui, tx: &mut Tx) {
    let drag = drag(ui);
    let due = drag.spring.due();
    if drag.timer.map(|(due, _)| due) == due {
        return;
    }
    if let Some((_, timer)) = drag.timer.take() {
        ui.cancel(timer);
    }
    if let Some(due) = due {
        let wait = Duration::from_millis((due - tx.unix_ms()).max(0) as u64);
        let timer = ui.after(tx, wait, move |ui, tx| sprung(ui, tx, due));
        self::drag(ui).timer = Some((due, timer));
    }
}

fn sprung(ui: &mut Ui, tx: &mut Tx, due: Millis) {
    let drag = drag(ui);
    drag.timer = None;
    match drag.spring.tick(due) {
        Some(Sprung::Open(path)) => go_folder(ui, tx, &path),
        Some(Sprung::Left) => give_up(ui, tx),
        None => {}
    }
    arm(ui, tx);
}

fn landed(ui: &mut Ui, tx: &mut Tx, paths: &[PathBuf]) {
    let open = folder(ui);
    let fits = open.as_ref().is_some_and(|open| can_land(&ui.page::<Files>().drag, open));
    let own = drag(ui).own.take();
    let (aimed, from) = settle(ui);
    let life = ui.page::<Files>().life;
    if paths.is_empty() {
        // Not a place for these: the drag was for nothing.
        if aimed.is_none() && !fits {
            if let Some(from) = from {
                arrive(ui, tx, from, -1.0);
            }
            return;
        }
        return put(ui, tx, aimed.or(open), own, vec![]);
    }
    let (target, paths) = (aimed.or(open), paths.to_vec());
    let of = paths.clone();
    // Copies this app fetched for a drag are phone files coming back, whatever else was dragged since.
    ui.ask(
        WindowKind::Main,
        |reply| Action::ItemsAt { paths: of, reply },
        move |ui, tx, from| {
            let files: Vec<PhoneEntry> =
                from.into_iter().flatten().filter_map(|item| if let PhoneItem::File(entry) = item { Some(entry) } else { None }).collect();
            if files.len() != paths.len() {
                return if alive(ui, life) {
                    put(ui, tx, target, None, paths)
                };
            }
            still_there(ui, tx, files.clone(), move |ui, tx, same| {
                if alive(ui, life) {
                    put(ui, tx, target, same.then_some(files), paths);
                }
            });
        },
    );
}

fn alive(ui: &Ui, life: u32) -> bool {
    ui.page::<Files>().life == life
}

/// Whether the phone still has these very files where they were. One that changed since is a new file to add.
fn still_there(ui: &mut Ui, tx: &mut Tx, mut files: Vec<PhoneEntry>, then: impl FnOnce(&mut Ui, &mut Tx, bool) + Send + 'static) {
    let Some(file) = files.pop() else { return then(ui, tx, true) };
    ui.request(FilesStat { path: file.path.clone() }, move |ui, tx, answer| {
        if answer.is_ok_and(|now| now.entry.size == file.size && now.entry.modified == file.modified) {
            still_there_boxed(ui, tx, files, Box::new(then));
        } else {
            then(ui, tx, false);
        }
    });
}

type Then = Box<dyn FnOnce(&mut Ui, &mut Tx, bool) + Send>;

/// Ends the chain of types that a function calling itself with its own closure would make.
fn still_there_boxed(ui: &mut Ui, tx: &mut Tx, files: Vec<PhoneEntry>, then: Then) {
    still_there(ui, tx, files, then);
}

/// `moving` are phone files; `paths` are this computer's.
fn put(ui: &mut Ui, tx: &mut Tx, target: Option<String>, moving: Option<Vec<PhoneEntry>>, paths: Vec<PathBuf>) {
    match (target, moving) {
        (Some(target), Some(moving)) if target == TRASH_DROP => work::remove(ui, tx, moving),
        (Some(target), None) if target == TRASH_DROP => {}
        (None, _) => ui.toast(tx, "Open a folder to add files to it"),
        (Some(target), Some(moving)) => work::move_to(ui, tx, moving, target),
        (Some(target), None) => work::upload(ui, tx, paths, target),
    }
}
