//! Small images: photo thumbnails, app icons, sender photos, and pictures that come inside other data.
//!
//! A view asks with [`Ui::image`] and draws what is there. One that is missing is asked of the host after the
//! frame, decoded off the UI thread, and kept while memory allows: the longest unseen go first. A window that hides
//! keeps only what it was showing. [`Ui::load_ahead`] asks for what a window will show later.

use std::cell::{Cell, RefCell};
use std::collections::{HashMap, VecDeque};
use std::hash::{DefaultHasher, Hash, Hasher};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use base64::prelude::{BASE64_STANDARD, Engine as _};
use calm_types::action::Action;
use calm_types::bridge::ImageId;
use calm_types::{Reply, WindowKind};
use rune::{ImageLimits, Pixels, Tx};

use crate::Ui;
use crate::state::Later;

/// How many images are asked for at a time, so what scrolls into view next is not queued behind what left.
const AT_ONCE: usize = 12;
/// Decoded pixels kept for scrolling back.
const KEEP_BYTES: usize = 96 * 1024 * 1024;
/// Phone thumbnails are small; anything bigger is scaled down to this while decoding.
const MAX_SIDE: u32 = 640;
/// An image that took longer than this fades in. Faster ones, from the disk, are just there.
const FADES_AFTER: Duration = Duration::from_millis(100);
const FADING: Duration = Duration::from_millis(250);
const WINDOWS: usize = WindowKind::ALL.len();

#[derive(Clone, PartialEq, Eq, Hash, Debug)]
enum Name {
    Phone {
        phone: String,
        id: ImageId,
    },
    /// Base64 inside a snapshot or an answer, by its hash.
    Data(u64),
    /// A picture on this computer.
    Local(PathBuf),
}

struct Want {
    name: Name,
    /// The base64 of a [`Name::Data`].
    data: Option<Arc<str>>,
    window: WindowKind,
}

enum State {
    Wanted,
    Asked,
    Ready {
        pixels: Pixels,
        bytes: usize,
    },
    /// The phone has none, or was away; asked again when it is back.
    Missing,
}

struct Entry {
    state: State,
    /// When a view first wanted it.
    since: Instant,
    arrived: Option<Instant>,
    /// The last frame of each window that drew it, 0 for none. Windows share pictures: the bar has every app's icon,
    /// and so does the Apps page.
    seen: [u64; WINDOWS],
    /// The window it was loaded ahead for, which keeps it without having drawn it.
    ahead: Option<WindowKind>,
}

impl Entry {
    fn new(seen: [u64; WINDOWS]) -> Self {
        Self { state: State::Wanted, since: Instant::now(), arrived: None, seen, ahead: None }
    }

    /// No view has drawn it since the windows last let go of theirs.
    fn undrawn(&self) -> bool {
        self.seen == [0; WINDOWS]
    }
}

/// An image that is ready to draw.
#[derive(Clone)]
pub struct Picture {
    pub pixels: Pixels,
    /// It arrived just now, after a wait: the view fades it in, once.
    pub fresh: bool,
}

type Arrivals = Arc<Mutex<Vec<(Name, Option<(u32, u32, Vec<u8>)>)>>>;

pub(crate) struct Images {
    entries: RefCell<HashMap<Name, Entry>>,
    /// What views drew and do not have, the newest last.
    wants: RefCell<Vec<Want>>,
    /// What no view has drawn yet, for when `wants` is empty.
    ahead: RefCell<VecDeque<Want>>,
    asked: usize,
    bytes: usize,
    /// The frame being drawn, and each window's last one.
    frame: Cell<u64>,
    window: Cell<WindowKind>,
    drawn: RefCell<HashMap<WindowKind, u64>>,
    /// Decoded and waiting for the UI thread, so a grid that lands together draws once.
    arrivals: Arrivals,
}

impl Default for Images {
    fn default() -> Self {
        Self {
            entries: RefCell::default(),
            wants: RefCell::default(),
            ahead: RefCell::default(),
            asked: 0,
            bytes: 0,
            frame: Cell::new(0),
            window: Cell::new(WindowKind::Main),
            drawn: RefCell::default(),
            arrivals: Arc::default(),
        }
    }
}

impl Images {
    pub(crate) fn begin(&self, window: WindowKind) {
        self.frame.set(self.frame.get() + 1);
        self.window.set(window);
        self.drawn.borrow_mut().insert(window, self.frame.get());
    }

    pub(crate) fn has_wants(&self) -> bool {
        !self.wants.borrow().is_empty() && self.asked < AT_ONCE
    }

    /// Nothing is asked for or being decoded.
    #[cfg(feature = "testing")]
    pub(crate) fn idle(&self) -> bool {
        self.asked == 0 && self.wants.borrow().is_empty()
    }

    fn on_screen(&self, entry: &Entry) -> bool {
        self.drawn.borrow().iter().any(|(window, last)| entry.seen[*window as usize] >= *last)
    }

    /// Whether a window has to draw again for this one. Rows that scroll into view in the main window are drawn between
    /// its frames, in the name of the window that drew last, so anything drawn since its last frame counts as well.
    fn may_show(&self, entry: &Entry) -> bool {
        let newest = entry.seen.into_iter().max().unwrap_or_default();
        self.on_screen(entry) || self.drawn.borrow().get(&WindowKind::Main).is_some_and(|last| newest >= *last)
    }

    fn get(&self, name: Name, data: Option<&str>) -> Option<Picture> {
        let (frame, window) = (self.frame.get(), self.window.get());
        let want = |name| Want { name, data: data.map(Arc::from), window };
        let mut entries = self.entries.borrow_mut();
        match entries.get_mut(&name) {
            Some(entry) => {
                let (wanted, undrawn) = (matches!(entry.state, State::Wanted), entry.undrawn());
                if undrawn || (wanted && !self.on_screen(entry)) {
                    entry.since = Instant::now();
                }
                entry.seen[window as usize] = frame;
                // Any other that is wanted has its place in `wants` already.
                if wanted && undrawn {
                    self.wants.borrow_mut().push(want(name));
                }
                match &entry.state {
                    State::Ready { pixels, .. } => {
                        Some(Picture { pixels: pixels.clone(), fresh: entry.arrived.is_some_and(|at| at.elapsed() < FADING) })
                    }
                    _ => None,
                }
            }
            None => {
                let mut seen = [0; WINDOWS];
                seen[window as usize] = frame;
                entries.insert(name.clone(), Entry::new(seen));
                self.wants.borrow_mut().push(want(name));
                None
            }
        }
    }

    /// Takes the next picture to ask for. What the last frames showed comes first, the newest before the rest: it is
    /// what the person is looking at. Then what is loaded ahead, in the order it was given.
    fn pick(&self) -> Option<Want> {
        let (mut entries, mut wants, mut ahead) = (self.entries.borrow_mut(), self.wants.borrow_mut(), self.ahead.borrow_mut());
        while let Some(want) = wants.pop() {
            let Some(entry) = entries.get_mut(&want.name).filter(|entry| matches!(entry.state, State::Wanted)) else { continue };
            if self.on_screen(entry) {
                entry.state = State::Asked;
                return Some(want);
            }
            // Scrolled past before its turn. It is wanted afresh when it shows again.
            if entry.ahead.is_some() {
                entry.seen = [0; WINDOWS];
            } else {
                entries.remove(&want.name);
            }
        }
        while let Some(want) = ahead.pop_front() {
            if let Some(entry) = entries.get_mut(&want.name)
                && matches!(entry.state, State::Wanted)
            {
                entry.state = State::Asked;
                return Some(want);
            }
        }
        None
    }

    /// Takes the place of what was loaded ahead for `window` before.
    fn load_ahead(&mut self, window: WindowKind, names: Vec<Name>) {
        let (entries, ahead) = (self.entries.get_mut(), self.ahead.get_mut());
        for entry in entries.values_mut().filter(|entry| entry.ahead == Some(window)) {
            entry.ahead = None;
        }
        ahead.retain(|want| want.window != window);
        for name in names {
            let entry = entries.entry(name.clone()).or_insert_with(|| Entry::new([0; WINDOWS]));
            entry.ahead = Some(window);
            if matches!(entry.state, State::Wanted) {
                ahead.push_back(Want { name, data: None, window });
            }
        }
    }

    /// The phone is back: what it did not have is asked for again.
    pub(crate) fn retry_missing(&mut self) {
        let ahead = self.ahead.get_mut();
        self.entries.get_mut().retain(|name, entry| {
            if !matches!(entry.state, State::Missing) {
                return true;
            }
            let Some(window) = entry.ahead else { return false };
            *entry = Entry { ahead: Some(window), ..Entry::new([0; WINDOWS]) };
            ahead.push_back(Want { name: name.clone(), data: None, window });
            true
        });
    }

    fn make_room(&mut self) {
        if self.bytes <= KEEP_BYTES {
            return;
        }
        let entries = self.entries.borrow();
        let mut unseen: Vec<(u64, Name, usize)> = entries
            .iter()
            .filter(|(_, entry)| entry.ahead.is_none() && !self.on_screen(entry))
            .filter_map(|(name, entry)| match entry.state {
                State::Ready { bytes, .. } => Some((entry.seen.into_iter().max().unwrap_or_default(), name.clone(), bytes)),
                _ => None,
            })
            .collect();
        drop(entries);
        unseen.sort_by_key(|(frame, ..)| *frame);
        let mut entries = self.entries.borrow_mut();
        for (_, name, bytes) in unseen {
            if self.bytes <= KEEP_BYTES {
                break;
            }
            entries.remove(&name);
            self.bytes -= bytes;
        }
    }

    fn closed(&mut self, window: WindowKind) {
        self.drawn.get_mut().remove(&window);
        self.load_ahead(window, Vec::new());
        self.let_go(window);
    }

    /// Drops the pictures only `window` has drawn. Those in its last frame stay, until it is closed, and so do those
    /// loaded ahead.
    fn let_go(&mut self, window: WindowKind) {
        let last = self.drawn.get_mut().get(&window).copied();
        let kept = &mut self.bytes;
        self.entries.get_mut().retain(|_, entry| {
            let frame = &mut entry.seen[window as usize];
            if last.is_none_or(|last| *frame < last) {
                *frame = 0;
            }
            match entry.state {
                State::Ready { bytes, .. } if entry.undrawn() && entry.ahead.is_none() => {
                    *kept -= bytes;
                    false
                }
                _ => true,
            }
        });
    }
}

/// Reports back once, also when the host drops the question without an answer, so its place is free again.
struct Ticket {
    name: Option<Name>,
    arrivals: Arrivals,
    later: Later,
}

impl Ticket {
    fn send(&mut self, found: Option<(u32, u32, Vec<u8>)>) {
        let Some(name) = self.name.take() else { return };
        let first = {
            let mut arrivals = self.arrivals.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
            arrivals.push((name, found));
            arrivals.len() == 1
        };
        if first {
            (self.later)(Box::new(Ui::take_images));
        }
    }
}

impl Drop for Ticket {
    fn drop(&mut self) {
        self.send(None);
    }
}

/// Encoded bytes to pixels, on the thread it is called from.
pub fn decode(bytes: Arc<[u8]>, max_side: u32) -> Option<(u32, u32, Vec<u8>)> {
    rune::task::block_on(rune::decode_rgba_scaled(bytes, max_side, ImageLimits::new())).ok()
}

/// The bytes of base64 text, with or without `data:image/png;base64,` before it.
fn from_base64(data: &str) -> Option<Arc<[u8]>> {
    let text = data.rsplit_once(',').map_or(data, |(_, text)| text);
    BASE64_STANDARD.decode(text.trim()).ok().map(Arc::from)
}

impl Ui {
    /// The focused phone's image, for a view: there now, or `None` and it draws again when it comes.
    /// Draw it with [`crate::Look::phone_image`], which also has the tile behind it and the fade.
    pub fn image(&self, id: &ImageId) -> Option<Picture> {
        self.image_of(&self.phone()?.id, id)
    }

    /// Another paired phone's image, for lists that keep more than one phone's.
    pub fn image_of(&self, phone: &str, id: &ImageId) -> Option<Picture> {
        self.images.get(Name::Phone { phone: phone.to_owned(), id: id.clone() }, None)
    }

    /// A picture that came as base64 or a data URL inside something else: a banner's icon, album art, an app's icon.
    pub fn data_image(&self, data: &str) -> Option<Picture> {
        let mut hash = DefaultHasher::new();
        data.hash(&mut hash);
        self.images.get(Name::Data(hash.finish()), Some(data))
    }

    /// A small preview of a picture on this computer.
    pub fn local_image(&self, path: &Path) -> Option<Picture> {
        self.images.get(Name::Local(path.to_owned()), None)
    }

    /// Loads phone images before a view draws them, in this order, whenever nothing on screen waits for one. They stay
    /// until `window` closes or has another list.
    pub fn load_ahead(&mut self, window: WindowKind, phone: &str, ids: impl Iterator<Item = ImageId>) {
        self.images.load_ahead(window, ids.map(|id| Name::Phone { phone: phone.to_owned(), id }).collect());
        self.settle_images();
    }

    /// What the window was showing stays, so it opens again with its pictures in place.
    pub fn window_hidden(&mut self, window: WindowKind) {
        self.images.let_go(window);
    }

    pub fn window_closed(&mut self, window: WindowKind) {
        self.images.closed(window);
    }

    pub(crate) fn settle_images(&mut self) {
        while self.images.asked < AT_ONCE {
            let Some(Want { name, data, window }) = self.images.pick() else { return };
            self.images.asked += 1;
            let mut ticket = Ticket { name: Some(name.clone()), arrivals: self.images.arrivals.clone(), later: self.later() };
            let work = move |read: Box<dyn FnOnce() -> Option<Arc<[u8]>> + Send>| {
                // No thread to be had: the ticket's drop says so.
                let _ = rune::task::spawn("calm-image", move || {
                    let found = read().and_then(|bytes| decode(bytes, MAX_SIDE));
                    ticket.send(found);
                });
            };
            match name {
                Name::Phone { phone: phone_id, id: image } => {
                    let reply = Reply::new(move |bytes: Option<Arc<[u8]>>| {
                        if bytes.is_some() {
                            work(Box::new(|| bytes));
                        }
                    });
                    self.act(window, Action::Image { phone_id, image, reply });
                }
                Name::Data(_) => work(Box::new(move || from_base64(&data?))),
                Name::Local(path) => work(Box::new(move || std::fs::read(path).ok().map(Arc::from))),
            }
        }
    }

    fn take_images(&mut self, tx: &mut Tx) {
        let arrivals = std::mem::take(&mut *self.images.arrivals.lock().unwrap_or_else(|poisoned| poisoned.into_inner()));
        let (mut shown, mut fades) = (false, false);
        for (name, found) in arrivals {
            self.images.asked = self.images.asked.saturating_sub(1);
            let mut entries = self.images.entries.borrow_mut();
            let Some(entry) = entries.get_mut(&name) else { continue };
            // Every window that wanted it hid or closed while it was on its way.
            if entry.undrawn() && entry.ahead.is_none() {
                entries.remove(&name);
                continue;
            }
            let shows = self.images.may_show(entry);
            shown |= shows;
            let Some((w, h, rgba)) = found.filter(|(w, h, _)| *w > 0 && *h > 0) else {
                entry.state = State::Missing;
                continue;
            };
            let bytes = rgba.len();
            entry.state = State::Ready { pixels: Pixels::from_rgba(w, h, rgba), bytes };
            if shows && entry.since.elapsed() > FADES_AFTER {
                entry.arrived = Some(Instant::now());
                fades = true;
            }
            self.images.bytes += bytes;
        }
        self.images.make_room();
        self.settle_images();
        if !shown {
            // Nothing on screen changed, so no view runs for it.
            tx.live_only();
        } else if fades {
            tx.animated();
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const BYTES: usize = 4;

    /// A frame of `window` with these pictures in it, all of them there.
    fn draw(images: &mut Images, window: WindowKind, pictures: &[u64]) {
        images.begin(window);
        for picture in pictures {
            images.get(Name::Data(*picture), None);
            let entry = images.entries.get_mut().get_mut(&Name::Data(*picture)).unwrap();
            if matches!(entry.state, State::Wanted) {
                entry.state = State::Ready { pixels: Pixels::from_rgba(1, 1, vec![0; BYTES]), bytes: BYTES };
                images.bytes += BYTES;
            }
        }
    }

    fn kept(images: &Images) -> Vec<u64> {
        let entries = images.entries.borrow();
        let mut kept: Vec<u64> =
            entries.keys().filter_map(|name| if let Name::Data(picture) = name { Some(*picture) } else { None }).collect();
        kept.sort_unstable();
        assert_eq!(images.bytes, kept.len() * BYTES);
        kept
    }

    /// A frame of `window` that wants these pictures, in this order.
    fn want(images: &Images, window: WindowKind, pictures: &[u64]) {
        images.begin(window);
        for picture in pictures {
            images.get(Name::Data(*picture), None);
        }
    }

    fn load_ahead(images: &mut Images, pictures: &[u64]) {
        images.load_ahead(WindowKind::Bar, pictures.iter().copied().map(Name::Data).collect());
    }

    /// What is asked for from here on, in order.
    fn asked(images: &Images) -> Vec<u64> {
        let picks = std::iter::from_fn(|| images.pick());
        picks.filter_map(|want| if let Name::Data(picture) = want.name { Some(picture) } else { None }).collect()
    }

    #[test]
    fn what_the_last_frame_showed_is_asked_for_first_and_what_is_loaded_ahead_last() {
        let mut images = Images::default();
        load_ahead(&mut images, &[1, 2, 3, 4]);
        want(&images, WindowKind::Main, &[10, 11, 3, 4]);
        // 10 and 4 scroll out of view and 12 comes in.
        want(&images, WindowKind::Main, &[11, 3, 12]);
        assert_eq!(images.wants.borrow().len(), 5, "a picture that waits keeps its one place");
        assert_eq!(asked(&images), [12, 3, 11, 1, 2, 4]);
        // Back in view.
        want(&images, WindowKind::Main, &[10, 11]);
        assert_eq!(asked(&images), [10]);
    }

    #[test]
    fn what_is_loaded_ahead_stays_until_its_window_closes() {
        let mut images = Images::default();
        load_ahead(&mut images, &[1, 2, 3]);
        draw(&mut images, WindowKind::Main, &[1, 2, 3, 4]);
        images.closed(WindowKind::Main);
        assert_eq!(kept(&images), [1, 2, 3]);
        // 1 is no longer on the list.
        load_ahead(&mut images, &[2, 3]);
        images.let_go(WindowKind::Bar);
        assert_eq!(kept(&images), [2, 3]);
        images.closed(WindowKind::Bar);
        assert!(kept(&images).is_empty());
    }

    #[test]
    fn what_was_missing_is_loaded_ahead_again() {
        let mut images = Images::default();
        load_ahead(&mut images, &[1]);
        want(&images, WindowKind::Main, &[1, 2]);
        assert_eq!(asked(&images), [2, 1]);
        for entry in images.entries.get_mut().values_mut() {
            entry.state = State::Missing;
        }
        images.retry_missing();
        assert_eq!(asked(&images), [1]);
    }

    #[test]
    fn only_a_picture_a_window_may_show_is_worth_a_frame() {
        let mut images = Images::default();
        let shows = |images: &Images, picture| images.may_show(&images.entries.borrow()[&Name::Data(picture)]);
        load_ahead(&mut images, &[1]);
        want(&images, WindowKind::Main, &[2, 3]);
        want(&images, WindowKind::Main, &[3]);
        assert_eq!([1, 2, 3].map(|picture| shows(&images, picture)), [false, false, true]);
        // A row of the main window that scrolls into view after the bar drew, and then the bar draws alone.
        want(&images, WindowKind::Bar, &[]);
        images.get(Name::Data(4), None);
        want(&images, WindowKind::Bar, &[]);
        assert!(shows(&images, 4));
    }

    #[test]
    fn a_hidden_window_keeps_its_last_frame_and_a_closed_one_nothing() {
        let mut images = Images::default();
        draw(&mut images, WindowKind::Main, &[1, 2]);
        draw(&mut images, WindowKind::Main, &[2, 3]);
        images.let_go(WindowKind::Main);
        assert_eq!(kept(&images), [2, 3]);
        images.closed(WindowKind::Main);
        assert!(kept(&images).is_empty());
    }

    #[test]
    fn a_window_that_goes_leaves_the_pictures_of_the_others() {
        let mut images = Images::default();
        draw(&mut images, WindowKind::Bar, &[1, 2]);
        images.let_go(WindowKind::Bar);
        // The main window draws one of the bar's pictures, then moves on from it.
        draw(&mut images, WindowKind::Main, &[1, 3]);
        draw(&mut images, WindowKind::Main, &[4]);
        draw(&mut images, WindowKind::Banner, &[4, 5]);
        images.closed(WindowKind::Banner);
        // 3 is out of view in a window that is still open, where scrolling back finds it.
        assert_eq!(kept(&images), [1, 2, 3, 4]);
        images.let_go(WindowKind::Main);
        assert_eq!(kept(&images), [1, 2, 4]);
        images.closed(WindowKind::Bar);
        assert_eq!(kept(&images), [4]);
    }
}
