//! The two tasks of a connection: one reads and keeps time, one writes.

use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, SystemTime};

use bytes::{Buf, BytesMut};
use tokio::io::{AsyncRead, AsyncWrite, AsyncWriteExt};
use tokio::sync::Notify;
use tokio::time::{Instant, sleep, sleep_until, timeout};

use super::Inner;
use super::watch::Ms;
use crate::framing::FrameReader;
use crate::lean::InflateError;
use crate::lock;
use crate::noise::{CipherState, NoiseError};
use crate::wire::{Encoded, KIND_JSON, KIND_JSON_PART, KIND_JSON_Z, KIND_STREAM, MAX_JSON, Wire, decode_body};

/// What was queued before a close may still go out for this long.
const LINGER: Duration = Duration::from_secs(1);
/// A queue that grew past this for a long message is not kept.
const MAX_KEPT_QUEUE: usize = 1024 * 1024;
/// The wall clock this far ahead of the monotonic one means the computer slept.
const SLEPT: Ms = 5_000.0;

/// Milliseconds since the connection began, the time asleep included: the monotonic clock of Linux
/// and macOS stands still then, and a link must know how long it really was quiet.
pub(super) struct Clock {
    start: Instant,
    wall: SystemTime,
    slept: Mutex<Ms>,
}

impl Clock {
    pub fn new() -> Self {
        Self { start: Instant::now(), wall: SystemTime::now(), slept: Mutex::new(0.0) }
    }

    pub fn now(&self) -> Ms {
        let ms = |time: Duration| time.as_micros() as f64 / 1000.0;
        let awake = ms(self.start.elapsed());
        let wall = self.wall.elapsed().map_or(0.0, ms);
        let mut slept = lock(&self.slept);
        if wall - awake - *slept > SLEPT {
            *slept = wall - awake;
        }
        awake + *slept
    }

    fn instant(&self, at: Ms) -> Instant {
        Instant::now() + Duration::from_secs_f64((at - self.now()).max(0.0) / 1000.0)
    }
}

struct Queue {
    cipher: CipherState,
    /// Encrypted frames, in the order of their nonces.
    frames: Vec<u8>,
    /// The nonces ran out: the connection closes, and the next starts fresh.
    failed: Option<NoiseError>,
    closing: bool,
}

/// What waits to be written. Messages are encrypted as they are queued, so the order here is the
/// order on the wire.
pub(super) struct Out {
    queue: Mutex<Queue>,
    pending: AtomicUsize,
    work: Notify,
    /// Bytes left, or the connection closed.
    pub drained: Notify,
}

impl Out {
    pub fn new(cipher: CipherState) -> Self {
        let queue = Queue { cipher, frames: Vec::new(), failed: None, closing: false };
        Self { queue: Mutex::new(queue), pending: AtomicUsize::new(0), work: Notify::new(), drained: Notify::new() }
    }

    fn push<'a, const N: usize>(&self, messages: impl IntoIterator<Item = [&'a [u8]; N]>) {
        let mut queue = lock(&self.queue);
        if queue.closing || queue.failed.is_some() {
            return;
        }
        let Queue { cipher, frames, .. } = &mut *queue;
        let before = frames.len();
        let failed = messages.into_iter().try_for_each(|parts| cipher.encrypt_frame(&parts, frames)).err();
        self.pending.fetch_add(frames.len() - before, Ordering::Relaxed);
        queue.failed = failed;
        self.work.notify_one();
    }

    /// All parts of one message go in together, so no other message lands between them.
    pub fn json(&self, message: &Encoded) {
        let parts: Vec<_> = message.parts().map(|(kind, body)| ([kind], body)).collect();
        self.push(parts.iter().map(|(kind, body)| [&kind[..], body]));
    }

    pub fn chunk(&self, stream: u32, bytes: &[u8]) {
        self.push([[&[KIND_STREAM][..], &stream.to_be_bytes(), bytes]]);
    }

    pub fn pending(&self) -> usize {
        self.pending.load(Ordering::Relaxed)
    }

    /// Nothing more is queued; what waits may still go.
    pub fn close(&self) {
        lock(&self.queue).closing = true;
        self.work.notify_one();
        self.drained.notify_waiters();
    }

    /// Writes what is queued until it closes.
    async fn write_to(&self, stream: &mut (impl AsyncWrite + Unpin)) -> Result<(), String> {
        let mut frames = Vec::new();
        loop {
            let closing = {
                let mut queue = lock(&self.queue);
                std::mem::swap(&mut frames, &mut queue.frames);
                if let Some(error) = queue.failed.filter(|_| frames.is_empty()) {
                    return Err(error.to_string());
                }
                queue.closing
            };
            if frames.is_empty() {
                if closing {
                    return Ok(());
                }
                self.work.notified().await;
                continue;
            }
            let mut rest = frames.as_slice();
            while !rest.is_empty() {
                let size = stream.write(rest).await.map_err(|error| error.to_string())?;
                if size == 0 {
                    return Err("connection closed".into());
                }
                rest.advance(size);
                self.pending.fetch_sub(size, Ordering::Relaxed);
                self.drained.notify_waiters();
            }
            stream.flush().await.map_err(|error| error.to_string())?;
            frames.clear();
            if frames.capacity() > MAX_KEPT_QUEUE {
                frames = Vec::new();
            }
        }
    }
}

pub(super) async fn write(inner: Arc<Inner>, mut stream: impl AsyncWrite + Unpin) {
    let mut closed = inner.closed.subscribe();
    let too_long = async {
        let _ = closed.wait_for(|closed| *closed).await;
        sleep(LINGER).await;
    };
    tokio::select! {
        written = inner.out.write_to(&mut stream) => if let Err(error) = written {
            inner.close(Some(error));
        },
        () = too_long => {}
    }
    let _ = timeout(LINGER, stream.shutdown()).await;
}

pub(super) async fn read(inner: Arc<Inner>, mut stream: impl AsyncRead + Unpin, mut reader: FrameReader, cipher: CipherState) {
    let reason = run(&inner, &mut stream, &mut reader, cipher).await;
    inner.close(reason);
    // A socket dropped with bytes unread is reset, and the other side may then lose what was sent
    // last. So the rest is read away until the other side has closed too.
    let rest = async {
        while let Ok(1..) = reader.fill(&mut stream).await {
            while reader.next_frame().is_some() {}
        }
    };
    let _ = timeout(LINGER * 2, rest).await;
}

/// Reads and keeps time until the connection is over. Returns why it is, unless this side closed it.
async fn run(inner: &Inner, stream: &mut (impl AsyncRead + Unpin), reader: &mut FrameReader, mut cipher: CipherState) -> Option<String> {
    let mut closed = inner.closed.subscribe();
    let mut parts = Vec::new();
    loop {
        // First what the last read left over, which the handshake may have too.
        while let Some(mut frame) = reader.next_frame() {
            match cipher.open_in_place(&[], &mut frame) {
                Ok(size) => frame.truncate(size),
                Err(error) => return Some(error.to_string()),
            }
            if let Err(error) = receive(inner, frame, &mut parts) {
                return Some(error);
            }
            if *closed.borrow() {
                return None;
            }
        }
        let deadline = inner.clock.instant(lock(&inner.state).next_deadline());
        tokio::select! {
            _ = closed.wait_for(|closed| *closed) => return None,
            read = reader.fill(stream) => match read {
                Ok(0) => return Some("connection closed".into()),
                Ok(_) => {}
                Err(error) => return Some(error.to_string()),
            },
            () = sleep_until(deadline) => {
                let gone = lock(&inner.state).due(inner.clock.now());
                if gone.is_some() {
                    return gone;
                }
            }
            () = inner.changed.notified() => {}
        }
    }
}

/// Handles one decrypted message. An error closes the connection.
fn receive(inner: &Inner, mut plaintext: BytesMut, parts: &mut Vec<u8>) -> Result<(), String> {
    let now = inner.clock.now();
    let kind = plaintext.first().copied();
    if kind == Some(KIND_STREAM) {
        let mailbox = {
            let mut state = lock(&inner.state);
            state.heard(now);
            let Some((header, _)) = plaintext.split_first_chunk::<5>() else { return Ok(()) };
            let [_, stream @ ..] = *header;
            plaintext.advance(5);
            state.on_chunk(u32::from_be_bytes(stream), plaintext.freeze(), now)
        };
        if let Some(mailbox) = mailbox {
            mailbox.deliver();
        }
        return Ok(());
    }
    lock(&inner.state).heard(now);
    let Some(kind @ (KIND_JSON | KIND_JSON_PART | KIND_JSON_Z)) = kind else { return Ok(()) };
    parts.extend_from_slice(&plaintext[1..]);
    if kind == KIND_JSON_PART {
        return if parts.len() > MAX_JSON { Err("message too long".into()) } else { Ok(()) };
    }
    let message = match decode_body(kind, std::mem::take(parts)) {
        Ok(body) => Wire::from_json(&body),
        Err(InflateError::TooLong) => return Err("message too long".into()),
        Err(InflateError::Broken) => None,
    };
    if let Some(message) = message {
        let mailbox = lock(&inner.state).dispatch(message, now);
        if let Some(mailbox) = mailbox {
            mailbox.deliver();
        }
    }
    Ok(())
}
