//! What a tool is and answers, shared with `calm-mcp`, which serves them all.

use serde_json::Value;

/// One tool as `tools/list` shows it.
#[derive(Clone, Debug, PartialEq)]
pub struct ToolDef {
    pub name: &'static str,
    pub title: Option<String>,
    pub description: String,
    /// JSON Schema of the arguments.
    pub input_schema: Value,
    /// MCP hints such as `readOnlyHint`, or null.
    pub annotations: Value,
}

#[derive(Clone, Debug, PartialEq)]
pub enum Content {
    Text(String),
    Image { bytes: Vec<u8>, mime: String },
}

#[derive(Clone, Debug, Default, PartialEq)]
pub struct ToolOutput {
    pub content: Vec<Content>,
    pub structured: Option<Value>,
    pub is_error: bool,
}
