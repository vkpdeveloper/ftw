//! Small edits to JSON and JSON-with-comments settings files that keep everything else as it was: comments, order,
//! spacing. Parses into a tree of offsets, then splices text.

use serde::Serialize;
use serde_json::ser::PrettyFormatter;
use serde_json::{Serializer, Value, json};

/// The file is broken, or written in a form CalmOS can't edit safely, so it must be left as it is.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) struct CantEdit;

type Parsed<T> = Result<T, CantEdit>;

#[derive(Debug)]
struct Node {
    start: usize,
    end: usize,
    /// An object's properties; `None` for any other value.
    props: Option<Vec<Prop>>,
}

#[derive(Debug)]
struct Prop {
    key: String,
    /// Where the key's opening quote is.
    start: usize,
    value: Node,
    /// Where the comma after the value is, when one follows.
    comma: Option<usize>,
}

impl Node {
    /// The last property with this key, as JSON parsers keep the last one.
    fn prop(&self, key: &str) -> Option<&Prop> {
        self.props.as_ref()?.iter().rfind(|prop| prop.key == key)
    }

    fn at(&self, path: &[&str]) -> Option<&Node> {
        path.iter().try_fold(self, |node, key| Some(&node.prop(key)?.value))
    }
}

struct Parser<'a> {
    text: &'a str,
    at: usize,
}

impl Parser<'_> {
    fn peek(&self) -> Option<u8> {
        self.text.as_bytes().get(self.at).copied()
    }

    /// Moves past `byte`, if it is next.
    fn take(&mut self, byte: u8) -> bool {
        let there = self.peek() == Some(byte);
        self.at += usize::from(there);
        there
    }

    fn need(&mut self, byte: u8) -> Parsed<()> {
        if self.take(byte) { Ok(()) } else { Err(CantEdit) }
    }

    /// Past spaces and comments.
    fn skip(&mut self) -> Parsed<()> {
        loop {
            let rest = &self.text.as_bytes()[self.at..];
            self.at += match rest {
                [b' ' | b'\t' | b'\n' | b'\r', ..] => 1,
                [b'/', b'/', ..] => rest.iter().position(|b| *b == b'\n').unwrap_or(rest.len()),
                [b'/', b'*', ..] => rest[2..].windows(2).position(|two| two == b"*/").ok_or(CantEdit)? + 4,
                _ => return Ok(()),
            };
        }
    }

    fn string(&mut self) -> Parsed<String> {
        let start = self.at;
        self.need(b'"')?;
        loop {
            match self.peek() {
                Some(b'\\') => self.at += 2,
                Some(b'"') => break,
                Some(b'\n') | None => return Err(CantEdit),
                Some(_) => self.at += 1,
            }
        }
        self.at += 1;
        serde_json::from_str(&self.text[start..self.at]).map_err(|_| CantEdit)
    }

    fn value(&mut self, depth: usize) -> Parsed<Node> {
        if depth > 200 {
            return Err(CantEdit);
        }
        self.skip()?;
        let start = self.at;
        let props = match self.peek() {
            Some(b'{') => Some(self.object(depth)?),
            Some(b'[') => {
                self.array(depth)?;
                None
            }
            Some(b'"') => {
                self.string()?;
                None
            }
            _ => {
                let rest = &self.text[start..];
                let word = &rest[..rest.find(|c: char| !(c.is_ascii_alphanumeric() || "+-.".contains(c))).unwrap_or(rest.len())];
                serde_json::from_str::<Value>(word).map_err(|_| CantEdit)?;
                self.at += word.len();
                None
            }
        };
        Ok(Node { start, end: self.at, props })
    }

    fn object(&mut self, depth: usize) -> Parsed<Vec<Prop>> {
        self.need(b'{')?;
        let mut props = Vec::new();
        loop {
            self.skip()?;
            if self.take(b'}') {
                return Ok(props);
            }
            let start = self.at;
            let key = self.string()?;
            self.skip()?;
            self.need(b':')?;
            let value = self.value(depth + 1)?;
            self.skip()?;
            let comma = (self.peek() == Some(b',')).then_some(self.at);
            if !self.take(b',') && self.peek() != Some(b'}') {
                return Err(CantEdit);
            }
            props.push(Prop { key, start, value, comma });
        }
    }

    fn array(&mut self, depth: usize) -> Parsed<()> {
        self.need(b'[')?;
        loop {
            self.skip()?;
            if self.take(b']') {
                return Ok(());
            }
            self.value(depth + 1)?;
            self.skip()?;
            if !self.take(b',') && self.peek() != Some(b']') {
                return Err(CantEdit);
            }
        }
    }
}

const BOM: &str = "\u{feff}";

/// Reads JSON with `//` and `/*` comments and trailing commas. `None` for an empty file.
fn parse(text: &str) -> Parsed<Option<Node>> {
    let mut parser = Parser { text, at: if text.starts_with(BOM) { BOM.len() } else { 0 } };
    parser.skip()?;
    if parser.at == text.len() {
        return Ok(None);
    }
    let root = parser.value(0)?;
    parser.skip()?;
    if parser.at == text.len() { Ok(Some(root)) } else { Err(CantEdit) }
}

/// Whether something is at `path`.
pub(crate) fn has_at(text: &str, path: &[&str]) -> Parsed<bool> {
    Ok(parse(text)?.is_some_and(|root| root.at(path).is_some()))
}

/// The keys of the object at `path`; `None` when there is no object.
pub(crate) fn keys_at(text: &str, path: &[&str]) -> Parsed<Option<Vec<String>>> {
    let keys = |root: Node| Some(root.at(path)?.props.as_ref()?.iter().map(|prop| prop.key.clone()).collect());
    Ok(parse(text)?.and_then(keys))
}

/// How the file is laid out.
struct Style<'a> {
    /// The first indented line's spaces or tab, else two spaces.
    unit: &'a str,
    eol: &'static str,
}

impl<'a> Style<'a> {
    fn of(text: &'a str) -> Self {
        let indent = text.split('\n').skip(1).find_map(|line| {
            let rest = line.trim_start_matches([' ', '\t']);
            let indent = &line[..line.len() - rest.len()];
            (!indent.is_empty() && rest.starts_with(['"', '}', ']'])).then_some(indent)
        });
        let unit = match indent {
            Some(indent) if indent.starts_with('\t') => "\t",
            Some(indent) => indent,
            None => "  ",
        };
        Self { unit, eol: if text.contains("\r\n") { "\r\n" } else { "\n" } }
    }

    /// `value` as JSON, its later lines indented by `base`.
    fn render(&self, value: &Value, base: &str) -> String {
        let mut out = Vec::new();
        let mut serializer = Serializer::with_formatter(&mut out, PrettyFormatter::with_indent(self.unit.as_bytes()));
        value.serialize(&mut serializer).expect("a JSON value always serializes");
        String::from_utf8(out).expect("JSON is text").replace('\n', &format!("{}{base}", self.eol))
    }
}

/// The whitespace before `offset` on its line, when only whitespace is there.
fn line_indent(text: &str, offset: usize) -> Option<&str> {
    let start = text[..offset].rfind('\n').map_or(0, |at| at + 1);
    let before = &text[start..offset];
    before.bytes().all(|b| matches!(b, b' ' | b'\t')).then_some(before)
}

fn nest(path: &[&str], value: Value) -> Value {
    path.iter().rfold(value, |inner, key| json!({ *key: inner }))
}

/// Sets `path` to `value`, adding the objects on the way, and leaves the rest of the text exactly as it was.
pub(crate) fn set_at(text: &str, path: &[&str], value: Value) -> Parsed<String> {
    let style = Style::of(text);
    let Some(root) = parse(text)? else {
        let lead = if text.starts_with(BOM) { BOM } else { "" };
        return Ok(format!("{lead}{}{}", style.render(&nest(path, value), ""), style.eol));
    };
    let mut node = &root;
    let mut path = path;
    loop {
        let props = node.props.as_ref().ok_or(CantEdit)?;
        let (key, rest) = path.split_first().ok_or(CantEdit)?;
        let Some(prop) = node.prop(key) else { return Ok(insert(text, node, props.last(), key, &nest(rest, value), &style)) };
        if rest.is_empty() || prop.value.props.is_none() {
            let base = line_indent(text, prop.start).unwrap_or_default();
            let new = style.render(&nest(rest, value), base);
            return Ok([&text[..prop.value.start], &new, &text[prop.value.end..]].concat());
        }
        (node, path) = (&prop.value, rest);
    }
}

fn insert(text: &str, object: &Node, last: Option<&Prop>, key: &str, value: &Value, style: &Style<'_>) -> String {
    let eol = style.eol;
    // The indent of the line the object opens on, which usually starts with its key.
    let line = &text[text[..object.start].rfind('\n').map_or(0, |at| at + 1)..];
    let outer = &line[..line.len() - line.trim_start_matches([' ', '\t']).len()];
    let inner = format!("{outer}{}", style.unit);
    let indent = last.and_then(|last| line_indent(text, last.start)).unwrap_or(&inner);
    let entry = format!("{eol}{indent}{}: {}", Value::from(key), style.render(value, indent));
    if let Some(last) = last {
        let (before, after) = text.split_at(last.value.end);
        return format!("{before},{entry}{after}");
    }
    let (before, after) = text.split_at(object.start + 1);
    // An empty object loses its inner spaces; one holding only comments keeps them after the new entry.
    if text[object.start + 1..object.end - 1].trim().is_empty() {
        format!("{before}{entry}{eol}{outer}{}", &text[object.end - 1..])
    } else {
        format!("{before}{entry}{after}")
    }
}

/// Takes `path` out, with its comma and its line, and leaves the rest as it was. The same text when it isn't there.
pub(crate) fn remove_at(text: &str, path: &[&str]) -> Parsed<String> {
    let mut out = text.to_owned();
    let Some((key, parents)) = path.split_last() else { return Ok(out) };
    // Every copy of the key goes, one at a time, parsing again after each.
    loop {
        let root = parse(&out)?;
        let props = root.as_ref().and_then(|root| root.at(parents)).and_then(|node| node.props.as_deref());
        let Some((props, index)) = props.and_then(|props| Some((props, props.iter().rposition(|prop| prop.key == *key)?))) else {
            return Ok(out);
        };
        out = without_prop(&out, props, index);
    }
}

fn without_prop(text: &str, props: &[Prop], index: usize) -> String {
    let prop = &props[index];
    // The comma before the last property, which would be left hanging; a file that ends its lists with one keeps it.
    let hanging = props[..index].last().and_then(|before| before.comma).filter(|_| index + 1 == props.len() && prop.comma.is_none());
    let indent = line_indent(text, prop.start);
    // On one line, the last one goes from the comma before it: {"a": 1, "b": 2} becomes {"a": 1}.
    if let (Some(comma), None) = (hanging, indent) {
        return [&text[..comma], &text[prop.value.end..]].concat();
    }
    let start = prop.start - indent.map_or(0, str::len);
    let mut end = prop.comma.map_or(prop.value.end, |comma| comma + 1);
    let rest = text[end..].trim_start_matches([' ', '\t']);
    // The rest of its line goes too, when nothing but spaces is left on it.
    let line_end = rest.strip_prefix("\r\n").or_else(|| rest.strip_prefix('\n'));
    match (indent, line_end) {
        (Some(_), Some(next)) => end = text.len() - next.len(),
        (Some(_), None) => {}
        (None, _) => end = text.len() - rest.len(),
    }
    match hanging {
        Some(comma) => [&text[..comma], &text[comma + 1..start], &text[end..]].concat(),
        None => [&text[..start], &text[end..]].concat(),
    }
}

/// The value at `path`, comments dropped.
#[cfg(test)]
pub(crate) fn value_at(text: &str, path: &[&str]) -> Option<Value> {
    fn value(text: &str, node: &Node) -> Value {
        match &node.props {
            Some(props) => props.iter().map(|prop| (prop.key.clone(), value(text, &prop.value))).collect(),
            None => serde_json::from_str(&text[node.start..node.end]).expect("no comments in lists here"),
        }
    }
    Some(value(text, parse(text).ok()??.at(path)?))
}

#[cfg(test)]
mod tests {
    use super::*;

    const ENTRY: [&str; 2] = ["mcpServers", "calmos"];

    fn set(text: &str, path: &[&str], value: Value) -> String {
        set_at(text, path, value).expect("an edit")
    }

    #[test]
    fn reads_comments_and_trailing_commas_and_refuses_broken_files() {
        assert_eq!(has_at("// top\n{ /* a */ \"a\": [1, 2,], \"b\": {\"c\": null,}, }", &["b", "c"]), Ok(true));
        assert_eq!(has_at("  \n", &["a"]), Ok(false));
        for broken in [r#"{"a": }"#, r#"{"a": 1} x"#, r#"{"a": "un"#, r#"{"a": 01}"#, "{ /* open", r#"{"a" 1}"#, "[1 2]", "{,}"] {
            assert_eq!(has_at(broken, &["a"]), Err(CantEdit), "{broken}");
        }
        assert_eq!(set_at("[1]", &["a"], 1.into()), Err(CantEdit));
        assert_eq!(has_at(&"[".repeat(5_000), &["a"]), Err(CantEdit));
    }

    #[test]
    fn an_entry_goes_in_and_everything_else_stays() {
        let url = json!({ "url": "u" });
        let cases = [
            // Comments, order and indent are kept.
            (
                "{\n    // my servers\n    \"mcpServers\": {\n        \"other\": { \"url\": \"https://x\" } // keep\n    },\n    \"theme\": \"dark\"\n}\n",
                "{\n    // my servers\n    \"mcpServers\": {\n        \"other\": { \"url\": \"https://x\" },\n        \"calmos\": {\n            \"url\": \"u\"\n        } // keep\n    },\n    \"theme\": \"dark\"\n}\n",
            ),
            ("", "{\n  \"mcpServers\": {\n    \"calmos\": {\n      \"url\": \"u\"\n    }\n  }\n}\n"),
            (
                "{\r\n\t\"a\": 1\r\n}\r\n",
                "{\r\n\t\"a\": 1,\r\n\t\"mcpServers\": {\r\n\t\t\"calmos\": {\r\n\t\t\t\"url\": \"u\"\r\n\t\t}\r\n\t}\r\n}\r\n",
            ),
            (
                "{\n  \"mcpServers\": { // none yet\n  }\n}",
                "{\n  \"mcpServers\": {\n    \"calmos\": {\n      \"url\": \"u\"\n    } // none yet\n  }\n}",
            ),
            // Replaced in place.
            (
                "{\n  \"mcpServers\": {\n    \"calmos\": 1, \"b\": 2\n  }\n}",
                "{\n  \"mcpServers\": {\n    \"calmos\": {\n      \"url\": \"u\"\n    }, \"b\": 2\n  }\n}",
            ),
        ];
        for (before, after) in cases {
            let out = set(before, &ENTRY, url.clone());
            assert_eq!(out, after);
            assert_eq!(set(&out, &ENTRY, url.clone()), out, "a second time changes nothing");
        }
        assert_eq!(set(r#"{"a": "x"}"#, &["b"], 1.into()), "{\"a\": \"x\",\n  \"b\": 1}");
        assert_eq!(set(r#"{"a": "x"}"#, &["a"], "y".into()), r#"{"a": "y"}"#);
        assert_eq!(value_at(&set(r#"{"mcpServers": null}"#, &ENTRY, 1.into()), &[]), Some(json!({ "mcpServers": { "calmos": 1 } })));
    }

    #[test]
    fn removal_takes_the_line_and_the_right_comma() {
        let cases = [
            ("{\n  \"a\": 1,\n  \"calmos\": 2,\n  \"b\": 3\n}", "{\n  \"a\": 1,\n  \"b\": 3\n}"),
            ("{\n  \"a\": 1,\n  \"calmos\": {\n    \"url\": \"x\"\n  }\n}\n", "{\n  \"a\": 1\n}\n"),
            (r#"{"a": "x", "calmos": "y"}"#, r#"{"a": "x"}"#),
            (r#"{"a":1,"calmos":2}"#, r#"{"a":1}"#),
            (r#"{"calmos":2,"a":1}"#, r#"{"a":1}"#),
            (r#"{"calmos":2}"#, "{}"),
            ("{\n  \"a\": 1,\n  \"calmos\": 2,\n}", "{\n  \"a\": 1,\n}"),
            (r#"{"calmos":1,"x":2,"calmos":3}"#, r#"{"x":2}"#),
            (r#"{"a": {"calmos": 1}}"#, r#"{"a": {"calmos": 1}}"#),
        ];
        for (before, after) in cases {
            assert_eq!(remove_at(before, &["calmos"]).as_deref(), Ok(after));
        }
    }

    /// Made-up files of every shape: what is set is what reads back, and taking it out leaves the rest.
    #[test]
    fn what_is_set_is_what_reads_back() {
        struct Rand(u64);
        impl Rand {
            fn below(&mut self, n: u64) -> u64 {
                self.0 = (self.0 * 1_103_515_245 + 12_345) % (1 << 31);
                (self.0 >> 8) % n
            }
            fn leaf(&mut self) -> Value {
                match self.below(6) {
                    0 => format!("str \"q\" \\ {}", self.below(9)).into(),
                    1 => (self.below(1_000) as i64 - 500).into(),
                    2 => true.into(),
                    3 => Value::Null,
                    4 => json!([self.below(3), "x"]),
                    _ => json!({}),
                }
            }
            fn tree(&mut self, depth: u32) -> Value {
                let count = self.below(4);
                let props = (0..count).map(|_| {
                    let key = format!("k{}", self.below(5));
                    (key, if depth > 0 && self.below(2) == 1 { self.tree(depth - 1) } else { self.leaf() })
                });
                Value::Object(props.collect())
            }
        }
        let mut rand = Rand(7);
        for round in 0..300 {
            let base = rand.tree(3);
            let text = match rand.below(3) {
                0 => base.to_string(),
                1 => Style { unit: "  ", eol: "\n" }.render(&base, ""),
                _ => Style { unit: "\t", eol: "\r\n" }.render(&base, ""),
            };
            let parent = if rand.below(2) == 0 { "mcpServers".to_owned() } else { format!("k{}", rand.below(5)) };
            let value = json!({ "url": "u", "n": round });
            let set = set(&text, &[&parent, "calmos"], value.clone());
            let mut expected = base;
            if !expected[&parent].is_object() {
                expected[&parent] = json!({});
            }
            expected[&parent]["calmos"] = value;
            assert_eq!(serde_json::from_str::<Value>(&set).ok().as_ref(), Some(&expected), "{text}");
            let removed = remove_at(&set, &[&parent, "calmos"]).expect("an edit");
            expected[&parent].as_object_mut().expect("an object").remove("calmos");
            assert_eq!(serde_json::from_str::<Value>(&removed).ok(), Some(expected), "{set}");
        }
    }
}
