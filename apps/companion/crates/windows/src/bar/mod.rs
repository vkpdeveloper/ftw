//! Search or ask: the bar a global shortcut opens. Typing ranks what the computer already knows about the phone,
//! without asking anyone; Enter runs a row in the host; Ponshi is asked only when its row, always last, is picked.
//!
//! The rows are worked out when the text or the data changes, never while drawing, and the window is kept made and
//! hidden, so the bar opens with its rows in place.

mod acts;
mod glyphs;
mod keys;
mod view;

use std::sync::Arc;
use std::time::{Duration, Instant};

use calm_logic::stream::AssistantStream;
use calm_logic_bar::bar::{FILES_MIN_CHARS, Found, HISTORY_MIN_CHARS, RESTORE_MS, SLOTS, empty_bar_data, filter_level, lists};
use calm_logic_bar::search::LatestAsk;
use calm_logic_bar::{Bar, Here, PaletteRow, RowIcon};
use calm_types::bar::{BarData, BarTime, BarTimeKind};
use calm_types::bridge::{ImageId, OsName};
use calm_types::protocol::{AssistantAnswer, Feature};
use calm_types::{Action, Millis, PushEvent, WindowKind};
use calm_ui::{Page, TimerId, Ui};
use rune::{TextEdit, Tx};

use crate::{Focus, Layer, Place, WindowSpec};

pub use view::view;

/// The field, which has the keyboard whenever the bar does.
const FIELD: &str = "bar-field";
const NOTE: Duration = Duration::from_secs(4);
const COPIED: Duration = Duration::from_millis(1500);
/// The most timings kept until the bar hides.
const MAX_SAMPLES: usize = 500;

/// How the bar wants its window. It opens with room for the field alone; `Action::ResizeBar` then follows its content.
/// The host keeps that between 56 and 704 points. On glass the window is the card, so resize it with
/// `Tx::resize_window`, which moves the frame on a spring; elsewhere the card moves inside a window that is
/// already big enough, so resize at once.
pub fn spec(liquid: bool) -> WindowSpec {
    WindowSpec {
        kind: WindowKind::Bar,
        title: "Search or ask",
        size: if liquid { (636.0, 56.0) } else { (684.0, 128.0) },
        min_size: None,
        glass_radius: liquid.then_some(view::RADIUS),
        system_shadow: liquid,
        bare: true,
        layer: Layer::OnTop,
        focus: Focus::Takes,
        place: Place::TopCentre(0.2),
        overlay: true,
        click_through: false,
        kept: true,
    }
}

pub fn install(ui: &mut Ui) {
    let os = ui.snap.os;
    ui.install(BarWindow::new(os));
}

/// What the field searches.
#[derive(Clone)]
enum Level {
    Top,
    /// An app's shortcuts or a contact's numbers. `back` is the text typed before.
    Sub {
        rows: Vec<Arc<PaletteRow>>,
        back: String,
        placeholder: String,
    },
    /// Cmd or Ctrl+K on a row.
    Actions {
        of: Arc<PaletteRow>,
        rows: Vec<Arc<PaletteRow>>,
        back: String,
    },
    /// Set shortcut: the next keys pressed become `of`'s own.
    Record {
        of: Arc<PaletteRow>,
        back: String,
    },
}

pub(crate) struct BarWindow {
    bar: Bar,
    edit: TextEdit,
    level: Level,
    /// Changes with every level, so an answer meant for one that was left does nothing.
    visit: u64,
    /// What shows below the field, best first.
    rows: Vec<Arc<PaletteRow>>,
    /// `None` until an arrow key is pressed: Ponshi's choices wait for one, so Enter alone never picks one.
    selected: Option<usize>,
    offset: usize,
    found: Found,
    history: LatestAsk,
    history_wait: Option<TimerId>,
    files: LatestAsk,
    files_wait: Option<TimerId>,
    note: Option<String>,
    note_timer: Option<TimerId>,
    asked: Option<String>,
    answer: Option<AssistantAnswer>,
    /// The chat this talk is kept as on the phone, from the newest answer that named it.
    chat_id: Option<String>,
    stream: AssistantStream,
    /// When Ponshi was asked, until its first words show.
    asked_at: Option<Instant>,
    copied: bool,
    hidden_at: Option<Millis>,
    /// Off while the window is hidden, so the card springs in each time the host shows it.
    open: bool,
    /// Counts the times it opened: each brings the rows in again, one after the other.
    opens: u32,
    /// Until something is typed; rows that come while typing do not wait for each other.
    cascade: bool,
    samples: Vec<BarTime>,
    /// The card's own height, once laid out, and what the window was last asked to be.
    height: Option<f32>,
    asked_height: f32,
    shrink: Option<TimerId>,
}

impl BarWindow {
    fn new(os: OsName) -> Self {
        let here = Here::system(&calm_logic::locale::system_locale().unwrap_or_else(|| "en-US".to_owned()));
        let now = calm_logic::time::now();
        let mut window = Self {
            bar: Bar::new(Arc::new(empty_bar_data(os)), here, now),
            edit: TextEdit::default(),
            level: Level::Top,
            visit: 0,
            rows: Vec::new(),
            selected: Some(0),
            offset: 0,
            found: Found::default(),
            history: LatestAsk::new(HISTORY_MIN_CHARS),
            history_wait: None,
            files: LatestAsk::new(FILES_MIN_CHARS),
            files_wait: None,
            note: None,
            note_timer: None,
            asked: None,
            answer: None,
            chat_id: None,
            stream: AssistantStream::default(),
            asked_at: None,
            copied: false,
            hidden_at: None,
            open: true,
            opens: 0,
            cascade: true,
            samples: Vec::new(),
            height: None,
            asked_height: 0.0,
            shrink: None,
        };
        window.fill(now);
        window
    }

    fn data(&self) -> &BarData {
        self.bar.data()
    }

    fn here(&self) -> bool {
        self.data().phone.as_ref().is_some_and(|phone| phone.connected)
    }

    fn recording(&self) -> bool {
        matches!(self.level, Level::Record { .. })
    }

    fn at_top(&self) -> bool {
        matches!(self.level, Level::Top)
    }

    /// Works the rows out again for the text and the level.
    fn fill(&mut self, now: Millis) {
        self.rows = match &self.level {
            Level::Top => {
                let choices = self.answer.as_ref().filter(|_| !self.stream.busy()).and_then(|answer| answer.choices.clone());
                self.found.choices = choices.unwrap_or_default();
                self.bar.list(&self.edit.text, &self.found, now)
            }
            Level::Sub { rows, .. } | Level::Actions { rows, .. } => filter_level(rows, &self.edit.text),
            Level::Record { .. } => Vec::new(),
        };
    }

    fn pick(&self) -> Option<usize> {
        Some(self.selected?.min(self.rows.len().checked_sub(1)?))
    }

    fn picked(&self) -> Option<&Arc<PaletteRow>> {
        self.rows.get(self.pick()?)
    }

    /// The first row on screen: the window of [`SLOTS`] rows that holds the selection.
    fn first(&self) -> usize {
        let first = self.offset.min(self.rows.len().saturating_sub(SLOTS));
        match self.pick() {
            Some(pick) => first.clamp((pick + 1).saturating_sub(SLOTS), pick),
            None => first,
        }
    }

    fn move_by(&mut self, by: isize) {
        let len = self.rows.len();
        if len == 0 {
            return;
        }
        let first = self.first();
        let next = match self.pick() {
            Some(pick) => (pick as isize + by).rem_euclid(len as isize) as usize,
            None if by > 0 => 0,
            None => len - 1,
        };
        self.selected = Some(next);
        self.offset = first.clamp((next + 1).saturating_sub(SLOTS), next);
    }

    /// Puts `text` in the field with the caret at its end, on the first row.
    fn put(&mut self, text: impl Into<String>) {
        self.edit.replace_text(text);
        self.edit.set_caret(self.edit.text.len());
        self.selected = Some(0);
        self.offset = 0;
    }

    fn enter_level(&mut self, level: Level, text: impl Into<String>) {
        self.level = level;
        self.visit += 1;
        self.put(text);
    }

    fn time(&mut self, kind: BarTimeKind, ms: f64, what: Option<String>) {
        if self.samples.len() < MAX_SAMPLES {
            self.samples.push(BarTime { kind, ms: (ms * 10.0).round() / 10.0, what });
        }
    }

    /// What the answer panel says so far: `None` leaves the panel out.
    fn words(&self) -> Option<String> {
        let answered = self.answer.as_ref().and_then(|answer| answer.text.clone()).filter(|text| !text.is_empty());
        let words = answered.unwrap_or_else(|| self.stream.text());
        (!words.is_empty() || self.stream.busy()).then_some(words)
    }
}

impl Page for BarWindow {
    fn on_push(ui: &mut Ui, _: WindowKind, event: &PushEvent, tx: &mut Tx) {
        match event {
            PushEvent::BarData(data) => {
                let old = ui.page::<BarWindow>().data();
                let changed = old.apps != data.apps || phone_id(old) != phone_id(data);
                take_data(ui, data.clone(), tx);
                if changed {
                    load_icons(ui);
                }
            }
            PushEvent::BarShown(at) => shown(ui, *at, tx),
            PushEvent::BarFill(text) => {
                acts::stop_recording(ui);
                let page = ui.page_mut::<BarWindow>();
                page.enter_level(Level::Top, text.as_str());
                typed(ui, tx);
                tx.focus(FIELD, false);
            }
            PushEvent::Delta { .. } | PushEvent::Step { .. } => {
                // It waits for the flush, which draws it.
                tx.live_only();
                if ui.page_mut::<BarWindow>().stream.push(event) {
                    ui.after(tx, Duration::from_millis(16), |ui, _| {
                        let page = ui.page_mut::<BarWindow>();
                        page.stream.flush();
                        page.first_words();
                    });
                }
            }
            _ => {}
        }
    }
}

impl BarWindow {
    /// Enter to Ponshi's first words on screen: a cloud model's answer, timed apart from the rows.
    fn first_words(&mut self) {
        if self.words().is_some_and(|words| !words.is_empty())
            && let Some(at) = self.asked_at.take()
        {
            self.time(BarTimeKind::Ponshi, since(at), None);
        }
    }
}

fn since(at: Instant) -> f64 {
    at.elapsed().as_secs_f64() * 1000.0
}

/// The window was made, hidden: it asks once for what it searches, and the host pushes what changes.
fn opened(ui: &mut Ui, tx: &mut Tx) {
    ui.ask(
        WindowKind::Bar,
        |reply| Action::BarData { reply },
        |ui, tx, data| {
            take_data(ui, data, tx);
            // Also when the apps are the ones it knew: a bar that closed let go of their icons.
            load_icons(ui);
        },
    );
    tx.focus_when_shown(FIELD, false);
}

fn phone_id(data: &BarData) -> &str {
    data.phone.as_ref().map_or("", |phone| phone.id.as_str())
}

/// Asks for every app's icon, so none pops in while typing, those of the rows on screen first. Not before the bar
/// opens for the first time: they stay in memory, which someone who never opens it should not pay for.
fn load_icons(ui: &mut Ui) {
    let page = ui.page::<BarWindow>();
    if page.opens == 0 {
        return;
    }
    let data = page.data();
    let phone = phone_id(data).to_owned();
    let rows = page.rows.iter().skip(page.first()).take(SLOTS).filter_map(|row| match &row.icon {
        RowIcon::App { pkg, .. } if row.phone_id.as_ref().is_none_or(|id| *id == phone) => Some(pkg),
        _ => None,
    });
    let icons: Vec<_> = rows.chain(data.apps.iter().map(|app| &app.pkg)).map(|pkg| ImageId::AppIcon(pkg.clone())).collect();
    ui.load_ahead(WindowKind::Bar, &phone, icons.into_iter());
}

/// The index is built here, when the data comes, so a keystroke never waits for it.
fn take_data(ui: &mut Ui, data: Arc<BarData>, tx: &mut Tx) {
    let now = tx.unix_ms();
    let page = ui.page_mut::<BarWindow>();
    let searched = page.searches_files();
    page.bar.set_data(data, now);
    page.fill(now);
    if page.searches_files() != searched {
        search_files(ui, tx);
    }
}

/// The host put the bar on screen for a shortcut pressed `at`.
fn shown(ui: &mut Ui, at: Millis, tx: &mut Tx) {
    let now = tx.unix_ms();
    let page = ui.page_mut::<BarWindow>();
    let left = page.hidden_at.take();
    if left.is_some_and(|left| now - left > RESTORE_MS) {
        reset(ui, tx);
    }
    let page = ui.page_mut::<BarWindow>();
    page.open = true;
    page.opens += 1;
    page.cascade = true;
    tx.animated();
    page.fill(now);
    page.edit.set_selection(0, page.edit.text.len());
    if page.opens == 1 {
        load_icons(ui);
    }
    // Text kept from before asks the phone for its files again.
    search_files(ui, tx);
    tx.focus(FIELD, false);
    // Runs once this change is on screen.
    ui.after(tx, Duration::ZERO, move |ui, tx| {
        tx.live_only();
        let ms = (tx.unix_ms() - at).max(0) as f64;
        ui.page_mut::<BarWindow>().time(BarTimeKind::Open, ms, None);
    });
}

/// The bar lost the keyboard, which hides it.
fn left(ui: &mut Ui, tx: &mut Tx) {
    if ui.page::<BarWindow>().recording() {
        acts::cancel_record(ui, tx);
    }
    let page = ui.page_mut::<BarWindow>();
    page.hidden_at = Some(tx.unix_ms());
    page.open = false;
    tx.instant();
    page.files.cancel();
    // The phone's file names stay in memory only while the bar shows.
    page.found.files = Default::default();
    page.fill(tx.unix_ms());
    let samples = std::mem::take(&mut page.samples);
    if !samples.is_empty() {
        ui.act(WindowKind::Bar, Action::BarTimes(samples));
    }
}

fn reset(ui: &mut Ui, tx: &mut Tx) {
    acts::stop_recording(ui);
    let page = ui.page_mut::<BarWindow>();
    page.asked = None;
    page.answer = None;
    page.chat_id = None;
    page.asked_at = None;
    page.stream.reset();
    page.enter_level(Level::Top, "");
    changed(ui, tx);
}

/// The text changed by hand: the first row is picked, and the new ones are on the next frame.
fn typed(ui: &mut Ui, tx: &mut Tx) {
    let at = tx.input_time().unwrap_or_else(Instant::now);
    let page = ui.page_mut::<BarWindow>();
    page.selected = Some(0);
    page.offset = 0;
    page.cascade = false;
    changed(ui, tx);
    ui.after(tx, Duration::ZERO, move |ui, tx| {
        tx.live_only();
        ui.page_mut::<BarWindow>().time(BarTimeKind::Key, since(at), None);
    });
}

/// New rows for what is in the field, and the slower searches after a pause.
fn changed(ui: &mut Ui, tx: &mut Tx) {
    // First: it drops the history's rows when the text is too short to search for.
    acts::search_history(ui, tx);
    ui.page_mut::<BarWindow>().fill(tx.unix_ms());
    search_files(ui, tx);
}

impl BarWindow {
    fn searches_files(&self) -> bool {
        self.at_top() && self.here() && lists(self.data(), Feature::FilesSearch)
    }
}

fn search_files(ui: &mut Ui, tx: &mut Tx) {
    let page = ui.page_mut::<BarWindow>();
    if page.searches_files() {
        acts::search_files(ui, tx);
    } else {
        page.files.cancel();
    }
}

/// Says something in the status line for a few seconds; an empty one clears it.
fn say(ui: &mut Ui, tx: &mut Tx, words: impl Into<String>) {
    let words = words.into();
    if let Some(timer) = ui.page_mut::<BarWindow>().note_timer.take() {
        ui.cancel(timer);
    }
    let timer = (!words.is_empty()).then(|| ui.after(tx, NOTE, |ui, _| ui.page_mut::<BarWindow>().note = None));
    let page = ui.page_mut::<BarWindow>();
    page.note = Some(words).filter(|words| !words.is_empty());
    page.note_timer = timer;
}

fn hide(ui: &Ui) {
    ui.act(WindowKind::Bar, Action::HideBar);
}
