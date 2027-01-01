//! The windows: made when they are first shown, placed where the engine says, and what becomes of them told back.
//!
//! Everything here runs on the UI thread, in the order the engine asked, since its events and its [`Shell`]
//! calls both come through [`rune::AppHandle::update_if`].
//!
//! [`Shell`]: calm_host::Shell

use std::collections::HashMap;
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, Instant};

use calm_host::shell::{Float, Place, WindowChange};
use calm_host::{HostHandle, ShellEvent};
use calm_logic_host::appmenu::Role;
use calm_logic_host::placement::Rect;
use calm_types::action::WindowDo;
use calm_types::bridge::{Look, OsName};
use calm_types::{Snapshot, WindowKind};
use calm_ui::{Change, Page, Ui};
use calm_windows::{Focus, Layer, WindowSpec};
use rune::{
    AppHandle, CloseResponse, Cx, El, Key, KeyEvent, MessageDialog, Mods, PointerPress, SharedWindowSpec, SystemMaterial, Tx, WindowHandle,
    WindowOptions, WindowPlacement,
};

use crate::keys::{self, MAC};
use crate::link::Link;
use crate::menu::{self, Does};
use crate::screens::Screens;
use crate::{bench, joined};

/// The bar is made this long after the start, so it opens at once and the start stays quick.
const PREPARE_BAR: Duration = Duration::from_millis(1500);
/// What the window manager still says of a move the app made itself.
const OWN_MOVE: Duration = Duration::from_millis(250);

const ALL: [WindowKind; 6] =
    [WindowKind::Main, WindowKind::Bar, WindowKind::Call, WindowKind::Mirror, WindowKind::Banner, WindowKind::Camera];

#[derive(Default)]
struct Window {
    handle: Option<WindowHandle>,
    shown: bool,
    minimized: bool,
    /// Where the engine wants it, for when it is made.
    place: Option<Place>,
    /// Where it is, as far as the engine knows.
    at: Option<Rect>,
    placed: Option<Instant>,
    /// Its next frame moves what a change from outside brought.
    moves: bool,
}

/// Surfaces of the system's glass in one window: every banner of an opened stack is one.
pub const GLASS: usize = 16;

/// The app's own slot in the windows' state.
pub struct Windows {
    app: AppHandle<Ui>,
    pub link: Link,
    screens: Arc<Screens>,
    list: HashMap<WindowKind, Window>,
    float: Float,
    /// Whether windows are made on the Mac's glass. `None` until the first state.
    liquid: Option<bool>,
    /// The Mac's own setting, as last told to the engine.
    reduced: AtomicBool,
    /// Alt went down by itself, with nothing pressed since.
    alt: bool,
    mods: Mods,
    /// Waits for its window's turn, since a menu and a dialog belong to the window that opens them.
    turns: Vec<(WindowKind, Change)>,
}

impl Page for Windows {
    fn on_state(ui: &mut Ui, _before: &Snapshot, _tx: &mut Tx) {
        look_changed(ui);
    }
}

fn key(kind: WindowKind) -> &'static str {
    match kind {
        // Rune keeps "main" for the app's own window, which never opens.
        WindowKind::Main => "calmos",
        WindowKind::Bar => "bar",
        WindowKind::Call => "call",
        WindowKind::Mirror => "mirror",
        WindowKind::Banner => "banner",
        WindowKind::Camera => "camera",
    }
}

fn kind_of(tx: &Tx) -> Option<WindowKind> {
    let name = tx.window_key()?;
    ALL.into_iter().find(|kind| key(*kind) == name)
}

fn is_liquid(snap: &Snapshot) -> bool {
    snap.os == OsName::Darwin && snap.settings.look == Look::Liquid
}

impl Windows {
    pub fn new(app: AppHandle<Ui>, link: Link, screens: Arc<Screens>) -> Self {
        let float = Float { on_top: false, all_desktops: false };
        Self {
            app,
            link,
            screens,
            list: HashMap::new(),
            float,
            liquid: None,
            reduced: AtomicBool::new(false),
            alt: false,
            mods: Mods::NONE,
            turns: Vec::new(),
        }
    }

    /// A global shortcut took the keys, and only its modifiers come to the window.
    pub fn shortcut_pressed(&mut self) {
        self.alt = false;
    }

    pub fn begun(&self) -> bool {
        self.liquid.is_some()
    }

    /// The first state is here, and with it the look windows are made with.
    pub fn begin(&mut self, snap: &Snapshot) -> Arc<HostHandle> {
        self.liquid = Some(is_liquid(snap));
        prepare_bar(&self.app);
        self.link.wait().clone()
    }

    fn at(&mut self, kind: WindowKind) -> &mut Window {
        self.list.entry(kind).or_default()
    }

    fn open(&self, kind: WindowKind) -> Option<&WindowHandle> {
        self.list.get(&kind)?.handle.as_ref()
    }

    fn tell(&self, kind: WindowKind, change: WindowChange) {
        self.link.tell(ShellEvent::Window(kind, change));
    }
}

// ---- what the engine asks

pub fn is_shown(ui: &Ui, kind: WindowKind) -> bool {
    ui.page::<Windows>().list.get(&kind).is_some_and(|window| window.shown && window.handle.is_some())
}

/// Runs a change as if it came from this window, or right away when the window is not there.
pub fn in_window(ui: &mut Ui, tx: &mut Tx, kind: WindowKind, change: impl FnOnce(&mut Ui, &mut Tx) + Send + 'static) {
    if is_shown(ui, kind) {
        ui.page_mut::<Windows>().turns.push((kind, Box::new(change)));
    } else {
        change(ui, tx);
    }
}

/// Changes the state from outside any window. Rune keeps the motion asked for to one window, often a hidden one,
/// and the others jump: here every window on screen moves.
pub fn update(app: &AppHandle<Ui>, change: impl FnOnce(&mut Ui, &mut Tx) + Send + 'static) {
    app.update(move |ui, tx| {
        change(ui, tx);
        if tx.asked_motion {
            ui.page_mut::<Windows>().list.values_mut().filter(|window| window.shown).for_each(|window| window.moves = true);
        }
    });
}

/// What waited for the window whose turn it is.
pub fn take_turn(ui: &mut Ui, tx: &mut Tx) -> bool {
    let Some(kind) = kind_of(tx) else { return false };
    let windows = ui.page_mut::<Windows>();
    let moves = windows.list.get_mut(&kind).is_some_and(|window| std::mem::take(&mut window.moves));
    if moves {
        tx.animated();
    }
    if windows.turns.is_empty() {
        return moves;
    }
    let (due, wait) = std::mem::take(&mut windows.turns).into_iter().partition(|(of, _)| *of == kind);
    windows.turns = wait;
    let due: Vec<(WindowKind, Change)> = due;
    let any = moves || !due.is_empty();
    for (_, change) in due {
        change(ui, tx);
    }
    any
}

pub fn carry_out(ui: &mut Ui, kind: WindowKind, what: WindowDo) {
    match what {
        WindowDo::Show => show(ui, kind, true),
        WindowDo::ShowInactive => show(ui, kind, false),
        WindowDo::Hide => {
            let windows = ui.page_mut::<Windows>();
            let window = windows.at(kind);
            if let Some(handle) = &window.handle {
                handle.hide();
            }
            if std::mem::take(&mut window.shown) {
                windows.tell(kind, WindowChange::Hidden);
            }
            ui.window_hidden(kind);
        }
        WindowDo::Close => close(ui, kind),
        WindowDo::Size { width, height } => {
            let window = ui.page_mut::<Windows>().at(kind);
            let Some(mut place) = window.place else { return };
            (place.bounds.width, place.bounds.height) = (width.into(), height.into());
            self::place(ui, kind, place);
        }
    }
}

fn show(ui: &mut Ui, kind: WindowKind, take_keyboard: bool) {
    let made = ui.page::<Windows>().open(kind).is_none();
    if made {
        make(ui, kind, Some(take_keyboard));
    }
    let windows = ui.page_mut::<Windows>();
    let window = windows.at(kind);
    if let (false, Some(handle)) = (made, &window.handle) {
        present(handle, kind, take_keyboard);
    }
    window.minimized = false;
    if !std::mem::replace(&mut window.shown, true) {
        windows.tell(kind, WindowChange::Shown);
    }
}

fn present(handle: &WindowHandle, kind: WindowKind, take_keyboard: bool) {
    if take_keyboard {
        return handle.open();
    }
    #[cfg(target_os = "linux")]
    if spec_of(kind, false).overlay {
        x11_id(handle, crate::x11::quiet);
    }
    #[cfg(not(target_os = "linux"))]
    let _ = kind;
    handle.show();
}

fn close(ui: &mut Ui, kind: WindowKind) {
    let window = ui.page_mut::<Windows>().at(kind);
    window.shown = false;
    window.minimized = false;
    if let Some(handle) = window.handle.take() {
        handle.close();
    }
    if ui.page::<Windows>().list.get(&kind).is_some_and(|window| window.at.is_some()) {
        ui.page_mut::<Windows>().at(kind).at = None;
    }
    ui.window_closed(kind);
}

pub fn place(ui: &mut Ui, kind: WindowKind, place: Place) {
    let window = ui.page_mut::<Windows>().at(kind);
    window.place = Some(place);
    window.at = Some(place.bounds);
    window.placed = Some(Instant::now());
    let Some(handle) = &window.handle else { return };
    let Rect { x, y, width, height } = place.bounds;
    if let Some((width, height)) = place.min {
        handle.set_size_limits(Some((width as f32, height as f32)), None);
    }
    handle.set_aspect_ratio(place.aspect.map(|_| (width as f32, height as f32)));
    let size = (width as f32, height as f32);
    if place.animate && MAC {
        handle.set_frame([x as f32, y as f32, size.0, size.1], Some(rune::tok::motion::DEFAULT));
    } else if spec_of(kind, false).bare {
        handle.set_outer_frame((x, y), size);
    } else {
        // The engine's size is the page's, without the title bar the window manager adds.
        handle.set_logical_position((x, y));
        handle.resize_instant(size);
    }
}

pub fn float_mirror(ui: &mut Ui, float: Float) {
    let windows = ui.page_mut::<Windows>();
    windows.float = float;
    if let Some(handle) = windows.open(WindowKind::Mirror) {
        handle.set_always_on_top(float.on_top);
        handle.set_collection_behavior(Some(mac_desktops(float.all_desktops)));
    }
}

/// A banner takes the keyboard for a typed reply only.
pub fn banner_keyboard(ui: &mut Ui, on: bool) {
    // A window manager gives the keyboard back by itself when the window hides.
    if let (true, Some(handle)) = (on, ui.page::<Windows>().open(WindowKind::Banner)) {
        handle.focus();
    }
}

pub fn banner_mouse(ui: &mut Ui, on: bool) {
    if cfg!(target_os = "linux") {
        return;
    }
    if let Some(handle) = ui.page::<Windows>().open(WindowKind::Banner) {
        let _ = handle.set_click_through(!on);
    }
}

/// Makes the bar ahead of its first use, hidden.
fn prepare_bar(app: &AppHandle<Ui>) {
    let app = app.clone();
    std::thread::spawn(move || {
        std::thread::sleep(PREPARE_BAR);
        app.update_if(|ui, _| {
            if ui.page::<Windows>().open(WindowKind::Bar).is_none() {
                make(ui, WindowKind::Bar, None);
            }
            false
        });
    });
}

/// macOS: glass can only be set up as a window is made. The main window is made again in place; the engine
/// closes the bar and the call card, which are made again when they show.
fn look_changed(ui: &mut Ui) {
    let liquid = is_liquid(&ui.snap);
    let windows = ui.page_mut::<Windows>();
    if windows.liquid.replace(liquid) == Some(liquid) {
        return;
    }
    let app = windows.app.clone();
    let main = windows.at(WindowKind::Main);
    let (shown, at) = (main.shown, main.at);
    if let Some(old) = main.handle.take() {
        if let (Some(place), Some(at)) = (&mut main.place, at) {
            place.bounds = at;
        }
        make(ui, WindowKind::Main, shown.then_some(true));
        old.close();
    }
    close(ui, WindowKind::Bar);
    close(ui, WindowKind::Call);
    prepare_bar(&app);
}

// ---- making one

fn spec_of(kind: WindowKind, liquid: bool) -> WindowSpec {
    match kind {
        WindowKind::Main => WindowSpec {
            kind,
            title: "CalmOS",
            size: (1080.0, 740.0),
            min_size: Some((720.0, 520.0)),
            // A macOS 26 window with a title bar as tall as a toolbar.
            glass_radius: liquid.then_some(16.0),
            system_shadow: true,
            bare: false,
            layer: Layer::Normal,
            focus: Focus::Takes,
            place: calm_windows::Place::Remembered,
            overlay: false,
            click_through: false,
            kept: true,
        },
        WindowKind::Mirror => {
            let mirror = calm_mirror::spec();
            WindowSpec {
                kind,
                title: mirror.title,
                size: mirror.size,
                min_size: Some(mirror.min_size),
                glass_radius: None,
                system_shadow: mirror.system_shadow,
                bare: mirror.frameless,
                layer: Layer::Normal,
                focus: Focus::Takes,
                place: calm_windows::Place::Remembered,
                overlay: false,
                click_through: false,
                kept: false,
            }
        }
        WindowKind::Bar => calm_windows::bar::spec(liquid),
        WindowKind::Banner => calm_windows::banners::spec(liquid),
        WindowKind::Call => calm_windows::call::spec(liquid),
        WindowKind::Camera => calm_windows::camera::spec(liquid),
    }
}

/// The system's glass behind a window's page, on a Mac with Liquid glass.
fn on_glass(ui: &Ui, kind: WindowKind, page: El) -> El {
    match spec_of(kind, is_liquid(&ui.snap)).glass_radius {
        // On the page's own root: Rune tells only a window's root about its focus.
        Some(radius) => page.radius(radius).system_material(SystemMaterial::Glass),
        None => page,
    }
}

fn main_view(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    if MAC {
        let windows = ui.page::<Windows>();
        let reduced = cx.system_reduced_transparency();
        if windows.reduced.swap(reduced, Ordering::Relaxed) != reduced {
            windows.link.tell(ShellEvent::ReducedTransparency(reduced));
        }
    }
    let page = calm_ui::shell::main_view(ui, cx);
    on_glass(ui, WindowKind::Main, page)
}

fn bar_view(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    let page = calm_windows::bar::view(ui, cx);
    on_glass(ui, WindowKind::Bar, page)
}

fn call_view(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    let page = calm_windows::call::view(ui, cx);
    on_glass(ui, WindowKind::Call, page)
}

/// `NSWindowCollectionBehavior`: on every desktop and over full screen apps.
const fn mac_desktops(all: bool) -> usize {
    if all { 1 | 1 << 8 } else { 0 }
}

/// `show` is whether it opens with the keyboard; `None` makes it hidden.
fn make(ui: &mut Ui, kind: WindowKind, show: Option<bool>) {
    let windows = ui.page_mut::<Windows>();
    let (liquid, float, app) = (windows.liquid == Some(true), windows.float, windows.app.clone());
    let spec = spec_of(kind, liquid);
    let window = windows.at(kind);
    let size = window.place.map_or(spec.size, |place| (place.bounds.width as f32, place.bounds.height as f32));
    let view = match kind {
        WindowKind::Main => main_view,
        WindowKind::Bar => bar_view,
        WindowKind::Call => call_view,
        WindowKind::Banner => calm_windows::banners::view,
        WindowKind::Mirror => calm_mirror::view,
        WindowKind::Camera => calm_windows::camera::view,
    };
    let see_through = spec.bare && (kind != WindowKind::Mirror || !calm_mirror::opaque());
    // A window for a glance keeps its hints from before it is first on screen.
    let hidden_first = spec.overlay || show.is_none();
    let on_top = spec.layer != Layer::Normal || kind == WindowKind::Mirror && float.on_top;
    let (level, behavior) = match spec.layer {
        Layer::Normal if kind == WindowKind::Mirror => (None, mac_desktops(float.all_desktops)),
        Layer::Normal => (None, 0),
        Layer::OnTop => (Some(3), mac_desktops(true)),
        // The level of the system's own menus.
        Layer::AboveAll => (Some(101), mac_desktops(true)),
    };
    let panel = spec.overlay;
    let min = window.place.and_then(|place| place.min).map(|(width, height)| (width as f32, height as f32)).or(spec.min_size);
    let options = WindowOptions::default()
        .transparent(see_through || spec.glass_radius.is_some())
        .borderless(spec.bare)
        .click_through(spec.click_through && !cfg!(target_os = "linux"))
        .always_on_top(on_top)
        .resizable(spec.min_size.is_some())
        .min_size(min.unwrap_or((0.0, 0.0)))
        .visible(!hidden_first)
        .macos(|mac| {
            let mac = mac.nonactivating_panel(panel).shadow(spec.system_shadow).accepts_first_mouse(kind == WindowKind::Banner);
            let mac = if let Some(level) = level { mac.level(level) } else { mac };
            if behavior == 0 { mac } else { mac.collection_behavior(behavior) }
        })
        .windows(|windows| windows.skip_taskbar(panel).no_activate(spec.focus == Focus::WhenAsked))
        .linux(|linux| linux.skip_taskbar(panel));
    let mut made = SharedWindowSpec::new(key(kind), spec.title, size, view)
        .options(options)
        .poll(joined::poll)
        .on_key_capture(on_any_key)
        .on_key(on_key)
        .on_mods(on_mods)
        .on_focus(on_focus)
        .on_visibility(on_visibility)
        .on_close_request(on_close_request)
        .on_close(on_close)
        .on_open_failed(|_, why, _| eprintln!("a window could not open: {why}"))
        .on_placement(on_placement);
    made = match window.place {
        Some(place) => made.logical_position((place.bounds.x, place.bounds.y)),
        None => made.centered(),
    };
    if kind == WindowKind::Main && !spec.bare && MAC {
        made = made.titlebar(rune::Titlebar::new(52.0).traffic_lights(18.0, 20.0));
    }
    if kind == WindowKind::Main {
        made = made.compositor(calm_ui::lens::Lens::default());
    }
    if show == Some(false) && !hidden_first {
        made = made.open_inactive();
    }
    if hidden_first {
        made = made.on_created(move |handle| {
            #[cfg(target_os = "linux")]
            if spec.overlay {
                x11_id(&handle, |id| crate::x11::overlay(id, kind == WindowKind::Banner));
            }
            if let Some(take_keyboard) = show {
                present(&handle, kind, take_keyboard);
            }
        });
    }
    if kind == WindowKind::Mirror {
        made = made.on_ime(calm_mirror::on_ime);
    }
    if kind == WindowKind::Main && bench::on() {
        made = made.on_frame_encoded(bench::frame);
    }
    window.placed = Some(Instant::now());
    window.handle = Some(app.open_shared_window(made));
}

#[cfg(target_os = "linux")]
pub fn x11_id(window: &WindowHandle, run: impl FnOnce(u32)) {
    use rune::raw_window_handle::RawWindowHandle;
    let id = window.with_raw_handle(|handle| match handle.as_raw() {
        RawWindowHandle::Xcb(window) => Some(window.window.get()),
        RawWindowHandle::Xlib(window) => u32::try_from(window.window).ok(),
        _ => None,
    });
    if let Ok(Some(id)) = id {
        run(id);
    }
}

// ---- what becomes of them

fn on_focus(ui: &mut Ui, on: bool, tx: &mut Tx) {
    tx.live_only();
    let Some(kind) = kind_of(tx) else { return };
    let windows = ui.page_mut::<Windows>();
    windows.alt = false;
    if windows.at(kind).handle.is_some() {
        windows.tell(kind, if on { WindowChange::Focused } else { WindowChange::Blurred });
    }
}

fn on_visibility(ui: &mut Ui, seen: bool, tx: &mut Tx) {
    let Some(kind) = kind_of(tx) else { return };
    if kind == WindowKind::Main {
        calm_page_setup::window_shown(ui, seen, tx);
        calm_page_day::window_shown(ui, seen, tx);
    } else {
        tx.live_only();
    }
    // A window that closes is said to be out of sight too.
    if kind == WindowKind::Mirror && is_shown(ui, kind) {
        calm_mirror::window_seen(ui, seen, tx);
    }
    let minimized = ui.page::<Windows>().open(kind).and_then(WindowHandle::is_minimized);
    if let Some(minimized) = minimized {
        took_minimized(ui, kind, minimized);
    }
    if kind == WindowKind::Camera {
        calm_windows::camera::window_seen(ui, seen);
    }
}

fn took_minimized(ui: &mut Ui, kind: WindowKind, minimized: bool) {
    let windows = ui.page_mut::<Windows>();
    let window = windows.at(kind);
    if window.shown && std::mem::replace(&mut window.minimized, minimized) != minimized {
        windows.tell(kind, if minimized { WindowChange::Minimized } else { WindowChange::Restored });
    }
}

fn on_close_request(ui: &mut Ui, tx: &mut Tx) -> CloseResponse {
    if let Some(kind) = kind_of(tx) {
        ui.page::<Windows>().tell(kind, WindowChange::CloseAsked);
    }
    CloseResponse::Defer
}

fn on_close(ui: &mut Ui, tx: &mut Tx) {
    let Some(kind) = kind_of(tx) else { return };
    let windows = ui.page_mut::<Windows>();
    // A window the engine closed is out of the list already, and there may be a new one in its place.
    if windows.open(kind).is_some_and(WindowHandle::is_closed) {
        *windows.at(kind) = Window::default();
        windows.tell(kind, WindowChange::Closed);
    }
}

/// Moves and sizes the person makes. The app's own are not told, nor is a window that fills the screen for a while.
fn on_placement(ui: &mut Ui, now: WindowPlacement, tx: &mut Tx) -> bool {
    let Some(kind) = kind_of(tx) else { return false };
    if !MAC {
        ui.page::<Windows>().screens.take(&rune::displays());
    }
    took_minimized(ui, kind, now.minimized);
    let windows = ui.page_mut::<Windows>();
    let window = windows.at(kind);
    if !window.shown || now.minimized || now.maximized || now.full_screen {
        return false;
    }
    let at = Rect::new(
        f64::from(now.position.0) / now.scale,
        f64::from(now.position.1) / now.scale,
        f64::from(now.content_size.0) / now.scale,
        f64::from(now.content_size.1) / now.scale,
    );
    let before = window.at.replace(at);
    if window.placed.is_some_and(|placed| placed.elapsed() < OWN_MOVE) {
        return false;
    }
    let near = |a: f64, b: f64| (a - b).abs() < 1.5;
    if before.is_none_or(|before| !near(before.width, at.width) || !near(before.height, at.height)) {
        windows.tell(kind, WindowChange::Resized(at));
    } else if before.is_none_or(|before| !near(before.x, at.x) || !near(before.y, at.y)) {
        windows.tell(kind, WindowChange::Moved(at));
    }
    false
}

// ---- keys and menus

/// Also a key the page takes, as Alt+Left in Phone files: letting go of Alt after it must not show the menu.
fn on_any_key(ui: &mut Ui, _: &KeyEvent, _: &mut Tx) -> bool {
    ui.page_mut::<Windows>().alt = false;
    false
}

/// The app menu's shortcuts, wherever the page has no use for the key. On the Mac the menu bar takes them.
fn on_key(ui: &mut Ui, event: &KeyEvent, tx: &mut Tx) -> bool {
    if MAC {
        return false;
    }
    if matches!(event.key, Key::Function(10)) && event.mods == Mods::NONE && kind_of(tx) == Some(WindowKind::Main) {
        open_app_menu(ui, tx);
        return true;
    }
    if !matches!(event.key, Key::Command(_)) {
        return false;
    }
    let menu = menu::app_menu_now(&ui.snap, false);
    let does = menu::taken(&menu, &|accelerator| keys::pressed(accelerator, event, ui.snap.os)).cloned();
    match does {
        // What is left of these are keys no text field wanted.
        Some(Does::Role(Role::Undo | Role::Redo | Role::Cut | Role::Copy | Role::Paste | Role::PastePlain | Role::SelectAll)) | None => {
            false
        }
        Some(does) => {
            run(ui, tx, &does);
            true
        }
    }
}

/// Alt pressed and let go by itself shows the app menu on Windows and Linux.
fn on_mods(ui: &mut Ui, mods: Mods, tx: &mut Tx) {
    if MAC || kind_of(tx) != Some(WindowKind::Main) {
        return;
    }
    let windows = ui.page_mut::<Windows>();
    let before = std::mem::replace(&mut windows.mods, mods);
    if before == mods {
        return;
    }
    let was = std::mem::replace(&mut windows.alt, before == Mods::NONE && mods == Mods { alt: true, ..Mods::NONE });
    if was && mods == Mods::NONE {
        if ui.menu_open() { ui.close_menu() } else { open_app_menu(ui, tx) }
    }
}

fn open_app_menu(ui: &mut Ui, tx: &mut Tx) {
    ui.open_menu(WindowKind::Main, tx, PointerPress { x: 8.0, y: 8.0 }, |ui| menu::kit(&menu::app_menu_now(&ui.snap, false)));
}

/// What a menu item does.
pub fn run(ui: &mut Ui, tx: &mut Tx, does: &Does) {
    let windows = ui.page::<Windows>();
    let role = match does {
        Does::Tell(event) => return windows.link.tell(event.clone()),
        Does::Role(role) => *role,
    };
    let edit = |tx: &mut Tx, letter: char, shift: bool| {
        tx.send_key(KeyEvent { key: Key::Command(letter), mods: Mods { cmd: true, ctrl: !MAC, logo: MAC, shift, ..Mods::NONE } });
    };
    match role {
        Role::Quit => windows.link.tell(ShellEvent::Quit),
        Role::CloseWindow => windows.tell(kind_of(tx).unwrap_or(WindowKind::Main), WindowChange::CloseAsked),
        Role::Minimize => tx.minimize(),
        Role::Zoom => tx.toggle_maximized(),
        Role::Undo => edit(tx, 'z', false),
        Role::Redo if cfg!(windows) => edit(tx, 'y', false),
        Role::Redo => edit(tx, 'z', true),
        Role::Cut => edit(tx, 'x', false),
        Role::Copy => edit(tx, 'c', false),
        Role::Paste => edit(tx, 'v', false),
        Role::PastePlain => edit(tx, 'v', true),
        Role::SelectAll => edit(tx, 'a', false),
        Role::Delete => tx.send_key(KeyEvent { key: Key::Delete, mods: Mods::NONE }),
        Role::About => {
            let version = format!("Version {}", ui.snap.version);
            std::thread::spawn(move || MessageDialog::new("CalmOS").detail(version).show());
        }
        // The Mac's menu bar has these from the system.
        Role::Hide | Role::HideOthers | Role::ShowAll | Role::BringAllToFront => {}
    }
}

/// A menu at a point of a window's page, or under the pointer.
pub fn popup(ui: &mut Ui, tx: &mut Tx, kind: WindowKind, entries: Vec<menu::Entry>, at: Option<(f32, f32)>) {
    let windows = ui.page::<Windows>();
    let displays = windows.screens.now();
    let corner = windows.list.get(&kind).and_then(|window| window.at).unwrap_or(displays.all[0].area);
    let inside = at.unwrap_or(((displays.pointer.0 - corner.x) as f32, (displays.pointer.1 - corner.y) as f32));
    let press = PointerPress { x: inside.0, y: inside.1 };
    if rune::popup_menu_supported() {
        let mut picks = Vec::new();
        let menu = menu::popup(&entries, &mut picks);
        tx.popup_menu(menu, press, move |ui: &mut Ui, picked, tx| {
            if let Some(does) = picked.and_then(|id| menu::picked(&picks, id)) {
                run(ui, tx, does);
            }
        });
    } else if calm_system::system::is_wayland() {
        // No window can place itself there, so the menu stays inside.
        ui.open_menu(kind, tx, press, move |_| menu::kit(&entries));
    } else {
        let at = (corner.x + f64::from(inside.0), corner.y + f64::from(inside.1));
        let on = |display: &&calm_host::shell::Display| {
            let area = display.bounds;
            at.0 >= area.x && at.0 < area.x + area.width && at.1 >= area.y && at.1 < area.y + area.height
        };
        let display = *displays.all.iter().find(on).unwrap_or(&displays.all[0]);
        let app = windows.app.clone();
        crate::popup::open(ui, &app, entries, at, &display);
    }
}
