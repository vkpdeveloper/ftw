use calm_core::pair_uri::qr_proof;
use calm_core::testing::FakePhone;
use calm_types::bridge::PathKind;
use serde_json::json;
use tokio::time::{sleep, timeout};

use super::*;
use crate::testing::computer;

/// A phone that scanned the code (or proves another one), and the pairing that dials it.
async fn scanned(right: bool) -> (FakePhone, QrPairing, QrEvents) {
    let phone = FakePhone::new("Pixel");
    let port = phone.listen().await.port();
    let candidate = Candidate {
        key: "lan:pixel".into(),
        name: "Pixel".into(),
        host: "127.0.0.1".into(),
        port,
        path: PathKind::Lan,
        routes: None,
        fingerprint: None,
        tailscale_name: None,
        tailscale_host: None,
        usb_host: None,
        relay_key: None,
        paired: false,
    };
    let (qr, events) = QrPairing::new(computer(None), move || vec![candidate.clone()]);
    let shown = PairUri::parse(&qr.start().expect("it shows a code")).expect("a code phones read");
    assert_eq!((shown.name.as_str(), shown.platform.as_str()), ("Desk", "linux"));
    let secret = if right { shown.secret } else { vec![7; 16] };
    let proof = qr_proof(&secret, &phone.key());
    phone.set_payload(json!({ "name": "Pixel", "platform": "android", "pairing": true, "pairingLeftMs": 120_000, "qr": proof }));
    (phone, qr, events)
}

async fn next(events: &mut QrEvents) -> QrEvent {
    timeout(Duration::from_secs(10), events.recv()).await.expect("the pairing goes on").unwrap()
}

async fn asked(events: &mut QrEvents) -> PairAsk {
    match next(events).await {
        QrEvent::Ask(ask) => ask,
        other => panic!("{other:?}"),
    }
}

#[tokio::test]
async fn a_scanned_code_pairs_only_after_pair_is_clicked() {
    let (phone, qr, mut events) = scanned(true).await;
    let ask = asked(&mut events).await;
    let said = phone.next_connection().await;
    assert_eq!((&said["mode"], &said["qr"]), (&json!("pair"), &json!(true)));
    assert_eq!((ask.code, ask.phone_name.as_str(), ask.here), (phone.peer().unwrap().pairing_code(), "Pixel", true));
    // Nothing is said until the person confirms, and no new code is shown meanwhile.
    sleep(Duration::from_millis(50)).await;
    assert_eq!(phone.waiting("pair.ok"), 0);
    assert!(events.try_recv().is_err());
    assert_eq!(qr.start(), None);

    assert!(qr.confirm());
    phone.next("pair.ok").await;
    phone.send("pair.ok", json!({ "phoneName": "Pixel 9" }));
    let QrEvent::Paired(paired) = next(&mut events).await else { panic!("it pairs") };
    assert_eq!((paired.phone.name, paired.phone.public_key), ("Pixel 9".into(), phone.key_hex()));
}

#[tokio::test]
async fn cancel_tells_the_phone_no_and_pairs_nothing() {
    let (phone, qr, mut events) = scanned(true).await;
    asked(&mut events).await;
    qr.cancel();
    phone.next("pair.no").await;
    sleep(Duration::from_millis(150)).await;
    assert!(events.try_recv().is_err());
    assert!(!qr.confirm());
}

#[tokio::test]
async fn a_phone_that_says_ok_before_the_person_confirms_is_turned_away() {
    let (phone, _qr, mut events) = scanned(true).await;
    asked(&mut events).await;
    phone.next_connection().await;
    phone.send("pair.ok", json!({ "phoneName": "Pixel" }));
    assert!(matches!(next(&mut events).await, QrEvent::Failed(_)));
    phone.next("pair.no").await;
}

#[tokio::test]
async fn a_phone_without_the_right_proof_is_never_asked_about() {
    let (phone, _qr, mut events) = scanned(false).await;
    sleep(Duration::from_millis(300)).await;
    assert!(events.try_recv().is_err());
    assert!(phone.peer().is_none());
}
