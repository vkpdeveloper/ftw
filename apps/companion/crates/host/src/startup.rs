//! Starting, what the system tells meanwhile, and quitting.

use std::sync::Arc;
use std::sync::atomic::Ordering;
use std::time::Duration;

use calm_core::relay::account::AccountEvent;
use calm_devices::analytics::{self, PostHog, UsageOut};
use calm_files::items::clear_left;
use calm_files::sendto::{launched_to_send, set_send_menus};
use calm_link::discovery::Refresh;
use calm_link::netwatch::{NetEvent, NetWatch};
use calm_link::qr_pairing::QrEvent;
use calm_link::relay_auth::RelayAuthEvent;
use calm_link::{PairedPhone, PhoneLink, Store, interfaces};
use calm_logic::time::local;
use calm_logic_host::usage::{ErrorKind, POSTHOG_KEY, Usage, UsageBase, UsageEvent, UsageFile};
use calm_system::machine::{is_mine, is_running};
use calm_system::{Power, Profile, deep, oldsecrets};
use calm_types::HostEvent;
use calm_types::bridge::{OsName, PairStage};
use tokio::sync::mpsc::UnboundedReceiver;

use crate::adapters::{Hooks, News};
use crate::engine::{About, Engine, Here, lock, now};
use crate::links::follow;
use crate::phones::{Paired, Watch};
use crate::shell::ShellEvent;

const USAGE_FILE: &str = "usage.json";
const USAGE_TICK: Duration = Duration::from_secs(60 * 60);
/// How long a quit waits for the agents' sessions to end on the phone.
const AGENTS_STOP: Duration = Duration::from_secs(1);

/// The usage counts, sent nowhere from a development run.
pub(crate) fn usage(about: &About, store: &Store, share: bool) -> Usage<UsageOut> {
    let host = analytics::host(about.packaged, std::env::var("CALMOS_POSTHOG_HOST").ok());
    let text = std::fs::read_to_string(store.path(USAGE_FILE)).ok();
    let kept = store.clone();
    let sink = UsageOut {
        posthog: host.map(|host| PostHog::new(POSTHOG_KEY, &host)),
        save: Box::new(move |file| {
            if let Err(error) = kept.write(USAGE_FILE, file) {
                eprintln!("{USAGE_FILE}: {error}");
            }
        }),
    };
    let base = UsageBase { app_version: about.version.clone(), os: about.os.as_str().into(), arch: crate::updates::arch().into() };
    let on = share && sink.posthog.is_some();
    Usage::new(sink, UsageFile::read(text.as_deref()), base, on)
}

impl Engine {
    /// Every part begins, in an order where each finds what it needs. The first window waits for this, so what
    /// takes a moment here and shows nowhere is in [`Self::start_rest`].
    pub fn start_up(self: &Here) {
        let parts = self.parts();
        self.clone().spawn(self.clone().broadcast());
        if let Some(news) = lock(&parts.news).take() {
            self.hear(news);
        }
        if let Some(account) = parts.relay_account() {
            account.start();
        }
        parts.nearby.start();
        if self.about.network {
            let engine = self.clone();
            self.spawn(async move {
                engine.parts().mic.cleanup().await;
                engine.parts().headset.cleanup().await;
            });
            tokio::task::spawn_blocking(|| clear_left(&std::env::temp_dir(), is_mine, is_running));
        }
        parts.unlock.start();
        if self.key.is_none() {
            self.track(UsageEvent::Error { kind: ErrorKind::NoKeyring, code: None, request: None });
        }
        {
            let mut notes = lock(&self.notes);
            notes.activity = calm_system::activity::note(self.about.os).map(Into::into);
            notes.shortcut = calm_system::system::shortcut_note().map(Into::into);
        }
        let engine = self.clone();
        self.spawn(async move {
            let note = calm_system::system::tray_note(&*engine.machine).await;
            lock(&engine.notes).tray = note.map(Into::into);
            engine.changed();
            engine.parts().shortcuts.apply_all(&engine.settings(), &engine.bar_shortcuts()).await;
            engine.changed();
        });

        let phones = self.store.load_phones();
        let ids: Vec<String> = phones.iter().map(|phone| phone.id.clone()).collect();
        for phone in phones {
            if let Some(phone) = self.add_link(phone, false) {
                phone.link.start();
            }
        }
        // The bar searches the phone's apps and chats as kept from the last run, before the phone is back.
        let engine = self.clone();
        self.spawn(async move {
            let answers = engine.parts().disk.all_answers(&ids).await;
            engine.edit_bar(|bar| {
                for kept in answers {
                    // Most of what is kept, and nothing the bar searches.
                    if matches!(kept.t.as_str(), "files.roots" | "files.list" | "sms.messages" | "chats.get") {
                        continue;
                    }
                    let Ok(data) = serde_json::from_str(kept.data.get()) else { continue };
                    bar.answer(&kept.phone_id, &kept.t, &kept.params, &data, kept.at, now());
                }
            });
        });

        parts.activity.start();
        if self.about.network {
            let engine = self.clone();
            self.spawn(async move {
                if let Err(error) = engine.parts().deep.listen(deep::PORT).await {
                    eprintln!("browser extension: {error}");
                }
            });
            self.apply_agent_server();
            self.spawn(self.clone().watch_rates());
        }
        parts.send_to.queue_args(&self.about.args, &self.about.folder);
        let engine = self.clone();
        self.spawn(async move { set_send_menus(engine.settings().send_to_menus, &engine.about.program, engine.about.packaged).await });
        self.spawn(self.clone().watch_clipboard());
        if self.liquid() {
            self.watch_glass();
        }
        self.look_at_save_folder();
        self.keep_bar();
        self.keep(|timers| &timers.mirror, Engine::mirror_tick);
        self.keep(|timers| &timers.place, Engine::mirror_settled);
        self.keep(|timers| &timers.tray, |engine| engine.tray_due());

        // The first state goes out before the first window, which is drawn from it.
        self.send_state();
        let engine = self.clone();
        self.spawn(async move { engine.parts().updates.run().await });
        self.spawn(self.clone().welcome_update());
    }

    /// What reads or writes files or asks the system, and no window shows. It follows the first window, and a start
    /// without one too.
    pub fn start_rest(self: &Here) {
        if self.about.network {
            // Still before the first dial, so no change of network goes unseen: what was spawned runs once the
            // engine waits for a message.
            self.watch_network();
        }
        self.clean_old_secrets();
        lock(&self.usage).tick(now(), &local());
        self.every(USAGE_TICK, |engine| lock(&engine.usage).tick(now(), &local()));
    }

    /// The main window, unless CalmOS was started hidden or only to send something.
    pub fn first_window(self: &Here) {
        if self.about.args.iter().any(|arg| arg == "--hidden") || self.parts().updates.back_quietly() {
            if self.about.os == OsName::Darwin {
                self.shell.dock(false);
            }
        } else if !launched_to_send(&self.about.args) {
            self.show_main(None, None);
        }
        self.changed();
    }

    /// Runs `what` again and again, first after one `wait`.
    fn every(self: &Here, wait: Duration, what: impl Fn(&Here) + Send + 'static) {
        let engine = self.clone();
        self.spawn(async move {
            loop {
                tokio::time::sleep(wait).await;
                what(&engine);
            }
        });
    }

    /// Only the installed app with its own profile clears the old sockets, which sit outside the profile.
    fn clean_old_secrets(&self) {
        let own_profile = std::env::var_os("CALMOS_USER_DATA").is_none_or(|folder| folder.is_empty());
        #[cfg(unix)]
        let user = std::os::unix::fs::MetadataExt::uid;
        #[cfg(not(unix))]
        let user = |_: &std::fs::Metadata| 0;
        let uid = std::fs::metadata(&self.about.home).map(|home| user(&home)).ok();
        let installed = uid.filter(|_| self.about.packaged && own_profile).map(|uid| (self.about.home.as_path(), uid));
        let folder = self.store.path("");
        oldsecrets::clean(self.about.os, &Profile::new(&folder), installed);
    }

    pub fn watch_glass(self: &Here) {
        let glass = self.parts().glass.clone();
        self.spawn(async move { glass.look().await });
    }

    // ---- what the parts tell

    fn pump<T: Send + 'static>(self: &Here, events: Option<UnboundedReceiver<T>>, on: impl Fn(&Here, T) + Send + 'static) {
        let Some(mut events) = events else { return };
        let engine = self.clone();
        self.spawn(async move {
            while let Some(event) = events.recv().await {
                on(&engine, event);
            }
        });
    }

    fn hear(self: &Here, News { discovery, auth, account, qr }: News) {
        self.pump(discovery, |engine, _| {
            engine.changed();
            // A phone that turned up: dial it now if it is away, or move it to this Wi-Fi if its session runs
            // over Tailscale.
            for phone in engine.paired() {
                phone.link.discovered();
                phone.link.reroute(false);
            }
        });
        self.pump(auth, |engine, event| match event {
            RelayAuthEvent::Changed { account } => {
                if account {
                    if let Some(account) = engine.parts().relay_account() {
                        account.kick();
                    }
                    for phone in engine.paired() {
                        phone.link.relay_changed();
                    }
                }
                engine.changed();
            }
            RelayAuthEvent::Open(url) => engine.shell.open_url(&url),
        });
        self.pump(account, |engine, event| match event {
            AccountEvent::Devices(_) => {
                for phone in engine.paired() {
                    phone.link.account_changed();
                }
                engine.changed();
            }
            AccountEvent::Pair(from) => engine.phone_asks_to_pair(&from),
            AccountEvent::Refused => {
                if let Some(auth) = &engine.parts().relay_auth {
                    auth.refused();
                }
            }
        });
        self.pump(qr, |engine, event| match event {
            QrEvent::Ask(ask) => {
                let ask = calm_link::pairing::PairAsk { here: true, ..ask };
                if let PairStage::Confirm { name, code, until } = ask.stage() {
                    engine.qr_asked(code, name, until);
                }
            }
            QrEvent::Paired(paired) => engine.finish_pairing(*paired),
            QrEvent::Failed(message) => engine.qr_failed(message),
        });
    }

    fn watch_network(self: &Here) {
        let (net, events) = NetWatch::start(interfaces::signature);
        let _ = self.parts().net.set(net);
        self.pump(Some(events), |engine, event| match event {
            NetEvent::Stir => {
                for phone in engine.paired() {
                    phone.link.probe();
                }
            }
            NetEvent::Changed => engine.network_changed(),
        });
    }

    fn network_changed(self: &Here) {
        if let Some(account) = self.parts().relay_account() {
            account.kick();
        }
        for phone in self.paired() {
            phone.link.kick();
            phone.link.reroute(true);
        }
        self.changed();
        let engine = self.clone();
        self.spawn(async move {
            engine.look_for_phones(Refresh::Network).await;
            for phone in engine.paired() {
                phone.link.reroute(true);
            }
        });
    }

    pub async fn look_for_phones(&self, why: Refresh) {
        if let Some(discovery) = &self.parts().discovery {
            discovery.refresh(why).await;
        }
    }

    // ---- links

    /// A link to a paired phone, in place of an earlier one to it. `None` without this computer's key.
    pub fn add_link(self: &Here, phone: PairedPhone, first: bool) -> Option<Arc<Paired>> {
        let parts = self.parts();
        let id = phone.id.clone();
        let hooks = Hooks { engine: self.clone(), id: id.clone() };
        let (link, events) = PhoneLink::new(phone, parts.computer.clone()?, parts.sightings.clone(), hooks);
        let paired = Arc::new(Paired { id, link, watch: Watch::default().into(), over: Default::default() });
        {
            let list = &mut lock(&self.phones).list;
            list.retain(|other| other.id != paired.id);
            let at = if first { 0 } else { list.len() };
            list.insert(at, paired.clone());
        }
        self.spawn(follow(self.clone(), paired.clone(), events));
        Some(paired)
    }

    // ---- what the app tells

    pub fn told(self: &Here, event: ShellEvent) {
        let engine = self.clone();
        match event {
            ShellEvent::Window(window, change) => self.window_changed(window, change),
            ShellEvent::TrayClicked => {
                if self.about.os != OsName::Darwin {
                    self.show_main(None, None);
                }
            }
            ShellEvent::Tray(command) => drop(tokio::task::spawn_local(engine.tray_picked(command))),
            ShellEvent::AppMenu(command) => drop(tokio::task::spawn_local(engine.app_menu_picked(command))),
            ShellEvent::MirrorMenu(command) => self.mirror_menu_picked(command),
            ShellEvent::BannerMenu(app) => self.mute_app(&app.pkg, &app.name, true),
            ShellEvent::Shortcut(accelerator) => drop(tokio::task::spawn_local(engine.shortcut_pressed(accelerator))),
            ShellEvent::Notification { id, did } => self.notification_did(&id, did),
            ShellEvent::Power(power) => self.power(power),
            ShellEvent::Started { args, folder } => {
                if !self.parts().send_to.queue_args(&args, &folder) {
                    self.show_main(None, None);
                }
            }
            ShellEvent::Files(paths) => {
                let paths = paths.into_iter().map(Into::into).collect();
                self.parts().send_to.queue_paths(paths, &self.about.folder);
            }
            ShellEvent::ReducedTransparency(on) => self.parts().glass.reduced_transparency(on),
            // Ends the loop these come from.
            ShellEvent::Quit => self.quit_now.notify_one(),
        }
    }

    fn power(self: &Here, power: Power) {
        let parts = self.parts();
        match power {
            Power::DidWake => {
                *lock(&self.woke_at) = now();
                if let Some(net) = parts.net.get() {
                    net.burst();
                }
                if let Some(account) = parts.relay_account() {
                    account.kick();
                }
                let engine = self.clone();
                self.spawn(async move { engine.look_for_phones(Refresh::Network).await });
                for phone in self.paired() {
                    phone.link.probe();
                    phone.link.kick();
                }
                parts.updates.woke();
                if self.liquid() {
                    self.watch_glass();
                }
            }
            Power::ScreenUnlocked => {
                if let Some(net) = parts.net.get() {
                    net.burst();
                }
                parts.updates.screen_locked(false);
            }
            Power::ScreenLocked => parts.updates.screen_locked(true),
            Power::SessionInactive | Power::SessionActive | Power::WillSleep => {}
        }
        parts.nearby.power(power);
        parts.unlock.power(power);
        parts.activity.power(power);
    }

    // ---- the end

    /// What is not on disk yet goes there.
    pub fn save(&self) {
        let parts = self.parts();
        parts.disk.flush();
        parts.sync_file.flush();
        parts.bar_file.flush();
        parts.seen_file.flush();
        parts.history.flush();
    }

    /// Everything stops and what is not on disk yet goes there, then the app may go.
    pub async fn quit(self: &Here) {
        self.quitting.store(true, Ordering::Relaxed);
        self.timers.broadcast.notify_one();
        // First of all: the system may not wait for the rest.
        self.save();
        let parts = self.parts();
        lock(&parts.recording).end(true, false);
        parts.headset.stop(true);
        parts.mic.stop(true);
        parts.unlock.stop();
        parts.nearby.stop();
        parts.activity.stop();
        parts.deep.stop();
        self.items.cache.clear();
        crate::mirrorwindow::clear_dragged_shots();
        // A phone that does not answer must not hold the quit up.
        let _ = tokio::join!(parts.headset.shutdown(), tokio::time::timeout(AGENTS_STOP, parts.agents.stop()));
        // What came in meanwhile.
        self.save();
        if let Some(account) = parts.relay_account() {
            account.stop();
        }
        for phone in self.paired() {
            phone.link.stop();
        }
        // The goodbyes go out.
        tokio::time::sleep(Duration::from_millis(50)).await;
        parts.updates.on_quit();
        self.send(HostEvent::Quit);
    }
}
