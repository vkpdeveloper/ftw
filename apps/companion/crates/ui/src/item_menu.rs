//! The menu of a phone photo or file: open, open with, save, copy and delete. The pill above the dock shows how each
//! goes and ends, so nothing here waits for an answer.

use std::rc::Rc;

use calm_logic::items::{Preview, preview_of};

use calm_types::bridge::{OpenWithApp, OsName, PhoneItem};
use calm_types::{Action, WindowKind};
use rune::Tx;

use crate::Ui;
use crate::kit::menu::MenuItem;
use crate::state::Run;

/// The apps for the item whose Open with was opened last; `None` inside while the computer looks for them.
pub(crate) struct OpenWith {
    item: PhoneItem,
    apps: Option<Vec<OpenWithApp>>,
}

/// `ui.open_menu(window, tx, at, move |ui| ItemMenu::new(&item).on_delete(..).items(ui))`
pub struct ItemMenu {
    item: PhoneItem,
    window: WindowKind,
    save: Option<Run>,
    delete: Option<Run>,
}

impl ItemMenu {
    pub fn new(item: &PhoneItem) -> Self {
        Self { item: item.clone(), window: WindowKind::Main, save: None, delete: None }
    }

    /// Saves in the page's own way instead of straight to the folder.
    #[must_use]
    pub fn on_save(mut self, run: impl Fn(&mut Ui, &mut Tx) + 'static) -> Self {
        self.save = Some(Rc::new(run));
        self
    }

    /// Adds Delete.
    #[must_use]
    pub fn on_delete(mut self, run: impl Fn(&mut Ui, &mut Tx) + 'static) -> Self {
        self.delete = Some(Rc::new(run));
        self
    }

    pub fn items(self, ui: &Ui) -> Vec<MenuItem> {
        let Self { item, window, save, delete } = self;
        let open = item.clone();
        let mut items = vec![
            MenuItem::new("Open on computer").on_press(move |ui, _| {
                let item = open.clone();
                ui.ask(window, |reply| Action::ItemOpen { item, reply }, |_, _, _| {});
            }),
            open_with(ui, window, &item),
            MenuItem::separator(),
        ];
        let saved = item.clone();
        let save = save.unwrap_or_else(|| Rc::new(move |ui: &mut Ui, _: &mut Tx| ui.save_item(window, saved.clone())));
        items.push(MenuItem::new(format!("Save to {}", ui.snap.save_to.label)).on_press(move |ui, tx| save(ui, tx)));
        if is_picture(&item) {
            items.push(MenuItem::new("Copy image").on_press(move |ui, _| {
                let item = item.clone();
                ui.ask(window, |reply| Action::ItemCopyImage { item, reply }, |_, _, _| {});
            }));
        } else if ui.can_copy_files() {
            items.push(MenuItem::new("Copy").on_press(move |ui, _| ui.copy_items(window, vec![item.clone()])));
        }
        if let Some(delete) = delete {
            items.extend([MenuItem::separator(), MenuItem::new("Delete").on_press(move |ui, tx| delete(ui, tx))]);
        }
        items
    }
}

fn is_picture(item: &PhoneItem) -> bool {
    match item {
        PhoneItem::Photo { .. } => true,
        PhoneItem::Video { .. } => false,
        PhoneItem::File(file) => preview_of(&file.name, file.mime.as_deref()) == Preview::Image,
    }
}

impl Ui {
    /// Copying files needs the system clipboard to take them, which Windows does not here.
    pub fn can_copy_files(&self) -> bool {
        self.snap.os != OsName::Win32
    }

    pub fn copy_items(&self, window: WindowKind, items: Vec<PhoneItem>) {
        self.ask(window, |reply| Action::ItemCopyFiles { items, reply }, |_, _, _| {});
    }

    pub fn save_item(&self, window: WindowKind, item: PhoneItem) {
        self.ask(window, |reply| Action::ItemSave { item, replace: false, reply }, |_, _, _| {});
    }

    fn open_item_with(&self, window: WindowKind, item: PhoneItem, app_id: Option<String>) {
        self.ask(window, |reply| Action::ItemOpenWith { item, app_id, reply }, |_, _, _| {});
    }

    fn find_apps(&mut self, window: WindowKind, item: PhoneItem) {
        self.open_with = Some(OpenWith { item: item.clone(), apps: None });
        let of = item.clone();
        self.ask(
            window,
            |reply| Action::ItemApps { item, reply },
            move |ui, _, apps| {
                // The answer may come after another item's menu opened.
                if let Some(open) = ui.open_with.as_mut().filter(|open| open.item == of) {
                    open.apps = Some(apps);
                }
            },
        );
    }
}

/// The computer's apps for this item, default first, then Other.
fn open_with(ui: &Ui, window: WindowKind, item: &PhoneItem) -> MenuItem {
    let apps = ui.open_with.as_ref().filter(|open| open.item == *item).and_then(|open| open.apps.as_deref());
    let other = ui.snap.os != OsName::Linux;
    let list = match apps {
        None => vec![MenuItem::words("Finding apps")],
        Some([]) if !other => vec![MenuItem::words("No apps found")],
        Some(apps) => {
            let (first, rest): (Vec<_>, Vec<_>) = apps.iter().partition(|app| app.is_default);
            let line = (!first.is_empty() && !rest.is_empty()).then(MenuItem::separator);
            let row = |app: &OpenWithApp| {
                let (item, id) = (item.clone(), app.id.clone());
                let name = if app.is_default { format!("{} (default)", app.name) } else { app.name.clone() };
                let row = MenuItem::new(name).on_press(move |ui, _| ui.open_item_with(window, item.clone(), Some(id.clone())));
                match &app.icon {
                    Some(icon) => row.picture(ui.data_image(icon)),
                    None => row,
                }
            };
            let mut list: Vec<_> = first.into_iter().map(row).chain(line).collect();
            list.extend(rest.into_iter().map(row));
            list
        }
    };
    let mut list = list;
    if other {
        if apps.is_some_and(|apps| !apps.is_empty()) {
            list.push(MenuItem::separator());
        }
        let item = item.clone();
        list.push(MenuItem::new("Other…").on_press(move |ui, _| ui.open_item_with(window, item.clone(), None)));
    }
    let item = item.clone();
    MenuItem::sub("Open with", list).on_open(move |ui, _| ui.find_apps(window, item.clone()))
}
