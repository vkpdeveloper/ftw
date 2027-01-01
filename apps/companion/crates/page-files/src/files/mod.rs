//! Files: everything on the phone's storage, to open, move about, copy here and drag anywhere.

mod clashes;
mod drag;
mod keys;
mod list;
mod menu;
mod panel;
mod parts;
mod side;
mod storage;
mod work;

use std::cell::{Cell, RefCell};
use std::collections::HashSet;
use std::rc::Rc;
use std::time::Duration;

use calm_logic::filenav::{Nav, Place, parent_of};
use calm_logic::filepins::read_pins;
use calm_types::bridge::{PhoneItem, Refused};
use calm_types::protocol::{Feature, PhoneEntry, StorageRoot};
use calm_types::requests::{Entries, FilesList, FilesRoots, FilesSearch, FilesTrashed};
use calm_types::{Snapshot, View};
use calm_ui::TimerId;
use calm_ui::kit::{Parts, Skeleton, focus_find};
use calm_ui::shell::PageSpec;
use calm_ui::{Load, Look, Page, Ui};
use rune::{Cx, El, Mods, TextEdit, Tx, col, el};

use crate::viewer::{self, EntriesOf, ViewerEntry, Viewing};
use list::{Row, Rows, Sorts, filter_of, listed};

pub const PAGE: PageSpec = PageSpec::new(View::Files, view).find(focus_find);

const VIEW_KEY: &str = "calmos.filesView";
const PINS_KEY: &str = "calmos.filesPins";
/// Typing pauses this long before the phone is asked.
const SEARCH_WAIT: Duration = Duration::from_millis(180);
const SEARCH_LIMIT: u32 = 60;
/// Under this the side list makes way for pills.
const NARROW: f32 = 880.0;
const WIDEST: f32 = 1240.0;
const MARGIN: f32 = 24.0;
/// The side list, and the room between it and the files.
const SIDE: f32 = 200.0;
const SIDE_GAP: f32 = 24.0;

#[derive(Default)]
pub struct Files {
    /// `None` until the person goes somewhere: the top of the phone's storage.
    nav: Option<Nav>,
    roots: RefCell<Rc<[StorageRoot]>>,
    query: TextEdit,
    search: Search,
    sorts: Sorts,
    selected: HashSet<String>,
    /// Where a range starts and the arrows go on from.
    anchor: Option<String>,
    renaming: Option<Renaming>,
    confirm: Option<work::Erasing>,
    clash: Option<clashes::Question>,
    pick_next: Option<PickNext>,
    /// The field on its way out still answers to its events, which must not bring the renaming back.
    renamed: TextEdit,
    /// The last things put in the Trash, for Undo and its key.
    undoable: Option<Vec<String>>,
    usage: storage::Usage,
    usage_tab: storage::UsageTab,
    lists: list::ListsCell,
    viewable: EntriesOf<Rows>,
    drag: drag::Drag,
    /// Which way the last step went: 1 further in, -1 back out, 0 to somewhere else.
    turn: f32,
    /// Tiles in a line of the grid, as last drawn.
    across: Cell<usize>,
    /// Counts the visits: work that ends after the page closed has nothing here to change.
    life: u32,
}

#[derive(Default)]
struct Search {
    /// The words asked for, and what the phone found.
    found: Option<(String, Rc<Entries>)>,
    timer: Option<TimerId>,
    round: u32,
}

struct Renaming {
    key: String,
    edit: TextEdit,
}

/// Picked once the list they are in has come.
struct PickNext {
    keys: Vec<String>,
    /// The list that was up when they were named: it does not have them yet.
    after: u64,
}

impl Page for Files {
    fn on_state(ui: &mut Ui, before: &Snapshot, _: &mut Tx) {
        let (then, now) = (before.phone.as_ref(), ui.snap.phone.as_ref());
        // Another phone is another page: nothing open, picked, searched or half dragged carries over.
        if then.map(|phone| &phone.id) != now.map(|phone| &phone.id) {
            reset(ui);
        }
        let had = before.phone.as_ref().is_some_and(|phone| phone.features.contains(&Feature::Phonefiles));
        if !had && ui.has(Feature::Phonefiles) && ui.view == View::Files {
            ui.reload(&FilesRoots {});
        }
    }
}

fn reset(ui: &mut Ui) {
    let page = ui.page_mut::<Files>();
    let (usage, life) = (std::mem::take(&mut page.usage), page.life + 1);
    *page = Files { usage, life, ..Files::default() };
}

/// Toasts and the work pill sit clear of the strip above the dock, whose buttons they would cover.
pub fn toast_lift(ui: &Ui) -> f32 {
    if matches!(shell_of(ui), Shell::Browser(_)) && panel::strip_shows(ui, &list::read(ui)) { panel::STRIP + 8.0 } else { 0.0 }
}

enum Shell {
    Away,
    Says { title: &'static str, body: String },
    Loading,
    Browser(Rc<[StorageRoot]>),
}

fn shell_of(ui: &Ui) -> Shell {
    if !ui.connected() {
        return Shell::Away;
    }
    // Asked even while Phone files is off: a build without it answers unsupported, so the page doesn't point at a
    // switch that isn't there.
    let roots = ui.query(&FilesRoots {});
    let on = "Turn on Phone files on your phone";
    let says = |title, body: &str| Shell::Says { title, body: body.to_owned() };
    match roots {
        Load::Failed(Refused { code, .. }) if code == "unsupported" => says(
            "This phone does not share files",
            "This version of CalmOS on the phone leaves phone files out. The full version shares them once you turn on Settings > Computers > Phone files.",
        ),
        _ if !ui.has(Feature::Phonefiles) => says(on, "On your phone, open Settings > Computers > Phone files."),
        Load::Failed(why) => says(if why.code == "denied" { on } else { "Could not open phone files" }, &why.msg),
        Load::Loading => Shell::Loading,
        Load::Ready(data) => {
            let kept = &ui.page::<Files>().roots;
            if **kept.borrow() != *data.roots {
                *kept.borrow_mut() = data.roots.clone().into();
            }
            Shell::Browser(kept.borrow().clone())
        }
    }
}

fn view(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    let look = ui.look(cx);
    let shell = |body: Option<El>| {
        col()
            .w_full()
            .h_full()
            .px(24.0)
            .pt(8.0)
            .child(look.display(30.0, "Phone files").role("heading").level(1).pb(12.0).pt(4.0))
            .children(body)
    };
    let page = match shell_of(ui) {
        Shell::Away => shell(look.away_note(ui, cx)),
        Shell::Says { title, body } => shell(Some(look.empty(title, &body, None))),
        Shell::Loading => shell(Some(look.skeleton(Skeleton::Rows, 8))),
        Shell::Browser(roots) => browser(ui, cx, look, &roots),
    };
    el().w_full().h_full().child(page).on_unmount(|ui: &mut Ui, tx| {
        reset(ui);
        tx.live_only();
    })
}

fn browser(ui: &Ui, cx: &mut Cx<Ui>, look: Look, roots: &[StorageRoot]) -> El {
    let list = list::read(ui);
    let width = cx.window_size().0;
    let page = if width <= NARROW {
        col()
            .gap(8.0)
            .child(el().w_full().pr(panel::RIGHT).child(side::toolbar(ui, look, roots, &list, width)))
            .child(side::pills(ui, look, roots))
            .child(panel::view(ui, cx, look, roots, &list))
    } else {
        let title = look.display(30.0, "Phone files").role("heading").level(1);
        let head = |child: El| el().h(48.0).center_y().child(child);
        rune::row().gap(SIDE_GAP).child(col().w(SIDE).h_full().gap(12.0).child(head(title)).child(side::places(ui, look, roots))).child(
            col()
                .grow(1.0)
                .min_w(0.0)
                .h_full()
                .gap(12.0)
                .child(el().w_full().pr(panel::RIGHT).child(side::toolbar(ui, look, roots, &list, width)))
                .child(panel::view(ui, cx, look, roots, &list)),
        )
    };
    // The list goes on under the dock, and its scrollbar into the page's right side.
    let page = page.w_full().max_w(WIDEST).h_full().pl(MARGIN).pr(MARGIN - panel::RIGHT).pt(4.0);
    let counting = matches!(&list.at, Place::Usage(path) if panel::uncounted(ui, path));
    let count = |path: String| {
        // Nothing has counted it since it opened or since the last count stopped holding.
        el().key(format!("count-{path}")).absolute(0.0, 0.0).on_mount(move |ui: &mut Ui, _: &mut Tx| storage::count(ui, &path))
    };
    let pick = |rows: &Rc<Rows>| {
        let at = rows.version;
        el().key(format!("pick-{at}")).absolute(0.0, 0.0).on_mount(pick_now)
    };
    let picks = !list.stale
        && list.state == list::State::Ready
        && ui.page::<Files>().pick_next.as_ref().is_some_and(|next| next.after != list.rows.version);
    let whole = el()
        .key("files")
        .w_full()
        .h_full()
        .items_center()
        // Of two layers Rune asks the one in the later slot, which is not always the viewer's.
        .when(!viewer::is_open(ui), |el| el.key_layer(keys::on_key))
        .on_button(keys::on_button)
        .child(page)
        .children(match &list.at {
            Place::Usage(path) if counting => Some(count(path.clone())),
            _ => None,
        })
        .children(picks.then(|| pick(&list.rows)))
        .children(panel::strip(ui, look, roots, &list, width))
        .children(work::confirm_sheet(ui, look))
        .children(clashes::sheet(ui, cx, look));
    drag::page_target(whole)
}

// ---- where the page is ---------------------------------------------------------

fn home(roots: &[StorageRoot]) -> String {
    roots.first().map_or("/storage/emulated/0", |root| &root.path).to_owned()
}

fn roots(ui: &Ui) -> Rc<[StorageRoot]> {
    ui.page::<Files>().roots.borrow().clone()
}

fn nav(ui: &Ui) -> Nav {
    ui.page::<Files>().nav.clone().unwrap_or_else(|| Nav::new(Place::Folder(home(&roots(ui)))))
}

fn place(ui: &Ui) -> Place {
    nav(ui).at().clone()
}

/// The folder that is open, if it is one.
fn folder(ui: &Ui) -> Option<String> {
    if let Place::Folder(path) = place(ui) { Some(path) } else { None }
}

/// The phone moves files, keeps a Trash, draws thumbnails, and lists recent files and storage use. Older ones only
/// browse.
fn manager(ui: &Ui) -> bool {
    ui.has(Feature::FilesManager)
}

fn phone_id(ui: &Ui) -> String {
    ui.phone().map(|phone| phone.id.clone()).unwrap_or_default()
}

/// Another place: what was picked and typed belongs to the one left.
fn arrive(ui: &mut Ui, tx: &mut Tx, to: Nav, turn: f32) {
    if to == nav(ui) {
        return;
    }
    let page = ui.page_mut::<Files>();
    let at = to.at().clone();
    page.turn = turn;
    page.nav = Some(to);
    page.selected.clear();
    page.renaming = None;
    page.anchor = None;
    tx.animated();
    // The pills of a narrow window go on past its edge.
    tx.scroll_into_view_in("places", format!("pill-{at:?}"));
    clear_query(ui);
}

/// Into a folder, out of one, or across to another part of the phone.
fn turn_to(from: &Place, to: &Place) -> f32 {
    let ((Place::Folder(from), Place::Folder(to)) | (Place::Usage(from), Place::Usage(to))) = (from, to) else { return 0.0 };
    let inside = |path: &str, folder: &str| path.strip_prefix(folder).is_some_and(|rest| rest.starts_with('/'));
    if inside(to, from) {
        1.0
    } else if inside(from, to) {
        -1.0
    } else {
        0.0
    }
}

fn go(ui: &mut Ui, tx: &mut Tx, to: Place) {
    let mut next = nav(ui);
    let turn = turn_to(next.at(), &to);
    if next.go_to(to) {
        arrive(ui, tx, next, turn);
    } else {
        // The place it is already in, with something typed: that asks for the place itself.
        clear_query(ui);
    }
}

fn go_folder(ui: &mut Ui, tx: &mut Tx, path: &str) {
    go(ui, tx, Place::Folder(path.to_owned()));
}

fn back(ui: &mut Ui, tx: &mut Tx) {
    let mut next = nav(ui);
    next.go_back();
    arrive(ui, tx, next, -1.0);
}

fn forward(ui: &mut Ui, tx: &mut Tx) {
    let mut next = nav(ui);
    next.go_forward();
    arrive(ui, tx, next, 1.0);
}

fn show_in_folder(ui: &mut Ui, tx: &mut Tx, entry: &PhoneEntry) {
    pick_when_listed(ui, vec![entry.path.clone()]);
    go_folder(ui, tx, parent_of(&entry.path));
    clear_query(ui);
}

// ---- the side list's folders ---------------------------------------------------

fn pins(ui: &Ui) -> Vec<String> {
    read_pins(ui.prefs.get(&format!("{PINS_KEY}.{}", phone_id(ui))), &home(&roots(ui)))
}

fn change_pins(ui: &mut Ui, change: impl FnOnce(&mut Vec<String>)) {
    let before = pins(ui);
    let mut after = before.clone();
    change(&mut after);
    if after != before {
        let key = format!("{PINS_KEY}.{}", phone_id(ui));
        ui.prefs.set(&key, serde_json::to_string(&after).ok());
    }
}

// ---- what is typed -------------------------------------------------------------

fn searches(ui: &Ui) -> bool {
    ui.has(Feature::FilesSearch) && matches!(place(ui), Place::Folder(_) | Place::Recent)
}

/// The words the whole phone is asked for.
fn asked_for(ui: &Ui) -> Option<String> {
    let words = ui.page::<Files>().query.text.trim();
    (searches(ui) && words.chars().count() >= 2).then(|| words.to_owned())
}

fn looking(ui: &Ui) -> bool {
    asked_for(ui).is_some_and(|words| ui.page::<Files>().search.found.as_ref().is_none_or(|(found, _)| *found != words))
}

fn clear_query(ui: &mut Ui) {
    let page = ui.page_mut::<Files>();
    page.query.clear();
    let timer = page.search.timer.take();
    page.search = Search { round: page.search.round + 1, ..Search::default() };
    if let Some(timer) = timer {
        ui.cancel(timer);
    }
}

/// The words changed, or what they found may have.
fn search(ui: &mut Ui, tx: &mut Tx) {
    let words = asked_for(ui);
    let search = &mut ui.page_mut::<Files>().search;
    search.round += 1;
    let round = search.round;
    if words.is_none() {
        search.found = None;
    }
    if let Some(timer) = search.timer.take() {
        ui.cancel(timer);
    }
    let Some(words) = words else { return };
    let timer = ui.after(tx, SEARCH_WAIT, move |ui, _| {
        ui.request(FilesSearch { q: words.clone(), limit: Some(SEARCH_LIMIT) }, move |ui, _, answer| {
            let search = &mut ui.page_mut::<Files>().search;
            if search.round == round {
                let none = Entries { entries: vec![], truncated: None, failed: None };
                search.found = Some((words, Rc::new(answer.unwrap_or(none))));
            }
        });
    });
    ui.page_mut::<Files>().search.timer = Some(timer);
}

/// Asks the phone again for what is listed.
fn reload(ui: &mut Ui, tx: &mut Tx) {
    match place(ui) {
        Place::Folder(path) => ui.reload(&FilesList { path }),
        Place::Recent => ui.reload(&list::RECENT),
        Place::Trash => ui.reload(&FilesTrashed {}),
        Place::Usage(_) => {}
    }
    if !filter_of(ui.page::<Files>()).is_empty() {
        search(ui, tx);
    }
}

// ---- what is picked ------------------------------------------------------------

/// What the keys of rows and tiles start with.
const CELL: &str = "file:";

fn cell_key(key: &str) -> String {
    format!("{CELL}{key}")
}

/// In the order they are listed.
fn picked(ui: &Ui) -> Vec<Rc<Row>> {
    let selected = &ui.page::<Files>().selected;
    let rows = listed(ui).rows;
    let mut at: Vec<usize> = selected.iter().filter_map(|key| rows.index(key)).collect();
    at.sort_unstable();
    at.into_iter().map(|at| rows.rows[at].clone()).collect()
}

fn entries_of(rows: &[Rc<Row>]) -> Vec<PhoneEntry> {
    rows.iter().map(|row| row.entry.clone()).collect()
}

fn select_only(ui: &mut Ui, key: &str) {
    let page = ui.page_mut::<Files>();
    page.anchor = Some(key.to_owned());
    page.selected = HashSet::from([key.to_owned()]);
}

fn clear_selection(ui: &mut Ui) {
    ui.page_mut::<Files>().selected.clear();
}

fn pick_when_listed(ui: &mut Ui, keys: Vec<String>) {
    let after = listed(ui).rows.version;
    ui.page_mut::<Files>().pick_next = Some(PickNext { keys, after });
}

fn pick_now(ui: &mut Ui, tx: &mut Tx) {
    let rows = listed(ui).rows;
    let page = ui.page_mut::<Files>();
    let Some(next) = page.pick_next.take() else { return };
    let keys: Vec<String> = next.keys.into_iter().filter(|key| rows.index(key).is_some()).collect();
    let Some(first) = keys.first().cloned() else { return };
    page.selected = keys.into_iter().collect();
    page.anchor = Some(first.clone());
    tx.scroll_into_view(cell_key(&first));
}

fn click(ui: &mut Ui, tx: &mut Tx, key: &str, mods: Mods) {
    tx.blur();
    let rows = listed(ui).rows;
    let page = ui.page_mut::<Files>();
    if mods.shift
        && let Some(anchor) = &page.anchor
        && let Some(to) = rows.index(key)
    {
        let from = rows.index(anchor).unwrap_or(0);
        page.selected = rows.rows[from.min(to)..=from.max(to)].iter().map(|row| row.key.clone()).collect();
    } else if mods.cmd || mods.ctrl {
        page.anchor = Some(key.to_owned());
        if !page.selected.remove(key) {
            page.selected.insert(key.to_owned());
        }
    } else {
        select_only(ui, key);
    }
    // The second press of a double one finds the folder there already.
    if let Some(row) = rows.get(key)
        && row.entry.dir
        && matches!(place(ui), Place::Folder(_) | Place::Recent)
    {
        ui.warm(&FilesList { path: row.entry.path.clone() });
    }
}

/// What is fetched before anyone drags it, so the drag can start with it.
fn fetched_early(ui: &Ui, key: &str) -> Option<PhoneItem> {
    let Row { entry, .. } = listed(ui).rows.get(key).cloned()?;
    let early = place(ui) != Place::Trash && !entry.dir && entry.size <= crate::ready::PREFETCH_MAX;
    early.then(|| list::file_item(&entry))
}

// ---- opening -------------------------------------------------------------------

fn open(ui: &mut Ui, tx: &mut Tx, key: &str) {
    let Some(row) = listed(ui).rows.get(key).cloned() else { return };
    match place(ui) {
        Place::Trash => ui.toast(tx, "Put it back to open it"),
        Place::Usage(_) if row.entry.dir => go(ui, tx, Place::Usage(row.entry.path)),
        _ if row.entry.dir => go(ui, tx, Place::Folder(row.entry.path)),
        _ => {
            let of = Viewing::new(key, viewable)
                .on_save(|ui, tx, shown| with_shown(ui, tx, shown, work::save_shown))
                .on_delete(|ui, tx, shown| with_shown(ui, tx, shown, |ui, tx, entry| work::remove(ui, tx, vec![entry])));
            viewer::open(ui, tx, of);
        }
    }
}

fn with_shown(ui: &mut Ui, tx: &mut Tx, shown: &ViewerEntry, then: fn(&mut Ui, &mut Tx, PhoneEntry)) {
    if let PhoneItem::File(entry) = &shown.item {
        then(ui, tx, entry.clone());
    }
}

/// What the viewer steps through: the files of the list, made once for each list.
fn viewable(ui: &Ui) -> Rc<[ViewerEntry]> {
    let rows = listed(ui).rows;
    let mut kept = ui.page::<Files>().viewable.borrow_mut();
    if let Some((of, entries)) = &*kept
        && Rc::ptr_eq(of, &rows)
    {
        return entries.clone();
    }
    let now = calm_logic::time::now();
    let thumbs = manager(ui);
    let files = rows.rows.iter().map(|row| &**row).filter(|row| !row.entry.dir);
    let entries: Rc<[ViewerEntry]> = files
        .map(|Row { key, entry, .. }| ViewerEntry {
            key: key.clone(),
            item: list::file_item(entry),
            preview: calm_logic::items::preview_of(&entry.name, entry.mime.as_deref()),
            detail: format!("{}, {}", parts::date_label(entry.modified, now), calm_logic::format::bytes_label(entry.size)),
            thumb: (thumbs && list::pictured(entry)).then(|| list::thumb_of(entry)),
            size: None,
        })
        .collect();
    *kept = Some((rows, entries.clone()));
    entries
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_step_goes_in_out_or_across() {
        let folder = |path: &str| Place::Folder(path.into());
        assert_eq!(turn_to(&folder("/s"), &folder("/s/DCIM/Camera")), 1.0);
        assert_eq!(turn_to(&folder("/s/DCIM/Camera"), &folder("/s")), -1.0);
        assert_eq!(turn_to(&folder("/s/Music"), &folder("/s/Musical")), 0.0);
        assert_eq!(turn_to(&Place::Recent, &folder("/s")), 0.0);
        assert_eq!(turn_to(&Place::Usage("/s".into()), &Place::Usage("/s/DCIM".into())), 1.0);
    }
}
