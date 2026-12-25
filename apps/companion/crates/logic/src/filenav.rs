//! Where Phone files is and has been.

use calm_types::protocol::{PhoneEntry, StorageRoot};

/// A folder, or one of the page's own places. `Usage` is what takes the space in a folder.
#[derive(Clone, Debug, PartialEq, Eq, Hash)]
pub enum Place {
    Folder(String),
    Usage(String),
    Recent,
    Trash,
}

/// Steps kept each way.
const MAX_STEPS: usize = 50;

/// Back and forward, as in a browser. Each step says whether it went anywhere.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Nav {
    at: Place,
    /// The last is the next step, both ways.
    back: Vec<Place>,
    forward: Vec<Place>,
}

impl Nav {
    pub fn new(at: Place) -> Self {
        Self { at, back: vec![], forward: vec![] }
    }

    pub fn at(&self) -> &Place {
        &self.at
    }

    pub fn can_go_back(&self) -> bool {
        !self.back.is_empty()
    }

    pub fn can_go_forward(&self) -> bool {
        !self.forward.is_empty()
    }

    /// What was ahead is gone. Going where it is already changes nothing.
    pub fn go_to(&mut self, to: Place) -> bool {
        if to == self.at {
            return false;
        }
        self.back.push(std::mem::replace(&mut self.at, to));
        if self.back.len() > MAX_STEPS {
            self.back.remove(0);
        }
        self.forward.clear();
        true
    }

    pub fn go_back(&mut self) -> bool {
        let Some(at) = self.back.pop() else { return false };
        self.forward.push(std::mem::replace(&mut self.at, at));
        true
    }

    pub fn go_forward(&mut self) -> bool {
        let Some(at) = self.forward.pop() else { return false };
        self.back.push(std::mem::replace(&mut self.at, at));
        true
    }
}

pub fn parent_of(path: &str) -> &str {
    path.rsplit_once('/').map_or("", |(parent, _)| parent)
}

/// `path` below `folder`: "" for the folder itself, `None` outside it.
fn below<'a>(path: &'a str, folder: &str) -> Option<&'a str> {
    let rest = path.strip_prefix(folder)?;
    if rest.is_empty() { Some(rest) } else { rest.strip_prefix('/') }
}

pub fn root_of<'a>(roots: &'a [StorageRoot], path: &str) -> Option<&'a StorageRoot> {
    roots.iter().find(|r| below(path, &r.path).is_some()).or(roots.first())
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Crumb {
    pub name: String,
    pub path: String,
}

/// The storage's name, then each folder down to `path`. Never empty.
pub fn crumbs_of(roots: &[StorageRoot], path: &str) -> Vec<Crumb> {
    let Some(root) = root_of(roots, path) else {
        return vec![Crumb { name: path.rsplit('/').next().unwrap_or(path).to_owned(), path: path.to_owned() }];
    };
    let mut crumbs = vec![Crumb { name: root.name.clone(), path: root.path.clone() }];
    let mut at = root.path.clone();
    for part in below(path, &root.path).unwrap_or_default().split('/').filter(|part| !part.is_empty()) {
        at = format!("{at}/{part}");
        crumbs.push(Crumb { name: part.to_owned(), path: at.clone() });
    }
    crumbs
}

/// A folder as people read it: "Download", or the storage's name at its top.
pub fn folder_label(roots: &[StorageRoot], path: &str) -> String {
    crumbs_of(roots, path).pop().map(|crumb| crumb.name).unwrap_or_default()
}

/// Where a file sits, for a row away from its own folder: "Download / Trips", the storage's name
/// only at its top or on a card.
pub fn where_label(roots: &[StorageRoot], path: &str) -> String {
    let mut crumbs = crumbs_of(roots, parent_of(path));
    if crumbs.len() > 1 && roots.first().is_some_and(|r| r.path == crumbs[0].path) {
        crumbs.remove(0);
    }
    crumbs.into_iter().map(|crumb| crumb.name).collect::<Vec<_>>().join(" / ")
}

/// Whether `entries` may move into the folder `to`: not into themselves or something inside them,
/// and at least one is somewhere else now.
pub fn can_move_to<'a>(entries: impl IntoIterator<Item = &'a PhoneEntry>, to: &str) -> bool {
    let mut elsewhere = false;
    for entry in entries {
        if entry.path == to || (entry.dir && below(to, &entry.path).is_some()) {
            return false;
        }
        elsewhere |= parent_of(&entry.path) != to;
    }
    elsewhere
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testing::file;

    const PHONE: &str = "/storage/emulated/0";

    fn roots() -> [StorageRoot; 2] {
        [(PHONE, "Internal storage"), ("/storage/1A2B-3C4D", "SD card")].map(|(path, name)| StorageRoot {
            path: path.into(),
            name: name.into(),
            free: 1,
            total: 2,
        })
    }

    fn folder(path: &str) -> Place {
        Place::Folder(path.into())
    }

    #[test]
    fn back_goes_through_where_it_was_and_forward_returns() {
        let mut nav = Nav::new(folder("/a"));
        nav.go_to(folder("/a/b"));
        nav.go_to(Place::Recent);
        let end = nav.clone();
        assert!(nav.go_back() && nav.go_back());
        assert_eq!(nav.at(), &folder("/a"));
        assert!(!nav.go_back());
        assert!(nav.go_forward() && nav.go_forward());
        assert_eq!(nav, end);
        assert!(!nav.go_forward());
    }

    #[test]
    fn going_somewhere_new_drops_what_was_ahead_and_going_nowhere_changes_nothing() {
        let mut nav = Nav::new(folder("/a"));
        nav.go_to(folder("/b"));
        nav.go_back();
        assert!(!nav.go_to(folder("/a")));
        assert!(nav.can_go_forward());
        // The same folder's storage use is another place.
        assert!(nav.go_to(Place::Usage("/a".into())));
        assert!(!nav.can_go_forward() && nav.can_go_back());
    }

    #[test]
    fn crumbs_start_at_the_storage() {
        let names = |path: &str| crumbs_of(&roots(), path).into_iter().map(|c| c.name).collect::<Vec<_>>();
        assert_eq!(names(PHONE), ["Internal storage"]);
        assert_eq!(names(&format!("{PHONE}/DCIM/Camera")), ["Internal storage", "DCIM", "Camera"]);
        let last = crumbs_of(&roots(), "/storage/1A2B-3C4D/Music").pop().unwrap();
        assert_eq!(last, Crumb { name: "Music".into(), path: "/storage/1A2B-3C4D/Music".into() });
        assert_eq!(folder_label(&roots(), PHONE), "Internal storage");
        assert_eq!(folder_label(&[], "/x/Music"), "Music");
    }

    #[test]
    fn where_a_file_sits_leaves_the_phone_storage_out_unless_it_is_all_there_is() {
        assert_eq!(where_label(&roots(), &format!("{PHONE}/Download/Trips/a.jpg")), "Download / Trips");
        assert_eq!(where_label(&roots(), &format!("{PHONE}/a.jpg")), "Internal storage");
        assert_eq!(where_label(&roots(), "/storage/1A2B-3C4D/Music/a.mp3"), "SD card / Music");
    }

    #[test]
    fn nothing_moves_into_itself_below_itself_or_where_it_is_already() {
        let dir = |path: &str| PhoneEntry { dir: true, ..file(path) };
        assert!(!can_move_to(&[dir("/s/a")], "/s/a"));
        assert!(!can_move_to(&[dir("/s/a")], "/s/a/b/c"));
        assert!(can_move_to(&[dir("/s/a")], "/s/ab"));
        assert!(!can_move_to(&[file("/s/x"), file("/s/y")], "/s"));
        assert!(can_move_to(&[file("/s/x"), file("/s/d/y")], "/s"));
        assert!(!can_move_to(&[], "/s"));
    }
}
