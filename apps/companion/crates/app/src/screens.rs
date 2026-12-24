//! The displays and the pointer, kept so that the engine can ask at any time.

use std::hash::{DefaultHasher, Hash, Hasher};
use std::sync::Mutex;

use calm_host::shell::{Display, Displays};
use calm_logic_host::placement::Rect;

use crate::link::lock;

/// What the engine places windows on until the system has said more.
const FALLBACK: Display =
    Display { id: 0, bounds: Rect::new(0.0, 0.0, 1920.0, 1080.0), area: Rect::new(0.0, 0.0, 1920.0, 1080.0), scale: 1.0 };

pub struct Screens(Mutex<Vec<Display>>);

impl Screens {
    /// Rune knows the displays once a window is open. The first window has to be placed before that.
    pub fn new() -> Self {
        Self(Mutex::new(before_any_window()))
    }

    pub fn take(&self, displays: &[rune::Display]) {
        if displays.is_empty() {
            return;
        }
        let mut all: Vec<Display> = displays.iter().map(from_rune).collect();
        let main = displays.iter().position(|display| display.primary).unwrap_or(0);
        all.swap(0, main);
        *lock(&self.0) = all;
    }

    pub fn now(&self) -> Displays {
        let mut all = lock(&self.0).clone();
        if all.is_empty() {
            all.push(FALLBACK);
        }
        let main = all[0];
        let middle = (main.bounds.x + main.bounds.width / 2.0, main.bounds.y + main.bounds.height / 2.0);
        // The pointer comes in physical pixels off the Mac, and every display counts in its own scale.
        Displays { pointer: pointer().map_or(middle, |(x, y)| (x / main.scale, y / main.scale)), all }
    }
}

fn from_rune(display: &rune::Display) -> Display {
    #[cfg(target_os = "macos")]
    let scale = 1.0;
    #[cfg(not(target_os = "macos"))]
    let scale = display.scale;
    let rect = |(x, y): (i32, i32), (width, height): (u32, u32)| {
        Rect::new(f64::from(x) / scale, f64::from(y) / scale, f64::from(width) / scale, f64::from(height) / scale)
    };
    let (at, size) = display.work_area();
    let mut id = DefaultHasher::new();
    display.id.hash(&mut id);
    Display { id: id.finish(), bounds: rect(display.position, display.size), area: rect(at, size), scale: display.scale }
}

#[cfg(target_os = "linux")]
fn before_any_window() -> Vec<Display> {
    crate::x11::displays()
}

#[cfg(not(target_os = "linux"))]
fn before_any_window() -> Vec<Display> {
    Vec::new()
}

#[cfg(target_os = "linux")]
fn pointer() -> Option<(f64, f64)> {
    crate::x11::pointer()
}

#[cfg(windows)]
fn pointer() -> Option<(f64, f64)> {
    #[repr(C)]
    struct Point {
        x: i32,
        y: i32,
    }
    #[link(name = "user32")]
    unsafe extern "system" {
        fn GetCursorPos(point: *mut Point) -> i32;
    }
    let mut point = Point { x: 0, y: 0 };
    // SAFETY: `point` is a POINT that outlives the call.
    let ok = unsafe { GetCursorPos(&mut point) };
    (ok != 0).then(|| (f64::from(point.x), f64::from(point.y)))
}

#[cfg(target_os = "macos")]
fn pointer() -> Option<(f64, f64)> {
    #[repr(C)]
    struct Point {
        x: f64,
        y: f64,
    }
    #[link(name = "ApplicationServices", kind = "framework")]
    unsafe extern "C" {
        fn CGEventCreate(source: *const std::ffi::c_void) -> *mut std::ffi::c_void;
        fn CGEventGetLocation(event: *mut std::ffi::c_void) -> Point;
    }
    #[link(name = "CoreFoundation", kind = "framework")]
    unsafe extern "C" {
        fn CFRelease(object: *const std::ffi::c_void);
    }
    // SAFETY: an event made from no source holds where the pointer is; it is released once, here.
    unsafe {
        let event = CGEventCreate(std::ptr::null());
        if event.is_null() {
            return None;
        }
        let at = CGEventGetLocation(event);
        CFRelease(event);
        Some((at.x, at.y))
    }
}
