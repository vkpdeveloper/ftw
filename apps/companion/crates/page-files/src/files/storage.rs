//! What takes the space on the phone. The phone walks every file for it, so each folder is counted once and kept.

use std::collections::HashMap;
use std::rc::Rc;

use calm_logic::format::bytes_label;
use calm_types::protocol::{PhoneEntry, StorageRoot, StorageUse, UsedEntry};
use calm_types::requests::FilesUsage;
use calm_ui::icons::REFRESH_01;
use calm_ui::kit::Choice;
use calm_ui::{Look, Ui};
use rune::{Color, El, LineCap, Path, Shape, Tx, canvas_with, col, el, row};

use super::Files;

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum UsageTab {
    #[default]
    Folders,
    Files,
}

pub enum UsageLoad {
    Loading,
    Ready(Rc<StorageUse>),
    Failed(String),
}

/// Phone and folder.
type Key = (String, String);

#[derive(Default)]
pub struct Usage {
    counted: HashMap<Key, Rc<StorageUse>>,
    failed: Option<(Key, String)>,
    asking: Option<Key>,
}

fn key(ui: &Ui, path: &str) -> Key {
    (ui.phone().map(|phone| phone.id.clone()).unwrap_or_default(), path.to_owned())
}

impl Usage {
    pub fn load(&self, ui: &Ui, path: &str) -> UsageLoad {
        let key = key(ui, path);
        match (self.counted.get(&key), &self.failed) {
            (Some(of), _) => UsageLoad::Ready(of.clone()),
            (None, Some((failed, msg))) if *failed == key => UsageLoad::Failed(msg.clone()),
            _ => UsageLoad::Loading,
        }
    }

    /// `entries` left for the Trash: every count that held them follows without walking the phone again.
    pub fn removed(&mut self, entries: &[PhoneEntry]) {
        self.counted = std::mem::take(&mut self.counted)
            .into_iter()
            .filter_map(|((phone, folder), of)| without(&folder, &of, entries).map(|left| ((phone, folder), Rc::new(left))))
            .collect();
    }

    /// What was counted no longer holds, and by how much isn't known.
    pub fn forget(&mut self) {
        self.counted.clear();
    }
}

/// Counts a folder again. One count at a time for each.
pub fn count(ui: &mut Ui, path: &str) {
    let key = key(ui, path);
    let usage = &mut ui.page_mut::<Files>().usage;
    if usage.asking.as_ref() == Some(&key) {
        return;
    }
    usage.asking = Some(key.clone());
    usage.counted.remove(&key);
    usage.failed = None;
    ui.request(FilesUsage { path: path.to_owned() }, move |ui, tx, answer| {
        let usage = &mut ui.page_mut::<Files>().usage;
        if usage.asking.as_ref() == Some(&key) {
            usage.asking = None;
        }
        tx.animated();
        match answer {
            Ok(of) => drop(usage.counted.insert(key, Rc::new(of))),
            Err(why) => {
                let msg = if why.msg.is_empty() { "The phone did not answer".into() } else { why.msg };
                usage.failed = Some((key, msg));
            }
        }
    });
}

/// `None` when one of `entries` was in a folder too small to be listed, so its share isn't known.
fn without(folder: &str, of: &StorageUse, entries: &[PhoneEntry]) -> Option<StorageUse> {
    let inside = |path: &str, folder: &str| path.strip_prefix(folder).is_some_and(|rest| rest.starts_with('/'));
    let known = |path: &str| of.items.iter().any(|item| path == item.entry.path || inside(path, &item.entry.path));
    if entries.iter().any(|entry| inside(&entry.path, folder) && !known(&entry.path)) {
        return None;
    }
    let under = |path: &str| entries.iter().any(|entry| path == entry.path || inside(path, &entry.path));
    let mut gone = 0;
    let mut items = Vec::with_capacity(of.items.len());
    for item in &of.items {
        if under(&item.entry.path) {
            gone += item.entry.size;
            continue;
        }
        let left: u64 = entries.iter().filter(|entry| inside(&entry.path, &item.entry.path)).map(|entry| entry.size).sum();
        gone += left;
        let entry = PhoneEntry { size: item.entry.size.saturating_sub(left), ..item.entry.clone() };
        items.push(UsedEntry { entry, files: item.files });
    }
    let biggest = of.biggest.iter().filter(|file| !under(&file.path)).cloned().collect();
    Some(StorageUse { items, biggest, total: of.total.saturating_sub(gone), trash: of.trash + gone, ..of.clone() })
}

/// One stretch of the bar and its name under it.
#[derive(Clone, Debug, PartialEq)]
struct Part {
    name: String,
    size: u64,
    shade: Shade,
}

#[derive(Clone, Copy, Debug, PartialEq)]
enum Shade {
    Ink(f32),
    Trash,
    Striped,
}

/// The biggest folders, the Trash, and apps and Android. A folder's own page has only its folders.
fn parts_of(root: Option<&StorageRoot>, of: &StorageUse) -> (Vec<Part>, u64) {
    const SHADES: [f32; 4] = [0.85, 0.6, 0.45, 0.3];
    let whole = root.map_or(of.total.max(1), |root| root.total.max(1));
    let big = of.items.iter().filter(|item| item.entry.size as f64 > whole as f64 * 0.004).zip(SHADES);
    let mut parts: Vec<Part> =
        big.map(|(item, shade)| Part { name: item.entry.name.clone(), size: item.entry.size, shade: Shade::Ink(shade) }).collect();
    let named: u64 = parts.iter().map(|part| part.size).sum();
    parts.push(Part { name: "Other files".into(), size: of.total.saturating_sub(named), shade: Shade::Ink(0.2) });
    if let Some(root) = root {
        // Only right for a full count: what a short one missed would be put down to apps.
        let system = if of.partial == Some(true) { 0 } else { root.total.saturating_sub(root.free + of.total + of.trash) };
        parts.push(Part { name: "Trash".into(), size: of.trash, shade: Shade::Trash });
        parts.push(Part { name: "Apps and Android".into(), size: system, shade: Shade::Striped });
    }
    parts.retain(|part| part.size > 0);
    (parts, whole)
}

fn shaded(look: Look, el: El, shade: Shade) -> El {
    match shade {
        Shade::Ink(alpha) => el.fill(look.ink_at(alpha)),
        Shade::Trash => el.fill(Color::srgb(0xff6b5e).alpha(0.8)),
        Shade::Striped => {
            let ink = look.ink_at(0.34);
            // Two points of ink in every five, leaning as CSS's 135 degrees does.
            let stripes = canvas_with(move |[w, h], _| {
                let step = 5.0 * std::f32::consts::SQRT_2;
                let count = ((w + h) / step).ceil() as usize + 1;
                (0..count).fold(Shape::new(), |shape, i| {
                    let x = i as f32 * step + 1.0;
                    shape.stroke_path(&Path::new().move_to([x, 0.0]).line_to([x - h, h]), 2.0, LineCap::Butt, ink)
                })
            });
            el.child(stripes.pin(Some(0.0), Some(0.0), Some(0.0), Some(0.0)).a11y_hidden())
        }
    }
}

/// The bar over the list, and what its parts are.
pub fn head(ui: &Ui, look: Look, root: Option<&StorageRoot>, of: &StorageUse, path: &str) -> El {
    let (parts, whole) = parts_of(root, of);
    let used = root.map_or(of.total, |root| root.total.saturating_sub(root.free));
    let mut words = match root {
        Some(root) => format!("used of {}, {} free", bytes_label(root.total), bytes_label(root.free)),
        None => "in this folder".into(),
    };
    if of.partial == Some(true) {
        words.push_str(". The phone ran out of time, so there is more than this");
    }
    let tabs = look.segmented(
        "usage-tab",
        "Show",
        ui.page::<Files>().usage_tab,
        [Choice::new(UsageTab::Folders, "Folders"), Choice::new(UsageTab::Files, "Biggest files")],
        |ui, _, tab| ui.page_mut::<Files>().usage_tab = tab,
    );
    let again = path.to_owned();
    let top = row()
        .w_full()
        .gap(16.0)
        .pb(16.0)
        .center_y()
        .justify_between()
        .child(
            col().min_w(0.0).shrink().child(look.display(26.0, bytes_label(used))).child(look.words(12.5, words).color(look.muted).pt(2.0)),
        )
        .child(
            row().gap(8.0).center_y().child(el().w(230.0).child(tabs.w_full())).child(
                look.round_button(&REFRESH_01, "Count again", 36.0)
                    .key("usage-again")
                    .on_press(move |ui: &mut Ui, _: &mut Tx| count(ui, &again)),
            ),
        );
    let spoken: Vec<_> = parts.iter().map(|part| format!("{} {}", part.name, bytes_label(part.size))).collect();
    let bar = row()
        .key("usage-bar")
        .w_full()
        .h(12.0)
        .gap(2.0)
        .radius(6.0)
        .clip_rounded(6.0)
        .fill(look.ink_at(0.07))
        .role("img")
        .label(spoken.join(", "))
        .children(parts.iter().map(|part| {
            let piece =
                el().key(format!("part-{}", part.name)).h_full().min_w(3.0).w_frac(part.size as f32 / whole as f32).shrink().clip_soft(0.0);
            shaded(look, piece, part.shade).help(format!("{}, {}", part.name, bytes_label(part.size)))
        }));
    let legend = row().w_full().flex_wrap().gaps(6.0, 20.0).pt(12.0).children(parts.iter().map(|part| {
        row()
            .gap(8.0)
            .center_y()
            .child(shaded(look, el().size(10.0, 10.0).radius(5.0).clip_rounded(5.0), part.shade))
            .child(look.text(12.0, part.name.clone()))
            .child(look.text(12.0, bytes_label(part.size)).color(look.muted))
    }));
    col().key("usage-head").w_full().px(12.0).py(16.0).child(top).child(bar).child(legend)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn file(path: &str, size: u64) -> PhoneEntry {
        let name = path.rsplit('/').next().unwrap().to_owned();
        PhoneEntry { name, path: path.into(), dir: false, size, modified: 0, mime: None, added: None }
    }

    fn used() -> StorageUse {
        let item = |path, size| UsedEntry { entry: PhoneEntry { dir: true, ..file(path, size) }, files: 1 };
        StorageUse {
            path: "/s".into(),
            total: 100,
            items: vec![item("/s/DCIM", 60), item("/s/Music", 40)],
            biggest: vec![file("/s/DCIM/a.mp4", 30), file("/s/Music/b.mp3", 9)],
            trash: 5,
            partial: None,
        }
    }

    #[test]
    fn what_went_to_the_trash_leaves_the_count_and_an_unknown_folder_needs_a_new_one() {
        let left = without("/s", &used(), &[file("/s/DCIM/a.mp4", 30), PhoneEntry { dir: true, ..file("/s/Music", 0) }]).unwrap();
        assert_eq!((left.total, left.trash), (30, 75));
        assert_eq!(left.items.iter().map(|item| (item.entry.name.as_str(), item.entry.size)).collect::<Vec<_>>(), [("DCIM", 30)]);
        assert!(left.biggest.is_empty());
        assert_eq!(without("/s", &used(), &[file("/s/Tiny/x", 1)]), None);
        assert_eq!(without("/other", &used(), &[file("/s/Tiny/x", 1)]), Some(used()));
    }

    #[test]
    fn the_bar_puts_the_rest_down_to_apps_only_after_a_full_count() {
        let root = StorageRoot { path: "/s".into(), name: "Internal storage".into(), free: 50, total: 200 };
        let names = |root: Option<&StorageRoot>, of: &StorageUse| {
            parts_of(root, of).0.into_iter().map(|part| (part.name, part.size)).collect::<Vec<_>>()
        };
        let part = |name: &str, size| (name.to_owned(), size);
        assert_eq!(names(Some(&root), &used()), [part("DCIM", 60), part("Music", 40), part("Trash", 5), part("Apps and Android", 45)]);
        let short = StorageUse { partial: Some(true), ..used() };
        assert_eq!(names(Some(&root), &short), [part("DCIM", 60), part("Music", 40), part("Trash", 5)]);
        assert_eq!(names(None, &used()), [part("DCIM", 60), part("Music", 40)]);
    }
}
