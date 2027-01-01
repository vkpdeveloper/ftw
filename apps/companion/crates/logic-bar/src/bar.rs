//! The bar: the phone's data, the index built from it, and the lists the window shows.

use std::sync::Arc;

use calm_types::Millis;
use calm_types::bar::{BarAction, BarContact, BarData, PaletteMemory};
use calm_types::bridge::{HistoryItem, OsName};
use calm_types::protocol::{AppShortcut, CallPhase, Choice, Feature, PhoneEntry};

use crate::here::Here;
use crate::keys::keyable;
use crate::memory::remembered;
use crate::palette::{Palette, RankContext, Ranked};
use crate::people;
use crate::row::{Enter, Glyph, PaletteRow, RowEdit, RowIcon, RowKind};
use crate::rows::{act, fixed_rows, fresh_code, item_rows};
use crate::search::merge_below;
use crate::textmatch::{clip, fold};
use crate::typed::Typing;
use crate::words::{join, phone_folder_text, size_text, some_text};

pub use crate::rows::{CODE_FRESH_MS, lists};

/// Rows on screen at once.
pub const SLOTS: usize = 9;
/// Hidden for less than this, the bar comes back as it was left.
pub const RESTORE_MS: i64 = 60_000;
/// Notification history, in this computer's memory: asked after this pause and from this many letters, at most this many rows.
pub const HISTORY_WAIT_MS: u64 = 16;
pub const HISTORY_MIN_CHARS: usize = 2;
pub const HISTORY_ROWS: usize = 30;
/// The phone's files, asked of the phone: each search goes over the network, so only after a real pause.
pub const FILES_WAIT_MS: u64 = 120;
pub const FILES_MIN_CHARS: usize = 2;
pub const FILES_ROWS: usize = 20;
/// After this, Find my phone's row stops offering Stop ringing.
pub const RING_SHOWN_MS: i64 = 2 * 60_000;

const MAX_ROWS: usize = 30;
const NO_PHONE: &str = "No phone paired";
const ASSISTANT_OFF: &str = "Turn on Assistant and chats for this computer in CalmOS on the phone.";

/// The bar before the host has sent anything.
pub fn empty_bar_data(os: OsName) -> BarData {
    BarData {
        os,
        phone: None,
        device: None,
        device_at: 0,
        deep: None,
        media: None,
        media_at: 0,
        profile: None,
        otp: None,
        ringing: false,
        call: None,
        apps: Vec::new(),
        screen_time: None,
        notifications: 0,
        tasks: Vec::new(),
        notes: Vec::new(),
        habits: Vec::new(),
        chats: Vec::new(),
        last_photo: None,
        contacts: Vec::new(),
        calls: Vec::new(),
        threads: Vec::new(),
        replies: Vec::new(),
        glance: None,
        torch: None,
        rates: None,
        memory: PaletteMemory::default(),
        keys: Default::default(),
    }
}

/// Search or ask, without its window.
pub struct Bar {
    data: Arc<BarData>,
    here: Here,
    palette: Palette,
    /// The contacts' folded names.
    names: Vec<Vec<Vec<char>>>,
}

impl Bar {
    /// Builds the index from `data`. It takes a few milliseconds with thousands of rows, so do it
    /// when the data comes rather than on a keystroke.
    pub fn new(data: Arc<BarData>, here: Here, now: Millis) -> Self {
        let mut bar = Self { data, here, palette: Palette::default(), names: Vec::new() };
        bar.index(now);
        bar
    }

    pub fn set_data(&mut self, data: Arc<BarData>, now: Millis) {
        self.data = data;
        self.index(now);
    }

    fn index(&mut self, now: Millis) {
        self.names = people::contact_names(&self.data);
        self.palette.build(all_rows(&self.data, &self.here, now));
    }

    pub fn data(&self) -> &BarData {
        &self.data
    }

    pub fn here(&self) -> &Here {
        &self.here
    }

    /// How many rows the index holds.
    pub fn len(&self) -> usize {
        self.palette.len()
    }

    pub fn is_empty(&self) -> bool {
        self.palette.is_empty()
    }

    /// A row the bar keeps by id. Only a pick of one of these is remembered.
    pub fn find(&self, id: &str) -> Option<&Arc<PaletteRow>> {
        self.palette.find(id)
    }

    fn phone_here(&self) -> bool {
        self.data.phone.as_ref().is_some_and(|p| p.connected)
    }

    /// The best rows for `text`, best first, with their scores.
    pub fn rank(&mut self, text: &str, now: Millis) -> Vec<Ranked> {
        let made = Typing { data: &self.data, names: &self.names, here: &self.here, now }.rows(text);
        let ctx = RankContext { phone_here: self.phone_here(), memory: &self.data.memory, now, limit: MAX_ROWS };
        self.palette.search(text, made, ctx)
    }

    /// The rows for `text`: the ranked ones, or [`Bar::empty_rows`] with nothing typed.
    pub fn rows(&mut self, text: &str, now: Millis) -> Vec<Arc<PaletteRow>> {
        if text.trim().is_empty() {
            return self.empty_rows(now);
        }
        self.rank(text, now).into_iter().map(|r| r.row).collect()
    }

    /// Shown before anything is typed, at most nine: pinned, what is live now, recent, then suggestions.
    pub fn empty_rows(&self, now: Millis) -> Vec<Arc<PaletteRow>> {
        let data = &*self.data;
        let mut out: Vec<Arc<PaletteRow>> = Vec::new();
        let mut add = |id: &str| {
            if let Some(row) = self.find(id)
                && out.len() < SLOTS
                && !out.iter().any(|r| r.id == id)
                && !data.memory.hidden.iter().any(|h| h == id)
            {
                out.push(Arc::clone(row));
            }
            out.len()
        };
        for id in &data.memory.pins {
            add(id);
        }
        // Now: at most two live rows.
        let live = [
            (data.call.as_ref().is_some_and(|c| c.state == CallPhase::Ringing), "cmd:answer"),
            (fresh_code(data, now).is_some(), "cmd:copyCode"),
            (data.deep.as_ref().is_some_and(|d| d.active), "cmd:deepEnd"),
            (data.ringing, "cmd:ring"),
            (data.torch == Some(true), "cmd:torch"),
        ];
        for (_, id) in live.into_iter().filter(|(on, id)| *on && self.find(id).is_some()).take(2) {
            add(id);
        }
        for recent in data.memory.recent.iter().take(5) {
            add(&recent.id);
        }
        if add("") < 6 {
            // Apps usually opened around this hour.
            let hour = self.here.wall(now).hour() as usize;
            let mut apps: Vec<(&str, f64)> = data
                .memory
                .all
                .iter()
                .filter(|(id, _)| id.starts_with("app:"))
                .filter_map(|(id, pick)| {
                    let hours = pick.hours.as_ref().filter(|h| h.len() == 24)?;
                    let often = hours[hour] * 2.0 + hours[(hour + 23) % 24] + hours[(hour + 1) % 24];
                    (often > 0.0).then_some((id.as_str(), often))
                })
                .collect();
            apps.sort_by(|a, b| b.1.total_cmp(&a.1));
            for (id, _) in apps.into_iter().take(3) {
                add(id);
            }
        }
        // A first open, before anything was picked: a few things worth knowing the bar does.
        if add("") < 3 {
            for id in ["cmd:mirror", "cmd:sendClipboard", "cmd:ring", "answer:battery"] {
                add(id);
            }
        }
        out
    }

    /// Everything the top level shows for `text`: its rows, what the history found last, what the
    /// phone's files found for that same text, then Ponshi, always last. With nothing typed, `choices`
    /// are Ponshi's own from the answer on screen, above the empty bar's rows.
    pub fn list(&mut self, text: &str, found: &Found, now: Millis) -> Vec<Arc<PaletteRow>> {
        let rows = self.rows(text, now);
        if text.trim().is_empty() {
            return found.choices.iter().map(|c| Arc::new(choice_row(c))).chain(rows).collect();
        }
        let files = if found.files.0 == text { found.files.1.clone() } else { Vec::new() };
        let mut out = merge_below(merge_below(rows, found.history.clone()), files);
        out.push(Arc::new(self.ponshi_row(text)));
        out
    }

    /// Why Ponshi can't be asked now; None when it can.
    pub fn ponshi_away(&self) -> Option<String> {
        match &self.data.phone {
            None => Some(NO_PHONE.to_owned()),
            Some(phone) if !phone.connected => Some(format!("{} is away", phone.name)),
            Some(_) if !lists(&self.data, Feature::Assistant) => Some(ASSISTANT_OFF.to_owned()),
            Some(_) => None,
        }
    }

    fn ponshi_row(&self, text: &str) -> PaletteRow {
        PaletteRow {
            detail: self.ponshi_away(),
            on_phone: true,
            enter: Enter::AskPonshi,
            ..PaletteRow::new("q:ponshi", RowKind::Command, format!("Ask Ponshi: {}", text.trim()), Glyph::Ponshi)
        }
    }

    /// Tab on a contact: Call, Text and Copy for its numbers.
    pub fn contact_rows(&self, contact: &BarContact) -> Vec<Arc<PaletteRow>> {
        people::contact_sub_rows(contact, &self.data).into_iter().map(Arc::new).collect()
    }

    /// Cmd or Ctrl+K on a row: Pin, Set shortcut, Copy, Hide from results. `key` is the row's own
    /// shortcut as the system writes it ("⌥ ⌘ R"), when it has one.
    pub fn actions(&self, row: &PaletteRow, key: Option<&str>) -> Vec<Arc<PaletteRow>> {
        let kept = self.find(&row.id).is_some() && remembered(&row.id);
        let can_have_key = kept && keyable(&row.id) && matches!(row.enter, Enter::Run(_) | Enter::Fill);
        let edit = |id: &str, title: &str, glyph, edit, detail: Option<String>| {
            Arc::new(PaletteRow { detail, enter: Enter::Edit(edit), ..PaletteRow::new(id, RowKind::Command, title, glyph) })
        };
        let mut out = Vec::new();
        if kept {
            out.push(if self.data.memory.pins.contains(&row.id) {
                edit("ra:unpin", "Unpin", Glyph::Pin, RowEdit::Unpin, None)
            } else {
                edit("ra:pin", "Pin", Glyph::Pin, RowEdit::Pin, Some("First when the bar opens".to_owned()))
            });
        }
        if can_have_key {
            match key {
                Some(key) => {
                    let runs = Some(format!("{key} runs it from anywhere"));
                    out.push(edit("ra:key", "Change shortcut", Glyph::Keyboard, RowEdit::SetKey, runs));
                    out.push(edit("ra:unkey", "Remove shortcut", Glyph::Keyboard, RowEdit::RemoveKey, Some(key.to_owned())));
                }
                None => {
                    let what = Some("A key that runs it from anywhere, without the bar".to_owned());
                    out.push(edit("ra:key", "Set shortcut", Glyph::Keyboard, RowEdit::SetKey, what));
                }
            }
        }
        let copied = clip(row.copied().split('\n').next().unwrap_or_default(), 80);
        out.push(edit("ra:copy", "Copy", Glyph::Copy, RowEdit::Copy, some_text(copied.to_owned())));
        if kept {
            out.push(edit("ra:hide", "Hide from results", Glyph::Hide, RowEdit::Hide, Some("Settings > Cache brings it back".to_owned())));
        }
        out
    }

    /// A notification the history found for `search`.
    pub fn history_row(&self, item: &HistoryItem, search: &str, now: Millis) -> PaletteRow {
        let line = match &item.sender {
            Some(sender) if !sender.is_empty() => format!("{sender}: {}", item.text),
            _ => item.text.clone(),
        };
        let line = line.split_whitespace().collect::<Vec<_>>().join(" ");
        let open = BarAction::Notif {
            phone_id: item.phone_id.clone(),
            pkg: item.pkg.clone(),
            title: item.title.clone(),
            time: item.time,
            search: search.trim().to_owned(),
            here: None,
        };
        PaletteRow {
            detail: some_text(join([Some(item.app_name.clone()), Some(self.here.since(item.time, now)), Some(line)])),
            icon: RowIcon::App { pkg: item.pkg.clone(), label: item.app_name.clone() },
            phone_id: Some(item.phone_id.clone()),
            enter: Enter::Run(act("Open", open)),
            value: Some(item.text.clone()),
            ..PaletteRow::new(
                format!("n:{}", item.id),
                RowKind::Notification,
                if item.title.is_empty() { &item.app_name } else { &item.title },
                Glyph::Notification,
            )
        }
    }

    /// A file or folder found on the phone: Enter brings it here and opens it, Cmd or Ctrl+Enter
    /// shows it in its folder.
    pub fn file_row(&self, entry: &PhoneEntry) -> PaletteRow {
        let place = match self.data.os {
            OsName::Darwin => "Show in Finder",
            OsName::Win32 => "Show in Explorer",
            OsName::Linux => "Show in folder",
        };
        let size = if entry.dir { "Folder".to_owned() } else { size_text(entry.size) };
        let day = (entry.modified != 0).then(|| self.here.locale.day_month_year(self.here.wall(entry.modified).date()));
        let get = |reveal| BarAction::PhoneFile { entry: entry.clone(), reveal };
        PaletteRow {
            detail: some_text(join([Some(phone_folder_text(&entry.path)), Some(size), day])),
            on_phone: true,
            enter: Enter::Run(act(if entry.dir { "Download" } else { "Open" }, get(entry.dir))),
            third: Some(act(place, get(true))),
            value: Some(entry.name.clone()),
            ..PaletteRow::new(
                format!("q:file:{}", entry.path),
                RowKind::File,
                &entry.name,
                if entry.dir { Glyph::Folder } else { Glyph::File },
            )
        }
    }
}

/// What came later for the typed text.
#[derive(Clone, Debug, Default)]
pub struct Found {
    /// The last answer, whatever text it was for. It stays until the next one, so the rows don't blink with every letter.
    pub history: Vec<Arc<PaletteRow>>,
    /// Kept with the text it was asked for, and shown only for that.
    pub files: (String, Vec<Arc<PaletteRow>>),
    pub choices: Vec<Choice>,
}

/// The rows of a level below the top one (a contact's numbers, a row's actions) that hold the typed words.
pub fn filter_level(rows: &[Arc<PaletteRow>], text: &str) -> Vec<Arc<PaletteRow>> {
    let want = fold(text).trim().to_owned();
    rows.iter().filter(|r| fold(&r.title).contains(&want)).cloned().collect()
}

/// Tab on an app: its shortcuts, as the phone answered. `mirror`: the phone screen comes up with one.
pub fn shortcut_rows(pkg: &str, label: &str, shortcuts: &[AppShortcut], mirror: bool) -> Vec<Arc<PaletteRow>> {
    let row = |shortcut: &AppShortcut| {
        let open = |mirror| BarAction::App { pkg: pkg.to_owned(), shortcut_id: Some(shortcut.id.clone()), mirror };
        Arc::new(PaletteRow {
            detail: Some(label.to_owned()),
            on_phone: true,
            icon: RowIcon::App { pkg: pkg.to_owned(), label: label.to_owned() },
            enter: Enter::Run(act("Open", open(mirror))),
            alt: mirror.then(|| act("Open on phone only", open(false))),
            ..PaletteRow::new(format!("sc:{pkg}:{}", shortcut.id), RowKind::App, &shortcut.label, Glyph::Phone)
        })
    };
    shortcuts.iter().take(30).map(row).collect()
}

fn choice_row(choice: &Choice) -> PaletteRow {
    PaletteRow {
        detail: choice.detail.clone(),
        enter: Enter::Choose(choice.id.clone()),
        ..PaletteRow::new(format!("choice:{}", choice.id), RowKind::Command, &choice.label, Glyph::Ponshi)
    }
}

/// Every row that comes from the data, in the order that breaks ties.
fn all_rows(data: &BarData, here: &Here, now: Millis) -> Vec<PaletteRow> {
    let mut rows = fixed_rows(data, here, now);
    rows.extend(people::contact_rows(data, now));
    rows.extend(item_rows(data));
    rows.extend(people::call_rows(data, here, now));
    rows.extend(people::thread_rows(data, here, now));
    rows
}

/// The row with this id made from the data as it is now, for a row's global key.
pub fn find_row(data: &BarData, id: &str, here: &Here, now: Millis) -> Option<PaletteRow> {
    all_rows(data, here, now).into_iter().find(|row| row.id == id)
}

#[cfg(test)]
mod tests;
