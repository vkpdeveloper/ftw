//! `CALMOS_BENCH=1` prints what the start and each page change took, one JSON object a line. `CALMOS_BENCH=walk` also
//! goes through every page three times, then says `walk_done`.

use std::sync::{Mutex, OnceLock};
use std::time::{Duration, Instant};

use calm_types::View;
use calm_ui::Ui;
use rune::{AppHandle, FrameEncoded, FrameOutcome, Tx};
use serde_json::json;

use crate::link::lock;
use crate::windows;

/// A page change is counted for this long: its motion has ended by then.
const CHANGE: Duration = Duration::from_millis(700);
const WALKS: usize = 3;
/// The walk starts this long after the app: what it takes at rest can be read until then.
const IDLE: Duration = Duration::from_secs(16);

struct Bench {
    /// The process started this long before `from`.
    age: Duration,
    from: Instant,
    now: Mutex<Now>,
}

#[derive(Default)]
struct Now {
    first: bool,
    content: Content,
    view: Option<View>,
    change: Option<Change>,
}

#[derive(Default, PartialEq)]
enum Content {
    #[default]
    Waiting,
    /// The answers kept from last time are in place; the next frame shows them.
    Came,
    Shown,
}

struct Change {
    to: View,
    at: Instant,
    last: Option<Instant>,
    frames: u32,
    worst: Duration,
}

static BENCH: OnceLock<Option<Bench>> = OnceLock::new();

pub fn start() {
    let on = std::env::var("CALMOS_BENCH").is_ok_and(|on| on == "1" || on == "walk");
    BENCH.get_or_init(|| on.then(|| Bench { age: rune::process_age().unwrap_or_default(), from: Instant::now(), now: Mutex::default() }));
}

fn bench() -> Option<&'static Bench> {
    BENCH.get()?.as_ref()
}

pub fn on() -> bool {
    bench().is_some()
}

fn ms(time: Duration) -> f64 {
    (time.as_secs_f64() * 10_000.0).round() / 10.0
}

impl Bench {
    fn print(&self, what: &str, at: Instant) {
        println!("{}", json!({ "event": what, "ms": ms(self.age + at.saturating_duration_since(self.from)) }));
    }
}

/// Goes through the pages once the first one stands, as presses in the dock would.
pub fn walk(app: AppHandle<Ui>) {
    if bench().is_none() || std::env::var("CALMOS_BENCH").is_ok_and(|on| on != "walk") {
        return;
    }
    std::thread::spawn(move || {
        std::thread::sleep(IDLE);
        mark("walk");
        // The Assistant has no button in the dock.
        let pages = || View::ALL.iter().copied().filter(|view| *view != View::Chats);
        for _ in 0..WALKS {
            for view in pages().skip(1).chain(pages().take(1)) {
                windows::update(&app, move |ui: &mut Ui, tx: &mut Tx| {
                    tx.animated();
                    ui.go(view, false);
                });
                std::thread::sleep(Duration::from_secs(1));
            }
        }
        mark("walk_done");
    });
}

/// A step of the start that is no frame.
pub fn mark(what: &str) {
    if let Some(bench) = bench() {
        bench.print(what, Instant::now());
    }
}

pub fn content_came() {
    if let Some(bench) = bench() {
        lock(&bench.now).content = Content::Came;
    }
}

/// Called as a frame starts, with the page it will draw.
pub fn follow(ui: &Ui) {
    let Some(bench) = bench() else { return };
    let mut now = lock(&bench.now);
    if now.view.replace(ui.view).is_some_and(|before| before != ui.view) {
        now.change = Some(Change { to: ui.view, at: Instant::now(), last: None, frames: 0, worst: Duration::ZERO });
        let done = now.change.as_ref().map(|change| change.at);
        drop(now);
        std::thread::spawn(move || {
            std::thread::sleep(CHANGE);
            finish(done);
        });
    }
}

/// The main window's frames, timed as they were handed to the display: X11 does not say when it showed them.
pub fn frame(frame: &FrameEncoded) {
    let Some(bench) = bench().filter(|_| frame.outcome() == FrameOutcome::Drawn) else { return };
    let at = frame.present_returned().unwrap_or(frame.at());
    let mut now = lock(&bench.now);
    if !std::mem::replace(&mut now.first, true) {
        bench.print("first_frame", at);
    }
    if now.content == Content::Came {
        now.content = Content::Shown;
        bench.print("first_content", at);
    }
    if let Some(change) = &mut now.change {
        let since = at.saturating_duration_since(change.last.unwrap_or(change.at));
        change.worst = change.worst.max(since);
        change.last = Some(at);
        change.frames += 1;
    }
}

fn finish(of: Option<Instant>) {
    let Some(bench) = bench() else { return };
    let mut now = lock(&bench.now);
    if now.change.as_ref().map(|change| change.at) != of {
        return;
    }
    if let Some(change) = now.change.take() {
        println!("{}", json!({ "event": "page", "to": change.to.as_str(), "frames": change.frames, "worst_ms": ms(change.worst) }));
    }
}
