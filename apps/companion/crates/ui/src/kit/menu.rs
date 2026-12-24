//! Context menus and drop-down menus, drawn in the window: Rune has no system context menu on Linux.
//!
//! ```ignore
//! row.on_secondary_press(move |ui: &mut Ui, at, tx| {
//!     ui.open_menu(WindowKind::Main, tx, at, move |ui| vec![MenuItem::new("Copy").icon(&COPY_01).on_press(..)]);
//! })
//! ```
//!
//! The items are built again on every draw while the menu is open, so they follow the state.

use std::rc::Rc;
use std::time::Duration;

use calm_types::WindowKind;
use rune::{Align, El, Icon, Key, KeyEvent, PointerPress, Side, SurfaceFit, Tx, col, el, row};

use super::Parts;
use super::media::shown;
use crate::icons::ARROW_RIGHT_01;
use crate::state::Run;
use crate::{Look, Picture, Ui, motion};

type Build = Rc<dyn Fn(&Ui) -> Vec<MenuItem>>;

/// How long the pointer rests on an item before its submenu opens.
const SUB_DELAY: Duration = Duration::from_millis(100);

pub struct MenuItem {
    label: String,
    kind: Kind,
}

enum Kind {
    Act { lead: Lead, note: Option<String>, disabled: bool, run: Option<Run> },
    Sub { lead: Lead, items: Vec<MenuItem>, opened: Option<Run> },
    Words,
    Line,
}

/// What stands before an item's words.
enum Lead {
    None,
    Icon(&'static Icon),
    /// An app's own icon, which may still be on its way.
    Picture(Option<Picture>),
}

impl MenuItem {
    pub fn new(label: impl Into<String>) -> Self {
        Self { label: label.into(), kind: Kind::Act { lead: Lead::None, note: None, disabled: false, run: None } }
    }

    /// An item that opens more items beside it.
    pub fn sub(label: impl Into<String>, items: Vec<MenuItem>) -> Self {
        Self { label: label.into(), kind: Kind::Sub { lead: Lead::None, items, opened: None } }
    }

    /// Quiet words that are no choice: "Finding apps".
    pub fn words(label: impl Into<String>) -> Self {
        Self { label: label.into(), kind: Kind::Words }
    }

    pub fn separator() -> Self {
        Self { label: String::new(), kind: Kind::Line }
    }

    #[must_use]
    pub fn icon(mut self, glyph: &'static Icon) -> Self {
        if let Kind::Act { lead, .. } | Kind::Sub { lead, .. } = &mut self.kind {
            *lead = Lead::Icon(glyph);
        }
        self
    }

    /// An app's icon before its name; its place stays empty while the picture loads.
    #[must_use]
    pub fn picture(mut self, picture: Option<Picture>) -> Self {
        if let Kind::Act { lead, .. } = &mut self.kind {
            *lead = Lead::Picture(picture);
        }
        self
    }

    /// Quiet words at the right, such as the shortcut.
    #[must_use]
    pub fn note(mut self, words: impl Into<String>) -> Self {
        if let Kind::Act { note, .. } = &mut self.kind {
            *note = Some(words.into());
        }
        self
    }

    #[must_use]
    pub fn disabled(mut self, on: bool) -> Self {
        if let Kind::Act { disabled, .. } = &mut self.kind {
            *disabled = on;
        }
        self
    }

    #[must_use]
    pub fn on_press(mut self, f: impl Fn(&mut Ui, &mut Tx) + 'static) -> Self {
        if let Kind::Act { run, .. } = &mut self.kind {
            *run = Some(Rc::new(f));
        }
        self
    }

    /// The submenu opens: ask for what it will list.
    #[must_use]
    pub fn on_open(mut self, f: impl Fn(&mut Ui, &mut Tx) + 'static) -> Self {
        if let Kind::Sub { opened, .. } = &mut self.kind {
            *opened = Some(Rc::new(f));
        }
        self
    }
}

enum At {
    Point([f32; 2]),
    /// Under the element with this key.
    Under(String),
}

pub(crate) struct OpenMenu {
    window: WindowKind,
    at: At,
    build: Build,
    /// Which item's submenu is open.
    sub: Option<usize>,
    /// Counts menus, so opening another one plays its own entrance.
    made: u64,
}

impl Ui {
    /// Opens a menu at the pointer, or where the Menu key was pressed.
    pub fn open_menu(&mut self, window: WindowKind, tx: &mut Tx, at: PointerPress, build: impl Fn(&Ui) -> Vec<MenuItem> + 'static) {
        self.put_menu(window, tx, At::Point([at.x, at.y]), build);
    }

    /// Opens a menu under the button with this key.
    pub fn open_menu_under(
        &mut self,
        window: WindowKind,
        tx: &mut Tx,
        key: impl Into<String>,
        build: impl Fn(&Ui) -> Vec<MenuItem> + 'static,
    ) {
        self.put_menu(window, tx, At::Under(key.into()), build);
    }

    fn put_menu(&mut self, window: WindowKind, tx: &mut Tx, at: At, build: impl Fn(&Ui) -> Vec<MenuItem> + 'static) {
        let made = self.menu.as_ref().map_or(0, |menu| menu.made + 1);
        self.menu = Some(OpenMenu { window, at, build: Rc::new(build), sub: None, made });
        tx.animated();
    }

    pub fn close_menu(&mut self) {
        self.menu = None;
    }

    pub fn menu_open(&self) -> bool {
        self.menu.is_some()
    }

    fn set_sub(&mut self, sub: Option<usize>) {
        if let Some(menu) = &mut self.menu {
            menu.sub = sub;
        }
    }
}

pub(crate) fn layer(ui: &Ui, look: Look, window: WindowKind) -> Option<El> {
    let menu = ui.menu.as_ref().filter(|menu| menu.window == window)?;
    let items = (menu.build)(ui);
    if items.is_empty() {
        return None;
    }
    let list = panel(look, format!("menu-{}", menu.made));
    let list = match &menu.at {
        At::Point([x, y]) => list.anchored_rect([*x, *y, 1.0, 1.0], Side::Bottom, Align::Start, 0.0),
        At::Under(key) => list.anchored(key.clone(), Side::Bottom, Align::End, 6.0),
    };
    Some(
        list.anchored_margin(8.0)
            .modal_tx(true, |ui: &mut Ui, _| ui.close_menu())
            .children(items.into_iter().enumerate().map(|(i, item)| draw(look, item, &i.to_string(), Some(i), menu.sub))),
    )
}

/// The menu itself takes the focus when it opens, so the arrows go into its items at once.
fn panel(look: Look, key: String) -> El {
    motion::popover(look.panel(col()).key(key).min_w(210.0).max_w(300.0).padding(6.0).radius(16.0), 0.0, 0.0)
        .role("menu")
        .focus_group()
        .focusable(true)
        .tab_index(-1)
        .no_focus_ring()
}

/// `top` is the item's place in the menu itself, `None` in a submenu.
fn draw(look: Look, item: MenuItem, path: &str, top: Option<usize>, open: Option<usize>) -> El {
    let MenuItem { label, kind } = item;
    let line = |lead: Lead| {
        row()
            .key(format!("item-{path}"))
            .w_full()
            .h(36.0)
            .px(12.0)
            .gap(10.0)
            .radius(10.0)
            .center_y()
            .role("menuitem")
            .label(&*label)
            .focusable(true)
            .no_focus_ring()
            .focus_highlight(if look.glass.is_some() { look.strong } else { look.ink_at(0.09) })
            .maybe(match lead {
                Lead::None => None,
                Lead::Icon(glyph) => Some(look.icon(glyph, 16.0)),
                Lead::Picture(picture) => Some(el().size(18.0, 18.0).maybe(picture.map(|picture| shown(&picture, SurfaceFit::Fit)))),
            })
            // Not `grow`, which has no width of its own: the menu is as wide as its longest label.
            .child(look.text(13.5, &*label).shrink().min_w(0.0))
            .child(el().grow(1.0).ml(-10.0))
    };
    match kind {
        Kind::Words => row().w_full().h(36.0).px(12.0).center_y().child(look.text(13.5, label).color(look.muted)),
        Kind::Line => el().mx(8.0).my(4.0).h(1.0).fill(look.ink_at(0.08)).role("separator"),
        Kind::Act { lead, note, disabled, run } => {
            let item = line(lead).maybe(note.map(|note| look.text(12.5, note).color(look.muted)));
            // Moving to an item beside an open submenu closes it.
            let item = item.when(top.is_some() && open.is_some(), |item| {
                item.on_focus_change(|ui: &mut Ui, on, _| {
                    if on {
                        ui.set_sub(None);
                    }
                })
            });
            item.press_if(!disabled, move |ui: &mut Ui, tx: &mut Tx| {
                ui.close_menu();
                if let Some(run) = &run {
                    run(ui, tx);
                }
            })
        }
        Kind::Sub { lead, items, opened } => {
            let i = top.unwrap_or(0);
            let show = move |ui: &mut Ui, tx: &mut Tx, by_key: bool| {
                if ui.menu.as_ref().is_some_and(|menu| menu.sub != Some(i)) {
                    ui.set_sub(Some(i));
                    tx.animated();
                    if let Some(opened) = &opened {
                        opened(ui, tx);
                    }
                }
                if by_key {
                    tx.focus_when_shown(format!("item-{i}-0"), true);
                }
            };
            let show = Rc::new(show);
            let (pressed, keyed) = (show.clone(), show.clone());
            let item = line(lead)
                .has_popup(rune::HasPopup::Menu)
                .expanded(open == Some(i))
                .when(open == Some(i), |item| item.fill(if look.glass.is_some() { look.strong } else { look.ink_at(0.09) }))
                .child(look.icon(&ARROW_RIGHT_01, 14.0).color(look.muted).mr(-4.0))
                .on_press(move |ui: &mut Ui, tx: &mut Tx| pressed(ui, tx, tx.by_keys()))
                .hover_delays(SUB_DELAY, Duration::ZERO)
                .on_hover_change(move |ui: &mut Ui, on, tx| {
                    if on {
                        show(ui, tx, false);
                    }
                })
                .on_key(move |ui: &mut Ui, key: &KeyEvent, tx| {
                    let right = matches!(key.key, Key::Right);
                    if right {
                        keyed(ui, tx, true);
                    }
                    right
                });
            let list = (open == Some(i)).then(|| {
                let back = format!("item-{i}");
                panel(look, format!("menu-sub-{i}"))
                    .label(&*label)
                    .anchored(format!("item-{i}"), Side::Right, Align::Start, 4.0)
                    .anchored_margin(8.0)
                    .on_key(move |ui: &mut Ui, key: &KeyEvent, tx| {
                        let left = matches!(key.key, Key::Left);
                        if left {
                            ui.set_sub(None);
                            tx.focus(back.clone(), true);
                        }
                        left
                    })
                    .children(items.into_iter().enumerate().map(|(j, item)| draw(look, item, &format!("{i}-{j}"), None, None)))
            });
            el().w_full().child(item).maybe(list)
        }
    }
}
