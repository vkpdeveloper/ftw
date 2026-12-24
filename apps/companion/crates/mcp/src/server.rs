//! The agents' MCP server: Streamable HTTP on 127.0.0.1, JSON replies only.

use std::collections::HashMap;
use std::convert::Infallible;
use std::io;
use std::net::Ipv4Addr;
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};
use std::time::Duration;

use calm_mcp_dev::port::DevHost;
use calm_mcp_dev::tool::ToolOutput;
use calm_types::Millis;
use calm_types::bridge::{AgentServerStatus, AgentToken};
use calm_types::protocol::Feature;
use http_body_util::{BodyExt, Full};
use hyper::body::{Bytes, Incoming};
use hyper::header::{
    ALLOW, AUTHORIZATION, CACHE_CONTROL, CONNECTION, CONTENT_LENGTH, CONTENT_TYPE, HOST, HeaderMap, HeaderName, HeaderValue, ORIGIN,
    WWW_AUTHENTICATE,
};
use hyper::server::conn::http1;
use hyper::service::service_fn;
use hyper::{Method, Request, Response, StatusCode};
use hyper_util::rt::{TokioIo, TokioTimer};
use serde_json::{Value, json};
use tokio::net::{TcpListener, TcpStream};
use tokio::task::{AbortHandle, JoinHandle, JoinSet};

use crate::Deps;
use crate::auth::{MCP_PATH, MCP_PORT, agent_for_token, bearer_token, host_allowed, mcp_url};
use crate::host::AgentHost;
use crate::rpc::{Calls, Reply, handle_body};
use crate::state::AgentState;
use crate::tools::{Agent, call_tool, list_tools};
use crate::turn::Caller;

/// Bodies are JSON-RPC messages; nothing an agent sends is near this.
const MAX_BODY: usize = 1 << 20;
/// An agent's last use is saved at most this often.
const USED_EVERY: Millis = 60_000;
/// An agent that made no call for this long is done for now: its session on the phone ends (`agent.end`), so the phone
/// lets its screen sleep and drops its notification. Its next call starts a new one. MCP over plain HTTP has no session
/// to close.
const IDLE: Duration = Duration::from_secs(60);
/// A connection that sent no whole request header for this long is closed.
const HEADERS_WAIT: Duration = Duration::from_secs(60);

type Answer = Response<Full<Bytes>>;

/// Serves the phone's tools to AI agents on this computer, while Settings > AI agents is on. Dropped, it stops listening.
pub struct AgentServer(Arc<Inner>);

struct Inner {
    deps: Deps,
    version: String,
    /// 0 picks a free port.
    wanted: u16,
    idle: Duration,
    running: Mutex<Running>,
    /// Held by one start or stop at a time, in the order they came, so a quick off and on never opens the port twice.
    changing: tokio::sync::Mutex<()>,
}

#[derive(Default)]
struct Running {
    up: Option<Up>,
    /// Why it isn't listening, after a start that failed.
    error: Option<String>,
    /// By the agent's key id, which stays the same when the person renames it.
    entries: HashMap<String, Arc<Entry>>,
    used: HashMap<String, Millis>,
}

struct Up {
    port: u16,
    /// Owns the listener and every connection.
    accepting: JoinHandle<()>,
}

struct Entry {
    agent: Agent,
    calls: Mutex<UnderWay>,
}

#[derive(Default)]
struct UnderWay {
    count: usize,
    /// Ends the agent's session on the phone once it made no call for `IDLE`.
    idle: Option<AbortHandle>,
}

fn lock<T>(of: &Mutex<T>) -> MutexGuard<'_, T> {
    of.lock().unwrap_or_else(PoisonError::into_inner)
}

impl AgentServer {
    /// A server that isn't listening yet. `computer` is this computer for Dev Mode's tools, and `version` the app's.
    pub fn new(host: Arc<dyn AgentHost>, computer: Arc<dyn DevHost>, version: impl Into<String>) -> Self {
        Self::with(Deps::new(host, computer), version.into(), MCP_PORT, IDLE)
    }

    pub(crate) fn with(deps: Deps, version: String, wanted: u16, idle: Duration) -> Self {
        Self(Arc::new(Inner { deps, version, wanted, idle, running: Mutex::default(), changing: tokio::sync::Mutex::default() }))
    }

    /// Starts listening; nothing when it does already. A start that failed says why in [`Self::status`]. Needs a tokio
    /// runtime, which then serves the calls.
    pub async fn start(&self) {
        let _turn = self.0.changing.lock().await;
        if lock(&self.0.running).up.is_some() {
            return;
        }
        let wanted = self.0.wanted;
        let bound = TcpListener::bind((Ipv4Addr::LOCALHOST, wanted)).await;
        let opened = bound.and_then(|listener| Ok((listener.local_addr()?.port(), listener)));
        {
            let mut running = lock(&self.0.running);
            running.error = None;
            match opened {
                Ok((port, listener)) => running.up = Some(Up { port, accepting: tokio::spawn(accept(self.0.clone(), listener)) }),
                Err(error) if error.kind() == io::ErrorKind::AddrInUse => {
                    running.error = Some(format!("Port {wanted} is taken by another app on this computer"));
                }
                Err(error) => running.error = Some(format!("It could not start: {error}")),
            }
        }
        self.0.deps.host.changed();
    }

    /// Stops listening and ends every agent's session on the phone.
    pub async fn stop(&self) {
        let _turn = self.0.changing.lock().await;
        let (up, entries) = {
            let mut running = lock(&self.0.running);
            running.error = None;
            (running.up.take(), std::mem::take(&mut running.entries))
        };
        if let Some(up) = up {
            up.accepting.abort();
            // Over only once the port is free again.
            let _ = up.accepting.await;
        }
        let phones = self.0.deps.host.phones();
        let ending: Vec<_> = entries.values().filter_map(|entry| entry.end(&phones)).collect();
        for ended in ending {
            ended.await;
        }
        self.0.deps.host.changed();
    }

    /// An agent's key was removed: its session on the phone ends now.
    pub async fn forget(&self, id: &str) {
        let entry = {
            let mut running = lock(&self.0.running);
            running.used.remove(id);
            running.entries.remove(id)
        };
        let ending = entry.and_then(|entry| entry.end(&self.0.deps.host.phones()));
        if let Some(ending) = ending {
            ending.await;
        }
    }

    /// For the snapshot's `agent_server`. `on` is whether it listens.
    pub fn status(&self) -> AgentServerStatus {
        let running = lock(&self.0.running);
        AgentServerStatus { on: running.up.is_some(), error: running.error.clone(), url: mcp_url(self.0.port(&running)) }
    }

    /// How long the agents' phone calls took, for Copy stats; empty before any agent used the phone this run.
    pub fn stats(&self) -> String {
        self.0.deps.times().text()
    }
}

impl Drop for AgentServer {
    fn drop(&mut self) {
        if let Some(up) = lock(&self.0.running).up.take() {
            up.accepting.abort();
        }
    }
}

impl Entry {
    /// Ends the agent's session on the phone, now rather than once it is idle.
    fn end(&self, phones: &[Arc<dyn crate::Phone>]) -> Option<impl Future<Output = ()> + Send + 'static + use<>> {
        if let Some(idle) = lock(&self.calls).idle.take() {
            idle.abort();
        }
        self.agent.end(phones)
    }
}

async fn accept(inner: Arc<Inner>, listener: TcpListener) {
    // Dropped with this task, and every connection with it.
    let mut open = JoinSet::new();
    loop {
        tokio::select! {
            accepted = listener.accept() => match accepted {
                Ok((stream, _)) => { open.spawn(serve(inner.clone(), stream)); }
                // Out of file descriptors, say: other connections closing makes room.
                Err(_) => tokio::time::sleep(Duration::from_millis(100)).await,
            },
            Some(_) = open.join_next() => {}
        }
    }
}

async fn serve(inner: Arc<Inner>, stream: TcpStream) {
    let _ = stream.set_nodelay(true);
    let service = service_fn(move |request| {
        let inner = inner.clone();
        async move { Ok::<_, Infallible>(inner.answer(request).await) }
    });
    let mut http = http1::Builder::new();
    http.timer(TokioTimer::new()).header_read_timeout(HEADERS_WAIT);
    // A client that went away, or sent no HTTP: nobody to tell.
    let _ = http.serve_connection(TokioIo::new(stream), service).await;
}

fn answer(status: StatusCode, body: &Value) -> Answer {
    let mut answer = Response::new(Full::new(Bytes::from(body.to_string())));
    *answer.status_mut() = status;
    let headers = answer.headers_mut();
    headers.insert(CONTENT_TYPE, HeaderValue::from_static("application/json"));
    headers.insert(CACHE_CONTROL, HeaderValue::from_static("no-store"));
    answer
}

fn refuse(status: StatusCode, why: impl Into<String>) -> Answer {
    answer(status, &json!({"error": why.into()}))
}

fn with(mut answer: Answer, name: HeaderName, value: &'static str) -> Answer {
    answer.headers_mut().insert(name, HeaderValue::from_static(value));
    answer
}

fn too_large() -> Answer {
    with(refuse(StatusCode::PAYLOAD_TOO_LARGE, "Too large"), CONNECTION, "close")
}

fn header(headers: &HeaderMap, name: HeaderName) -> &str {
    headers.get(name).and_then(|value| value.to_str().ok()).unwrap_or_default()
}

fn is_json(content_type: &str) -> bool {
    let kind = content_type.split(';').next().unwrap_or_default();
    kind.trim().eq_ignore_ascii_case("application/json")
}

/// The body, or `None` past `MAX_BODY` bytes (the rest is read and dropped, so the client reads the answer).
async fn read_body(mut body: Incoming) -> Result<Option<Vec<u8>>, hyper::Error> {
    let mut kept = Some(Vec::new());
    while let Some(frame) = body.frame().await {
        let Ok(data) = frame?.into_data() else { continue };
        kept = kept.filter(|kept| kept.len() + data.len() <= MAX_BODY);
        if let Some(kept) = &mut kept {
            kept.extend_from_slice(&data);
        }
    }
    Ok(kept)
}

impl Inner {
    fn port(&self, running: &Running) -> u16 {
        running.up.as_ref().map_or(self.wanted, |up| up.port)
    }

    async fn answer(self: Arc<Self>, request: Request<Incoming>) -> Answer {
        let port = self.port(&lock(&self.running));
        let headers = request.headers();
        // Only this computer's own names, and never a web page: blocks DNS rebinding and pages posting to localhost.
        if !host_allowed(header(headers, HOST), port) {
            return refuse(StatusCode::FORBIDDEN, format!("Only {} is served here", mcp_url(port)));
        }
        if headers.contains_key(ORIGIN) {
            return refuse(StatusCode::FORBIDDEN, "Requests from web pages are not allowed");
        }
        let path = request.uri().path();
        if path.strip_suffix('/').unwrap_or(path) != MCP_PATH {
            return refuse(StatusCode::NOT_FOUND, "Not found");
        }
        if request.method() != Method::POST {
            return with(refuse(StatusCode::METHOD_NOT_ALLOWED, "Use POST"), ALLOW, "POST");
        }
        let agents = self.deps.host.agents();
        let Some(agent) = bearer_token(header(headers, AUTHORIZATION)).and_then(|token| agent_for_token(&agents, token)) else {
            let why = "Missing or unknown token. Add this agent in CalmOS Settings > AI agents.";
            return with(refuse(StatusCode::UNAUTHORIZED, why), WWW_AUTHENTICATE, "Bearer realm=\"calmos\"");
        };
        if !is_json(header(headers, CONTENT_TYPE)) {
            return refuse(StatusCode::UNSUPPORTED_MEDIA_TYPE, "Send JSON");
        }
        if header(headers, CONTENT_LENGTH).parse::<usize>().is_ok_and(|declared| declared > MAX_BODY) {
            return too_large();
        }
        let body = match read_body(request.into_body()).await {
            Ok(Some(body)) => body,
            Ok(None) => return too_large(),
            Err(_) => return refuse(StatusCode::INTERNAL_SERVER_ERROR, "Something went wrong"),
        };
        let calls = AgentCalls { entry: self.entry(agent), inner: self.clone() };
        self.mark_used(&agent.id);
        // On its own, so a client that hangs up leaves no action on the phone half done.
        match tokio::spawn(async move { handle_body(&body, &calls).await }).await {
            Ok(Reply::Json(body)) => answer(StatusCode::OK, &body),
            Ok(Reply::Bad(body)) => answer(StatusCode::BAD_REQUEST, &body),
            Ok(Reply::Accepted) => {
                let mut empty = with(Response::new(Full::default()), CACHE_CONTROL, "no-store");
                *empty.status_mut() = StatusCode::ACCEPTED;
                empty
            }
            Err(_) => refuse(StatusCode::INTERNAL_SERVER_ERROR, "Something went wrong"),
        }
    }

    /// What the server keeps for `agent`, with its name and app as settings have them now.
    fn entry(&self, agent: &AgentToken) -> Arc<Entry> {
        let caller = Caller { id: agent.id.clone(), name: agent.name.clone(), app: agent.app };
        let mut running = lock(&self.running);
        if let Some(entry) = running.entries.get(&agent.id) {
            *lock(&entry.agent.caller) = caller;
            return entry.clone();
        }
        let agent = Agent { caller: Mutex::new(caller), state: Mutex::new(AgentState::default()) };
        let entry = Arc::new(Entry { agent, calls: Mutex::default() });
        running.entries.insert(lock(&entry.agent.caller).id.clone(), entry.clone());
        entry
    }

    fn mark_used(&self, id: &str) {
        let now = self.deps.host.now();
        {
            let used = &mut lock(&self.running).used;
            if used.get(id).is_some_and(|at| now - at < USED_EVERY) {
                return;
            }
            used.insert(id.to_owned(), now);
        }
        self.deps.host.used(id, now);
    }

    /// Ends the agent's session on the phone if it makes no call for `IDLE`.
    fn idle_later(self: &Arc<Self>, entry: &Arc<Entry>) -> AbortHandle {
        let (inner, entry) = (self.clone(), entry.clone());
        let waiting = tokio::spawn(async move {
            tokio::time::sleep(inner.idle).await;
            // Gone from the server meanwhile (stop, forget): those ended it already.
            let here = lock(&inner.running).entries.values().any(|known| Arc::ptr_eq(known, &entry));
            if here && let Some(ending) = entry.agent.end(&inner.deps.host.phones()) {
                ending.await;
            }
        });
        waiting.abort_handle()
    }
}

/// One agent's requests, as JSON-RPC needs them.
struct AgentCalls {
    inner: Arc<Inner>,
    entry: Arc<Entry>,
}

impl Calls for AgentCalls {
    fn version(&self) -> &str {
        &self.inner.version
    }

    /// Dev Mode's tools only while a paired phone offers it; an agent sees them from its next session.
    fn list_tools(&self) -> Value {
        list_tools(self.inner.deps.host.phones().iter().any(|phone| phone.has(Feature::Dev)))
    }

    async fn call_tool(&self, name: &str, args: &Value) -> Option<ToolOutput> {
        {
            let mut calls = lock(&self.entry.calls);
            calls.count += 1;
            if let Some(idle) = calls.idle.take() {
                idle.abort();
            }
        }
        let output = call_tool(name, args, &self.entry.agent, &self.inner.deps).await;
        let mut calls = lock(&self.entry.calls);
        calls.count -= 1;
        if calls.count == 0 {
            calls.idle = Some(self.inner.idle_later(&self.entry));
        }
        output
    }
}
