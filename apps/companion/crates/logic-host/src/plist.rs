//! XML property lists, as `defaults export` writes them.

use serde_json::{Map, Value};

enum Frame {
    Dict(Map<String, Value>, Option<String>),
    Array(Vec<Value>),
    Text(String, String),
}

/// Cuts every `open`...`close` out of `text`.
fn without(text: &str, open: &str, close: &str) -> String {
    let mut out = String::with_capacity(text.len());
    let mut rest = text;
    while let Some(start) = rest.find(open) {
        let Some(end) = rest[start..].find(close) else { break };
        out.push_str(&rest[..start]);
        rest = &rest[start + end + close.len()..];
    }
    out + rest
}

fn decode(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    let mut rest = text;
    while let Some(at) = rest.find('&') {
        out.push_str(&rest[..at]);
        rest = &rest[at..];
        let known = rest.find(';').and_then(|end| {
            let name = &rest[1..end];
            let char = match name {
                "lt" => '<',
                "gt" => '>',
                "amp" => '&',
                "quot" => '"',
                "apos" => '\'',
                _ => {
                    let number = name.strip_prefix('#')?;
                    let code = match number.strip_prefix(['x', 'X']) {
                        Some(hex) => u32::from_str_radix(hex, 16).ok()?,
                        None => number.parse().ok()?,
                    };
                    char::from_u32(code)?
                }
            };
            Some((char, end + 1))
        });
        let (char, used) = known.unwrap_or(('&', 1));
        out.push(char);
        rest = &rest[used..];
    }
    out + rest
}

fn number(text: &str) -> Value {
    let text = text.trim();
    text.parse::<i64>().map(Value::from).or_else(|_| text.parse::<f64>().map(Value::from)).unwrap_or(Value::Null)
}

fn scalar(tag: &str, text: &str) -> Value {
    match tag {
        "integer" | "real" => number(text),
        "true" => Value::Bool(true),
        "false" => Value::Bool(false),
        _ => Value::String(decode(text)),
    }
}

fn put(stack: &mut [Frame], root: &mut Option<Value>, value: Value) -> Result<(), String> {
    match stack.last_mut() {
        None => *root = Some(value),
        Some(Frame::Array(items)) => items.push(value),
        Some(Frame::Dict(items, key)) => {
            items.insert(key.take().ok_or("A value without a key")?, value);
        }
        Some(Frame::Text(..)) => return Err("A value inside text".into()),
    }
    Ok(())
}

/// Reads dicts, arrays, strings, numbers and booleans. Data and dates come back as their text.
/// Anything it can't follow is an error.
pub fn parse_plist_xml(xml: &str) -> Result<Value, String> {
    let body = without(&without(&without(xml, "<?", "?>"), "<!--", "-->"), "<!DOCTYPE", ">");
    let mut stack: Vec<Frame> = Vec::new();
    let mut root = None;
    let mut rest = body.as_str();
    while !rest.is_empty() {
        let Some(after) = rest.strip_prefix('<') else {
            let (text, next) = rest.split_at(rest.find('<').unwrap_or(rest.len()));
            rest = next;
            match stack.last_mut() {
                Some(Frame::Text(_, held)) => held.push_str(text),
                _ if text.trim().is_empty() => {}
                _ => return Err("Stray text".into()),
            }
            continue;
        };
        let (inside, next) = after.split_once('>').ok_or("The list ends early")?;
        rest = next;
        let closes = inside.starts_with('/');
        let alone = !closes && inside.ends_with('/');
        let name = inside.trim_start_matches('/');
        let tag = &name[..name.find(|c: char| !c.is_ascii_alphabetic()).unwrap_or(name.len())];
        if tag == "plist" {
            continue;
        }
        if closes {
            let unexpected = || format!("Unexpected </{tag}>");
            match stack.pop().ok_or_else(unexpected)? {
                Frame::Text(open, _) if open != tag => return Err(unexpected()),
                Frame::Text(_, text) if tag == "key" => match stack.last_mut() {
                    Some(Frame::Dict(_, key)) => *key = Some(decode(&text)),
                    _ => return Err("A key outside a dict".into()),
                },
                Frame::Text(_, text) => put(&mut stack, &mut root, scalar(tag, &text))?,
                Frame::Dict(items, _) if tag == "dict" => put(&mut stack, &mut root, Value::Object(items))?,
                Frame::Array(items) if tag == "array" => put(&mut stack, &mut root, Value::Array(items))?,
                _ => return Err(unexpected()),
            }
            continue;
        }
        if alone {
            let value = match tag {
                "dict" => Value::Object(Map::new()),
                "array" => Value::Array(Vec::new()),
                "key" => return Err("An empty key".into()),
                _ => scalar(tag, ""),
            };
            put(&mut stack, &mut root, value)?;
            continue;
        }
        if let Some(Frame::Text(open, _)) = stack.last() {
            return Err(format!("<{tag}> inside <{open}>"));
        }
        stack.push(match tag {
            "dict" => Frame::Dict(Map::new(), None),
            "array" => Frame::Array(Vec::new()),
            _ => Frame::Text(tag.to_owned(), String::new()),
        });
    }
    if stack.is_empty() { root.ok_or_else(|| "The list is empty".into()) } else { Err("The list ends early".into()) }
}
