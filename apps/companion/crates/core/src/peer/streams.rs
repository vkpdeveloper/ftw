//! Bytes that come and go beside the messages: files, photos and live video.

use std::collections::{HashMap, VecDeque};
use std::io;
use std::pin::pin;
use std::sync::{Arc, Mutex};

use bytes::Bytes;
use serde_json::json;
use sha2::{Digest, Sha256};
use tokio::io::{AsyncRead, AsyncReadExt};
use tokio::sync::Notify;

use super::state::State;
use super::watch::Ms;
use super::{Inner, Peer};
use crate::ack_window::{AckWindow, FINE_ACK_EVERY};
use crate::wire::Wire;
use crate::{hex, lock};
use calm_types::protocol::Feature;

pub const MAX_STREAM_CHUNK: usize = 60_000;
const ACK_EVERY: u64 = 1024 * 1024;
/// Live video is acked this often, so the phone sees within a frame or two that this side fell
/// behind (`liveAck`).
pub const LIVE_ACK_EVERY: u64 = 32 * 1024;
/// A live stream acked more often than every megabyte that goes this quiet gets the rest acked
/// too: on a still screen the last few KB under the ack step would otherwise wait for an ack until
/// the screen changes, and count against the next burst (a tap's answer) as video still on its way.
pub(super) const QUIET_ACK: Ms = 50.0;
/// The quiet ack goes at once only for this much or more: on a still screen the phone repeats its
/// last picture now and then, a few hundred bytes each, and an ack for each would wake its Wi-Fi
/// as often. Less than this never counts on the phone (it lets at least two ack steps wait), so it
/// waits for [`LAZY_ACK`].
pub(super) const QUIET_ACK_MIN_BYTES: u64 = 8 * 1024;
/// Less than [`QUIET_ACK_MIN_BYTES`] is acked once its first byte waited this long.
pub(super) const LAZY_ACK: Ms = 5_000.0;
const MAX_UNACKED: u64 = 4 * 1024 * 1024;
/// A file's acks go no further than this past what its writer has written, so the sender slows down
/// to a slow disk instead of filling this side's memory. More than any sender keeps in flight
/// ([`MAX_UNACKED`]), so a disk that keeps up never holds the link back.
pub(super) const MAX_UNWRITTEN: u64 = 8 * 1024 * 1024;
/// Stream bytes allowed to wait to be written, so replies and acks queue behind little.
pub const MAX_QUEUED_STREAM_BYTES: usize = 512 * 1024;
/// The same while the person is using the phone live (a screen share, its sound or the camera come
/// in, or a request waits for its answer): touches, requests and acks then queue behind at most
/// this much of a file.
pub const LIVE_QUEUED_STREAM_BYTES: usize = 64 * 1024;
/// What a stream nobody accepted yet may hold: more than a sender ever has unacknowledged.
const MAX_EARLY_BYTES: usize = 80 * MAX_STREAM_CHUNK;
/// Forgotten this long after it came when nobody claims it.
const EARLY_KEPT: Ms = 10_000.0;
const READ_BLOCK: usize = 4 * MAX_STREAM_CHUNK;

/// Where the bytes of a stream go. Called on the peer's own task, or inside
/// [`Peer::accept_stream`] for what came before it, so neither call may block for long. It may use
/// the peer, also to cancel this very stream.
pub trait StreamSink: Send {
    /// `chunk` is a view of the read buffer: copy it when only a little of it is kept for long.
    fn data(&mut self, chunk: Bytes);
    /// The last call. `ok` is false for a cancel, a lost connection or a checksum mismatch.
    /// `sha256` is the sender's, if it came to its end.
    fn end(self: Box<Self>, ok: bool, sha256: Option<String>);
}

struct Closures<D, E>(D, E);

impl<D: FnMut(Bytes) + Send, E: FnOnce(bool, Option<String>) + Send> StreamSink for Closures<D, E> {
    fn data(&mut self, chunk: Bytes) {
        (self.0)(chunk);
    }

    fn end(self: Box<Self>, ok: bool, sha256: Option<String>) {
        (self.1)(ok, sha256);
    }
}

/// A [`StreamSink`] from two closures.
pub fn sink(data: impl FnMut(Bytes) + Send, end: impl FnOnce(bool) + Send) -> impl StreamSink {
    Closures(data, move |ok: bool, _: Option<String>| end(ok))
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct AcceptOptions {
    /// Bytes between acks; live video uses [`LIVE_ACK_EVERY`]. By default every megabyte, or every
    /// [`FINE_ACK_EVERY`] when the sender's hello lists `fineAck`.
    pub ack_every: Option<u64>,
    /// A live stream (screen share, its sound, the camera): while one comes in, files going out
    /// keep less queued. By default a stream acked more often than every megabyte is live, as all
    /// of those are. A live stream's SHA-256 is not checked: its bytes go to a decoder as they
    /// come, and hashing every frame costs more than a bad end could tell.
    pub live: Option<bool>,
}

impl AcceptOptions {
    /// Live video or sound, acked every [`LIVE_ACK_EVERY`].
    pub const LIVE: Self = Self { ack_every: Some(LIVE_ACK_EVERY), live: None };
}

pub(super) enum End {
    Cancelled,
    /// `stream.end`, with the sender's SHA-256.
    Done(Option<String>),
}

enum Delivery {
    Data(Bytes),
    End(End),
}

struct Receiver {
    sink: Box<dyn StreamSink>,
    /// The running SHA-256 of a file; `None` for a live stream, whose bytes are played, not kept,
    /// and for a file its writer checks ([`Peer::accept_file`]).
    hash: Option<Sha256>,
}

struct Mail {
    queue: VecDeque<Delivery>,
    /// Taken out while it is called, so a sink can use the peer.
    receiver: Option<Receiver>,
}

/// Brings a stream's bytes to its sink in order, outside the peer's lock.
pub(super) struct Mailbox(Mutex<Mail>);

impl Mailbox {
    fn post(&self, delivery: Delivery) {
        lock(&self.0).queue.push_back(delivery);
    }

    /// Delivers what waits. While another call is at it, that one takes this mail along.
    pub fn deliver(&self) {
        let mut mail = lock(&self.0);
        while let Some(mut receiver) = mail.receiver.take() {
            let Some(delivery) = mail.queue.pop_front() else {
                mail.receiver = Some(receiver);
                return;
            };
            drop(mail);
            match delivery {
                Delivery::Data(chunk) => {
                    if let Some(hash) = &mut receiver.hash {
                        hash.update(&chunk);
                    }
                    receiver.sink.data(chunk);
                }
                Delivery::End(end) => {
                    let (ok, sha256) = match end {
                        End::Cancelled => (false, None),
                        End::Done(sha256) => {
                            let ok = receiver.hash.is_none_or(|hash| sha256.as_deref() == Some(&hex::encode(&hash.finalize())));
                            (ok, sha256)
                        }
                    };
                    return receiver.sink.end(ok, sha256);
                }
            }
            mail = lock(&self.0);
            mail.receiver = Some(receiver);
        }
    }
}

struct Incoming {
    mailbox: Arc<Mailbox>,
    received: u64,
    /// How much of it is written, for a file from [`Peer::accept_file`].
    written: Option<u64>,
    acked_at: u64,
    ack_every: u64,
    live: bool,
    /// Whether what came since the last ack is acked once the stream goes quiet.
    quiet_ack: bool,
    quiet_at: Option<Ms>,
    /// When the oldest byte not acked yet came, for [`LAZY_ACK`].
    waiting_since: Option<Ms>,
}

impl Incoming {
    /// The total to ack now, if an ack is due.
    fn take_ack(&mut self) -> Option<u64> {
        let total = self.written.map_or(self.received, |written| self.received.min(written + MAX_UNWRITTEN));
        if total - self.acked_at < self.ack_every {
            return None;
        }
        self.acked_at = total;
        Some(total)
    }
}

struct Outgoing {
    sent: u64,
    acked: u64,
    cancelled: bool,
    wake: Arc<Notify>,
    /// To a side that lists `fineAck`: how much may wait unacknowledged, learned from its acks.
    window: Option<AckWindow>,
}

/// What came of a stream nobody accepted yet. A reply like photos.get and the first chunks can
/// arrive in one read, before the caller sees the reply.
#[derive(Default)]
struct Early {
    chunks: Vec<Bytes>,
    bytes: usize,
    end: Option<End>,
    until: Ms,
}

#[derive(Default)]
pub(super) struct Streams {
    incoming: HashMap<u32, Incoming>,
    outgoing: HashMap<u32, Outgoing>,
    early: HashMap<u32, Early>,
}

impl Streams {
    pub fn any(&self) -> bool {
        !self.incoming.is_empty() || !self.outgoing.is_empty()
    }

    pub fn live_in(&self) -> bool {
        self.incoming.values().any(|entry| entry.live)
    }

    /// A file moves either way.
    pub fn file(&self) -> bool {
        !self.outgoing.is_empty() || self.incoming.values().any(|entry| !entry.live)
    }

    pub fn next_deadline(&self) -> Option<Ms> {
        let quiet = self.incoming.values().filter_map(|entry| entry.quiet_at);
        quiet.chain(self.early.values().map(|early| early.until)).reduce(Ms::min)
    }

    /// Everything ends with the connection. Returns the mailboxes to deliver.
    pub fn close(&mut self) -> Vec<Arc<Mailbox>> {
        self.early.clear();
        for entry in self.outgoing.values_mut() {
            entry.cancelled = true;
            entry.wake.notify_one();
        }
        let ended = self.incoming.drain().map(|(_, entry)| entry.mailbox);
        ended.inspect(|mailbox| mailbox.post(Delivery::End(End::Cancelled))).collect()
    }
}

fn ack(stream: u32, bytes: u64) -> Wire {
    Wire::new("stream.ack", json!({ "stream": stream, "bytes": bytes }))
}

impl State {
    fn accept(&mut self, stream: u32, sink: Box<dyn StreamSink>, options: AcceptOptions, written: Option<u64>, now: Ms) -> Arc<Mailbox> {
        let asked = options.ack_every.filter(|every| *every > 0);
        let usual = if self.lists(Feature::FineAck) { FINE_ACK_EVERY } else { ACK_EVERY };
        // Only a stream acked often on purpose is live; a file acked often for `fineAck` is not.
        let quiet_ack = asked.is_some_and(|every| every < ACK_EVERY);
        let live = options.live.unwrap_or(quiet_ack);
        let receiver = Some(Receiver { sink, hash: (!live && written.is_none()).then(Sha256::new) });
        let mailbox = Arc::new(Mailbox(Mutex::new(Mail { queue: VecDeque::new(), receiver })));
        let early = self.streams.early.remove(&stream).unwrap_or_default();
        if self.is_closed() {
            mailbox.post(Delivery::End(End::Cancelled));
            return mailbox;
        }
        let entry = Incoming {
            mailbox: mailbox.clone(),
            received: 0,
            written,
            acked_at: 0,
            ack_every: asked.unwrap_or(usual),
            live,
            quiet_ack,
            quiet_at: None,
            waiting_since: None,
        };
        self.streams.incoming.insert(stream, entry);
        for chunk in early.chunks {
            self.on_chunk(stream, chunk, now);
        }
        if let Some(end) = early.end {
            self.on_stream_end(stream, end, now);
        }
        mailbox
    }

    /// Returns the mailbox to deliver, once the peer's lock is free.
    pub(super) fn on_chunk(&mut self, stream: u32, chunk: Bytes, now: Ms) -> Option<Arc<Mailbox>> {
        let Some(entry) = self.streams.incoming.get_mut(&stream) else {
            let early = self.streams.early.entry(stream).or_insert_with(|| Early { until: now + EARLY_KEPT, ..Early::default() });
            if early.bytes + chunk.len() <= MAX_EARLY_BYTES {
                early.bytes += chunk.len();
                early.chunks.push(chunk);
            }
            return None;
        };
        entry.received += chunk.len() as u64;
        entry.mailbox.post(Delivery::Data(chunk));
        let mailbox = entry.mailbox.clone();
        let due = entry.take_ack();
        if entry.quiet_ack {
            let waiting = entry.received - entry.acked_at;
            if waiting == 0 {
                entry.waiting_since = None;
                entry.quiet_at = None;
            } else {
                let since = *entry.waiting_since.get_or_insert(now);
                let lazy = (since + LAZY_ACK).max(now + QUIET_ACK);
                entry.quiet_at = Some(if waiting >= QUIET_ACK_MIN_BYTES { now + QUIET_ACK } else { lazy });
            }
        }
        if let Some(total) = due {
            self.send(&ack(stream, total));
        }
        Some(mailbox)
    }

    /// Acks what had to wait for the disk: no chunk may come to do it, as the sender waits too.
    fn on_written(&mut self, stream: u32, bytes: u64) {
        let Some(entry) = self.streams.incoming.get_mut(&stream) else { return };
        entry.written = Some(bytes);
        if let Some(total) = entry.take_ack() {
            self.send(&ack(stream, total));
        }
    }

    pub(super) fn on_ack(&mut self, stream: u32, bytes: u64, now: Ms) {
        let Some(entry) = self.streams.outgoing.get_mut(&stream) else { return };
        entry.acked = entry.acked.max(bytes);
        if let Some(window) = &mut entry.window {
            window.on_ack(bytes, now);
        }
        entry.wake.notify_one();
    }

    pub(super) fn on_stream_end(&mut self, stream: u32, end: End, now: Ms) -> Option<Arc<Mailbox>> {
        if matches!(end, End::Cancelled) && self.stop_outgoing(stream) {
            return None;
        }
        let Some(entry) = self.streams.incoming.remove(&stream) else {
            // A short stream can end before anyone accepted it; its end is kept for accept_stream.
            let early = self.streams.early.entry(stream).or_default();
            early.end = Some(end);
            early.until = now + EARLY_KEPT;
            return None;
        };
        entry.mailbox.post(Delivery::End(end));
        Some(entry.mailbox)
    }

    fn stop_outgoing(&mut self, stream: u32) -> bool {
        let Some(entry) = self.streams.outgoing.get_mut(&stream) else { return false };
        entry.cancelled = true;
        entry.wake.notify_one();
        true
    }

    /// Acks what went quiet, and forgets what nobody claimed.
    pub(super) fn streams_due(&mut self, now: Ms) {
        let mut acks = Vec::new();
        for (stream, entry) in &mut self.streams.incoming {
            if entry.quiet_at.take_if(|at| *at <= now).is_some() {
                entry.acked_at = entry.received;
                entry.waiting_since = None;
                acks.push(ack(*stream, entry.received));
            }
        }
        for ack in acks {
            self.send(&ack);
        }
        self.streams.early.retain(|_, early| early.until > now);
    }

    /// See [`Peer::stream_room`].
    pub(super) fn stream_room(&self) -> usize {
        if self.live_now() { LIVE_QUEUED_STREAM_BYTES } else { MAX_QUEUED_STREAM_BYTES }
    }

    /// Sends the next chunk of an outgoing stream if it may go now.
    fn try_chunk(&mut self, stream: u32, chunk: &[u8]) -> Go {
        let live = self.live_now();
        let room = self.stream_room();
        // JSON is written straight away; stream chunks wait while enough is queued, so a big file
        // never puts more than this in front of replies, acks and pings. Both limits are read
        // again each time: a share can start mid-file.
        let has_room = self.out.pending() <= room;
        let now = self.clock.now();
        let Some(entry) = self.streams.outgoing.get_mut(&stream).filter(|entry| !entry.cancelled) else { return Go::Stop };
        let window = entry.window.as_ref().map_or(MAX_UNACKED, |window| window.limit(live));
        if !has_room || entry.sent.saturating_sub(entry.acked) > window {
            return Go::Wait;
        }
        self.out.chunk(stream, chunk);
        entry.sent += chunk.len() as u64;
        if let Some(window) = &mut entry.window {
            window.on_sent(entry.sent, now);
        }
        Go::Sent
    }
}

enum Go {
    Sent,
    Wait,
    Stop,
}

/// Takes an outgoing stream off the books, also when its future is dropped half-way.
struct Registered {
    inner: Arc<Inner>,
    stream: u32,
    wake: Arc<Notify>,
}

impl Drop for Registered {
    fn drop(&mut self) {
        lock(&self.inner.state).streams.outgoing.remove(&self.stream);
    }
}

impl Registered {
    /// Sends one chunk once it may go; false when the stream was cancelled.
    async fn send(&self, chunk: &[u8]) -> bool {
        loop {
            let mut drained = pin!(self.inner.out.drained.notified());
            drained.as_mut().enable();
            let go = lock(&self.inner.state).try_chunk(self.stream, chunk);
            match go {
                Go::Sent => return true,
                Go::Stop => return false,
                Go::Wait => tokio::select! {
                    () = drained => {}
                    () = self.wake.notified() => {}
                },
            }
        }
    }
}

impl Peer {
    /// The id for the next stream this side announces: odd from the computer, even from the phone.
    pub fn alloc_stream(&self) -> u32 {
        let mut state = lock(&self.inner().state);
        let id = state.next_stream;
        state.next_stream += 2;
        id
    }

    /// Registers where the bytes of an announced stream go. Bytes that came first are kept for
    /// 10 s, so this may follow a little after the announcement.
    pub fn accept_stream(&self, stream: u32, sink: impl StreamSink + 'static, options: AcceptOptions) {
        self.accept(stream, Box::new(sink), options, None);
    }

    /// [`Peer::accept_stream`] for a file that another thread writes and checks, so neither a slow
    /// disk nor the SHA-256 holds up the peer's task. That thread says how far it is with
    /// [`Peer::file_written`], and the sender waits while it is far behind. `end` is the last call:
    /// it gets the sender's SHA-256 to compare, or `None` when the file did not come to its end.
    pub fn accept_file(&self, stream: u32, data: impl FnMut(Bytes) + Send + 'static, end: impl FnOnce(Option<String>) + Send + 'static) {
        let sink = Closures(data, move |_: bool, sha256: Option<String>| end(sha256));
        self.accept(stream, Box::new(sink), AcceptOptions::default(), Some(0));
    }

    /// `bytes` in all of a file from [`Peer::accept_file`] are written by now.
    pub fn file_written(&self, stream: u32, bytes: u64) {
        lock(&self.inner().state).on_written(stream, bytes);
    }

    fn accept(&self, stream: u32, sink: Box<dyn StreamSink>, options: AcceptOptions, written: Option<u64>) {
        let inner = self.inner();
        let mailbox = lock(&inner.state).accept(stream, sink, options, written, inner.clock.now());
        mailbox.deliver();
        inner.changed.notify_one();
    }

    /// Stops an incoming stream: the other side hears of it, and the sink ends with `ok` false.
    pub fn cancel_incoming(&self, stream: u32) {
        let mailbox = {
            let mut state = lock(&self.inner().state);
            let Some(entry) = state.streams.incoming.remove(&stream) else { return };
            state.send(&Wire::new("stream.cancel", json!({ "stream": stream })));
            entry.mailbox.post(Delivery::End(End::Cancelled));
            entry.mailbox
        };
        mailbox.deliver();
    }

    /// Streams all of `source` under `stream`, waiting while 4 MB are unacknowledged (to a side
    /// that lists `fineAck`, what [`AckWindow`] allows), then sends `stream.end` with the SHA-256.
    /// `on_progress` gets the bytes sent so far. False if either side cancelled or the connection
    /// closed; an error is the source's own, and leaves the stream without an end.
    ///
    /// The stream counts as running from the call on, before the first poll, so call this before
    /// or right after announcing it.
    pub fn send_stream<R: AsyncRead + Unpin, P: FnMut(u64)>(
        &self,
        stream: u32,
        mut source: R,
        mut on_progress: P,
    ) -> impl Future<Output = io::Result<bool>> + use<R, P> {
        let inner = self.inner().clone();
        let wake = Arc::new(Notify::new());
        {
            let mut state = lock(&inner.state);
            let window = state.lists(Feature::FineAck).then(AckWindow::default);
            let entry = Outgoing { sent: 0, acked: 0, cancelled: state.is_closed(), wake: wake.clone(), window };
            state.streams.outgoing.insert(stream, entry);
        }
        let registered = Registered { inner, stream, wake };
        async move {
            let mut hash = Sha256::new();
            let mut block = vec![0; READ_BLOCK];
            let mut sent = 0;
            loop {
                let size = source.read(&mut block).await?;
                if size == 0 {
                    break;
                }
                for chunk in block[..size].chunks(MAX_STREAM_CHUNK) {
                    if !registered.send(chunk).await {
                        return Ok(false);
                    }
                }
                hash.update(&block[..size]);
                sent += size as u64;
                on_progress(sent);
            }
            let state = lock(&registered.inner.state);
            if state.streams.outgoing.get(&stream).is_none_or(|entry| entry.cancelled) {
                return Ok(false);
            }
            let sha256 = hex::encode(&hash.finalize());
            state.send(&Wire::new("stream.end", json!({ "stream": stream, "sha256": sha256 })));
            Ok(true)
        }
    }

    /// Stops an outgoing stream, and tells the other side.
    pub fn cancel_outgoing(&self, stream: u32) {
        let mut state = lock(&self.inner().state);
        state.stop_outgoing(stream);
        state.send(&Wire::new("stream.cancel", json!({ "stream": stream })));
    }

    /// Sends live bytes with no acks and no `stream.end` (the camera, the computer's sound).
    pub fn send_raw_chunk(&self, stream: u32, bytes: &[u8]) {
        let inner = self.inner();
        lock(&inner.state).watch.raw_sent_at = inner.clock.now();
        for chunk in bytes.chunks(MAX_STREAM_CHUNK) {
            inner.out.chunk(stream, chunk);
        }
    }

    /// Bytes waiting to be written, for back-pressure.
    pub fn pending_bytes(&self) -> usize {
        self.inner().out.pending()
    }

    /// Stream bytes that may wait to be written before the next chunk: little while something live
    /// comes in or a request waits for its answer, so touches and acks are not stuck behind a file;
    /// more otherwise, so a lone file keeps enough queued to ride out a busy moment of this process.
    pub fn stream_room(&self) -> usize {
        lock(&self.inner().state).stream_room()
    }

    /// Waits until at most `limit` bytes wait to be written, or the connection closed.
    pub async fn wait_for_room(&self, limit: usize) {
        let inner = self.inner();
        loop {
            let mut drained = pin!(inner.out.drained.notified());
            drained.as_mut().enable();
            if self.is_closed() || inner.out.pending() <= limit {
                return;
            }
            drained.await;
        }
    }
}
