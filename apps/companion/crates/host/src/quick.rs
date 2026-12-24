//! Quick actions: what the tray, the app menu, the global shortcuts and the bar do in one step.

use std::sync::Arc;
use std::sync::atomic::Ordering;

use calm_core::peer::Peer;
use calm_logic::time::local;
use calm_logic_bar::bar::find_row;
use calm_logic_bar::keys::{KeyPress, key_press};
use calm_logic_bar::run::run_bar_action;
use calm_logic_host::appmenu::{AppCommand, CALMOS_SITE};
use calm_logic_host::banners::latest_to_reply;
use calm_logic_host::hotkeys::ShortcutOwner;
use calm_logic_host::notices::{Notice, deep_already_notice, deep_started_notice, pause_notice};
use calm_logic_host::sendto::is_web_link;
use calm_logic_host::traymenu::{CODE_FRESH_MS, DEEP_LENGTHS, PauseLength, TrayCommand, pause_end};
use calm_logic_host::updates::UpdateDo;
use calm_logic_host::usage::UsageSource;
use calm_types::action::SentAs;
use calm_types::bridge::{MirrorHomeDo, Refused, ShortcutId, UsageFeature, View};
use calm_types::protocol::{Feature, Notif, Ringer, ShotMode};
use calm_types::{Millis, PushEvent, WindowKind};
use serde_json::json;

use crate::adapters::DeviceLink;
use crate::barhost::BarRunner;
use crate::engine::{Engine, Here, lock, now};

/// The phone's own line, or the plain one when it gave none.
fn why(refused: Refused) -> String {
    if refused.msg.is_empty() { "The phone did not respond.".into() } else { refused.msg }
}

impl Engine {
    pub fn phone_away(self: &Here) {
        self.say("Your phone is not connected", "Try again once it is back.");
    }

    /// A link opens on the phone; anything else goes to its clipboard.
    pub fn send_text_to(&self, peer: Option<&Peer>, text: &str) -> SentAs {
        let link = text.trim();
        if is_web_link(link) {
            if let Some(peer) = peer {
                peer.send("link.open", json!({ "url": link }));
            }
            return SentAs::Link;
        }
        if let Some(peer) = peer {
            peer.send("clip.set", json!({ "text": text }));
        }
        SentAs::Clip
    }

    pub async fn send_clipboard(self: &Here, source: UsageSource) {
        let Some((phone, peer)) = self.focused_peer() else { return self.phone_away() };
        let text = self.shell.clip_text().await;
        if text.trim().is_empty() {
            return self.say("Nothing to send", "The clipboard has no text.");
        }
        self.used(UsageFeature::SendText, source);
        match self.send_text_to(Some(&peer), &text) {
            SentAs::Link => self.say(&format!("Opened on {}", phone.name()), &text.trim().chars().take(120).collect::<String>()),
            SentAs::Clip => self.say(&format!("Copied to {}", phone.name()), "Paste it on your phone."),
        }
    }

    pub async fn find_phone(self: &Here, source: UsageSource) {
        let Some((_, peer)) = self.focused_peer() else { return self.phone_away() };
        self.used(UsageFeature::FindPhone, source);
        if self.ask_phone(&peer, "find.ring", json!({ "on": true })).await.is_ok() {
            self.edit_bar(|bar| bar.set_ringing(true, now()));
        } else {
            self.say("Your phone did not ring", "The phone did not respond.");
        }
    }

    pub fn copy_last_code(self: &Here, source: UsageSource) {
        let otp = self.focused().and_then(|phone| phone.live().otp);
        let Some(otp) = otp.filter(|otp| now() - otp.time < CODE_FRESH_MS) else {
            return self.say("No recent code", "Codes from the last 10 minutes can be copied.");
        };
        self.used(UsageFeature::OtpCopy, source);
        self.write_clipboard(&otp.code);
        self.say(&format!("{} copied", otp.code), &format!("Code from {}", otp.app_name));
        self.clear_code_later(&otp.code);
    }

    // ---- quiet

    /// The phone's Do not disturb while it is here, this computer's own otherwise.
    pub fn dnd_on(&self) -> bool {
        let phone = self.focused().filter(|phone| phone.peer().is_some() && phone.has(Feature::Device));
        let device = phone.and_then(|phone| phone.live().device);
        device.map_or_else(|| self.dnd_here.load(Ordering::Relaxed), |device| device.dnd)
    }

    pub async fn toggle_dnd(self: &Here) {
        let on = !self.dnd_on();
        self.dnd_here.store(on, Ordering::Relaxed);
        self.changed();
        let Some((phone, peer)) = self.focused_peer().filter(|(phone, _)| phone.has(Feature::Device)) else {
            let title = if on { "Do not disturb is on here" } else { "Do not disturb is off here" };
            return self.say(title, "Your phone is not connected, so only this computer changed.");
        };
        self.dnd_asked_at.store(now(), Ordering::Relaxed);
        let Err(refused) = self.ask_phone(&peer, "dnd.set", json!({ "on": on })).await else { return };
        self.dnd_here.store(!on, Ordering::Relaxed);
        self.refresh_tray();
        if refused.code == "denied" {
            if phone.has(Feature::Launcher) {
                let asked = self.ask_phone(&peer, "launcher.open", json!({ "screen": "dnd_access" }));
                self.spawn(async move { drop(asked.await) });
            }
            self.say("Allow Do not disturb on your phone", "CalmOS needs Do not disturb access there. Then try again.");
        } else {
            self.say("Do not disturb did not change", &why(refused));
        }
    }

    pub async fn set_ringer(self: &Here, mode: Ringer) {
        let Some((_, peer)) = self.focused_peer() else { return self.phone_away() };
        if let Err(refused) = self.ask_phone(&peer, "ringer.set", json!({ "mode": mode })).await {
            self.refresh_tray();
            self.say("Ringer did not change", &why(refused));
        }
    }

    pub fn set_pause(&self, until: Millis) {
        *lock(&self.paused_until) = until;
        self.write("pause.json", &json!({ "until": until }));
        self.changed();
    }

    fn toggle_pause(self: &Here) {
        if *lock(&self.paused_until) > now() {
            self.set_pause(0);
            return self.say("Notifications back on", "Banners from your phone show here again.");
        }
        self.used(UsageFeature::BannersPause, UsageSource::Shortcut);
        let until = pause_end(PauseLength::Hour, now(), &local());
        self.set_pause(until);
        self.notice(pause_notice(Some(until), now(), &local()));
    }

    // ---- deep mode

    pub async fn start_deep(self: &Here, minutes: u32, source: UsageSource) {
        let Some((phone, peer)) = self.focused_peer() else { return self.phone_away() };
        let from_shortcut = source == UsageSource::Shortcut;
        if let Some(deep) = phone.live().deep.filter(|deep| deep.active) {
            if from_shortcut {
                self.notice(deep_already_notice(deep.ends_at, &phone.name(), now(), &local()));
            }
            return;
        }
        self.used(UsageFeature::DeepStart, source);
        match self.ask_phone(&peer, "deep.start", json!({ "minutes": minutes })).await {
            Ok(_) if from_shortcut => self.notice(deep_started_notice(minutes, now(), &local())),
            Ok(_) => {}
            Err(refused) => self.say("Deep mode did not start", &why(refused)),
        }
    }

    pub async fn end_deep(self: &Here) {
        let Some((_, peer)) = self.focused_peer() else { return self.phone_away() };
        if let Err(refused) = self.ask_phone(&peer, "deep.end", json!({})).await {
            self.say("Deep mode did not end", &why(refused));
        }
    }

    // ---- the camera and the screen

    /// A photo from the phone camera, on this computer's clipboard and in the save folder.
    pub async fn take_photo(self: &Here, source: UsageSource) {
        if let Err(refused) = self.parts().camera.shot(ShotMode::Photo, source).await {
            self.say("No photo", &refused.msg);
        }
    }

    fn record_from_shortcut(self: &Here) {
        let live = lock(&self.mirror).summary.live;
        if self.window(WindowKind::Mirror).open && live {
            self.mirror_do(MirrorHomeDo::Record);
        } else {
            self.say("Nothing to record", "Show the phone screen first, then record it.");
        }
    }

    // ---- notifications

    pub fn focus_notification(self: &Here, key: &str, reply: bool) {
        self.shell.come_forward();
        self.show_main(Some(View::Notifications), Some(PushEvent::NotifFocus { key: key.into(), reply }));
    }

    /// The banner on screen, else the newest notification that takes a reply, else the newest one.
    fn reply_to_latest(self: &Here) {
        if self.reply_in_banner() {
            return self.shell.come_forward();
        }
        let notifs = self.focused().map(|phone| phone.live().notifications).unwrap_or_default();
        let latest: Option<&Notif> = latest_to_reply(notifs.iter().map(Arc::as_ref));
        match latest {
            Some(notif) => self.focus_notification(&notif.key, true),
            None => self.show_notifications(),
        }
    }

    // ---- who asks

    pub async fn shortcut_pressed(self: Here, accelerator: String) {
        let source = UsageSource::Shortcut;
        match self.parts().shortcuts.pressed(&accelerator).await {
            None => {}
            Some(ShortcutOwner::Bar(id)) => self.run_bar_key(&id).await,
            Some(ShortcutOwner::Action(id)) => match id {
                ShortcutId::Ask => self.bar_from_shortcut(),
                ShortcutId::ShowScreen => self.toggle_mirror(),
                ShortcutId::FindPhone => self.find_phone(source).await,
                ShortcutId::SendClipboard => self.send_clipboard(source).await,
                ShortcutId::Dnd => self.toggle_dnd().await,
                ShortcutId::CopyCode => self.copy_last_code(source),
                ShortcutId::Open => {
                    self.shell.come_forward();
                    self.show_main(None, None);
                }
                ShortcutId::Photo => self.take_photo(source).await,
                ShortcutId::Pause => self.toggle_pause(),
                ShortcutId::Deep => self.start_deep(DEEP_LENGTHS[0], source).await,
                ShortcutId::Reply => self.reply_to_latest(),
                ShortcutId::Record => self.record_from_shortcut(),
            },
        }
    }

    /// A row's own key: what the row does now, without the bar when it needs none.
    async fn run_bar_key(self: &Here, id: &str) {
        let key = lock(&self.bar).mirror.keys().iter().find(|key| key.id == id).cloned();
        let Some(key) = key else { return };
        let here = calm_logic_bar::Here::system(&self.about.locale);
        let row = find_row(&self.bar_data(), id, &here, now());
        let title = row.as_ref().map_or_else(|| key.title.clone(), |row| row.title.clone());
        match key_press(&key, row.as_ref()) {
            KeyPress::Open(text) => {
                if !self.window(WindowKind::Bar).visible {
                    self.toggle_bar();
                }
                self.push(WindowKind::Bar, PushEvent::BarFill(text));
            }
            KeyPress::Run(action) => {
                let done = run_bar_action(action, &BarRunner { engine: self.clone(), from: WindowKind::Bar }).await;
                if !done.ok {
                    self.notice(Notice::new(title, done.msg.unwrap_or_else(|| "That did not work".into())));
                } else if let Some(msg) = done.msg {
                    self.notice(Notice::new(title, msg));
                }
            }
        }
    }

    pub async fn tray_picked(self: Here, command: TrayCommand) {
        let source = UsageSource::Tray;
        let link = || self.focused().map(|phone| DeviceLink::of(&self, &phone));
        match command {
            TrayCommand::Open => self.show_main(None, None),
            TrayCommand::Pair => self.show_main(Some(View::Home), None),
            TrayCommand::Settings => self.show_main(Some(View::Settings), None),
            TrayCommand::Update(what) => self.update_picked(what).await,
            TrayCommand::Quit => self.quit_now.notify_one(),
            TrayCommand::Ask => {
                self.used(UsageFeature::AskBar, source);
                self.toggle_bar();
            }
            TrayCommand::CopyCode => self.copy_last_code(source),
            TrayCommand::Screen => self.toggle_mirror(),
            TrayCommand::ScreenStop => self.mirror_do(MirrorHomeDo::Stop),
            TrayCommand::Record => self.mirror_do(MirrorHomeDo::Record),
            TrayCommand::Ringer(mode) => {
                let now = self.focused().and_then(|phone| phone.live().device).map(|device| device.ringer);
                if now != Some(mode) {
                    self.set_ringer(mode).await;
                }
            }
            TrayCommand::Dnd => self.toggle_dnd().await,
            TrayCommand::DeepStart(minutes) => self.start_deep(minutes, source).await,
            TrayCommand::DeepEnd => self.end_deep().await,
            TrayCommand::Pause(length) => {
                self.used(UsageFeature::BannersPause, source);
                self.set_pause(pause_end(length, now(), &local()));
            }
            TrayCommand::Resume => self.set_pause(0),
            TrayCommand::SendClipboard => self.send_clipboard(source).await,
            TrayCommand::Photo => self.take_photo(source).await,
            TrayCommand::FindPhone => self.find_phone(source).await,
            TrayCommand::Mic => {
                let mic = &self.parts().mic;
                let done = mic.ask(link().as_ref(), !mic.active()).await;
                if let Some(error) = done.error {
                    self.say("Phone mic", &error);
                } else if done.pending == Some(true) {
                    self.say("Phone mic", "Tap the notification on your phone to turn the mic on");
                }
            }
            TrayCommand::Headset => {
                let headset = &self.parts().headset;
                if let Some(error) = headset.toggle(link().as_ref(), !headset.active()).await.error {
                    self.say("Phone headset", &error);
                }
            }
            TrayCommand::Notification(key) => self.focus_notification(&key, false),
            TrayCommand::ChoosePhone(id) => self.choose_phone(&id),
        }
    }

    pub async fn app_menu_picked(self: Here, command: AppCommand) {
        let source = UsageSource::Menu;
        match command {
            // The app does these itself.
            AppCommand::Role(_) => {}
            AppCommand::Open(view) => self.show_main(Some(view), None),
            AppCommand::Update(what) => self.update_picked(what).await,
            AppCommand::Screen => self.toggle_mirror(),
            AppCommand::FindPhone => self.find_phone(source).await,
            AppCommand::SendClipboard => self.send_clipboard(source).await,
            AppCommand::Photo => self.take_photo(source).await,
            AppCommand::DeepStart(minutes) => self.start_deep(minutes, source).await,
            AppCommand::DeepEnd => self.end_deep().await,
            AppCommand::Website => self.shell.open_url(CALMOS_SITE),
            AppCommand::WhatsNew => self.whats_new(),
            AppCommand::CopyDiagnostics => self.copy_diagnostics(),
        }
    }

    pub async fn update_picked(self: &Here, what: UpdateDo) {
        let updates = &self.parts().updates;
        match (what, updates.off()) {
            (UpdateDo::Restart, _) => updates.restart(),
            (UpdateDo::Check, None) => updates.check_now().await,
            (UpdateDo::Check, Some(off)) => self.say("Check for updates", off),
        }
    }
}
