//! What Rune does not do on X11: where the pointer and the displays are before a window is open, and the hints
//! that make a window a notification on every desktop which opens without taking the keyboard.

use std::sync::{Mutex, OnceLock};

use calm_host::shell::Display;
use calm_logic_host::placement::Rect;
use rune_x11::XcbConn;
use rune_x11::xproto::PropMode;

use crate::link::lock;

/// Predefined atoms.
const ATOM: u32 = 4;
const CARDINAL: u32 = 6;

struct Server {
    conn: XcbConn,
    root: u32,
}

/// `None` without an X server, as on Wayland alone.
fn with<T>(run: impl FnOnce(&Server) -> Option<T>) -> Option<T> {
    static SERVER: OnceLock<Option<Mutex<Server>>> = OnceLock::new();
    let server = SERVER.get_or_init(|| {
        let (conn, screen) = rune_x11::connect(None).ok()?;
        let root = conn.setup().roots.get(screen)?.root;
        Some(Mutex::new(Server { conn, root }))
    });
    run(&lock(server.as_ref()?))
}

impl Server {
    fn atom(&self, name: &str) -> Option<u32> {
        Some(self.conn.intern_atom(false, name.as_bytes()).ok()?.reply().ok()?.atom)
    }

    fn numbers(&self, window: u32, property: &str, count: u32) -> Option<Vec<u32>> {
        let property = self.atom(property)?;
        let reply = self.conn.get_property(false, window, property, CARDINAL, 0, count).ok()?.reply().ok()?;
        Some(reply.value32()?.collect())
    }

    fn set(&self, window: u32, property: &str, kind: u32, value: u32) {
        let Some(property) = self.atom(property) else { return };
        if let Ok(sent) = self.conn.change_property32(PropMode::REPLACE, window, property, kind, &[value]) {
            sent.ignore_error();
        }
    }
}

pub fn pointer() -> Option<(f64, f64)> {
    // XWayland only knows the pointer while it is over an X window.
    if calm_system::system::is_wayland() {
        return None;
    }
    with(|server| {
        let at = server.conn.query_pointer(server.root).ok()?.reply().ok()?;
        Some((f64::from(at.root_x), f64::from(at.root_y)))
    })
}

/// The displays, the main one first, in the whole pixels of a screen that is not scaled. Rune's own list, which
/// knows the scale, takes over with the first window.
pub fn displays() -> Vec<Display> {
    let found = with(|server| {
        let monitors = server.conn.randr_get_monitors(server.root, true).ok()?.reply().ok()?.monitors;
        let area = server.numbers(server.root, "_NET_WORKAREA", 4).filter(|area| area.len() == 4);
        let area = area.map(|area| Rect::new(f64::from(area[0]), f64::from(area[1]), f64::from(area[2]), f64::from(area[3])));
        let mut all: Vec<Display> = Vec::new();
        for (monitor, id) in monitors.iter().zip(0..) {
            let bounds = Rect::new(f64::from(monitor.x), f64::from(monitor.y), f64::from(monitor.width), f64::from(monitor.height));
            let display = Display { id, bounds, area: area.map_or(bounds, |area| shared(bounds, area)), scale: 1.0 };
            if monitor.primary { all.insert(0, display) } else { all.push(display) }
        }
        Some(all)
    });
    found.unwrap_or_default()
}

/// The part of a display the desktop's one work area covers; the whole display when it covers none.
fn shared(bounds: Rect, area: Rect) -> Rect {
    let (x, y) = (bounds.x.max(area.x), bounds.y.max(area.y));
    let width = (bounds.x + bounds.width).min(area.x + area.width) - x;
    let height = (bounds.y + bounds.height).min(area.y + area.height) - y;
    if width > 0.0 && height > 0.0 { Rect::new(x, y, width, height) } else { bounds }
}

/// Before the window is first shown: on every desktop, and a notification for the banners, which window managers
/// keep above the rest and never give the keyboard by themselves.
pub fn overlay(window: u32, notification: bool) {
    with(|server| {
        server.set(window, "_NET_WM_DESKTOP", CARDINAL, u32::MAX);
        if notification {
            let kind = server.atom("_NET_WM_WINDOW_TYPE_NOTIFICATION")?;
            server.set(window, "_NET_WM_WINDOW_TYPE", ATOM, kind);
        }
        server.conn.sync().ok()
    });
}

/// Before each time it is shown without the keyboard: the window manager then leaves the keyboard where it is.
pub fn quiet(window: u32) {
    with(|server| {
        server.set(window, "_NET_WM_USER_TIME", CARDINAL, 0);
        server.conn.sync().ok()
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_display_keeps_the_panel_free_and_one_without_a_panel_is_whole() {
        let area = Rect::new(0.0, 32.0, 1920.0, 1048.0);
        assert_eq!(shared(Rect::new(0.0, 0.0, 1920.0, 1080.0), area), area);
        let other = Rect::new(1920.0, 0.0, 1280.0, 720.0);
        assert_eq!(shared(other, area), other);
    }
}
