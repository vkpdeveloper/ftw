//! History, the second tab of Notifications: every notification that reached this computer, kept here only, with a
//! search that forgives typos and half-typed words.

mod entry;
mod view;

use std::collections::{HashMap, HashSet};
use std::rc::Rc;
use std::time::Duration;

use calm_types::bridge::{HistoryItem, HistoryPage, HistoryQuery, HistoryStats};
use calm_types::{Action, PushEvent, View, WindowKind};
use calm_ui::kit::FIND;
use calm_ui::{Page, TimerId, Ui};
use rune::{TextEdit, Tx};

use self::entry::Line;
use crate::notifications::showing_history;

pub use self::view::view;

/// How many notifications are asked for at a time.
const PAGE: usize = 60;
/// The most asked for again when something changed.
const AGAIN: usize = 200;
/// Typing waits this long before it searches, so a word typed fast is one search.
const DEBOUNCE: Duration = Duration::from_millis(70);
/// While the history is still being read after a start, it is looked at again this often.
const READING: Duration = Duration::from_millis(400);
/// How long a new page has to take its place before it is known whether the end is still near.
const PLACED: Duration = Duration::from_millis(80);
/// Set once History has said how long it keeps things, so it says so only on the first visit.
const TOLD_KEY: &str = "calmos.historyKeptTold";

#[derive(Default)]
pub struct History {
    /// The search and filter, kept while the page is left and opened again.
    text: TextEdit,
    pkg: String,
    phone: String,
    page: Option<HistoryPage>,
    lines: Rc<Vec<Line>>,
    /// Goes up with every new `lines`.
    version: u32,
    stats: Option<HistoryStats>,
    /// The next page is on its way.
    more: bool,
    near_end: bool,
    /// A page just came, and is not in its place yet.
    placing: Option<TimerId>,
    /// Counts searches, so an answer to an older one is dropped.
    asked: u32,
    waits: Option<TimerId>,
    looks: Option<TimerId>,
    forgetting: bool,
    /// Says how long things are kept, until the page is left.
    note: bool,
    /// Entries that show all of their text, and the whole of one that came cut short.
    open: HashSet<String>,
    whole: HashMap<String, HistoryItem>,
    /// Entries whose text does not fit.
    clipped: HashSet<String>,
}

impl Page for History {}

fn page(ui: &mut Ui) -> &mut History {
    ui.page_mut::<History>()
}

impl History {
    fn query(&self, offset: usize, limit: usize) -> HistoryQuery {
        let some = |words: &String| Some(words.clone()).filter(|words| !words.is_empty());
        HistoryQuery {
            text: self.text.text.clone(),
            pkg: some(&self.pkg),
            phone_id: some(&self.phone),
            offset: Some(offset),
            limit: Some(limit),
        }
    }

    fn take(&mut self, answer: HistoryPage) {
        let ids: HashSet<&str> = answer.items.iter().map(|item| item.id.as_str()).collect();
        self.open.retain(|id| ids.contains(id.as_str()));
        self.whole.retain(|id, _| ids.contains(id.as_str()));
        self.clipped.retain(|id| ids.contains(id.as_str()));
        self.lines = Rc::new(entry::lines(&answer.items, calm_logic::time::now()));
        self.version += 1;
        self.page = Some(answer);
    }
}

/// Starts the next History page on a search: a notification picked elsewhere that the phone no longer shows.
pub fn search_for(ui: &mut Ui, text: &str) {
    let page = page(ui);
    page.text = TextEdit::new(text);
    page.pkg.clear();
    page.phone.clear();
}

/// Something came in, or was deleted: the same view again, as far as it was scrolled.
pub fn on_push(ui: &mut Ui, event: &PushEvent, _: &mut Tx) {
    if matches!(event, PushEvent::History) && ui.view == View::Notifications && showing_history(ui) {
        let shown = page(ui).page.as_ref().map_or(0, |page| page.items.len());
        run(ui, shown.clamp(PAGE, AGAIN), true);
        refresh_stats(ui);
    }
}

fn opened(ui: &mut Ui, tx: &mut Tx) {
    if ui.prefs.get(TOLD_KEY) != Some("1") {
        ui.prefs.set(TOLD_KEY, Some("1".into()));
        page(ui).note = true;
    }
    run(ui, PAGE, false);
    refresh_stats(ui);
    tx.focus_when_shown(FIND, false);
    tx.animated();
}

fn left(ui: &mut Ui, tx: &mut Tx) {
    let page = page(ui);
    let timers = [page.waits.take(), page.looks.take(), page.placing.take()];
    // What it showed is there at once the next time, until the new answer comes.
    *page = History {
        text: TextEdit::new(page.text.text.as_str()),
        pkg: std::mem::take(&mut page.pkg),
        phone: std::mem::take(&mut page.phone),
        page: page.page.take(),
        lines: page.lines.clone(),
        version: page.version,
        stats: page.stats.take(),
        asked: page.asked + 1,
        ..History::default()
    };
    for timer in timers.into_iter().flatten() {
        ui.cancel(timer);
    }
    tx.live_only();
}

fn run(ui: &mut Ui, count: usize, arrives: bool) {
    let page = page(ui);
    page.asked += 1;
    page.more = false;
    let (asked, query) = (page.asked, page.query(0, count));
    ui.ask(
        WindowKind::Main,
        |reply| Action::HistorySearch { query, reply },
        move |ui, tx, answer: HistoryPage| {
            if self::page(ui).asked != asked {
                return;
            }
            if arrives {
                tx.animated();
            }
            page_came(ui, tx, answer);
            let cut: Vec<_> = {
                let page = self::page(ui);
                let items = page.page.iter().flat_map(|page| &page.items);
                items.filter(|item| item.cut == Some(true) && page.open.contains(&item.id)).map(|item| item.id.clone()).collect()
            };
            for id in cut {
                ask_whole(ui, id);
            }
        },
    );
}

fn page_came(ui: &mut Ui, tx: &mut Tx, answer: HistoryPage) {
    page(ui).take(answer);
    let timer = ui.after(tx, PLACED, |ui, tx| {
        page(ui).placing = None;
        if page(ui).near_end {
            load_more(ui);
        }
        // "Load more" is dimmed while a page is on its way.
        if !page(ui).more {
            tx.live_only();
        }
    });
    if let Some(was) = page(ui).placing.replace(timer) {
        ui.cancel(was);
    }
}

fn refresh_stats(ui: &mut Ui) {
    ui.ask(
        WindowKind::Main,
        |reply| Action::HistoryStats { reply },
        |ui, tx, stats: HistoryStats| {
            let loading = stats.loading;
            let page = page(ui);
            page.stats = Some(stats);
            let was = page.looks.take();
            if let Some(was) = was {
                ui.cancel(was);
            }
            if loading && ui.view == View::Notifications && showing_history(ui) {
                let timer = ui.after(tx, READING, |ui, _| {
                    self::page(ui).looks = None;
                    refresh_stats(ui);
                    run(ui, PAGE, false);
                });
                self::page(ui).looks = Some(timer);
            }
        },
    );
}

/// The words changed.
fn typed(ui: &mut Ui, tx: &mut Tx) {
    if let Some(was) = page(ui).waits.take() {
        ui.cancel(was);
    }
    if page(ui).text.text.is_empty() {
        return run(ui, PAGE, false);
    }
    let timer = ui.after(tx, DEBOUNCE, |ui, tx| {
        page(ui).waits = None;
        // A search drops the page that was on its way, and "Load more" shows that.
        if !page(ui).more {
            tx.live_only();
        }
        run(ui, PAGE, false);
    });
    page(ui).waits = Some(timer);
}

fn load_more(ui: &mut Ui) {
    let page = page(ui);
    let Some(shown) = page.page.as_ref().filter(|shown| !page.more && shown.items.len() < shown.total) else { return };
    let (asked, query) = (page.asked, page.query(shown.items.len(), PAGE));
    page.more = true;
    ui.ask(
        WindowKind::Main,
        |reply| Action::HistorySearch { query, reply },
        move |ui, tx, next: HistoryPage| {
            let page = self::page(ui);
            if page.asked != asked {
                return;
            }
            page.more = false;
            let Some(mut shown) = page.page.take() else { return };
            let had: HashSet<String> = shown.items.iter().map(|item| item.id.clone()).collect();
            let count = had.len();
            shown.items.extend(next.items.into_iter().filter(|item| !had.contains(&item.id)));
            // Only ones already here came: asking on would go round and round.
            shown.total = if shown.items.len() == count { count } else { next.total };
            page_came(ui, tx, shown);
        },
    );
}

/// The whole entry, when only a part of its text came with the list.
fn ask_whole(ui: &mut Ui, id: String) {
    let text = Some(page(ui).text.text.clone());
    ui.ask(
        WindowKind::Main,
        |reply| Action::HistoryEntry { id, text, reply },
        |ui, _, entry: Option<HistoryItem>| {
            if let Some(entry) = entry {
                page(ui).whole.insert(entry.id.clone(), entry);
            }
        },
    );
}

fn toggle(ui: &mut Ui, tx: &mut Tx, id: &str) {
    let page = page(ui);
    tx.animated();
    if page.open.remove(id) {
        return;
    }
    page.open.insert(id.to_owned());
    let mut items = page.page.iter().flat_map(|page| &page.items);
    if items.any(|item| item.id == id && item.cut == Some(true)) {
        ask_whole(ui, id.to_owned());
    }
}

/// Deletes the picked app's history.
fn forget(ui: &mut Ui) {
    let page = page(ui);
    page.forgetting = false;
    let pkg = page.pkg.clone();
    let app = page.app_name().unwrap_or("that app").to_owned();
    ui.ask(
        WindowKind::Main,
        |reply| Action::HistoryForget { pkg, reply },
        move |ui, tx, ()| {
            self::page(ui).pkg.clear();
            run(ui, PAGE, true);
            refresh_stats(ui);
            ui.toast(tx, format!("Deleted {app}'s history"));
        },
    );
}

impl History {
    fn app_name(&self) -> Option<&str> {
        self.stats.as_ref()?.apps.iter().find(|app| app.pkg == self.pkg).map(|app| app.app_name.as_str())
    }
}
