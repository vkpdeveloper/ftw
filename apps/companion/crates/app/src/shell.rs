//! What the engine asks of this computer's desktop, done with Rune. Every method comes back at once: what touches a
//! window goes to the UI thread, what may wait goes to a worker.

use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::{Sender, channel};
use std::sync::{Arc, Mutex, OnceLock};

use calm_devices::computer::MacRecordAccess;
use calm_devices::vcam::feed::FrameSource;
use calm_host::shell::{Boxed, Choose, Clip, Displays, Float, Notification, NotificationDid, Place, Popup, Question, Tray as TrayState};
use calm_host::{Shell, ShellEvent};
use calm_logic_host::appmenu::AppItem;
use calm_system::Power;
use calm_types::WindowKind;
use calm_types::bridge::OsName;
use calm_ui::Ui;
use rune::{
    AppHandle, ClipboardImage, ClipboardOffer, DragImage, DragItem, FileDialogOptions, FileDialogResult, MessageButton, MessageDialog,
    ShortcutId, Tray, TrayEvent, TrayIcon, TraySpec, Tx, clipboard,
};
use tokio::sync::oneshot;

use crate::frames::CameraFrames;
use crate::keys::{self, MAC};
use crate::link::{Link, lock};
use crate::menu::{self, Does};
use crate::screens::Screens;
use crate::windows::Windows;
use crate::{os, windows};

/// The name the system knows the app by, for its windows, notifications and tray.
pub const APP_ID: &str = "com.vkpdeveloper.calmos";
/// What the reply field and a button of a notification are called in its answer.
const REPLY: &str = "reply";

type Job = Box<dyn FnOnce() + Send>;

struct TrayNow {
    tray: Tray,
    picks: Arc<Mutex<Vec<Does>>>,
}

impl TrayNow {
    fn set(&self, items: Vec<rune::TrayItem>, picks: Vec<Does>, tooltip: String) {
        *lock(&self.picks) = picks;
        self.tray.set_menu(items);
        self.tray.set_tooltip(tooltip);
    }
}

pub struct NativeShell {
    app: AppHandle<Ui>,
    link: Link,
    screens: Arc<Screens>,
    os: OsName,
    locked: AtomicBool,
    /// Set once the app runs: the system takes no shortcut before that.
    running: Arc<OnceLock<()>>,
    keys: Mutex<HashMap<String, ShortcutId>>,
    tray: Arc<Mutex<Option<TrayNow>>>,
    /// Work that keeps its order: a notification taken away must not overtake the one that puts it up, nor a change
    /// of the tray the one that makes it.
    jobs: Sender<Job>,
}

impl NativeShell {
    pub fn new(app: AppHandle<Ui>, link: Link, screens: Arc<Screens>, name: &'static str, icon: PathBuf) -> Self {
        let (jobs, todo) = channel::<Job>();
        std::thread::Builder::new()
            .name("calm-shell".into())
            .spawn(move || {
                for job in todo {
                    job();
                }
            })
            .expect("the system starts threads");
        let told = link.clone();
        let _ = jobs.send(Box::new(move || {
            rune_notify::on_click(move |click| {
                let Some(id) = click.get("id") else { return };
                let did = match click.action() {
                    Some(REPLY) => NotificationDid::Replied(click.input(REPLY).unwrap_or_default().to_owned()),
                    Some(action) => match action.parse() {
                        Ok(place) => NotificationDid::Action(place),
                        Err(_) => return,
                    },
                    None => NotificationDid::Clicked,
                };
                told.tell(ShellEvent::Notification { id: id.to_owned(), did });
            });
            if let Err(why) = rune_notify::register(&rune_notify::Identity::new(APP_ID, name).icon(icon)) {
                eprintln!("notifications: {why}");
            }
        }));
        let running: Arc<OnceLock<()>> = Arc::default();
        let started = running.clone();
        app.update_if(move |_, _| {
            let _ = started.set(());
            false
        });
        let os = calm_system::THIS_OS;
        Self { app, link, screens, os, locked: AtomicBool::new(false), running, keys: Mutex::default(), tray: Arc::default(), jobs }
    }

    /// Sleep, wake and the lock screen, as the system says them.
    pub fn power(&self, power: Power) {
        match power {
            Power::ScreenLocked => self.locked.store(true, Ordering::Relaxed),
            Power::ScreenUnlocked => self.locked.store(false, Ordering::Relaxed),
            _ => {}
        }
        self.link.tell(ShellEvent::Power(power));
    }

    /// A change to the windows. It draws nothing by itself.
    fn change(&self, change: impl FnOnce(&mut Ui, &mut Tx) + Send + 'static) {
        self.app.update_if(move |ui, tx| {
            change(ui, tx);
            false
        });
    }

    fn job(&self, job: impl FnOnce() + Send + 'static) {
        let _ = self.jobs.send(Box::new(job));
    }
}

/// Runs what may wait on a thread of its own.
fn away<T: Default + Send + 'static>(work: impl FnOnce() -> T + Send + 'static) -> Boxed<T> {
    let (done, answer) = oneshot::channel();
    std::thread::spawn(move || done.send(work()));
    Box::pin(async move { answer.await.unwrap_or_default() })
}

impl Shell for NativeShell {
    fn displays(&self) -> Displays {
        self.screens.now()
    }

    fn place(&self, window: WindowKind, place: Place) {
        self.change(move |ui, _| windows::place(ui, window, place));
    }

    fn float_mirror(&self, float: Float) {
        self.change(move |ui, _| windows::float_mirror(ui, float));
    }

    fn banner_keyboard(&self, on: bool) {
        self.change(move |ui, _| windows::banner_keyboard(ui, on));
    }

    fn banner_mouse(&self, on: bool) {
        self.change(move |ui, _| windows::banner_mouse(ui, on));
    }

    fn come_forward(&self) {
        if MAC {
            self.app.unhide_app();
        }
    }

    fn dock(&self, shown: bool) {
        self.app.set_dock_icon(shown);
    }

    fn tray(&self, state: TrayState) {
        let entries = menu::entries(&state.items, self.os, &|command| Does::Tell(ShellEvent::Tray(command)));
        let mut picks = Vec::new();
        let items = menu::tray(&entries, &mut picks);
        let (slot, link) = (self.tray.clone(), self.link.clone());
        if !MAC {
            // A new icon waits for the desktop to answer, and the first window must not. Changes that come meanwhile
            // wait their turn here, so only one icon is made.
            return self.job(move || {
                if let Some(now) = &*lock(&slot) {
                    return now.set(items, picks, state.tooltip);
                }
                let made = make_tray(link, items, picks, state.tooltip);
                *lock(&slot) = made;
            });
        }
        if let Some(now) = &*lock(&self.tray) {
            return now.set(items, picks, state.tooltip);
        }
        // The Mac makes a menu bar icon on the main thread only.
        self.change(move |_, _| {
            let mut slot = lock(&slot);
            *slot = make_tray(link, items, picks, state.tooltip);
        });
    }

    fn tray_title(&self, title: &str) {
        if let Some(now) = &*lock(&self.tray) {
            now.tray.set_title(title);
        }
    }

    fn app_menu(&self, items: Vec<AppItem>) {
        if !MAC {
            return;
        }
        let (app, os) = (self.app.clone(), self.os);
        self.change(move |_, _| {
            if let Err(why) = app.set_menu(menu::menu_bar(&menu::app_entries(&items, os))) {
                eprintln!("the menu bar: {why:?}");
            }
        });
    }

    fn popup(&self, popup: Popup) {
        let (kind, entries, at) = match popup {
            Popup::Mirror { items, at } => (WindowKind::Mirror, menu::mirror_entries(&items, self.os), at),
            Popup::Banner { items } => {
                let does = |from| Does::Tell(ShellEvent::BannerMenu(from));
                (WindowKind::Banner, menu::entries(&items, self.os, &does), None)
            }
        };
        self.app.update(move |ui, tx| {
            windows::in_window(ui, tx, kind, move |ui, tx| windows::popup(ui, tx, kind, entries, at));
        });
    }

    fn draws_banners(&self) -> bool {
        !cfg!(target_os = "linux") || !calm_system::system::is_wayland()
    }

    fn notify(&self, Notification { id, note, icon }: Notification) {
        self.job(move || {
            let mut made = rune_notify::Notification::new(id.as_str(), note.title.as_str()).info("id", id.as_str());
            // Only the Mac has a line of its own for a subtitle.
            let body: Vec<&str> =
                [note.subtitle.as_deref(), Some(note.body.as_str())].into_iter().flatten().filter(|line| !line.is_empty()).collect();
            made = made.body(body.join("\n"));
            if let Some(placeholder) = &note.reply {
                made = made.reply(REPLY, *placeholder, "Send");
            }
            for (place, label) in note.actions.iter().enumerate() {
                made = made.action(place.to_string(), label.as_str());
            }
            if let Some(icon) = icon {
                made = made.avatar(rune_notify::NotificationImage::png(icon));
            }
            rune_notify::post(&made);
        });
    }

    fn unnotify(&self, id: &str) {
        let id = id.to_owned();
        self.job(move || rune_notify::remove(&[&id]));
    }

    fn clip_text(&self) -> Boxed<String> {
        away(|| clipboard::clipboard_read_format("text/plain").map(|text| String::from_utf8_lossy(&text).into_owned()).unwrap_or_default())
    }

    fn clip_types(&self) -> Boxed<Vec<String>> {
        away(clipboard::clipboard_available_formats)
    }

    fn clip_bytes(&self, kind: &str) -> Boxed<Option<Vec<u8>>> {
        let kind = kind.to_owned();
        away(move || clipboard::clipboard_read_format(&kind))
    }

    fn clip_count(&self) -> Option<u64> {
        #[cfg(target_os = "macos")]
        {
            os::pooled(clipboard::revision)
        }
        #[cfg(not(target_os = "macos"))]
        {
            clipboard::revision()
        }
    }

    fn on_copy(&self, copied: Box<dyn Fn() + Send + Sync>) -> Boxed<Option<Box<dyn Send>>> {
        #[cfg(target_os = "linux")]
        {
            away(move || {
                let watch = clipboard::on_changed(copied);
                // On a desktop without data control (GNOME) it hears only of copies made while CalmOS has the keyboard.
                let hears_all = clipboard::revision().is_some() && !clipboard::watch::is_wayland_focused_active();
                hears_all.then(|| Box::new(watch) as Box<dyn Send>)
            })
        }
        // Rune's own watch on the Mac asks for the count four times a second.
        #[cfg(not(target_os = "linux"))]
        {
            drop(copied);
            Box::pin(std::future::ready(None))
        }
    }

    fn clip_files(&self) -> Boxed<Vec<PathBuf>> {
        away(|| {
            let list = clipboard::clipboard_read_format("text/uri-list").unwrap_or_default();
            files_in(&String::from_utf8_lossy(&list))
        })
    }

    fn set_clip(&self, clip: Clip) -> Boxed<bool> {
        away(move || {
            let offer = match clip {
                Clip::Text(text) => ClipboardOffer::new().text(text),
                Clip::Image(png) => match ClipboardImage::from_png(png) {
                    Some(image) => ClipboardOffer::new().image(&image),
                    None => return false,
                },
                Clip::Files(files) => {
                    let offer = ClipboardOffer::new().files(files);
                    // Nautilus and its kin paste files only from a list of their own.
                    let list = offer.resolve("text/uri-list").map(|list| String::from_utf8_lossy(&list).into_owned());
                    match list.filter(|_| cfg!(target_os = "linux")) {
                        Some(list) => offer.mime("x-special/gnome-copied-files", copied_files(&list)),
                        None => offer,
                    }
                }
            };
            clipboard::clipboard_write_formats(offer).is_ok()
        })
    }

    fn open_url(&self, url: &str) {
        let url = url.to_owned();
        self.job(move || os::open_url(&url));
    }

    fn open_path(&self, path: PathBuf) -> Boxed<bool> {
        away(move || path.exists() && rune::open_path(&path).is_ok())
    }

    fn reveal(&self, path: PathBuf) {
        self.job(move || {
            let _ = rune::reveal_path(&path);
        });
    }

    fn trash(&self, path: PathBuf) -> Boxed<bool> {
        away(move || rune::trash_paths([&path]).is_ok())
    }

    fn opens_scheme(&self, scheme: &str) -> bool {
        os::opens_scheme(scheme)
    }

    fn choose(&self, over: WindowKind, choose: Choose) -> Boxed<Option<PathBuf>> {
        let (done, answer) = oneshot::channel();
        self.app.update(move |ui, tx| {
            windows::in_window(ui, tx, over, move |_, tx| {
                let mut options = FileDialogOptions::default();
                let folder = matches!(choose, Choose::Folder { .. });
                match choose {
                    Choose::Folder { title, button, start } => {
                        options.title = title.into();
                        options.confirm_label = Some(button.into());
                        options.directory = Some(start);
                    }
                    Choose::App { button } => {
                        options.confirm_label = Some(button.into());
                        options.directory = Some("/Applications".into());
                        options.filters = vec![("Apps".into(), vec!["app".into()])];
                    }
                }
                let chosen = move |_: &mut Ui, result: FileDialogResult, _: &mut Tx| {
                    let _ = done.send(result.ok().flatten());
                };
                if folder { tx.open_folder(options, chosen) } else { tx.open_file(options, chosen) }
            });
        });
        Box::pin(async move { answer.await.unwrap_or_default() })
    }

    fn confirm(&self, question: Question) -> Boxed<bool> {
        let ask = move || {
            let dialog = MessageDialog::new(question.message).detail(question.detail);
            let dialog = dialog.button(MessageButton::default_action(question.yes)).button(MessageButton::cancel(question.no));
            dialog.show() == Some(0)
        };
        if !MAC {
            return away(ask);
        }
        // The Mac shows dialogs from the main thread only.
        let (done, answer) = oneshot::channel();
        self.change(move |_, _| {
            let _ = done.send(ask());
        });
        Box::pin(async move { answer.await.unwrap_or_default() })
    }

    fn drag_out(&self, from: WindowKind, file: PathBuf, picture: Vec<u8>) -> Boxed<bool> {
        let (done, answer) = oneshot::channel();
        self.app.update(move |ui, tx| {
            let there = windows::is_shown(ui, from) && file.exists();
            let _ = done.send(there);
            if there {
                windows::in_window(ui, tx, from, move |_, tx| {
                    let item = DragItem::new().file(file);
                    tx.handoff_drag_out(if picture.is_empty() { item } else { item.image(DragImage::png(picture)) });
                });
            }
        });
        Box::pin(async move { answer.await.unwrap_or_default() })
    }

    fn camera_frames(&self) -> Arc<dyn FrameSource> {
        Arc::new(CameraFrames(self.app.clone()))
    }

    fn app_icon(&self, app: PathBuf) -> Boxed<Option<Vec<u8>>> {
        away(move || app_icon(&app))
    }

    /// On Wayland the desktop may ask the person first, and this waits for as long as they take.
    fn register_key(&self, accelerator: &str) -> bool {
        let Some(key) = keys::global(accelerator) else { return false };
        self.running.wait();
        let (link, pressed) = (self.link.clone(), accelerator.to_owned());
        let made = self.app.register_shortcut_named(key, keys::portal_id(accelerator), format!("CalmOS: {accelerator}"), move |ui, _| {
            ui.page_mut::<Windows>().shortcut_pressed();
            link.tell(ShellEvent::Shortcut(pressed.clone()));
        });
        match made {
            Ok(id) => {
                lock(&self.keys).insert(accelerator.to_owned(), id);
                true
            }
            Err(why) => {
                eprintln!("the shortcut {accelerator}: {why:?}");
                false
            }
        }
    }

    fn unregister_key(&self, accelerator: &str) {
        if let Some(id) = lock(&self.keys).remove(accelerator) {
            let _ = self.app.unregister_shortcut(id);
        }
    }

    fn idle_seconds(&self) -> u64 {
        rune::system_idle_time().map_or(0, |idle| idle.as_secs())
    }

    fn screen_locked(&self) -> bool {
        self.locked.load(Ordering::Relaxed)
    }

    fn record_access(&self) -> MacRecordAccess {
        use rune::privacy::{Permission, PermissionStatus, status};
        if !MAC {
            return MacRecordAccess::Granted;
        }
        match status(Permission::Microphone) {
            PermissionStatus::Granted | PermissionStatus::Unsupported => MacRecordAccess::Granted,
            PermissionStatus::NotDetermined => MacRecordAccess::NotDetermined,
            PermissionStatus::Restricted => MacRecordAccess::Restricted,
            _ => MacRecordAccess::Denied,
        }
    }

    fn ask_record_access(&self) -> Boxed<bool> {
        if !MAC {
            return Box::pin(async { true });
        }
        let (done, answer) = oneshot::channel();
        rune::privacy::request(rune::privacy::Permission::Microphone, move |status| {
            let _ = done.send(status.is_granted());
        });
        Box::pin(async move { answer.await.unwrap_or_default() })
    }
}

fn make_tray(link: Link, items: Vec<rune::TrayItem>, picks: Vec<Does>, tooltip: String) -> Option<TrayNow> {
    let picks = Arc::new(Mutex::new(picks));
    let picked = picks.clone();
    let spec = TraySpec::new(APP_ID, "CalmOS", tray_icon()).tooltip(tooltip).menu(items);
    // A click opens the menu on the Mac, and the window elsewhere.
    let spec = spec.menu_on_primary_click(MAC).accept_file_drops(MAC);
    let made = Tray::new(spec, move |event| match event {
        TrayEvent::Activate { .. } => link.tell(ShellEvent::TrayClicked),
        TrayEvent::Menu(id) => {
            if let Some(Does::Tell(event)) = menu::picked(&lock(&picked), &id) {
                link.tell(event.clone());
            }
        }
        TrayEvent::FilesDropped(files) => link.tell(ShellEvent::Files(files)),
        _ => {}
    });
    match made {
        Ok(tray) => Some(TrayNow { tray, picks }),
        Err(why) => {
            eprintln!("the tray: {why}");
            None
        }
    }
}

fn tray_icon() -> TrayIcon {
    let read = |bytes: &[u8]| TrayIcon::from_png(bytes).expect("the app's own picture");
    if MAC {
        let large = read(include_bytes!("../resources/trayTemplate@2x.png"));
        read(include_bytes!("../resources/trayTemplate.png")).with_representation(large).point_size(16.0, 16.0).template(true)
    } else {
        read(include_bytes!("../resources/tray.png"))
    }
}

/// A `text/uri-list` as GNOME's file manager and others like it keep one.
fn copied_files(list: &str) -> String {
    list.lines().fold("copy".to_owned(), |all, address| format!("{all}\n{address}"))
}

/// The files of a `text/uri-list`.
fn files_in(list: &str) -> Vec<PathBuf> {
    let addresses = list.lines().map(str::trim).filter_map(|line| line.strip_prefix("file://"));
    addresses.filter_map(|address| path_of(address.strip_prefix("localhost").unwrap_or(address))).collect()
}

fn path_of(address: &str) -> Option<PathBuf> {
    let mut bytes = Vec::with_capacity(address.len());
    let mut rest = address.bytes();
    while let Some(byte) = rest.next() {
        if byte != b'%' {
            bytes.push(byte);
            continue;
        }
        let mut digit = || char::from(rest.next()?).to_digit(16);
        bytes.push((digit()? * 16 + digit()?) as u8);
    }
    let path = bytes_path(bytes)?;
    path.is_absolute().then_some(path)
}

#[cfg(unix)]
fn bytes_path(bytes: Vec<u8>) -> Option<PathBuf> {
    use std::os::unix::ffi::OsStringExt;
    Some(PathBuf::from(std::ffi::OsString::from_vec(bytes)))
}

#[cfg(windows)]
fn bytes_path(bytes: Vec<u8>) -> Option<PathBuf> {
    let text = String::from_utf8(bytes).ok()?;
    Some(PathBuf::from(text.trim_start_matches('/').replace('/', "\\")))
}

/// 36 px, as the notifications show it.
#[cfg(target_os = "macos")]
fn app_icon(app: &Path) -> Option<Vec<u8>> {
    let (width, height, pixels) = rune_image::app_icon_rgba(app, 36).ok()?;
    rune::encode_png_rgba8(width, height, &pixels).ok()
}

#[cfg(not(target_os = "macos"))]
fn app_icon(_app: &Path) -> Option<Vec<u8>> {
    None
}

#[cfg(all(test, unix))]
mod tests {
    use super::*;

    #[test]
    fn copied_files_are_read_with_their_real_names() {
        let list = "# from the file manager\r\nfile:///home/a/photo%201.jpg\r\nfile://localhost/home/a/caf%C3%A9.txt\r\nhttps://a.b/c\r\n";
        assert_eq!(files_in(list), [PathBuf::from("/home/a/photo 1.jpg"), PathBuf::from("/home/a/café.txt")]);
        assert!(files_in("file:///home/a/broken%2").is_empty());
        assert!(files_in("file://relative").is_empty());
    }
}
