//! Videos and phone files play straight off the phone: the player asks for byte ranges
//! ([`crate::serve`]), and each answer is read from the phone in ranged photos.get and files.get
//! parts as the player takes it. What has come stays in memory for a while ([`StreamedFile`]), so
//! the player's hops at the start (the first bytes, the index at the end, back to the first bytes)
//! and a jump back cost no second trip to the phone.

mod files;
mod parts;
mod state;
#[cfg(test)]
mod tests;

use std::sync::{Arc, Mutex, Weak};
use std::time::Duration;

use bytes::Bytes;
use tokio::sync::Notify;
use tokio::time::sleep;

pub use self::files::StreamedFiles;
pub use self::parts::{AskPart, Feed, PartReply, PeerSource, first_part, phone_parts};
use self::state::State;
use crate::lock;

/// Most bytes one request asks for. A player gives up on a range that comes back shorter than
/// asked (the index at the end of a camera file is then never reached), so every answer runs to
/// the end the player asked for, fetched one part at a time as it reads. A long video never piles
/// up in memory, and a jump drops at most two parts on their way.
const SEGMENT: u64 = 8 * 1024 * 1024;
/// The next part is asked for once this much of the one before is still to come, so the link never
/// idles for a round trip between them.
const ASK_AHEAD: u64 = 512 * 1024;
/// Bytes of one file kept in memory.
const KEEP: u64 = 64 * 1024 * 1024;
/// How long what the start needs keeps coming with nobody reading it, while the player is busy with the index.
const START_GRACE: Duration = Duration::from_secs(2);

const BROKE_OFF: &str = "The phone stopped the file";

/// First and last byte of a Range header; the last is `None` for an open end (`bytes=N-`), and no
/// header means the whole file. `None` for what is not served (suffix ranges and lists, which media
/// players do not send).
pub fn parse_range(header: Option<&str>) -> Option<(u64, Option<u64>)> {
    let Some(header) = header else { return Some((0, None)) };
    let (first, last) = header.trim().strip_prefix("bytes=")?.split_once('-')?;
    let number = |text: &str| text.bytes().all(|b| b.is_ascii_digit()).then(|| text.parse::<u64>().ok()).flatten();
    let first = number(first)?;
    let last = if last.is_empty() { None } else { Some(number(last)?) };
    last.is_none_or(|last| last >= first).then_some((first, last))
}

/// Where the index (moov) of an MP4 is.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Mp4Index {
    /// Before the media.
    Front,
    /// After it, at this offset, as cameras write it.
    At(u64),
}

/// Read from the first bytes of the file; `None` when they don't tell.
pub fn mp4_index(head: &[u8], size: u64) -> Option<Mp4Index> {
    let mut at: u64 = 0;
    for nth in 0..16 {
        let header = head.get(usize::try_from(at).ok()?..)?.first_chunk::<16>()?;
        let kind = &header[4..8];
        if nth == 0 && kind != b"ftyp" {
            return None;
        }
        if kind == b"moov" {
            return Some(Mp4Index::Front);
        }
        let short = u32::from_be_bytes(*header.first_chunk()?);
        let length = if short == 1 { u64::from_be_bytes(*header.last_chunk()?) } else { short.into() };
        if length < 8 {
            return None;
        }
        at = at.checked_add(length)?;
        if kind == b"mdat" {
            return (at < size).then_some(Mp4Index::At(at));
        }
    }
    None
}

/// One file of the phone, read in parts for a player that jumps around in it. Shared: a clone is
/// the same file.
#[derive(Clone)]
pub struct StreamedFile(Arc<Inner>);

type OnReaders = Box<dyn Fn(usize) + Send + Sync>;

struct Inner {
    ask: AskPart,
    state: Mutex<State>,
    /// Something came, or nothing more will.
    news: Notify,
    /// A reader came or left, and how many there are: for whoever keeps the files.
    on_readers: Mutex<Option<OnReaders>>,
}

/// Bytes `next` to `last` of a file, as the player reads them. Dropping it stops what nobody else reads.
pub struct Body {
    file: StreamedFile,
    reader: u64,
    last: u64,
    over: bool,
}

/// What [`StreamedFile::read`] found.
pub enum Reading {
    /// Bytes up to and with [`Body::last`].
    Body(Body),
    PastEnd,
}

impl StreamedFile {
    pub fn new(ask: AskPart) -> Self {
        Self::with(ask, SEGMENT, KEEP)
    }

    fn with(ask: AskPart, segment: u64, keep: u64) -> Self {
        let state = Mutex::new(State::new(segment, keep));
        Self(Arc::new(Inner { ask, state, news: Notify::new(), on_readers: Mutex::default() }))
    }

    /// The whole file's size, once a read said so.
    pub fn size(&self) -> Option<u64> {
        lock(&self.0.state).size
    }

    /// The type the phone gave it; empty for none.
    pub fn mime(&self) -> String {
        lock(&self.0.state).mime.clone()
    }

    /// Why it can't be read any further.
    pub fn failed(&self) -> Option<String> {
        lock(&self.0.state).failed.clone()
    }

    /// Bytes from `first` to `last`, or to the end. The file's size and type are known once this resolves.
    pub async fn read(&self, first: u64, last: Option<u64>) -> Result<Reading, String> {
        if let Some(failed) = self.failed() {
            return Err(failed);
        }
        let reader = self.change(|state| state.enter(first));
        self.tell_readers();
        // Leaves when dropped, however this ends.
        let mut body = Body { file: self.clone(), reader, last: u64::MAX, over: false };
        let size = self.answered(first).await?;
        if first >= size {
            return Ok(Reading::PastEnd);
        }
        body.last = last.unwrap_or(u64::MAX).min(size - 1);
        Ok(Reading::Body(body))
    }

    /// Stops what is on its way and forgets the rest.
    pub fn close(&self) {
        self.change(|state| {
            state.fail("Closed");
            state.spans.clear();
        });
    }

    /// Changes the state, then does what that asks for: a cancelled part ends its sink at once,
    /// which comes back here, so not while the lock is held.
    fn change<T>(&self, change: impl FnOnce(&mut State) -> T) -> T {
        let (out, asks, cancels) = {
            let mut state = lock(&self.0.state);
            let out = change(&mut state);
            (out, std::mem::take(&mut state.asks), std::mem::take(&mut state.cancels))
        };
        for (id, offset, length) in asks {
            let file = self.clone();
            tokio::spawn(async move {
                let reply = (file.0.ask)(offset, length).await;
                file.replied(id, offset, reply);
            });
        }
        for feed in cancels {
            feed.cancel();
        }
        self.0.news.notify_waiters();
        out
    }

    fn replied(&self, id: u64, offset: u64, reply: Result<PartReply, String>) {
        let reply = match reply {
            Ok(reply) => reply,
            Err(error) => {
                return self.change(|state| {
                    state.error = Some(error);
                    state.ended(id, false);
                });
            }
        };
        if !self.change(|state| state.answered(id, offset, &reply)) {
            return;
        }
        let (file, ending) = (Arc::downgrade(&self.0), Arc::downgrade(&self.0));
        let of = |file: &Weak<Inner>| file.upgrade().map(StreamedFile);
        reply.feed.take(
            Box::new(move |chunk| {
                if let Some(file) = of(&file) {
                    file.change(|state| state.push(id, chunk));
                }
            }),
            Box::new(move |ok| {
                if let Some(file) = of(&ending) {
                    file.change(|state| state.ended(id, ok));
                }
            }),
        );
    }

    /// Waits for the first part of a file nothing is known of yet; its size.
    async fn answered(&self, at: u64) -> Result<u64, String> {
        let mut span = None;
        loop {
            let mut news = std::pin::pin!(self.0.news.notified());
            news.as_mut().enable();
            let known = self.change_quietly(|state| {
                if let Some(size) = state.size {
                    return Some(Ok(size));
                }
                if let Some(failed) = &state.failed {
                    return Some(Err(failed.clone()));
                }
                let id = *span.get_or_insert_with(|| state.covering(at).map_or(u64::MAX, |span| span.id));
                if id == u64::MAX {
                    span = Some(state.fetch(at));
                } else if !state.span(id).is_some_and(|span| span.coming) {
                    let error = state.error.clone().unwrap_or_else(|| BROKE_OFF.into());
                    // Asked for from further on, it may only have been past the end.
                    return Some(Err(if at > 0 { error } else { state.fail(&error) }));
                }
                None
            });
            match known {
                Some(known) => return known,
                None => news.await,
            }
        }
    }

    /// [`StreamedFile::change`] by a reader about to wait: it wakes others only when it changed something for them.
    fn change_quietly<T>(&self, change: impl FnOnce(&mut State) -> T) -> T {
        let mut state = lock(&self.0.state);
        let went = state.failed.is_none();
        let out = change(&mut state);
        let fails = went && state.failed.is_some();
        if state.asks.is_empty() && state.cancels.is_empty() && !fails {
            return out;
        }
        drop(state);
        self.change(|_| {});
        out
    }

    fn leave(&self, reader: u64) {
        let started = self.change(|state| state.leave(reader));
        if !started && let Ok(runtime) = tokio::runtime::Handle::try_current() {
            let file = Arc::downgrade(&self.0);
            runtime.spawn(async move {
                sleep(START_GRACE).await;
                if let Some(file) = file.upgrade() {
                    StreamedFile(file).change(State::sweep);
                }
            });
        }
        self.tell_readers();
    }

    fn tell_readers(&self) {
        let reading = lock(&self.0.state).readers.len();
        if let Some(tell) = &*lock(&self.0.on_readers) {
            tell(reading);
        }
    }
}

impl Body {
    /// The last byte it brings.
    pub fn last(&self) -> u64 {
        self.last
    }

    /// The next bytes, waiting for them; `None` at the end.
    pub async fn next(&mut self) -> Result<Option<Bytes>, String> {
        if self.over {
            return Ok(None);
        }
        let mut asked = 0;
        loop {
            let news = self.file.clone();
            let mut news = std::pin::pin!(news.0.news.notified());
            news.as_mut().enable();
            let (reader, last) = (self.reader, self.last);
            let step = self.file.change_quietly(|state| state.next(reader, last, &mut asked));
            match step {
                Ok(Some(chunk)) => {
                    self.over = lock(&self.file.0.state).readers.get(&reader).is_none_or(|at| *at > last);
                    if self.over {
                        self.file.leave(reader);
                    }
                    return Ok(Some(chunk));
                }
                Ok(None) => news.await,
                Err(error) => return Err(error),
            }
        }
    }
}

impl Drop for Body {
    fn drop(&mut self) {
        if !self.over {
            self.file.leave(self.reader);
        }
    }
}
