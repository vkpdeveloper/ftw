//! The phone as this computer's headset: what the computer plays comes out of whatever is paired
//! with or plugged into the phone, and the computer's own speakers stay quiet. On a Mac the sound
//! goes to the CalmOS Phone driver (native/calmos_mic, installed once from Settings), made the
//! default output while it runs; calmos-phone-tap records it back from the driver's hidden tap. On
//! Linux a PulseAudio or PipeWire null sink takes its place, recorded from its monitor with parec.
//! Either way CalmOS streams 48 kHz stereo PCM to the phone, which plays it as media.
//!
//! When a call rings or starts on the phone, it says so (headset.call) and whatever was playing
//! here pauses; when the call ends it plays again, only if it was playing before and CalmOS paused it.

pub mod rules;
mod source;
// The tools are shell scripts here.
#[cfg(all(test, unix))]
mod tests;

use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_types::bridge::{Check, OsName, Outcome, PhoneHeadsetStatus, Toggled};
use calm_types::protocol::Feature;
use serde_json::{Value, json};
use tokio::sync::{OnceCell, oneshot};
use tokio::task::JoinHandle;

use crate::computer::{Computer, MacRecordAccess, SoundHost};
use crate::phone::{Link, Phone, request_id, same_phone};
use crate::{lock, now_ms};
use rules::*;
use source::Source;

const NOT_CONNECTED: &str = "The phone is not connected";
const MICROPHONE_PANE: &str = "x-apple.systempreferences:com.apple.preference.security?Privacy_Microphone";

/// How the last pause for a call went, so the resume goes the same way.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum PausedBy {
    Remote,
    Key,
    Playerctl,
}

struct Session {
    id: u64,
    link: Link,
    peer: Phone,
    stream: u32,
    calls: CallPause,
    meter: Arc<Mutex<SoundMeter>>,
    paused_by: Arc<Mutex<Option<PausedBy>>>,
    /// Dropped to end the sound.
    stop: oneshot::Sender<()>,
}

type Starting = Arc<OnceCell<Result<(), String>>>;

struct Inner {
    computer: Computer,
    host: Arc<dyn SoundHost>,
    session: Mutex<Option<Session>>,
    /// The start under way, shared by everyone who asks meanwhile.
    starting: Mutex<Option<Starting>>,
    /// The last sound's task, which puts this computer's own output back as it ends.
    playing: Mutex<Option<JoinHandle<()>>>,
    ids: AtomicU64,
}

#[derive(Clone)]
pub struct PhoneHeadset(Arc<Inner>);

impl PhoneHeadset {
    pub fn new(computer: Computer, host: Arc<dyn SoundHost>) -> Self {
        Self(Arc::new(Inner {
            computer,
            host,
            session: Mutex::new(None),
            starting: Mutex::new(None),
            playing: Mutex::new(None),
            ids: AtomicU64::new(0),
        }))
    }

    pub fn active(&self) -> bool {
        lock(&self.0.session).is_some()
    }

    pub fn phone_name(&self) -> Option<String> {
        lock(&self.0.session).as_ref().map(|s| s.link.name())
    }

    pub fn calling(&self) -> bool {
        lock(&self.0.session).as_ref().is_some_and(|s| s.calls.calling())
    }

    pub fn busy_with(&self, peer: &Phone) -> bool {
        lock(&self.0.session).as_ref().is_some_and(|s| same_phone(&s.peer, peer))
    }

    /// Whether the phone can play this computer's sound now: it lists `headset`, and the driver or pactl is here.
    pub fn can_start(&self, link: Option<&Link>) -> bool {
        link.is_some_and(|link| link.peer().is_some() && link.has(Feature::Headset)) && self.setup_missing().is_none()
    }

    /// Starts sending this computer's sound to the phone. `interactive` is false for the start on
    /// connect, which opens no System Settings pane.
    pub async fn start(&self, link: Option<&Link>, interactive: bool) -> Result<(), String> {
        let starting = lock(&self.0.starting).get_or_insert_default().clone();
        let outcome = starting
            .get_or_init(|| async {
                // On a task of its own: the output is put back even when nobody waits for the answer.
                let (headset, link) = (self.clone(), link.cloned());
                let begin = tokio::spawn(async move { headset.begin(link, interactive).await });
                begin.await.unwrap_or_else(|_| Err("The phone headset sound did not start".to_owned()))
            })
            .await
            .clone();
        lock(&self.0.starting).take_if(|current| Arc::ptr_eq(current, &starting));
        outcome
    }

    async fn begin(&self, link: Option<Link>, interactive: bool) -> Result<(), String> {
        let (link, peer) = link.and_then(|link| Some((link.clone(), link.peer()?))).ok_or(NOT_CONNECTED)?;
        if self.busy_with(&peer) {
            return Ok(());
        }
        if !link.has(Feature::Headset) {
            return Err("Turn on “Play the computer’s sound” for this computer on the phone".to_owned());
        }
        if let Some(missing) = self.setup_missing() {
            return Err(missing.to_owned());
        }
        if self.0.computer.os == OsName::Darwin
            && let Some(problem) = self.mac_record_access(interactive).await
        {
            return Err(problem.to_owned());
        }
        self.stop(true);
        self.output_back().await;
        let mut source = Source::open(&self.0.computer).await?;
        if !link.peer().is_some_and(|now| same_phone(&now, &peer)) {
            source.close().await;
            return Err(NOT_CONNECTED.to_owned());
        }
        let stream = peer.alloc_stream();
        let asked = peer.request("headset.start", headset_start_params(stream), Duration::from_secs(8));
        let started = tokio::select! {
            started = asked => started.map(drop).map_err(|e| e.msg),
            // Heard and dropped until the phone plays, so it starts with what sounds now.
            why = source.discard() => Err(why),
        };
        if let Err(why) = started {
            source.close().await;
            return Err(why);
        }
        let id = self.0.ids.fetch_add(1, Ordering::Relaxed);
        let (stop, stopped) = oneshot::channel();
        let meter = Arc::new(Mutex::new(SoundMeter::default()));
        *lock(&self.0.session) = Some(Session {
            id,
            link: link.clone(),
            peer: peer.clone(),
            stream,
            calls: CallPause::default(),
            meter: meter.clone(),
            paused_by: Arc::default(),
            stop,
        });
        let headset = self.clone();
        let playing = tokio::spawn(async move { headset.play(id, source, &peer, stream, &meter, stopped).await });
        *lock(&self.0.playing) = Some(playing);
        let host = &self.0.host;
        host.notice(
            &format!("This computer’s sound plays on {}", link.name()),
            &format!("“{HEADSET_DEVICE_NAME}” is the output while it does"),
        );
        host.changed();
        Ok(())
    }

    /// Sends the sound on until it is stopped, then puts this computer's own output back.
    async fn play(
        &self,
        id: u64,
        mut source: Source,
        peer: &Phone,
        stream: u32,
        meter: &Mutex<SoundMeter>,
        mut stopped: oneshot::Receiver<()>,
    ) {
        let mut silence = SilenceGate::default();
        let why = loop {
            let chunk = tokio::select! {
                biased;
                _ = &mut stopped => break None,
                chunk = source.next() => chunk,
            };
            let Ok(chunk) = chunk else { break Some(source.why_ended().await) };
            lock(meter).heard(chunk, now_ms());
            let waking = silence.resting();
            // On a call the phone plays none of it, so none of it goes. Behind already, this audio
            // would only add delay.
            if silence.sends(chunk) && !self.calling() && peer.pending_bytes() <= HEADSET_MAX_QUEUED_BYTES {
                if waking {
                    // The phone's buffer ran empty meanwhile: 20 ms in hand for a chunk that comes late.
                    peer.send_raw_chunk(stream, &[0; HEADSET_CHUNK_BYTES]);
                }
                peer.send_raw_chunk(stream, chunk);
            }
        };
        let ours = lock(&self.0.session).as_ref().is_some_and(|s| s.id == id);
        if let Some(why) = why.filter(|_| ours) {
            self.stop(true);
            self.0.host.notice("Phone headset stopped", &why);
        }
        source.close().await;
    }

    /// `headset.stop` and `headset.call` from the phone.
    pub fn on_message(&self, peer: &Phone, message: &Value) {
        let Some(event) = headset_event(message) else { return };
        if !self.busy_with(peer) {
            return;
        }
        let active = match event {
            HeadsetEvent::Stop { reason } => {
                self.stop(false);
                if let Some(reason) = reason {
                    self.0.host.notice("Phone headset stopped", &reason);
                }
                return;
            }
            HeadsetEvent::Call { active } => active,
        };
        if let Some(session) = lock(&self.0.session).as_mut() {
            let playing = lock(&session.meter).playing(now_ms());
            if let Some(act) = session.calls.on_call(active, playing) {
                let (computer, meter, by) = (self.0.computer.clone(), session.meter.clone(), session.paused_by.clone());
                tokio::spawn(async move {
                    match act {
                        CallAct::Pause => {
                            let paused = media_pause(&computer, &meter).await;
                            *lock(&by) = paused;
                        }
                        CallAct::Resume => {
                            let paused = *lock(&by);
                            media_resume(&computer, &meter, paused).await;
                        }
                    }
                });
            }
        }
        self.0.host.changed();
    }

    /// `headset.ask` {on} from the phone: its tile or its notification.
    pub async fn ask(&self, link: &Link, peer: &Phone, message: &Value) {
        let id = request_id(message);
        let on = message.get("on") != Some(&Value::Bool(false));
        let outcome = if on {
            self.start(Some(link), true).await
        } else {
            if self.busy_with(peer) {
                self.stop(true);
            }
            Ok(())
        };
        match (id, outcome) {
            (Some(id), Ok(())) => peer.reply(id, json!({ "on": on })),
            (Some(id), Err(why)) => peer.reply_error(id, "unsupported", &why),
            (None, _) => {}
        }
    }

    pub fn on_disconnected(&self, peer: &Phone) {
        if self.busy_with(peer) {
            self.stop(false);
        }
    }

    /// Stops the sound going to the phone; the computer goes back to its own output. The phone is
    /// told when `tell_phone`.
    pub fn stop(&self, tell_phone: bool) {
        // Nothing is resumed after a call from here on, as it would play on the speakers.
        let Some(session) = lock(&self.0.session).take() else { return };
        drop(session.stop);
        session.peer.cancel_outgoing(session.stream);
        if tell_phone {
            session.peer.send("headset.stop");
        }
        self.0.host.changed();
    }

    /// Waits until the last sound has put this computer's own output back.
    async fn output_back(&self) {
        let playing = lock(&self.0.playing).take();
        if let Some(playing) = playing {
            let _ = playing.await;
        }
    }

    /// For quitting: stops, and waits a moment for this computer's own output to be back.
    pub async fn shutdown(&self) {
        self.stop(true);
        let _ = tokio::time::timeout(Duration::from_secs(4), self.output_back()).await;
    }

    /// The tray and Settings: on or off for the phone in use.
    pub async fn toggle(&self, link: Option<&Link>, on: bool) -> Toggled {
        if !on {
            self.stop(true);
            return Toggled { on: false, pending: None, error: None };
        }
        let error = self.start(link, true).await.err();
        Toggled { on: error.is_none(), pending: None, error }
    }

    /// `link`: the phone in use, whose own switch for this computer is shown when it is connected.
    pub fn status(&self, auto: bool, link: Option<&Link>) -> PhoneHeadsetStatus {
        let computer = &self.0.computer;
        let base = PhoneHeadsetStatus {
            supported: true,
            ready: false,
            installed: false,
            can_install: false,
            reason: None,
            device: HEADSET_DEVICE_NAME.to_owned(),
            active: self.active(),
            phone: self.phone_name(),
            calling: self.calling(),
            auto,
            checks: Vec::new(),
        };
        let shown = lock(&self.0.session).as_ref().map(|s| s.link.clone()).or_else(|| link.filter(|link| link.peer().is_some()).cloned());
        let on_phone = shown.map(|link| phone_allows_check(&link.name(), link.has(Feature::Headset)));
        let check = |label: &str, ok, detail: Option<&str>| Check { label: label.to_owned(), ok, detail: detail.map(str::to_owned) };
        match computer.os {
            OsName::Darwin => {
                let installed = computer.driver_installed(MAC_OUT_DRIVER);
                let tap = computer.mic_part(source::MAC_TAP).exists();
                let access = self.0.host.record_access();
                let granted = access == MacRecordAccess::Granted;
                let asks = (!granted).then_some("macOS asks the first time the sound goes to the phone");
                let checks = [
                    check("CalmOS Phone driver", installed, (!installed).then_some("Not installed yet")),
                    check("Sound helper", tap, None),
                    check("Permission to record the Mac’s sound (Microphone)", granted, mac_record_problem(access).or(asks)),
                ];
                PhoneHeadsetStatus {
                    // A refusal still leaves Start on: pressing it opens the Microphone pane, the one way back from here.
                    ready: installed && tap && access != MacRecordAccess::Restricted,
                    installed,
                    can_install: computer.mic_part("install-mac.sh").exists() && computer.mic_part(MAC_OUT_DRIVER).exists(),
                    checks: checks.into_iter().chain(on_phone).collect(),
                    ..base
                }
            }
            OsName::Linux => {
                let (pactl, parec) = (computer.has("pactl"), computer.has("parec"));
                let checks = [check("pactl (PulseAudio or pipewire-pulse)", pactl, None), check("parec", parec, None)];
                PhoneHeadsetStatus {
                    ready: pactl && parec,
                    installed: pactl && parec,
                    reason: (!(pactl && parec)).then(|| "Needs pactl and parec (PulseAudio or PipeWire with pipewire-pulse)".to_owned()),
                    checks: checks.into_iter().chain(on_phone).collect(),
                    ..base
                }
            }
            OsName::Win32 => PhoneHeadsetStatus {
                supported: false,
                reason: Some("Windows needs a signed audio driver for this, which CalmOS does not have yet".to_owned()),
                ..base
            },
        }
    }

    /// Mac: installs the CalmOS Phone driver behind the administrator prompt.
    pub async fn install(&self) -> Outcome {
        self.0.computer.install_driver(&*self.0.host, MAC_OUT_DRIVER, "This build has no phone headset driver").await
    }

    pub async fn uninstall(&self) -> Outcome {
        if self.0.computer.os == OsName::Darwin {
            self.stop(true);
        }
        self.0.computer.uninstall_driver(&*self.0.host, Some(MAC_OUT_DRIVER)).await
    }

    /// At launch: a crash may have left the Mac playing into CalmOS Phone with nothing to hear it,
    /// or a Linux sink behind. Puts the sound back.
    pub async fn cleanup(&self) {
        let computer = &self.0.computer;
        match computer.os {
            OsName::Darwin if computer.driver_installed(MAC_OUT_DRIVER) && computer.mic_part(source::MAC_TAP).exists() => {
                let tap = computer.mic_part(source::MAC_TAP).display().to_string();
                let _ = computer.run(&tap, &["--restore", MAC_OUT_UID]).await;
            }
            OsName::Linux => computer.unload_modules(leftover_sinks).await,
            OsName::Darwin | OsName::Win32 => {}
        }
    }

    /// Mac: makes sure macOS lets CalmOS, and the tap helper it starts, record. Asks the first time
    /// (needs NSMicrophoneUsageDescription in the app's Info.plist); once refused, opens the
    /// Microphone pane so the person can switch CalmOS on there. `None` when the sound can go.
    async fn mac_record_access(&self, open_pane: bool) -> Option<&'static str> {
        let host = &self.0.host;
        let mut access = host.record_access();
        if access == MacRecordAccess::NotDetermined {
            access = if host.ask_record_access().await { MacRecordAccess::Granted } else { MacRecordAccess::Denied };
        }
        if access == MacRecordAccess::Denied && open_pane {
            host.open_url(MICROPHONE_PANE);
        }
        mac_record_problem(access)
    }

    /// Why the sound can't go to the phone yet.
    fn setup_missing(&self) -> Option<&'static str> {
        let computer = &self.0.computer;
        match computer.os {
            OsName::Darwin if !computer.driver_installed(MAC_OUT_DRIVER) => {
                Some("Set up the phone headset in CalmOS Settings on the Mac first")
            }
            OsName::Darwin if !computer.mic_part(source::MAC_TAP).exists() => Some("This CalmOS build has no phone headset helper"),
            OsName::Darwin | OsName::Linux => None,
            OsName::Win32 => Some("This computer can’t play on the phone yet"),
        }
    }
}

/// How long a player gets to go quiet or loud before the play/pause key is tried.
const PLAYER_ANSWERS: Duration = Duration::from_millis(1700);

async fn osascript(computer: &Computer, script: &str) -> bool {
    computer.run("osascript", &["-l", "JavaScript", "-e", script]).await.is_ok()
}

/// Pauses what is playing for a call. Mac: MediaRemote's Pause, the Now Playing control; if sound
/// still comes a moment later, the play/pause key once (it needs CalmOS allowed under
/// Accessibility). Linux: every MPRIS player.
async fn media_pause(computer: &Computer, meter: &Mutex<SoundMeter>) -> Option<PausedBy> {
    match computer.os {
        OsName::Linux => computer.run("playerctl", &["--all-players", "pause"]).await.ok().map(|_| PausedBy::Playerctl),
        OsName::Darwin => {
            osascript(computer, &media_remote_script(MediaCommand::Pause)).await;
            tokio::time::sleep(PLAYER_ANSWERS).await;
            if !lock(meter).playing(now_ms()) {
                return Some(PausedBy::Remote);
            }
            osascript(computer, &play_pause_key_script()).await.then_some(PausedBy::Key)
        }
        OsName::Win32 => None,
    }
}

/// Plays again after the call what [`media_pause`] paused, the way it paused it; the key too if
/// nothing plays by then.
async fn media_resume(computer: &Computer, meter: &Mutex<SoundMeter>, by: Option<PausedBy>) {
    match by {
        Some(PausedBy::Playerctl) => {
            let _ = computer.run("playerctl", &["play"]).await;
        }
        Some(PausedBy::Key) => {
            osascript(computer, &play_pause_key_script()).await;
        }
        Some(PausedBy::Remote) => {
            osascript(computer, &media_remote_script(MediaCommand::Play)).await;
            tokio::time::sleep(PLAYER_ANSWERS).await;
            if !lock(meter).playing(now_ms()) {
                osascript(computer, &play_pause_key_script()).await;
            }
        }
        None => {}
    }
}
