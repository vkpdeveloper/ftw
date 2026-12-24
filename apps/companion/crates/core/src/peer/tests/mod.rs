//! One real peer; the other side is the test itself, which sees and says plain transport messages.

mod messages;
mod streams;
mod watch;

use std::convert::Infallible;
use std::time::Duration;

use futures_util::FutureExt;
use serde_json::{Value, json};
use tokio::io::{AsyncWriteExt, DuplexStream, duplex};
use tokio::time::sleep;

use super::*;
use crate::framing::FrameReader;
use crate::noise::{CipherState, KeyPair};
use crate::session::{initiate, respond};
use crate::wire::{KIND_JSON, KIND_JSON_Z, KIND_STREAM, decode_body};

struct Remote {
    stream: DuplexStream,
    frames: FrameReader,
    send: CipherState,
    receive: CipherState,
}

/// A peer on `side`, over a connection that holds `buffer` bytes each way.
async fn connect(side: Side, buffer: usize) -> (Peer, PeerEvents, Remote) {
    let (near, far) = duplex(buffer);
    let (key, other) = (KeyPair::generate(), KeyPair::generate());
    let (computer, phone) = tokio::join!(initiate(near, &key, |_, _| Ok::<_, Infallible>(Vec::new())), respond(far, &other, b""));
    let (computer, phone) = (computer.unwrap(), phone.unwrap());
    let (ours, theirs) = if side == Side::Desktop { (computer, phone) } else { (phone, computer) };
    let (peer, events) = Peer::start(ours, side);
    let Session { stream, reader, keys, .. } = theirs;
    (peer, events, Remote { stream, frames: reader, send: keys.send, receive: keys.receive })
}

/// A computer's peer whose phone said hello with `features` and answered a ping at once.
async fn connected(features: &[Feature], screen_off: bool) -> (Peer, PeerEvents, Remote) {
    let (peer, mut events, mut remote) = connect(Side::Desktop, 1 << 20).await;
    remote.hello(features).await;
    remote.hear(json!({ "t": "pong", "screenOff": screen_off })).await;
    remote.take().await;
    assert!(matches!(events.try_recv(), Ok(PeerEvent::Message(_))));
    (peer, events, remote)
}

/// Lets the peer's tasks do all they can now, with no time going by.
async fn settle() {
    for _ in 0..30 {
        tokio::task::yield_now().await;
    }
}

async fn advance(ms: f64) {
    sleep(Duration::from_secs_f64(ms / 1000.0)).await;
    settle().await;
}

impl Remote {
    async fn say(&mut self, plaintext: &[u8]) {
        let mut frame = Vec::new();
        self.send.encrypt_frame(&[plaintext], &mut frame).unwrap();
        self.stream.write_all(&frame).await.unwrap();
        settle().await;
    }

    async fn hear(&mut self, message: Value) {
        self.say(&[&[KIND_JSON], message.to_string().as_bytes()].concat()).await;
    }

    async fn hello(&mut self, features: &[Feature]) {
        let features: Vec<_> = features.iter().map(|feature| feature.as_str()).collect();
        self.hear(json!({ "t": "hello", "v": 1, "features": features })).await;
    }

    async fn chunk(&mut self, stream: u8, bytes: &[u8]) {
        for part in bytes.chunks(MAX_STREAM_CHUNK) {
            self.say(&[&[KIND_STREAM, 0, 0, 0, stream], part].concat()).await;
        }
    }

    /// Every message the peer has sent by now, stream chunks and all.
    async fn take(&mut self) -> Vec<Vec<u8>> {
        settle().await;
        while matches!(self.frames.fill(&mut self.stream).now_or_never(), Some(Ok(1..))) {
            settle().await;
        }
        let mut messages = Vec::new();
        while let Some(mut frame) = self.frames.next_frame() {
            let size = self.receive.open_in_place(&[], &mut frame).unwrap();
            messages.push(frame[..size].to_vec());
        }
        messages
    }

    /// The JSON messages among them.
    async fn json(&mut self) -> Vec<Value> {
        let messages = self.take().await;
        let json = messages.into_iter().filter(|message| message[0] != KIND_STREAM);
        json.map(|message| serde_json::from_slice(&decode_body(message[0], message[1..].to_vec()).unwrap()).unwrap()).collect()
    }

    /// The totals of the acks sent for `stream`.
    async fn acks(&mut self, stream: u32) -> Vec<u64> {
        let acks = self.json().await.into_iter().filter(|m| m["t"] == "stream.ack" && m["stream"] == stream);
        acks.map(|m| m["bytes"].as_u64().unwrap()).collect()
    }
}
