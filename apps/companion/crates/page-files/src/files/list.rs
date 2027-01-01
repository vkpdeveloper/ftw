//! What Files lists: the phone's answer for the place that is open, sorted and filtered, with what a search found
//! elsewhere on the phone under it. Sorted once for each answer and order, and filtered once for each filter, as a folder
//! can hold 10,000 files.

use std::cell::RefCell;
use std::cmp::Ordering;
use std::collections::HashMap;
use std::ops::Range;
use std::rc::Rc;

use calm_logic::filenav::{Place, folder_label};
use calm_logic::textmatch::{by_name, fold};
use calm_types::Millis;
use calm_types::bridge::{ImageId, PhoneItem, Refused};
use calm_types::protocol::{PhoneEntry, StorageRoot, StorageUse};
use calm_types::requests::{Entries, FilesList, FilesRecent, FilesTrashed, Listing, Trashed};
use calm_ui::{Load, Ui};

use super::storage::{UsageLoad, UsageTab};
use super::{Files, place, roots};

pub const RECENT: FilesRecent = FilesRecent { limit: Some(100) };

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SortKey {
    Name,
    When,
    Size,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Sort {
    pub key: SortKey,
    pub desc: bool,
}

impl Sort {
    /// The same heading again turns the order round.
    pub fn press(self, key: SortKey) -> Self {
        if self.key == key { Self { key, desc: !self.desc } } else { Self { key, desc: key != SortKey::Name } }
    }
}

/// How each kind of place is sorted: it keeps its own order.
#[derive(Clone, Copy, Debug)]
pub struct Sorts([Sort; 4]);

impl Default for Sorts {
    fn default() -> Self {
        let newest = Sort { key: SortKey::When, desc: true };
        Self([Sort { key: SortKey::Name, desc: false }, newest, newest, Sort { key: SortKey::Size, desc: true }])
    }
}

impl Sorts {
    fn at(place: &Place) -> usize {
        match place {
            Place::Folder(_) => 0,
            Place::Recent => 1,
            Place::Trash => 2,
            Place::Usage(_) => 3,
        }
    }

    pub fn of(&self, place: &Place) -> Sort {
        self.0[Self::at(place)]
    }

    pub fn press(&mut self, place: &Place, key: SortKey) {
        let sort = &mut self.0[Self::at(place)];
        *sort = sort.press(key);
    }
}

#[derive(Clone, Debug, PartialEq)]
pub struct Row {
    /// Its path, or its id in the Trash, where two can share a path.
    pub key: String,
    pub entry: PhoneEntry,
    /// The list holds more than one folder's, so the row says which it is in.
    pub away: bool,
    /// When it changed, came or was deleted.
    pub time: Millis,
    /// Its part of the biggest one's size, drawn in the middle column instead.
    pub share: Option<f32>,
}

#[derive(Debug, Default)]
pub struct Rows {
    pub rows: Vec<Rc<Row>>,
    /// Which rows sit under which title.
    pub sections: Vec<(Option<String>, Range<usize>)>,
    at: HashMap<String, usize>,
    /// Tells this list from the ones before it.
    pub version: u64,
}

impl Rows {
    pub fn index(&self, key: &str) -> Option<usize> {
        self.at.get(key).copied()
    }

    pub fn get(&self, key: &str) -> Option<&Row> {
        self.index(key).map(|at| &*self.rows[at])
    }

    fn new(version: u64, here: Vec<Rc<Row>>, titles: Option<(String, Vec<Rc<Row>>)>) -> Self {
        let mut made = Self { rows: here, version, ..Self::default() };
        let count = made.rows.len();
        match titles {
            None => made.sections.push((None, 0..count)),
            Some((title, elsewhere)) => {
                if count > 0 {
                    made.sections.push((Some(title), 0..count));
                }
                if !elsewhere.is_empty() {
                    let title = if count > 0 { "Elsewhere on the phone" } else { "On the phone" };
                    made.sections.push((Some(title.into()), count..count + elsewhere.len()));
                    made.rows.extend(elsewhere);
                }
            }
        }
        made.at = made.rows.iter().enumerate().map(|(at, row)| (row.key.clone(), at)).collect();
        made
    }
}

#[derive(Clone, Debug, PartialEq)]
pub enum State {
    Loading,
    Failed(Refused),
    Ready,
}

/// The list as it is drawn now.
#[derive(Clone, Debug)]
pub struct Listed {
    /// The place the rows are of: the last one's stay up while the next loads.
    pub at: Place,
    pub state: State,
    /// What the last place listed stays up, dimmed, while one with nothing cached loads.
    pub stale: bool,
    pub rows: Rc<Rows>,
}

/// The answer the rows are made from.
#[derive(Clone)]
enum Source {
    Folder(Rc<Listing>),
    Recent(Rc<Entries>),
    Trash(Rc<Trashed>),
    Usage(Rc<StorageUse>, UsageTab),
}

impl Source {
    fn same(&self, other: &Self) -> bool {
        match (self, other) {
            (Self::Folder(a), Self::Folder(b)) => Rc::ptr_eq(a, b),
            (Self::Recent(a), Self::Recent(b)) => Rc::ptr_eq(a, b),
            (Self::Trash(a), Self::Trash(b)) => Rc::ptr_eq(a, b),
            (Self::Usage(a, tab), Self::Usage(b, other)) => tab == other && Rc::ptr_eq(a, b),
            _ => false,
        }
    }

    fn rows(&self) -> Vec<Row> {
        let row = |entry: &PhoneEntry, away| Row {
            key: entry.path.clone(),
            time: entry.added.unwrap_or(entry.modified),
            away,
            share: None,
            entry: entry.clone(),
        };
        match self {
            Self::Folder(list) => list.entries.iter().map(|entry| row(entry, false)).collect(),
            Self::Recent(list) => list.entries.iter().map(|entry| row(entry, true)).collect(),
            Self::Trash(list) => {
                let gone =
                    |item: &calm_types::protocol::TrashedEntry| Row { key: item.id.clone(), time: item.deleted, ..row(&item.entry, true) };
                list.items.iter().map(gone).collect()
            }
            Self::Usage(of, tab) => {
                let mut rows: Vec<Row> = match tab {
                    UsageTab::Folders => of.items.iter().map(|item| row(&item.entry, false)).collect(),
                    UsageTab::Files => of.biggest.iter().map(|entry| row(entry, true)).collect(),
                };
                let biggest = rows.iter().map(|row| row.entry.size).max().unwrap_or(1).max(1) as f32;
                for row in &mut rows {
                    row.share = Some(row.entry.size as f32 / biggest);
                }
                rows
            }
        }
    }

    /// Hidden files stay out of the way, but they take space like any other, and from the Trash they can still be put back.
    fn shows(&self, entry: &PhoneEntry) -> bool {
        match self {
            Self::Usage(..) => entry.size > 0,
            Self::Trash(_) => true,
            _ => !entry.name.starts_with('.'),
        }
    }
}

/// What the rows were last made from, and them.
struct Made {
    source: Source,
    sort: Sort,
    /// Sorted and not filtered, for the next letter typed.
    all: Vec<Rc<Row>>,
    filter: String,
    found: Option<Rc<Entries>>,
    rows: Rc<Rows>,
}

#[derive(Default)]
pub struct Lists {
    made: Option<Made>,
    /// What the last frame drew: what a press or a key works on.
    now: Option<Listed>,
    count: u64,
}

pub fn filter_of(page: &Files) -> String {
    page.query.text.trim().to_lowercase()
}

/// The list the person sees, for handlers. A frame has always run before one.
pub fn listed(ui: &Ui) -> Listed {
    let now = ui.page::<Files>().lists.borrow().now.clone();
    now.unwrap_or_else(|| Listed { at: place(ui), state: State::Loading, stale: false, rows: Rc::default() })
}

/// Reads the phone's answer and makes the rows, for the view.
pub fn read(ui: &Ui) -> Listed {
    let page = ui.page::<Files>();
    let at = place(ui);
    let asked = match &at {
        Place::Folder(path) => source(ui.query(&FilesList { path: path.clone() }), Source::Folder),
        Place::Recent => source(ui.query(&RECENT), Source::Recent),
        Place::Trash => source(ui.query(&FilesTrashed {}), Source::Trash),
        Place::Usage(path) => match page.usage.load(ui, path) {
            UsageLoad::Ready(of) => Ok(Some(Source::Usage(of, page.usage_tab))),
            UsageLoad::Failed(msg) => Err(Refused { code: "failed".into(), msg }),
            UsageLoad::Loading => Ok(None),
        },
    };
    let mut lists = page.lists.borrow_mut();
    let now = match asked {
        // Adding up a phone takes a while, and another place's rows under it would read as its answer.
        Ok(None) => match lists.now.take().filter(|_| !matches!(at, Place::Usage(_))) {
            Some(last) if last.state != State::Loading => Listed { stale: true, ..last },
            _ => Listed { at, state: State::Loading, stale: false, rows: Rc::default() },
        },
        Err(why) => Listed { at, state: State::Failed(why), stale: false, rows: Rc::default() },
        Ok(Some(source)) => {
            let filter = filter_of(page);
            let found = page.search.found.as_ref().filter(|_| !filter.is_empty()).map(|(_, found)| found.clone());
            let sort = page.sorts.of(&at);
            let rows = lists.rows(source, filter, sort, found, &at, &roots(ui));
            Listed { at, state: State::Ready, stale: false, rows }
        }
    };
    lists.now = Some(now.clone());
    now
}

fn source<T>(load: Load<T>, of: fn(Rc<T>) -> Source) -> Result<Option<Source>, Refused> {
    match load {
        Load::Loading => Ok(None),
        Load::Ready(data) => Ok(Some(of(data))),
        Load::Failed(why) => Err(why),
    }
}

impl Lists {
    fn rows(
        &mut self,
        source: Source,
        filter: String,
        sort: Sort,
        found: Option<Rc<Entries>>,
        at: &Place,
        roots: &[StorageRoot],
    ) -> Rc<Rows> {
        let same_found = |of: &Option<Rc<Entries>>| match (of, &found) {
            (Some(a), Some(b)) => Rc::ptr_eq(a, b),
            (a, b) => a.is_none() && b.is_none(),
        };
        if let Some(made) = &self.made
            && made.source.same(&source)
            && made.filter == filter
            && made.sort == sort
            && same_found(&made.found)
        {
            return made.rows.clone();
        }
        let all: Vec<Rc<Row>> = match self.made.take() {
            Some(made) if made.source.same(&source) && made.sort == sort => made.all,
            _ => {
                let rows = source.rows().into_iter().filter(|row| source.shows(&row.entry));
                sorted(rows, sort, at).into_iter().map(Rc::new).collect()
            }
        };
        let here: Vec<Rc<Row>> = all.iter().filter(|row| row.entry.name.to_lowercase().contains(&filter)).cloned().collect();
        let elsewhere = found.as_ref().map(|found| {
            let shown: std::collections::HashSet<&str> = here.iter().map(|row| row.key.as_str()).collect();
            let others = found.entries.iter().filter(|entry| !shown.contains(entry.path.as_str()));
            let row = |entry: &PhoneEntry| {
                Rc::new(Row {
                    key: entry.path.clone(),
                    time: entry.added.unwrap_or(entry.modified),
                    away: true,
                    share: None,
                    entry: entry.clone(),
                })
            };
            let title = if let Place::Folder(path) = at { format!("In {}", folder_label(roots, path)) } else { "Recent".into() };
            (title, others.map(row).collect())
        });
        self.count += 1;
        let rows = Rc::new(Rows::new(self.count, here, elsewhere));
        self.made = Some(Made { source, sort, all, filter, found, rows: rows.clone() });
        rows
    }
}

fn sorted(rows: impl Iterator<Item = Row>, sort: Sort, at: &Place) -> Vec<Row> {
    let folders_first = matches!(at, Place::Folder(_));
    let mut keyed: Vec<(String, Row)> =
        rows.map(|row| (if sort.key == SortKey::Name { fold(&row.entry.name) } else { String::new() }, row)).collect();
    keyed.sort_by(|(a_name, a), (b_name, b)| {
        let kind = if folders_first { b.entry.dir.cmp(&a.entry.dir) } else { Ordering::Equal };
        let by = match sort.key {
            SortKey::Name => natural(a_name, b_name),
            SortKey::When => a.time.cmp(&b.time),
            SortKey::Size => a.entry.size.cmp(&b.entry.size),
        };
        kind.then(if sort.desc { by.reverse() } else { by }).then_with(|| by_name(&a.entry.name, &b.entry.name))
    });
    keyed.into_iter().map(|(_, row)| row).collect()
}

/// Names in the order a person counts: "photo 2" before "photo 10". Marks come before digits, digits before letters.
fn natural(a: &str, b: &str) -> Ordering {
    let class = |c: char| if c.is_ascii_digit() { 1 } else { u8::from(c.is_alphanumeric()) * 2 };
    let (mut a, mut b) = (a, b);
    loop {
        let (x, y) = match (a.chars().next(), b.chars().next()) {
            (Some(x), Some(y)) => (x, y),
            (x, y) => return x.is_some().cmp(&y.is_some()),
        };
        let order = if x.is_ascii_digit() && y.is_ascii_digit() {
            let number = |text: &str| text.find(|c: char| !c.is_ascii_digit()).unwrap_or(text.len());
            let (n, m) = (number(a), number(b));
            let (p, q) = (a[..n].trim_start_matches('0'), b[..m].trim_start_matches('0'));
            (a, b) = (&a[n..], &b[m..]);
            p.len().cmp(&q.len()).then_with(|| p.cmp(q))
        } else {
            (a, b) = (&a[x.len_utf8()..], &b[y.len_utf8()..]);
            class(x).cmp(&class(y)).then(x.cmp(&y))
        };
        if order != Ordering::Equal {
            return order;
        }
    }
}

pub fn file_item(entry: &PhoneEntry) -> PhoneItem {
    PhoneItem::File(entry.clone())
}

/// Whether the phone can draw a small picture of it.
pub fn pictured(entry: &PhoneEntry) -> bool {
    !entry.dir && entry.mime.as_deref().is_some_and(|mime| mime.starts_with("image/") || mime.starts_with("video/"))
}

pub fn thumb_of(entry: &PhoneEntry) -> ImageId {
    ImageId::FileThumb { path: entry.path.clone(), size: entry.size, modified: entry.modified }
}

pub type ListsCell = RefCell<Lists>;

#[cfg(test)]
mod tests {
    use super::*;

    fn row(name: &str, dir: bool, size: u64, time: Millis) -> Row {
        let entry = PhoneEntry { name: name.into(), path: format!("/s/{name}"), dir, size, modified: time, mime: None, added: None };
        Row { key: entry.path.clone(), entry, away: false, time, share: None }
    }

    #[test]
    fn names_sort_as_a_person_counts() {
        for (a, b) in [("img 2", "img 10"), ("img 002", "img 10"), ("a", "a1"), ("_x", "1"), ("9", "a"), ("a2b", "a10a")] {
            assert_eq!(natural(a, b), Ordering::Less, "{a} before {b}");
            assert_eq!(natural(b, a), Ordering::Greater, "{b} after {a}");
        }
        assert_eq!(natural("a01", "a1"), Ordering::Equal);
    }

    #[test]
    fn folders_come_first_only_in_a_folder_and_whichever_way_it_is_sorted() {
        let rows = || [row("b10", false, 5, 1), row("Zed", true, 0, 9), row("b2", false, 5, 3), row("Ämne", true, 0, 2)].into_iter();
        let names = |sort, at: &Place| sorted(rows(), sort, at).into_iter().map(|row| row.entry.name).collect::<Vec<_>>();
        let folder = Place::Folder("/s".into());
        assert_eq!(names(Sort { key: SortKey::Name, desc: false }, &folder), ["Ämne", "Zed", "b2", "b10"]);
        assert_eq!(names(Sort { key: SortKey::Name, desc: true }, &folder), ["Zed", "Ämne", "b10", "b2"]);
        // The same size: by name, whichever way.
        assert_eq!(names(Sort { key: SortKey::Size, desc: true }, &folder), ["Ämne", "Zed", "b10", "b2"]);
        assert_eq!(names(Sort { key: SortKey::When, desc: true }, &Place::Recent), ["Zed", "b2", "Ämne", "b10"]);
    }

    #[test]
    fn typing_a_filter_picks_from_the_sorted_list() {
        let entries = ["b10.txt", "b2.txt", "Zed", "a.txt", ".b"].map(|name| row(name, name == "Zed", 1, 1).entry).into();
        let source = Source::Folder(Rc::new(Listing { path: "/s".into(), entries }));
        let (at, mut lists) = (Place::Folder("/s".into()), Lists::default());
        let sort = Sorts::default().of(&at);
        let mut typed = |filter: &str, sort| lists.rows(source.clone(), filter.into(), sort, None, &at, &[]);
        let names = |rows: &Rows| rows.rows.iter().map(|row| row.entry.name.clone()).collect::<Vec<_>>();
        let all = typed("", sort);
        assert_eq!(names(&all), ["Zed", "a.txt", "b2.txt", "b10.txt"]);
        let some = typed("b", sort);
        assert_eq!(names(&some), ["b2.txt", "b10.txt"]);
        assert_eq!(some.index("/s/b10.txt"), Some(1));
        assert!(Rc::ptr_eq(&some.rows[0], &all.rows[2]), "the same row, not one made again");
        assert_eq!(names(&typed("", sort)), names(&all));
        assert_eq!(names(&typed("b", sort.press(SortKey::Name))), ["b10.txt", "b2.txt"]);
    }

    #[test]
    fn what_a_search_finds_elsewhere_leaves_out_what_is_listed_already() {
        let source = Source::Folder(Rc::new(Listing {
            path: "/s".into(),
            entries: vec![row("note.txt", false, 1, 1).entry, row(".note", false, 1, 1).entry],
        }));
        let found = Entries {
            entries: vec![row("note.txt", false, 1, 1).entry, row("d/old note", false, 1, 1).entry],
            truncated: None,
            failed: None,
        };
        let at = Place::Folder("/s".into());
        let sort = Sorts::default().of(&at);
        let rows = Lists::default().rows(source.clone(), "note".into(), sort, Some(Rc::new(found.clone())), &at, &[]);
        let titles: Vec<_> = rows.sections.iter().map(|(title, rows)| (title.as_deref().unwrap(), rows.clone())).collect();
        assert_eq!(titles[0].1, 0..1);
        assert_eq!(titles[1], ("Elsewhere on the phone", 1..2));
        let rows = Lists::default().rows(source, "old".into(), sort, Some(Rc::new(found)), &at, &[]);
        assert_eq!(rows.sections[0].0.as_deref(), Some("On the phone"));
    }
}
