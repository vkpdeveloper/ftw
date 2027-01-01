//! Phone notifications and CalmOS's own notices, as banners or, where no window can place itself, as the
//! system's notifications.

use std::collections::{HashMap, VecDeque};
use std::path::PathBuf;
use std::sync::Arc;
use std::sync::atomic::Ordering;
use std::time::Duration;

use calm_link::Store;
use calm_logic::banners::{NoticeKind, notice_shows, set_muted};
use calm_logic::dnd::held_by_phone_dnd;
use calm_logic::seen::SeenNotifications;
use calm_logic_host::banners::{
    Arrival, BannerList, FromApp, SystemNote, arrival, banner_menu, notice_banner, phone_banner, quiet_here, system_note, test_banner,
    test_notice,
};
use calm_logic_host::notices::Notice;
use calm_logic_host::usage::UsageSource;
use calm_types::action::Reply;
use calm_types::bridge::{BannerDo, ImageId, OsName, UsageFeature, View};
use calm_types::protocol::Notif;
use calm_types::{PushEvent, WindowKind};
use serde::{Deserialize, Serialize};

use crate::engine::{Engine, Here, lock, now};
use crate::phones::Paired;
use crate::pictures::to_base64;
use crate::shell::{Notification, NotificationDid, Popup};

pub(crate) const SEEN_FILE: &str = "seen-notifications.json";
/// How long a banner waits for its app's icon.
const ICON_WAIT: Duration = Duration::from_millis(800);
/// How many of CalmOS's own system notifications a click still works on: no system says when one is gone.
const OWN_KEPT: usize = 20;

#[derive(Default, Serialize, Deserialize)]
pub(crate) struct SeenFile {
    #[serde(default)]
    ids: Vec<String>,
}

/// What a click on a notice does.
#[derive(Clone, Debug, PartialEq)]
pub(crate) enum Click {
    Reveal(PathBuf),
    Main(View),
    Url(String),
    RestartForUpdate,
}

/// What a banner or a system notification stands for.
#[derive(Clone)]
enum Does {
    Nothing,
    Click(Click),
    /// A notification on this phone.
    Phone {
        phone: Arc<Paired>,
        notif: Arc<Notif>,
    },
}

pub(crate) struct NoticeState {
    banners: BannerList<Does>,
    system: HashMap<String, Does>,
    /// CalmOS's own in `system`, oldest first. The phone's leave as the phone removes them.
    own: VecDeque<String>,
    seen: SeenNotifications,
    /// Banners deep mode kept back, told as it ends.
    held_back: usize,
    count: u64,
}

impl NoticeState {
    pub fn new(store: &Store) -> Self {
        let seen: SeenFile = store.read(SEEN_FILE).unwrap_or_default();
        Self {
            banners: BannerList::default(),
            system: HashMap::new(),
            own: VecDeque::new(),
            seen: SeenNotifications::new(seen.ids),
            held_back: 0,
            count: 0,
        }
    }

    /// What [`SEEN_FILE`] holds.
    pub fn seen_file(&self) -> SeenFile {
        SeenFile { ids: self.seen.ids() }
    }
}

impl Engine {
    // ---- CalmOS's own

    /// An answer to something just done: always shown.
    pub fn notice(self: &Here, notice: Notice) {
        self.show_notice(notice, None, NoticeKind::Answer);
    }

    pub fn notice_with(self: &Here, notice: Notice, click: Click) {
        self.show_notice(notice, Some(click), NoticeKind::Answer);
    }

    /// News that arrived by itself: it waits out a pause or Do not disturb here.
    pub fn news(self: &Here, notice: Notice, click: Option<Click>) {
        self.show_notice(notice, click, NoticeKind::News);
    }

    /// Something saved on this computer: "Screenshot saved", "In Downloads/CalmOS", with Show to see it in its folder.
    pub fn saved_notice(self: &Here, title: &str, body: &str, path: PathBuf) {
        self.notice_with(Notice::new(title, body), Click::Reveal(path));
    }

    /// One short line that leaves after a few seconds.
    fn show_notice(self: &Here, notice: Notice, click: Option<Click>, kind: NoticeKind) {
        if !notice_shows(kind, self.quiet_here()) {
            return;
        }
        let label = matches!(click, Some(Click::Reveal(_))).then_some("Show");
        let does = click.map_or(Does::Nothing, Does::Click);
        let count = {
            let mut state = lock(&self.notices);
            state.count += 1;
            state.count
        };
        let banner = notice_banner(notice.clone(), label, now(), count, &self.settings());
        if self.shell.draws_banners() {
            return self.show_banner(banner, None, does);
        }
        let note =
            SystemNote { title: notice.title, subtitle: None, body: notice.body, reply: None, actions: Vec::new(), close_label: None };
        self.show_system(banner.id, note, None, does);
    }

    pub fn quiet_here(&self) -> bool {
        quiet_here(self.dnd_here.load(Ordering::Relaxed), *lock(&self.paused_until), now())
    }

    pub fn test_notice(self: &Here) {
        if self.shell.draws_banners() {
            self.show_banner(test_banner(now(), &self.settings()), None, Does::Nothing);
        } else {
            self.notice(test_notice());
        }
    }

    fn show_banner(self: &Here, banner: calm_types::bridge::Banner, app: Option<FromApp>, does: Does) {
        lock(&self.notices).banners.show(&banner, app, does);
        self.show_banner_window();
        self.push(WindowKind::Banner, PushEvent::Banner(Box::new(banner)));
    }

    fn show_system(&self, id: String, note: SystemNote, icon: Option<Vec<u8>>, does: Does) {
        {
            let mut state = lock(&self.notices);
            if matches!(does, Does::Click(_)) {
                state.own.push_back(id.clone());
                if state.own.len() > OWN_KEPT
                    && let Some(oldest) = state.own.pop_front()
                {
                    state.system.remove(&oldest);
                }
            }
            if !matches!(does, Does::Nothing) {
                state.system.insert(id.clone(), does);
            }
        }
        self.shell.notify(Notification { id, note, icon });
    }

    // ---- the phone's

    /// Shows a phone notification here, unless something keeps this computer quiet; the Notifications page lists
    /// it either way.
    pub async fn mirror_notification(self: Here, phone: Arc<Paired>, notif: Arc<Notif>) {
        let live = phone.live();
        let settings = self.settings();
        let deep = live.deep.as_ref().is_some_and(|deep| deep.active);
        let held = held_by_phone_dnd(live.device.as_ref(), notif.dnd_silenced);
        let arrived = arrival(&notif, &settings, held, self.quiet_here(), deep);
        if arrived == Arrival::Quiet || notif.silent {
            return;
        }
        // Marked only once it is announced, so one first seen while quiet still gets its banner on a re-post later.
        // Deep mode counts as announced: its end notice says what came in, and re-posts must not add to that.
        {
            let mut state = lock(&self.notices);
            if !state.seen.first(&phone.id, &notif) {
                return;
            }
            if arrived == Arrival::HeldBack {
                state.held_back += 1;
            }
        }
        self.parts().seen_file.later();
        if arrived == Arrival::HeldBack {
            return;
        }
        let icon = tokio::time::timeout(ICON_WAIT, self.picture(&phone.id, ImageId::AppIcon(notif.pkg.clone()))).await.ok().flatten();
        let does = Does::Phone { phone: phone.clone(), notif: notif.clone() };
        if self.shell.draws_banners() {
            let rich = calm_logic::richnotif::rich_banner(&phone.id, &notif, &live.features, settings.notif_pictures);
            let banner = phone_banner(&notif, &phone.name(), icon.map(|bytes| to_base64(&bytes)), rich, &settings);
            let app = FromApp { pkg: notif.pkg.clone(), name: notif.app_name.clone() };
            return self.show_banner(banner, Some(app), does);
        }
        self.show_system(notif.key.clone(), system_note(&notif, self.about.os), icon.map(|bytes| bytes.to_vec()), does);
    }

    /// Its notification went, or was dealt with elsewhere.
    pub fn close_shown(&self, key: &str) {
        let (banner, system) = {
            let mut state = lock(&self.notices);
            (state.banners.take(key).is_some(), state.system.remove(key).is_some())
        };
        if banner {
            self.push(WindowKind::Banner, PushEvent::BannerGone(key.into()));
        }
        if system {
            self.shell.unnotify(key);
        }
    }

    /// What deep mode kept back, counted from zero again.
    pub fn take_held_back(&self) -> usize {
        std::mem::take(&mut lock(&self.notices).held_back)
    }

    // ---- using them

    /// Banners never take focus, so a click on one does not bring CalmOS forward by itself.
    pub fn show_notifications(self: &Here) {
        self.shell.come_forward();
        self.show_main(Some(View::Notifications), None);
    }

    fn click(self: &Here, does: Does) {
        match does {
            Does::Nothing => {}
            Does::Click(Click::Reveal(path)) => self.shell.reveal(path),
            Does::Click(Click::Main(view)) => self.show_main(Some(view), None),
            Does::Click(Click::Url(url)) => self.shell.open_url(&url),
            Does::Click(Click::RestartForUpdate) => self.parts().updates.restart(),
            Does::Phone { .. } => self.show_notifications(),
        }
    }

    pub fn banner_do(self: &Here, id: &str, what: BannerDo, reply: Reply<bool>) {
        let kept = |engine: &Engine| lock(&engine.notices).banners.get(id).cloned();
        match what {
            BannerDo::Open => {
                self.used(UsageFeature::BannerOpen, UsageSource::Banner);
                let does = lock(&self.notices).banners.take(id);
                self.click(does.unwrap_or(Does::Nothing));
                reply.send(true);
            }
            BannerDo::Close => {
                lock(&self.notices).banners.take(id);
                reply.send(true);
            }
            BannerDo::Action(action) => {
                self.used(UsageFeature::BannerAction, UsageSource::Banner);
                let Some(Does::Phone { phone, notif }) = kept(self) else { return reply.send(false) };
                let engine = self.clone();
                self.spawn(async move { reply.send(engine.notif_action(&phone, &notif.key, &action).await) });
            }
            BannerDo::Reply(text) => {
                self.used(UsageFeature::BannerReply, UsageSource::Banner);
                let Some(Does::Phone { phone, notif }) = kept(self) else { return reply.send(false) };
                let engine = self.clone();
                self.spawn(async move { reply.send(engine.reply_from_notice(&phone, &notif.key, text).await) });
            }
        }
    }

    pub fn notification_did(self: &Here, id: &str, did: NotificationDid) {
        let Some(does) = lock(&self.notices).system.get(id).cloned() else { return };
        match (did, does) {
            (NotificationDid::Clicked, Does::Phone { .. }) => self.show_main(Some(View::Notifications), None),
            (NotificationDid::Clicked, does) => self.click(does),
            (NotificationDid::Replied(text), Does::Phone { phone, notif }) => {
                let engine = self.clone();
                self.spawn(async move {
                    engine.reply_from_notice(&phone, &notif.key, text).await;
                });
            }
            (NotificationDid::Action(at), Does::Phone { phone, notif }) => {
                let Some(action) = notif.actions.get(at).map(|action| action.id.clone()) else { return };
                let engine = self.clone();
                self.spawn(async move {
                    engine.notif_action(&phone, &notif.key, &action).await;
                });
            }
            _ => {}
        }
    }

    async fn notif_action(&self, phone: &Paired, key: &str, action: &str) -> bool {
        let Some(peer) = phone.peer() else { return false };
        self.ask_phone(&peer, "notif.action", serde_json::json!({ "key": key, "actionId": action })).await.is_ok()
    }

    async fn reply_from_notice(self: &Here, phone: &Arc<Paired>, key: &str, text: String) -> bool {
        let sent = self.reply_or_hold(phone, key, text).await;
        if !sent {
            self.notice(Notice::new("Reply not sent", "The phone could not send it."));
        }
        sent
    }

    /// The newest banner on screen that takes a reply opens its field, with the keyboard. False when there is none.
    pub fn reply_in_banner(&self) -> bool {
        if !self.window(WindowKind::Banner).visible {
            return false;
        }
        let Some(id) = lock(&self.notices).banners.latest_replyable().map(str::to_owned) else { return false };
        self.push(WindowKind::Banner, PushEvent::BannerReply(id));
        true
    }

    /// The right-click menu of a banner that came from a phone app.
    pub fn banner_menu(&self, id: &str) {
        let app = lock(&self.notices).banners.app_of(id).cloned();
        if let Some(app) = app.filter(|_| self.window(WindowKind::Banner).visible) {
            self.shell.popup(Popup::Banner { items: banner_menu(app) });
        }
    }

    pub fn banner_focus(&self, on: bool) {
        if self.window(WindowKind::Banner).open {
            self.shell.banner_keyboard(on);
        }
    }

    /// Clicks outside the cards go through to the apps below. Linux gets no pointer moves while they do, so the
    /// window there always takes them.
    pub fn banner_mouse(&self, on: bool) {
        if self.about.os != OsName::Linux && self.window(WindowKind::Banner).open {
            self.shell.banner_mouse(on);
        }
    }

    /// Stops the banners from one phone app here, or starts them again.
    pub fn mute_app(&self, pkg: &str, name: &str, on: bool) {
        self.edit_settings(|settings| set_muted(&mut settings.banner_muted, pkg, name, on));
        if on {
            let gone = lock(&self.notices).banners.remove_app(pkg);
            for id in gone {
                self.push(WindowKind::Banner, PushEvent::BannerGone(id));
            }
        }
        self.changed();
    }
}
