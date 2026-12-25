//! This crate against the TypeScript peer the Electron app and its fake phone use.

use std::error::Error;
use std::net::TcpListener as StdListener;
use std::path::PathBuf;
use std::process::Stdio;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_core::noise::{KeyPair, fingerprint};
use calm_core::{AcceptOptions, Peer, PeerEvent, PeerEvents, ReplyCache, Side, Wire, initiate, sink};
use calm_types::protocol::Feature;
use calm_types::requests::{NotifList, SmsThreads};
use serde_json::json;
use tokio::io::{AsyncBufReadExt, BufReader};
use tokio::net::TcpStream;
use tokio::process::{Child, Command};
use tokio::sync::oneshot;
use tokio::time::{sleep, timeout};

type Result<T> = std::result::Result<T, Box<dyn Error>>;

async fn dial(port: u16, key: &KeyPair, mode: &str) -> Result<(Peer, PeerEvents)> {
    let mut tries = 0;
    let socket = loop {
        match TcpStream::connect(("127.0.0.1", port)).await {
            Ok(socket) => break socket,
            Err(error) if tries == 100 => return Err(error.into()),
            Err(_) => tries += 1,
        }
        sleep(Duration::from_millis(100)).await;
    };
    let session = initiate(socket, key, |said, _| {
        let said = Wire::from_json(&[br#"{"t":"","#, &said[1..]].concat()).ok_or("no name")?;
        assert_eq!(said.str("name"), Some("Fake Pixel"));
        Ok::<_, &str>(json!({ "name": "Interop", "platform": "linux", "mode": mode }).to_string().into_bytes())
    })
    .await?;
    Ok(Peer::start(session, Side::Desktop))
}

/// The next message of type `t`; others are passed over.
async fn next(events: &mut PeerEvents, t: &str) -> Result<Wire> {
    let wait = async {
        loop {
            match events.recv().await {
                Some(PeerEvent::Message(message)) if message.t == t => return Ok(message),
                Some(PeerEvent::Closed(reason)) => return Err(format!("closed while waiting for {t}: {reason:?}").into()),
                None => return Err("closed".into()),
                Some(_) => {}
            }
        }
    };
    timeout(Duration::from_secs(10), wait).await?
}

fn start(port: u16, dir: &std::path::Path) -> Result<Child> {
    let script = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../../../desktop/scripts/fake-phone.ts");
    let phone = Command::new("bun")
        .arg(script.canonicalize()?)
        .args(["--port", &port.to_string(), "--name", "Fake Pixel"])
        // Only on loopback, and not advertised on the network.
        .args(["--host", "127.0.0.1"])
        .arg("--dir")
        .arg(dir.join("phone"))
        .arg("--storage")
        .arg(dir.join("storage"))
        .env("TMPDIR", dir)
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .kill_on_drop(true)
        .spawn()?;
    Ok(phone)
}

/// Needs bun on the PATH and `bun install` done in apps/desktop. From apps/companion:
/// `cargo test -p calm-core --test interop -- --ignored --nocapture`
#[tokio::test]
#[ignore = "starts the TypeScript fake phone with bun"]
async fn pairs_asks_and_receives_a_file_from_the_typescript_peer() -> Result<()> {
    let dir = std::env::temp_dir().join(format!("calm-core-interop-{}", std::process::id()));
    std::fs::create_dir_all(&dir)?;
    let port = StdListener::bind("127.0.0.1:0")?.local_addr()?.port();
    let mut phone = start(port, &dir)?;
    let mut lines = BufReader::new(phone.stdout.take().ok_or("no output")?).lines();
    let printing = tokio::spawn(async move {
        while let Ok(Some(line)) = lines.next_line().await {
            println!("  phone: {line}");
        }
    });
    let outcome = talk(port).await;
    phone.kill().await?;
    printing.await?;
    std::fs::remove_dir_all(&dir)?;
    outcome
}

async fn talk(port: u16) -> Result<()> {
    let key = KeyPair::generate();
    let (peer, mut events) = dial(port, &key, "pair").await?;
    println!("pairing with {} as {}, code {}", fingerprint(peer.remote_static()), fingerprint(&key.public), peer.pairing_code());
    let ok = next(&mut events, "pair.ok").await?;
    assert_eq!(ok.str("phoneName"), Some("Fake Pixel"));
    peer.close();

    // Known now: a new connection, as after a restart.
    let (peer, mut events) = dial(port, &key, "connect").await?;
    let replies = ReplyCache::default();
    peer.set_replies(replies.clone());
    let features = [Feature::Same, Feature::Zjson, Feature::FineAck, Feature::SlowPing].map(Feature::as_str);
    peer.send("hello", json!({ "v": 1, "app": "interop", "features": features }));
    next(&mut events, "hello").await?;
    assert!(peer.has_feature(Feature::Zjson) && peer.has_feature(Feature::Same));

    let refused = |refused: calm_core::Refused| refused.msg;
    let notifs = peer.ask(NotifList {}).await.map_err(refused)?.items;
    let threads = peer.ask(SmsThreads { limit: Some(60) }).await.map_err(refused)?.threads;
    println!("{} notifications, {} threads", notifs.len(), threads.len());
    assert!(!notifs.is_empty() && !threads.is_empty());
    // Asked again, it comes back as `same` and is read from the kept reply.
    assert_eq!(replies.len(), 2);
    assert_eq!(peer.ask(SmsThreads { limit: Some(60) }).await.map_err(refused)?.threads, threads);

    let path = "/storage/emulated/0/Download/archive.bin";
    let reply = peer.request("files.get", json!({ "path": path }), Default::default()).await.map_err(refused)?;
    let (done, ended) = oneshot::channel();
    let got = Arc::new(Mutex::new(0));
    let count = got.clone();
    let data = move |chunk: bytes::Bytes| *count.lock().unwrap() += chunk.len();
    peer.accept_stream(
        reply.stream().ok_or("no stream")?,
        sink(data, move |ok| {
            let _ = done.send(ok);
        }),
        AcceptOptions::default(),
    );
    assert!(timeout(Duration::from_secs(20), ended).await??, "the checksum matches");
    let got = *got.lock().unwrap() as i64;
    println!("received {got} bytes of {path}, checksum good");
    assert_eq!(Some(got), reply.int("size"));
    peer.close();
    Ok(())
}
