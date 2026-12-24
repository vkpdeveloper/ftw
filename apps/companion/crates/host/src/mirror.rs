//! The share of the phone's screen: whose it is, its streams, and taking it back after a dropped connection.

use std::sync::Arc;
use std::time::Duration;

use calm_core::peer::{AcceptOptions, Peer, RequestOptions, sink};
use calm_core::wire::Wire;
use calm_logic_mirror::audio::{AUDIO_ACK_EVERY, AudioState, SoundStream, parse_mute};
use calm_logic_mirror::pause::MirrorLiveWatch;
use calm_logic_mirror::phone_bar::{EarlyBars, parse_phone_bar};
use calm_logic_mirror::resume::{MirrorResume, Resume};
use calm_logic_mirror::screenstate::ScreenState;
use calm_logic_mirror::summary::{CLOSED_MIRROR, Latest, MirrorChange, apply};
use calm_types::bridge::MirrorSummary;
use calm_types::protocol::{Feature, ScreenStarted, ScreenStats};
use calm_types::{Millis, PushEvent, WindowKind};
use serde_json::Value;

use crate::adapters::body;
use crate::engine::{Engine, Here, lock, now};
use crate::phones::Paired;

const RESUME_WAIT: Duration = Duration::from_secs(10);

/// Sessions are kept by the number [`crate::phones::Phones::number`] gives them.
pub(crate) struct MirrorState {
    pub summary: MirrorSummary,
    /// The session with the phone whose screen the window shows, and the stream the picture comes on.
    pub peer: Option<Peer>,
    pub stream: Option<u32>,
    pub sound: SoundStream<Peer>,
    pub live: MirrorLiveWatch<u64>,
    pub early: EarlyBars<u64>,
    pub resume: MirrorResume,
    /// Sessions asked for a share that has not answered: not to be moved to a better route meanwhile.
    pub asking: Vec<Peer>,
    /// `screen.nudge` messages since the last `screen.stats`.
    nudges: u32,
    pub delay: Latest<Option<f64>>,
}

impl Default for MirrorState {
    fn default() -> Self {
        Self {
            summary: CLOSED_MIRROR,
            peer: None,
            stream: None,
            sound: SoundStream::default(),
            live: MirrorLiveWatch::default(),
            early: EarlyBars::default(),
            resume: MirrorResume::default(),
            asking: Vec::new(),
            nudges: 0,
            delay: Latest::default(),
        }
    }
}

impl MirrorState {
    fn is_on(&self, peer: &Peer) -> bool {
        self.peer.as_ref() == Some(peer)
    }
}

impl Engine {
    pub fn mirror_peer(&self) -> Option<Peer> {
        lock(&self.mirror).peer.clone()
    }

    /// Something Home and the tray show of the phone screen changed.
    pub fn mirror_changed(&self, change: MirrorChange) {
        if apply(&mut lock(&self.mirror).summary, change) {
            self.changed();
        }
    }

    /// The share's link is watched as live while its picture runs, and as any other link while it is paused.
    pub fn watch_mirror_live(&self) {
        let Some(peer) = self.mirror_peer() else { return };
        let number = self.session_number(&peer);
        let mirror = lock(&self.mirror);
        if mirror.stream.is_some() {
            peer.set_live(mirror.live.is_live(&number));
        }
    }

    pub fn session_number(&self, peer: &Peer) -> u64 {
        lock(&self.phones).number(peer)
    }

    /// Something only this session carries: it is not moved to a better route while that goes on.
    pub fn session_busy(&self, peer: &Peer) -> bool {
        {
            let mirror = lock(&self.mirror);
            let shares = mirror.is_on(peer) && (mirror.stream.is_some() || mirror.summary.recording_since.is_some());
            if shares || mirror.asking.contains(peer) {
                return true;
            }
        }
        let parts = self.parts();
        let session = self.device_phone(peer);
        parts.camera.busy_with(&session) || parts.mic.busy_with(&session) || parts.headset.busy_with(&session)
    }

    // ---- the picture

    /// Takes the picture of a share that just began. Say [`MirrorChange::Live`] first: a stream that ended
    /// already says so in here, and that must be the last word.
    pub fn take_mirror_stream(self: &Here, phone: &Arc<Paired>, peer: &Peer, stream: u32, window: WindowKind) {
        let number = self.session_number(peer);
        let early = {
            let mut mirror = lock(&self.mirror);
            (mirror.peer, mirror.stream) = (Some(peer.clone()), Some(stream));
            mirror.live.started();
            peer.set_live(mirror.live.is_live(&number));
            mirror.early.take(&number)
        };
        // A status bar that came with the reply, or before it, shows now.
        if let Some(bar) = early {
            self.push(WindowKind::Mirror, PushEvent::StatusBar(bar));
        }
        let video = lock(&self.sinks).get(&window).and_then(|sinks| sinks.video.clone());
        let (engine, phone, of) = (self.clone(), phone.clone(), peer.clone());
        let ended = move |_| {
            of.set_live(false);
            // A dropped link whose share the phone holds says so itself (mirror_session_over), not as the end.
            let held =
                of.is_closed() && lock(&engine.mirror).is_on(&of) && window == WindowKind::Mirror && phone.has(Feature::ScreenResume);
            if !held {
                engine.push(window, PushEvent::VideoStop);
                if window == WindowKind::Mirror {
                    engine.mirror_changed(MirrorChange::Stopped);
                }
            }
        };
        let to = sink(
            move |bytes| {
                if let Some(video) = &video {
                    video(&bytes);
                }
            },
            ended,
        );
        peer.accept_stream(stream, to, AcceptOptions::LIVE);
    }

    pub fn drop_mirror_sound(&self) {
        let old = lock(&self.mirror).sound.stop();
        if let Some((peer, stream)) = old {
            peer.cancel_incoming(stream);
        }
    }

    // ---- a dropped connection

    /// A session closed. One that carried the phone's screen leaves the share waiting to be taken back, when the
    /// phone can, or ends it.
    pub fn mirror_session_over(self: &Here, phone: &Paired, peer: &Peer) {
        let number = self.session_number(peer);
        {
            let mut mirror = lock(&self.mirror);
            mirror.live.forget(&number);
            if !mirror.is_on(peer) {
                return;
            }
        }
        self.drop_mirror_sound();
        let open = self.window(WindowKind::Mirror).open;
        let waits = {
            let mut mirror = lock(&self.mirror);
            mirror.peer = None;
            let Some(stream) = mirror.stream.take().filter(|_| open) else { return };
            // A delay held from the dropped share must not show once it is taken back.
            mirror.delay.clear();
            mirror.resume.dropped(&phone.id, stream, &phone.live().features, now())
        };
        if waits {
            self.push(WindowKind::Mirror, PushEvent::MirrorReconnecting);
            self.timers.mirror.notify_one();
        }
        self.mirror_changed(MirrorChange::Stopped);
    }

    /// A phone said hello: a share of its screen whose connection dropped a moment ago is taken back on the new session.
    pub fn resume_mirror(self: &Here, phone: &Arc<Paired>) {
        let Some(peer) = phone.peer() else { return };
        let features = phone.live().features;
        let asked = lock(&self.mirror).resume.hello(&phone.id, &features);
        match asked {
            Resume::Nothing => {}
            Resume::Over => self.push(WindowKind::Mirror, PushEvent::VideoStop),
            Resume::Ask(stream) => self.spawn(self.clone().ask_resume(phone.clone(), peer, stream)),
        }
    }

    async fn ask_resume(self: Here, phone: Arc<Paired>, peer: Peer, stream: u32) {
        let number = self.session_number(&peer);
        {
            let mut mirror = lock(&self.mirror);
            mirror.early.wait(number);
            mirror.live.forget(&number);
        }
        let answer = peer.request("screen.resume", serde_json::json!({ "stream": stream }), RequestOptions::timeout(RESUME_WAIT)).await;
        let started = answer.ok().and_then(|answer| Some((answer.fields.get("stream")?.as_u64()?, answer)));
        let waiting = lock(&self.mirror).resume.due().is_some();
        match started {
            Some(_) if !waiting || !self.window(WindowKind::Mirror).open => {
                // The window closed, or gave up, meanwhile: the share ends on the phone too.
                peer.send("screen.stop", ());
            }
            Some((stream, answer)) => {
                lock(&self.mirror).resume.cancel();
                let control = answer.bool("control") == Some(true);
                self.mirror_changed(MirrorChange::Live { phone_id: phone.id.clone(), control });
                self.take_mirror_stream(&phone, &peer, stream as u32, WindowKind::Mirror);
                if let Ok(started) = serde_json::from_value::<ScreenStarted>(body(answer)) {
                    self.push(WindowKind::Mirror, PushEvent::MirrorResumed(started));
                }
            }
            // The new session dropped too: the next hello asks again while time is left.
            None if waiting && peer.is_closed() => lock(&self.mirror).resume.retry(),
            None if waiting => {
                lock(&self.mirror).resume.cancel();
                self.push(WindowKind::Mirror, PushEvent::VideoStop);
            }
            None => {}
        }
        lock(&self.mirror).early.done(&number);
    }

    /// What waits for its moment: a share nobody gave back, the newest delay, and the window settling.
    pub fn mirror_tick(self: &Here) -> Option<Millis> {
        let (expired, delay) = {
            let mut mirror = lock(&self.mirror);
            (mirror.resume.expired(now()), mirror.delay.take(now()))
        };
        if expired {
            self.push(WindowKind::Mirror, PushEvent::VideoStop);
        }
        if let Some(ms) = delay {
            self.mirror_changed(MirrorChange::Delay(ms));
        }
        let mirror = lock(&self.mirror);
        [mirror.resume.due(), mirror.delay.due()].into_iter().flatten().min()
    }

    // ---- what the phone says of it

    pub fn mirror_said(self: &Here, peer: &Peer, message: &Wire) {
        let value = Value::Object(message.fields.clone());
        let on = lock(&self.mirror).is_on(peer);
        let nobody = lock(&self.mirror).peer.is_none();
        let open = self.window(WindowKind::Mirror).open;
        match message.t.as_str() {
            "screen.stop" => {
                self.drop_mirror_sound();
                let was = {
                    let mut mirror = lock(&self.mirror);
                    mirror.stream = None;
                    mirror.peer.take()
                };
                if let Some(was) = was {
                    was.set_live(false);
                }
                self.push(WindowKind::Mirror, PushEvent::VideoStop);
                self.mirror_changed(MirrorChange::Stopped);
            }
            "control.state" if on || nobody => {
                let on = message.bool("on") == Some(true);
                self.push(WindowKind::Mirror, PushEvent::ControlState(on));
                self.mirror_changed(MirrorChange::Control(on));
            }
            "screen.state" if on || nobody => {
                let ScreenState { shown, reason, paused } = ScreenState::parse(&value);
                let number = self.session_number(peer);
                lock(&self.mirror).live.screen_state(number, paused);
                self.watch_mirror_live();
                self.push(WindowKind::Mirror, PushEvent::ScreenState { shown, reason: reason.map(str::to_owned), paused });
            }
            "screen.audio" if on && open => self.mirror_sound_came(peer, &value),
            "screen.audio.mute" if on && open => {
                if let Some(state) = parse_mute(&value) {
                    self.push(WindowKind::Mirror, PushEvent::AudioMute(state));
                }
            }
            "screen.nudge" if on => lock(&self.mirror).nudges += 1,
            "screen.stats" => {
                let nudges = std::mem::take(&mut lock(&self.mirror).nudges);
                if on && let Ok(stats) = message.parse::<ScreenStats>() {
                    self.push(WindowKind::Mirror, PushEvent::ScreenStats(ScreenStats { nudges_seen: Some(f64::from(nudges)), ..stats }));
                }
            }
            "screen.statusBar" if on && open => {
                if let Some(bar) = parse_phone_bar(&value) {
                    self.push(WindowKind::Mirror, PushEvent::StatusBar(bar));
                }
            }
            // One that comes before its share is taken here waits for it.
            "screen.statusBar" => {
                let number = self.session_number(peer);
                lock(&self.mirror).early.keep(&number, &value);
            }
            _ => {}
        }
    }

    fn mirror_sound_came(self: &Here, peer: &Peer, message: &Value) {
        let Some(state) = AudioState::parse(message) else { return };
        let switch = lock(&self.mirror).sound.state(peer.clone(), &state, true);
        if let Some((peer, stream)) = switch.cancel {
            peer.cancel_incoming(stream);
        }
        if let Some(stream) = switch.accept {
            let audio = lock(&self.sinks).get(&WindowKind::Mirror).and_then(|sinks| sinks.audio.clone());
            let (engine, of) = (self.clone(), peer.clone());
            let to = sink(
                move |bytes| {
                    if let Some(audio) = &audio {
                        audio(&bytes);
                    }
                },
                move |_| lock(&engine.mirror).sound.ended(&of, stream),
            );
            let options = AcceptOptions { ack_every: Some(AUDIO_ACK_EVERY as u64), ..AcceptOptions::default() };
            peer.accept_stream(stream, to, options);
        }
        let AudioState { on, reason, rate, channels, .. } = state;
        self.push(WindowKind::Mirror, PushEvent::AudioState { on, reason, rate, channels });
        self.mirror_changed(MirrorChange::Sound(on));
    }
}
