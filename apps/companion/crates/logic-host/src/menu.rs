//! Menus as plain data: the app shell draws them with the system's menus or in a window, and hands
//! back the command of the item that was picked. Two menus that compare equal need no rebuild.

/// A key shown beside an item.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct MenuKey {
    pub accelerator: String,
    /// The menu itself takes the key. False when it is only shown: a global shortcut or a window's
    /// own key handling already does it.
    pub taken: bool,
}

#[derive(Clone, Debug, PartialEq)]
pub enum MenuKind<C> {
    Plain,
    Separator,
    Checkbox(bool),
    Radio(bool),
    Submenu(Vec<MenuItem<C>>),
}

#[derive(Clone, Debug, PartialEq)]
pub struct MenuItem<C> {
    /// Empty on a separator, and on an item the system names itself.
    pub label: String,
    pub kind: MenuKind<C>,
    pub enabled: bool,
    pub key: Option<MenuKey>,
    /// A line under the label where the system can show one (macOS), a tooltip elsewhere.
    pub help: Option<&'static str>,
    pub command: Option<C>,
}

impl<C> MenuItem<C> {
    fn new(label: impl Into<String>, kind: MenuKind<C>, command: Option<C>) -> Self {
        Self { label: label.into(), kind, enabled: true, key: None, help: None, command }
    }

    pub fn item(label: impl Into<String>, command: C) -> Self {
        Self::new(label, MenuKind::Plain, Some(command))
    }

    /// A line that says something and can't be picked.
    pub fn status(label: impl Into<String>) -> Self {
        Self { enabled: false, ..Self::new(label, MenuKind::Plain, None) }
    }

    pub fn separator() -> Self {
        Self::new("", MenuKind::Separator, None)
    }

    pub fn checkbox(label: impl Into<String>, on: bool, command: C) -> Self {
        Self::new(label, MenuKind::Checkbox(on), Some(command))
    }

    pub fn radio(label: impl Into<String>, on: bool, command: C) -> Self {
        Self::new(label, MenuKind::Radio(on), Some(command))
    }

    pub fn submenu(label: impl Into<String>, items: Vec<Self>) -> Self {
        Self::new(label, MenuKind::Submenu(items), None)
    }

    pub fn enabled_if(mut self, enabled: bool) -> Self {
        self.enabled = enabled;
        self
    }

    /// The menu takes this key.
    pub fn takes(mut self, accelerator: impl Into<String>) -> Self {
        self.key = Some(MenuKey { accelerator: accelerator.into(), taken: true });
        self
    }

    /// The key is shown, and something else already handles it.
    pub fn shows(mut self, accelerator: Option<&str>) -> Self {
        self.key = accelerator.map(|a| MenuKey { accelerator: a.to_owned(), taken: false });
        self
    }

    pub fn with_help(mut self, help: &'static str) -> Self {
        self.help = Some(help);
        self
    }

    pub fn is_separator(&self) -> bool {
        matches!(self.kind, MenuKind::Separator)
    }

    pub fn items(&self) -> &[Self] {
        match &self.kind {
            MenuKind::Submenu(items) => items,
            _ => &[],
        }
    }
}

/// Drops separators at the ends and doubled ones, left by groups with nothing to show.
pub fn tidy<C>(items: Vec<MenuItem<C>>) -> Vec<MenuItem<C>> {
    let mut out: Vec<MenuItem<C>> = Vec::with_capacity(items.len());
    for item in items {
        if !item.is_separator() || out.last().is_some_and(|last| !last.is_separator()) {
            out.push(item);
        }
    }
    if out.last().is_some_and(MenuItem::is_separator) {
        out.pop();
    }
    out
}

/// Labels for tests and logs, `-` for a separator.
pub fn labels<C>(items: &[MenuItem<C>]) -> Vec<&str> {
    items.iter().map(|item| if item.is_separator() { "-" } else { item.label.as_str() }).collect()
}
