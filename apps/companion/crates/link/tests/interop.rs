//! A real link against the TypeScript fake phone of the Electron app.

use std::net::TcpListener;
use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::sync::Arc;
use std::time::{Duration, Instant};

use calm_core::noise::KeyPair;
use calm_link::discovery::Sightings;
use calm_link::sweep::LanPhone;
use calm_link::tailscale::TailscalePeer;
use calm_link::usb::UsbPhone;
use calm_link::{Computer, LinkEvent, LinkEvents, LinkHooks, PairingAttempt, PairingEvent, PairingTarget, PhoneLink};
use calm_types::bridge::PathKind;
use calm_types::protocol::{Feature, Platform};
use calm_types::requests::NotifList;
use tokio::process::{Child, Command};
use tokio::time::{sleep, timeout};

const PATIENCE: Duration = Duration::from_secs(20);

/// The phone on the cable only: its forwarded port is the fake phone's own, on loopback.
struct Cable(UsbPhone);

impl Sightings for Cable {
    fn lan_phones(&self) -> Vec<LanPhone> {
        Vec::new()
    }

    fn tailnet_phones(&self) -> Vec<TailscalePeer> {
        Vec::new()
    }

    fn usb_phones(&self) -> Vec<UsbPhone> {
        vec![self.0.clone()]
    }

    fn mdns_saw(&self, _fingerprint: &str) -> bool {
        false
    }
}

struct Idle;

impl LinkHooks for Idle {}

fn start_phone(port: u16, dir: &Path) -> Child {
    let script = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../../../desktop/scripts/fake-phone.ts");
    Command::new("bun")
        .arg(script.canonicalize().unwrap())
        // Only on loopback, and not advertised on the network.
        .args(["--port", &port.to_string(), "--name", "Fake Pixel", "--host", "127.0.0.1"])
        .arg("--dir")
        .arg(dir.join("phone"))
        .arg("--storage")
        .arg(dir.join("storage"))
        .env("TMPDIR", dir)
        .stdin(Stdio::piped())
        .stdout(Stdio::null())
        .kill_on_drop(true)
        .spawn()
        .expect("bun runs")
}

async fn until(events: &mut LinkEvents, what: &str, fits: impl Fn(&LinkEvent) -> bool) {
    let began = Instant::now();
    let wait = async { while !fits(&events.recv().await.expect("the link runs")) {} };
    timeout(PATIENCE, wait).await.unwrap_or_else(|_| panic!("never {what}"));
    println!("{what} after {:?}", began.elapsed());
}

/// Needs bun on the PATH and `bun install` done in apps/desktop. From apps/companion:
/// `cargo test -p calm-link --test interop -- --ignored --nocapture`
#[tokio::test]
#[ignore = "starts the TypeScript fake phone with bun"]
async fn pairs_with_the_typescript_phone_and_comes_back_after_it_was_gone() {
    let dir = std::env::temp_dir().join(format!("calm-link-interop-{}", std::process::id()));
    std::fs::create_dir_all(&dir).unwrap();
    let port = TcpListener::bind("127.0.0.1:0").unwrap().local_addr().unwrap().port();
    let mut phone = start_phone(port, &dir);
    while tokio::net::TcpStream::connect(("127.0.0.1", port)).await.is_err() {
        sleep(Duration::from_millis(50)).await;
    }

    let computer = Arc::new(Computer {
        key: KeyPair::generate(),
        name: "Interop".into(),
        platform: Platform::Linux,
        version: "interop".into(),
        features: Box::new(|| vec![Feature::Same, Feature::Zjson, Feature::FineAck, Feature::SlowPing]),
        relay: None,
    });
    let host = format!("usb:{port}");
    let target = PairingTarget { name: "Fake Pixel".into(), host: host.clone(), ..Default::default() };
    let (_attempt, mut pairing) = PairingAttempt::start(computer.clone(), target, None);
    let paired = loop {
        match timeout(PATIENCE, pairing.recv()).await.expect("the phone answers").expect("the attempt runs") {
            PairingEvent::Ask(ask) => println!("code {}", ask.code),
            PairingEvent::Paired(paired) => break *paired,
            PairingEvent::Failed(reason) => panic!("{reason}"),
        }
    };
    let cable = UsbPhone { serial: "AAA".into(), name: "Fake Pixel".into(), host, fingerprint: Some(paired.phone.id.clone()) };
    let (link, mut events) = PhoneLink::new(paired.phone.clone(), computer, Arc::new(Cable(cable)), Idle);
    link.adopt(paired);
    until(&mut events, "connected", |event| matches!(event, LinkEvent::Connected { .. })).await;
    assert!(link.session_start().just_paired);

    phone.kill().await.unwrap();
    until(&mut events, "disconnected", |event| matches!(event, LinkEvent::Disconnected { .. })).await;
    assert!(link.peer().is_none());
    // Its key and this computer are kept in its folder.
    let _phone = start_phone(port, &dir);
    until(&mut events, "connected again", |event| matches!(event, LinkEvent::Connected { .. })).await;
    let start = link.session_start();
    assert!(!start.just_paired && start.away_since.is_some());
    assert_eq!(link.live().path, Some(PathKind::Usb));
    let notifs = link.peer().unwrap().ask(NotifList {}).await.expect("it answers");
    assert!(!notifs.items.is_empty());
    println!("{} notifications over the new session", notifs.items.len());
    link.stop();
    std::fs::remove_dir_all(&dir).unwrap();
}
