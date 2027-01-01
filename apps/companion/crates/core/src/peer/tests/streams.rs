use super::super::streams::*;
use super::*;
use crate::ack_window::{FINE_ACK_EVERY, START_WINDOW};
use crate::testing::{collect, pair};
use Feature::FineAck;

/// Frame length, tag, kind and stream id of a chunk.
const OVERHEAD: usize = 2 + 16 + 5;

fn chunk_bytes(messages: &[Vec<u8>]) -> usize {
    messages.iter().filter(|message| message[0] == KIND_STREAM).map(|message| message.len() - 5).sum()
}

#[tokio::test(start_paused = true)]
async fn live_streams_are_acked_every_32_kb_and_files_every_megabyte_or_64_kb_with_fine_ack() {
    for (features, file_acks) in [(&[FineAck][..], vec![80_000, 160_000, 240_000]), (&[], vec![])] {
        let (peer, _events, mut remote) = connected(features, false).await;
        let _file = collect(&peer, 2, AcceptOptions::default());
        // A file acked often for fineAck is not live: files going out keep their usual room.
        assert_eq!(peer.stream_room(), MAX_QUEUED_STREAM_BYTES);
        let _live = collect(&peer, 4, AcceptOptions::LIVE);
        for _ in 0..12 {
            remote.chunk(2, &[1; 20_000]).await;
        }
        advance(80.0).await;
        assert_eq!(remote.acks(2).await, file_acks);
        for _ in 0..10 {
            remote.chunk(4, &[1; 20_000]).await;
        }
        assert_eq!(remote.acks(4).await, [40_000, 80_000, 120_000, 160_000, 200_000]);
        remote.chunk(2, &vec![1; 1_020_000]).await;
        assert_eq!(remote.acks(2).await.last(), Some(if file_acks.is_empty() { &1_080_000 } else { &1_200_000 }));
    }
    assert_eq!(FINE_ACK_EVERY, 65_536);
}

#[tokio::test(start_paused = true)]
async fn a_file_written_too_slowly_is_acked_8_mb_past_its_writer_and_on_as_that_catches_up() {
    const MB: u64 = 1024 * 1024;
    for (features, every) in [(&[FineAck][..], FINE_ACK_EVERY), (&[], MB)] {
        let (peer, _events, mut remote) = connected(features, false).await;
        peer.accept_file(2, |_| {}, |_| {});
        remote.chunk(2, &vec![1; 12 << 20]).await;
        let last = *remote.acks(2).await.last().unwrap();
        assert!(last <= MAX_UNWRITTEN && last + every > MAX_UNWRITTEN, "{last}");
        // No chunk comes any more, only word of the writer.
        peer.file_written(2, MB);
        assert_eq!(remote.acks(2).await, [MAX_UNWRITTEN + MB]);
        peer.file_written(2, 12 * MB);
        assert_eq!(remote.acks(2).await, [12 * MB]);
    }
}

#[tokio::test(start_paused = true)]
async fn what_a_moving_screen_left_waiting_is_acked_once_it_goes_quiet() {
    let (peer, _events, mut remote) = connected(&[], false).await;
    let _live = collect(&peer, 2, AcceptOptions::LIVE);
    remote.chunk(2, &[0; 40_000]).await;
    remote.chunk(2, &[0; 20_000]).await;
    advance(QUIET_ACK - 10.0).await;
    remote.chunk(2, &[0; 1_000]).await;
    advance(QUIET_ACK - 10.0).await;
    assert_eq!(remote.acks(2).await, [40_000]);
    advance(20.0).await;
    assert_eq!(remote.acks(2).await, [61_000]);
    advance(QUIET_ACK * 4.0).await;
    assert!(remote.acks(2).await.is_empty());
    remote.chunk(2, &[0; QUIET_ACK_MIN_BYTES as usize]).await;
    peer.cancel_incoming(2);
    advance(LAZY_ACK * 2.0).await;
    let sent = remote.json().await;
    assert!(sent.iter().any(|m| m["t"] == "stream.cancel") && sent.iter().all(|m| m["t"] != "stream.ack"));
}

#[tokio::test(start_paused = true)]
async fn a_still_screen_repeating_small_frames_is_acked_every_few_seconds() {
    let (peer, _events, mut remote) = connected(&[], false).await;
    let _live = collect(&peer, 2, AcceptOptions::LIVE);
    for _ in 0..10 {
        remote.chunk(2, &[0; 400]).await;
        advance(1_000.0).await;
    }
    // Ten frames in ten seconds: two acks, each for all that came, not ten.
    assert_eq!(remote.acks(2).await, [2_000, 4_000]);
}

#[tokio::test(start_paused = true)]
async fn a_file_ends_well_only_with_its_checksum_and_a_live_stream_as_it_comes() {
    let good = hex_sha(&[3; 5_000]);
    let live = AcceptOptions { live: Some(true), ..AcceptOptions::default() };
    for (options, end, ok) in [
        (AcceptOptions::default(), json!({ "t": "stream.end", "stream": 2, "sha256": good }), true),
        (AcceptOptions::default(), json!({ "t": "stream.end", "stream": 2, "sha256": hex_sha(&[4; 5_000]) }), false),
        (AcceptOptions::default(), json!({ "t": "stream.end", "stream": 2 }), false),
        (AcceptOptions::LIVE, json!({ "t": "stream.end", "stream": 2, "sha256": "not-checked" }), true),
        (live, json!({ "t": "stream.end", "stream": 2 }), true),
        (AcceptOptions::LIVE, json!({ "t": "stream.cancel", "stream": 2 }), false),
    ] {
        let (peer, _events, mut remote) = connected(&[], false).await;
        let got = collect(&peer, 2, options);
        remote.chunk(2, &[3; 5_000]).await;
        remote.hear(end.clone()).await;
        assert_eq!(got.await, ok.then(|| vec![3; 5_000]), "{end}");
    }
}

fn hex_sha(bytes: &[u8]) -> String {
    crate::hex::encode(&crate::noise::sha256(&[bytes]))
}

#[tokio::test(start_paused = true)]
async fn a_stream_that_came_and_ended_before_anyone_accepted_it_is_kept_for_10_s() {
    let (peer, _events, mut remote) = connected(&[], false).await;
    let bytes = [7; 130_000];
    for stream in [2, 4] {
        remote.chunk(stream, &bytes).await;
        remote.hear(json!({ "t": "stream.end", "stream": stream, "sha256": hex_sha(&bytes) })).await;
    }
    advance(9_000.0).await;
    assert_eq!(collect(&peer, 2, AcceptOptions::default()).await.as_deref(), Some(&bytes[..]));
    advance(1_100.0).await;
    let late = collect(&peer, 4, AcceptOptions::default());
    peer.close();
    assert_eq!(late.await, None);
}

#[tokio::test(start_paused = true)]
async fn a_sink_may_cancel_its_own_stream_and_hears_nothing_more() {
    let (peer, _events, mut remote) = connected(&[], false).await;
    let calls = Arc::new(Mutex::new(Vec::new()));
    let (on_data, on_end, own) = (calls.clone(), calls.clone(), peer.clone());
    let data = move |chunk: bytes::Bytes| {
        lock(&on_data).push(chunk.len().to_string());
        own.cancel_incoming(2);
    };
    peer.accept_stream(2, sink(data, move |ok| lock(&on_end).push(ok.to_string())), AcceptOptions::default());
    remote.chunk(2, &[0; 100]).await;
    remote.chunk(2, &[0; 200]).await;
    assert_eq!(*lock(&calls), ["100", "false"]);
    assert_eq!(remote.json().await, [json!({ "t": "stream.cancel", "stream": 2 })]);
}

/// A file of `chunks` full chunks to a phone whose connection holds almost nothing until it reads.
async fn stalled(chunks: usize) -> (Peer, Remote, tokio::task::JoinHandle<std::io::Result<bool>>) {
    let (peer, events, remote) = connect(Side::Desktop, 1024).await;
    // Nobody reads the events here.
    drop(events);
    let sending = tokio::spawn(peer.send_stream(peer.alloc_stream(), std::io::Cursor::new(vec![1; chunks * MAX_STREAM_CHUNK]), |_| {}));
    settle().await;
    (peer, remote, sending)
}

#[tokio::test(start_paused = true)]
async fn a_file_queues_512_kb_alone_and_64_kb_while_something_live_waits_behind_it() {
    let most = |room: usize| room - 1024..=room + MAX_STREAM_CHUNK + OVERHEAD;
    let (peer, mut remote, sending) = stalled(30).await;
    assert!(most(MAX_QUEUED_STREAM_BYTES).contains(&peer.pending_bytes()), "{}", peer.pending_bytes());
    // A share starts mid-file: the queue is short from the next refill on, and grows back after it.
    let share = collect(&peer, 2, AcceptOptions::LIVE);
    let mut got = Vec::new();
    while peer.pending_bytes() > *most(LIVE_QUEUED_STREAM_BYTES).end() {
        got.extend(remote.read_once().await);
    }
    for _ in 0..200 {
        got.extend(remote.read_once().await);
        assert!(peer.pending_bytes() <= *most(LIVE_QUEUED_STREAM_BYTES).end());
    }
    // A touch goes out at once, behind only that much.
    peer.send("control.tap", json!({ "x": 1 }));
    let before = chunk_bytes(&got);
    while !got.iter().any(|message| message[0] == KIND_JSON) {
        got.extend(remote.read_once().await);
    }
    assert!(chunk_bytes(&got) - before <= *most(LIVE_QUEUED_STREAM_BYTES).end());
    peer.cancel_incoming(2);
    assert_eq!(share.await, None);
    got.extend(remote.take().await);
    assert!(sending.await.unwrap().unwrap());
    got.extend(remote.take().await);
    assert_eq!(chunk_bytes(&got), 30 * MAX_STREAM_CHUNK);
    let end = Wire::from_json(&got.last().unwrap()[1..]).unwrap();
    assert_eq!((end.t.as_str(), end.str("sha256").unwrap()), ("stream.end", &*hex_sha(&vec![1; 30 * MAX_STREAM_CHUNK])));
}

impl Remote {
    /// Reads what fits the connection at once, which lets the peer write as much more.
    async fn read_once(&mut self) -> Vec<Vec<u8>> {
        self.frames.fill(&mut self.stream).await.unwrap();
        settle().await;
        let mut messages = Vec::new();
        while let Some(mut frame) = self.frames.next_frame() {
            let size = self.receive.open_in_place(&[], &mut frame).unwrap();
            messages.push(frame[..size].to_vec());
        }
        messages
    }
}

#[tokio::test(start_paused = true)]
async fn a_request_waiting_for_its_answer_shortens_the_queue_but_not_one_that_names_a_stream() {
    let (peer, _events, mut remote) = connected(&[], false).await;
    let _put = peer.request("files.put", json!({ "path": "/x", "stream": 3 }), RequestOptions::default());
    assert_eq!(peer.stream_room(), MAX_QUEUED_STREAM_BYTES);
    let list = peer.request("files.list", json!({ "path": "/" }), RequestOptions::default());
    assert_eq!(peer.stream_room(), LIVE_QUEUED_STREAM_BYTES);
    let id = remote.json().await.pop().unwrap()["id"].clone();
    remote.hear(json!({ "t": "ok", "re": id })).await;
    assert_eq!(peer.stream_room(), MAX_QUEUED_STREAM_BYTES);
    list.await.unwrap();
}

#[tokio::test(start_paused = true)]
async fn a_cancel_from_either_side_or_a_close_stops_a_file_waiting_for_room() {
    let (peer, _remote, sending) = stalled(35).await;
    peer.cancel_outgoing(1);
    assert!(!sending.await.unwrap().unwrap());

    let (_peer, mut remote, sending) = stalled(35).await;
    remote.hear(json!({ "t": "stream.cancel", "stream": 1 })).await;
    assert!(!sending.await.unwrap().unwrap());

    let (peer, _remote, sending) = stalled(35).await;
    peer.close();
    assert!(!sending.await.unwrap().unwrap());
    assert!(!peer.send_stream(3, &b"late"[..], |_| {}).await.unwrap());
}

#[tokio::test(start_paused = true)]
async fn a_file_waits_at_the_start_window_for_fine_acks_and_at_4_mb_for_others() {
    for (features, window) in [(&[FineAck][..], START_WINDOW as usize), (&[], 4 << 20)] {
        let (peer, _events, mut remote) = connected(features, false).await;
        let sending = tokio::spawn(peer.send_stream(1, tokio::io::repeat(1), |_| {}));
        let sent = chunk_bytes(&remote.take().await);
        assert!((window..=window + MAX_STREAM_CHUNK).contains(&sent), "{sent}");
        remote.hear(json!({ "t": "stream.ack", "stream": 1, "bytes": sent })).await;
        assert!(chunk_bytes(&remote.take().await) >= window);
        sending.abort();
    }
}

#[tokio::test]
async fn two_files_at_once_and_messages_in_between_all_arrive_whole() {
    let ((computer, _), (phone, mut events)) = pair().await;
    let file = |size: usize, step: usize| (0..size).map(|i| (i * step % 251) as u8).collect::<Vec<_>>();
    let files = [file(6 << 20, 31), file((3 << 20) + 17, 7)];
    let streams = [computer.alloc_stream(), computer.alloc_stream()];
    assert_eq!((streams, phone.alloc_stream()), ([1, 3], 2));
    let got = streams.map(|stream| collect(&phone, stream, AcceptOptions::default()));
    let sends = [0, 1].map(|i| computer.send_stream(streams[i], &files[i][..], |_| {}));
    for i in 0..20 {
        computer.send("note", json!({ "i": i }));
    }
    let ([a, b], [c, d]) = (sends, got);
    let (a, b, c, d) = tokio::join!(a, b, c, d);
    assert!(a.unwrap() && b.unwrap());
    assert!(c.as_ref() == Some(&files[0]) && d.as_ref() == Some(&files[1]));
    for i in 0..20 {
        assert_eq!(events.recv().await, Some(PeerEvent::Message(Wire::new("note", json!({ "i": i })))));
    }
}
