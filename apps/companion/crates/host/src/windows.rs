//! The windows as the engine knows them: which are there, where they go, and when they show.

use std::collections::HashMap;
use std::time::Duration;

use calm_link::Store;
use calm_logic_host::banners::IDLE_CLOSE_MS;
use calm_logic_host::notices::still_running_notice;
use calm_logic_host::placement::{
    BANNER_WIDTH, Corner, PLACE_SETTLE_MS, Placed, Rect, WindowPlaces, banners_place, bar_place, call_margin,
};
use calm_types::action::WindowDo;
use calm_types::bridge::{BannerDisplay, Look, OsName, UsageFeature, View};
use calm_types::protocol::CallPhase;
use calm_types::{HostEvent, Millis, PushEvent, WindowKind};
use serde_json::{Map, Value};

use crate::engine::{Engine, Here, lock, now};
use crate::shell::{Display, Displays, Place, WindowChange};

/// One-time hints already given.
const TIPS_FILE: &str = "tips.json";
const PLACES_FILE: &str = "window.json";
const MAIN_SIZE: (f64, f64) = (1080.0, 740.0);
const MAIN_MIN: (f64, f64) = (720.0, 520.0);
const CAMERA_SIZE: (f64, f64) = (800.0, 520.0);
const CAMERA_MIN: (f64, f64) = (360.0, 260.0);
/// The bar and the call card. Paper's windows have room around the card for the shadow the page draws.
const BAR_CARD: (f64, f64) = (636.0, 56.0);
const BAR_PAPER: (f64, f64) = (684.0, 128.0);
const CALL_CARD: (f64, f64) = (364.0, 128.0);
const CALL_PAPER: (f64, f64) = (412.0, 176.0);
const BAR_HEIGHTS: (f64, f64) = (56.0, 704.0);

#[derive(Clone, Copy, Debug, Default)]
pub(crate) struct Window {
    pub open: bool,
    pub visible: bool,
    pub minimized: bool,
    pub focused: bool,
    /// Where it is now, once it was placed or moved.
    pub bounds: Option<Rect>,
}

impl Window {
    pub fn on_screen(self) -> bool {
        self.open && self.visible && !self.minimized
    }
}

pub(crate) struct Windows {
    list: HashMap<WindowKind, Window>,
    pub places: WindowPlaces,
    /// Counts moves of each window, so its place is kept only once it has settled.
    moves: HashMap<WindowKind, u64>,
    /// Counts the times the banner window emptied or filled, so an old wait to close it does nothing.
    banner_idle: u64,
}

impl Windows {
    pub fn new(store: &Store) -> Self {
        let text = std::fs::read_to_string(store.path(PLACES_FILE)).ok();
        Self { list: HashMap::new(), places: WindowPlaces::read(text.as_deref()), moves: HashMap::new(), banner_idle: 0 }
    }

    pub fn get(&self, window: WindowKind) -> Window {
        self.list.get(&window).copied().unwrap_or_default()
    }

    pub fn is_open(&self, window: WindowKind) -> bool {
        self.get(window).open
    }

    pub fn open(&self) -> Vec<(WindowKind, bool)> {
        self.list.iter().filter(|(_, window)| window.open).map(|(kind, window)| (*kind, window.on_screen())).collect()
    }

    fn at(&mut self, window: WindowKind) -> &mut Window {
        self.list.entry(window).or_default()
    }
}

impl Displays {
    /// The display with the pointer, or the one nearest to it.
    pub(crate) fn at_pointer(&self) -> Display {
        let (x, y) = self.pointer;
        let away = |rect: Rect| {
            let dx = (rect.x - x).max(x - rect.x - rect.width).max(0.0);
            let dy = (rect.y - y).max(y - rect.y - rect.height).max(0.0);
            dx * dx + dy * dy
        };
        self.nearest(|display| -away(display.bounds))
    }

    /// The display most of `rect` is on, or the nearest one.
    pub(crate) fn of(&self, rect: Rect) -> Display {
        let shared = |bounds: Rect| {
            let width = (rect.x + rect.width).min(bounds.x + bounds.width) - rect.x.max(bounds.x);
            let height = (rect.y + rect.height).min(bounds.y + bounds.height) - rect.y.max(bounds.y);
            // Off every display, the smallest gap wins.
            if width > 0.0 && height > 0.0 { width * height } else { width.min(0.0) + height.min(0.0) }
        };
        self.nearest(|display| shared(display.bounds))
    }

    fn nearest(&self, score: impl Fn(&Display) -> f64) -> Display {
        let best = self.all.iter().max_by(|a, b| score(a).total_cmp(&score(b)));
        *best.expect("there is always a display")
    }

    fn rects(&self) -> (Vec<Rect>, Vec<Rect>) {
        self.all.iter().map(|display| (display.bounds, display.area)).unzip()
    }
}

/// The middle of a display.
pub(crate) fn centered(area: Rect, (width, height): (f64, f64)) -> Rect {
    let (width, height) = (width.min(area.width), height.min(area.height));
    Rect::new((area.x + (area.width - width) / 2.0).round(), (area.y + (area.height - height) / 2.0).round(), width, height)
}

impl Engine {
    pub fn window(&self, window: WindowKind) -> Window {
        lock(&self.windows).get(window)
    }

    // ---- showing and hiding any of them

    /// Shows a window, made if it is not there. It gets the newest state first, since a hidden one gets none.
    pub fn show(self: &Here, window: WindowKind, take_keyboard: bool) {
        {
            let mut windows = lock(&self.windows);
            let it = windows.at(window);
            (it.open, it.visible, it.minimized) = (true, true, false);
        }
        self.catch_up(window);
        self.send(HostEvent::Window(window, if take_keyboard { WindowDo::Show } else { WindowDo::ShowInactive }));
    }

    pub fn hide(&self, window: WindowKind) {
        {
            let mut windows = lock(&self.windows);
            let it = windows.at(window);
            if !it.open || !it.visible {
                return;
            }
            (it.visible, it.focused) = (false, false);
        }
        self.send(HostEvent::Window(window, WindowDo::Hide));
    }

    pub fn close(self: &Here, window: WindowKind) {
        if lock(&self.windows).is_open(window) {
            self.send(HostEvent::Window(window, WindowDo::Close));
            self.window_changed(window, WindowChange::Closed);
        }
    }

    pub fn place(&self, window: WindowKind, place: Place) {
        lock(&self.windows).at(window).bounds = Some(place.bounds);
        self.shell.place(window, place);
    }

    // ---- what became of one

    pub fn window_changed(self: &Here, window: WindowKind, change: WindowChange) {
        let before = self.window(window);
        {
            let mut windows = lock(&self.windows);
            let it = windows.at(window);
            match change {
                WindowChange::Shown => (it.open, it.visible) = (true, true),
                WindowChange::Hidden => (it.visible, it.focused) = (false, false),
                WindowChange::Minimized => it.minimized = true,
                WindowChange::Restored => it.minimized = false,
                WindowChange::Focused => it.focused = true,
                WindowChange::Blurred => it.focused = false,
                WindowChange::Moved(bounds) | WindowChange::Resized(bounds) => it.bounds = Some(bounds),
                WindowChange::Closed => *it = Window::default(),
                WindowChange::CloseAsked => {}
            }
        }
        match change {
            WindowChange::Shown | WindowChange::Restored => self.catch_up(window),
            WindowChange::Closed => lock(&self.shown).closed(window),
            _ => {}
        }
        match window {
            WindowKind::Main => self.main_changed(change),
            WindowKind::Bar if change == WindowChange::Blurred => self.hide(WindowKind::Bar),
            WindowKind::Bar => {}
            WindowKind::Call => {
                if matches!(change, WindowChange::Moved(_)) {
                    self.keep_place(window);
                }
            }
            WindowKind::Mirror => self.mirror_window_changed(change, before),
            WindowKind::Camera => match change {
                WindowChange::Moved(_) | WindowChange::Resized(_) => self.keep_place(window),
                WindowChange::CloseAsked => self.close(window),
                WindowChange::Closed if before.open => self.parts().camera.closed(),
                _ => {}
            },
            WindowKind::Banner => {}
        }
    }

    fn main_changed(self: &Here, change: WindowChange) {
        match change {
            WindowChange::Shown | WindowChange::Restored => self.look_at_save_folder(),
            WindowChange::Moved(_) | WindowChange::Resized(_) => self.keep_place(WindowKind::Main),
            WindowChange::CloseAsked => {
                self.hide(WindowKind::Main);
                self.dock_to_background();
                self.say_still_running();
            }
            WindowChange::Focused if self.liquid() => {
                let glass = self.parts().glass.clone();
                self.spawn(async move { glass.focused().await });
            }
            _ => {}
        }
    }

    /// Saves where a window is a moment after it stops moving. The phone screen's is kept for the displays
    /// connected now, and the call card's as the corner it is nearest.
    pub fn keep_place(self: &Here, window: WindowKind) {
        let count = {
            let mut windows = lock(&self.windows);
            let moves = windows.moves.entry(window).or_default();
            *moves += 1;
            *moves
        };
        self.after(Duration::from_millis(PLACE_SETTLE_MS), move |engine| engine.save_place(window, count));
    }

    fn save_place(&self, window: WindowKind, count: u64) {
        let displays = self.shell.displays();
        let text = {
            let mut windows = lock(&self.windows);
            let now = windows.get(window);
            let Some(bounds) = now.bounds else { return };
            if windows.moves.get(&window) != Some(&count) || !now.open || now.minimized {
                return;
            }
            let placed = match window {
                WindowKind::Main => Placed::Main,
                WindowKind::Mirror => Placed::Mirror,
                WindowKind::Camera => Placed::Camera,
                WindowKind::Call => {
                    let corner = Corner::nearest(bounds, displays.of(bounds).area);
                    if !now.visible || !windows.places.call_dragged(corner) {
                        return;
                    }
                    let text = windows.places.write();
                    drop(windows);
                    return self.write_places(&text);
                }
                WindowKind::Bar | WindowKind::Banner => return,
            };
            windows.places.left(placed, bounds, &displays.rects().0);
            windows.places.write()
        };
        self.write_places(&text);
    }

    fn write_places(&self, text: &str) {
        if let Err(error) = std::fs::write(self.store.path(PLACES_FILE), text) {
            eprintln!("{PLACES_FILE}: {error}");
        }
    }

    /// Where a window was last left, while that screen is connected.
    pub fn saved_place(&self, window: Placed) -> Option<Rect> {
        let (screens, areas) = self.shell.displays().rects();
        lock(&self.windows).places.place(window, &screens, &areas)
    }

    // ---- main

    pub fn liquid(&self) -> bool {
        self.about.os == OsName::Darwin && self.settings().look == Look::Liquid
    }

    /// Opens the main window, or brings it in front. `then` follows the page, for one that opens on something
    /// in particular.
    pub fn show_main(self: &Here, view: Option<View>, then: Option<PushEvent>) {
        if !self.window(WindowKind::Main).open {
            let area = self.shell.displays().at_pointer().area;
            let bounds = self.saved_place(Placed::Main).unwrap_or_else(|| centered(area, MAIN_SIZE));
            self.place(WindowKind::Main, Place { min: Some(MAIN_MIN), ..Place::at(bounds) });
        }
        self.shell.dock(true);
        self.show(WindowKind::Main, true);
        if let Some(view) = view {
            self.push(WindowKind::Main, PushEvent::Navigate(view));
        }
        if let Some(then) = then {
            self.push(WindowKind::Main, then);
        }
        lock(&self.usage).opened(now());
    }

    /// Glass can only be set up when a window is made: the bar and the call card are made again the next time
    /// they show. The app makes the main window again by itself when it has to.
    pub fn look_changed(self: &Here) {
        if self.liquid() {
            self.watch_glass();
        }
        self.close(WindowKind::Bar);
        self.close(WindowKind::Call);
    }

    /// The first time the window is closed, one notice that CalmOS keeps running by its tray icon.
    fn say_still_running(self: &Here) {
        let mut tips: Map<String, Value> = self.store.read(TIPS_FILE).unwrap_or_default();
        if tips.get("stillRunning").is_some_and(|told| told == true) {
            return;
        }
        tips.insert("stillRunning".into(), true.into());
        self.write(TIPS_FILE, &tips);
        self.notice(still_running_notice(self.about.os));
    }

    /// macOS: with the setting on, a hidden main window leaves only the menu bar icon. Showing it brings the
    /// Dock icon back.
    pub fn dock_to_background(&self) {
        if self.settings().hide_dock_in_background && !self.window(WindowKind::Main).visible {
            self.shell.dock(false);
        }
    }

    // ---- the bar

    pub fn bar_from_shortcut(self: &Here) {
        self.used(UsageFeature::AskBar, calm_logic_host::usage::UsageSource::Shortcut);
        self.toggle_bar();
    }

    pub fn toggle_bar(self: &Here) {
        if self.window(WindowKind::Bar).visible {
            self.hide(WindowKind::Bar);
            return;
        }
        let at: Millis = now();
        let (width, height) = if self.liquid() { BAR_CARD } else { BAR_PAPER };
        // Its card does not say its height again when it comes back as it was.
        let kept = Some(self.window(WindowKind::Bar)).filter(|bar| bar.open).and_then(|bar| bar.bounds);
        let size = (width, kept.map_or(height, |bounds| bounds.height));
        self.place(WindowKind::Bar, Place::at(bar_place(self.shell.displays().at_pointer().area, size)));
        let fresh = !self.window(WindowKind::Bar).open;
        if !fresh {
            self.catch_up_bar();
        }
        self.show(WindowKind::Bar, true);
        if fresh {
            self.send_bar_data();
        }
        self.push(WindowKind::Bar, PushEvent::BarShown(at));
        // A code or a ring that ran out while it was hidden.
        self.bar_changed();
        self.refresh_glance();
    }

    pub fn resize_bar(&self, height: f32) {
        let bar = self.window(WindowKind::Bar);
        let (Some(bounds), true) = (bar.bounds, height.is_finite()) else { return };
        let height = f64::from(height).round().clamp(BAR_HEIGHTS.0, BAR_HEIGHTS.1);
        lock(&self.windows).at(WindowKind::Bar).bounds = Some(Rect { height, ..bounds });
        self.send(HostEvent::Window(WindowKind::Bar, WindowDo::Size { width: bounds.width as f32, height: height as f32 }));
    }

    // ---- the call card

    /// The card while the phone rings, and gone when it stops.
    pub fn show_call(self: &Here) {
        let ringing = self.focused().and_then(|phone| phone.live().call).is_some_and(|call| call.state == CallPhase::Ringing);
        if !ringing {
            return self.hide(WindowKind::Call);
        }
        // It was hidden since the last ring: it shows this call where the pointer is now.
        if !self.window(WindowKind::Call).visible {
            let liquid = self.liquid();
            let area = self.shell.displays().at_pointer().area;
            let corner = lock(&self.windows).places.call_corner(self.about.os);
            let size = if liquid { CALL_CARD } else { CALL_PAPER };
            self.place(WindowKind::Call, Place::at(corner.place(area, size, call_margin(liquid))));
        }
        self.show(WindowKind::Call, false);
    }

    // ---- the phone camera

    pub fn show_camera(self: &Here) {
        if !self.window(WindowKind::Camera).open {
            let area = self.shell.displays().at_pointer().area;
            let bounds = self.saved_place(Placed::Camera).unwrap_or_else(|| centered(area, CAMERA_SIZE));
            self.place(WindowKind::Camera, Place { min: Some(CAMERA_MIN), ..Place::at(bounds) });
        }
        self.show(WindowKind::Camera, true);
    }

    // ---- the banners

    /// Gets the banner window on screen for a card that is about to come; it takes the cards' height once
    /// their page has measured them.
    pub fn show_banner_window(self: &Here) {
        lock(&self.windows).banner_idle += 1;
        if !self.window(WindowKind::Banner).visible {
            self.place_banners(1.0);
            self.shell.banner_mouse(false);
            self.show(WindowKind::Banner, false);
        }
    }

    /// The window follows its cards: placed on its display as it appears, gone when they are.
    pub fn banner_height(self: &Here, height: f32) {
        let window = self.window(WindowKind::Banner);
        if !window.open || !height.is_finite() {
            return;
        }
        if height > 0.0 {
            self.place_banners(f64::from(height));
            if !window.visible {
                self.show(WindowKind::Banner, false);
            }
            return;
        }
        self.shell.banner_keyboard(false);
        self.shell.banner_mouse(false);
        self.hide(WindowKind::Banner);
        let count = {
            let mut windows = lock(&self.windows);
            windows.banner_idle += 1;
            windows.banner_idle
        };
        self.after(Duration::from_millis(IDLE_CLOSE_MS), move |engine| {
            if lock(&engine.windows).banner_idle == count {
                engine.close(WindowKind::Banner);
            }
        });
    }

    /// The display with the pointer as the window appears and the one it is on after that, or always the main one.
    fn place_banners(&self, height: f64) {
        let settings = self.settings();
        let displays = self.shell.displays();
        let window = self.window(WindowKind::Banner);
        let display = match (settings.banner_display, window.bounds.filter(|_| window.visible)) {
            (BannerDisplay::Main, _) => displays.all[0],
            (BannerDisplay::Pointer, Some(bounds)) => displays.of(bounds),
            (BannerDisplay::Pointer, None) => displays.at_pointer(),
        };
        let place = banners_place(display.area, height, settings.banner_corner);
        debug_assert!(place.width <= BANNER_WIDTH);
        self.place(WindowKind::Banner, Place::at(place));
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_window_belongs_to_the_display_most_of_it_is_on_and_the_pointer_to_the_nearest() {
        let display = |id, x| Display { id, bounds: Rect::new(x, 0.0, 1000.0, 800.0), area: Rect::new(x, 0.0, 1000.0, 760.0), scale: 1.0 };
        let displays = |pointer| Displays { all: vec![display(1, 0.0), display(2, 1000.0)], pointer };
        for (rect, id) in [
            (Rect::new(10.0, 10.0, 100.0, 100.0), 1),
            (Rect::new(900.0, 10.0, 300.0, 100.0), 2),
            (Rect::new(2100.0, 10.0, 300.0, 100.0), 2),
            (Rect::new(-900.0, 10.0, 300.0, 100.0), 1),
        ] {
            assert_eq!(displays((0.0, 0.0)).of(rect).id, id, "{rect:?}");
        }
        for (pointer, id) in [((5.0, 5.0), 1), ((1500.0, 5.0), 2), ((2500.0, 900.0), 2)] {
            assert_eq!(displays(pointer).at_pointer().id, id, "{pointer:?}");
        }
    }
}
