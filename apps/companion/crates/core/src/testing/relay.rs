//! The relay in one process: rooms that join a phone and a computer, and the account connection.

use std::collections::HashMap;
use std::net::SocketAddr;
use std::sync::{Arc, Mutex};

use futures_util::{SinkExt, StreamExt};
use serde_json::{Value, json};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::mpsc::{UnboundedSender, unbounded_channel};
use tokio::task::JoinSet;
use tokio_tungstenite::accept_hdr_async;
use tokio_tungstenite::tungstenite::Message;
use tokio_tungstenite::tungstenite::handshake::server::{ErrorResponse, Request, Response};
use tokio_tungstenite::tungstenite::protocol::CloseFrame;

use super::Heard;
use crate::lock;
use crate::pair_uri::decode_component;
use crate::relay::account::AccountDevice;
use crate::relay::{PEER_LEFT, RelayAccess};

/// The region its rooms say they are in.
pub const REGION: &str = "apac-se";

type Socket = UnboundedSender<Message>;

#[derive(Default)]
struct Shared {
    refuse: Mutex<Option<u16>>,
    /// Who is in each room, by role.
    rooms: Mutex<HashMap<String, HashMap<String, Socket>>>,
    accounts: Mutex<Vec<Socket>>,
    joined: Heard<HashMap<String, String>>,
    calls: Heard<Value>,
    devices: Mutex<Vec<AccountDevice>>,
}

/// A relay on loopback. It ends, with every connection, when dropped.
pub struct FakeRelay {
    shared: Arc<Shared>,
    address: SocketAddr,
    _tasks: JoinSet<()>,
}

impl FakeRelay {
    pub async fn start() -> Self {
        let listener = TcpListener::bind("127.0.0.1:0").await.expect("a loopback port");
        let address = listener.local_addr().expect("a bound address");
        let shared = Arc::new(Shared::default());
        let mut tasks = JoinSet::new();
        let serving = shared.clone();
        tasks.spawn(async move {
            let mut sockets = JoinSet::new();
            while let Ok((stream, _)) = listener.accept().await {
                sockets.spawn(serving.clone().serve(stream));
            }
        });
        Self { shared, address, _tasks: tasks }
    }

    pub fn access(&self) -> RelayAccess {
        RelayAccess { url: format!("http://{}", self.address), token: "test".into() }
    }

    /// Turns new connections away with this HTTP status, or no more with `None`.
    pub fn refuse(&self, status: Option<u16>) {
        *lock(&self.shared.refuse) = status;
    }

    /// Who is in a room now: `phone`, `computer`.
    pub fn in_room(&self, room: &str) -> Vec<String> {
        let mut roles: Vec<_> = lock(&self.shared.rooms).get(room).into_iter().flat_map(|room| room.keys().cloned()).collect();
        roles.sort();
        roles
    }

    /// How many rooms anyone ever joined.
    pub fn rooms(&self) -> usize {
        lock(&self.shared.rooms).len()
    }

    /// The query of the next account connection (`key`, `role`, `name`, `platform`), and its token
    /// under `authorization`.
    pub async fn next_account(&self) -> HashMap<String, String> {
        self.shared.joined.next("an account connection", |_| true).await
    }

    /// The next `call` a device sent.
    pub async fn next_call(&self) -> Value {
        self.shared.calls.next("a call", |_| true).await
    }

    /// The devices on the account, told to every account connection now and later.
    pub fn set_devices(&self, devices: &[AccountDevice]) {
        *lock(&self.shared.devices) = devices.to_vec();
        self.tell_accounts(&self.shared.device_list());
    }

    /// Sends any message to every account connection, such as a phone's `pair`.
    pub fn tell_accounts(&self, message: &Value) {
        lock(&self.shared.accounts).retain(|account| account.send(Message::text(message.to_string())).is_ok());
    }

    /// Closes every account connection with this code.
    pub fn close_accounts(&self, code: u16) {
        for account in lock(&self.shared.accounts).drain(..) {
            let _ = account.send(close(code));
        }
    }
}

fn close(code: u16) -> Message {
    Message::Close(Some(CloseFrame { code: code.into(), reason: "".into() }))
}

impl Shared {
    fn device_list(&self) -> Value {
        let devices = lock(&self.devices);
        let device = |d: &AccountDevice| json!({ "key": d.key, "name": d.name, "platform": d.platform, "role": d.role, "since": d.since });
        json!({ "t": "devices", "devices": devices.iter().map(device).collect::<Vec<_>>() })
    }

    async fn serve(self: Arc<Self>, stream: TcpStream) {
        let refuse = *lock(&self.refuse);
        let mut path = String::new();
        let mut query = HashMap::new();
        let check = |request: &Request, response: Response| -> Result<Response, ErrorResponse> {
            if let Some(status) = refuse {
                let mut refusal = ErrorResponse::new(None);
                *refusal.status_mut() = status.try_into().expect("an HTTP status");
                return Err(refusal);
            }
            path = request.uri().path().to_owned();
            let pairs = request.uri().query().unwrap_or_default().split('&').filter_map(|pair| pair.split_once('='));
            query = pairs.map(|(name, value)| (name.to_owned(), decode_component(value))).collect();
            let token = request.headers().get("authorization").and_then(|token| token.to_str().ok());
            query.insert("authorization".into(), token.unwrap_or_default().to_owned());
            Ok(response)
        };
        let Ok(mut ws) = accept_hdr_async(stream, check).await else { return };
        let (socket, mut to_send) = unbounded_channel();
        let room = (path == "/v1/connect").then(|| (query["room"].clone(), query["role"].clone()));
        match &room {
            Some((room, role)) => self.join(room, role, socket.clone()),
            None => {
                let _ = socket.send(Message::text(self.device_list().to_string()));
                lock(&self.accounts).push(socket.clone());
                self.joined.push(query);
            }
        }
        loop {
            tokio::select! {
                message = ws.next() => match (message, &room) {
                    (Some(Ok(message @ (Message::Text(_) | Message::Binary(_)))), Some((room, role))) => self.pass(room, role, message),
                    (Some(Ok(Message::Text(text))), None) => self.calls.push(serde_json::from_str(&text).unwrap_or_default()),
                    (Some(Ok(_)), _) => {}
                    (Some(Err(_)) | None, _) => break,
                },
                Some(message) = to_send.recv() => if ws.send(message).await.is_err() {
                    break;
                },
            }
        }
        if let Some((room, role)) = room {
            self.pass(&room, &role, close(PEER_LEFT));
            if let Some(room) = lock(&self.rooms).get_mut(&room) {
                room.retain(|_, there| !there.same_channel(&socket));
            }
        }
    }

    fn join(&self, room: &str, role: &str, socket: Socket) {
        let mut rooms = lock(&self.rooms);
        let room = rooms.entry(room.to_owned()).or_default();
        let peer = Message::text(json!({ "t": "peer" }).to_string());
        let mut others = room.iter().filter(|(other, _)| *other != role).peekable();
        let first = match others.peek() {
            Some(_) => peer.clone(),
            None => Message::text(json!({ "t": "wait", "region": REGION }).to_string()),
        };
        others.for_each(|(_, other)| drop(other.send(peer.clone())));
        let _ = socket.send(first);
        room.insert(role.to_owned(), socket);
    }

    /// Hands a message to the other side of the room.
    fn pass(&self, room: &str, role: &str, message: Message) {
        let rooms = lock(&self.rooms);
        for (_, other) in rooms.get(room).into_iter().flatten().filter(|(other, _)| *other != role) {
            let _ = other.send(message.clone());
        }
    }
}
