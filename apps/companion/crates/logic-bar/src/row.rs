//! One row of the bar: what it shows and what each key on it does.

use std::sync::Arc;

use calm_types::bar::{BarAction, BarContact};

/// What a row is; each kind weighs differently in the ranking.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum RowKind {
    Calc,
    Command,
    App,
    Page,
    Answer,
    Contact,
    Call,
    Notification,
    Text,
    Note,
    Chat,
    File,
}

impl RowKind {
    /// Commands and apps first, then contacts and answers, then things found in the phone's data.
    pub const fn weight(self) -> f64 {
        match self {
            Self::Calc | Self::Command | Self::App => 1.0,
            Self::Page => 0.95,
            Self::Answer | Self::Contact => 0.9,
            Self::Call => 0.7,
            Self::Notification | Self::Text | Self::Note | Self::Chat => 0.6,
            Self::File => 0.5,
        }
    }
}

/// The glyphs rows draw when they have no app icon.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum Glyph {
    Ring,
    Dnd,
    Ringer,
    Deep,
    Camera,
    Scan,
    Volume,
    Media,
    Profile,
    Page,
    Phone,
    Screen,
    Clipboard,
    File,
    Code,
    Photo,
    Link,
    Notification,
    Note,
    Task,
    Chat,
    Spend,
    Habit,
    Calc,
    Battery,
    Time,
    Call,
    Ponshi,
    Pin,
    Copy,
    Hide,
    Torch,
    Lock,
    Screenshot,
    Panel,
    Recents,
    Wifi,
    Bluetooth,
    Internet,
    Alarm,
    Timer,
    Steps,
    Contact,
    Folder,
    Text,
    Reply,
    Missed,
    Keyboard,
}

#[derive(Clone, Debug, PartialEq)]
pub enum RowIcon {
    /// A phone app's own icon; until it is here, [`crate::words::letter_of`] its label.
    App {
        pkg: String,
        label: String,
    },
    Glyph(Glyph),
}

/// Something a key on a row runs in the host, and the word for it.
#[derive(Clone, Debug, PartialEq)]
pub struct RowAction {
    pub label: &'static str,
    pub action: BarAction,
}

/// What a row's own actions (Cmd or Ctrl+K) change.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum RowEdit {
    Pin,
    Unpin,
    /// Listen for the keys that will run the row from anywhere.
    SetKey,
    RemoveKey,
    Copy,
    Hide,
}

/// What Enter does.
#[derive(Clone, Debug, PartialEq)]
pub enum Enter {
    Run(RowAction),
    /// Puts [`PaletteRow::typed`] in the field, for the rest to be typed.
    Fill,
    AskPonshi,
    /// One of Ponshi's own choices, by its id.
    Choose(String),
    Edit(RowEdit),
    /// Only says its second line: the bar stays as it is.
    Say,
    /// An answer that is not here yet.
    Nothing,
}

/// What Tab opens; without one, Tab puts [`PaletteRow::typed`] in the field.
#[derive(Clone, Debug, PartialEq)]
pub enum Tab {
    /// The app's shortcuts, asked of the phone (`app.shortcuts`), then [`crate::bar::shortcut_rows`].
    App { pkg: String, label: String },
    /// The contact's numbers: Call, Text and Copy ([`Bar::contact_rows`](crate::Bar::contact_rows)).
    Contact(Arc<BarContact>),
}

#[derive(Clone, Debug, PartialEq)]
pub struct PaletteRow {
    /// Stays the same across runs ("cmd:ring", "app:com.example"), so picks and pins find it again.
    /// Rows made from the typed text start with "q:" and are never remembered.
    pub id: String,
    pub kind: RowKind,
    pub title: String,
    /// The second line.
    pub detail: Option<String>,
    /// More words that find the row: other names, the app's name.
    pub keywords: Option<String>,
    /// Needs the phone: sinks below the rest and shows "phone away" while it is away.
    pub on_phone: bool,
    /// What Tab puts in the field, when not the title.
    pub fill: Option<String>,
    /// The score of a row made from the typed text; the index scores the rest.
    pub score: Option<f64>,
    /// Lifts the row above others that match as well (a starred contact).
    pub boost: f64,
    pub icon: RowIcon,
    /// The phone the app icon comes from, when not the bar's own.
    pub phone_id: Option<String>,
    pub enter: Enter,
    /// Option or Alt+Enter.
    pub alt: Option<RowAction>,
    /// Cmd or Ctrl+Enter.
    pub third: Option<RowAction>,
    pub tab: Option<Tab>,
    /// What Copy in the row's actions copies, when not its title.
    pub value: Option<String>,
}

/// The Enter keys.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Press {
    Enter,
    /// Option or Alt+Enter.
    Alt,
    /// Cmd or Ctrl+Enter.
    Command,
}

/// What a press asks of the bar.
#[derive(Clone, Debug, PartialEq)]
pub enum Pressed<'a> {
    Run(&'a BarAction),
    /// Put this in the bar's own field, at the top level.
    Type(&'a str),
    AskPonshi,
    Choose(&'a str),
    /// Open Assistant on the bar's talk with Ponshi.
    ContinueChat,
    Edit(RowEdit),
    /// Show this in the status line.
    Say(&'a str),
    Nothing,
}

/// What Tab asks of the bar.
#[derive(Clone, Debug, PartialEq)]
pub enum TabPress<'a> {
    Open(&'a Tab),
    Type(&'a str),
    Nothing,
}

impl PaletteRow {
    /// A row that does nothing yet, for the fields a caller doesn't name.
    pub fn new(id: impl Into<String>, kind: RowKind, title: impl Into<String>, glyph: Glyph) -> Self {
        Self {
            id: id.into(),
            kind,
            title: title.into(),
            detail: None,
            keywords: None,
            on_phone: false,
            fill: None,
            score: None,
            boost: 1.0,
            icon: RowIcon::Glyph(glyph),
            phone_id: None,
            enter: Enter::Nothing,
            alt: None,
            third: None,
            tab: None,
            value: None,
        }
    }

    pub fn press(&self, press: Press) -> Pressed<'_> {
        match &self.enter {
            Enter::AskPonshi | Enter::Choose(_) if press == Press::Command => Pressed::ContinueChat,
            Enter::AskPonshi => Pressed::AskPonshi,
            Enter::Choose(id) => Pressed::Choose(id),
            Enter::Edit(edit) => Pressed::Edit(*edit),
            Enter::Say => Pressed::Say(self.detail.as_deref().unwrap_or_default()),
            Enter::Fill => Pressed::Type(self.typed()),
            Enter::Run(_) | Enter::Nothing => {
                let action = match press {
                    Press::Enter => self.run(),
                    Press::Alt => self.alt.as_ref(),
                    Press::Command => self.third.as_ref(),
                };
                action.map_or(Pressed::Nothing, |a| Pressed::Run(&a.action))
            }
        }
    }

    pub fn tab(&self) -> TabPress<'_> {
        match (&self.tab, self.has_actions()) {
            (_, false) => TabPress::Nothing,
            (Some(tab), true) => TabPress::Open(tab),
            (None, true) => TabPress::Type(self.typed()),
        }
    }

    /// Whether Cmd or Ctrl+K opens the row's actions.
    pub fn has_actions(&self) -> bool {
        matches!(self.enter, Enter::Run(_) | Enter::Fill | Enter::Nothing)
    }

    /// What Enter runs in the host, if anything.
    pub fn run(&self) -> Option<&RowAction> {
        match &self.enter {
            Enter::Run(run) => Some(run),
            _ => None,
        }
    }

    pub fn typed(&self) -> &str {
        self.fill.as_deref().unwrap_or(&self.title)
    }

    /// What Copy in the row's actions copies.
    pub fn copied(&self) -> &str {
        self.value.as_deref().unwrap_or(&self.title)
    }

    /// The word after the Enter sign on the selected row; None on a row that only says something.
    pub fn enter_word(&self) -> Option<&'static str> {
        match &self.enter {
            Enter::Run(run) => Some(run.label),
            Enter::Fill => Some("Type"),
            Enter::AskPonshi => Some("Ask"),
            Enter::Choose(_) => Some("Choose"),
            Enter::Edit(_) | Enter::Nothing => Some("Run"),
            Enter::Say => None,
        }
    }

    /// "on phone" or "phone away", on rows that need the phone.
    pub fn phone_mark(&self, phone_here: bool) -> Option<&'static str> {
        (self.on_phone && self.enter != Enter::AskPonshi).then_some(if phone_here { "on phone" } else { "phone away" })
    }
}
