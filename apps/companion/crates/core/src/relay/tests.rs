use std::convert::Infallible;
use std::sync::Arc;

use futures_util::{SinkExt, StreamExt};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use tokio::time::sleep;
use tokio_tungstenite::{WebSocketStream, accept_async};

use super::account::{AccountDevice, AccountEvent, AccountOptions, RelayAccount};
use super::*;
use crate::noise::KeyPair;
use crate::testing::{FakeRelay, REGION, collect};
use crate::{AcceptOptions, Peer, PeerEvent, Side, initiate, respond};

fn open(role: RelayRole) -> RelayOpen {
    let second = Duration::from_secs(1);
    RelayOpen { room: "00".repeat(16), role, open_within: second, peer_wait: Some(second), ping_every: 30 * second }
}

#[test]
fn rooms_pkce_and_token_age_match_the_spec_vectors() {
    let key = |from: u8| std::array::from_fn(|i| from + i as u8);
    assert_eq!(relay_room(&key(0), &key(32)), "37188e4b8c1a4041eee79d6010b1ab43");
    let pkce = Pkce::from_verifier("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk".into());
    assert_eq!(pkce.challenge, "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM");
    assert_eq!(Pkce::generate().verifier.len(), 43);
    let day = 24 * 60 * 60_000;
    assert!(!needs_refresh(20 * day, 0));
    assert!(needs_refresh(10 * day, 1));
}

#[tokio::test]
async fn a_session_runs_over_the_relay_as_over_tcp() {
    let relay = FakeRelay::start().await;
    let access = relay.access();
    let region = Arc::new(std::sync::Mutex::new(None));
    let heard = region.clone();
    let (phone, computer) = tokio::join!(
        open_relay(&access, open(RelayRole::Phone), move |region| {
            *heard.lock().unwrap() = region;
            Ok(())
        }),
        async {
            sleep(Duration::from_millis(50)).await;
            open_relay(&access, open(RelayRole::Computer), |_| Ok(())).await
        },
    );
    assert_eq!(region.lock().unwrap().as_deref(), Some(REGION));
    let (phone_key, computer_key) = (KeyPair::generate(), KeyPair::generate());
    let (phone, computer) = tokio::join!(
        respond(phone.unwrap(), &phone_key, b"{}"),
        initiate(computer.unwrap(), &computer_key, |_, key| {
            assert_eq!(key, &phone_key.public);
            Ok::<_, Infallible>(b"{}".to_vec())
        }),
    );
    let (computer, _) = Peer::start(computer.unwrap(), Side::Desktop);
    let (phone, mut events) = Peer::start(phone.unwrap(), Side::Phone);
    // Both ways at once, more than the window several times over.
    let file: Vec<u8> = (0..4 * RELAY_WINDOW as usize).map(|i| (i * 31 % 251) as u8).collect();
    let down = collect(&computer, 2, AcceptOptions::default());
    let up = collect(&phone, 1, AcceptOptions::default());
    let (sent_up, sent_down, up, down) =
        tokio::join!(computer.send_stream(1, &file[..], |_| {}), phone.send_stream(2, &file[..], |_| {}), up, down);
    assert!(sent_up.unwrap() && sent_down.unwrap());
    assert!(up.as_ref() == Some(&file) && down.as_ref() == Some(&file));
    // What was said last still arrives before the close does.
    computer.send("bye", ());
    computer.close();
    assert!(matches!(events.recv().await, Some(PeerEvent::Message(message)) if message.t == "bye"));
    assert!(matches!(events.recv().await, Some(PeerEvent::Closed(Some(_)))));
}

/// A computer's relay socket whose other side is the test itself, as a raw WebSocket.
async fn raw() -> (RelaySocket, WebSocketStream<TcpStream>) {
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let access = RelayAccess { url: format!("http://{}", listener.local_addr().unwrap()), token: "t".into() };
    let (socket, phone) = tokio::join!(open_relay(&access, open(RelayRole::Computer), |_| Ok(())), async {
        let mut phone = accept_async(listener.accept().await.unwrap().0).await.unwrap();
        phone.send(Message::text(r#"{"t":"peer"}"#)).await.unwrap();
        phone
    });
    (socket.unwrap(), phone)
}

fn ack(bytes: usize) -> Message {
    Message::text(json!({ "t": "ack", "n": bytes }).to_string())
}

#[tokio::test]
async fn a_sender_keeps_at_most_the_window_unacked_in_messages_of_64_kib() {
    let (socket, mut phone) = raw().await;
    let window = RELAY_WINDOW as usize;
    let total = 3 * window;
    let (mut read, mut write) = tokio::io::split(socket);
    tokio::spawn(async move { read.read_u8().await });
    let writing = tokio::spawn(async move {
        write.write_all(&vec![0; total]).await.unwrap();
        write.flush().await.unwrap();
        write
    });
    /// Bytes that come until `until` came, or nothing more does.
    async fn take(phone: &mut WebSocketStream<TcpStream>, until: usize) -> usize {
        let mut got = 0;
        while got < until {
            match timeout(Duration::from_millis(150), phone.next()).await {
                Ok(Some(Ok(Message::Binary(bytes)))) => {
                    assert!(bytes.len() <= MAX_MESSAGE as usize);
                    got += bytes.len();
                }
                Ok(other) => panic!("{other:?}"),
                Err(_) => break,
            }
        }
        got
    }
    assert_eq!(take(&mut phone, total).await, window);
    // An ack for more than was sent changes nothing, and a stale one takes nothing back.
    phone.send(ack(total)).await.unwrap();
    assert_eq!(take(&mut phone, total).await, 0);
    phone.send(ack(512 << 10)).await.unwrap();
    phone.send(ack(1 << 10)).await.unwrap();
    assert_eq!(take(&mut phone, total).await, 512 << 10);
    assert!(!writing.is_finished());
    // Acked as it arrives, the rest flows and the write completes.
    let mut sent = window + (512 << 10);
    while sent < total {
        phone.send(ack(sent)).await.unwrap();
        sent += take(&mut phone, 1).await;
    }
    assert_eq!(sent, total);
    writing.await.unwrap();
}

#[tokio::test]
async fn a_receiver_acks_every_128_kib_with_the_count_since_peer() {
    let (mut socket, mut phone) = raw().await;
    for _ in 0..5 {
        phone.send(Message::binary(vec![0; 60 << 10])).await.unwrap();
    }
    socket.read_exact(&mut vec![0; 5 * (60 << 10)]).await.unwrap();
    assert_eq!(phone.next().await.unwrap().unwrap(), ack(3 * (60 << 10)));
    // Only the close comes after it.
    socket.shutdown().await.unwrap();
    assert!(matches!(phone.next().await, Some(Ok(Message::Close(Some(frame)))) if u16::from(frame.code) == 1000));
}

#[tokio::test]
async fn a_relay_that_stops_answering_pings_counts_as_lost() {
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let access = RelayAccess { url: format!("http://{}", listener.local_addr().unwrap()), token: "t".into() };
    let every = Duration::from_millis(50);
    let waiting = RelayOpen { peer_wait: None, ping_every: every, ..open(RelayRole::Computer) };
    // It never reads, so no pong ever goes back.
    let accept = async { accept_async(listener.accept().await.unwrap().0).await.unwrap() };
    let (joined, _phone) = tokio::join!(open_relay(&access, waiting, |_| Ok(())), accept);
    assert_eq!(joined.err(), Some(RelayError::Closed(1006)));
}

#[tokio::test]
async fn waiting_ends_a_refusal_says_its_status_and_the_close_code_is_kept() {
    let relay = FakeRelay::start().await;
    let access = relay.access();
    let short = RelayOpen { peer_wait: Some(Duration::from_millis(50)), ..open(RelayRole::Computer) };
    let error = open_relay(&access, short.clone(), |_| Ok(())).await.err().unwrap();
    assert_eq!(error.to_string(), "the phone is not in the room");
    let gave_up = open_relay(&access, open(RelayRole::Computer), |_| Err("the phone could not be called".into())).await;
    assert_eq!(gave_up.err(), Some(RelayError::GaveUp("the phone could not be called".into())));
    relay.refuse(Some(401));
    assert_eq!(open_relay(&access, short, |_| Ok(())).await.err(), Some(RelayError::Refused(401)));

    relay.refuse(None);
    let (phone, computer) =
        tokio::join!(open_relay(&access, open(RelayRole::Phone), |_| Ok(())), open_relay(&access, open(RelayRole::Computer), |_| Ok(())));
    let (mut phone, mut computer) = (phone.unwrap(), computer.unwrap());
    phone.shutdown().await.unwrap();
    drop(phone);
    assert_eq!(computer.read(&mut [0; 8]).await.unwrap(), 0);
    assert_eq!(computer.close_code(), Some(PEER_LEFT));
}

fn account(access: Option<RelayAccess>) -> (RelayAccount, tokio::sync::mpsc::UnboundedReceiver<AccountEvent>) {
    RelayAccount::new(AccountOptions {
        access: Box::new(move || access.clone()),
        key: "aa".repeat(32),
        name: "Vee's Mac & co".into(),
        platform: "macos".into(),
        role: RelayRole::Computer,
        ping_every: Duration::from_secs(30),
    })
}

fn device(key: &str, since: Millis) -> AccountDevice {
    AccountDevice { key: key.into(), name: "Pixel".into(), platform: "android".into(), role: RelayRole::Phone, since }
}

async fn connected(account: &RelayAccount) {
    while !account.is_connected() {
        sleep(Duration::from_millis(5)).await;
    }
}

#[tokio::test]
async fn the_account_connection_keeps_the_devices_calls_and_hears_a_phone_ask_to_pair() {
    let relay = FakeRelay::start().await;
    let (account, mut events) = account(Some(relay.access()));
    account.start();
    let query = relay.next_account().await;
    for (field, value) in [("name", "Vee's Mac & co"), ("role", "computer"), ("platform", "macos"), ("authorization", "Bearer test")] {
        assert_eq!(query[field], value);
    }
    let phone = "bb".repeat(32);
    let listed = vec![device(&phone, 2)];
    relay.set_devices(&[listed[0].clone(), device("not a key", 3)]);
    assert_eq!(events.recv().await, Some(AccountEvent::Devices(listed.clone())));
    assert_eq!(account.device(&phone), Some(listed[0].clone()));

    assert!(account.call(&phone, REGION, true) && account.call(&phone, "weur", false));
    assert_eq!(relay.next_call().await, json!({ "t": "call", "to": phone, "region": REGION, "pair": true }));
    assert_eq!(relay.next_call().await, json!({ "t": "call", "to": phone, "region": "weur" }));

    relay.tell_accounts(&json!({ "t": "pair", "from": "nope" }));
    relay.tell_accounts(&json!({ "t": "pair", "from": phone }));
    assert_eq!(events.recv().await, Some(AccountEvent::Pair(phone.clone())));

    // A change of network: a new connection at once, and the list is empty until it says again.
    account.kick();
    assert!(account.devices().is_empty() && !account.call(&phone, REGION, false));
    assert_eq!(events.recv().await, Some(AccountEvent::Devices(vec![])));
    relay.next_account().await;
    assert_eq!(events.recv().await, Some(AccountEvent::Devices(listed)));
}

#[tokio::test]
async fn a_refused_token_signs_out_and_is_not_tried_again() {
    let relay = FakeRelay::start().await;
    relay.refuse(Some(401));
    let (refused, mut events) = account(Some(relay.access()));
    refused.start();
    assert_eq!(events.recv().await, Some(AccountEvent::Refused));
    relay.refuse(None);
    let (signed_out, _) = account(None);
    signed_out.start();
    assert!(timeout(Duration::from_millis(2500), relay.next_account()).await.is_err());
}

#[tokio::test]
async fn a_dropped_connection_opens_again_but_not_one_another_took_over() {
    let relay = FakeRelay::start().await;
    let (account, _events) = account(Some(relay.access()));
    account.start();
    relay.next_account().await;
    connected(&account).await;
    relay.close_accounts(1001);
    timeout(Duration::from_millis(3500), relay.next_account()).await.expect("it opens again");
    connected(&account).await;
    relay.close_accounts(REPLACED);
    assert!(timeout(Duration::from_millis(4500), relay.next_account()).await.is_err());
    assert!(!account.is_connected());
}
