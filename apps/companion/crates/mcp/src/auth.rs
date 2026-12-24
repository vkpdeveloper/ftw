//! Tokens and request checks for the agents' server.

use base64::Engine;
use base64::prelude::BASE64_URL_SAFE_NO_PAD;
use calm_types::Millis;
use calm_types::bridge::{AgentAppId, AgentToken};
use serde_json::Value;
use sha2::{Digest, Sha256};

use crate::text::{Read, is_space, squash};

pub const MCP_PORT: u16 = 47813;
pub const MCP_PATH: &str = "/mcp";
pub const TOKEN_PREFIX: &str = "calmos_";
/// What the phone shows of an agent's name, at most.
const MAX_AGENT_NAME: usize = 40;
const DEFAULT_AGENT_NAME: &str = "Claude Code";

pub fn mcp_url(port: u16) -> String {
    format!("http://127.0.0.1:{port}{MCP_PATH}")
}

fn random<const N: usize>() -> [u8; N] {
    let mut bytes = [0; N];
    getrandom::fill(&mut bytes).expect("the system gives random bytes");
    bytes
}

/// A new token: 32 random bytes, base64url, after "calmos_".
fn new_token() -> String {
    format!("{TOKEN_PREFIX}{}", BASE64_URL_SAFE_NO_PAD.encode(random::<32>()))
}

fn new_id() -> String {
    let mut b = random::<16>();
    b[6] = b[6] & 0x0f | 0x40;
    b[8] = b[8] & 0x3f | 0x80;
    let hex = hex(&b);
    format!("{}-{}-{}-{}-{}", &hex[..8], &hex[8..12], &hex[12..16], &hex[16..20], &hex[20..])
}

fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

fn hash_token(token: &str) -> String {
    hex(&Sha256::digest(token.as_bytes()))
}

/// An agent's name as the phone shows it: printable, one line, at most 40 characters.
pub fn clean_agent_name(name: &str) -> String {
    let hidden = |c| matches!(c, '\0'..='\u{1f}' | '\u{7f}'..='\u{9f}' | '\u{200b}'..='\u{200f}' | '\u{2028}'..='\u{202e}' | '\u{2066}'..='\u{2069}' | '\u{feff}');
    let clean = squash(&name.replace(hidden, " "));
    let cut: String = clean.chars().take(MAX_AGENT_NAME).collect();
    let cut = cut.trim_end_matches(is_space);
    if cut.is_empty() { DEFAULT_AGENT_NAME.to_owned() } else { cut.to_owned() }
}

/// A new agent and its token, for `app` when one was picked. Only the token's hash is kept.
pub fn make_agent(name: &str, now: Millis, app: Option<AgentAppId>) -> (AgentToken, String) {
    let token = new_token();
    let agent = AgentToken {
        id: new_id(),
        name: clean_agent_name(name),
        hash: hash_token(&token),
        created_at: now,
        last_used: None,
        app,
        installed: None,
    };
    (agent, token)
}

/// Takes as long wherever two hashes first differ.
fn same_hash(a: &str, b: &str) -> bool {
    a.len() == b.len() && a.bytes().zip(b.bytes()).fold(0, |all, (x, y)| all | (x ^ y)) == 0
}

/// The agent whose token this is, compared with every agent.
pub fn agent_for_token<'a>(agents: &'a [AgentToken], token: &str) -> Option<&'a AgentToken> {
    if !token.starts_with(TOKEN_PREFIX) || token.len() > 200 {
        return None;
    }
    let presented = hash_token(token);
    agents.iter().fold(None, |found, agent| {
        let same = same_hash(&agent.hash, &presented);
        found.or(same.then_some(agent))
    })
}

/// The token in an `Authorization: Bearer …` header.
pub fn bearer_token(header: &str) -> Option<&str> {
    let mut words = header.split(is_space).filter(|word| !word.is_empty());
    let (scheme, token) = (words.next()?, words.next()?);
    (scheme.eq_ignore_ascii_case("bearer") && words.next().is_none()).then_some(token)
}

/// Only this computer's own names for the server: a web page on any other name (DNS rebinding) is turned away.
pub fn host_allowed(host: &str, port: u16) -> bool {
    let host = host.to_ascii_lowercase();
    host == format!("127.0.0.1:{port}") || host == format!("localhost:{port}")
}

/// Settings' agents as saved, keeping only well formed ones.
pub fn clean_agents(saved: &Value) -> Vec<AgentToken> {
    let mut agents: Vec<AgentToken> = Vec::new();
    for item in saved.as_array().into_iter().flatten().filter_map(Value::as_object) {
        let (Some(id), Some(hash)) = (item.text("id"), item.text("hash")) else { continue };
        let hashed = hash.len() == 64 && hash.bytes().all(|b| matches!(b, b'0'..=b'9' | b'a'..=b'f'));
        if id.is_empty() || !hashed || agents.iter().any(|agent| agent.id == id) {
            continue;
        }
        #[expect(clippy::cast_possible_truncation, reason = "a time in ms")]
        let time = |key| item.num(key).map(|ms| ms as Millis);
        let app = item.get("app").and_then(|app| serde_json::from_value(app.clone()).ok());
        agents.push(AgentToken {
            id: id.to_owned(),
            name: clean_agent_name(item.text("name").unwrap_or_default()),
            hash: hash.to_owned(),
            created_at: time("createdAt").unwrap_or(0),
            last_used: time("lastUsed"),
            app,
            installed: (app.is_some() && item.is("installed")).then_some(true),
        });
    }
    agents
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;

    #[test]
    fn a_token_is_32_random_bytes_and_only_its_hash_finds_its_agent() {
        let (codex, token) = make_agent("Codex", 5, None);
        let (claude, other) = make_agent("Claude Code", 6, Some(AgentAppId::Claude));
        assert_eq!(BASE64_URL_SAFE_NO_PAD.decode(token.strip_prefix(TOKEN_PREFIX).unwrap()).unwrap().len(), 32);
        assert!(!serde_json::to_string(&codex).unwrap().contains(&token));
        assert_ne!(codex.id, claude.id);
        assert_eq!(codex.id.len(), 36);
        let agents = [claude.clone(), codex.clone()];
        assert_eq!(agent_for_token(&agents, &token), Some(&codex));
        assert_eq!(agent_for_token(&agents, &other), Some(&claude));
        for wrong in [&format!("{token}x"), "calmos_nope", ""] {
            assert_eq!(agent_for_token(&agents, wrong), None);
        }
        assert_eq!(agent_for_token(&[AgentToken { hash: "short".into(), ..codex }], &token), None);
    }

    #[test]
    fn the_bearer_header() {
        for (header, token) in [
            ("Bearer calmos_abc", Some("calmos_abc")),
            ("bearer  calmos_abc ", Some("calmos_abc")),
            ("Basic abc", None),
            ("Bearer a b", None),
            ("", None),
        ] {
            assert_eq!(bearer_token(header), token, "{header}");
        }
    }

    #[test]
    fn only_this_computers_names_on_the_servers_port() {
        for (host, allowed) in [
            ("127.0.0.1:47813", true),
            ("localhost:47813", true),
            ("LOCALHOST:47813", true),
            ("127.0.0.1", false),
            ("evil.example:47813", false),
            ("127.0.0.1:80", false),
            ("", false),
        ] {
            assert_eq!(host_allowed(host, MCP_PORT), allowed, "{host}");
        }
    }

    #[test]
    fn names_are_one_short_printable_line() {
        for (name, clean) in [("  Claude\n Code ", "Claude Code"), ("", "Claude Code"), ("a\u{202e}b", "a b"), ("Codex", "Codex")] {
            assert_eq!(clean_agent_name(name), clean);
        }
        assert_eq!(clean_agent_name(&"x".repeat(100)).len(), 40);
    }

    #[test]
    fn saved_agents_are_checked_one_by_one() {
        let good =
            json!({"id": "a", "name": "Codex", "hash": "a".repeat(64), "createdAt": 1, "lastUsed": 2, "app": "codex", "installed": true});
        let kept = clean_agents(&json!([
            good, good,
            {"id": "b", "name": "x", "hash": "nothex", "createdAt": 1},
            null, "x",
            {"id": "c", "hash": "b".repeat(64), "app": "gone", "installed": true},
        ]));
        assert_eq!(serde_json::to_value(&kept[0]).unwrap(), good);
        assert_eq!(
            serde_json::to_value(&kept[1]).unwrap(),
            json!({"id": "c", "name": "Claude Code", "hash": "b".repeat(64), "createdAt": 0})
        );
        assert_eq!(kept.len(), 2);
        assert_eq!(clean_agents(&json!("nope")), []);
    }
}
