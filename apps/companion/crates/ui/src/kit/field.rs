use rune::{Align, El, Icon, TextEdit, Tx, row, text_input};

use super::Parts;
use crate::state::Run;
use crate::{Look, Ui};

/// The key of a page's search field, which the Find shortcut focuses.
pub const FIND: &str = "find";

/// The round field: `look.pill_field("search", "Search", &page.words, |ui| &mut ui.page_mut::<Calls>().words)`.
pub struct PillField<'a> {
    look: Look,
    key: String,
    label: &'a str,
    edit: &'a TextEdit,
    of: fn(&mut Ui) -> &mut TextEdit,
    icon: Option<&'static Icon>,
    trailing: Option<El>,
    submit: Option<Run>,
    change: Option<Run>,
    small: bool,
    find: bool,
    prose: bool,
    autofocus: bool,
    disabled: bool,
}

impl PillField<'_> {
    #[must_use]
    pub fn icon(mut self, icon: &'static Icon) -> Self {
        self.icon = Some(icon);
        self
    }

    #[must_use]
    pub fn trailing(mut self, el: El) -> Self {
        self.trailing = Some(el);
        self
    }

    /// Return was pressed.
    #[must_use]
    pub fn on_submit(mut self, run: impl Fn(&mut Ui, &mut Tx) + 'static) -> Self {
        self.submit = Some(std::rc::Rc::new(run));
        self
    }

    /// The words changed; the edit already has them.
    #[must_use]
    pub fn on_change(mut self, run: impl Fn(&mut Ui, &mut Tx) + 'static) -> Self {
        self.change = Some(std::rc::Rc::new(run));
        self
    }

    /// 40 points tall, for a short window.
    #[must_use]
    pub fn small(mut self, small: bool) -> Self {
        self.small = small;
        self
    }

    /// The page's search field: the Find shortcut focuses it. Pair it with [`focus_find`] in the page's `PageSpec`.
    #[must_use]
    pub fn find(mut self) -> Self {
        self.find = true;
        self
    }

    /// For sentences, not names, numbers or a search: misspelled words get a mark.
    #[must_use]
    pub fn prose(mut self) -> Self {
        self.prose = true;
        self
    }

    /// Takes the keyboard when it appears.
    #[must_use]
    pub fn autofocus(mut self) -> Self {
        self.autofocus = true;
        self
    }

    #[must_use]
    pub fn disabled(mut self, disabled: bool) -> Self {
        self.disabled = disabled;
        self
    }

    pub fn el(self) -> El {
        let look = self.look;
        let (h, left, right) = if self.small { (40.0, 16.0, 4.0) } else { (48.0, 20.0, 6.0) };
        let key = if self.find { FIND.to_owned() } else { self.key };
        let pill = format!("{key}-field");
        let focus = key.clone();
        let mut input = look
            .field_input(self.edit, look.style(14.5), key, self.label, self.of)
            .h_full()
            .grow(1.0)
            .min_w(0.0)
            .single_line()
            .select_all_on_focus(self.find)
            .spellcheck(self.prose)
            .disabled(self.disabled);
        if self.autofocus {
            // Rune's own `autofocus` only acts in sheets and menus.
            let key = focus.clone();
            input = input.on_mount(move |_: &mut Ui, tx| {
                tx.live_only();
                tx.focus_when_shown(key.clone(), false);
            });
        }
        if let Some(run) = self.submit {
            input = input.on_submit(move |ui: &mut Ui, tx| run(ui, tx));
        }
        if let Some(run) = self.change {
            input = input.on_input_change(move |ui: &mut Ui, tx| run(ui, tx));
        }
        look.field_box(row().key(pill).w_full().h(h).radius(h / 2.0).pl(left).pr(right).gap(10.0).center_y(), self.edit.focused)
            .maybe(self.icon.map(|glyph| {
                look.icon(glyph, 19.0)
                    .color(look.ink_at(0.6))
                    .focusable(false)
                    .on_press(move |_: &mut Ui, tx: &mut Tx| tx.focus(focus.clone(), false))
                    .a11y_hidden()
            }))
            .child(input)
            .maybe(self.trailing)
    }
}

impl Look {
    pub fn pill_field<'a>(
        self,
        key: impl Into<String>,
        label: &'a str,
        edit: &'a TextEdit,
        of: fn(&mut Ui) -> &mut TextEdit,
    ) -> PillField<'a> {
        PillField {
            look: self,
            key: key.into(),
            label,
            edit,
            of,
            icon: None,
            trailing: None,
            submit: None,
            change: None,
            small: false,
            find: false,
            prose: false,
            autofocus: false,
            disabled: false,
        }
    }

    /// A bare text field in the app's colours, for a page's own box. `label` is its placeholder and its name.
    pub fn field_input(
        self,
        edit: &TextEdit,
        style: rune::TextStyle,
        key: impl Into<String>,
        label: &str,
        of: impl for<'a> Fn(&'a mut Ui) -> &'a mut TextEdit + 'static,
    ) -> El {
        text_input(edit, style)
            .key(key.into())
            .label(label)
            .placeholder(label, self.ink_at(0.45))
            .color(self.ink)
            .caret_color(self.ink)
            .align_y(Align::Center)
            .no_focus_ring()
            .on_edit(of)
    }
}

/// Focuses the page's search field and selects its words; one that is just opening gets the focus once it shows.
pub fn focus_find(_ui: &mut Ui, tx: &mut Tx) {
    tx.focus_when_shown(FIND, false);
}
