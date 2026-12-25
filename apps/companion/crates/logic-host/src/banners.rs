//! Which phone notifications become banners, what a banner holds, and which banners are on screen.
//! How long they stay is in [`calm_logic::banners`].

use calm_logic::banners::{NOTICE_MS, banner_life};
use calm_types::Millis;
use calm_types::bridge::{Banner, BannerCorner, BannerPhone, OsName, RichBanner, Settings};
use calm_types::protocol::Notif;

use crate::menu::MenuItem;
use crate::notices::Notice;

/// The banners' window holds memory; close it after this long without cards.
pub const IDLE_CLOSE_MS: u64 = 2 * 60_000;

/// Whether a pause from the tray or Do not disturb here makes banners and CalmOS's news wait.
pub fn quiet_here(dnd_here: bool, paused_until: Millis, now: Millis) -> bool {
    dnd_here || now < paused_until
}

/// What becomes of a notification that just arrived. The Notifications page lists it whatever this says.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Arrival {
    /// Nothing, and it is not marked as seen: one first seen while quiet still gets its banner when the
    /// phone posts it again later.
    Quiet,
    /// Mark it as seen, and show a banner if it was not seen before.
    Banner,
    /// Mark it as seen, and if it was not seen before count it for the notice at deep mode's end, so
    /// that posting it again does not inflate the count.
    HeldBack,
}

/// `held_by_phone`: the phone's own Do not disturb holds it, as its Computers settings say.
pub fn arrival(notif: &Notif, settings: &Settings, held_by_phone: bool, quiet_here: bool, deep_mode: bool) -> Arrival {
    let muted = settings.banner_muted.contains_key(&notif.pkg);
    if notif.silent || held_by_phone || quiet_here || !settings.banner_show || muted {
        Arrival::Quiet
    } else if deep_mode {
        Arrival::HeldBack
    } else {
        Arrival::Banner
    }
}

fn banner(id: String, title: String, body: String, time: Millis, settings: &Settings) -> Banner {
    Banner {
        id,
        title,
        body,
        time,
        icon: None,
        phone: None,
        rich: None,
        life: banner_life(settings.banner_keep_s).map(|ms| ms as f64),
        notice: None,
        open_label: None,
        bottom: settings.banner_corner == BannerCorner::Bottom,
    }
}

/// A phone notification's banner. `icon` is its app's, as base64 PNG.
pub fn phone_banner(notif: &Notif, phone_name: &str, icon: Option<String>, rich: RichBanner, settings: &Settings) -> Banner {
    let title = if notif.title.is_empty() { &notif.app_name } else { &notif.title };
    let phone = BannerPhone {
        name: phone_name.into(),
        app_name: notif.app_name.clone(),
        can_reply: notif.can_reply,
        actions: notif.actions.clone(),
    };
    Banner {
        icon,
        phone: Some(phone),
        rich: Some(rich),
        ..banner(notif.key.clone(), title.clone(), notif.text.clone(), notif.time, settings)
    }
}

/// One of CalmOS's own notices: one short line that leaves after a few seconds. `nonce` keeps two at
/// the same moment apart. `open_label` names the button of one that opens something ("Show").
pub fn notice_banner(notice: Notice, open_label: Option<&str>, now: Millis, nonce: u64, settings: &Settings) -> Banner {
    Banner {
        life: Some(NOTICE_MS as f64),
        notice: Some(true),
        open_label: open_label.map(Into::into),
        ..banner(format!("notice:{now}:{nonce}"), notice.title, notice.body, now, settings)
    }
}

/// Settings' Test button: a card like a phone notification's, with the time and corner from Settings.
pub fn test_banner(now: Millis, settings: &Settings) -> Banner {
    let notice = test_notice();
    banner(format!("test:{now}"), notice.title, notice.body, now, settings)
}

/// The same where only the system can show it.
pub fn test_notice() -> Notice {
    Notice::new("Test notification", "Notifications from your phone show like this.")
}

/// A phone notification as the system shows it. Wayland lets no window place itself, so banners there
/// stay with the system's notifications.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SystemNote {
    pub title: String,
    pub subtitle: Option<String>,
    pub body: String,
    /// The reply field's placeholder, when it takes one.
    pub reply: Option<&'static str>,
    /// Titles of the notification's first actions, in order.
    pub actions: Vec<String>,
    pub close_label: Option<&'static str>,
}

/// Only macOS shows a subtitle, a reply field and buttons.
pub fn system_note(notif: &Notif, os: OsName) -> SystemNote {
    let mac = os == OsName::Darwin;
    let titled = !notif.title.is_empty();
    SystemNote {
        title: if titled { notif.title.clone() } else { notif.app_name.clone() },
        subtitle: mac.then(|| notif.app_name.clone()),
        body: if mac || !titled { notif.text.clone() } else { format!("{}\n{}", notif.text, notif.app_name) },
        reply: (mac && notif.can_reply).then_some("Reply"),
        actions: notif.actions.iter().take(if mac { 3 } else { 0 }).map(|action| action.title.clone()).collect(),
        close_label: (mac && !notif.actions.is_empty()).then_some("Close"),
    }
}

/// The phone app a banner came from.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct FromApp {
    pub pkg: String,
    pub name: String,
}

/// The menu over a phone banner. Its one item stops that app's banners here.
pub fn banner_menu(from: FromApp) -> Vec<MenuItem<FromApp>> {
    let name = if from.name.is_empty() { "this app" } else { &from.name };
    vec![MenuItem::item(format!("Stop banners from {name} on this computer"), from.clone())]
}

#[derive(Clone, Debug)]
struct Shown<H> {
    id: String,
    app: Option<FromApp>,
    replyable: bool,
    does: H,
}

/// The banners on screen, oldest first, each with what it does when used (`H`, the host's own).
#[derive(Clone, Debug)]
pub struct BannerList<H>(Vec<Shown<H>>);

impl<H> Default for BannerList<H> {
    fn default() -> Self {
        Self(Vec::new())
    }
}

impl<H> BannerList<H> {
    /// A banner shown again moves to the end.
    pub fn show(&mut self, banner: &Banner, app: Option<FromApp>, does: H) {
        self.take(&banner.id);
        let replyable = banner.phone.as_ref().is_some_and(|phone| phone.can_reply);
        self.0.push(Shown { id: banner.id.clone(), app, replyable, does });
    }

    /// Takes a banner off: opened, closed, or its notification went. `None` when it was not there, so
    /// the window needs no word of it.
    pub fn take(&mut self, id: &str) -> Option<H> {
        let at = self.0.iter().position(|shown| shown.id == id)?;
        Some(self.0.remove(at).does)
    }

    /// What a banner that stays does: an action or a reply.
    pub fn get(&self, id: &str) -> Option<&H> {
        self.0.iter().find(|shown| shown.id == id).map(|shown| &shown.does)
    }

    /// Takes off every banner from `pkg`, as once its banners are stopped, and returns their ids.
    pub fn remove_app(&mut self, pkg: &str) -> Vec<String> {
        self.0.extract_if(.., |shown| shown.app.as_ref().is_some_and(|app| app.pkg == pkg)).map(|shown| shown.id).collect()
    }

    pub fn app_of(&self, id: &str) -> Option<&FromApp> {
        self.0.iter().find(|shown| shown.id == id)?.app.as_ref()
    }

    /// The newest banner that takes a reply.
    pub fn latest_replyable(&self) -> Option<&str> {
        self.0.iter().rfind(|shown| shown.replyable).map(|shown| shown.id.as_str())
    }
}

/// Reply to latest with no banner to reply in: the newest notification that takes a reply, else the
/// newest of all, opened on the Notifications page.
pub fn latest_to_reply<'a>(notifs: impl IntoIterator<Item = &'a Notif>) -> Option<&'a Notif> {
    notifs.into_iter().max_by_key(|notif| (notif.can_reply, notif.time))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::settings::defaults_for;
    use crate::testing::notif;
    use calm_types::protocol::NotifAction;

    fn settings() -> Settings {
        defaults_for(OsName::Linux, String::new())
    }

    fn rich(notif: &Notif) -> RichBanner {
        RichBanner { phone_id: "a".into(), notif: notif.clone(), counterpart: None, link: None, pictures: true }
    }

    #[test]
    fn a_notification_becomes_a_banner_unless_something_holds_it() {
        let loud = notif("k", "Chat", "Sam", 1);
        let silent = Notif { silent: true, ..loud.clone() };
        let on = settings();
        let off = Settings { banner_show: false, ..on.clone() };
        let muted = Settings { banner_muted: [(loud.pkg.clone(), "Chat".into())].into(), ..on.clone() };
        for (notif, settings, held_by_phone, quiet, deep, want) in [
            (&loud, &on, false, false, false, Arrival::Banner),
            (&loud, &on, false, false, true, Arrival::HeldBack),
            (&silent, &on, false, false, false, Arrival::Quiet),
            (&loud, &on, true, false, false, Arrival::Quiet),
            (&loud, &on, false, true, true, Arrival::Quiet),
            (&loud, &off, false, false, true, Arrival::Quiet),
            (&loud, &muted, false, false, false, Arrival::Quiet),
        ] {
            assert_eq!(arrival(notif, settings, held_by_phone, quiet, deep), want);
        }
        assert!(quiet_here(true, 0, 5) && quiet_here(false, 6, 5) && !quiet_here(false, 5, 5));
    }

    #[test]
    fn a_banner_takes_its_words_from_the_notification_and_its_time_and_corner_from_settings() {
        let settings = Settings { banner_keep_s: 0, banner_corner: BannerCorner::Bottom, ..settings() };
        let untitled = Notif { text: "See you at 3".into(), can_reply: true, ..notif("k", "Chat", "", 7) };
        let card = phone_banner(&untitled, "Nord", None, rich(&untitled), &settings);
        assert_eq!((card.id.as_str(), card.title.as_str(), card.body.as_str(), card.time), ("k", "Chat", "See you at 3", 7));
        assert!(card.life.is_none() && card.bottom && card.phone.is_some_and(|p| p.can_reply));
        let line = notice_banner(Notice::new("Screenshot saved", "In Downloads/CalmOS"), Some("Show"), 9, 1, &settings);
        assert_eq!((line.life, line.notice, line.open_label.as_deref()), (Some(3000.0), Some(true), Some("Show")));
        assert_eq!(test_banner(9, &settings).notice, None);
    }

    #[test]
    fn the_systems_own_notification_names_the_app_where_there_is_room() {
        let action = |title: &str| NotifAction { id: title.into(), title: title.into(), semantic: None };
        let full =
            Notif { text: "Hi".into(), can_reply: true, actions: ["a", "b", "c", "d"].map(action).into(), ..notif("k", "Chat", "Sam", 1) };
        let mac = system_note(&full, OsName::Darwin);
        assert_eq!((mac.subtitle.as_deref(), mac.body.as_str(), mac.actions.len()), (Some("Chat"), "Hi", 3));
        assert_eq!((mac.reply, mac.close_label), (Some("Reply"), Some("Close")));
        let linux = system_note(&full, OsName::Linux);
        assert_eq!((linux.body.as_str(), linux.actions.len(), linux.reply), ("Hi\nChat", 0, None));
        let untitled = system_note(&Notif { title: String::new(), ..full }, OsName::Linux);
        assert_eq!((untitled.title.as_str(), untitled.body.as_str()), ("Chat", "Hi"));
    }

    #[test]
    fn the_list_knows_the_newest_reply_and_drops_a_muted_apps_banners() {
        let mut list = BannerList::default();
        let mut show = |id: &str, app: &str, can_reply| {
            let notif = Notif { can_reply, pkg: app.into(), ..notif(id, app, "Sam", 1) };
            let card = phone_banner(&notif, "Nord", None, rich(&notif), &settings());
            list.show(&card, Some(FromApp { pkg: app.into(), name: app.into() }), id.to_owned());
        };
        show("1", "chat", true);
        show("2", "mail", true);
        show("3", "chat", false);
        // Shown again: the newest now.
        show("1", "chat", true);
        assert_eq!(list.latest_replyable(), Some("1"));
        assert_eq!(list.remove_app("chat"), ["3", "1"]);
        assert_eq!(list.latest_replyable(), Some("2"));
        assert_eq!((list.get("2"), list.app_of("2").map(|app| app.name.as_str())), (Some(&"2".to_owned()), Some("mail")));
        assert_eq!((list.take("2"), list.take("2")), (Some("2".into()), None));
    }

    #[test]
    fn reply_to_latest_prefers_one_that_takes_a_reply() {
        let plain = notif("new", "Mail", "Bill", 9);
        let chat = |key, time| Notif { can_reply: true, ..notif(key, "Chat", "Sam", time) };
        let key = |list: &[Notif]| latest_to_reply(list).map(|n| n.key.clone());
        assert_eq!(key(&[plain.clone(), chat("a", 1), chat("b", 2)]).as_deref(), Some("b"));
        assert_eq!(key(&[plain, notif("old", "Mail", "Bill", 1)]).as_deref(), Some("new"));
        assert_eq!(key(&[]), None);
    }

    #[test]
    fn the_menu_over_a_banner_names_its_app() {
        let label = |name: &str| banner_menu(FromApp { pkg: "p".into(), name: name.into() })[0].label.clone();
        assert_eq!(label("Chat"), "Stop banners from Chat on this computer");
        assert_eq!(label(""), "Stop banners from this app on this computer");
    }
}
