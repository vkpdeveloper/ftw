//! Signing in to the relay with Google (docs/companion-protocol-relay.md): PKCE through the system
//! browser, back to a loopback port that listens for this one sign-in.

use std::fs;
use std::io;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD as BASE64URL;
use calm_core::noise::random;
use calm_core::pair_uri::{decode_component, encode_component};
use calm_core::relay::account::RelayAccount;
use calm_core::relay::{Pkce, RELAY_URL, RelayAccess, needs_refresh};
use calm_types::Millis;
use calm_types::bridge::RelayStatus;
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::mpsc::{UnboundedReceiver, UnboundedSender, unbounded_channel};
use tokio::task::JoinSet;
use tokio::time::{interval, timeout};
use tokio_rustls::TlsConnector;
use tokio_rustls::rustls::pki_types::ServerName;
use tokio_rustls::rustls::{ClientConfig, RootCertStore, crypto::ring};

use crate::http::{Answer, Request, Transport, exchange, read_request, respond};
use crate::link::RelayLocal;
use crate::timer::Task;
use crate::{lock, now_ms};

/// How long the browser has to come back from Google.
const SIGN_IN: Duration = Duration::from_secs(10 * 60);
const DAY: Duration = Duration::from_secs(24 * 60 * 60);
const ANSWER: Duration = Duration::from_secs(30);
const MOST_ANSWER: usize = 1 << 20;

const NOT_FINISHED: &str = "Sign-in did not finish.";

/// Encrypts what is kept on disk with the system's keyring.
pub trait Sealer: Send + Sync {
    fn seal(&self, text: &str) -> Option<Vec<u8>>;
    fn open(&self, sealed: &[u8]) -> Option<String>;
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum RelayAuthEvent {
    /// Something Settings shows changed. `account`: signed in or out, so the account connection is
    /// kicked and every link hears [`crate::PhoneLink::relay_changed`].
    Changed { account: bool },
    /// Open this address in the browser.
    Open(String),
}

pub type RelayAuthEvents = UnboundedReceiver<RelayAuthEvent>;

#[derive(Clone, PartialEq, Serialize, Deserialize)]
struct Account {
    id: String,
    email: String,
}

/// Never printed: it holds the token.
#[derive(Clone, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
struct Saved {
    token: String,
    expires_at: Millis,
    account: Account,
}

impl Saved {
    /// What the relay answered (or the file held), checked: it crossed a network or a disk.
    fn of(value: &Value) -> Option<Self> {
        let account = &value["account"];
        Some(Self {
            token: value["token"].as_str()?.to_owned(),
            expires_at: value["expiresAt"].as_f64()? as Millis,
            account: Account {
                id: account["id"].as_str().filter(|id| !id.is_empty())?.to_owned(),
                email: account["email"].as_str().unwrap_or_default().to_owned(),
            },
        })
    }
}

#[derive(Default)]
struct State {
    saved: Option<Saved>,
    /// The sign-in under way.
    signing: Option<(u64, Task)>,
    made: u64,
    error: Option<String>,
    refreshing: Option<Task>,
}

struct Shared {
    url: String,
    file: PathBuf,
    sealer: Box<dyn Sealer>,
    events: UnboundedSender<RelayAuthEvent>,
    state: Mutex<State>,
}

/// The relay account this computer is signed in to. The token is kept encrypted and never logged.
/// Signed in is the relay switched on.
#[derive(Clone)]
pub struct RelayAuth(Arc<Shared>);

impl RelayAuth {
    /// Reads `file`, and keeps the token fresh from then on.
    pub fn new(file: PathBuf, sealer: impl Sealer + 'static) -> (Self, RelayAuthEvents) {
        let url = std::env::var("CALMOS_RELAY_URL").ok().filter(|url| !url.is_empty());
        Self::at(url.unwrap_or_else(|| RELAY_URL.to_owned()), file, sealer)
    }

    fn at(url: String, file: PathBuf, sealer: impl Sealer + 'static) -> (Self, RelayAuthEvents) {
        let (events, receiver) = unbounded_channel();
        let saved = fs::read(&file).ok().and_then(|sealed| sealer.open(&sealed));
        let saved = saved.and_then(|text| Saved::of(&serde_json::from_str(&text).ok()?));
        let state = Mutex::new(State { saved, ..State::default() });
        let shared = Arc::new(Shared { url, file, sealer: Box::new(sealer), events, state });
        let weak = Arc::downgrade(&shared);
        let refreshing = Task::spawn(async move {
            let mut days = interval(DAY);
            loop {
                days.tick().await;
                let Some(shared) = weak.upgrade() else { return };
                shared.refresh().await;
            }
        });
        lock(&shared.state).refreshing = Some(refreshing);
        (Self(shared), receiver)
    }

    /// `other_account` is the caller's to say ([`crate::PhoneLink::is_relay_other_account`]).
    pub fn status(&self) -> RelayStatus {
        let state = lock(&self.0.state);
        let email = state.saved.as_ref().map(|saved| saved.account.email.clone());
        RelayStatus { email, signing_in: state.signing.is_some(), error: state.error.clone(), other_account: None }
    }

    /// Where the relay is, the token, and the relay's id for the account; `None` while signed out.
    pub fn access(&self) -> Option<(RelayAccess, String)> {
        let state = lock(&self.0.state);
        let saved = state.saved.as_ref()?;
        Some((RelayAccess { url: self.0.url.clone(), token: saved.token.clone() }, saved.account.id.clone()))
    }

    /// Starts over with a new sign-in: [`RelayAuthEvent::Open`] comes once the relay is ready for it.
    pub fn sign_in(&self) {
        self.cancel();
        let shared = self.0.clone();
        {
            let mut state = lock(&self.0.state);
            state.made += 1;
            let id = state.made;
            state.error = None;
            state.signing = Some((id, Task::spawn(shared.sign_in(id))));
        }
        self.0.emit(RelayAuthEvent::Changed { account: false });
    }

    /// Gives up on the sign-in under way.
    pub fn cancel(&self) {
        let id = lock(&self.0.state).signing.as_ref().map(|(id, _)| *id);
        if let Some(id) = id {
            self.0.finish(id, Ok(None));
        }
    }

    pub fn sign_out(&self) {
        self.cancel();
        self.0.forget(None);
    }

    /// The relay turned the token away (401).
    pub fn refused(&self) {
        self.0.refused();
    }
}

impl Shared {
    fn emit(&self, event: RelayAuthEvent) {
        let _ = self.events.send(event);
    }

    fn is_current(&self, id: u64) -> bool {
        lock(&self.state).signing.as_ref().is_some_and(|(now, _)| *now == id)
    }

    /// Ends the sign-in `id`, unless another took its place.
    fn finish(&self, id: u64, result: Result<Option<Saved>, &str>) {
        let saved = {
            let mut state = lock(&self.state);
            if state.signing.take_if(|(now, _)| *now == id).is_none() {
                return;
            }
            state.error = result.as_ref().err().map(|error| (*error).to_owned());
            result.ok().flatten()
        };
        let account = saved.is_some();
        if let Some(saved) = saved {
            self.store(saved);
        }
        self.emit(RelayAuthEvent::Changed { account });
    }

    async fn sign_in(self: Arc<Self>, id: u64) {
        let ended = timeout(SIGN_IN, self.clone().ask_browser(id)).await.unwrap_or(NOT_FINISHED);
        self.finish(id, Err(ended));
    }

    /// Sends the browser to Google and waits for it to come back with a code, for as long as this task
    /// lives. Gives why it could not.
    async fn ask_browser(self: Arc<Self>, id: u64) -> &'static str {
        const UNREACHABLE: &str = "Could not reach the relay.";
        let (pkce, state) = (Pkce::generate(), BASE64URL.encode(random::<16>()));
        let Ok(listener) = TcpListener::bind(("127.0.0.1", 0)).await else { return UNREACHABLE };
        let Ok(address) = listener.local_addr() else { return UNREACHABLE };
        let back = encode_component(&format!("http://127.0.0.1:{}/relay-auth", address.port()));
        let path = format!("/v1/auth/start?redirect_uri={back}&code_challenge={}&state={state}", pkce.challenge);
        // Asked here first, so a relay without Google set up says so now rather than in a browser tab while this waits.
        let Ok(answer) = self.ask(|host| Request::get(host, &path)).await else { return UNREACHABLE };
        let google = answer.head.field("location").filter(|to| answer.status == 302 && to.starts_with("https://"));
        let Some(google) = google else {
            return if answer.status == 503 { "Sign-in is not set up on the relay yet." } else { "Sign-in did not start." };
        };
        self.emit(RelayAuthEvent::Open(google.to_owned()));

        // Browsers open connections they may not use, so none holds up another.
        let mut came = JoinSet::new();
        loop {
            tokio::select! {
                Ok((mut stream, _)) = listener.accept() => {
                    came.spawn(async move {
                        let request = read_request(&mut stream).await;
                        (stream, request)
                    });
                }
                Some(Ok((stream, Some((method, target))))) = came.join_next() => {
                    // On its own, so a sign-in cancelled while the code is traded still answers the browser.
                    tokio::spawn(self.clone().came_back(id, stream, method, target, state.clone(), pkce.verifier.clone()));
                }
                else => tokio::time::sleep(Duration::from_millis(100)).await,
            }
        }
    }

    async fn came_back(self: Arc<Self>, id: u64, stream: TcpStream, method: String, target: String, state: String, verifier: String) {
        let (path, query) = target.split_once('?').unwrap_or((&target, ""));
        if method != "GET" || path != "/relay-auth" {
            let _ = respond(stream, "404 Not Found", "", "").await;
            return;
        }
        let said = |name: &str| {
            let mut fields = query.split('&').filter_map(|pair| pair.split_once('='));
            fields.find(|(key, _)| *key == name).map(|(_, value)| decode_component(value))
        };
        // Anything else on this machine could knock: only the browser carries the state.
        if !self.is_current(id) || said("state") != Some(state) {
            return page(stream, false).await;
        }
        let saved = match said("code").filter(|code| !code.is_empty()) {
            Some(code) => self.redeem(&code, &verifier).await,
            None => None,
        };
        // Cancelled while the code was traded: nothing is kept.
        page(stream, saved.is_some() && self.is_current(id)).await;
        self.finish(id, saved.map(Some).ok_or(NOT_FINISHED));
    }

    async fn redeem(&self, code: &str, verifier: &str) -> Option<Saved> {
        let body = json!({ "code": code, "verifier": verifier }).to_string().into_bytes();
        let request = |host| Request::post(host, "/v1/auth/token", body).header("Content-Type", "application/json");
        let answer = self.ask(request).await.ok()?;
        if !(200..300).contains(&answer.status) {
            return None;
        }
        Saved::of(&serde_json::from_slice(&answer.body).ok()?)
    }

    /// At start and once a day: a token with fewer than 10 days left is traded for a new one.
    async fn refresh(&self) {
        let saved = lock(&self.state).saved.clone().filter(|saved| needs_refresh(saved.expires_at, now_ms()));
        let Some(saved) = saved else { return };
        let bearer = format!("Bearer {}", saved.token);
        let request = |host| Request::post(host, "/v1/auth/refresh", Vec::new()).header("Authorization", bearer);
        // Offline: tried again tomorrow, or met as a 401 when it ran out.
        let Ok(answer) = self.ask(request).await else { return };
        if lock(&self.state).saved.as_ref() != Some(&saved) {
            return;
        }
        match answer.status {
            401 => self.refused(),
            200..300 => {
                let mut fresh: Value = serde_json::from_slice(&answer.body).unwrap_or_default();
                if fresh.is_object() {
                    fresh["account"] = json!(saved.account);
                    if let Some(fresh) = Saved::of(&fresh) {
                        self.store(fresh);
                    }
                }
            }
            _ => {}
        }
    }

    fn refused(&self) {
        if lock(&self.state).saved.is_some() {
            self.forget(Some("Your sign-in ended. Sign in again."));
        }
    }

    fn store(&self, saved: Saved) {
        let text = json!(saved).to_string();
        lock(&self.state).saved = Some(saved);
        let written = match self.sealer.seal(&text) {
            Some(sealed) => write_private(&self.file, &sealed),
            None => Err(io::Error::other("the keyring did not encrypt it")),
        };
        if let Err(error) = written {
            eprintln!("relay sign-in not saved: {error}");
        }
    }

    fn forget(&self, error: Option<&str>) {
        let had = {
            let mut state = lock(&self.state);
            state.error = error.map(str::to_owned);
            state.saved.take().is_some()
        };
        let _ = fs::remove_file(&self.file);
        self.emit(RelayAuthEvent::Changed { account: had });
    }

    async fn ask<'a>(&'a self, request: impl FnOnce(&'a str) -> Request<'a>) -> io::Result<Answer> {
        let bad = || io::Error::new(io::ErrorKind::InvalidInput, "not a relay address");
        let (scheme, rest) = self.url.split_once("://").ok_or_else(bad)?;
        let host = rest.split('/').next().unwrap_or(rest);
        let tls = scheme == "https";
        // An IPv6 address keeps its brackets in the Host field only.
        let (name, port) = match host.rsplit_once(':').filter(|(_, port)| !port.ends_with(']')) {
            Some((name, port)) => (name, port.parse().map_err(|_| bad())?),
            None => (host, if tls { 443 } else { 80 }),
        };
        let name = name.trim_start_matches('[').trim_end_matches(']');
        let request = request(host);
        let asked = async {
            let stream = TcpStream::connect((name, port)).await?;
            let stream: Box<dyn Transport> = if tls { Box::new(secure(stream, name).await?) } else { Box::new(stream) };
            exchange(stream, request, MOST_ANSWER).await
        };
        timeout(ANSWER, asked).await?
    }
}

/// Always ring, as for the relay's connections (calm-core): rustls refuses to choose when an app links
/// two providers.
#[expect(deprecated)]
async fn secure(stream: TcpStream, name: &str) -> io::Result<impl Transport + use<>> {
    let mut roots = RootCertStore::empty();
    roots.extend(webpki_roots::TLS_SERVER_ROOTS.iter().cloned());
    let config = ClientConfig::builder_with_provider(Arc::new(ring::default_provider()))
        .with_safe_default_protocol_versions()
        .map_err(io::Error::other)?
        .with_root_certificates(roots)
        .with_no_client_auth();
    let name = ServerName::try_from(name.to_owned()).map_err(io::Error::other)?;
    TlsConnector::from(Arc::new(config)).connect(name, stream).await
}

/// Only this user can read it.
fn write_private(path: &Path, bytes: &[u8]) -> io::Result<()> {
    let mut options = fs::OpenOptions::new();
    options.write(true).create(true).truncate(true);
    #[cfg(unix)]
    std::os::unix::fs::OpenOptionsExt::mode(&mut options, 0o600);
    io::Write::write_all(&mut options.open(path)?, bytes)
}

async fn page(stream: TcpStream, done: bool) {
    let text = if done { "Signed in. You can close this tab." } else { NOT_FINISHED };
    let body = format!(
        "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\"><title>CalmOS</title></head>\n\
         <body style=\"font:17px/1.5 system-ui,sans-serif;margin:0;padding:48px 16px;text-align:center\"><p>{text}</p></body></html>"
    );
    let _ = respond(stream, "200 OK", "Content-Type: text/html; charset=utf-8\r\nCache-Control: no-store\r\n", &body).await;
}

/// The relay as [`crate::link::Computer::relay`]: the sign-in and the account connection together.
pub struct AccountRelay {
    pub auth: RelayAuth,
    pub account: RelayAccount,
}

impl RelayLocal for AccountRelay {
    fn access(&self) -> Option<(RelayAccess, String)> {
        self.auth.access()
    }

    fn refused(&self) {
        self.auth.refused();
    }

    fn since(&self, key: &str) -> Option<Millis> {
        self.account.device(key).map(|device| device.since)
    }

    fn call(&self, to: &str, region: &str, pair: bool) -> bool {
        self.account.call(to, region, pair)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testing::{TempDir, answer_http};

    /// "Encrypts" by turning the text around.
    struct Backwards;

    impl Sealer for Backwards {
        fn seal(&self, text: &str) -> Option<Vec<u8>> {
            Some(text.bytes().rev().collect())
        }

        fn open(&self, sealed: &[u8]) -> Option<String> {
            String::from_utf8(sealed.iter().rev().copied().collect()).ok()
        }
    }

    const ACCOUNT: RelayAuthEvent = RelayAuthEvent::Changed { account: true };
    const SHOWN: RelayAuthEvent = RelayAuthEvent::Changed { account: false };

    async fn relay() -> (TcpListener, String) {
        let listener = TcpListener::bind(("127.0.0.1", 0)).await.unwrap();
        let url = format!("http://{}", listener.local_addr().unwrap());
        (listener, url)
    }

    async fn answer(relay: &TcpListener, status: u16, body: &str) -> String {
        answer_http(relay.accept().await.unwrap().0, status, body).await
    }

    /// The browser asks for `target` on the loopback port.
    async fn browse(port: u16, target: &str) -> (u16, String) {
        let stream = TcpStream::connect(("127.0.0.1", port)).await.unwrap();
        let answer = exchange(stream, Request::get("127.0.0.1", target), 10_000).await.unwrap();
        (answer.status, String::from_utf8(answer.body).unwrap())
    }

    /// Signs in as far as the browser, and gives the loopback port and the state.
    async fn started(auth: &RelayAuth, events: &mut RelayAuthEvents, relay: &TcpListener) -> (u16, String) {
        auth.sign_in();
        assert_eq!(events.recv().await, Some(SHOWN));
        let (mut stream, _) = relay.accept().await.unwrap();
        let (method, target) = read_request(&mut stream).await.unwrap();
        respond(stream, "302 Found", "Location: https://accounts.example/o\r\n", "").await.unwrap();
        assert_eq!((method.as_str(), target.split('?').next()), ("GET", Some("/v1/auth/start")));
        assert_eq!(events.recv().await, Some(RelayAuthEvent::Open("https://accounts.example/o".into())));
        let field =
            |name: &str| decode_component(target.split(['?', '&']).find_map(|pair| pair.strip_prefix(name)?.strip_prefix('=')).unwrap());
        let port = field("redirect_uri").strip_prefix("http://127.0.0.1:").unwrap().strip_suffix("/relay-auth").unwrap().parse().unwrap();
        (port, field("state"))
    }

    #[tokio::test]
    async fn the_browser_comes_back_and_the_sign_in_is_kept() {
        let dir = TempDir::new();
        let file = dir.path().join("relay.bin");
        let (relay, url) = relay().await;
        let (auth, mut events) = RelayAuth::at(url.clone(), file.clone(), Backwards);
        assert!(auth.access().is_none());
        let (port, state) = started(&auth, &mut events, &relay).await;
        assert!(auth.status().signing_in);
        // Others on this computer, and a page that does not know the state, end nothing.
        assert_eq!(browse(port, "/favicon.ico").await.0, 404);
        assert!(browse(port, "/relay-auth?code=c&state=guess").await.1.contains(NOT_FINISHED));
        assert!(auth.status().signing_in);

        let expires = now_ms() + 90 * 24 * 60 * 60_000;
        let token = json!({ "token": "t-1", "expiresAt": expires, "account": { "id": "acct-1", "email": "a@b.c" } }).to_string();
        let target = format!("/relay-auth?code=c%2F1&state={state}");
        let (page, traded) = tokio::join!(browse(port, &target), answer(&relay, 200, &token));
        assert!(page.1.contains("Signed in. You can close this tab."));
        assert!(traded.starts_with("POST /v1/auth/token "));
        assert_eq!(events.recv().await, Some(ACCOUNT));
        let status = auth.status();
        assert_eq!((status.email.as_deref(), status.signing_in, status.error), (Some("a@b.c"), false, None));

        // As the Electron app keeps it, and read again at the next start.
        let kept = Backwards.open(&fs::read(&file).unwrap()).unwrap();
        assert_eq!(serde_json::from_str::<Value>(&kept).unwrap(), serde_json::from_str::<Value>(&token).unwrap());
        #[cfg(unix)]
        assert_eq!(std::os::unix::fs::PermissionsExt::mode(&fs::metadata(&file).unwrap().permissions()) & 0o777, 0o600);
        let (again, _events) = RelayAuth::at(url, file.clone(), Backwards);
        assert_eq!(again.access().unwrap().1, "acct-1");

        auth.refused();
        assert_eq!(events.recv().await, Some(ACCOUNT));
        assert_eq!(auth.status().error.as_deref(), Some("Your sign-in ended. Sign in again."));
        assert!(auth.access().is_none() && !file.exists());
    }

    #[tokio::test]
    async fn a_relay_that_cannot_start_a_sign_in_says_why() {
        for (status, error) in [(503, "Sign-in is not set up on the relay yet."), (200, "Sign-in did not start.")] {
            let dir = TempDir::new();
            let (relay, url) = relay().await;
            let (auth, mut events) = RelayAuth::at(url, dir.path().join("relay.bin"), Backwards);
            auth.sign_in();
            answer(&relay, status, "").await;
            assert_eq!((events.recv().await, events.recv().await), (Some(SHOWN), Some(SHOWN)));
            assert_eq!(auth.status().error.as_deref(), Some(error));
        }
        let dir = TempDir::new();
        let gone = relay().await.1;
        let (auth, mut events) = RelayAuth::at(gone, dir.path().join("relay.bin"), Backwards);
        auth.sign_in();
        assert_eq!((events.recv().await, events.recv().await), (Some(SHOWN), Some(SHOWN)));
        assert_eq!(auth.status().error.as_deref(), Some("Could not reach the relay."));
    }

    #[tokio::test]
    async fn a_sign_in_cancelled_while_its_code_is_traded_keeps_nothing() {
        let dir = TempDir::new();
        let (relay, url) = relay().await;
        let (auth, mut events) = RelayAuth::at(url, dir.path().join("relay.bin"), Backwards);
        let (port, state) = started(&auth, &mut events, &relay).await;
        let target = format!("/relay-auth?code=c&state={state}");
        let trade = async {
            let (stream, _) = relay.accept().await.unwrap();
            auth.cancel();
            answer_http(stream, 200, r#"{"token":"t","expiresAt":1,"account":{"id":"a"}}"#).await;
        };
        let (page, ()) = tokio::join!(browse(port, &target), trade);
        assert!(page.1.contains(NOT_FINISHED));
        assert!(auth.access().is_none() && !auth.status().signing_in && auth.status().error.is_none());
    }

    #[tokio::test]
    async fn a_token_about_to_run_out_is_traded_and_a_refused_one_forgotten() {
        for (status, body, token) in
            [(200, r#"{"token":"new","expiresAt":9000000000000}"#, Some("new")), (500, "", Some("old")), (401, "", None)]
        {
            let dir = TempDir::new();
            let file = dir.path().join("relay.bin");
            let old = json!({ "token": "old", "expiresAt": now_ms() + 1000, "account": { "id": "acct-1", "email": "" } }).to_string();
            fs::write(&file, Backwards.seal(&old).unwrap()).unwrap();
            let (relay, url) = relay().await;
            let (auth, _events) = RelayAuth::at(url, file, Backwards);
            let asked = answer(&relay, status, body).await;
            assert!(asked.starts_with("POST /v1/auth/refresh ") && asked.contains("Authorization: Bearer old\r\n"));
            tokio::time::sleep(Duration::from_millis(50)).await;
            assert_eq!(auth.access().map(|(access, _)| access.token).as_deref(), token, "{status}");
        }
    }
}
