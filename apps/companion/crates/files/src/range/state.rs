use std::collections::HashMap;
use std::sync::Arc;

use bytes::Bytes;
use calm_types::Millis;

use super::parts::{Feed, PartReply};
use super::{ASK_AHEAD, BROKE_OFF, Mp4Index, mp4_index};

/// The player reads in blocks of this size, from their starts.
const BLOCK: u64 = 32 * 1024;

/// One part of the file, on its way or here.
pub(super) struct Span {
    pub id: u64,
    offset: u64,
    length: u64,
    got: u64,
    pub coming: bool,
    feed: Option<Arc<dyn Feed>>,
    /// Each with where in the file it starts.
    chunks: Vec<(u64, Bytes)>,
}

impl Span {
    fn end(&self) -> u64 {
        self.offset + self.length
    }

    /// Nothing more comes: the part is as long as what did.
    fn finish(&mut self) {
        if self.coming {
            self.coming = false;
            self.length = self.got;
        }
    }

    /// The bytes here from `at` on, up to the end of the chunk they came in.
    fn from(&self, at: u64) -> Option<Bytes> {
        let (start, bytes) = &self.chunks[self.chunks.partition_point(|(start, _)| *start <= at).checked_sub(1)?];
        let skip = (at - start) as usize;
        (skip < bytes.len()).then(|| bytes.slice(skip..))
    }
}

/// What is known of a file, what of it is here, and who reads where.
pub(super) struct State {
    pub size: Option<u64>,
    pub mime: String,
    modified: Option<Millis>,
    pub failed: Option<String>,
    /// Why the phone did not send the last part it refused.
    pub error: Option<String>,
    looked_for_index: bool,
    pub spans: Vec<Span>,
    /// Where each reader is.
    pub readers: HashMap<u64, u64>,
    /// Past the player's first hops, so what nobody reads stops at once.
    started: bool,
    next_id: u64,
    segment: u64,
    keep: u64,
    /// Parts to ask the phone for once the lock is let go: id, offset, length.
    pub asks: Vec<(u64, u64, u64)>,
    /// Parts to stop then.
    pub cancels: Vec<Arc<dyn Feed>>,
}

impl State {
    pub fn new(segment: u64, keep: u64) -> Self {
        Self {
            size: None,
            mime: String::new(),
            modified: None,
            failed: None,
            error: None,
            looked_for_index: false,
            spans: Vec::new(),
            readers: HashMap::new(),
            started: false,
            next_id: 0,
            segment,
            keep,
            asks: Vec::new(),
            cancels: Vec::new(),
        }
    }

    fn id(&mut self) -> u64 {
        self.next_id += 1;
        self.next_id
    }

    pub fn span(&self, id: u64) -> Option<&Span> {
        self.spans.iter().find(|span| span.id == id)
    }

    fn span_mut(&mut self, id: u64) -> Option<&mut Span> {
        self.spans.iter_mut().find(|span| span.id == id)
    }

    pub fn covering(&self, at: u64) -> Option<&Span> {
        self.spans.iter().find(|span| (span.offset..span.end()).contains(&at))
    }

    /// The next bytes for a reader; `None` while they are still to come.
    pub fn next(&mut self, reader: u64, last: u64, asked: &mut u32) -> Result<Option<Bytes>, String> {
        if let Some(failed) = &self.failed {
            return Err(failed.clone());
        }
        let at = self.readers[&reader];
        if self.covering(at).is_none() {
            *asked += 1;
            // A part that broke off is asked for again from where it did, unless that brings nothing either.
            if *asked > 2 {
                let error = self.error.clone().unwrap_or_else(|| BROKE_OFF.into());
                return Err(self.fail(&error));
            }
            self.fetch(at);
        }
        self.fetch_ahead(at, last);
        let Some(mut chunk) = self.covering(at).and_then(|span| span.from(at)) else { return Ok(None) };
        chunk.truncate(usize::try_from(last - at + 1).unwrap_or(usize::MAX));
        self.readers.insert(reader, at + chunk.len() as u64);
        Ok(Some(chunk))
    }

    /// Asks for the part after what is here or coming from `at` on, once little of that is still to come.
    fn fetch_ahead(&mut self, at: u64, last: u64) {
        let mut end = at;
        let mut still = None;
        while let Some(span) = self.covering(end) {
            end = span.end();
            still = Some(if span.coming { span.length - span.got } else { 0 });
        }
        let Some(still) = still else { return };
        if self.size.is_some() && end <= last && end - at <= self.segment && still <= ASK_AHEAD {
            self.fetch(end);
        }
    }

    /// Asks for a part from `offset` on, up to what is already here.
    pub fn fetch(&mut self, offset: u64) -> u64 {
        let near = self.spans.iter().map(|span| span.offset).filter(|at| *at > offset).min();
        let end = near.unwrap_or(u64::MAX).min(self.size.unwrap_or(u64::MAX));
        let length = self.segment.min(end.saturating_sub(offset));
        let id = self.id();
        self.spans.push(Span { id, offset, length, got: 0, coming: true, feed: None, chunks: Vec::new() });
        self.asks.push((id, offset, length));
        id
    }

    /// The phone sends part `id`. False when nobody takes it any more.
    pub fn answered(&mut self, id: u64, offset: u64, reply: &PartReply) -> bool {
        if !self.span(id).is_some_and(|span| span.coming) {
            self.cancels.push(reply.feed.clone());
            return false;
        }
        let length = reply.length.unwrap_or(reply.size);
        let wrong = if reply.offset.unwrap_or(0) != offset || length == 0 {
            Some("The phone sent another part")
        } else if self.size.is_some_and(|size| size != reply.size || self.modified != reply.modified) {
            Some("The file changed on the phone")
        } else {
            None
        };
        if let Some(wrong) = wrong {
            self.cancels.push(reply.feed.clone());
            self.fail(wrong);
            return false;
        }
        self.error = None;
        self.size = Some(reply.size);
        self.modified = reply.modified;
        if !reply.mime.is_empty() {
            self.mime.clone_from(&reply.mime);
        }
        if let Some(span) = self.span_mut(id) {
            span.length = length;
            span.feed = Some(reply.feed.clone());
        }
        true
    }

    pub fn push(&mut self, id: u64, mut chunk: Bytes) {
        let Some(span) = self.span_mut(id).filter(|span| span.coming) else { return };
        chunk.truncate(usize::try_from(span.length - span.got).unwrap_or(usize::MAX));
        if chunk.is_empty() {
            return;
        }
        let at = span.offset + span.got;
        span.got += chunk.len() as u64;
        let end = span.end();
        if at == 0 && !self.looked_for_index {
            let found = mp4_index(&chunk, self.size.unwrap_or(0));
            self.look_for_index(found, end);
        }
        if let Some(span) = self.span_mut(id) {
            span.chunks.push((at, chunk));
        }
    }

    /// A camera's video has its index at the end, and the player goes there next: asked for as soon
    /// as the first bytes, in a part up to `end`, say so.
    fn look_for_index(&mut self, found: Option<Mp4Index>, end: u64) {
        self.looked_for_index = true;
        match found {
            Some(Mp4Index::Front) => self.started = true,
            Some(Mp4Index::At(at)) => {
                let at = at / BLOCK * BLOCK;
                if at >= end && self.covering(at).is_none() {
                    self.fetch(at);
                }
            }
            None => {}
        }
    }

    pub fn ended(&mut self, id: u64, ok: bool) {
        if let Some(span) = self.span_mut(id) {
            // All of it came, yet not as it was sent: not kept, so whoever needs it asks again.
            let wrong = !ok && span.coming && span.got == span.length;
            span.finish();
            if span.length == 0 || wrong {
                self.spans.retain(|span| span.id != id);
            }
        }
        self.trim();
    }

    /// It can't be read on: every reader ends, and so does asking. The first reason stays.
    pub fn fail(&mut self, error: &str) -> String {
        let error = self.failed.get_or_insert_with(|| error.to_owned()).clone();
        self.asks.clear();
        self.stop_spans(|_| true);
        error
    }

    /// Stops the parts on their way that fit.
    fn stop_spans(&mut self, fits: impl Fn(&Span) -> bool) {
        for span in self.spans.iter_mut().filter(|span| span.coming && fits(span)) {
            span.finish();
            self.cancels.extend(span.feed.take());
        }
        self.spans.retain(|span| span.coming || span.length > 0);
    }

    pub fn enter(&mut self, at: u64) -> u64 {
        // A jump somewhere new, not one of the player's first hops.
        if self.size.is_some() && self.covering(at).is_none() {
            self.started = true;
        }
        let reader = self.id();
        self.readers.insert(reader, at);
        if self.started {
            self.sweep();
        }
        reader
    }

    /// Whether what nobody reads any more was stopped at once.
    pub fn leave(&mut self, reader: u64) -> bool {
        self.readers.remove(&reader);
        if self.started {
            self.sweep();
        }
        self.started
    }

    /// Stops the parts on their way that nobody reads, so they don't hold up the ones the player waits for.
    pub fn sweep(&mut self) {
        let (readers, segment) = (std::mem::take(&mut self.readers), self.segment);
        self.stop_spans(|span| !wanted(span, &readers, segment));
        self.readers = readers;
    }

    /// Forgets the parts furthest from where the player reads once there are too many bytes.
    fn trim(&mut self) {
        let mut held: u64 = self.spans.iter().map(|span| span.got).sum();
        if held <= self.keep {
            return;
        }
        let far = |span: &Span| self.readers.values().map(|at| span.offset.abs_diff(*at)).min().unwrap_or(u64::MAX);
        let spare = self.spans.iter().filter(|span| !span.coming && !wanted(span, &self.readers, self.segment));
        let mut spare: Vec<_> = spare.map(|span| (far(span), span.id, span.got)).collect();
        spare.sort_by_key(|(far, ..)| std::cmp::Reverse(*far));
        for (_, id, got) in spare {
            if held <= self.keep {
                return;
            }
            held -= got;
            self.spans.retain(|span| span.id != id);
        }
    }
}

fn wanted(span: &Span, readers: &HashMap<u64, u64>, segment: u64) -> bool {
    readers.values().any(|at| span.end() > *at && span.offset <= at + segment)
}
