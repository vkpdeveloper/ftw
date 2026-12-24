//! Deep mode on this computer: closes chosen apps when they come to the front, and tells the browser extension which
//! sites to block.

use std::collections::HashMap;
use std::sync::{Arc, Mutex};

use calm_types::Millis;
use calm_types::protocol::DeepState;
use serde_json::{Value, json};
use tokio::sync::watch;

use crate::activity::FrontApp;
use crate::around::App;
use crate::machine::Machine;
use crate::{Task, lock};

mod bridge;

pub use bridge::PORT;

/// The same app closed again this soon is not told again.
const TELL_EVERY_MS: Millis = 30_000;
/// The longest text the extension may send to the phone.
const MAX_SEND_TEXT: usize = 100_000;

/// What the extension's right-click menus send to the phone: a link to open there, or text to copy.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum FromBrowser {
    Link(String),
    Text(String),
}

/// What deep mode tells the app.
pub trait Listener: Send + Sync {
    /// This app was closed; deep mode runs until then, if it has an end.
    fn blocked(&self, app: &str, until: Option<Millis>);
    fn send(&self, sent: FromBrowser);
}

#[derive(Default)]
struct State {
    deep: Option<DeepState>,
    closed: HashMap<String, Millis>,
    clients: usize,
    server: Option<Task>,
}

/// What each connected extension waits for.
#[derive(Clone, Copy, Default, PartialEq)]
struct News {
    /// The state to send changed.
    state: u64,
    /// The key changed: everyone out.
    key: u64,
}

pub struct Deep {
    app: Arc<dyn App>,
    machine: Arc<dyn Machine>,
    listener: Box<dyn Listener>,
    news: watch::Sender<News>,
    state: Mutex<State>,
}

impl Deep {
    pub fn new(app: Arc<dyn App>, machine: Arc<dyn Machine>, listener: impl Listener + 'static) -> Arc<Self> {
        Arc::new(Self { app, machine, listener: Box::new(listener), news: watch::Sender::default(), state: Mutex::default() })
    }

    pub fn active(&self) -> bool {
        self.running(lock(&self.state).deep.as_ref())
    }

    fn running(&self, deep: Option<&DeepState>) -> bool {
        deep.is_some_and(|deep| deep.active && deep.ends_at.is_none_or(|end| end == 0 || end > self.machine.now()))
    }

    pub fn extension_connected(&self) -> bool {
        lock(&self.state).clients > 0
    }

    pub fn update(&self, deep: Option<DeepState>) {
        lock(&self.state).deep = deep;
        self.settings_changed();
    }

    /// Told each app the activity tracker reads in front.
    pub fn check(&self, front: &FrontApp) {
        if !self.active() || front.pid == std::process::id() {
            return;
        }
        let name = front.name.to_lowercase();
        if !self.app.settings().blocked_apps.iter().any(|blocked| blocked.to_lowercase() == name) || !self.machine.end_app(front.pid) {
            return;
        }
        let now = self.machine.now();
        let (last, until) = {
            let mut state = lock(&self.state);
            (state.closed.insert(front.name.clone(), now), state.deep.as_ref().and_then(|deep| deep.ends_at))
        };
        if last.is_none_or(|last| now - last > TELL_EVERY_MS) {
            self.listener.blocked(&front.name, until);
        }
    }

    /// The blocked sites changed: the extensions hear of it.
    pub fn settings_changed(&self) {
        self.news.send_modify(|news| news.state += 1);
    }

    /// The extension's key changed: whoever has the old one is out.
    pub fn drop_extensions(&self) {
        self.news.send_modify(|news| news.key += 1);
    }

    fn message(&self) -> String {
        let sites = &self.app.settings().blocked_sites;
        let state = lock(&self.state);
        let deep = state.deep.as_ref();
        let (goal, ends_at) = (deep.and_then(|d| d.goal.as_deref()), deep.and_then(|d| d.ends_at));
        json!({ "type": "state", "active": self.running(deep), "goal": goal, "endsAt": ends_at, "sites": sites }).to_string()
    }
}

/// `{ type: 'send', kind, value }` from the browser extension, or `None` for anything else (its pings). Lengths are
/// counted as the extension counts them.
fn parse_send(text: &str) -> Option<FromBrowser> {
    let fits = |text: &str, most| text.len() <= most || text.encode_utf16().count() <= most;
    if !fits(text, MAX_SEND_TEXT + 1000) {
        return None;
    }
    let message: Value = serde_json::from_str(text).ok()?;
    let value = message["value"].as_str().filter(|value| !value.trim().is_empty() && fits(value, MAX_SEND_TEXT))?;
    match (message["type"].as_str()?, message["kind"].as_str()?) {
        ("send", "link") => Some(FromBrowser::Link(value.to_owned())),
        ("send", "text") => Some(FromBrowser::Text(value.to_owned())),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use std::sync::atomic::Ordering;
    use std::time::Duration;

    use futures_util::{SinkExt, StreamExt};
    use tokio::net::TcpStream;
    use tokio_tungstenite::tungstenite::client::IntoClientRequest;
    use tokio_tungstenite::tungstenite::{Error, Message};
    use tokio_tungstenite::{WebSocketStream, client_async};

    use super::*;
    use crate::fakes::{FakeApp, FakeMachine};

    #[derive(Clone, Default)]
    struct Told(Arc<Mutex<Vec<String>>>);
    impl Listener for Told {
        fn blocked(&self, app: &str, until: Option<Millis>) {
            lock(&self.0).push(format!("{app} until {until:?}"));
        }
        fn send(&self, sent: FromBrowser) {
            lock(&self.0).push(format!("{sent:?}"));
        }
    }

    fn setup() -> (Arc<FakeApp>, Arc<FakeMachine>, Told, Arc<Deep>) {
        let app = FakeApp::new(|settings| {
            settings.blocked_apps = vec!["Steam".into()];
            settings.blocked_sites = vec!["x.com".into()];
        });
        let (machine, told) = (Arc::new(FakeMachine::default()), Told::default());
        (app.clone(), machine.clone(), told.clone(), Deep::new(app, machine, told))
    }

    fn deep_until(ends_at: Option<Millis>) -> Option<DeepState> {
        Some(DeepState { active: true, goal: Some("Write".into()), ends_at, started_at: None })
    }

    #[tokio::test(start_paused = true)]
    async fn a_blocked_app_is_closed_each_time_and_told_of_now_and_then() {
        let (_, machine, told, deep) = setup();
        let steam = FrontApp { name: "steam".into(), pid: 7 };
        deep.check(&steam);
        assert!(lock(&machine.ended).is_empty());

        let end = machine.now() + 60_000;
        deep.update(deep_until(Some(end)));
        deep.check(&steam);
        deep.check(&steam);
        deep.check(&FrontApp { name: "Mail".into(), pid: 8 });
        deep.check(&FrontApp { name: "Steam".into(), pid: std::process::id() });
        assert_eq!(*lock(&machine.ended), [7, 7]);
        assert_eq!(*lock(&told.0), [format!("steam until {:?}", Some(end))]);
        tokio::time::sleep(Duration::from_secs(31)).await;
        deep.check(&steam);
        assert_eq!(lock(&told.0).len(), 2);
        // Its time is over, even before the phone says so.
        tokio::time::sleep(Duration::from_secs(30)).await;
        deep.check(&steam);
        assert_eq!(lock(&machine.ended).len(), 3);
    }

    #[test]
    fn only_a_send_message_from_the_extension_is_sent_on() {
        let send = |kind: &str, value: &str| parse_send(&json!({ "type": "send", "kind": kind, "value": value }).to_string());
        assert_eq!(send("link", "https://a.b"), Some(FromBrowser::Link("https://a.b".into())));
        assert_eq!(send("text", " hi "), Some(FromBrowser::Text(" hi ".into())));
        assert!(send("text", &"é".repeat(MAX_SEND_TEXT)).is_some());
        for bad in [send("file", "/etc/passwd"), send("text", "  "), send("text", &"x".repeat(MAX_SEND_TEXT + 1))] {
            assert_eq!(bad, None);
        }
        for text in ["ping", "null", "[]", r#"{"type":"send","kind":"text","value":5}"#, r#"{"kind":"text","value":"a"}"#] {
            assert_eq!(parse_send(text), None);
        }
    }

    type Client = WebSocketStream<TcpStream>;

    async fn connect(port: u16, origin: &str, token: &str) -> Result<Client, Error> {
        let mut request = format!("ws://127.0.0.1:{port}/?token={token}").into_client_request().unwrap();
        request.headers_mut().insert("origin", origin.parse().unwrap());
        client_async(request, TcpStream::connect(("127.0.0.1", port)).await.unwrap()).await.map(|(client, _)| client)
    }

    async fn state(client: &mut Client) -> Value {
        match tokio::time::timeout(Duration::from_secs(5), client.next()).await.unwrap() {
            Some(Ok(Message::Text(text))) => serde_json::from_str(&text).unwrap(),
            other => panic!("no state: {other:?}"),
        }
    }

    const EXTENSION: &str = "chrome-extension://abc";

    #[tokio::test]
    async fn only_an_extension_with_the_key_gets_in() {
        let (_, _, _, deep) = setup();
        let port = deep.listen(0).await.unwrap();
        for (origin, token) in
            [("https://evil.example", "key"), (EXTENSION, "wrong"), (EXTENSION, ""), ("https://x/chrome-extension://", "key")]
        {
            match connect(port, origin, token).await {
                Err(Error::Http(response)) => assert_eq!(response.status(), 401),
                other => panic!("{origin} {token}: {other:?}"),
            }
        }
        assert!(!deep.extension_connected());
        assert!(connect(port, "moz-extension://abc", "key").await.is_ok());
    }

    #[tokio::test]
    async fn the_extension_hears_the_state_and_sends_to_the_phone() {
        let (app, _, told, deep) = setup();
        let port = deep.listen(0).await.unwrap();
        let mut client = connect(port, EXTENSION, "key").await.unwrap();
        let off = json!({ "type": "state", "active": false, "goal": null, "endsAt": null, "sites": ["x.com"] });
        assert_eq!(state(&mut client).await, off);
        assert!(deep.extension_connected());

        deep.update(deep_until(None));
        assert_eq!(
            state(&mut client).await,
            json!({ "type": "state", "active": true, "goal": "Write", "endsAt": null, "sites": ["x.com"] })
        );

        client.send(Message::text("ping")).await.unwrap();
        assert_eq!(state(&mut client).await["active"], true);
        client.send(Message::text(r#"{"type":"send","kind":"link","value":"https://a.b"}"#)).await.unwrap();
        state(&mut client).await;
        assert_eq!(*lock(&told.0), [r#"Link("https://a.b")"#]);

        // Another key: the old one's clients are out, and the window hears of it.
        let before = app.changes.load(Ordering::Relaxed);
        deep.drop_extensions();
        assert!(matches!(client.next().await, Some(Ok(Message::Close(_))) | None));
        while deep.extension_connected() {
            tokio::task::yield_now().await;
        }
        assert_eq!(app.changes.load(Ordering::Relaxed), before + 1);
        deep.stop();
    }
}
