//! This crate against the Electron app's own code: files from its fake phone, and a history both write.

use std::error::Error;
use std::net::TcpListener as StdListener;
use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::sync::Arc;
use std::time::Duration;

use calm_core::noise::KeyPair;
use calm_core::{Peer, PeerEvent, PeerEvents, Side, initiate};
use calm_files::history::{HistoryOptions, NotifHistory};
use calm_files::phonefiles::download_all;
use calm_files::savefolder::SaveFolder;
use calm_files::transfers::Transfers;
use calm_types::bridge::{HistoryPhone, HistoryQuery};
use calm_types::protocol::{Feature, Notif, PhoneEntry};
use calm_types::requests::FilesList;
use serde_json::json;
use tokio::net::TcpStream;
use tokio::process::Command;
use tokio::time::{Instant, sleep, timeout};

type Result<T> = std::result::Result<T, Box<dyn Error>>;

const FOLDER: &str = "/storage/emulated/0/Download";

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
    let said = json!({ "name": "Interop", "platform": "linux", "mode": mode }).to_string().into_bytes();
    let session = initiate(socket, key, |_, _| Ok::<_, &str>(said)).await?;
    Ok(Peer::start(session, Side::Desktop))
}

async fn next(events: &mut PeerEvents, t: &str) -> Result<()> {
    let wait = async {
        while let Some(event) = events.recv().await {
            if matches!(&event, PeerEvent::Message(message) if message.t == t) {
                return Ok(());
            }
        }
        Err(format!("closed while waiting for {t}").into())
    };
    timeout(Duration::from_secs(10), wait).await?
}

/// Needs bun on the PATH and `bun install` done in apps/desktop. From apps/companion:
/// `cargo test -p calm-files --test interop -- --ignored --nocapture`
#[tokio::test]
#[ignore = "starts the TypeScript fake phone with bun"]
async fn large_files_and_a_folder_arrive_from_the_typescript_peer() -> Result<()> {
    let dir = tempfile::tempdir()?;
    let port = StdListener::bind("127.0.0.1:0")?.local_addr()?.port();
    let script = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../../../desktop/scripts/fake-phone.ts");
    let mut phone = Command::new("bun")
        .arg(script.canonicalize()?)
        // Only on loopback, and not advertised on the network.
        .args(["--port", &port.to_string(), "--name", "Fake Pixel", "--host", "127.0.0.1", "--dir"])
        .arg(dir.path().join("phone"))
        .arg("--storage")
        .arg(dir.path().join("storage"))
        .env("TMPDIR", dir.path())
        .stdin(Stdio::piped())
        .stdout(Stdio::null())
        .kill_on_drop(true)
        .spawn()?;
    let outcome = download(port, dir.path()).await;
    phone.kill().await?;
    outcome
}

async fn download(port: u16, dir: &Path) -> Result<()> {
    let key = KeyPair::generate();
    let (peer, mut events) = dial(port, &key, "pair").await?;
    next(&mut events, "pair.ok").await?;
    peer.close();
    let (peer, mut events) = dial(port, &key, "connect").await?;
    let features = [Feature::Same, Feature::Zjson, Feature::FineAck, Feature::SlowPing].map(Feature::as_str);
    peer.send("hello", json!({ "v": 1, "app": "interop", "features": features }));
    next(&mut events, "hello").await?;
    tokio::spawn(async move { while events.recv().await.is_some() {} });

    let listed = peer.ask(FilesList { path: FOLDER.into() }).await.map_err(|refused| refused.msg)?.entries;
    let largest = listed.iter().filter(|entry| !entry.dir).max_by_key(|entry| entry.size).ok_or("no files")?;
    println!("{} of {} bytes is the largest", largest.path, largest.size);
    let folder = PhoneEntry { name: "Download".into(), path: FOLDER.into(), dir: true, size: 0, modified: 0, mime: None, added: None };

    std::fs::create_dir(dir.join("Downloads"))?;
    let saves = SaveFolder::new(Some(dir.join("Downloads")), dir.into());
    let transfers = Transfers::new(saves, Arc::new(|| {}), Arc::new(|| {}));
    let began = Instant::now();
    let saved = download_all(&peer, &[largest.clone(), folder], &transfers, None, None).await;
    println!("saved {saved:?} in {:?}", began.elapsed());
    let [file, folder] = &saved[..] else { return Err("not everything arrived".into()) };
    assert_eq!(std::fs::metadata(file)?.len(), largest.size);
    for entry in listed.iter().filter(|entry| !entry.dir) {
        assert_eq!(std::fs::metadata(folder.join(&entry.name))?.len(), entry.size, "{}", entry.name);
    }
    assert_eq!(std::fs::read(file)?, std::fs::read(folder.join(&largest.name))?);
    peer.close();
    Ok(())
}

/// Opens the history in the folder, records what is given, writes it as asked, and prints every
/// entry as [id, sender, text, gone].
const ELECTRON: &str = r"
    const [module, dir, how, ...notifs] = process.argv.slice(-(3 + Number(process.env.NOTIFS)))
    const { NotifHistory } = await import(module)
    const history = new NotifHistory({ dir })
    history.loadSync()
    for (const notif of notifs) history.record({ id: 'p1', name: 'Pixel' }, JSON.parse(notif))
    await history[how]()
    console.log(JSON.stringify(history.search({ text: '', limit: 200 }).items.map((i) => [i.id, i.sender ?? i.title, i.text, i.gone ?? ''])))
";

type Rows = Vec<[String; 4]>;

async fn electron(dir: &Path, how: &str, notifs: &[Notif]) -> Result<Rows> {
    let module = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../../../desktop/src/main/history.ts").canonicalize()?;
    let mut bun = Command::new("bun");
    bun.args(["-e", ELECTRON, "--"]).arg(module).arg(dir).arg(how).env("NOTIFS", notifs.len().to_string());
    for notif in notifs {
        bun.arg(serde_json::to_string(notif)?);
    }
    let out = bun.output().await?;
    if !out.status.success() {
        return Err(String::from_utf8_lossy(&out.stderr).into());
    }
    Ok(serde_json::from_slice(&out.stdout)?)
}

async fn here(dir: &Path, compact: bool, notifs: &[Notif]) -> Rows {
    let history = NotifHistory::open(HistoryOptions::new(dir.into(), Arc::new(|| {})));
    for notif in notifs {
        history.record(&HistoryPhone { id: "p1".into(), name: "Pixel".into() }, notif.clone());
    }
    if compact {
        history.compact().await
    } else {
        history.save().await
    }
    let query = HistoryQuery { text: String::new(), pkg: None, phone_id: None, offset: None, limit: Some(200) };
    let items = history.search(query).await.items;
    items.into_iter().map(|item| [item.id, item.sender.unwrap_or(item.title), item.text, item.gone.unwrap_or_default()]).collect()
}

fn chat(messages: &[(&str, &str, i64)]) -> Result<Notif> {
    let messages: Vec<_> = messages.iter().map(|(sender, text, time)| json!({ "sender": sender, "text": text, "time": time })).collect();
    let last = messages.last().ok_or("no message")?["text"].clone();
    Ok(serde_json::from_value(json!({
        "key": "w", "pkg": "com.example.chat", "appName": "Chat", "title": "Family", "text": last, "time": 9000,
        "canReply": true, "actions": [], "silent": false, "messages": messages,
    }))?)
}

/// `cargo test -p calm-files --test interop history -- --ignored`
#[tokio::test]
#[ignore = "runs the Electron app's history with bun"]
async fn both_apps_go_on_with_a_history_the_other_wrote() -> Result<()> {
    let dir = tempfile::tempdir()?;
    let dir = dir.path();
    let first = [chat(&[("Priya", "Dinner at 8? 🍜", 1000), ("Sam", "नमस्ते", 2000)])?];
    // Posted again with one more, and the first deleted for everyone.
    let second = [chat(&[("Priya", "This message was deleted", 1000), ("Sam", "नमस्ते", 2000), ("Asha", "Yes!", 3000)])?];
    let third = [chat(&[("Sam", "This message was deleted", 2000), ("Asha", "Yes!", 3000), ("Priya", "Ok", 4000)])?];

    let wrote = here(dir, false, &first).await;
    assert_eq!(wrote.len(), 2);
    assert_eq!(electron(dir, "save", &[]).await?, wrote);
    // The same again is known by the ids the other made.
    assert_eq!(electron(dir, "save", &first).await?, wrote);

    let wrote = electron(dir, "compact", &second).await?;
    assert_eq!((wrote.len(), wrote.iter().filter(|row| row[3] == "deleted").count()), (3, 1));
    assert_eq!(here(dir, false, &second).await, wrote);

    let wrote = here(dir, true, &third).await;
    assert_eq!((wrote.len(), wrote.iter().filter(|row| row[3] == "deleted").count()), (4, 2));
    assert_eq!(electron(dir, "save", &third).await?, wrote);
    Ok(())
}
