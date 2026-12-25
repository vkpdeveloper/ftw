//! Argument and tool names agents reach for in place of the real ones.

use serde_json::{Value, json};

use super::tool_named;
use crate::plan::SETTINGS_PAGES;
use crate::text::{Fields, fields, is_space, round, trim};

/// Names agents give `wait`'s length in seconds.
const SECONDS: [&str; 7] = ["seconds", "secs", "sec", "s", "timeout_s", "duration_s", "timeout_seconds"];
/// The shortest and longest one `wait`, on the phone too.
const WAIT_MIN: i64 = 100;
const WAIT_MAX: i64 = 10_000;

/// The name `tool` has for an argument given as `name`.
fn argument(tool: &str, name: &str) -> Option<&'static str> {
    Some(match (tool, name) {
        ("open_settings", "section" | "screen" | "name" | "setting") => "page",
        ("navigate", "key" | "button" | "nav") => "action",
        ("open_app", "name" | "package" | "pkg" | "package_name" | "app_name") => "app",
        ("swipe", "duration" | "ms") => "duration_ms",
        ("swipe" | "scroll", "dir") => "direction",
        ("wait", "until" | "text") => "until_text",
        ("wait", "timeout_ms" | "duration_ms") => "ms",
        ("set_value", "to") => "value",
        ("type_text", "value") => "text",
        ("type_text", "field") => "into",
        ("tap", "long_press") => "long",
        ("open_link", "link") => "url",
        ("app_actions", "app" | "package" | "packages" | "pkg" | "pkgs") => "apps",
        ("app_actions", "filter") => "query",
        ("run_app_action", "action" | "action_id") => "id",
        ("run_app_action", "args" | "arguments" | "values") => "params",
        ("run_app_action", "package" | "pkg") => "app",
        (_, "index" | "element_id" | "element_index") => "element",
        _ => return None,
    })
}

/// A Settings page by another name.
fn page(name: &str) -> Option<&'static str> {
    if let Some((page, _)) = SETTINGS_PAGES.iter().find(|(page, _)| *page == name) {
        return Some(page);
    }
    Some(match name {
        "about_phone" | "device" | "version" | "android_version" | "software" => "about",
        "wi_fi" | "network" | "internet" => "wifi",
        "date_time" | "time" => "date",
        "languages" => "language",
        "applications" => "apps",
        "home" | "settings" => "main",
        _ => return None,
    })
}

/// Tools agents name in `do_steps` that are another tool, with the arguments that make them so.
fn step(tool: &str) -> Option<(&'static str, Value)> {
    Some(match tool {
        "long_press" => ("tap", json!({"long": true})),
        "click" => ("tap", json!({})),
        "type" => ("type_text", json!({})),
        "key" => ("press_key", json!({})),
        "back" => ("navigate", json!({"action": "back"})),
        "home" => ("navigate", json!({"action": "home"})),
        _ => return None,
    })
}

fn fix_step(given: &Value) -> Value {
    let named = given.get("tool").and_then(Value::as_str).and_then(step);
    let (Some((tool, extra)), Some(given)) = (named, given.as_object()) else { return given.clone() };
    let mut fixed = fields(extra);
    fixed.extend(given.clone());
    fixed.insert("tool".into(), tool.into());
    fixed.into()
}

/// `elementId` as `element_id`.
fn snake(name: &str) -> String {
    let mut out = String::with_capacity(name.len() + 4);
    let mut after_word = false;
    for c in name.chars() {
        if after_word && c.is_ascii_uppercase() {
            out.push('_');
        }
        after_word = c.is_ascii_lowercase() || c.is_ascii_digit();
        out.extend(c.to_lowercase());
    }
    out
}

/// A list's texts and numbers, as one text.
fn joined(list: &[Value]) -> String {
    let word = |value: &Value| match value {
        Value::String(text) => text.clone(),
        Value::Number(number) => number.to_string(),
        _ => String::new(),
    };
    list.iter().map(word).collect::<Vec<_>>().join(", ")
}

/// The arguments with the names agents often use in place of a tool's own renamed (camelCase, section for page, index for
/// element), before they are checked. A name the tool takes is never changed, and an alias doesn't replace an argument
/// given under its own name.
pub(crate) fn fix_args(name: &str, raw: &Value) -> Value {
    let (Some(tool), Some(given)) = (tool_named(name), raw.as_object()) else { return raw.clone() };
    if name == "do_steps"
        && let Some(Value::Array(steps)) = given.get("steps")
    {
        let mut fixed = given.clone();
        fixed.insert("steps".into(), steps.iter().map(fix_step).collect());
        return fixed.into();
    }
    let mut out = Fields::new();
    let mut renamed = Vec::new();
    for (key, value) in given {
        let snake = snake(key);
        let own = [key, &snake].into_iter().find(|name| tool.schema.takes(name)).cloned();
        let to = own.or_else(|| argument(name, &snake).filter(|to| tool.schema.takes(to)).map(str::to_owned));
        match to {
            Some(to) if to != *key => renamed.push((to, value)),
            _ => {
                out.insert(key.clone(), value.clone());
            }
        }
    }
    for (to, value) in renamed {
        out.entry(to).or_insert_with(|| value.clone());
    }
    if let Some(Value::String(direction)) = out.get_mut("direction") {
        *direction = trim(direction).to_lowercase();
    }
    match name {
        "app_actions" => {
            if let Some(Value::Array(apps)) = out.get("apps") {
                let apps = joined(apps);
                out.insert("apps".into(), apps.into());
            }
        }
        "open_settings" => {
            if let Some(Value::String(given)) = out.get_mut("page") {
                let words = trim(given).to_lowercase();
                let words: Vec<&str> = words.split(|c| c == '-' || is_space(c)).filter(|word| !word.is_empty()).collect();
                if let Some(page) = page(&words.join("_")) {
                    page.clone_into(given);
                }
            }
        }
        "wait" => fix_wait(&mut out),
        _ => {}
    }
    out.into()
}

/// Seconds come in as seconds or secs; a wait past the phone's limit waits as long as it can rather than failing.
fn fix_wait(args: &mut Fields) {
    for key in SECONDS {
        let Some(seconds) = args.get(key).and_then(Value::as_f64) else { continue };
        args.shift_remove(key);
        args.entry("ms").or_insert_with(|| round(seconds * 1000.0).into());
    }
    if let Some(ms) = args.get("ms").filter(|ms| ms.is_number()).and_then(Value::as_f64) {
        args.insert("ms".into(), round(ms).clamp(WAIT_MIN, WAIT_MAX).into());
    }
}
