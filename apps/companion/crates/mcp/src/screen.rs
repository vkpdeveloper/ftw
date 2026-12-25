//! The phone's `agent.screen` answer as text an agent reads well.

use std::collections::{BTreeSet, HashMap, HashSet};

use calm_logic::textmatch::{fold, utf16_prefix};
use serde_json::Value;

use crate::text::{Fields, Read, clipped, number_text, quoted, squash, units};

/// The phone keeps at most this many elements.
const MAX_NODES: usize = 600;
/// Deeper nesting than this is drawn at this depth, so long lines stay readable.
const MAX_INDENT: usize = 8;
/// Most characters [`screen_text`] gives after its header.
const TEXT_MAX: usize = 3000;
/// A change list is sent in place of the whole screen while it stays under this share of the elements.
const DIFF_SHARE: f64 = 0.4;

/// left, top, right, bottom in screen pixels.
pub(crate) type Bounds = [f64; 4];
/// Each listed element's line, by its number, in reading order.
pub(crate) type Lines = Vec<(i64, String)>;

/// One element (the protocol's Node).
#[derive(Clone, Debug, Default, PartialEq)]
pub(crate) struct Node {
    pub i: i64,
    pub cls: String,
    pub text: Option<String>,
    pub desc: Option<String>,
    pub hint: Option<String>,
    pub id: Option<String>,
    pub b: Bounds,
    pub click: bool,
    pub long: bool,
    pub edit: bool,
    pub scroll: bool,
    pub check: bool,
    pub checked: Option<bool>,
    pub sel: bool,
    pub focus: bool,
    pub dis: bool,
    pub pw: bool,
    /// A range's min, max and current, for sliders, wheels and progress.
    pub rng: Option<[f64; 3]>,
    /// A number wheel or picker: `set_value` sets it in one call.
    pub pick: bool,
    pub parent: Option<i64>,
}

impl Node {
    /// Its text, else its description.
    pub fn words(&self) -> Option<&str> {
        self.text.as_deref().or(self.desc.as_deref())
    }

    /// Its text and its description.
    pub fn texts(&self) -> impl Iterator<Item = &str> {
        [&self.text, &self.desc].into_iter().flatten().map(String::as_str)
    }

    fn is_state(&self) -> bool {
        self.check || self.checked.is_some()
    }

    /// Sliders and seek bars: a swipe moves them, so their box is shown like a list's.
    fn is_slider(&self) -> bool {
        ["SeekBar", "Slider", "RatingBar"].iter().any(|kind| self.cls.contains(kind))
    }
}

#[derive(Clone, Debug, Default, PartialEq)]
pub(crate) struct Screen {
    pub pkg: String,
    pub app: String,
    pub activity: Option<String>,
    pub w: f64,
    pub h: f64,
    pub keyboard: bool,
    pub nodes: Vec<Node>,
    pub snap: i64,
}

impl Screen {
    pub fn node(&self, i: i64) -> Option<&Node> {
        self.nodes.iter().find(|node| node.i == i)
    }

    /// The app's name, or its package when it has none.
    pub fn name(&self) -> &str {
        if self.app.is_empty() { &self.pkg } else { &self.app }
    }

    /// The app's name and package, or whichever it has.
    fn app_line(&self) -> String {
        match (self.app.as_str(), self.pkg.as_str()) {
            ("", "") => "App: unknown".into(),
            (one, "") | ("", one) => format!("App: {one}"),
            (app, pkg) => format!("App: {app} ({pkg})"),
        }
    }
}

fn clean(value: &Fields, key: &str, max: usize) -> Option<String> {
    let text = squash(value.text(key)?);
    (!text.is_empty()).then(|| utf16_prefix(&text, max).to_owned())
}

fn numbers<const N: usize>(value: Option<&Value>) -> Option<[f64; N]> {
    let list: Vec<f64> = value?.as_array()?.iter().map(Value::as_f64).collect::<Option<_>>()?;
    list.try_into().ok()
}

#[expect(clippy::cast_possible_truncation, reason = "element and screen numbers")]
fn index(value: &Fields, key: &str) -> Option<i64> {
    value.num(key).map(|n| n as i64)
}

fn parse_node(n: &Fields) -> Option<Node> {
    let pw = n.is("pw");
    Some(Node {
        i: index(n, "i")?,
        cls: clean(n, "cls", 60).unwrap_or_else(|| "View".into()),
        text: clean(n, "text", 300).filter(|_| !pw),
        desc: clean(n, "desc", 300).filter(|_| !pw),
        hint: clean(n, "hint", 300),
        id: clean(n, "id", 120),
        b: numbers(n.get("b"))?,
        click: n.is("click"),
        long: n.is("long"),
        edit: n.is("edit"),
        scroll: n.is("scroll"),
        check: n.is("check"),
        checked: n.flag("checked"),
        sel: n.is("sel"),
        focus: n.is("focus"),
        dis: n.is("dis"),
        pw,
        rng: numbers(n.get("rng")),
        pick: n.is("pick"),
        parent: index(n, "parent"),
    })
}

/// An `agent.screen` answer (or an act's `screen`), checked field by field; `None` when it isn't one.
pub(crate) fn parse_screen(raw: Option<&Value>) -> Option<Screen> {
    let data = raw?.as_object()?;
    let nodes = data.get("nodes")?.as_array()?;
    Some(Screen {
        pkg: clean(data, "pkg", 200).unwrap_or_default(),
        app: clean(data, "app", 120).unwrap_or_default(),
        activity: clean(data, "activity", 200),
        w: data.count("w"),
        h: data.count("h"),
        keyboard: data.is("keyboard"),
        nodes: nodes.iter().filter_map(Value::as_object).filter_map(parse_node).collect(),
        snap: index(data, "snap").unwrap_or(0),
    })
}

/// What an element says, for a short mention such as `[12] Button "Send"`. `fallback` stands in when it says nothing
/// itself (a row's first words).
pub(crate) fn node_label(node: &Node, fallback: Option<&str>) -> String {
    let words = node.words().or(node.hint.as_deref()).or(fallback);
    let said = match (words, &node.id) {
        (Some(words), _) if words.starts_with("id=") => format!(" {words}"),
        (Some(words), _) => format!(" {}", quoted(&clipped(words, 60))),
        (None, Some(id)) => format!(" id={id}"),
        (None, None) => String::new(),
    };
    format!("[{}] {}{said}", node.i, node.cls)
}

fn flags(node: &Node) -> impl Iterator<Item = &'static str> {
    [
        (node.click, "click"),
        (node.long, "long"),
        (node.edit, "edit"),
        (node.scroll, "scroll"),
        (node.is_state(), if node.checked == Some(true) { "on" } else { "off" }),
        (node.sel, "selected"),
        (node.focus, "focused"),
        (node.dis, "disabled"),
        (node.pw, "password"),
        (node.pick, "picker"),
    ]
    .into_iter()
    .filter_map(|(on, name)| on.then_some(name))
}

/// A range's number in the fewest digits that still read back as the phone's value: 14, 0.5, 12.3456, 0.001231. The phone
/// sends 32-bit floats, so at most 9 digits, and two different values never print the same.
#[expect(clippy::cast_possible_truncation, reason = "the phone's numbers are f32")]
fn amount(value: f64) -> String {
    if value.fract() == 0.0 {
        return number_text(value);
    }
    let exact = value as f32;
    let shortest = (0..9).filter_map(|digits| format!("{value:.digits$e}").parse::<f64>().ok()).find(|short| *short as f32 == exact);
    number_text(shortest.unwrap_or(value))
}

/// Whether the line can leave the class out: plain text, or a row whose words follow.
fn plain_class(node: &Node, merged: bool) -> bool {
    node.cls == "TextView" || (merged && ["Layout", "View", "ViewGroup"].iter().any(|end| node.cls.ends_with(end)))
}

/// One element as a line: `[12] ImageButton desc="Send" click`, or a tappable row with its words: `[7] "Mom" · "See you
/// at 3" click`. An id shows only on an element that says nothing else; a list or slider shows its box, for swipes.
pub(crate) fn node_line(node: &Node, hide_id: bool, words: &[String]) -> String {
    let mut parts = vec![format!("[{}]", node.i)];
    if !plain_class(node, !words.is_empty()) {
        parts.push(node.cls.clone());
    }
    parts.extend(node.text.as_deref().map(quoted));
    for (name, said) in [("desc", &node.desc), ("hint", &node.hint)] {
        parts.extend(said.as_deref().filter(|said| node.text.as_deref() != Some(said)).map(|said| format!("{name}={}", quoted(said))));
    }
    if let Some(id) = &node.id
        && !hide_id
        && node.words().is_none()
        && node.hint.is_none()
        && words.is_empty()
    {
        parts.push(format!("id={id}"));
    }
    if !words.is_empty() {
        parts.push(words.iter().map(|word| quoted(word)).collect::<Vec<_>>().join(" · "));
    }
    if let Some([min, max, now]) = node.rng {
        parts.push(format!("value={} ({}..{})", amount(now), amount(min), amount(max)));
    }
    if node.scroll || node.is_slider() {
        parts.push(format!("box={}", node.b.map(number_text).join(",")));
    }
    parts.extend(flags(node).map(str::to_owned));
    parts.join(" ")
}

fn header(screen: &Screen) -> String {
    let mut parts = vec![screen.app_line()];
    if screen.w > 0.0 && screen.h > 0.0 {
        let landscape = if screen.w > screen.h { " landscape" } else { "" };
        parts.push(format!("{}×{}{landscape}", number_text(screen.w), number_text(screen.h)));
    }
    if screen.keyboard {
        parts.push("keyboard open".into());
    }
    parts.push(format!("{} element{}", screen.nodes.len(), if screen.nodes.len() == 1 { "" } else { "s" }));
    parts.join(" · ")
}

/// Whether the list says too little to work from, as on games, maps, pictures and canvases.
fn is_thin(screen: &Screen) -> bool {
    screen.nodes.iter().filter(|node| node.words().is_some()).count() < 3
}

/// Ids worn by more than one element (every row of a list, say): they pick out nothing, so lines leave them out.
fn shared_ids(nodes: &[Node]) -> HashSet<&str> {
    let mut seen = HashSet::new();
    nodes.iter().filter_map(|node| node.id.as_deref()).filter(|id| !seen.insert(*id)).collect()
}

/// Whether a child's words belong on its tappable parent's line: plain text with nothing of its own to do and nothing
/// inside. One whose focus or disabled state the parent's line doesn't show keeps a line, so the state and its changes show.
fn merges(child: &Node, parent: &Node, has_children: bool) -> bool {
    let does =
        child.click || child.long || child.edit || child.scroll || child.is_state() || child.sel || child.pick || child.rng.is_some();
    let own_state = (child.focus && !parent.focus) || (child.dis && !parent.dis);
    !does && !own_state && !has_children && !child.is_slider() && child.words().is_some()
}

/// A merged child's words: its text, and its description too when that says more.
fn child_words(child: &Node) -> Vec<String> {
    match (&child.text, &child.desc) {
        (Some(text), Some(desc)) if text.contains(desc.as_str()) => vec![text.clone()],
        (Some(text), Some(desc)) if desc.contains(text.as_str()) => vec![desc.clone()],
        (text, desc) => text.iter().chain(desc).cloned().collect(),
    }
}

/// Each listed element's line, without indentation. A tappable container takes its plain text children's words, and they
/// get no line of their own (their numbers still work). Elements with nothing to say or do are left out, unless `all`.
pub(crate) fn screen_lines(screen: &Screen, all: bool) -> Lines {
    let shared = shared_ids(&screen.nodes);
    let mut kids: HashMap<i64, Vec<&Node>> = HashMap::new();
    for node in &screen.nodes {
        if let Some(parent) = node.parent.filter(|parent| *parent != node.i) {
            kids.entry(parent).or_default().push(node);
        }
    }
    let mut merged = HashSet::new();
    let mut lines = Lines::new();
    for node in &screen.nodes {
        if merged.contains(&node.i) {
            continue;
        }
        let mut words = Vec::new();
        if node.click {
            for child in kids.get(&node.i).into_iter().flatten().filter(|child| merges(child, node, kids.contains_key(&child.i))) {
                words.extend(child_words(child));
                merged.insert(child.i);
            }
        }
        let says = node.words().is_some() || node.hint.is_some() || !words.is_empty();
        let does = node.click || node.long || node.edit || node.scroll || node.is_state() || node.rng.is_some() || node.pick;
        if says || does || all {
            let hide_id = node.id.as_deref().is_some_and(|id| shared.contains(id));
            lines.push((node.i, node_line(node, hide_id, &words)));
        }
    }
    lines
}

/// The first words a row shows when it has none itself: its plain text children's.
pub(crate) fn row_words<'a>(nodes: impl IntoIterator<Item = &'a Node>, i: i64) -> Option<&'a str> {
    nodes.into_iter().filter(|node| node.parent == Some(i) && node.i != i && !node.click).find_map(Node::words)
}

/// How many listed elements `node` sits inside.
fn level(node: &Node, by_number: &HashMap<i64, &Node>, shown: &HashSet<i64>) -> usize {
    let mut depth = 0;
    let mut seen = HashSet::from([node.i]);
    let mut at = node.parent.and_then(|parent| by_number.get(&parent));
    while let Some(parent) = at.filter(|parent| seen.insert(parent.i)) {
        depth += usize::from(shown.contains(&parent.i));
        at = parent.parent.and_then(|up| by_number.get(&up));
    }
    depth
}

/// The whole screen as text: a header, then one indented line per element worth a line.
pub(crate) fn render_screen(screen: &Screen, all: bool) -> String {
    let mut lines = vec![header(screen)];
    lines.extend(screen.activity.as_deref().map(|activity| format!("Window: {}", quoted(activity))));
    let text = screen_lines(screen, all);
    let shown: HashSet<i64> = text.iter().map(|(i, _)| *i).collect();
    let by_number: HashMap<i64, &Node> = screen.nodes.iter().map(|node| (node.i, node)).collect();
    for (i, line) in text {
        let depth = by_number.get(&i).map_or(0, |node| level(node, &by_number, &shown));
        lines.push(format!("{}{line}", " ".repeat(depth.min(MAX_INDENT))));
    }
    if screen.nodes.is_empty() {
        lines.push("(nothing readable on screen)".into());
    }
    if screen.nodes.len() >= MAX_NODES {
        lines.push(format!("(only the first {MAX_NODES} elements are listed)"));
    }
    if is_thin(screen) {
        lines.push(
            "Little is readable here. If this is a game, map, picture, video or canvas, call screenshot and tap by coordinates.".into(),
        );
    }
    lines.join("\n")
}

/// What the screen says, in reading order: one line per element that shows text (or, failing that, a description),
/// repeats next to each other dropped, up to `max` characters. Passwords are never in it.
pub(crate) fn words_after_header(screen: &Screen, max: usize) -> Vec<&str> {
    let mut lines: Vec<&str> = Vec::new();
    let mut size = 0;
    for words in screen.nodes.iter().filter(|node| !node.pw).filter_map(Node::words) {
        if lines.last() == Some(&words) {
            continue;
        }
        if size + units(words) > max {
            if lines.is_empty() {
                lines.push("(no words on screen)");
            }
            lines.push("(more below; read_screen shows it all)");
            return lines;
        }
        lines.push(words);
        size += units(words) + 1;
    }
    if lines.is_empty() {
        lines.push("(no words on screen)");
    }
    lines
}

/// The screen as its words only. Far smaller than [`render_screen`], for checking what a screen says.
pub(crate) fn screen_text(screen: &Screen) -> String {
    let keyboard = if screen.keyboard { " · keyboard open" } else { "" };
    format!("{}{keyboard} · words only\n{}", screen.app_line(), words_after_header(screen, TEXT_MAX).join("\n"))
}

/// Elements whose text, description, hint or id holds `query`, case and accents ignored: exact matches first, then ones
/// that take a tap, then in reading order.
pub(crate) fn find_nodes<'a>(nodes: impl IntoIterator<Item = &'a Node>, query: &str) -> Vec<&'a Node> {
    let want = fold(crate::text::trim(query));
    if want.is_empty() {
        return Vec::new();
    }
    let mut found: Vec<(u8, &Node)> = nodes
        .into_iter()
        .filter_map(|node| {
            let fields: Vec<String> =
                [&node.text, &node.desc, &node.hint, &node.id].into_iter().flatten().map(|field| fold(field)).collect();
            let exact = fields.contains(&want);
            let takes_tap = node.click || node.long || node.edit;
            fields.iter().any(|field| field.contains(&want)).then_some((u8::from(!exact) * 2 + u8::from(!takes_tap), node))
        })
        .collect();
    found.sort_by_key(|(rank, _)| *rank);
    found.into_iter().map(|(_, node)| node).collect()
}

pub(crate) fn screen_has(screen: &Screen, query: &str) -> bool {
    !find_nodes(&screen.nodes, query).is_empty()
}

/// The lines of the screen an agent last got, whole or as changes.
#[derive(Clone, Debug, PartialEq)]
pub(crate) struct Seen {
    pub pkg: String,
    pub lines: Lines,
}

/// The screen after an action, told as what changed since `before` when it is the same app and only a few elements
/// changed; `None` when the whole screen should be sent. Elements that keep their number and line are left out, so the
/// agent's earlier view stays right for them.
pub(crate) fn render_changes(before: Option<&Seen>, screen: &Screen) -> Option<String> {
    let before = before.filter(|before| before.pkg == screen.pkg && !screen.nodes.is_empty())?;
    let now = screen_lines(screen, false);
    let old: HashMap<i64, &str> = before.lines.iter().map(|(i, line)| (*i, line.as_str())).collect();
    let kept: BTreeSet<i64> = now.iter().map(|(i, _)| *i).collect();
    let changed: Vec<String> =
        now.iter().filter(|(i, line)| old.get(i) != Some(&line.as_str())).map(|(_, line)| format!("~ {line}")).collect();
    let gone: Vec<String> = before.lines.iter().filter(|(i, _)| !kept.contains(i)).map(|(i, _)| format!("[{i}]")).collect();
    let count = changed.len() + gone.len();
    #[expect(clippy::cast_possible_truncation, clippy::cast_precision_loss, clippy::cast_sign_loss, reason = "a few hundred elements")]
    let most = ((screen.nodes.len() as f64 * DIFF_SHARE) as usize).max(3);
    if count > most {
        return None;
    }
    let mut lines = vec![header(screen)];
    if count == 0 {
        lines.push("Nothing on screen changed.".into());
        return Some(lines.join("\n"));
    }
    lines.push(format!("Changes only ({count} of {}); every other element keeps its number and line:", screen.nodes.len()));
    lines.extend(changed);
    if !gone.is_empty() {
        lines.push(format!("- gone: {}", gone.join(" ")));
    }
    Some(lines.join("\n"))
}
