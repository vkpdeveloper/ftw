//! What a peer knows, behind one lock: requests under way, streams, and the watch over the link.
//! Every method is short and never waits; sinks are called by the caller once the lock is free.

use std::collections::{HashMap, HashSet};
use std::sync::Arc;

use calm_types::bridge::Refused;
use calm_types::protocol::Feature;
use serde_json::{Map, Value};
use tokio::sync::mpsc::UnboundedSender;

use super::io::{Clock, Out};
use super::streams::{End, Mailbox, Streams};
use super::watch::{Due, Ms, Traffic, Watch};
use super::{PeerEvent, Side};
use crate::lean::{HeldReply, ReplyCache};
use crate::wire::{Encoded, Wire};

pub(super) fn failed(msg: &str) -> Refused {
    Refused { code: "failed".into(), msg: msg.into() }
}

/// What a waiting request hears.
pub(super) enum Answer {
    Progress(Wire),
    Done(Result<Wire, Refused>),
}

pub(super) struct Kept {
    pub cache: ReplyCache,
    pub key: String,
    /// The reply sent as `have`, handed back when the answer is `same`.
    pub held: Option<HeldReply>,
    /// The hash of the answer the caller has itself.
    pub have: Option<String>,
}

pub(super) struct Pending {
    pub answers: UnboundedSender<Answer>,
    /// A request someone waits on, not one that only announces a stream (files.put).
    pub interactive: bool,
    /// Where a reply with a `hash` is kept; `None` for a request that announces a stream.
    pub kept: Option<Kept>,
}

pub(super) struct State {
    pub side: Side,
    pub out: Arc<Out>,
    pub clock: Arc<Clock>,
    /// `None` once closed.
    events: Option<UnboundedSender<PeerEvent>>,
    pub features: HashSet<String>,
    pub replies: Option<ReplyCache>,
    pub next_id: i64,
    pub pending: HashMap<i64, Pending>,
    pub next_stream: u32,
    pub streams: Streams,
    pub watch: Watch,
    pub unknown_logged: HashSet<String>,
}

impl State {
    pub fn new(side: Side, out: Arc<Out>, clock: Arc<Clock>, events: UnboundedSender<PeerEvent>) -> Self {
        Self {
            side,
            watch: Watch::new(clock.now()),
            out,
            clock,
            events: Some(events),
            features: HashSet::new(),
            replies: None,
            next_id: 1,
            pending: HashMap::new(),
            next_stream: if side == Side::Desktop { 1 } else { 2 },
            streams: Streams::default(),
            unknown_logged: HashSet::new(),
        }
    }

    pub fn is_closed(&self) -> bool {
        self.events.is_none()
    }

    pub fn lists(&self, feature: Feature) -> bool {
        self.features.contains(feature.as_str())
    }

    pub fn send(&self, message: &Wire) {
        self.out.json(&Encoded::new(message, self.lists(Feature::Zjson)));
    }

    fn emit(&self, event: PeerEvent) {
        if let Some(events) = &self.events {
            // Nobody listening any more is no error.
            let _ = events.send(event);
        }
    }

    pub fn traffic(&self) -> Traffic {
        Traffic {
            desktop: self.side == Side::Desktop,
            slow_ping: self.lists(Feature::SlowPing),
            streaming: self.streams.file(),
            busy: !self.pending.is_empty() || self.streams.any(),
        }
    }

    /// Something live comes in, or a request waits for its answer.
    pub fn live_now(&self) -> bool {
        self.streams.live_in() || self.pending.values().any(|pending| pending.interactive)
    }

    pub fn ping(&mut self, now: Ms, probe: bool) {
        let traffic = self.traffic();
        self.watch.pinged(traffic, now, self.watch.suspect_after(traffic, probe));
        self.send(&Wire::new("ping", ()));
    }

    pub fn retick(&mut self, now: Ms) {
        let traffic = self.traffic();
        self.watch.retick(traffic, now);
    }

    /// Something came in, whatever it is.
    pub fn heard(&mut self, now: Ms) {
        let traffic = self.traffic();
        if self.watch.heard(traffic, now) {
            self.emit(PeerEvent::Quiet(false));
        }
    }

    pub fn next_deadline(&self) -> Ms {
        let tick = self.watch.next_tick;
        [self.watch.suspect_at, self.streams.next_deadline()].into_iter().flatten().fold(tick, Ms::min)
    }

    /// Does what is due. Returns why the link is gone, if it is.
    pub fn due(&mut self, now: Ms) -> Option<String> {
        if self.watch.suspect_due(now) {
            self.emit(PeerEvent::Quiet(true));
        }
        self.streams_due(now);
        if self.watch.next_tick > now {
            return None;
        }
        let traffic = self.traffic();
        match self.watch.tick(traffic, now) {
            Due::Nothing => None,
            Due::Ping => {
                self.ping(now, false);
                None
            }
            Due::Gone(limit) => Some(format!("no reply for {} s", (limit / 1000.0).round())),
        }
    }

    /// Returns a mailbox to deliver, if the message ended a stream.
    pub fn dispatch(&mut self, message: Wire, now: Ms) -> Option<Arc<Mailbox>> {
        match message.t.as_str() {
            "hello" => {
                let features = message.fields.get("features").and_then(Value::as_array);
                self.features = features.into_iter().flatten().filter_map(|f| Some(f.as_str()?.to_owned())).collect();
                // Its first pong starts the close watch: asked now, not after the first 10 s, so a
                // route that goes right after a move is noticed too.
                if self.side == Side::Desktop && !self.watch.heard_pong && self.lists(Feature::SlowPing) {
                    self.ping(now, false);
                }
                self.retick(now);
                self.emit(PeerEvent::Message(message));
            }
            "ping" => self.send(&Wire::new("pong", ())),
            // Also comes unasked from a phone whose screen turned on or off.
            "pong" => {
                self.watch.heard_pong = true;
                self.watch.screen_off = message.bool("screenOff").unwrap_or(self.watch.screen_off);
                self.retick(now);
            }
            "ok" | "err" => {
                let pending = self.pending.remove(&message.int("re")?)?;
                let answer = if message.t == "ok" { settle(pending.kept, message) } else { Err(refusal(&message)) };
                let _ = pending.answers.send(Answer::Done(answer));
            }
            "assistant.delta" | "chats.step" => {
                let pending = self.pending.get(&message.int("re")?)?;
                let _ = pending.answers.send(Answer::Progress(message));
            }
            "stream.ack" => {
                let bytes = message.int("bytes")?.try_into().ok()?;
                self.on_ack(message.stream()?, bytes, now);
            }
            "stream.end" => {
                let end = End::Done(message.str("sha256").map(str::to_owned));
                return self.on_stream_end(message.stream()?, end, now);
            }
            "stream.cancel" => return self.on_stream_end(message.stream()?, End::Cancelled, now),
            _ => self.emit(PeerEvent::Message(message)),
        }
        None
    }

    /// Ends everything under way. Returns the mailboxes to deliver, and the events to say it on
    /// after that; `None` when it was closed already.
    pub fn close(&mut self) -> Option<(Vec<Arc<Mailbox>>, UnboundedSender<PeerEvent>)> {
        let events = self.events.take()?;
        for (_, pending) in self.pending.drain() {
            let _ = pending.answers.send(Answer::Done(Err(failed("Phone disconnected"))));
        }
        Some((self.streams.close(), events))
    }
}

fn refusal(message: &Wire) -> Refused {
    let text = |field: &str, usual: &str| match message.fields.get(field) {
        None | Some(Value::Null) => usual.to_owned(),
        Some(Value::String(text)) => text.clone(),
        Some(other) => other.to_string(),
    };
    Refused { code: text("code", "failed"), msg: text("msg", "Something went wrong") }
}

/// A reply to a request that may be kept: `same` becomes the kept reply, unless the caller has that one
/// itself, and one with a `hash` is kept.
fn settle(kept: Option<Kept>, mut message: Wire) -> Result<Wire, Refused> {
    let Some(Kept { cache, key, held, have }) = kept else { return Ok(message) };
    if message.bool("same") == Some(true) {
        if held.as_ref().is_some_and(|held| have.as_ref() == Some(&held.hash)) {
            return Ok(message);
        }
        let held: Option<Map<String, Value>> = held.and_then(|held| serde_json::from_str(&held.json).ok());
        let Some(mut fields) = held else {
            return Err(failed("The phone said nothing changed in a list this computer does not hold"));
        };
        if let Some(re) = message.fields.remove("re") {
            fields.insert("re".into(), re);
        }
        return Ok(Wire { t: message.t, fields });
    }
    // A stream's announcement is never kept: its bytes come once.
    if let Some(hash) = message.str("hash")
        && !message.fields.contains_key("stream")
    {
        cache.set(key, hash.to_owned(), &message.fields);
    }
    Ok(message)
}
