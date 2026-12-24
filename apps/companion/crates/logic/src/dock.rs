//! What the main window's dock shows: the nine pages in the View menu's order and keys, and the
//! words of each tooltip, which is where a page's name shows.

use calm_types::View;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct MenuPage {
    pub view: View,
    pub label: &'static str,
    /// The page's key with Cmd or Ctrl.
    pub accelerator: &'static str,
}

const fn page(view: View, label: &'static str, accelerator: &'static str) -> MenuPage {
    MenuPage { view, label, accelerator }
}

/// The View menu's pages, in order. The app menu and the shortcut list in Settings read this too.
pub const MENU_PAGES: [MenuPage; 10] = [
    page(View::Home, "Home", "CmdOrCtrl+1"),
    page(View::Notifications, "Notifications", "CmdOrCtrl+2"),
    page(View::Messages, "Messages", "CmdOrCtrl+3"),
    page(View::Calls, "Calls", "CmdOrCtrl+4"),
    page(View::Photos, "Photos", "CmdOrCtrl+5"),
    page(View::Files, "Phone files", "CmdOrCtrl+6"),
    page(View::Apps, "Apps", "CmdOrCtrl+7"),
    page(View::Lists, "Lists", "CmdOrCtrl+8"),
    page(View::Time, "Screen time", "CmdOrCtrl+9"),
    page(View::Chats, "Assistant", "CmdOrCtrl+0"),
];

pub const SETTINGS_ACCELERATOR: &str = "CmdOrCtrl+,";

/// The View menu's pages without `hidden` ones (pages the phone's build can't fill). The rest keep their keys.
pub fn menu_pages(hidden: &[View]) -> impl Iterator<Item = MenuPage> {
    MENU_PAGES.into_iter().filter(|page| !hidden.contains(&page.view))
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct DockItem {
    pub page: MenuPage,
    /// Dimmed: it needs a phone and none is paired. A click opens pairing on Home.
    pub off: bool,
}

/// The dock's main pill, without Assistant (it opens from the Ask pill's menu and Cmd 0). Settings
/// is a round button of its own ([`SETTINGS_ITEM`]).
pub fn dock_items(hidden: &[View], paired: bool) -> Vec<DockItem> {
    menu_pages(hidden)
        .filter(|page| page.view != View::Chats)
        .map(|page| DockItem { page, off: !paired && !matches!(page.view, View::Home | View::Time) })
        .collect()
}

pub const SETTINGS_ITEM: DockItem = DockItem { page: page(View::Settings, "Settings", SETTINGS_ACCELERATOR), off: false };

/// What a dimmed page says, to the eye and to screen readers.
pub fn off_label(label: &str) -> String {
    format!("{label}: pair a phone to use")
}

/// The tooltip: "Messages ⌘3", with `keys` writing the shortcut for this system; why it is dimmed while it is.
pub fn dock_tip(item: &DockItem, keys: impl Fn(&str) -> String) -> String {
    if item.off { off_label(item.page.label) } else { format!("{} {}", item.page.label, keys(item.page.accelerator)) }
}

#[cfg(test)]
mod tests {
    use calm_types::bridge::Unshared;

    use super::*;
    use crate::buildshares::hidden_views;

    fn keys(accelerator: &str) -> String {
        accelerator.replace("CmdOrCtrl+", "⌘")
    }

    #[test]
    fn tooltips_name_each_page_with_its_key_and_leave_assistant_out() {
        let tips: Vec<_> = dock_items(&[], true).iter().map(|item| dock_tip(item, keys)).collect();
        let want = [
            "Home ⌘1",
            "Notifications ⌘2",
            "Messages ⌘3",
            "Calls ⌘4",
            "Photos ⌘5",
            "Phone files ⌘6",
            "Apps ⌘7",
            "Lists ⌘8",
            "Screen time ⌘9",
        ];
        assert_eq!(tips, want);
        assert_eq!(dock_tip(&SETTINGS_ITEM, keys), "Settings ⌘,");
    }

    #[test]
    fn a_play_build_phone_leaves_pages_out_and_the_rest_keep_their_keys() {
        let items = dock_items(&hidden_views(&[Unshared::Texts, Unshared::Phonefiles]), true);
        use View::*;
        assert_eq!(items.iter().map(|i| i.page.view).collect::<Vec<_>>(), [Home, Notifications, Calls, Photos, Apps, Lists, Time]);
        assert_eq!(items[2].page.accelerator, "CmdOrCtrl+4");
    }

    #[test]
    fn with_no_phone_only_home_and_screen_time_work() {
        let items = dock_items(&[], false);
        assert_eq!(items.iter().filter(|i| !i.off).map(|i| i.page.view).collect::<Vec<_>>(), [View::Home, View::Time]);
        assert_eq!(dock_tip(&items[1], keys), "Notifications: pair a phone to use");
    }
}
