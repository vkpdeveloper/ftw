use std::io::Write;

use calm_types::requests::{NotifList, SmsThreads};
use flate2::{Compression, write::DeflateEncoder};

use super::*;
use crate::lean::reply_hash;
use crate::testing::{FakePhone, pair};
use crate::wire::{KIND_JSON_PART, MAX_JSON};
use Feature::{Same, Zjson};

fn calls(count: usize) -> Value {
    json!({ "calls": (0..count).map(|i| json!({ "number": format!("+91 98765 {i:05}"), "name": "Nair" })).collect::<Vec<_>>() })
}

fn ask(peer: &Peer, t: &str, params: Value) -> impl Future<Output = Result<Wire, Refused>> + use<> {
    peer.request(t, params, RequestOptions::default())
}

#[tokio::test]
async fn a_request_gets_its_answer_a_refusal_or_the_wrong_shape_and_events_have_no_id() {
    let phone = FakePhone::new("Pixel");
    phone.on("sms.threads", |request| Ok(json!({ "threads": [], "seen": request.int("limit") })));
    phone.on("notif.list", |_| Ok(json!({ "items": "none" })));
    let (near, far) = duplex(1 << 16);
    let (key, phone_key) = (KeyPair::generate(), phone.key());
    let dial = initiate(near, &key, |said, key| {
        assert_eq!((key, said.starts_with(b"{")), (&phone_key, true));
        Ok::<_, Infallible>(br#"{"mode":"connect"}"#.to_vec())
    });
    let (session, phone_side) = tokio::join!(dial, phone.accept(far));
    let (peer, _events) = Peer::start(session.unwrap(), Side::Desktop);
    assert_eq!(peer.pairing_code(), phone_side.unwrap().pairing_code());
    assert_eq!(phone.next_connection().await["mode"], "connect");

    let threads = ask(&peer, "sms.threads", json!({ "limit": 60 })).await.unwrap();
    assert_eq!((threads.int("seen"), threads.t.as_str()), (Some(60), "ok"));
    assert!(peer.ask(SmsThreads { limit: None }).await.unwrap().threads.is_empty());
    assert_eq!(peer.ask(NotifList {}).await.unwrap_err().msg, "Something went wrong");
    assert_eq!(ask(&peer, "apps.list", json!({})).await.unwrap_err().code, "unsupported");
    peer.send("big", json!({ "text": "y".repeat(100_000) }));
    let big = phone.next("big").await;
    assert_eq!((big.id(), big.str("text").unwrap().len()), (None, 100_000));
}

#[tokio::test(start_paused = true)]
async fn deltas_and_steps_reach_the_request_that_asked_and_give_it_another_minute() {
    let (peer, _events, mut remote) = connected(&[], true).await;
    let seen = Arc::new(Mutex::new(Vec::new()));
    let into = seen.clone();
    let options = RequestOptions::default().on_progress(move |m| lock(&into).push(m.str("text").or(m.str("stepId")).unwrap().to_owned()));
    let answer = tokio::spawn(peer.request("chats.send", json!({ "text": "hi" }), options));
    let id = remote.json().await[0]["id"].as_i64().unwrap();
    advance(20_000.0).await;
    remote.hear(json!({ "t": "chats.step", "re": id, "stepId": "s1" })).await;
    remote.hear(json!({ "t": "assistant.delta", "re": id + 1, "text": "not mine" })).await;
    for _ in 0..5 {
        advance(10_000.0).await;
        remote.hear(json!({ "t": "pong" })).await;
    }
    remote.hear(json!({ "t": "assistant.delta", "re": id, "text": "Hel" })).await;
    remote.hear(json!({ "t": "ok", "re": id })).await;
    answer.await.unwrap().unwrap();
    assert_eq!(*lock(&seen), ["s1", "Hel"]);

    for (progress, after, msg) in [(false, 30, "The phone did not answer"), (true, 60, "The phone stopped answering")] {
        let answer = tokio::spawn(ask(&peer, "chats.send", json!({})));
        let id = remote.json().await.pop().unwrap()["id"].clone();
        if progress {
            remote.hear(json!({ "t": "assistant.delta", "re": id, "text": "Hel" })).await;
        }
        for _ in 0..after {
            assert!(!answer.is_finished());
            remote.hear(json!({ "t": "pong" })).await;
            advance(1_001.0).await;
        }
        assert_eq!(answer.await.unwrap().unwrap_err(), failed(msg));
    }
}

#[tokio::test]
async fn closing_sends_what_was_queued_fails_what_waits_and_says_so_last() {
    let ((computer, mut events), (phone, mut heard)) = pair().await;
    let waiting = ask(&computer, "sms.threads", json!({}));
    computer.send("pair.no", json!({ "why": "x".repeat(500_000) }));
    computer.close();
    computer.close_with("too late to say");
    assert_eq!(waiting.await.unwrap_err(), failed("Phone disconnected"));
    assert_eq!(ask(&computer, "sms.threads", json!({})).await.unwrap_err(), failed("Phone is not connected"));
    assert_eq!(events.recv().await, Some(PeerEvent::Closed(None)));
    assert_eq!(events.recv().await, None);
    assert!(matches!(heard.recv().await, Some(PeerEvent::Message(message)) if message.t == "sms.threads"));
    assert!(matches!(heard.recv().await, Some(PeerEvent::Message(message)) if message.t == "pair.no"));
    assert_eq!(heard.recv().await, Some(PeerEvent::Closed(Some("connection closed".into()))));
    phone.closed().await;

    // Dropping the last handle closes too.
    let ((computer, _events), (_phone, mut heard)) = pair().await;
    drop(computer);
    assert!(matches!(heard.recv().await, Some(PeerEvent::Closed(Some(_)))));
}

#[tokio::test(start_paused = true)]
async fn a_changed_frame_closes_the_connection_and_a_broken_body_does_not() {
    let (peer, mut events, mut remote) = connected(&[], true).await;
    remote.say(&[KIND_JSON_Z, 1, 2, 3, 4, 5]).await;
    remote.say(b"\x01{nope").await;
    remote.say(&[]).await;
    remote.say(&[KIND_STREAM, 0]).await;
    remote.say(&[9, 9]).await;
    remote.hear(json!({ "t": "still.here" })).await;
    assert_eq!(events.try_recv(), Ok(PeerEvent::Message(Wire::new("still.here", ()))));
    let mut frame = Vec::new();
    remote.send.encrypt_frame(&[b"\x01{}"], &mut frame).unwrap();
    frame[5] ^= 1;
    remote.stream.write_all(&frame).await.unwrap();
    peer.closed().await;
    assert_eq!(events.recv().await, Some(PeerEvent::Closed(Some("message could not be decrypted".into()))));
}

#[tokio::test(start_paused = true)]
async fn a_message_past_16_mb_closes_the_connection_in_parts_or_inflated() {
    let mut deflate = DeflateEncoder::new(vec![KIND_JSON_Z], Compression::default());
    deflate.write_all(&vec![b' '; MAX_JSON + 1024]).unwrap();
    let bomb = deflate.finish().unwrap();
    let part = [&[KIND_JSON_PART][..], &[b' '; 65_000]].concat();
    for (message, times) in [(bomb, 1), (part, MAX_JSON / 65_000 + 1)] {
        let (_peer, mut events, mut remote) = connected(&[], true).await;
        for _ in 0..times {
            remote.say(&message).await;
        }
        assert_eq!(events.recv().await, Some(PeerEvent::Closed(Some("message too long".into()))));
    }
}

#[tokio::test(start_paused = true)]
async fn replies_go_lean_only_to_a_side_whose_hello_lists_it() {
    let (phone, mut events, mut remote) = connect(Side::Phone, 1 << 20).await;
    let data = calls(200);
    let hash = reply_hash(data.as_object().unwrap());
    for (features, kind, hashed) in [(None, KIND_JSON, false), (Some(&[][..]), KIND_JSON, false), (Some(&[Same, Zjson]), KIND_JSON_Z, true)]
    {
        if let Some(features) = features {
            remote.hello(features).await;
            events.recv().await;
        }
        let have = (!hashed).then_some(&hash);
        remote.hear(json!({ "t": "calllog.list", "id": 7, "have": have })).await;
        let Some(PeerEvent::Message(request)) = events.recv().await else { panic!("no request") };
        phone.reply_to(&request, &data);
        let sent = remote.take().await.pop().unwrap();
        assert_eq!(sent[0], kind);
        let reply = Wire::from_json(&decode_body(kind, sent[1..].to_vec()).unwrap()).unwrap();
        assert_eq!((reply.fields.get("calls"), reply.int("re")), (data.get("calls"), Some(7)));
        assert_eq!(reply.str("hash"), hashed.then_some(&*hash));
    }
    remote.hear(json!({ "t": "calllog.list", "id": 8, "have": hash })).await;
    let Some(PeerEvent::Message(request)) = events.recv().await else { panic!("no request") };
    phone.reply_to(&request, &data);
    assert_eq!(remote.json().await, [json!({ "t": "ok", "re": 8, "same": true })]);
}

/// Asks, answers with `reply`, and returns what was asked and what came of it.
async fn exchange(peer: &Peer, remote: &mut Remote, t: &str, params: Value, reply: Value) -> (Value, Result<Wire, Refused>) {
    let answer = ask(peer, t, params);
    let sent = remote.json().await.pop().unwrap();
    let mut reply = reply;
    reply["t"] = "ok".into();
    reply["re"] = sent["id"].clone();
    remote.hear(reply).await;
    (sent, answer.await)
}

#[tokio::test(start_paused = true)]
async fn a_list_asked_again_is_sent_as_have_and_comes_back_whole_from_same() {
    let (peer, _events, mut remote) = connected(&[], true).await;
    let cache = ReplyCache::default();
    peer.set_replies(cache.clone());
    let hashed = |hash: &str| {
        let mut data = calls(3);
        data["hash"] = hash.into();
        data
    };
    // To a phone without `same` nothing is kept, and its reply passes through untouched.
    let (sent, reply) = exchange(&peer, &mut remote, "calllog.list", json!({}), hashed("as it came")).await;
    assert!(sent.get("have").is_none() && cache.is_empty());
    assert_eq!(reply.unwrap().str("hash"), Some("as it came"));

    remote.hello(&[Same]).await;
    let first = json!({ "kind": "tasks", "known": { "a": 1, "b": 2 } });
    let (sent, reply) = exchange(&peer, &mut remote, "sync.list", first, hashed("h1")).await;
    assert!(sent.get("have").is_none());
    assert_eq!(reply.unwrap().str("hash"), Some("h1"));
    // The same params in another order are the same request.
    let again = json!({ "known": { "b": 2, "a": 1 }, "kind": "tasks" });
    let (sent, reply) = exchange(&peer, &mut remote, "sync.list", again.clone(), json!({ "same": true })).await;
    let reply = reply.unwrap();
    assert_eq!((&sent["have"], reply.id(), reply.int("re")), (&json!("h1"), None, sent["id"].as_i64()));
    assert_eq!(reply.fields["calls"], calls(3)["calls"]);
    let (sent, _) = exchange(&peer, &mut remote, "sync.list", json!({ "kind": "notes" }), json!({})).await;
    assert!(sent.get("have").is_none());

    // The kept lists outlive the connection, and a changed one takes the old one's place.
    let (peer, _events, mut remote) = connected(&[Same], true).await;
    peer.set_replies(cache.clone());
    for (expected, next) in [("h1", "h2"), ("h2", "h3")] {
        let (sent, _) = exchange(&peer, &mut remote, "sync.list", again.clone(), hashed(next)).await;
        assert_eq!(sent["have"], expected);
    }

    // Neither a reply nor a request that announces a stream is kept.
    let kept = cache.len();
    exchange(&peer, &mut remote, "photos.get", json!({}), json!({ "stream": 4, "hash": "ffff" })).await.1.unwrap();
    exchange(&peer, &mut remote, "calllog.list", json!({ "stream": 3 }), hashed("h")).await.1.unwrap();
    assert_eq!(cache.len(), kept);
    let (_, lost) = exchange(&peer, &mut remote, "apps.list", json!({}), json!({ "same": true })).await;
    assert_eq!(lost.unwrap_err().msg, "The phone said nothing changed in a list this computer does not hold");
}

#[tokio::test(start_paused = true)]
async fn a_caller_with_the_answer_hears_only_that_it_is_the_same() {
    let (peer, _events, mut remote) = connected(&[Same], true).await;
    peer.set_replies(ReplyCache::default());
    let mut list = calls(3);
    list["hash"] = "h1".into();
    exchange(&peer, &mut remote, "calllog.list", json!({}), list.clone()).await.1.unwrap();
    // One with an older answer gets the whole list, with the hash to send next time.
    for (have, whole) in [("h1", false), ("h0", true)] {
        let options = RequestOptions { have: Some(have.into()), ..RequestOptions::default() };
        let answer = peer.request("calllog.list", json!({}), options);
        let sent = remote.json().await.pop().unwrap();
        assert_eq!(sent["have"], "h1");
        remote.hear(json!({ "t": "ok", "re": sent["id"], "same": true })).await;
        let answer = answer.await.unwrap();
        assert_eq!((answer.bool("same"), answer.str("hash")), if whole { (None, Some("h1")) } else { (Some(true), None) });
        assert_eq!(answer.fields.get("calls"), whole.then(|| &list["calls"]));
    }
}
