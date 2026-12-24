use super::super::watch::*;
use super::*;
use crate::testing::collect;
use Feature::{FineAck, SlowPing};

const TICK: f64 = 5_000.0;
/// Timers land on whole milliseconds.
const ROUND: f64 = 3.0;

async fn pings(remote: &mut Remote) -> usize {
    remote.json().await.iter().filter(|message| message["t"] == "ping").count()
}

fn quiets(events: &mut PeerEvents) -> Vec<bool> {
    std::iter::from_fn(|| events.try_recv().ok()).filter_map(|event| if let PeerEvent::Quiet(q) = event { Some(q) } else { None }).collect()
}

#[tokio::test(start_paused = true)]
async fn a_phone_in_use_is_watched_closely_and_one_with_its_screen_off_rarely() {
    let (peer, _events, mut remote) = connected(&[SlowPing], false).await;
    assert_eq!(peer.cadence(), Cadence { every: WATCH_PING_EVERY, limit: WATCH_SILENCE_LIMIT });
    advance(WATCH_PING_EVERY + ROUND).await;
    assert_eq!(pings(&mut remote).await, 1);
    remote.hear(json!({ "t": "pong", "screenOff": true })).await;
    let every = IDLE_SCREEN_OFF_PING_EVERY;
    assert_eq!(peer.cadence(), Cadence { every, limit: every + IDLE_GRACE });
    advance(every - TICK).await;
    assert_eq!(pings(&mut remote).await, 0);
    advance(TICK + ROUND).await;
    assert_eq!(pings(&mut remote).await, 1);
    // The screen turned on: the phone says so unasked, and the close watch is back.
    remote.hear(json!({ "t": "pong", "screenOff": false })).await;
    advance(WATCH_PING_EVERY + 250.0).await;
    assert_eq!(pings(&mut remote).await, 1);
    assert!(!peer.is_closed());
}

#[tokio::test(start_paused = true)]
async fn an_unanswered_ping_makes_a_closely_watched_link_suspect_until_the_phone_answers() {
    let (peer, mut events, mut remote) = connected(&[SlowPing], false).await;
    advance(WATCH_PING_EVERY + ROUND).await;
    assert_eq!(pings(&mut remote).await, 1);
    advance(SUSPECT - 2.0 * ROUND).await;
    assert!(quiets(&mut events).is_empty());
    advance(3.0 * ROUND).await;
    assert_eq!(quiets(&mut events), [true]);
    // More pings go meanwhile, and none of them makes it suspect twice.
    advance(2_000.0).await;
    assert!(peer.is_quiet() && quiets(&mut events).is_empty());
    remote.hear(json!({ "t": "pong", "screenOff": false })).await;
    assert!(!peer.is_quiet());
    assert_eq!(quiets(&mut events), [false]);
    // Still dropped if it never answers.
    advance(WATCH_SILENCE_LIMIT + 500.0).await;
    let last = std::iter::from_fn(|| events.try_recv().ok()).last();
    assert_eq!(last, Some(PeerEvent::Closed(Some("no reply for 6 s".into()))));
}

#[tokio::test(start_paused = true)]
async fn a_probe_makes_even_an_idle_link_suspect_but_never_a_phone_without_slow_ping() {
    for (features, suspected) in [(&[SlowPing][..], vec![true]), (&[], vec![])] {
        let (peer, mut events, mut remote) = connected(features, true).await;
        peer.probe();
        assert_eq!(pings(&mut remote).await, 1);
        advance(SUSPECT + ROUND).await;
        assert_eq!(quiets(&mut events), suspected);
        advance(PING_EVERY).await;
        assert!(!peer.is_closed());
    }
}

#[tokio::test(start_paused = true)]
async fn the_ping_a_hello_brings_is_timed_so_a_slow_route_gets_its_own_time() {
    let (_peer, mut events, mut remote) = connect(Side::Desktop, 1 << 20).await;
    remote.hello(&[SlowPing]).await;
    advance(1_000.0).await;
    remote.hear(json!({ "t": "pong", "screenOff": false })).await;
    advance(WATCH_PING_EVERY + 2_000.0).await;
    assert!(quiets(&mut events).is_empty());
    advance(1_500.0).await;
    assert_eq!(quiets(&mut events), [true]);
}

#[tokio::test(start_paused = true)]
async fn a_phone_without_slow_ping_keeps_the_10_s_pings_its_limit_needs() {
    let (peer, _events, mut remote) = connected(&[], false).await;
    assert_eq!(peer.cadence(), Cadence { every: PING_EVERY, limit: SILENCE_LIMIT });
    advance(PING_EVERY + ROUND).await;
    assert_eq!(pings(&mut remote).await, 1);
}

#[tokio::test(start_paused = true)]
async fn an_idle_phone_that_stops_answering_is_dropped_once_its_grace_runs_out() {
    let (peer, _events, _remote) = connected(&[SlowPing], true).await;
    advance(IDLE_SCREEN_OFF_PING_EVERY + IDLE_GRACE - TICK).await;
    assert!(!peer.is_closed());
    advance(2.0 * TICK + ROUND).await;
    assert!(peer.is_closed());
}

#[tokio::test(start_paused = true)]
async fn a_request_after_a_quiet_while_gives_the_phone_time_and_fails_soon_if_it_is_gone() {
    let quiet = IDLE_SCREEN_OFF_PING_EVERY - TICK;
    let (peer, _events, mut remote) = connected(&[SlowPing], true).await;
    advance(quiet).await;
    assert_eq!(pings(&mut remote).await, 0);
    let asked = peer.request("device.status", (), RequestOptions::default());
    assert_eq!(peer.cadence().every, PING_EVERY);
    advance(TICK + ROUND).await;
    // A ping goes with it, and the link stays up while the phone has time to answer.
    let sent = remote.json().await;
    assert_eq!(sent.iter().map(|m| m["t"].as_str().unwrap()).collect::<Vec<_>>(), ["device.status", "ping"]);
    remote.hear(json!({ "t": "ok", "re": sent[0]["id"] })).await;
    asked.await.unwrap();
    assert_eq!(peer.cadence().every, IDLE_SCREEN_OFF_PING_EVERY);

    advance(quiet).await;
    let gone = peer.request("device.status", (), RequestOptions::default());
    advance(SILENCE_LIMIT + ROUND).await;
    assert_eq!(gone.await.unwrap_err().msg, "Phone disconnected");
}

#[tokio::test(start_paused = true)]
async fn requests_that_go_unanswered_do_not_keep_renewing_a_quiet_phone() {
    let (peer, _events, _remote) = connected(&[SlowPing], true).await;
    advance(IDLE_SCREEN_OFF_PING_EVERY - TICK).await;
    for _ in 0..10 {
        let _ = peer.request("device.status", (), RequestOptions::timeout(Duration::from_secs(7))).await;
        advance(13_000.0).await;
    }
    assert!(peer.is_closed());
}

#[tokio::test(start_paused = true)]
async fn a_stream_keeps_the_usual_watch_while_the_screen_is_off_and_the_close_one_while_it_is_on() {
    let (peer, _events, mut remote) = connected(&[SlowPing], true).await;
    let _file = collect(&peer, 2, AcceptOptions::default());
    assert_eq!(peer.cadence().every, PING_EVERY);
    remote.hear(json!({ "t": "pong", "screenOff": false })).await;
    assert_eq!(peer.cadence().every, WATCH_PING_EVERY);
}

#[tokio::test(start_paused = true)]
async fn a_file_over_a_slow_route_is_judged_by_its_acks_and_one_whose_acks_stop_is_found() {
    let (peer, mut events, mut remote) = connected(&[SlowPing, FineAck], false).await;
    tokio::spawn(peer.send_stream(1, tokio::io::repeat(0), |_| {}));
    // 64 KB acked every 4 s: 16 KB/s.
    for i in 1..=10 {
        advance(4_000.0).await;
        remote.take().await;
        remote.hear(json!({ "t": "stream.ack", "stream": 1, "bytes": i * 64 * 1024 })).await;
    }
    advance(4_000.0 * SUSPECT_GAPS).await;
    assert!(quiets(&mut events).is_empty());
    advance(1_000.0).await;
    assert_eq!(quiets(&mut events), [true]);
    assert!(!peer.is_closed());
}

#[tokio::test(start_paused = true)]
async fn a_file_coming_in_slower_than_the_close_watch_allows_keeps_its_link() {
    let (peer, mut events, mut remote) = connected(&[SlowPing], false).await;
    let _file = collect(&peer, 2, AcceptOptions::default());
    for _ in 0..10 {
        advance(8_000.0).await;
        remote.chunk(2, &[0; 60_000]).await;
    }
    assert!(quiets(&mut events).is_empty());
    assert!(!peer.is_closed());
}

#[tokio::test(start_paused = true)]
async fn while_live_frames_come_a_ping_goes_every_10_s_and_a_quiet_live_link_drops_in_6_s() {
    let (peer, _events, mut remote) = connected(&[SlowPing], true).await;
    let _screen = collect(&peer, 2, AcceptOptions::LIVE);
    peer.set_live(true);
    for _ in 0..50 {
        advance(400.0).await;
        remote.chunk(2, &[0; 300]).await;
    }
    assert_eq!(pings(&mut remote).await, 2);
    advance(WATCH_PING_EVERY + 250.0).await;
    assert_eq!(pings(&mut remote).await, 1);
    advance(WATCH_SILENCE_LIMIT - WATCH_PING_EVERY - 250.0 - ROUND).await;
    assert!(!peer.is_closed());
    advance(1_000.0).await;
    assert!(peer.is_closed());
}
