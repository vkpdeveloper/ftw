//! How closely a link is watched: when to ping, when it looks quiet and when it is gone. Plain
//! rules with the time passed in; [`super::state`] acts on them.

/// Milliseconds on the peer's clock.
pub(super) type Ms = f64;

const KEEPALIVE_TICK: Ms = 5_000.0;
/// A tick this late means this computer slept.
const SLEPT: Ms = 15_000.0;
pub const PING_EVERY: Ms = 10_000.0;
pub const SILENCE_LIMIT: Ms = 25_000.0;
/// Watched closely, while the phone's screen is on or a live stream runs: a ping goes once the
/// link has been quiet this long, and at least every [`PING_EVERY`]; whatever comes in shows the
/// link works.
pub const WATCH_PING_EVERY: Ms = 500.0;
/// A closely watched link this quiet is dead, so a dropped share is picked up again within
/// seconds (`screenResume`).
pub const WATCH_SILENCE_LIMIT: Ms = 6_000.0;
/// A ping unanswered this long makes a closely watched link suspect: its phone's other routes
/// are dialed beside it, so a phone that left the Wi-Fi is reached over Tailscale or the relay in
/// a second or two, not after the silence limit. A slow route gets [`SUSPECT_RTTS`] of its own
/// round trips, if that is longer, up to [`SUSPECT_SLOW`]; the first is timed on the ping the
/// phone's hello brings.
pub const SUSPECT: Ms = 750.0;
pub const SUSPECT_RTTS: f64 = 4.0;
/// The same for a link not watched closely.
pub const SUSPECT_SLOW: Ms = 3_000.0;
/// While a file moves either way, what comes in comes at the file's pace (its acks, or its
/// chunks), and an answer waits behind it: a ping may go unanswered for this many of the longest
/// waits lately between two things heard, and at least [`SUSPECT_SLOW`]. Before a file showed its
/// pace no ping makes the link suspect, and its silence limit is [`SILENCE_LIMIT`].
pub const SUSPECT_GAPS: f64 = 3.0;
/// To a phone that lists `slowPing`, while nothing goes on over the link: a ping this often. Such
/// a phone keeps a quiet link for 4 minutes (older ones 60 s) and says in its pong whether its
/// screen is off; newer ones also send that pong unasked when the screen turns on or off.
pub const IDLE_PING_EVERY: Ms = 60_000.0;
/// The same while the phone's last pong said its screen is off.
pub const IDLE_SCREEN_OFF_PING_EVERY: Ms = 120_000.0;
/// An idle link with nothing heard for its ping interval and this long is gone.
pub const IDLE_GRACE: Ms = 20_000.0;
const WATCH_TICK: Ms = 250.0;
/// For a side that never answered a ping, such as a phone while pairing is confirmed.
pub const QUIET_LIMIT: Ms = 60_000.0;

/// What goes on over the link now.
#[derive(Clone, Copy)]
pub(super) struct Traffic {
    /// This side is the computer; only it watches the phone closely.
    pub desktop: bool,
    /// The other side lists `slowPing`.
    pub slow_ping: bool,
    /// A file moves either way (not a live stream), so what comes in comes at its pace.
    pub streaming: bool,
    /// A stream either way, or a request waiting for its answer.
    pub busy: bool,
}

/// How often a link is pinged, and how long it may be silent, in ms.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Cadence {
    pub every: Ms,
    pub limit: Ms,
}

pub(super) enum Due {
    Nothing,
    Ping,
    /// Nothing heard for this long.
    Gone(Ms),
}

pub(super) struct Watch {
    last_heard: Ms,
    pub received: u64,
    /// Whether the other side answers pings, so its silence means it is gone.
    pub heard_pong: bool,
    tick_every: Ms,
    pub next_tick: Ms,
    last_tick: Ms,
    last_ping: Ms,
    /// When the first ping since anything was heard went out.
    pub pinged_at: Option<Ms>,
    pub suspect_at: Option<Ms>,
    pub suspect: bool,
    /// How long a ping takes to be answered here, smoothed; 0 until one was.
    rtt: Ms,
    /// While a file moves: the longest wait lately between two things heard, easing off by an
    /// eighth with each; 0 until one came.
    stream_gap: Ms,
    pub live: bool,
    /// The interval the last tick used: a closer watch gives the other side a fresh ping's time first.
    every: Ms,
    /// A closer watch already gave that since the other side last sent anything: given once, until it does.
    graced: bool,
    /// The phone's last pong said its screen is off.
    pub screen_off: bool,
    /// When a raw live chunk last went out (the computer's sound to the phone), so the link is not idle.
    pub raw_sent_at: Ms,
}

impl Watch {
    pub fn new(now: Ms) -> Self {
        Self {
            last_heard: now,
            received: 0,
            heard_pong: false,
            tick_every: KEEPALIVE_TICK,
            next_tick: now + KEEPALIVE_TICK,
            last_tick: now,
            last_ping: now,
            pinged_at: None,
            suspect_at: None,
            suspect: false,
            rtt: 0.0,
            stream_gap: 0.0,
            live: false,
            every: PING_EVERY,
            graced: false,
            screen_off: false,
            raw_sent_at: Ms::NEG_INFINITY,
        }
    }

    /// Watched closely: a live stream runs, or the phone that answered a ping lists `slowPing`
    /// and last said its screen is on, so someone is using it and may switch its Wi-Fi off any moment.
    fn watched(&self, traffic: Traffic) -> bool {
        self.live || (traffic.desktop && self.heard_pong && traffic.slow_ping && !self.screen_off)
    }

    /// Watched closely: 0.5 s and 6 s, or 25 s while a file moves without a live stream, since a
    /// slow route may take that long between its acks. Idle, to a phone that lists `slowPing` and
    /// answered a ping, with no stream, request or sound under way: 60 s (120 s while its screen
    /// is off) and 20 s more. Otherwise 10 s and 25 s, or 60 s for a side that never answered a ping.
    pub fn cadence(&self, traffic: Traffic, now: Ms) -> Cadence {
        if !self.heard_pong {
            return Cadence { every: if self.live { WATCH_PING_EVERY } else { PING_EVERY }, limit: QUIET_LIMIT };
        }
        if self.watched(traffic) {
            let limit = if self.live || !traffic.streaming { WATCH_SILENCE_LIMIT } else { SILENCE_LIMIT };
            return Cadence { every: WATCH_PING_EVERY, limit };
        }
        if !traffic.slow_ping || traffic.busy || now - self.raw_sent_at < PING_EVERY {
            return Cadence { every: PING_EVERY, limit: SILENCE_LIMIT };
        }
        let every = if self.screen_off { IDLE_SCREEN_OFF_PING_EVERY } else { IDLE_PING_EVERY };
        Cadence { every, limit: every + IDLE_GRACE }
    }

    /// How long a ping may go unanswered before the link is suspect; `None`: no ping can tell now.
    pub fn suspect_after(&self, traffic: Traffic, probe: bool) -> Option<Ms> {
        if traffic.streaming {
            return (self.stream_gap > 0.0).then(|| (self.stream_gap * SUSPECT_GAPS).max(SUSPECT_SLOW));
        }
        let closely = probe || self.watched(traffic);
        Some(if closely { (self.rtt * SUSPECT_RTTS).clamp(SUSPECT, SUSPECT_SLOW) } else { SUSPECT_SLOW })
    }

    /// The tick is quick while watched closely, so a quiet link is pinged in time.
    pub fn retick(&mut self, traffic: Traffic, now: Ms) {
        let every = if self.watched(traffic) { WATCH_TICK } else { KEEPALIVE_TICK };
        if every != self.tick_every {
            self.tick_every = every;
            self.next_tick = now + every;
        }
    }

    pub fn tick(&mut self, traffic: Traffic, now: Ms) -> Due {
        self.next_tick = now + self.tick_every;
        let Cadence { every, limit } = self.cadence(traffic, now);
        // A late tick means this computer slept: the other side gets a fresh ping's worth of time to answer.
        if now - self.last_tick > SLEPT {
            self.last_heard = self.last_heard.max(now - every);
        }
        self.last_tick = now;
        // Watched more closely from now (a request after a quiet while): the same, so it is not
        // dropped for the quiet before.
        if every < self.every && !self.graced && now - self.last_heard > every {
            self.last_heard = now - every;
            self.graced = true;
        }
        self.every = every;
        if now - self.last_heard > limit {
            return Due::Gone(limit);
        }
        // Watched closely, whatever comes in shows the link works; a ping still goes every 10 s,
        // so the phone hears from this side.
        let shown = self.watched(traffic) && self.heard_pong && now - self.last_heard < every && now - self.last_ping < PING_EVERY;
        if shown || now - self.last_ping < every { Due::Nothing } else { Due::Ping }
    }

    /// A ping goes out now, which makes the link suspect when nothing answers within `suspect_after`.
    pub fn pinged(&mut self, traffic: Traffic, now: Ms, suspect_after: Option<Ms>) {
        self.last_ping = now;
        // Only to a phone that lists slowPing. The ping its hello brings is only timed, so the
        // first watched ping knows the route's pace.
        if let Some(after) = suspect_after.filter(|_| self.pinged_at.is_none() && traffic.slow_ping) {
            self.pinged_at = Some(now);
            self.suspect_at = self.heard_pong.then_some(now + after);
        }
    }

    /// Something came in. Returns whether the link was suspect until now.
    pub fn heard(&mut self, traffic: Traffic, now: Ms) -> bool {
        self.stream_gap = if traffic.streaming { (now - self.last_heard).max(self.stream_gap * 7.0 / 8.0) } else { 0.0 };
        self.last_heard = now;
        self.received += 1;
        self.graced = false;
        let Some(pinged_at) = self.pinged_at.take() else { return false };
        // While a file moves, the answer waited behind it: no round trip of the route.
        if !traffic.streaming {
            let sample = now - pinged_at;
            self.rtt = if self.rtt > 0.0 { (self.rtt * 7.0 + sample) / 8.0 } else { sample };
        }
        self.suspect_at = None;
        std::mem::take(&mut self.suspect)
    }

    /// Whether the link turns suspect now.
    pub fn suspect_due(&mut self, now: Ms) -> bool {
        if self.suspect_at.is_none_or(|at| at > now) {
            return false;
        }
        self.suspect_at = None;
        !std::mem::replace(&mut self.suspect, true)
    }
}
