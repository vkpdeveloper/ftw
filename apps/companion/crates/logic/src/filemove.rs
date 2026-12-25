//! Moving phone files into a folder, one request at a time. The caller sends what [`Moving::next`]
//! gives and hands the answer back, until there is nothing more to ask.

use std::collections::VecDeque;

use calm_types::bridge::Refused;
use calm_types::protocol::PhoneEntry;
use calm_types::requests::{Entries, Entry, FilesMove, FilesReplace};

use crate::clashes::Going;

/// How a move went. `failed` stayed where they were; `kept` moved, but next to the one they were to replace.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Moved {
    pub entries: Vec<PhoneEntry>,
    pub failed: usize,
    pub kept: usize,
    /// Where each of them was and is, as far as the phone's answer tells.
    pub went: Vec<(String, String)>,
}

#[derive(Clone, Debug, PartialEq)]
pub enum MoveAsk {
    /// Answer with [`Moving::moved`].
    Move(FilesMove),
    /// Answer with [`Moving::replaced`].
    Replace(FilesReplace),
}

/// What is out with the phone now.
#[derive(Debug, Default)]
enum Out {
    #[default]
    Nothing,
    /// One that replaces, moving in under a free name first.
    First(PhoneEntry),
    /// It is in; it takes the old one's place next.
    Place {
        from: PhoneEntry,
        now: PhoneEntry,
    },
    Rest(Vec<PhoneEntry>),
}

#[derive(Debug)]
pub struct Moving {
    to: String,
    replace: VecDeque<PhoneEntry>,
    rest: Vec<PhoneEntry>,
    out: Out,
    so_far: Moved,
    error: Option<Refused>,
}

impl Moving {
    /// One that replaces moves in under a free name first and takes the old one's place after, so
    /// the old one goes to the Trash only once the new one is there.
    pub fn new(entries: Vec<Going<PhoneEntry>>, to: &str) -> Self {
        let (replace, rest): (Vec<_>, Vec<_>) = entries.into_iter().partition(|e| e.replace);
        Self {
            to: to.to_owned(),
            replace: replace.into_iter().map(|e| e.item).collect(),
            rest: rest.into_iter().map(|e| e.item).collect(),
            out: Out::Nothing,
            so_far: Moved::default(),
            error: None,
        }
    }

    /// What to ask the phone next, once the last answer is in. `None` when all is asked.
    #[expect(clippy::should_implement_trait, reason = "each step needs its answer before the next")]
    pub fn next(&mut self) -> Option<MoveAsk> {
        if let Out::Place { from, now } = &self.out {
            return Some(MoveAsk::Replace(FilesReplace { path: now.path.clone(), name: from.name.clone() }));
        }
        let list = match self.replace.pop_front() {
            Some(entry) => {
                self.out = Out::First(entry.clone());
                vec![entry]
            }
            None if self.rest.is_empty() => return None,
            None => {
                let rest = std::mem::take(&mut self.rest);
                self.out = Out::Rest(rest.clone());
                rest
            }
        };
        Some(MoveAsk::Move(FilesMove { paths: list.into_iter().map(|e| e.path).collect(), to: self.to.clone() }))
    }

    pub fn moved(&mut self, answer: Result<Entries, Refused>) {
        let out = std::mem::take(&mut self.out);
        let asked = if let Out::Rest(rest) = &out { rest.len() } else { 1 };
        let moved = match answer {
            Ok(answer) => {
                self.so_far.failed += answer.failed.unwrap_or(0) as usize;
                answer.entries
            }
            Err(error) => {
                self.error = Some(error);
                self.so_far.failed += asked;
                vec![]
            }
        };
        match out {
            Out::First(from) => match moved.into_iter().next() {
                // What had the name can be gone by now, and then it moved in under it.
                Some(now) if now.name == from.name => self.add(&from, now),
                Some(now) => self.out = Out::Place { from, now },
                None => {}
            },
            // They come back in the order they were asked for, without those that stayed.
            Out::Rest(rest) if rest.len() == moved.len() => {
                for (from, now) in rest.iter().zip(moved) {
                    self.add(from, now);
                }
            }
            _ => self.so_far.entries.extend(moved),
        }
    }

    pub fn replaced(&mut self, answer: Result<Entry, Refused>) {
        let Out::Place { from, now } = std::mem::take(&mut self.out) else { return };
        match answer {
            Ok(answer) => self.add(&from, answer.entry),
            Err(_) => {
                self.add(&from, now);
                self.so_far.kept += 1;
            }
        }
    }

    fn add(&mut self, from: &PhoneEntry, now: PhoneEntry) {
        self.so_far.went.push((from.path.clone(), now.path.clone()));
        self.so_far.entries.push(now);
    }

    /// How it went, or why nothing moved.
    pub fn done(self) -> Result<Moved, Refused> {
        match self.error {
            Some(error) if self.so_far.entries.is_empty() => Err(error),
            _ => Ok(self.so_far),
        }
    }
}

#[cfg(test)]
mod tests {
    use std::collections::BTreeSet;

    use super::*;
    use crate::testing::file;

    /// A phone as a set of paths, with what went to its Trash.
    #[derive(Default)]
    struct Phone {
        files: BTreeSet<String>,
        trash: Vec<String>,
        asks: usize,
        broken_move: bool,
        broken_replace: bool,
    }

    impl Phone {
        fn with(paths: &[&str]) -> Self {
            Self { files: paths.iter().map(|&p| p.into()).collect(), ..Self::default() }
        }

        fn put(&mut self, ask: &FilesMove) -> Entries {
            let mut entries = vec![];
            for path in &ask.paths {
                let mut to = format!("{}/{}", ask.to, file(path).name);
                for i in 1.. {
                    if !self.files.contains(&to) {
                        break;
                    }
                    to = format!("{}/{} ({i})", ask.to, file(path).name);
                }
                self.files.remove(path);
                self.files.insert(to.clone());
                entries.push(file(&to));
            }
            Entries { entries, truncated: None, failed: Some(0) }
        }

        fn replace(&mut self, ask: &FilesReplace) -> Entry {
            let target = format!("{}/{}", ask.path.rsplit_once('/').unwrap().0, ask.name);
            if self.files.remove(&target) {
                self.trash.push(target.clone());
            }
            self.files.remove(&ask.path);
            self.files.insert(target.clone());
            Entry { entry: file(&target) }
        }

        fn take(&mut self, entries: &[(&str, bool)]) -> Result<Moved, Refused> {
            let no = || Refused { code: "failed".into(), msg: "no".into() };
            let mut moving = Moving::new(entries.iter().map(|&(path, replace)| Going { item: file(path), replace }).collect(), "/to");
            while let Some(ask) = moving.next() {
                self.asks += 1;
                match ask {
                    MoveAsk::Move(ask) => moving.moved(if self.broken_move { Err(no()) } else { Ok(self.put(&ask)) }),
                    MoveAsk::Replace(ask) => moving.replaced(if self.broken_replace { Err(no()) } else { Ok(self.replace(&ask)) }),
                }
            }
            moving.done()
        }

        fn paths(&self) -> Vec<&str> {
            self.files.iter().map(String::as_str).collect()
        }
    }

    #[test]
    fn one_that_replaces_ends_up_under_the_name_and_the_old_one_in_the_trash() {
        let mut phone = Phone::with(&["/to/a", "/one/a", "/one/b", "/two/a"]);
        let moved = phone.take(&[("/one/a", true), ("/one/b", false), ("/two/a", false)]).unwrap();
        assert_eq!(phone.paths(), ["/to/a", "/to/a (1)", "/to/b"]);
        assert_eq!(phone.trash, ["/to/a"]);
        assert_eq!(moved.kept, 0);
        let went = [("/one/a", "/to/a"), ("/one/b", "/to/b"), ("/two/a", "/to/a (1)")];
        assert_eq!(moved.went, went.map(|(from, to)| (from.to_owned(), to.to_owned())));
    }

    #[test]
    fn a_name_that_is_free_by_now_needs_no_replacing() {
        let mut phone = Phone::with(&["/one/a"]);
        phone.take(&[("/one/a", true)]).unwrap();
        assert_eq!(phone.asks, 1);
    }

    #[test]
    fn when_the_phone_can_not_replace_both_are_there_and_it_says_so() {
        let mut phone = Phone { broken_replace: true, ..Phone::with(&["/to/a", "/one/a"]) };
        let moved = phone.take(&[("/one/a", true)]).unwrap();
        assert_eq!((moved.kept, moved.failed), (1, 0));
        assert_eq!(phone.paths(), ["/to/a", "/to/a (1)"]);
    }

    #[test]
    fn nothing_moved_is_an_error() {
        let mut phone = Phone { broken_move: true, ..Phone::with(&["/one/a"]) };
        assert_eq!(phone.take(&[("/one/a", false)]).unwrap_err().msg, "no");
    }
}
