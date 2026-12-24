//! Folders that open while a drag rests on them, as in Finder: hold the files over a folder and it
//! opens, again and again as deep as you like, then drop.

use calm_types::Millis;

/// How long a drag rests on a folder before it opens. The blink that warns of it ends then.
pub const SPRING_MS: Millis = 750;
/// After a folder opened under the pointer, it has to move this far before what is there now counts.
pub const SETTLE_PX: f64 = 6.0;
/// How long a drag may be off the page before it goes back to the folder it started in.
pub const LEFT_MS: Millis = 900;

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Sprung {
    /// Open the folder the drag rested on.
    Open(String),
    /// The drag left the page and did not come back.
    Left,
}

/// Follows one drag. The page calls [`SpringLoad::tick`] at [`SpringLoad::due`], and draws
/// [`SpringLoad::target`].
#[derive(Debug, Default)]
pub struct SpringLoad {
    at: Option<String>,
    opens_at: Option<Millis>,
    leaves_at: Option<Millis>,
    point: (f64, f64),
    /// Where the pointer was when a folder last opened under it, until it moves on.
    settled: Option<(f64, f64)>,
}

impl SpringLoad {
    /// The drag is over `path`, a folder it may go into, or `None` for anything else. Called on
    /// every move and while it rests. `opens` is false for a target that only takes a drop (the Trash).
    pub fn over(&mut self, path: Option<&str>, (x, y): (f64, f64), opens: bool, now: Millis) {
        self.leaves_at = None;
        self.point = (x, y);
        let mut path = path;
        if let Some((sx, sy)) = self.settled {
            // The new folder's rows came up under a pointer at rest: opening one of them would run
            // away with the drag.
            if (x - sx).hypot(y - sy) < SETTLE_PX {
                path = None;
            } else {
                self.settled = None;
            }
        }
        if path != self.at.as_deref() {
            self.at = path.map(str::to_owned);
            self.opens_at = (path.is_some() && opens).then_some(now + SPRING_MS);
        }
    }

    /// The drag went off the page. It may only be passing the edge, so the page waits a moment.
    pub fn leave(&mut self, now: Millis) {
        self.aim_at_nothing();
        self.leaves_at.get_or_insert(now + LEFT_MS);
    }

    /// Dropped or given up: nothing more opens. What it was over, or `None` for the open folder.
    pub fn end(&mut self) -> Option<String> {
        std::mem::take(self).at
    }

    /// What a drop would land in now: a folder under the pointer, or `None` for the one that is open.
    pub fn target(&self) -> Option<&str> {
        self.at.as_deref()
    }

    /// When to call [`SpringLoad::tick`] next.
    pub fn due(&self) -> Option<Millis> {
        self.opens_at.or(self.leaves_at)
    }

    pub fn tick(&mut self, now: Millis) -> Option<Sprung> {
        if self.due().is_none_or(|due| now < due) {
            return None;
        }
        if self.opens_at.is_none() {
            self.end();
            return Some(Sprung::Left);
        }
        self.settled = Some(self.point);
        self.opens_at = None;
        self.at.take().map(Sprung::Open)
    }

    fn aim_at_nothing(&mut self) {
        self.at = None;
        self.opens_at = None;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A page with a clock the test moves.
    #[derive(Default)]
    struct Page {
        spring: SpringLoad,
        now: Millis,
        happened: Vec<Sprung>,
    }

    impl Page {
        fn over(&mut self, path: &str, x: f64, y: f64) {
            self.spring.over(Some(path), (x, y), true, self.now);
        }

        fn wait(&mut self, ms: Millis) {
            let end = self.now + ms;
            while let Some(due) = self.spring.due().filter(|&due| due <= end) {
                self.happened.extend(self.spring.tick(due));
            }
            self.now = end;
        }
    }

    fn opened(paths: &[&str]) -> Vec<Sprung> {
        paths.iter().map(|&p| Sprung::Open(p.into())).collect()
    }

    #[test]
    fn one_opens_after_the_drag_rests_on_it_not_before() {
        let mut p = Page::default();
        p.over("/a", 10.0, 10.0);
        p.wait(SPRING_MS - 1);
        p.over("/a", 11.0, 10.0);
        assert!(p.happened.is_empty());
        p.wait(1);
        assert_eq!(p.happened, opened(&["/a"]));
    }

    #[test]
    fn passing_over_folders_opens_none_of_them() {
        let mut p = Page::default();
        for i in 0..20 {
            p.over(&format!("/f{i}"), 10.0, f64::from(i) * 40.0);
            p.wait(SPRING_MS / 2);
        }
        p.spring.over(None, (10.0, 900.0), true, p.now);
        p.wait(SPRING_MS * 3);
        assert!(p.happened.is_empty());
    }

    #[test]
    fn it_goes_as_deep_as_the_drag_does_once_the_pointer_moves_in_each_folder() {
        let mut p = Page::default();
        let paths = ["/a", "/a/b", "/a/b/c", "/a/b/c/d"];
        for (i, path) in paths.iter().enumerate() {
            p.over(path, 10.0, 40.0 * i as f64);
            p.wait(SPRING_MS);
        }
        assert_eq!(p.happened, opened(&paths));
    }

    #[test]
    fn a_folder_that_comes_up_under_a_pointer_at_rest_stays_shut() {
        let mut p = Page::default();
        p.over("/a", 10.0, 10.0);
        p.wait(SPRING_MS);
        p.over("/a/b", 10.0 + SETTLE_PX - 1.0, 10.0);
        p.wait(SPRING_MS * 4);
        assert_eq!(p.happened, opened(&["/a"]));
        // A drop there goes to the open one.
        assert_eq!(p.spring.end(), None);
    }

    #[test]
    fn a_drop_says_which_folder_it_was_over_and_nothing_opens_after_it() {
        let mut p = Page::default();
        p.over("/a", 10.0, 10.0);
        p.wait(100);
        assert_eq!(p.spring.target(), Some("/a"));
        assert_eq!(p.spring.end().as_deref(), Some("/a"));
        assert_eq!((p.spring.target(), p.spring.due()), (None, None));
    }

    #[test]
    fn the_trash_takes_a_drop_but_never_opens() {
        let mut p = Page::default();
        p.spring.over(Some("trash"), (10.0, 10.0), false, 0);
        p.wait(SPRING_MS * 2);
        assert!(p.happened.is_empty());
        assert_eq!(p.spring.end().as_deref(), Some("trash"));
    }

    #[test]
    fn off_the_page_for_good_it_says_so_once_and_a_slip_over_the_edge_does_not_count() {
        let mut p = Page::default();
        p.over("/a", 10.0, 10.0);
        p.spring.leave(p.now);
        p.wait(LEFT_MS - 1);
        p.spring.over(None, (10.0, 10.0), true, p.now);
        p.wait(LEFT_MS);
        assert!(p.happened.is_empty());
        p.spring.leave(p.now);
        p.wait(100);
        p.spring.leave(p.now);
        p.wait(LEFT_MS - 100);
        assert_eq!(p.happened, [Sprung::Left]);
        p.wait(LEFT_MS);
        assert_eq!(p.happened.len(), 1);
    }
}
