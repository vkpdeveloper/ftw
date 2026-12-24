//! Fewer bytes for JSON replies (docs/companion-protocol.md, "Lean replies"). Both need the other
//! side's hello to list them first.
//!
//! `same`: a list asked again comes back as `same: true` when it did not change. The asking side
//! sends `have` with the `hash` of the reply it holds; the answering side hashes its reply and
//! leaves the data out when they match.
//!
//! `zjson`: a JSON message over [`MIN_DEFLATE`] bytes goes raw-DEFLATE compressed when that makes
//! it smaller.

use std::collections::HashMap;
use std::io::Write;
use std::sync::{Arc, Mutex};

use flate2::write::DeflateEncoder;
use flate2::{Compression, Decompress, FlushDecompress, Status};
use serde_json::{Map, Value, json};

use crate::hex;
use crate::lock;
use crate::noise::sha256;
use crate::wire::Wire;

/// Requests whose reply carries a `hash` and may come back as `same`. contacts.list has its own `rev`.
const SAME_REQUESTS: [&str; 11] = [
    "notif.list",
    "sms.threads",
    "sms.messages",
    "contacts.search",
    "calllog.list",
    "photos.recent",
    "files.list",
    "apps.list",
    "sync.list",
    "screentime.days",
    "chats.list",
];

/// Smaller bodies are sent as they are: deflate gains little there.
pub const MIN_DEFLATE: usize = 1024;

/// The first 16 hex digits of SHA-256 of the reply's data as JSON (without t, re and hash). Only
/// the side that made a hash compares it, so the order of keys is that side's own affair.
pub fn reply_hash(data: &Map<String, Value>) -> String {
    let json = serde_json::to_vec(data).expect("JSON values always serialize");
    hex::encode(&sha256(&[&json])[..8])
}

/// The reply to send for `request` with `data` when the other side listed `same`: `{ same: true }`
/// when its `have` matches, otherwise the data with its `hash`. The data comes back as it was when
/// the request is not one of these or the data announces a stream.
pub(crate) fn same_reply(request: &Wire, mut data: Map<String, Value>) -> Map<String, Value> {
    if !SAME_REQUESTS.contains(&request.t.as_str()) || data.contains_key("stream") {
        return data;
    }
    let hash = reply_hash(&data);
    if request.str("have") == Some(&hash) {
        return Map::from_iter([("same".into(), json!(true))]);
    }
    data.insert("hash".into(), hash.into());
    data
}

/// `body` raw-DEFLATE compressed, or `None` when it is short or does not get smaller.
pub(crate) fn deflate_body(body: &[u8]) -> Option<Vec<u8>> {
    if body.len() < MIN_DEFLATE {
        return None;
    }
    let mut encoder = DeflateEncoder::new(Vec::with_capacity(body.len() / 2), Compression::default());
    encoder.write_all(body).ok()?;
    encoder.finish().ok().filter(|packed| packed.len() < body.len())
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum InflateError {
    TooLong,
    Broken,
}

/// Inflates a compressed body, refusing to grow past `max` bytes.
pub(crate) fn inflate_body(packed: &[u8], max: usize) -> Result<Vec<u8>, InflateError> {
    let mut inflate = Decompress::new(false);
    let mut out = Vec::with_capacity((packed.len() * 4).max(1024).min(max + 1));
    loop {
        let rest = &packed[inflate.total_in() as usize..];
        let before = (rest.len(), out.len());
        let status = inflate.decompress_vec(rest, &mut out, FlushDecompress::None).map_err(|_| InflateError::Broken)?;
        if out.len() > max {
            return Err(InflateError::TooLong);
        }
        if status == Status::StreamEnd {
            return Ok(out);
        }
        if out.len() == out.capacity() {
            out.reserve(out.len().min(max + 1 - out.len()));
        } else if before == (packed.len() - inflate.total_in() as usize, out.len()) {
            // Room left and nothing moved: it was cut short.
            return Err(InflateError::Broken);
        }
    }
}

/// JSON with object keys sorted, so the same params always make the same key.
pub fn stable_json(value: &Value) -> String {
    let join = |parts: Vec<String>| parts.join(",");
    match value {
        Value::Array(items) => format!("[{}]", join(items.iter().map(stable_json).collect())),
        Value::Object(fields) => {
            let mut fields: Vec<_> = fields.iter().collect();
            fields.sort_by_key(|(key, _)| *key);
            let field = |(key, value): (&String, &Value)| format!("{}:{}", json!(key), stable_json(value));
            format!("{{{}}}", join(fields.into_iter().map(field).collect()))
        }
        plain => plain.to_string(),
    }
}

#[derive(Clone)]
pub(crate) struct HeldReply {
    pub hash: String,
    /// The reply as JSON: a parsed one takes several times the memory.
    pub json: Arc<str>,
}

#[derive(Default)]
struct Held {
    replies: HashMap<String, (HeldReply, u64)>,
    bytes: usize,
    /// Counts uses, so the one used longest ago is the lowest.
    uses: u64,
}

/// The last reply with a `hash` to each request (type and params), for one phone across its
/// connections. The ones used longest ago go first past the limits. Clones share what is kept.
#[derive(Clone)]
pub struct ReplyCache {
    held: Arc<Mutex<Held>>,
    max_entries: usize,
    max_bytes: usize,
}

impl Default for ReplyCache {
    fn default() -> Self {
        Self::new(64, 8 * 1024 * 1024)
    }
}

impl ReplyCache {
    pub fn new(max_entries: usize, max_bytes: usize) -> Self {
        Self { held: Arc::default(), max_entries, max_bytes }
    }

    pub(crate) fn key(request: &Wire) -> String {
        format!("{} {}", request.t, stable_json(&Value::Object(request.fields.clone())))
    }

    pub fn len(&self) -> usize {
        lock(&self.held).replies.len()
    }

    pub fn is_empty(&self) -> bool {
        self.len() == 0
    }

    pub(crate) fn get(&self, key: &str) -> Option<HeldReply> {
        let mut held = lock(&self.held);
        held.uses += 1;
        let now = held.uses;
        let (reply, used) = held.replies.get_mut(key)?;
        *used = now;
        Some(reply.clone())
    }

    pub(crate) fn set(&self, key: String, hash: String, reply: &Map<String, Value>) {
        let json = serde_json::to_string(reply).expect("JSON values always serialize");
        let mut held = lock(&self.held);
        if let Some((old, _)) = held.replies.remove(&key) {
            held.bytes -= old.json.len();
        }
        if json.len() > self.max_bytes {
            return;
        }
        held.uses += 1;
        held.bytes += json.len();
        let used = held.uses;
        held.replies.insert(key, (HeldReply { hash, json: json.into() }, used));
        while held.replies.len() > self.max_entries || held.bytes > self.max_bytes {
            let Some(oldest) = held.replies.iter().min_by_key(|(_, (_, used))| *used).map(|(key, _)| key.clone()) else { return };
            if let Some((old, _)) = held.replies.remove(&oldest) {
                held.bytes -= old.json.len();
            }
        }
    }

    pub fn clear(&self) {
        *lock(&self.held) = Held::default();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn fields(value: Value) -> Map<String, Value> {
        serde_json::from_value(value).unwrap()
    }

    #[test]
    fn only_bodies_that_get_smaller_are_compressed() {
        assert_eq!(deflate_body(&[97; MIN_DEFLATE - 1]), None);
        let random: Vec<u8> = (0..64u8).flat_map(|i| sha256(&[&[i]])).collect();
        assert_eq!(deflate_body(&random), None);
        assert!(deflate_body(&[97; MIN_DEFLATE]).unwrap().len() < 100);
    }

    #[test]
    fn inflating_stops_at_the_limit_and_refuses_broken_bytes() {
        let packed = deflate_body(&[32; 100_000]).unwrap();
        assert_eq!(inflate_body(&packed, 100_000).unwrap().len(), 100_000);
        assert_eq!(inflate_body(&packed, 99_999), Err(InflateError::TooLong));
        assert_eq!(inflate_body(&packed[..packed.len() / 2], 200_000), Err(InflateError::Broken));
        assert_eq!(inflate_body(&[1, 2, 3, 4, 5], 100), Err(InflateError::Broken));
        assert_eq!(inflate_body(&[], 100), Err(InflateError::Broken));
    }

    #[test]
    fn keys_sort_and_streams_are_never_the_same() {
        assert_eq!(stable_json(&json!({ "b": [1, { "d": 1, "c": 2 }], "a": null })), r#"{"a":null,"b":[1,{"c":2,"d":1}]}"#);
        for (t, data) in
            [("photos.recent", json!({ "stream": 2 })), ("photos.get", json!({ "size": 1 })), ("contacts.list", json!({ "rev": "r1" }))]
        {
            assert_eq!(same_reply(&Wire::new(t, ()), fields(data.clone())), fields(data));
        }
    }

    #[test]
    fn the_cache_drops_what_was_used_longest_ago() {
        let cache = ReplyCache::new(3, 1000);
        let hash = |key: &str| cache.get(key).map(|held| held.hash);
        for key in ["a", "b", "c"] {
            cache.set(key.into(), key.into(), &fields(json!({ "k": key })));
        }
        cache.get("a");
        cache.set("d".into(), "d".into(), &fields(json!({ "k": "d" })));
        assert_eq!((cache.len(), hash("b"), hash("a"), hash("d")), (3, None, Some("a".into()), Some("d".into())));
    }

    #[test]
    fn the_cache_keeps_to_its_bytes_and_never_one_reply_bigger_than_that() {
        let cache = ReplyCache::new(64, 100);
        let set = |key: &str, hash: &str, size: usize| cache.set(key.into(), hash.into(), &fields(json!({ "x": "y".repeat(size) })));
        for key in ["a", "b", "c"] {
            set(key, key, 40);
        }
        assert!(cache.get("a").is_none());
        set("big", "big", 200);
        assert!(cache.get("big").is_none());
        assert_eq!(cache.len(), 2);
        set("b", "b2", 1);
        assert_eq!(cache.get("b").unwrap().hash, "b2");
    }
}
