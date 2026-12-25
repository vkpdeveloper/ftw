//! The account connection (docs/companion-protocol-relay.md, "Your devices"): one WebSocket to the
//! relay while signed in, through which this computer sees every device signed in with the same
//! Google account, calls a phone into the pair's room, and hears a phone ask to pair.

use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_types::Millis;
use serde_json::{Value, json};
use tokio::sync::mpsc::{UnboundedReceiver, UnboundedSender, unbounded_channel};
use tokio::task::AbortHandle;
use tokio::time::{Instant, sleep};
use tokio_tungstenite::tungstenite::Message;

use super::web_socket::WebSocket;
use super::{REPLACED, RelayAccess, RelayError, RelayRole};
use crate::pair_uri::encode_component;
use crate::{hex, lock};

const MIN_RETRY: Duration = Duration::from_secs(2);
const MAX_RETRY: Duration = Duration::from_secs(5 * 60);
/// A connection that lasted this long and closed was no failure: it opens again at once.
const STEADY: Duration = Duration::from_secs(60);
const OPEN_WITHIN: Duration = Duration::from_secs(10);

/// A device on the account, connected now, as the relay lists it.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct AccountDevice {
    /// Its static public key, lowercase hex: the same device on every route.
    pub key: String,
    pub name: String,
    pub platform: String,
    pub role: RelayRole,
    /// When its connection opened (Unix ms): a new value means it just came back.
    pub since: Millis,
}

/// The relay's `devices`, checked: it crossed a network. Broken entries are left out; `None` when
/// it is no list at all.
fn devices_of(value: &Value) -> Option<Vec<AccountDevice>> {
    let text = |item: &Value, field: &str| item[field].as_str().unwrap_or_default().to_owned();
    let device = |item: &Value| {
        Some(AccountDevice {
            key: item["key"].as_str().filter(|key| is_key(key))?.to_owned(),
            name: text(item, "name"),
            platform: text(item, "platform"),
            role: match item["role"].as_str()? {
                "phone" => RelayRole::Phone,
                "computer" => RelayRole::Computer,
                _ => return None,
            },
            since: item["since"].as_f64()? as Millis,
        })
    };
    Some(value.as_array()?.iter().filter_map(device).collect())
}

fn is_key(text: &str) -> bool {
    hex::decode::<32>(text).is_some_and(|key| hex::encode(&key) == text)
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum AccountEvent {
    /// Every new list, and an empty one when the connection is lost.
    Devices(Vec<AccountDevice>),
    /// The phone with this key asks this computer to pair.
    Pair(String),
    /// The relay turned the token away (401): signed out. Nothing opens again until a
    /// [`RelayAccount::kick`].
    Refused,
}

pub struct AccountOptions {
    /// Where the relay is and the token; `None` while signed out, and then nothing is open.
    pub access: Box<dyn Fn() -> Option<RelayAccess> + Send + Sync>,
    /// This device's static public key, hex.
    pub key: String,
    pub name: String,
    pub platform: String,
    pub role: RelayRole,
    /// 30 s in the app.
    pub ping_every: Duration,
}

#[derive(Default)]
struct State {
    running: bool,
    /// Goes up with each kick and stop: a connection of an earlier one is not heard any more.
    epoch: u64,
    task: Option<AbortHandle>,
    devices: Vec<AccountDevice>,
    /// Set while the connection is open.
    calls: Option<UnboundedSender<Message>>,
}

struct Shared {
    options: AccountOptions,
    events: UnboundedSender<AccountEvent>,
    state: Mutex<State>,
}

impl Shared {
    fn set_devices(&self, state: &mut State, devices: Vec<AccountDevice>) {
        if devices.is_empty() && state.devices.is_empty() {
            return;
        }
        state.devices.clone_from(&devices);
        let _ = self.events.send(AccountEvent::Devices(devices));
    }

    /// Runs `change` unless a kick or stop came since `epoch`; whether it ran.
    fn current(&self, epoch: u64, change: impl FnOnce(&mut State)) -> bool {
        let mut state = lock(&self.state);
        let current = state.epoch == epoch;
        if current {
            change(&mut state);
        }
        current
    }

    fn heard(&self, epoch: u64, text: &str) {
        let Ok(message) = serde_json::from_str::<Value>(text) else { return };
        self.current(epoch, |state| match message["t"].as_str() {
            Some("devices") => {
                if let Some(devices) = devices_of(&message["devices"]) {
                    self.set_devices(state, devices);
                }
            }
            Some("pair") => {
                if let Some(from) = message["from"].as_str().filter(|from| is_key(from)) {
                    let _ = self.events.send(AccountEvent::Pair(from.to_owned()));
                }
            }
            _ => {}
        });
    }

    /// One connection, until it ends. Returns when it opened, and its close code.
    async fn connection(&self, epoch: u64, access: &RelayAccess) -> Result<(Instant, Option<u16>), RelayError> {
        let AccountOptions { key, role, platform, name, ping_every, .. } = &self.options;
        let (platform, name) = (encode_component(platform), encode_component(name));
        let path = format!("/v1/account?key={key}&role={}&platform={platform}&name={name}", role.as_str());
        let mut ws = WebSocket::open(access, &path, OPEN_WITHIN, *ping_every).await?;
        let opened = Instant::now();
        let (calls, mut to_send) = unbounded_channel();
        self.current(epoch, |state| state.calls = Some(calls));
        loop {
            tokio::select! {
                message = ws.next() => match message {
                    Some(Ok(Message::Text(text))) => self.heard(epoch, &text),
                    Some(Ok(_)) => {}
                    Some(Err(_)) | None => return Ok((opened, ws.close_code)),
                },
                // Sent on the next turn of the loop, as reading does the writing too.
                Some(call) = to_send.recv() => ws.queue(call),
            }
        }
    }

    async fn run(self: Arc<Self>, epoch: u64) {
        let mut retry = MIN_RETRY;
        while let Some(access) = (self.options.access)() {
            let ended = self.connection(epoch, &access).await;
            let current = self.current(epoch, |state| {
                state.calls = None;
                self.set_devices(state, Vec::new());
                if matches!(ended, Err(RelayError::Refused(401))) {
                    let _ = self.events.send(AccountEvent::Refused);
                }
            });
            if !current {
                return;
            }
            let wait = match ended {
                // Another connection with this key took over: two of these fighting would only
                // replace each other.
                Err(RelayError::Refused(401)) | Ok((_, Some(REPLACED))) => return,
                Ok((opened, _)) if opened.elapsed() >= STEADY => Duration::ZERO,
                _ => retry,
            };
            retry = if wait.is_zero() { MIN_RETRY } else { (retry * 2).min(MAX_RETRY) };
            sleep(wait).await;
        }
    }
}

/// The connection, kept open while signed in from [`RelayAccount::start`] until it is stopped or
/// dropped.
pub struct RelayAccount(Arc<Shared>);

impl RelayAccount {
    pub fn new(options: AccountOptions) -> (Self, UnboundedReceiver<AccountEvent>) {
        let (events, receiver) = unbounded_channel();
        (Self(Arc::new(Shared { options, events, state: Mutex::default() })), receiver)
    }

    /// Opens the connection while signed in, and keeps it open. Must be called inside a tokio runtime.
    pub fn start(&self) {
        lock(&self.0.state).running = true;
        self.kick();
    }

    pub fn stop(&self) {
        let mut state = lock(&self.0.state);
        state.running = false;
        self.drop_connection(&mut state);
    }

    /// A change of network, a wake, or signing in or out: a new connection now, or none while
    /// signed out.
    pub fn kick(&self) {
        let mut state = lock(&self.0.state);
        if state.running {
            self.drop_connection(&mut state);
            let run = self.0.clone().run(state.epoch);
            state.task = Some(tokio::spawn(run).abort_handle());
        }
    }

    fn drop_connection(&self, state: &mut State) {
        state.epoch += 1;
        state.calls = None;
        if let Some(task) = state.task.take() {
            task.abort();
        }
        self.0.set_devices(state, Vec::new());
    }

    pub fn is_connected(&self) -> bool {
        lock(&self.0.state).calls.is_some()
    }

    pub fn devices(&self) -> Vec<AccountDevice> {
        lock(&self.0.state).devices.clone()
    }

    /// The device with this key, while it is on the account.
    pub fn device(&self, key: &str) -> Option<AccountDevice> {
        lock(&self.0.state).devices.iter().find(|device| device.key == key).cloned()
    }

    /// Calls the phone `to` into the room in `region` (`pair`: to pair). False while not connected.
    pub fn call(&self, to: &str, region: &str, pair: bool) -> bool {
        let mut call = json!({ "t": "call", "to": to, "region": region });
        if pair {
            call["pair"] = true.into();
        }
        let state = lock(&self.0.state);
        state.calls.as_ref().is_some_and(|calls| calls.send(Message::text(call.to_string())).is_ok())
    }
}

impl Drop for RelayAccount {
    fn drop(&mut self) {
        self.stop();
    }
}
