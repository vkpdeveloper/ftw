//! Stand-ins for the phone, the host and this computer's tools. Nothing here touches the real ones.
// Tests that run tools, which are shell scripts here, are left out on Windows.
#![cfg_attr(windows, allow(dead_code))]

use std::collections::BTreeMap;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, Weak};
use std::time::Duration;

use calm_types::bridge::{Outcome, Refused};
use calm_types::protocol::Feature;
use serde_json::{Value, json};

use crate::computer::{MacRecordAccess, SoundHost};
use crate::phone::{Boxed, Link, Phone, PhoneLink, PhonePeer, StreamTo};
#[cfg(unix)]
use crate::vcam::feed::{Chroma, Frame};
use crate::vcam::feed::{FrameSink, FrameSource};
use crate::{lock, random_hex};

/// A folder of its own for one test, gone when dropped.
pub struct Scratch(PathBuf);

impl Scratch {
    pub fn new() -> Self {
        let dir = std::env::temp_dir().join(format!("calm-devices-{}", random_hex::<8>()));
        std::fs::create_dir_all(&dir).unwrap();
        Self(dir)
    }

    /// Writes `text` under `name`, with the folders it needs.
    pub fn put(&self, name: &str, text: impl AsRef<[u8]>) -> PathBuf {
        let path = self.0.join(name);
        std::fs::create_dir_all(path.parent().unwrap()).unwrap();
        std::fs::write(&path, text).unwrap();
        path
    }

    /// A shell script that stands in for a tool. `$root` is this folder; its arguments go to `log`.
    pub fn tool(&self, name: &str, script: &str) {
        self.put(&format!("tools/{name}"), format!("root=\"{}\"\necho \"{name} $*\" >> \"$root/log\"\n{script}\n", self.0.display()));
    }

    /// The tools run so far, with their arguments.
    pub fn log(&self) -> Vec<String> {
        std::fs::read_to_string(self.0.join("log")).unwrap_or_default().lines().map(str::to_owned).collect()
    }
}

impl std::ops::Deref for Scratch {
    type Target = Path;
    fn deref(&self) -> &Path {
        &self.0
    }
}

impl Drop for Scratch {
    fn drop(&mut self) {
        let _ = std::fs::remove_dir_all(&self.0);
    }
}

/// Waits for something another task or process does.
pub async fn until(what: &str, mut done: impl FnMut() -> bool) {
    for _ in 0..500 {
        if done() {
            return;
        }
        tokio::time::sleep(Duration::from_millis(10)).await;
    }
    panic!("never happened: {what}");
}

#[derive(Default)]
pub struct FakePeer {
    id: u64,
    /// What the phone answers, by request name.
    pub answers: Mutex<BTreeMap<&'static str, Result<Value, Refused>>>,
    /// Requests, replies and messages, in order.
    pub said: Mutex<Vec<Value>>,
    pub streams: Mutex<BTreeMap<u32, StreamTo>>,
    pub sound: Mutex<Vec<u8>>,
    pub pending: Mutex<usize>,
}

impl FakePeer {
    pub fn new(id: u64) -> Arc<Self> {
        Arc::new(Self { id, ..Self::default() })
    }

    pub fn answer(&self, t: &'static str, answer: Value) {
        lock(&self.answers).insert(t, Ok(answer));
    }

    pub fn refuse(&self, t: &'static str, msg: &str) {
        lock(&self.answers).insert(t, Err(Refused { code: "refused".into(), msg: msg.into() }));
    }

    pub fn heard(&self) -> Vec<Value> {
        lock(&self.said).clone()
    }

    pub fn heard_t(&self, t: &str) -> bool {
        lock(&self.said).iter().any(|m| m["t"] == t)
    }

    /// Bytes from the phone on a stream it announced.
    pub fn feed(&self, stream: u32, bytes: &[u8]) {
        if let Some(to) = lock(&self.streams).get_mut(&stream) {
            (to.data)(bytes);
        }
    }

    pub fn end(&self, stream: u32, ok: bool) {
        let to = lock(&self.streams).remove(&stream);
        if let Some(to) = to {
            (to.end)(ok);
        }
    }
}

impl PhonePeer for FakePeer {
    fn connection(&self) -> u64 {
        self.id
    }
    fn request(&self, t: &'static str, params: Value, _: Duration) -> Boxed<Result<Value, Refused>> {
        lock(&self.said).push(json!({ "t": t, "params": params }));
        let answer = lock(&self.answers).get(t).cloned().unwrap_or_else(|| Ok(json!({})));
        Box::pin(async move { answer })
    }
    fn send(&self, t: &'static str) {
        lock(&self.said).push(json!({ "t": t }));
    }
    fn reply(&self, id: i64, fields: Value) {
        lock(&self.said).push(json!({ "re": id, "fields": fields }));
    }
    fn reply_error(&self, id: i64, code: &str, msg: &str) {
        lock(&self.said).push(json!({ "re": id, "code": code, "msg": msg }));
    }
    fn accept_stream(&self, stream: u32, to: StreamTo, _: Option<usize>) {
        lock(&self.streams).insert(stream, to);
    }
    fn cancel_incoming(&self, stream: u32) {
        self.end(stream, false);
    }
    fn cancel_outgoing(&self, stream: u32) {
        lock(&self.said).push(json!({ "t": "stream.cancel", "stream": stream }));
    }
    fn alloc_stream(&self) -> u32 {
        9
    }
    fn send_raw_chunk(&self, _: u32, bytes: &[u8]) {
        lock(&self.sound).extend_from_slice(bytes);
    }
    fn pending_bytes(&self) -> usize {
        *lock(&self.pending)
    }
}

pub struct FakeLink {
    pub peer: Mutex<Option<Phone>>,
    pub features: Vec<Feature>,
}

impl FakeLink {
    pub fn of(peer: &Arc<FakePeer>, features: &[Feature]) -> Link {
        Arc::new(Self { peer: Mutex::new(Some(peer.clone())), features: features.to_vec() })
    }
}

impl PhoneLink for FakeLink {
    fn name(&self) -> String {
        "Nord 6".to_owned()
    }
    fn peer(&self) -> Option<Phone> {
        lock(&self.peer).clone()
    }
    fn has(&self, feature: Feature) -> bool {
        self.features.contains(&feature)
    }
}

pub struct FakeSoundHost {
    pub notices: Mutex<Vec<String>>,
    pub admin: Mutex<Vec<Vec<String>>>,
    pub opened: Mutex<Vec<String>>,
    pub access: Mutex<MacRecordAccess>,
}

impl FakeSoundHost {
    pub fn new() -> Arc<Self> {
        Arc::new(Self {
            notices: Mutex::default(),
            admin: Mutex::default(),
            opened: Mutex::default(),
            access: Mutex::new(MacRecordAccess::Granted),
        })
    }
}

impl SoundHost for FakeSoundHost {
    fn changed(&self) {}
    fn notice(&self, title: &str, body: &str) {
        lock(&self.notices).push(format!("{title}: {body}"));
    }
    fn as_admin(&self, args: Vec<String>) -> Boxed<Outcome> {
        lock(&self.admin).push(args);
        Box::pin(async { Outcome { ok: true, message: "Done".to_owned() } })
    }
    fn record_access(&self) -> MacRecordAccess {
        *lock(&self.access)
    }
    fn ask_record_access(&self) -> Boxed<bool> {
        Box::pin(async { false })
    }
    fn open_url(&self, url: &str) {
        lock(&self.opened).push(url.to_owned());
    }
}

#[derive(Clone, Debug)]
pub struct Got {
    /// How many requests came before it.
    pub seen: usize,
    pub path: String,
    pub body: Vec<u8>,
}

/// A small web server on loopback.
pub struct Server {
    pub url: String,
    got: Arc<Mutex<Vec<Got>>>,
}

impl Server {
    pub fn start(answer: impl Fn(&Got) -> (u16, Vec<u8>) + Send + 'static) -> Self {
        use std::io::{BufRead, BufReader, Read, Write};
        let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let url = format!("http://{}", listener.local_addr().unwrap());
        let got = Arc::new(Mutex::new(Vec::new()));
        let seen = got.clone();
        std::thread::spawn(move || {
            for stream in listener.incoming() {
                let mut stream = stream.unwrap();
                let mut reader = BufReader::new(stream.try_clone().unwrap());
                let mut first = String::new();
                reader.read_line(&mut first).unwrap();
                let mut length = 0;
                loop {
                    let mut line = String::new();
                    reader.read_line(&mut line).unwrap();
                    if line.trim().is_empty() {
                        break;
                    }
                    if let Some(n) = line.to_ascii_lowercase().strip_prefix("content-length:") {
                        length = n.trim().parse().unwrap();
                    }
                }
                let mut body = vec![0; length];
                reader.read_exact(&mut body).unwrap();
                let path = first.split(' ').nth(1).unwrap_or_default().to_owned();
                let request = Got { seen: lock(&seen).len(), path, body };
                let (status, answer) = answer(&request);
                lock(&seen).push(request);
                let head = format!("HTTP/1.1 {status} x\r\ncontent-length: {}\r\nconnection: close\r\n\r\n", answer.len());
                let _ = stream.write_all(head.as_bytes()).and_then(|()| stream.write_all(&answer));
            }
        });
        Self { url, got }
    }

    pub fn requests(&self) -> Vec<Got> {
        lock(&self.got).clone()
    }
}

/// Frames as the test sends them.
#[derive(Default)]
pub struct FakeFrames(pub Arc<Mutex<Option<Arc<Mutex<FrameSink>>>>>);

struct Guard(Weak<Mutex<Option<Arc<Mutex<FrameSink>>>>>);

impl Drop for Guard {
    fn drop(&mut self) {
        if let Some(slot) = self.0.upgrade() {
            lock(&slot).take();
        }
    }
}

impl FrameSource for FakeFrames {
    fn watch(&self, to: FrameSink) -> Box<dyn Send> {
        *lock(&self.0) = Some(Arc::new(Mutex::new(to)));
        Box::new(Guard(Arc::downgrade(&self.0)))
    }
}

#[cfg(unix)]
impl FakeFrames {
    pub fn watched(&self) -> bool {
        lock(&self.0).is_some()
    }

    /// A 4x2 NV12 frame filled with `fill`, with two bytes of padding a row.
    pub fn send(&self, fill: u8) {
        let to = lock(&self.0).clone();
        if let Some(to) = to {
            let row = [fill, fill, fill, fill, 0, 0];
            let y = [row, row].concat();
            (lock(&to))(&Frame { width: 4, height: 2, y: &y, y_stride: 6, chroma: Chroma::Interleaved { uv: &row, stride: 6 } });
        }
    }
}
