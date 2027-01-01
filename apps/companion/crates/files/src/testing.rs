//! What several tests need: a phone in memory that has files and takes them.

use std::collections::{BTreeMap, HashMap};
use std::convert::Infallible;
use std::path::Path;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_core::noise::KeyPair;
use calm_core::testing::FakePhone;
use calm_core::{Peer, PeerEvent, Refused, Side, Wire, initiate};
use calm_types::protocol::PhoneEntry;
use serde_json::json;
use tokio::io::{AsyncWriteExt, DuplexStream, duplex};
use tokio::sync::oneshot;
use tokio::task::JoinHandle;
use tokio::time::sleep;

use crate::savefolder::SaveFolder;
use crate::stop::Stop;
use crate::transfers::Transfers;
use crate::{Changed, lock};

/// A phone offering these features, and the computer's connection to it.
pub async fn connected(features: &[&str]) -> (FakePhone, Peer) {
    let phone = FakePhone::new("Pixel");
    phone.set_hello(json!({ "v": 1, "app": "1.0", "features": features }));
    let (near, far) = tokio::io::duplex(256 * 1024);
    let key = KeyPair::generate();
    let (computer, accepted) = tokio::join!(initiate(near, &key, |_, _| Ok::<_, Infallible>(b"{}".to_vec())), phone.accept(far));
    accepted.expect("the handshake works");
    let (peer, mut events) = Peer::start(computer.expect("the handshake works"), Side::Desktop);
    peer.send("hello", json!({ "v": 1, "app": "1.0", "features": features }));
    while !matches!(events.recv().await, Some(PeerEvent::Message(message)) if message.t == "hello") {}
    phone.next("hello").await;
    // Read on, as the engine does.
    tokio::spawn(async move { while events.recv().await.is_some() {} });
    (phone, peer)
}

pub fn unheard() -> Changed {
    Arc::new(|| {})
}

/// Looks until `done` holds, for what happens on other tasks.
pub async fn until(what: &str, done: impl Fn() -> bool) {
    for _ in 0..5000 {
        if done() {
            return;
        }
        sleep(Duration::from_millis(1)).await;
    }
    panic!("{what} never happened");
}

/// Long enough for anything still under way to show up.
pub async fn settle() {
    sleep(Duration::from_millis(30)).await;
}

/// A save folder of its own under `home`.
pub fn saves_in(home: &Path) -> Transfers {
    Transfers::new(SaveFolder::new(Some(home.join("Downloads")), home.into()), unheard(), unheard())
}

/// A phone file or folder; a file is as long as its path.
pub fn entry(path: &str, dir: bool) -> PhoneEntry {
    let size = if dir { 0 } else { path.len() as u64 };
    PhoneEntry { name: path.rsplit('/').next().unwrap().into(), path: path.into(), dir, size, modified: 1, mime: None, added: None }
}

/// The phone has these folders, each with the names in it. A file holds its own path. What is
/// `broken` can't be listed or read.
pub fn has_files(phone: &FakePhone, tree: &[(&str, &[&str])], broken: &[&str]) {
    let gone = |broken: &[String], path: &str| match broken.iter().any(|gone| gone == path) {
        true => Err(Refused { code: "failed".into(), msg: "gone".into() }),
        false => Ok(()),
    };
    let broken: Vec<String> = broken.iter().map(|path| (*path).into()).collect();
    let tree: HashMap<String, Vec<String>> =
        tree.iter().map(|(folder, names)| ((*folder).into(), names.iter().map(|name| (*name).into()).collect())).collect();
    let missing = broken.clone();
    phone.on("files.list", move |asked| {
        let path = asked.str("path").unwrap();
        gone(&missing, path)?;
        let inside = |name| format!("{path}/{name}");
        let entries: Vec<_> = tree[path].iter().map(inside).map(|path| entry(&path, tree.contains_key(&path))).collect();
        Ok(json!({ "path": path, "entries": entries }))
    });
    phone.on_file("files.get", move |asked| {
        let path = asked.str("path").unwrap();
        gone(&broken, path)?;
        Ok((json!({ "name": entry(path, false).name, "size": path.len(), "mime": "text/plain" }), path.into()))
    });
}

/// A phone file on its way, whose bytes come when the test says so.
pub struct Coming {
    bytes: DuplexStream,
    /// False once the computer cancelled it.
    went: JoinHandle<bool>,
}

impl Coming {
    /// From the phone at `peer`, with its stream.
    pub fn start(peer: &Peer) -> (u32, Self) {
        let stream = peer.alloc_stream();
        let (bytes, source) = duplex(64);
        let sending = peer.send_stream(stream, source, |_| {});
        (stream, Self { bytes, went: tokio::spawn(async { sending.await.unwrap() }) })
    }

    pub async fn give(&mut self, text: &str) {
        self.bytes.write_all(text.as_bytes()).await.unwrap();
    }

    pub async fn end_with(mut self, text: &str) {
        self.give(text).await;
        drop(self.bytes);
        assert!(self.went.await.unwrap());
    }

    /// The computer told the phone to stop.
    pub async fn cancelled(mut self) -> bool {
        // The phone finds out when it wants to send on.
        while !self.went.is_finished() {
            let _ = self.bytes.write_all(b"x").await;
            sleep(Duration::from_millis(1)).await;
        }
        !self.went.await.unwrap()
    }
}

/// The phone answers every ask for a file with one of 10 bytes, sent only as far as the test lets it.
pub fn holds_files(phone: &FakePhone) -> Arc<Mutex<Vec<Coming>>> {
    let held = Arc::new(Mutex::new(Vec::new()));
    let coming = held.clone();
    phone.on_call("files.get", move |call| {
        let path = call.request.str("path").unwrap().to_owned();
        let (stream, file) = Coming::start(&call.peer);
        call.ok(json!({ "stream": stream, "name": entry(&path, false).name, "size": 10, "mime": "text/plain" }));
        lock(&coming).push(file);
    });
    held
}

/// Stops as soon as the phone hears of a file with `t`, which it then collects: `None` once cut off.
pub fn stops_when(phone: &FakePhone, t: &str, stop: &Stop) -> oneshot::Receiver<Option<Vec<u8>>> {
    let ((tell, told), stop) = (oneshot::channel(), stop.clone());
    let mut tell = Some(tell);
    phone.on_call(t, move |call| {
        stop.stop();
        let (bytes, tell) = (call.collect(), tell.take());
        tokio::spawn(async move { tell.unwrap().send(bytes.await) });
    });
    told
}

/// The files the phone took, by path; one that was cut off is not among them.
pub type Took = Arc<Mutex<BTreeMap<String, Vec<u8>>>>;

/// The phone takes files and makes folders where nothing is at the path yet, and moves what
/// replaces something. `there` is already on it.
pub fn takes_files(phone: &FakePhone, there: &[&str]) -> Took {
    let took: Took = Arc::new(Mutex::new(there.iter().map(|path| ((*path).to_owned(), b"old".to_vec())).collect()));
    let made = took.clone();
    phone.on("files.mkdir", move |asked| {
        let path = format!("{}/{}", asked.str("path").unwrap(), asked.str("name").unwrap());
        if lock(&made).contains_key(&path) {
            return Err(Refused { code: "busy".into(), msg: "taken".into() });
        }
        lock(&made).insert(path.clone(), Vec::new());
        Ok(json!({ "entry": entry(&path, true) }))
    });
    phone.on("files.replace", |asked| Ok(json!({ "entry": entry(asked.str("path").unwrap(), false) })));
    let files = took.clone();
    phone.on_call("files.put", move |call| {
        let (bytes, files) = (call.collect(), files.clone());
        tokio::spawn(async move {
            let Some(bytes) = bytes.await else { return };
            let wanted = format!("{}/{}", call.request.str("path").unwrap(), call.request.str("name").unwrap());
            let path = {
                let mut files = lock(&files);
                let free = |path: &String| !files.contains_key(path);
                let path = std::iter::once(wanted.clone()).chain((1..).map(|i| format!("{wanted} ({i})"))).find(free).unwrap();
                files.insert(path.clone(), bytes);
                path
            };
            call.ok(json!({ "entry": entry(&path, false) }));
        });
    });
    took
}

/// Everything of type `t` the phone heard and was not asked about yet.
pub async fn all_of(phone: &FakePhone, t: &str) -> Vec<Wire> {
    let mut all = Vec::new();
    while phone.waiting(t) > 0 {
        all.push(phone.next(t).await);
    }
    all
}

/// The names in a folder, sorted.
pub fn names_in(folder: &Path) -> Vec<String> {
    let mut names: Vec<_> =
        std::fs::read_dir(folder).into_iter().flatten().map(|at| at.unwrap().file_name().into_string().unwrap()).collect();
    names.sort();
    names
}

pub fn text_in(path: impl AsRef<Path>) -> String {
    std::fs::read_to_string(path).unwrap()
}
