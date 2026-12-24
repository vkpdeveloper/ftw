use calm_core::noise::KeyPair;
use calm_core::relay::{RelayAccess, RelayOpen, RelayRole, open_relay, relay_room};
use calm_core::testing::{FakePhone, FakeRelay, REGION};
use serde_json::json;

use super::*;
use crate::testing::{Account, Call, computer};

async fn next(events: &mut PairingEvents) -> PairingEvent {
    let event = tokio::time::timeout(Duration::from_secs(10), events.recv()).await;
    event.expect("the pairing goes on").expect("the attempt is not over")
}

async fn asked(events: &mut PairingEvents) -> PairAsk {
    match next(events).await {
        PairingEvent::Ask(ask) => ask,
        other => panic!("{other:?}"),
    }
}

async fn paired(events: &mut PairingEvents) -> Paired {
    match next(events).await {
        PairingEvent::Paired(paired) => *paired,
        other => panic!("{other:?}"),
    }
}

async fn failed(events: &mut PairingEvents) -> String {
    match next(events).await {
        PairingEvent::Failed(reason) => reason,
        other => panic!("{other:?}"),
    }
}

/// A phone on loopback, and an attempt to pair with it there.
async fn at_its_address(payload: Value) -> (FakePhone, PairingAttempt, PairingEvents) {
    let phone = FakePhone::new("Pixel");
    phone.set_payload(payload);
    let port = phone.listen().await.port();
    let target = PairingTarget { name: "Pixel".into(), host: "127.0.0.1".into(), port, ..Default::default() };
    let (attempt, events) = PairingAttempt::start(computer(None), target, None);
    (phone, attempt, events)
}

#[tokio::test]
async fn the_phone_confirms_a_pairing_by_code() {
    let (phone, attempt, mut events) = at_its_address(json!({ "name": "Pixel", "pairing": true, "pairingLeftMs": 60_000 })).await;
    let ask = asked(&mut events).await;
    assert_eq!(phone.next_connection().await, json!({ "name": "Desk", "platform": "linux", "mode": "pair" }));
    assert_eq!((ask.code.len(), ask.here), (6, false));
    assert_eq!(ask.code, phone.peer().unwrap().pairing_code());
    assert!((55_000..=60_000).contains(&(ask.until - now_ms())));
    // The computer has no say here.
    assert!(!attempt.approve());
    phone.send("pair.ok", json!({ "phoneName": "Pixel 9" }));
    // What comes right behind it is not lost.
    phone.send("device.status", json!({ "battery": 50 }));
    let mut paired = paired(&mut events).await;
    assert_eq!((paired.phone.name.as_str(), paired.phone.id.as_str()), ("Pixel 9", phone.id().as_str()));
    assert_eq!((paired.phone.last_path, paired.phone.addresses), (Some(PathKind::Lan), vec!["127.0.0.1".to_owned()]));
    drop(attempt);
    let behind = paired.events.recv().await;
    assert!(matches!(&behind, Some(PeerEvent::Message(message)) if message.t == "device.status"), "{behind:?}");
}

#[tokio::test]
async fn a_pairing_that_cannot_go_on_says_why() {
    let (_phone, _attempt, mut events) = at_its_address(json!({ "name": "Pixel", "pairing": false })).await;
    assert_eq!(failed(&mut events).await, PAIRING_NOT_OPEN);

    let (phone, _attempt, mut events) = at_its_address(json!({ "pairing": true })).await;
    asked(&mut events).await;
    phone.next_connection().await;
    phone.send("pair.no", ());
    assert_eq!(failed(&mut events).await, "Pairing was cancelled on the phone.");

    let (phone, _attempt, mut events) = at_its_address(json!({ "pairing": true })).await;
    asked(&mut events).await;
    phone.next_connection().await;
    phone.hang_up();
    assert_eq!(failed(&mut events).await, "The phone closed the connection.");
}

#[tokio::test]
async fn cancelling_tells_the_phone_no_and_says_nothing() {
    let (phone, attempt, mut events) = at_its_address(json!({ "pairing": true })).await;
    asked(&mut events).await;
    drop(attempt);
    phone.next("pair.no").await;
    assert!(events.recv().await.is_none());
}

/// A phone that comes when it is called over the relay.
struct OverRelay {
    phone: FakePhone,
    attempt: PairingAttempt,
    events: PairingEvents,
    _relay: FakeRelay,
}

/// `other`: another phone answers in the room.
async fn over_relay(payload: Value, other: bool) -> OverRelay {
    let relay = FakeRelay::start().await;
    let (account, mut calls) = Account::on(relay.access());
    let computer = computer(Some(account));
    let listed = KeyPair::generate();
    let key = hex::encode(&listed.public);
    let room = relay_room(&listed.public, &computer.key.public);
    let phone = FakePhone::with_key("Pixel", if other { KeyPair::generate() } else { listed });
    phone.set_payload(payload);
    let target = PairingTarget { name: "Pixel".into(), host: RELAY_HOST.into(), relay_key: Some(key.clone()), ..Default::default() };
    let (attempt, events) = PairingAttempt::start(computer, target, None);
    assert_eq!(calls.recv().await, Some(Call { to: key, region: REGION.into(), pair: true }));
    let open = RelayOpen {
        room,
        role: RelayRole::Phone,
        open_within: Duration::from_secs(5),
        peer_wait: None,
        ping_every: Duration::from_secs(30),
    };
    let stream = open_relay(&relay.access(), open, |_| Ok(())).await.expect("the room opens");
    // A phone the computer turns away sees its connection close.
    let _ = phone.accept(stream).await;
    OverRelay { phone, attempt, events, _relay: relay }
}

#[tokio::test]
async fn a_phone_called_over_the_relay_confirms_itself() {
    let mut t = over_relay(json!({ "name": "Pixel", "pairing": true }), false).await;
    let ask = asked(&mut t.events).await;
    assert!(!ask.here);
    t.phone.send("pair.ok", json!({ "phoneName": "Pixel 9" }));
    let paired = paired(&mut t.events).await;
    assert_eq!((paired.host.as_str(), paired.phone.name.as_str()), (RELAY_HOST, "Pixel 9"));
    assert_eq!((paired.phone.last_path, paired.phone.addresses.len()), (Some(PathKind::Relay), 0));
}

#[tokio::test]
async fn a_phone_that_asks_over_the_relay_waits_for_the_person_at_the_computer() {
    let asks = json!({ "name": "Pixel", "pairing": true, "confirm": "computer" });
    let mut t = over_relay(asks.clone(), false).await;
    assert!(asked(&mut t.events).await.here);
    assert_eq!(t.phone.waiting("pair.ok"), 0);
    assert!(t.attempt.approve());
    t.phone.next("pair.ok").await;
    t.phone.send("pair.ok", ());
    assert_eq!(paired(&mut t.events).await.phone.public_key, t.phone.key_hex());

    // One that does not wait is turned away.
    let mut t = over_relay(asks, false).await;
    asked(&mut t.events).await;
    t.phone.send("pair.ok", ());
    assert_eq!(failed(&mut t.events).await, "Pairing failed. Try again.");
    t.phone.next("pair.no").await;
}

#[tokio::test]
async fn only_the_phone_the_account_listed_may_answer_in_the_room() {
    let mut t = over_relay(json!({ "pairing": true }), true).await;
    assert_eq!(failed(&mut t.events).await, DIFFERENT_PHONE);
    let mut t = over_relay(json!({ "pairing": false }), false).await;
    assert_eq!(failed(&mut t.events).await, RELAY_PAIRING_CLOSED);
}

#[tokio::test]
async fn when_the_relay_fails_a_phone_found_on_the_wifi_pairs_there_and_another_fails() {
    // Nothing listens at the relay's address.
    let (account, _calls) = Account::on(RelayAccess { url: "http://127.0.0.1:1".into(), token: "t".into() });
    let phone = FakePhone::new("Pixel");
    phone.set_payload(json!({ "pairing": true }));
    let port = phone.listen().await.port();
    let near =
        PairingTarget { name: "Pixel".into(), host: "127.0.0.1".into(), port, relay_key: Some(phone.key_hex()), ..Default::default() };
    let (_attempt, mut events) = PairingAttempt::start(computer(Some(account.clone())), near.clone(), None);
    assert!(!asked(&mut events).await.here);
    phone.next_connection().await;
    phone.send("pair.ok", ());
    let paired = paired(&mut events).await;
    assert_eq!((paired.host.as_str(), paired.phone.last_path), ("127.0.0.1", Some(PathKind::Lan)));

    let away = PairingTarget { host: RELAY_HOST.into(), port: 0, ..near };
    let (_attempt, mut events) = PairingAttempt::start(computer(Some(account)), away, None);
    assert_eq!(failed(&mut events).await, UNREACHABLE);
}
