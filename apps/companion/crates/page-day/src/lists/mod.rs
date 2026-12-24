//! Lists: the phone's tasks, spends, habits and notes, changed from here.

mod common;
mod habits;
mod notes;
mod spends;
mod tasks;

use std::collections::BTreeMap;
use std::sync::Arc;
use std::time::Duration;

use calm_types::bridge::SyncedList;
use calm_types::protocol::{Feature, SyncKind};
use calm_types::{PushEvent, Snapshot, View, WindowKind};
use calm_ui::kit::{Choice, Skeleton};
use calm_ui::shell::PageSpec;
use calm_ui::{Look, Page, Ui, motion, now};
use rune::{Cx, El, Tx, col, el};

use common::Overlay;

pub const PAGE: PageSpec = PageSpec::new(View::Lists, view);

const KINDS: [(SyncKind, &str); 4] =
    [(SyncKind::Tasks, "Tasks"), (SyncKind::Spends, "Spending"), (SyncKind::Habits, "Habits"), (SyncKind::Notes, "Notes")];

/// The phone's own switch for this computer, Settings > Computers > (this computer).
const LISTS_OFF: &str = "To see lists here, turn on Tasks, notes, habits and spends for this computer in CalmOS on the phone: Settings > Computers, then tap this computer.";

pub struct Lists {
    /// The tab last looked at, kept while the app runs.
    kind: SyncKind,
    /// What was changed here and the phone's lists do not say yet. Kept when the page is left, as the phone may
    /// still be answering.
    changes: BTreeMap<SyncKind, Overlay>,
    open: Open,
}

/// What is open and typed on the tab. It starts over with each visit.
#[derive(Default)]
struct Open {
    /// The first rows are on screen: they came in one after another, and any that join later come in at once.
    settled: bool,
    tasks: tasks::Tasks,
    habits: habits::Habits,
    spends: spends::Spends,
    notes: notes::Notes,
}

impl Default for Lists {
    fn default() -> Self {
        Self { kind: SyncKind::Tasks, changes: BTreeMap::new(), open: Open::default() }
    }
}

impl Page for Lists {
    fn on_push(ui: &mut Ui, _: WindowKind, event: &PushEvent, _: &mut Tx) {
        if let PushEvent::ListShow(kind) = event {
            show(ui, *kind);
        }
    }

    fn on_state(ui: &mut Ui, before: &Snapshot, tx: &mut Tx) {
        let list = |snap: &Snapshot, kind| snap.phone.as_ref().and_then(|phone| phone.sync.get(&kind).cloned());
        for (kind, _) in KINDS {
            let (old, new) = (list(before, kind), list(&ui.snap, kind));
            if old.as_ref().map(Arc::as_ptr) == new.as_ref().map(Arc::as_ptr) {
                continue;
            }
            if let Some(changes) = page(ui).changes.get_mut(&kind) {
                changes.settle(new.as_ref().map_or(&[], |list| &list.items));
            }
            if ui.view == View::Lists {
                tx.animated();
            }
        }
    }
}

fn page(ui: &mut Ui) -> &mut Lists {
    ui.page_mut::<Lists>()
}

fn show(ui: &mut Ui, kind: SyncKind) {
    if page(ui).kind != kind {
        page(ui).kind = kind;
        page(ui).open = Open::default();
    }
}

/// What a tab draws from.
#[derive(Clone, Copy)]
struct Tab<'a> {
    look: Look,
    lists: &'a Lists,
    /// The phone takes changes from here now.
    editable: bool,
}

impl Tab<'_> {
    /// The row's place in the wave a list opens with; none for one that joins later.
    fn wave(&self, index: usize) -> usize {
        if self.lists.open.settled { 0 } else { index }
    }
}

fn view(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    let look = ui.look(cx);
    // Task days and "today" turn over while the page is open.
    now(cx, Some(Duration::from_secs(60)));
    let lists = ui.page::<Lists>();
    let kind = lists.kind;
    let connected = ui.connected();
    let tab = Tab { look, lists, editable: ui.has(Feature::Sync) };
    let shared = |kind| ui.phone().and_then(|phone| phone.sync.get(&kind)).map(|list: &Arc<SyncedList>| list.items.as_slice());
    let body = match shared(kind) {
        None if connected && !tab.editable => vec![look.empty("Lists are off on the phone", LISTS_OFF, None)],
        None if connected => vec![look.skeleton(Skeleton::Rows, 6)],
        None => vec![look.empty("Nothing saved here yet", "Lists show here after the phone connects once.", None)],
        Some(items) => {
            let list = match kind {
                SyncKind::Tasks => tasks::view(tab, cx, items, shared(SyncKind::Habits).unwrap_or_default()),
                SyncKind::Spends => spends::view(tab, cx, items),
                SyncKind::Habits => habits::view(tab, items),
                SyncKind::Notes => notes::view(tab, items),
            };
            vec![col().key("list").w_full().children(list).on_mount(|ui: &mut Ui, tx| {
                page(ui).open.settled = true;
                tx.live_only();
            })]
        }
    };
    let off = connected && !tab.editable && shared(kind).is_some();
    let kinds =
        look.segmented("list-kinds", "List", kind, KINDS.map(|(kind, label)| Choice::new(kind, label)), |ui, _, kind| show(ui, kind));
    let content = [
        look.away_note(ui, cx),
        Some(el().w_full().pt(4.0).pb(8.0).child(kinds.w_full())),
        off.then(|| el().w_full().px(6.0).pt(8.0).pb(4.0).child(look.words(13.0, LISTS_OFF).color(look.muted))),
        Some(motion::rise(col().key(format!("tab-{}", kind.as_str())).w_full().children(body), 6.0)),
    ];
    look.page("Lists", None, content.into_iter().flatten()).on_unmount(|ui: &mut Ui, tx| {
        page(ui).open = Open::default();
        tx.live_only();
    })
}
