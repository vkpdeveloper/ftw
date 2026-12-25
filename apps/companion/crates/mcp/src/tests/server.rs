//! The real server on 127.0.0.1, on a free port, over plain HTTP.

use std::sync::Arc;
use std::time::Duration;

use calm_mcp_dev::port::ThisComputer;
use calm_types::bridge::AgentToken;
use serde_json::{Value, json};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpStream;
use tokio::sync::Notify;
use tokio::time::sleep;

use super::{FakePhone, TestHost, assert_has};
use crate::auth::make_agent;
use crate::{AgentServer, Deps};

const LONG: Duration = Duration::from_secs(60);

struct Served {
    host: Arc<TestHost>,
    server: Arc<AgentServer>,
    port: u16,
    claude: String,
    codex: String,
}

struct Response {
    status: u16,
    head: String,
    body: String,
}

impl Response {
    fn json(&self) -> Value {
        serde_json::from_str(&self.body).unwrap()
    }
}

fn with_port(host: &Arc<TestHost>, port: u16, idle: Duration) -> AgentServer {
    AgentServer::with(Deps::new(host.clone(), Arc::new(ThisComputer)), "9.9.9".into(), port, idle)
}

fn port_of(server: &AgentServer) -> u16 {
    let url = server.status().url;
    url.strip_prefix("http://127.0.0.1:").and_then(|rest| rest.strip_suffix("/mcp")).unwrap().parse().unwrap()
}

/// Two agents, Claude Code and Codex, and one phone.
async fn serve(idle: Duration) -> Served {
    let host = TestHost::new(1);
    let (first, claude) = make_agent("Claude Code", 1, None);
    let (second, codex) = make_agent("Codex", 2, None);
    *host.agents.lock().unwrap() = vec![first, second];
    let server = Arc::new(with_port(&host, 0, idle));
    server.start().await;
    let port = port_of(&server);
    Served { host, server, port, claude, codex }
}

/// One request on a connection of its own, with exactly these headers.
async fn send(port: u16, method: &str, path: &str, headers: &[(&str, &str)], body: &str) -> std::io::Result<Response> {
    let mut stream = TcpStream::connect(("127.0.0.1", port)).await?;
    let mut request = format!("{method} {path} HTTP/1.1\r\nconnection: close\r\ncontent-length: {}\r\n", body.len());
    for (name, value) in headers {
        request += &format!("{name}: {value}\r\n");
    }
    stream.write_all(format!("{request}\r\n{body}").as_bytes()).await?;
    let mut answer = String::new();
    stream.read_to_string(&mut answer).await?;
    let (head, body) = answer.split_once("\r\n\r\n").unwrap();
    let status = head.split(' ').nth(1).unwrap().parse().unwrap();
    Ok(Response { status, head: head.to_lowercase(), body: body.into() })
}

fn tool(name: &str, args: Value) -> Value {
    json!({"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": name, "arguments": args}})
}

fn ping() -> String {
    json!({"jsonrpc": "2.0", "id": 1, "method": "ping"}).to_string()
}

async fn post(port: u16, token: &str, body: &str) -> Response {
    let host = format!("127.0.0.1:{port}");
    let bearer = format!("Bearer {token}");
    send(port, "POST", "/mcp", &[("host", &host), ("content-type", "application/json"), ("authorization", &bearer)], body).await.unwrap()
}

impl Served {
    async fn rpc(&self, body: Value) -> Response {
        post(self.port, &self.claude, &body.to_string()).await
    }

    async fn call(&self, token: &str, name: &str, args: Value) -> Value {
        let response = post(self.port, token, &tool(name, args).to_string()).await;
        assert_eq!(response.status, 200);
        response.json()["result"].clone()
    }

    fn phone(&self) -> std::sync::MutexGuard<'_, FakePhone> {
        self.host.phones[0].lock()
    }

    /// The requests the phone got, `agent.start` too, each with its agent.
    fn asked(&self) -> Vec<(&'static str, String)> {
        self.phone().asked.iter().map(|asked| (asked.t, asked.params["agent"].as_str().unwrap_or_default().to_owned())).collect()
    }

    fn agents(&self) -> std::sync::MutexGuard<'_, Vec<AgentToken>> {
        self.host.agents.lock().unwrap()
    }
}

#[tokio::test]
async fn an_agent_connects_and_works_the_screen() {
    let s = serve(LONG).await;
    let status = s.server.status();
    assert_eq!((status.on, status.error), (true, None));

    let start = json!({"jsonrpc": "2.0", "id": 0, "method": "initialize", "params": {"protocolVersion": "2025-11-25", "capabilities": {}, "clientInfo": {"name": "t", "version": "1"}}});
    let init = s.rpc(start).await;
    assert_eq!(init.status, 200);
    assert!(init.head.contains("content-type: application/json"));
    assert_has(
        &init.json()["result"],
        json!({"protocolVersion": "2025-11-25", "serverInfo": {"name": "calmos", "title": "CalmOS", "version": "9.9.9"}}),
    );
    let noted = s.rpc(json!({"jsonrpc": "2.0", "method": "notifications/initialized"})).await;
    assert_eq!((noted.status, noted.body.as_str()), (202, ""));
    let list = s.rpc(json!({"jsonrpc": "2.0", "id": 2, "method": "tools/list"})).await.json();
    assert!(list["result"]["tools"].as_array().unwrap().iter().any(|tool| tool["name"] == "read_screen"));

    let read = s.call(&s.claude, "read_screen", json!({})).await;
    assert_eq!(read.get("isError"), None);
    assert!(read["content"][0]["text"].as_str().unwrap().contains("[5] ImageButton desc=\"Send\" click"));
    let tapped = s.call(&s.claude, "tap", json!({"element": 5})).await;
    assert!(tapped["content"][0]["text"].as_str().unwrap().starts_with("Tapped [5] ImageButton \"Send\"."));
    let shot = s.call(&s.claude, "screenshot", json!({"max_size": 640})).await;
    assert_eq!(shot["content"][0], json!({"type": "image", "data": "SlBFRw==", "mimeType": "image/jpeg"}));
    let card = s.call(&s.claude, "send_text", json!({"to": "+1555", "body": "card 4111 1111 1111 1111"})).await;
    assert_eq!(card["isError"], true);

    let batch = s.rpc(json!([{"jsonrpc": "2.0", "id": "a", "method": "ping"}, tool("find", json!({"text": "mom"}))])).await.json();
    assert_eq!((&batch[0]["id"], &batch[1]["id"]), (&"a".into(), &1.into()));
    assert!(batch[1]["result"]["content"][0]["text"].as_str().unwrap().contains("[1] \"Mom\""));
}

#[tokio::test]
async fn each_agent_has_its_own_session_numbers_and_last_use() {
    let s = serve(LONG).await;
    s.call(&s.claude, "read_screen", json!({})).await;
    s.phone().forget();
    // Codex read no screen yet: Claude's numbers are not its own.
    assert_eq!(s.call(&s.codex, "tap", json!({"element": 1})).await["isError"], true);
    s.call(&s.codex, "read_screen", json!({})).await;
    s.call(&s.claude, "read_screen", json!({})).await;
    s.call(&s.codex, "tap", json!({"element": 1})).await;
    assert_eq!(s.phone().last("agent.act")["snap"], 2);
    let ids: Vec<_> = s.agents().iter().map(|agent| agent.id.clone()).collect();
    // At most once a minute for each.
    assert_eq!(*s.host.used.lock().unwrap(), ids);

    s.phone().forget();
    s.server.forget(&ids[1]).await;
    assert_eq!(s.asked(), [("agent.end", "Codex".to_owned())]);
}

#[tokio::test]
async fn a_new_name_in_settings_reaches_the_phone_with_the_next_call() {
    let s = serve(LONG).await;
    s.call(&s.claude, "read_screen", json!({})).await;
    s.agents()[0].name = "Claude at work".into();
    s.call(&s.claude, "read_screen", json!({})).await;
    assert_eq!(s.asked().last(), Some(&("agent.screen", "Claude at work".to_owned())));
}

#[tokio::test]
async fn only_known_agents_from_this_computer_and_never_a_web_page() {
    let s = serve(LONG).await;
    let local = format!("127.0.0.1:{}", s.port);
    let named = format!("localhost:{}", s.port);
    let other = format!("evil.example:{}", s.port);
    let bearer = format!("Bearer {}", s.claude);
    let kind = ("content-type", "application/json");
    for (headers, status) in [
        (vec![("host", &*local), kind], 401),
        (vec![("host", &*local), kind, ("authorization", "Bearer calmos_wrong")], 401),
        (vec![("host", &*local), kind, ("authorization", &*bearer), ("origin", "https://evil.example")], 403),
        (vec![("host", &*local), kind, ("authorization", &*bearer), ("origin", "null")], 403),
        (vec![("host", &*other), kind, ("authorization", &*bearer)], 403),
        (vec![("host", &*named), kind, ("authorization", &*bearer)], 200),
        (vec![("host", &*local), ("content-type", "application/json; charset=utf-8"), ("authorization", &*bearer)], 200),
        (vec![("host", &*local), ("content-type", "text/plain"), ("authorization", &*bearer)], 415),
    ] {
        let response = send(s.port, "POST", "/mcp", &headers, &ping()).await.unwrap();
        assert_eq!(response.status, status, "{headers:?}");
        assert_eq!(response.head.contains("www-authenticate: bearer"), status == 401);
    }
    let removed = s.agents().remove(1);
    assert_eq!(post(s.port, &s.codex, &ping()).await.status, 401);
    s.agents().push(removed);
    assert_eq!(post(s.port, &s.codex, &ping()).await.status, 200);
}

#[tokio::test]
async fn other_methods_paths_and_bodies_are_turned_away() {
    let s = serve(LONG).await;
    let host = format!("127.0.0.1:{}", s.port);
    for (method, path, status) in
        [("GET", "/mcp", 405), ("DELETE", "/mcp", 405), ("POST", "/other", 404), ("GET", "/.well-known/oauth-protected-resource", 404)]
    {
        let response = send(s.port, method, path, &[("host", &host)], "").await.unwrap();
        assert_eq!(response.status, status, "{method} {path}");
        assert_eq!(response.head.contains("allow: post"), status == 405);
    }
    let bad = post(s.port, &s.claude, "{not json").await;
    assert_eq!((bad.status, &bad.json()["error"]["code"]), (400, &json!(-32700)));
    let pad = |size: usize| json!({"jsonrpc": "2.0", "id": 1, "method": "ping", "params": {"pad": "x".repeat(size)}});
    assert_eq!(s.rpc(pad(1 << 20)).await.status, 413);
    assert_eq!(s.rpc(pad((1 << 20) - 200)).await.status, 200);
}

#[tokio::test]
async fn a_body_with_no_length_is_cut_off_at_the_limit_too() {
    let s = serve(LONG).await;
    let mut stream = TcpStream::connect(("127.0.0.1", s.port)).await.unwrap();
    let head = format!(
        "POST /mcp HTTP/1.1\r\nhost: 127.0.0.1:{}\r\nauthorization: Bearer {}\r\ncontent-type: application/json\r\ntransfer-encoding: chunked\r\n\r\n",
        s.port, s.claude
    );
    stream.write_all(head.as_bytes()).await.unwrap();
    let chunk = format!("10000\r\n{}\r\n", " ".repeat(0x10000));
    for _ in 0..17 {
        stream.write_all(chunk.as_bytes()).await.unwrap();
    }
    stream.write_all(b"0\r\n\r\n").await.unwrap();
    let mut answer = String::new();
    stream.read_to_string(&mut answer).await.unwrap();
    assert!(answer.starts_with("HTTP/1.1 413"), "{answer}");
}

#[tokio::test]
async fn a_taken_port_is_reported() {
    let s = serve(LONG).await;
    let other = with_port(&s.host, s.port, LONG);
    other.start().await;
    let status = other.status();
    assert_eq!((status.on, status.error), (false, Some(format!("Port {} is taken by another app on this computer", s.port))));
}

#[tokio::test]
async fn stopping_ends_every_session_and_frees_the_port() {
    let s = serve(LONG).await;
    s.call(&s.claude, "read_screen", json!({})).await;
    s.server.stop().await;
    assert!(!s.server.status().on);
    assert_eq!(s.asked().last(), Some(&("agent.end", "Claude Code".to_owned())));
    assert!(send(s.port, "POST", "/mcp", &[], "").await.is_err());
    // On, off and on again in a row opens it once.
    tokio::join!(s.server.start(), s.server.start(), s.server.stop(), s.server.start());
    assert!(s.server.status().on);
}

#[tokio::test]
async fn a_quiet_agents_session_ends_and_its_next_call_starts_one() {
    let s = serve(Duration::from_millis(40)).await;
    let types = |s: &Served| s.asked().into_iter().map(|(t, _)| t).collect::<Vec<_>>();
    s.call(&s.claude, "read_screen", json!({})).await;
    assert_eq!(types(&s), ["agent.start", "agent.screen"]);
    sleep(Duration::from_millis(150)).await;
    assert_eq!(types(&s), ["agent.start", "agent.screen", "agent.end"]);
    s.call(&s.claude, "read_screen", json!({})).await;
    assert_eq!(types(&s)[3..], ["agent.start", "agent.screen"]);
}

#[tokio::test]
async fn a_call_under_way_keeps_the_session() {
    let s = serve(Duration::from_millis(100)).await;
    let told = Arc::new(Notify::new());
    s.phone().hold = Some(("agent.screenshot", told.clone()));
    s.call(&s.claude, "read_screen", json!({})).await;
    let slow = async {
        s.call(&s.claude, "screenshot", json!({})).await;
        assert_eq!(s.phone().count("agent.end"), 0);
    };
    let release = async {
        sleep(Duration::from_millis(250)).await;
        assert_eq!(s.phone().count("agent.end"), 0);
        told.notify_one();
    };
    tokio::join!(slow, release);
    sleep(Duration::from_millis(250)).await;
    assert_eq!(s.phone().count("agent.end"), 1);
}

#[tokio::test]
async fn a_client_that_hangs_up_leaves_no_action_half_done() {
    let s = serve(LONG).await;
    let told = Arc::new(Notify::new());
    s.phone().hold = Some(("agent.start", told.clone()));
    let mut stream = TcpStream::connect(("127.0.0.1", s.port)).await.unwrap();
    let body = tool("read_screen", json!({})).to_string();
    let request = format!(
        "POST /mcp HTTP/1.1\r\nhost: 127.0.0.1:{}\r\nauthorization: Bearer {}\r\ncontent-type: application/json\r\ncontent-length: {}\r\n\r\n{body}",
        s.port,
        s.claude,
        body.len()
    );
    stream.write_all(request.as_bytes()).await.unwrap();
    while s.phone().asked.is_empty() {
        sleep(Duration::from_millis(5)).await;
    }
    drop(stream);
    sleep(Duration::from_millis(50)).await;
    told.notify_one();
    sleep(Duration::from_millis(50)).await;
    assert_eq!(s.phone().types(), ["agent.screen"]);
}
