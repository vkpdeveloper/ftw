//! The paired phones and the one the windows show.

use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_core::peer::{Peer, RequestOptions};
use calm_core::wire::Wire;
use calm_link::{PairedPhone, PhoneLink};
use calm_logic::home::DeepSeen;
use calm_logic::pairing::focused_phone;
use calm_logic_host::notices::BatteryWatch;
use calm_types::bridge::{DeepDone, LivePhone, PhoneSummary, Refused};
use calm_types::protocol::Feature;
use calm_types::requests::Request;
use calm_types::{Millis, PushEvent, WindowKind};
use serde_json::Value;
use tokio::sync::Notify;

use crate::engine::{Engine, Here, lock, now};

#[derive(Default)]
pub(crate) struct Phones {
    /// In the order they were paired, the newest first.
    pub list: Vec<Arc<Paired>>,
    /// A number for each live session, for the crates that know a phone only through a trait.
    sessions: Vec<(Peer, u64)>,
    made: u64,
}

impl Phones {
    /// The number of this session, the same each time it is asked.
    pub fn number(&mut self, peer: &Peer) -> u64 {
        if let Some((_, number)) = self.sessions.iter().find(|(known, _)| known == peer) {
            return *number;
        }
        self.made += 1;
        self.sessions.push((peer.clone(), self.made));
        self.made
    }

    pub fn session(&self, number: u64) -> Option<Peer> {
        self.sessions.iter().find(|(_, known)| *known == number).map(|(peer, _)| peer.clone())
    }

    pub fn over(&mut self, peer: &Peer) {
        self.sessions.retain(|(known, _)| known != peer);
    }
}

/// One paired phone, connected or away.
pub(crate) struct Paired {
    pub id: String,
    pub link: PhoneLink,
    pub watch: Mutex<Watch>,
    /// This pairing ended here: nobody follows its link any more.
    pub over: Notify,
}

/// What this computer noticed of a phone since it connected.
#[derive(Default)]
pub(crate) struct Watch {
    pub session: Option<Connected>,
    pub battery: BatteryWatch,
    pub deep_seen: Option<DeepSeen>,
    pub deep_done: Option<DeepDone>,
    /// Lists of the bar about to be asked for again, so a burst of changes asks once.
    pub refreshing: Vec<&'static str>,
    /// Contacts are being read; `true` when another change came meanwhile.
    pub contacts: Option<bool>,
    /// The connection a window last asked for each of `window_lists` on, which may be before its hello.
    pub asked: HashMap<&'static str, Peer>,
}

/// One connection, from its first hello.
pub(crate) struct Connected {
    pub peer: Peer,
    pub since: Millis,
    /// Whether its last hello listed headset, so a hello that newly lists it is told apart.
    pub headset: bool,
    /// It ended a long away, which began then.
    pub back_from: Option<Millis>,
    /// Its deep mode was read, so a session that turns on now just began.
    pub deep_watched: bool,
}

impl Paired {
    pub fn peer(&self) -> Option<Peer> {
        self.link.peer()
    }

    pub fn is_on(&self, peer: &Peer) -> bool {
        self.peer().is_some_and(|now| now == *peer)
    }

    pub fn name(&self) -> String {
        self.link.phone().name
    }

    pub fn live(&self) -> LivePhone {
        self.link.live()
    }

    pub fn has(&self, feature: Feature) -> bool {
        self.live().features.contains(&feature)
    }

    /// Closes the session and follows it no more.
    pub fn stop(&self) {
        self.link.stop();
        self.over.notify_one();
    }

    pub fn summary(&self) -> PhoneSummary {
        let phone = self.link.phone();
        let connected = self.peer().is_some();
        PhoneSummary {
            path: if connected { self.live().path } else { phone.last_path },
            next_try: if connected { None } else { self.link.next_try() },
            id: phone.id,
            name: phone.name,
            last_seen: phone.last_seen,
            connected,
            unshared: phone.unshared,
        }
    }
}

/// How long the phone gets for a request: those that work for a while, or ask the person there, get longer.
pub(crate) fn time_for(t: &str) -> Duration {
    Duration::from_secs(match t {
        "assistant.ask" | "chats.send" | "mms.send" | "files.delete" | "files.trashEmpty" | "files.usage" => 120,
        "files.move" | "files.restore" => 600,
        "screen.start" => 90,
        "files.list" => 60,
        _ => 20,
    })
}

impl Engine {
    pub fn paired(&self) -> Vec<Arc<Paired>> {
        lock(&self.phones).list.clone()
    }

    pub fn phone(&self, id: &str) -> Option<Arc<Paired>> {
        lock(&self.phones).list.iter().find(|phone| phone.id == id).cloned()
    }

    /// The phone the windows show and the actions use: the one picked under Phone, else the connected one seen
    /// last, else the last seen.
    pub fn focused(&self) -> Option<Arc<Paired>> {
        let phones = self.paired();
        let summaries: Vec<_> = phones.iter().map(|phone| phone.summary()).collect();
        let settings = self.settings();
        let id = &focused_phone(&summaries, settings.phone_choice.as_deref())?.id;
        phones.iter().find(|phone| phone.id == *id).cloned()
    }

    /// The focused phone with its session, when it is connected.
    pub fn focused_peer(&self) -> Option<(Arc<Paired>, Peer)> {
        let phone = self.focused()?;
        let peer = phone.peer()?;
        Some((phone, peer))
    }

    /// Picks the phone everything acts on, from the header's or the tray's Phone menu; kept across restarts.
    pub fn choose_phone(&self, id: &str) {
        if self.phone(id).is_none() || self.settings().phone_choice.as_deref() == Some(id) {
            return;
        }
        self.edit_settings(|settings| settings.phone_choice = Some(id.into()));
        self.changed();
        // Settings shows the picked phone's own switch for the sound.
        self.push(WindowKind::Main, PushEvent::PhoneHeadset);
    }

    // ---- asking a phone

    /// Any request by name, with the time that request gets.
    pub fn ask_phone(&self, peer: &Peer, t: &str, params: Value) -> impl Future<Output = Result<Wire, Refused>> + Send + use<> {
        peer.request(t, params, RequestOptions::timeout(time_for(t)))
    }

    pub fn ask<R: Request>(&self, peer: &Peer, request: R) -> impl Future<Output = Result<R::Answer, Refused>> + Send + use<R> {
        peer.ask_with(request, RequestOptions::timeout(time_for(R::T)))
    }

    // ---- keeping them

    pub fn save_phones(&self) {
        let phones: Vec<PairedPhone> = self.paired().iter().map(|phone| phone.link.phone()).collect();
        if let Err(error) = self.store.save_phones(&phones) {
            eprintln!("phones: {error}");
        }
    }

    /// Forgets a phone here, and tells it when it is there.
    pub fn remove_phone(self: &Here, id: &str) {
        let phone = {
            let mut phones = lock(&self.phones);
            let at = phones.list.iter().position(|phone| phone.id == id);
            at.map(|at| phones.list.remove(at))
        };
        if let Some(phone) = phone {
            if let Some(peer) = phone.peer() {
                peer.send("unpair", ());
            }
            // A moment for the word to go out.
            self.after(Duration::from_millis(150), move |_| phone.stop());
        }
        let parts = self.parts();
        parts.nearby.poke();
        lock(&self.sync).remove(id);
        // An unpaired phone's lists leave the disk now, not with the next change.
        parts.sync_file.later();
        self.spawn(parts.sync_file.save());
        let (disk, gone) = (parts.disk.clone(), id.to_owned());
        self.spawn(async move { disk.drop_phone(&gone).await });
        self.edit_bar(|bar| bar.forget(id, now()));
        self.forget_notif_images(id);
        lock(&self.outbox).forget(id);
        let calls = {
            let mut calls = lock(&self.calls);
            calls.remove(id);
            calls.clone()
        };
        self.write("calls.json", &calls);
        lock(&self.usage).phone_forgotten(id);
        self.save_phones();
        if self.settings().phone_choice.as_deref() == Some(id) {
            self.edit_settings(|settings| settings.phone_choice = Some(String::new()));
        }
        self.changed();
    }
}
