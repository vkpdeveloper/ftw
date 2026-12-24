//! JSON-RPC 2.0 for MCP: initialize, ping, tools/list, tools/call, notifications and batches. The server does HTTP.

use base64::Engine;
use base64::prelude::BASE64_STANDARD;
use calm_mcp_dev::tool::{Content, ToolOutput};
use serde_json::{Value, json};

use crate::text::{Fields, Read};

const PROTOCOL_VERSIONS: [&str; 4] = ["2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05"];
const DEFAULT_PROTOCOL: &str = "2025-06-18";

const PARSE_ERROR: i32 = -32700;
const INVALID_REQUEST: i32 = -32600;
const METHOD_NOT_FOUND: i32 = -32601;
const INVALID_PARAMS: i32 = -32602;

/// What the server says about itself at initialize: how to work the phone, for the agent to read first.
pub(crate) const INSTRUCTIONS: &str = include_str!("instructions.txt");

pub(crate) trait Calls: Sync {
    fn version(&self) -> &str;
    /// The `tools` of tools/list.
    fn list_tools(&self) -> Value;
    /// `None` when there is no such tool.
    fn call_tool(&self, name: &str, args: &Value) -> impl Future<Output = Option<ToolOutput>> + Send;
}

/// What to answer over HTTP.
#[derive(Debug, PartialEq)]
pub(crate) enum Reply {
    Json(Value),
    /// 400, with why.
    Bad(Value),
    /// 202 with no body: there was nothing to answer.
    Accepted,
}

fn error(id: &Value, code: i32, message: impl Into<String>) -> Value {
    json!({"jsonrpc": "2.0", "id": id, "error": {"code": code, "message": message.into()}})
}

fn result(id: &Value, result: Value) -> Value {
    json!({"jsonrpc": "2.0", "id": id, "result": result})
}

/// A tool's answer as tools/call gives it.
pub(crate) fn output_json(output: ToolOutput) -> Value {
    let content: Vec<Value> = output
        .content
        .into_iter()
        .map(|part| match part {
            Content::Text(text) => json!({"type": "text", "text": text}),
            Content::Image { bytes, mime } => json!({"type": "image", "data": BASE64_STANDARD.encode(bytes), "mimeType": mime}),
        })
        .collect();
    let mut out = json!({"content": content});
    if let Some(structured) = output.structured {
        out["structuredContent"] = structured;
    }
    if output.is_error {
        out["isError"] = true.into();
    }
    out
}

/// The answer to one message, or `None` when it gets none (a notification, or a response from the client).
async fn handle_message(message: &Value, calls: &impl Calls) -> Option<Value> {
    let null = Value::Null;
    let Some(message) = message.as_object() else { return Some(error(&null, INVALID_REQUEST, "Invalid request")) };
    let sent_id = message.get("id");
    let id = sent_id.filter(|id| id.is_string() || id.is_number());
    let Some(method) = message.text("method") else {
        // A response to something the server asked: it never asks, so there is nothing to do.
        if sent_id.is_some() && (message.contains_key("result") || message.contains_key("error")) {
            return None;
        }
        return Some(error(id.unwrap_or(&null), INVALID_REQUEST, "Invalid request"));
    };
    sent_id?;
    if message.text("jsonrpc") != Some("2.0") {
        return Some(error(id.unwrap_or(&null), INVALID_REQUEST, "jsonrpc must be \"2.0\""));
    }
    let Some(id) = id else { return Some(error(&null, INVALID_REQUEST, "id must be a string or a number")) };
    let empty = Fields::new();
    let params = match message.get("params") {
        None => &empty,
        Some(Value::Object(params)) => params,
        Some(_) => return Some(error(id, INVALID_PARAMS, "params must be an object")),
    };
    Some(match method {
        "initialize" => {
            let asked = params.text("protocolVersion").filter(|asked| PROTOCOL_VERSIONS.contains(asked));
            result(
                id,
                json!({
                    "protocolVersion": asked.unwrap_or(DEFAULT_PROTOCOL),
                    "capabilities": {"tools": {"listChanged": false}},
                    "serverInfo": {"name": "calmos", "title": "CalmOS", "version": calls.version()},
                    "instructions": INSTRUCTIONS,
                }),
            )
        }
        "ping" => result(id, json!({})),
        "tools/list" => result(id, json!({"tools": calls.list_tools()})),
        "tools/call" => match params.text("name") {
            None => error(id, INVALID_PARAMS, "params.name must be the tool name"),
            Some(name) => match calls.call_tool(name, params.get("arguments").unwrap_or(&Value::Null)).await {
                Some(output) => result(id, output_json(output)),
                None => error(id, INVALID_PARAMS, format!("Unknown tool: {name}")),
            },
        },
        _ => error(id, METHOD_NOT_FOUND, format!("Method not found: {method}")),
    })
}

/// A POST body: one message, or a batch answered in order.
pub(crate) async fn handle_body(body: &[u8], calls: &impl Calls) -> Reply {
    let Ok(parsed) = serde_json::from_slice::<Value>(body) else { return Reply::Bad(error(&Value::Null, PARSE_ERROR, "Parse error")) };
    let Value::Array(batch) = parsed else {
        return handle_message(&parsed, calls).await.map_or(Reply::Accepted, Reply::Json);
    };
    if batch.is_empty() {
        return Reply::Bad(error(&Value::Null, INVALID_REQUEST, "Empty batch"));
    }
    let mut replies = Vec::new();
    // One after another: actions in a batch act on the screen in the order sent.
    for message in &batch {
        replies.extend(handle_message(message, calls).await);
    }
    if replies.is_empty() { Reply::Accepted } else { Reply::Json(replies.into()) }
}

#[cfg(test)]
mod tests {
    use super::*;

    struct Echo;

    impl Calls for Echo {
        fn version(&self) -> &'static str {
            "1.2.3"
        }

        fn list_tools(&self) -> Value {
            json!([{"name": "tap"}])
        }

        async fn call_tool(&self, name: &str, args: &Value) -> Option<ToolOutput> {
            (name != "nope").then(|| ToolOutput { content: vec![Content::Text(format!("ran {name} {args}"))], ..ToolOutput::default() })
        }
    }

    async fn ask(message: Value) -> Reply {
        handle_body(message.to_string().as_bytes(), &Echo).await
    }

    #[tokio::test]
    async fn initialize_echoes_a_known_version_and_says_how_to_work_the_phone() {
        for (asked, given) in [("2025-03-26", "2025-03-26"), ("1999-01-01", DEFAULT_PROTOCOL)] {
            let reply = ask(json!({"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {"protocolVersion": asked}})).await;
            let info = json!({
                "protocolVersion": given,
                "capabilities": {"tools": {"listChanged": false}},
                "serverInfo": {"name": "calmos", "title": "CalmOS", "version": "1.2.3"},
                "instructions": INSTRUCTIONS,
            });
            assert_eq!(reply, Reply::Json(json!({"jsonrpc": "2.0", "id": 1, "result": info})));
        }
    }

    #[tokio::test]
    async fn errors_are_for_the_protocol_itself() {
        for (message, id, code, text) in [
            (
                json!({"jsonrpc": "2.0", "id": 5, "method": "tools/call", "params": {"name": "nope"}}),
                json!(5),
                -32602,
                "Unknown tool: nope",
            ),
            (json!({"jsonrpc": "2.0", "id": 6, "method": "tools/call"}), json!(6), -32602, "params.name must be the tool name"),
            (json!({"jsonrpc": "2.0", "id": 7, "method": "resources/list"}), json!(7), -32601, "Method not found: resources/list"),
            (json!({"jsonrpc": "1.0", "id": 9, "method": "ping"}), json!(9), -32600, "jsonrpc must be \"2.0\""),
            (json!({"jsonrpc": "2.0", "id": {}, "method": "ping"}), json!(null), -32600, "id must be a string or a number"),
            (json!({"jsonrpc": "2.0", "id": 10, "method": "ping", "params": [1]}), json!(10), -32602, "params must be an object"),
            (json!({"jsonrpc": "2.0", "id": 11}), json!(11), -32600, "Invalid request"),
            (json!("x"), json!(null), -32600, "Invalid request"),
        ] {
            assert_eq!(ask(message).await, Reply::Json(error(&id, code, text)));
        }
    }

    #[tokio::test]
    async fn notifications_and_client_responses_get_no_answer() {
        for message in [
            json!({"jsonrpc": "2.0", "method": "notifications/initialized"}),
            json!({"jsonrpc": "1.0", "method": "notifications/cancelled", "params": {"requestId": 1}}),
            json!({"jsonrpc": "2.0", "id": 3, "result": {}}),
            json!([{"jsonrpc": "2.0", "method": "notifications/initialized"}]),
        ] {
            assert_eq!(ask(message).await, Reply::Accepted);
        }
    }

    #[tokio::test]
    async fn batches_answer_in_order_and_bad_bodies_say_so() {
        let batch = json!([
            {"jsonrpc": "2.0", "id": "a", "method": "ping"},
            {"jsonrpc": "2.0", "method": "notifications/initialized"},
            {"jsonrpc": "2.0", "id": 2, "method": "tools/call", "params": {"name": "tap", "arguments": {"element": 1}}},
            {"jsonrpc": "2.0", "id": 3, "method": "tools/list", "params": {}},
        ]);
        let replies = json!([
            {"jsonrpc": "2.0", "id": "a", "result": {}},
            {"jsonrpc": "2.0", "id": 2, "result": {"content": [{"type": "text", "text": "ran tap {\"element\":1}"}]}},
            {"jsonrpc": "2.0", "id": 3, "result": {"tools": [{"name": "tap"}]}},
        ]);
        assert_eq!(ask(batch).await, Reply::Json(replies));
        assert_eq!(ask(json!([])).await, Reply::Bad(error(&Value::Null, INVALID_REQUEST, "Empty batch")));
        assert_eq!(handle_body(b"{nope", &Echo).await, Reply::Bad(error(&Value::Null, PARSE_ERROR, "Parse error")));
    }
}
