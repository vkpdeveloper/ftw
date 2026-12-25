//! A file on its way to a folder that already has its name: what the page asks (Replace, Keep both
//! or Skip) and what each answer means for the files.

use std::collections::HashMap;

use calm_types::bridge::{Named, NamedAt};
use calm_types::protocol::PhoneEntry;
use unicode_normalization::UnicodeNormalization;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ClashPick {
    Replace,
    Keep,
    Skip,
}

/// Something with a file name, as the question shows it. A folder's size is not known, and 0.
pub trait AsNamed {
    fn named(&self) -> Named;
}

impl AsNamed for Named {
    fn named(&self) -> Named {
        self.clone()
    }
}

impl AsNamed for NamedAt {
    fn named(&self) -> Named {
        self.named.clone()
    }
}

impl AsNamed for PhoneEntry {
    fn named(&self) -> Named {
        Named { name: self.name.clone(), dir: self.dir, size: self.size, modified: self.modified }
    }
}

/// `coming` has the name of `there`. `at` is its place in the list that comes.
#[derive(Clone, Debug, PartialEq)]
pub struct Clash {
    pub at: usize,
    pub coming: Named,
    pub there: Named,
}

/// One name on a Mac, on Windows and in the phone's shared storage, whatever its case and however
/// its accents are written.
fn same(name: &str) -> String {
    name.nfc().collect::<String>().to_lowercase()
}

/// The names of `coming` that `there` already has, each once: two files that come with one name get one answer.
pub fn clashes_of(coming: &[impl AsNamed], there: &[impl AsNamed]) -> Vec<Clash> {
    let mut taken: HashMap<String, Named> = there.iter().map(AsNamed::named).map(|x| (same(&x.name), x)).collect();
    let clash = |(at, x): (usize, Named)| Some(Clash { at, there: taken.remove(&same(&x.name))?, coming: x });
    coming.iter().map(AsNamed::named).enumerate().filter_map(clash).collect()
}

/// One that still goes, and whether it takes the old one's place.
#[derive(Clone, Debug, PartialEq)]
pub struct Going<T> {
    pub item: T,
    pub replace: bool,
}

/// `coming` once every clash has its answer; a missing one keeps both. Skip leaves out all that
/// come with that name. Only the first of a name replaces; another one would replace the first.
pub fn settle<T: AsNamed>(coming: Vec<T>, clashes: &[Clash], picks: &[ClashPick]) -> Vec<Going<T>> {
    let answers: HashMap<String, (usize, ClashPick)> =
        clashes.iter().enumerate().map(|(i, c)| (same(&c.coming.name), (c.at, picks.get(i).copied().unwrap_or(ClashPick::Keep)))).collect();
    let mut going = vec![];
    for (at, item) in coming.into_iter().enumerate() {
        match answers.get(&same(&item.named().name)) {
            Some((_, ClashPick::Skip)) => {}
            answer => going.push(Going { item, replace: answer == Some(&(at, ClashPick::Replace)) }),
        }
    }
    going
}

#[cfg(test)]
mod tests {
    use super::*;

    fn file(name: &str, size: u64) -> Named {
        Named { name: name.into(), dir: false, size, modified: 0 }
    }

    #[test]
    fn a_name_is_taken_whatever_its_case_and_however_an_accent_is_written() {
        let there = [file("Photo.JPG", 1), file("caf\u{e9}.txt", 1), file("other", 1)];
        let clashes = clashes_of(&[file("photo.jpg", 1), file("cafe\u{301}.txt", 1), file("new", 1)], &there);
        assert_eq!(clashes.iter().map(|c| c.there.name.as_str()).collect::<Vec<_>>(), ["Photo.JPG", "caf\u{e9}.txt"]);
    }

    #[test]
    fn answers_go_to_every_file_of_that_name_but_only_the_first_replaces() {
        let coming = vec![file("a", 1), file("A", 2), file("b", 1), file("free", 1)];
        // Two that come with one name are asked about once.
        let clashes = clashes_of(&coming, &[file("a", 9), file("b", 9)]);
        assert_eq!(clashes.iter().map(|c| (c.at, c.there.size)).collect::<Vec<_>>(), [(0, 9), (2, 9)]);
        let after =
            |picks: &[ClashPick]| settle(coming.clone(), &clashes, picks).into_iter().map(|g| (g.item.name, g.replace)).collect::<Vec<_>>();
        let list = |of: &[(&str, bool)]| of.iter().map(|&(name, replace)| (name.to_owned(), replace)).collect::<Vec<_>>();
        assert_eq!(after(&[ClashPick::Skip, ClashPick::Keep]), list(&[("b", false), ("free", false)]));
        assert_eq!(after(&[ClashPick::Replace, ClashPick::Skip]), list(&[("a", true), ("A", false), ("free", false)]));
        assert_eq!(after(&[]), list(&[("a", false), ("A", false), ("b", false), ("free", false)]));
    }
}
