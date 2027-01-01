//! What the engine needs of the process that draws the windows, and what that process tells it.
//!
//! The app implements [`Shell`] and calls [`HostHandle::tell`](crate::HostHandle::tell) with a [`ShellEvent`]
//! for everything that happens outside a page: a tray pick, a window moved, the computer woke.
//!
//! Threads: every [`Shell`] method is called on the engine's own thread and must come back within a
//! millisecond or two, since phones wait meanwhile. A method that has to ask the UI thread, or the
//! system, for longer returns a [`Boxed`] future, which any thread may finish. None of them may call
//! back into the engine before returning.
//!
//! Windows: the engine decides when a window shows ([`HostEvent::Window`](calm_types::HostEvent)) and
//! where ([`Shell::place`]), the app makes and draws it. `Show` and `ShowInactive` make the window when
//! there is none, bring a minimised one back, and `Show` also takes the keyboard. The app keeps one
//! window of each kind at most and tells the engine what became of it with [`ShellEvent::Window`]. A
//! close the person asks for (the red button, Cmd+W, Alt+F4) is never carried out by the app itself:
//! it tells [`WindowChange::CloseAsked`] and the engine answers with `Hide` or `Close`. A `Push` can
//! follow the `Show` that makes its window at once: the app keeps it until the page is there. The
//! banner window is one pixel high until its page has measured the first card.

use std::path::PathBuf;

use calm_devices::computer::MacRecordAccess;
use calm_logic_host::appmenu::{AppCommand, AppItem};
use calm_logic_host::banners::{FromApp, SystemNote};
use calm_logic_host::menu::MenuItem;
use calm_logic_host::placement::Rect;
use calm_logic_host::traymenu::{TrayCommand, TrayItem};
use calm_logic_mirror::menu as mirror_menu;
use calm_system::Power;
use calm_types::WindowKind;

pub use calm_system::machine::Boxed;

/// Everything only the UI side can do. See the module docs for the threading rules.
pub trait Shell: Send + Sync {
    // ---- windows

    /// The displays as they are now, and the pointer. Cached by the app, so asking costs nothing.
    fn displays(&self) -> Displays;
    /// Sizes and places a window, there or not: a window made later opens with the last place given here.
    /// Moves the app makes for this are not told back as [`WindowChange::Moved`] or `Resized`.
    fn place(&self, window: WindowKind, place: Place);
    /// The phone screen window's level; like [`Shell::place`], it may come before the window is made: above other windows, and on every desktop (macOS only).
    fn float_mirror(&self, float: Float);
    /// Whether the banner window can take the keyboard, for a typed reply. Turning it off hands the
    /// keyboard back to the app in front.
    fn banner_keyboard(&self, on: bool);
    /// Whether clicks land on the banner window or go through to what is below it. Not used on Linux.
    fn banner_mouse(&self, on: bool);
    /// macOS: CalmOS comes in front of the other apps, for something the person did outside its windows.
    /// Nothing elsewhere.
    fn come_forward(&self);
    /// macOS: the Dock icon. Nothing elsewhere.
    fn dock(&self, shown: bool);

    // ---- menus and the tray

    /// The tray icon with its menu. Called only when something in it changed; the first call makes it.
    fn tray(&self, tray: Tray);
    /// macOS: a code beside the menu bar icon, in digits of one width, or "" for none.
    fn tray_title(&self, title: &str);
    /// macOS: the app menu. Called only when something in it changed.
    fn app_menu(&self, items: Vec<AppItem>);
    /// A menu over a window. A pick comes back as [`ShellEvent::MirrorMenu`] or [`ShellEvent::BannerMenu`].
    fn popup(&self, menu: Popup);

    // ---- the system's own notifications, where CalmOS can't draw banners

    /// False on Wayland, where no window can place itself: notifications then go to the system.
    fn draws_banners(&self) -> bool;
    /// Shows one, in place of an earlier one with the same id. What the person does with it comes back
    /// as [`ShellEvent::Notification`].
    fn notify(&self, note: Notification);
    fn unnotify(&self, id: &str);

    // ---- the clipboard

    /// "" when it holds no text.
    fn clip_text(&self) -> Boxed<String>;
    /// The names of what is on it, as the system gives them (`image/png`, `public.tiff`, `text/uri-list`).
    /// A copied picture lists `image/png` when it can be read as one, whatever it is stored as.
    fn clip_types(&self) -> Boxed<Vec<String>>;
    /// The bytes under one of [`Shell::clip_types`]. `image/png` converts when it has to.
    fn clip_bytes(&self, kind: &str) -> Boxed<Option<Vec<u8>>>;
    /// A count that changes with every copy, asked without reading what was copied. `None` where the system keeps none.
    fn clip_count(&self) -> Option<u64>;
    /// Calls `copied`, from any thread, after every copy until the answer is dropped. `None` where the system does not
    /// tell of each one; the clipboard is then looked at every second.
    fn on_copy(&self, copied: Box<dyn Fn() + Send + Sync>) -> Boxed<Option<Box<dyn Send>>>;
    /// Files another app copied, whether or not they are still there.
    fn clip_files(&self) -> Boxed<Vec<PathBuf>>;
    /// False when the system did not take it.
    fn set_clip(&self, clip: Clip) -> Boxed<bool>;

    // ---- files and other apps

    /// A web or `x-apple.systempreferences:` address in the app for it.
    fn open_url(&self, url: &str);
    /// A file or folder with the system's app for it. False when none opened it.
    fn open_path(&self, path: PathBuf) -> Boxed<bool>;
    /// The file selected in its folder.
    fn reveal(&self, path: PathBuf);
    /// To the Trash or Recycle Bin. False when it could not go there; it is then still where it was.
    fn trash(&self, path: PathBuf) -> Boxed<bool>;
    /// Whether some app here opens addresses of this scheme, such as `whatsapp`.
    fn opens_scheme(&self, scheme: &str) -> bool;
    /// The open dialog, over `over` when it is there. `None` when cancelled.
    fn choose(&self, over: WindowKind, choose: Choose) -> Boxed<Option<PathBuf>>;
    /// A question in a dialog with two buttons; true for `yes`.
    fn confirm(&self, question: Question) -> Boxed<bool>;
    /// Starts dragging a file out of a window whose button is held, under the picture given (PNG bytes).
    /// False when the drag could not begin.
    fn drag_out(&self, from: WindowKind, file: PathBuf, picture: Vec<u8>) -> Boxed<bool>;
    /// Turns the phone camera's encoded picture into frames for the virtual camera, with the app's decoder.
    fn camera_frames(&self) -> std::sync::Arc<dyn calm_devices::vcam::feed::FrameSource>;
    /// macOS: an app's own icon as PNG bytes, 36 px. `None` elsewhere.
    fn app_icon(&self, app: PathBuf) -> Boxed<Option<Vec<u8>>>;

    // ---- the computer

    /// Takes a global shortcut (`CommandOrControl+Shift+Space`). False when the system or another app
    /// has it. A press comes back as [`ShellEvent::Shortcut`] with the same text.
    fn register_key(&self, accelerator: &str) -> bool;
    fn unregister_key(&self, accelerator: &str);
    /// Seconds since the last key press or pointer move.
    fn idle_seconds(&self) -> u64;
    fn screen_locked(&self) -> bool;
    /// macOS: whether CalmOS may record sound. [`MacRecordAccess::Granted`] elsewhere.
    fn record_access(&self) -> MacRecordAccess;
    /// macOS: asks the person for it.
    fn ask_record_access(&self) -> Boxed<bool>;
}

/// What the app tells the engine, from any thread, with [`HostHandle::tell`](crate::HostHandle::tell).
#[derive(Clone, Debug, PartialEq)]
pub enum ShellEvent {
    Window(WindowKind, WindowChange),
    /// The tray icon itself was clicked. Not told on macOS, where a click opens its menu.
    TrayClicked,
    Tray(TrayCommand),
    /// Everything but [`AppCommand::Role`], which the app does itself.
    AppMenu(AppCommand),
    MirrorMenu(mirror_menu::MenuCommand),
    BannerMenu(FromApp),
    Shortcut(String),
    Notification {
        id: String,
        did: NotificationDid,
    },
    Power(Power),
    /// CalmOS was started again, or its Dock icon was clicked. The command line without the program.
    Started {
        args: Vec<String>,
        folder: PathBuf,
    },
    /// macOS: files from Open With, or dropped on the Dock or menu bar icon.
    Files(Vec<PathBuf>),
    /// macOS: Reduce transparency was turned on or off, or is on as CalmOS starts.
    ReducedTransparency(bool),
    /// A quit the person or the system asked for. The engine answers with `HostEvent::Quit` when done.
    Quit,
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub enum WindowChange {
    Shown,
    Hidden,
    Minimized,
    Restored,
    Focused,
    Blurred,
    /// Moved or resized by the person, as it happens; the outer bounds.
    Moved(Rect),
    Resized(Rect),
    CloseAsked,
    /// It is gone, whoever closed it.
    Closed,
}

#[derive(Clone, Debug, PartialEq)]
pub enum NotificationDid {
    Clicked,
    Replied(String),
    /// The place of the button in [`SystemNote::actions`].
    Action(usize),
}

#[derive(Clone, Debug, PartialEq)]
pub struct Displays {
    /// Never empty; the main display first.
    pub all: Vec<Display>,
    pub pointer: (f64, f64),
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Display {
    pub id: u64,
    pub bounds: Rect,
    /// Without the menu bar, the Dock and the taskbar.
    pub area: Rect,
    pub scale: f64,
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Place {
    pub bounds: Rect,
    /// Smallest width and height, when it changes with the place.
    pub min: Option<(f64, f64)>,
    /// Width over height the window keeps while resized, and the width and height left out of it.
    pub aspect: Option<(f64, (f64, f64))>,
    /// macOS moves there over a moment.
    pub animate: bool,
}

impl Place {
    pub const fn at(bounds: Rect) -> Self {
        Self { bounds, min: None, aspect: None, animate: false }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Float {
    pub on_top: bool,
    pub all_desktops: bool,
}

#[derive(Clone, Debug, PartialEq)]
pub struct Tray {
    pub tooltip: String,
    pub items: Vec<TrayItem>,
}

#[derive(Clone, Debug, PartialEq)]
pub enum Popup {
    /// Over the phone screen, at a point in its page or under the pointer.
    Mirror {
        items: Vec<mirror_menu::MenuItem>,
        at: Option<(f32, f32)>,
    },
    Banner {
        items: Vec<MenuItem<FromApp>>,
    },
}

#[derive(Clone, Debug, PartialEq)]
pub struct Notification {
    pub id: String,
    pub note: SystemNote,
    /// PNG bytes; the CalmOS icon when `None`.
    pub icon: Option<Vec<u8>>,
}

#[derive(Clone, Debug, PartialEq)]
pub enum Clip {
    Text(String),
    /// PNG bytes, read by other apps as a picture.
    Image(Vec<u8>),
    /// Files as the system's file manager copies them.
    Files(Vec<PathBuf>),
}

#[derive(Clone, Debug, PartialEq)]
pub enum Choose {
    /// One folder, with a button to make a new one.
    Folder { title: &'static str, button: &'static str, start: PathBuf },
    /// macOS: one `.app`, starting in /Applications.
    App { button: &'static str },
}

#[derive(Clone, Debug, PartialEq)]
pub struct Question {
    pub message: String,
    pub detail: String,
    pub yes: &'static str,
    pub no: &'static str,
}
