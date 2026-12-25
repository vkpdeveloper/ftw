//! The phone's mic as an input device here. The phone asks `mic.start` with a live stream of
//! 48 kHz mono 16-bit PCM; CalmOS feeds it into a device any app can pick: on a Mac the CalmOS
//! Phone Mic driver (native/calmos_mic, installed once by the person from Settings), on Linux a
//! PulseAudio or PipeWire pipe source loaded for the length of the call. Windows would need a
//! signed audio driver, so it says so instead.

mod device;
pub mod rules;
// The tools are shell scripts here.
#[cfg(all(test, unix))]
mod tests;

use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_types::bridge::{Check, OsName, Outcome, PhoneMicStatus, Toggled};
use calm_types::protocol::Feature;
use serde_json::{Value, json};

use crate::computer::{Computer, SoundHost};
use crate::lock;
use crate::phone::{Link, Phone, StreamTo, request_id, same_phone};
use device::Device;
use rules::*;

/// Acks often so the phone sees right away when audio piles up and drops it, not delays it.
const MIC_ACK_EVERY: usize = 4096;

struct Session {
    id: u64,
    link: Link,
    peer: Phone,
    stream: u32,
    hold: bool,
    device: Device,
}

struct Inner {
    computer: Computer,
    host: Arc<dyn SoundHost>,
    session: Mutex<Option<Session>>,
    ids: AtomicU64,
}

#[derive(Clone)]
pub struct PhoneMic(Arc<Inner>);

impl PhoneMic {
    pub fn new(computer: Computer, host: Arc<dyn SoundHost>) -> Self {
        Self(Arc::new(Inner { computer, host, session: Mutex::new(None), ids: AtomicU64::new(0) }))
    }

    pub fn active(&self) -> bool {
        lock(&self.0.session).is_some()
    }

    /// The phone's name while its mic is on here.
    pub fn phone_name(&self) -> Option<String> {
        lock(&self.0.session).as_ref().map(|s| s.link.name())
    }

    pub fn busy_with(&self, peer: &Phone) -> bool {
        lock(&self.0.session).as_ref().is_some_and(|s| same_phone(&s.peer, peer))
    }

    /// The phone's `mic.start`. Call while handling it, so its stream is taken before its chunks.
    pub fn start(&self, link: &Link, peer: &Phone, message: &Value) {
        let id = request_id(message);
        let refuse = |code: &str, why: &str| {
            if let Some(id) = id {
                peer.reply_error(id, code, why);
            }
        };
        let parsed = match parse_pcm_stream(message) {
            Ok(parsed) => parsed,
            Err(why) => return refuse("unsupported", &why),
        };
        if let Some(missing) = self.setup_missing() {
            refuse("unsupported", missing);
            return peer.cancel_incoming(parsed.stream);
        }
        self.stop(true);
        let session = self.0.ids.fetch_add(1, Ordering::Relaxed);
        let (device, ready) = Device::open(&self.0.computer);
        *lock(&self.0.session) = Some(Session {
            id: session,
            link: link.clone(),
            peer: peer.clone(),
            stream: parsed.stream,
            hold: parsed.hold,
            device: device.clone(),
        });
        let ended = self.clone();
        let to = StreamTo { data: Box::new(move |chunk| device.write(chunk)), end: Box::new(move |_| ended.stop_session(session, false)) };
        peer.accept_stream(parsed.stream, to, Some(MIC_ACK_EVERY));
        let (mic, link, peer) = (self.clone(), link.clone(), peer.clone());
        tokio::spawn(async move {
            match ready.await.unwrap_or_else(|_| Err("Stopped".to_owned())) {
                Ok(()) if mic.is_session(session) => {
                    if let Some(id) = id {
                        peer.reply(id, json!({ "device": MIC_DEVICE_NAME }));
                    }
                    let host = &mic.0.host;
                    host.notice(&format!("{} is your mic", link.name()), &format!("Pick “{MIC_DEVICE_NAME}” as the input in any app"));
                    host.changed();
                }
                Ok(()) => {}
                Err(why) => {
                    if let Some(id) = id {
                        peer.reply_error(id, "failed", &why);
                    }
                    mic.stop_session(session, false);
                }
            }
        });
        self.0.host.changed();
    }

    /// `mic.stop` and `mic.state` from the phone.
    pub fn on_message(&self, peer: &Phone, message: &Value) {
        let Some(event) = mic_event(message) else { return };
        if !self.busy_with(peer) {
            return;
        }
        match event {
            MicEvent::Stop => self.stop(false),
            MicEvent::Hold(hold) => {
                if let Some(session) = lock(&self.0.session).as_mut() {
                    session.hold = hold;
                }
                self.0.host.changed();
            }
        }
    }

    pub fn on_disconnected(&self, peer: &Phone) {
        if self.busy_with(peer) {
            self.stop(false);
        }
    }

    fn is_session(&self, id: u64) -> bool {
        lock(&self.0.session).as_ref().is_some_and(|s| s.id == id)
    }

    fn stop_session(&self, id: u64, tell_phone: bool) {
        if self.is_session(id) {
            self.stop(tell_phone);
        }
    }

    /// Ends the mic here; the phone is told when `tell_phone`.
    pub fn stop(&self, tell_phone: bool) {
        // Taken out first: the cancel below ends the stream, which comes back here.
        let Some(session) = lock(&self.0.session).take() else { return };
        session.device.close();
        session.peer.cancel_incoming(session.stream);
        if tell_phone {
            session.peer.send("mic.stop");
        }
        self.0.host.changed();
    }

    /// The tray's toggle: asks the phone to start or stop. The phone starts at once when CalmOS is
    /// in front there, and otherwise shows a tap-to-start notification.
    pub async fn ask(&self, link: Option<&Link>, on: bool) -> Toggled {
        let refused = |why: &str| Toggled { on: false, pending: None, error: Some(why.to_owned()) };
        if !on && self.active() {
            self.stop(true);
            return Toggled { on: false, pending: None, error: None };
        }
        let Some(peer) = link.filter(|link| link.has(Feature::Mic)).and_then(|link| link.peer()) else {
            return refused("Turn on “Use the phone as a mic” for this computer on the phone");
        };
        if let Some(missing) = self.setup_missing().filter(|_| on) {
            return refused(missing);
        }
        match peer.request("mic.ask", json!({ "on": on }), Duration::from_secs(8)).await {
            Ok(reply) => {
                let is = |field: &str| reply.get(field) == Some(&Value::Bool(true));
                Toggled { on: is("on"), pending: Some(is("pending")), error: None }
            }
            Err(e) => refused(&e.msg),
        }
    }

    pub fn status(&self) -> PhoneMicStatus {
        let computer = &self.0.computer;
        let base = PhoneMicStatus {
            supported: true,
            ready: false,
            installed: false,
            can_install: false,
            reason: None,
            device: MIC_DEVICE_NAME.to_owned(),
            active: self.active(),
            phone: self.phone_name(),
            hold: lock(&self.0.session).as_ref().is_some_and(|s| s.hold),
            checks: Vec::new(),
        };
        let check = |label: &str, ok, detail: Option<&str>| Check { label: label.to_owned(), ok, detail: detail.map(str::to_owned) };
        match computer.os {
            OsName::Darwin => {
                let installed = computer.driver_installed(MAC_DRIVER);
                let feed = computer.mic_part(device::MAC_FEED).exists();
                PhoneMicStatus {
                    ready: installed && feed,
                    installed,
                    can_install: computer.mic_part("install-mac.sh").exists() && computer.mic_part(MAC_DRIVER).exists(),
                    checks: vec![
                        check("CalmOS Phone Mic driver", installed, (!installed).then_some("Not installed yet")),
                        check("Feed helper", feed, None),
                    ],
                    ..base
                }
            }
            OsName::Linux => {
                let pactl = computer.has("pactl");
                PhoneMicStatus {
                    ready: pactl,
                    installed: pactl,
                    reason: (!pactl).then(|| "Needs pactl (PulseAudio or PipeWire with pipewire-pulse)".to_owned()),
                    checks: vec![check("pactl (PulseAudio or pipewire-pulse)", pactl, None)],
                    ..base
                }
            }
            OsName::Win32 => PhoneMicStatus {
                supported: false,
                reason: Some("Windows needs a signed audio driver for this, which CalmOS does not have yet".to_owned()),
                ..base
            },
        }
    }

    /// Mac: installs the driver behind the administrator prompt, then restarts Core Audio so apps list it.
    pub async fn install(&self) -> Outcome {
        self.0.computer.install_driver(&*self.0.host, MAC_DRIVER, "This build has no phone mic driver").await
    }

    pub async fn uninstall(&self) -> Outcome {
        if self.0.computer.os == OsName::Darwin {
            self.stop(true);
        }
        self.0.computer.uninstall_driver(&*self.0.host, None).await
    }

    /// At launch on Linux: drops pipe sources a crash left behind, so apps never list a dead CalmOS mic.
    pub async fn cleanup(&self) {
        if self.0.computer.os == OsName::Linux {
            self.0.computer.unload_modules(leftover_modules).await;
        }
    }

    /// Why the mic can't come here yet.
    fn setup_missing(&self) -> Option<&'static str> {
        let computer = &self.0.computer;
        match computer.os {
            OsName::Darwin if !computer.driver_installed(MAC_DRIVER) => Some("Set up the phone mic in CalmOS Settings on the Mac first"),
            OsName::Darwin if !computer.mic_part(device::MAC_FEED).exists() => Some("This CalmOS build has no phone mic helper"),
            OsName::Darwin | OsName::Linux => None,
            OsName::Win32 => Some("This computer can’t use the phone as a mic yet"),
        }
    }
}
