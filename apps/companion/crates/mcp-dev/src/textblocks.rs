//! CalmOS's own block in TOML (Codex) and YAML (Goose) settings files, added, replaced or taken out as text. No parser:
//! only our block's lines change, every other line stays byte for byte. Anything that can't be edited safely is refused.

use std::ops::Range;

use crate::jsonc::CantEdit;

fn eol_of(text: &str) -> &'static str {
    if text.contains("\r\n") { "\r\n" } else { "\n" }
}

fn lines_of(text: &str) -> Vec<String> {
    text.replace("\r\n", "\n").split('\n').map(str::to_owned).collect()
}

/// What follows the key `name`, bare or in quotes, at the start of `text`.
fn after_key<'a>(text: &'a str, name: &str) -> Option<&'a str> {
    let forms = [name.to_owned(), format!("\"{name}\""), format!("'{name}'")];
    forms.iter().find_map(|form| text.strip_prefix(form.as_str())).map(str::trim_start)
}

// ---- TOML

/// The dotted name of a table header line, quotes dropped: `[mcp_servers."calmos"]` is mcp_servers, calmos. `None` for
/// other lines.
fn toml_table<'t>(line: &'t str) -> Option<Vec<&'t str>> {
    let (name, after) = line.trim().strip_prefix('[').filter(|rest| !rest.starts_with('['))?.split_once(']')?;
    let after = after.trim_start();
    if !after.is_empty() && !after.starts_with('#') {
        return None;
    }
    let unquoted = |part: &'t str, quote: char| part.strip_prefix(quote).and_then(|part| part.strip_suffix(quote)).unwrap_or(part);
    Some(name.split('.').map(|part| unquoted(unquoted(part.trim(), '"'), '\'')).collect())
}

fn is_array_table(line: &str) -> bool {
    line.trim_start().starts_with("[[")
}

/// Where `[mcp_servers.<name>]` and its own sub tables are.
fn toml_ranges(lines: &[String], name: &str) -> Vec<Range<usize>> {
    // The empty piece after a final line break stays, so the file keeps ending with one.
    let limit = if lines.last().is_some_and(String::is_empty) { lines.len() - 1 } else { lines.len() };
    let mut ranges = Vec::new();
    let mut at = 0;
    while at < limit {
        let start = at;
        at += 1;
        if !toml_table(&lines[start]).is_some_and(|table| table.starts_with(&["mcp_servers", name])) {
            continue;
        }
        while at < limit && toml_table(&lines[at]).is_none() && !is_array_table(&lines[at]) {
            at += 1;
        }
        ranges.push(start..at);
    }
    ranges
}

/// Whether the server is defined in a way a line edit can't take apart: dotted keys, inline tables.
fn toml_unsafe(lines: &[String], name: &str) -> bool {
    let defines = |text: &str| after_key(text, name).is_some_and(|rest| rest.starts_with(['.', '=']));
    let mut table = Vec::new();
    lines.iter().any(|line| {
        if let Some(header) = toml_table(line) {
            table = header;
            return false;
        }
        if is_array_table(line) {
            table = vec!["[[array]]"];
            return false;
        }
        let line = line.trim_start();
        match table[..] {
            [] => line
                .strip_prefix("mcp_servers")
                .map(str::trim_start)
                .is_some_and(|rest| rest.starts_with('=') || rest.strip_prefix('.').is_some_and(|rest| defines(rest.trim_start()))),
            ["mcp_servers"] => defines(line),
            _ => false,
        }
    })
}

pub(crate) fn toml_has(text: &str, name: &str) -> bool {
    let lines = lines_of(text);
    !toml_ranges(&lines, name).is_empty() || toml_unsafe(&lines, name)
}

/// The text without `[mcp_servers.<name>]` and its sub tables.
pub(crate) fn toml_remove(text: &str, name: &str) -> Result<String, CantEdit> {
    let lines = lines_of(text);
    if toml_unsafe(&lines, name) {
        return Err(CantEdit);
    }
    let ranges = toml_ranges(&lines, name);
    if ranges.is_empty() {
        return Ok(text.to_owned());
    }
    let mut keep: Vec<&str> = Vec::new();
    let mut at = 0;
    for range in ranges {
        keep.extend(lines[at..range.start].iter().map(String::as_str));
        at = range.end;
        // Where the block was, two blank lines meet: keep one.
        let blank = |line: &str| line.trim().is_empty();
        if lines.get(at).is_some_and(|line| blank(line)) && keep.last().is_none_or(|line| blank(line)) {
            at += 1;
        }
    }
    keep.extend(lines[at..].iter().map(String::as_str));
    Ok(keep.join(eol_of(text)))
}

/// The text with `block` as the only `[mcp_servers.<name>]`, at the end of the file.
pub(crate) fn toml_upsert(text: &str, name: &str, block: &str) -> Result<String, CantEdit> {
    let eol = eol_of(text);
    let rest = toml_remove(text, name)?;
    let rest = rest.trim_end();
    let gap = if rest.is_empty() { String::new() } else { eol.repeat(2) };
    Ok(format!("{rest}{gap}{}{eol}", block.trim_end().replace('\n', eol)))
}

// ---- YAML

fn indent_of(line: &str) -> usize {
    line.len() - line.trim_start_matches(' ').len()
}

/// A blank line or a comment.
fn is_quiet(line: &str) -> bool {
    let line = line.trim();
    line.is_empty() || line.starts_with('#')
}

struct YamlMap {
    line: usize,
    /// After its last line.
    end: usize,
    /// Its children's indent, when it has any.
    child_indent: Option<usize>,
}

/// The top level map called `name`. One written as empty (`{}`) loses that, so children can go under it.
fn yaml_map(lines: &mut [String], name: &str) -> Result<Option<YamlMap>, CantEdit> {
    let value = |line: &String| Some(line.strip_prefix(name)?.trim_start().strip_prefix(':')?.to_owned());
    let Some((line, value)) = lines.iter().enumerate().find_map(|(at, line)| Some((at, value(line)?))) else { return Ok(None) };
    let comment = value.match_indices('#').map(|(at, _)| at).find(|at| value[..*at].ends_with(char::is_whitespace));
    match value[..comment.unwrap_or(value.len())].trim() {
        "" => {}
        "{}" | "~" | "null" => lines[line] = format!("{name}:"),
        _ => return Err(CantEdit),
    }
    let mut end = line + 1;
    let mut child_indent = None;
    while let Some(child) = lines.get(end).filter(|line| is_quiet(line) || indent_of(line) > 0) {
        if !is_quiet(child) {
            let indent = indent_of(child);
            let own = *child_indent.get_or_insert(indent);
            // Tabs aren't YAML indentation, and a list isn't a map.
            if child[indent..].starts_with(char::is_whitespace) || (indent == own && child[indent..].starts_with("- ")) {
                return Err(CantEdit);
            }
        }
        end += 1;
    }
    let map = YamlMap { line, end: before_quiet(lines, line + 1, end), child_indent };
    Ok(Some(map))
}

/// `end` without the blank lines and comments before it: they belong to whatever follows.
fn before_quiet(lines: &[String], start: usize, end: usize) -> usize {
    lines[start..end].iter().rposition(|line| !is_quiet(line)).map_or(start, |at| start + at + 1)
}

impl YamlMap {
    fn child(&self, lines: &[String], name: &str) -> Option<Range<usize>> {
        let indent = self.child_indent?;
        let is_child =
            |line: &String| indent_of(line) == indent && after_key(&line[indent..], name).is_some_and(|rest| rest.starts_with(':'));
        let start = self.line + 1 + lines[self.line + 1..self.end].iter().position(is_child)?;
        let inside = |line: &&String| is_quiet(line) || indent_of(line) > indent;
        let end = start + 1 + lines[start + 1..self.end].iter().take_while(inside).count();
        Some(start..before_quiet(lines, start + 1, end))
    }
}

pub(crate) fn yaml_has(text: &str, parent: &str, child: &str) -> Result<bool, CantEdit> {
    let mut lines = lines_of(text);
    Ok(yaml_map(&mut lines, parent)?.is_some_and(|map| map.child(&lines, child).is_some()))
}

/// The text without `child` under the top level `parent` map.
pub(crate) fn yaml_remove(text: &str, parent: &str, child: &str) -> Result<String, CantEdit> {
    let mut lines = lines_of(text);
    let Some(range) = yaml_map(&mut lines, parent)?.and_then(|map| map.child(&lines, child)) else { return Ok(text.to_owned()) };
    lines.drain(range);
    Ok(lines.join(eol_of(text)))
}

/// The text with `child` under `parent` replaced by, or set to, the lines `block` makes at the children's indent.
pub(crate) fn yaml_upsert(text: &str, parent: &str, child: &str, block: impl Fn(usize) -> Vec<String>) -> Result<String, CantEdit> {
    let mut lines = lines_of(text);
    match yaml_map(&mut lines, parent)? {
        None => {
            lines.truncate(lines.iter().rposition(|line| !line.trim().is_empty()).map_or(0, |at| at + 1));
            lines.push(format!("{parent}:"));
            lines.extend(block(2));
            lines.push(String::new());
        }
        Some(map) => {
            let place = map.child(&lines, child).unwrap_or(map.line + 1..map.line + 1);
            lines.splice(place, block(map.child_indent.unwrap_or(2)));
        }
    }
    Ok(lines.join(eol_of(text)))
}

#[cfg(test)]
mod tests {
    use calm_logic_host::agentsetup::codex_block;

    use super::*;

    fn block() -> String {
        codex_block("http://127.0.0.1:47813/mcp", "calmos_key")
    }

    #[test]
    fn a_toml_block_goes_last_and_replaces_its_own_table_with_sub_tables() {
        let block = block();
        let others = "model = \"o3\"\n\n[mcp_servers.other]\nurl = \"https://o\"\n\n";
        let last = "[profiles.fast]\nmodel = \"x\"\n";
        let ours = "[mcp_servers.calmos]\nurl = \"old\"\n\n[mcp_servers.calmos.env]\nA = \"b\"\n\n";
        let out = toml_upsert(&format!("{others}{ours}{last}"), "calmos", &block).expect("an edit");
        assert_eq!(out, format!("{others}{last}\n{block}"));
        assert_eq!(toml_upsert(&out, "calmos", &block).as_ref(), Ok(&out));
        assert!(toml_has(&out, "calmos"));
        assert_eq!(toml_remove(&out, "calmos"), Ok(format!("{others}{last}")));

        assert_eq!(toml_upsert("", "calmos", &block).as_ref(), Ok(&block));
        assert_eq!(toml_upsert("a = 1\r\n", "calmos", &block), Ok(format!("a = 1\r\n\r\n{}", block.replace('\n', "\r\n"))));
        assert_eq!(toml_remove("a = 1\n[ mcp_servers . \"calmos\" ] # ours\nurl = \"x\"\n", "calmos").as_deref(), Ok("a = 1\n"));
        assert!(!toml_has("[mcp_servers.calmosx]\n", "calmos"));
    }

    #[test]
    fn toml_a_line_edit_cannot_take_apart_is_refused() {
        for text in ["mcp_servers.calmos.url = \"x\"\n", "[mcp_servers]\n'calmos' = { url = \"x\" }\n", "mcp_servers = { }\n"] {
            assert_eq!(toml_upsert(text, "calmos", &block()), Err(CantEdit), "{text}");
            assert!(toml_has(text, "calmos"));
        }
        // Another server written inline is fine.
        let other = toml_upsert("[mcp_servers]\nother = { url = \"x\" }\n", "calmos", &block()).expect("an edit");
        assert!(other.contains("[mcp_servers.calmos]"));
    }

    #[test]
    fn a_yaml_block_goes_in_at_the_files_own_indent() {
        let make = |indent: usize| vec![format!("{:indent$}calmos:", ""), format!("{:1$}uri: u", "", indent * 2)];
        let upsert = |text: &str| yaml_upsert(text, "extensions", "calmos", make);
        let text = "GOOSE_MODEL: x\nextensions:\n    developer:\n        enabled: true\n        type: builtin\n# after\nOTHER: 1\n";
        let out = upsert(text).expect("an edit");
        assert_eq!(out, text.replace("extensions:\n", "extensions:\n    calmos:\n        uri: u\n"));
        assert_eq!(yaml_has(&out, "extensions", "calmos"), Ok(true));
        assert_eq!(upsert(&out).as_ref(), Ok(&out));
        assert_eq!(yaml_remove(&out, "extensions", "calmos").as_deref(), Ok(text));

        assert_eq!(upsert("A: 1\n").as_deref(), Ok("A: 1\nextensions:\n  calmos:\n    uri: u\n"));
        assert_eq!(upsert("extensions: {} # none\nA: 1\n").as_deref(), Ok("extensions:\n  calmos:\n    uri: u\nA: 1\n"));
        for refused in ["extensions: {a: 1}\n", "extensions:\n  - a\n", "extensions:\n  \ta: 1\n"] {
            assert_eq!(upsert(refused), Err(CantEdit), "{refused}");
        }
        assert_eq!(yaml_remove("A: 1\n", "extensions", "calmos").as_deref(), Ok("A: 1\n"));
    }
}
