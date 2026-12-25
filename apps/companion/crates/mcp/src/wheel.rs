//! `set_value`, and a number wheel set by drags on a phone that can't step it itself.

use std::time::Duration;

use calm_types::protocol::Feature;
use serde_json::json;

use crate::needs::needs_update;
use crate::screen::{Bounds, Node, find_nodes, node_label};
use crate::text::{Fields, Read, fields, quoted, round, trim};
use crate::turn::{Done, Extra, Turn, element, fail, with_screen};

/// Drags made at most, how long one row's drag takes, and how long the wheel is given to stop.
const DRAGS: usize = 12;
const ROW_MS: i64 = 250;
const SETTLE: Duration = Duration::from_millis(400);

/// `node` if it is a number wheel, else the wheel holding it.
fn picker_of<'a>(nodes: &'a [Node], node: &'a Node) -> Option<&'a Node> {
    let mut at = Some(node);
    // No deeper than there are elements, should two name each other as parents.
    for _ in 0..=nodes.len() {
        match at {
            Some(node) if !node.pick => at = nodes.iter().find(|other| Some(other.i) == node.parent),
            found => return found,
        }
    }
    None
}

fn whole(text: &str) -> Option<i64> {
    let text = trim(text);
    let digits = text.strip_prefix('-').unwrap_or(text);
    (!digits.is_empty() && digits.bytes().all(|b| b.is_ascii_digit())).then(|| text.parse().ok())?
}

/// What a wheel shows at its middle, and how many rows of it show.
#[derive(Debug, PartialEq)]
struct Reading {
    value: i64,
    rows: i64,
    /// The smallest gap between rows next to each other: what one row moves it; 0 when too few show.
    step: i64,
}

/// The wheel at `area` on the screen now.
fn reading(nodes: &[Node], area: Bounds) -> Option<Reading> {
    let inside = |b: Bounds| b[0] >= area[0] - 2.0 && b[2] <= area[2] + 2.0 && b[1] >= area[1] - 2.0 && b[3] <= area[3] + 2.0;
    let numbers = |pick: bool| {
        let own = nodes.iter().filter(move |node| node.pick == pick && inside(node.b));
        own.filter_map(|node| Some((node, whole(node.text.as_deref()?)?)))
    };
    let middle = |b: Bounds| f64::midpoint(b[1], b[3]);
    let mut rows: Vec<(&Node, i64)> = numbers(false).collect();
    let off = |node: &Node| (middle(node.b) - middle(area)).abs();
    let nearest = rows.iter().min_by(|a, b| off(a.0).total_cmp(&off(b.0))).map(|(_, value)| *value);
    let value = numbers(true).next().map(|(_, value)| value).or(nearest)?;
    rows.sort_by(|a, b| a.0.b[1].total_cmp(&b.0.b[1]));
    let step = rows.windows(2).map(|pair| (pair[1].1 - pair[0].1).abs()).filter(|gap| *gap > 0).min().unwrap_or(0);
    Some(Reading { value, rows: i64::try_from(rows.len()).unwrap_or(0), step })
}

/// Whether a drag of `rows` rows could plausibly have moved the wheel by `moved`: anything further went round its ends.
fn in_reach(moved: i64, read: &Reading, rows: i64, range: Option<[f64; 3]>) -> bool {
    match range {
        _ if read.step != 0 => moved.abs() <= read.step * (2 * rows + 1),
        Some([min, max, _]) => moved.abs() as f64 <= (max - min).abs() / 2.0,
        None => true,
    }
}

impl Turn<'_> {
    /// `set_value`: on the phone in one step; a phone without `agentDo` has its wheel dragged from here, a few rows at a
    /// time.
    pub async fn set_value(&self, args: &Fields) -> Done<String> {
        if !self.has(Feature::AgentDo) {
            return self.drag_wheel(args).await;
        }
        Ok(self.act(&self.plan_set(args)?, args.flag("settle") != Some(false), Extra::None).await?.text())
    }

    /// The wheel the arguments name.
    fn wheel(&self, args: &Fields) -> Done<Node> {
        let state = self.state();
        let named = match (element(args), args.text("text")) {
            (Some(i), _) => state.node(i),
            (None, Some(text)) => find_nodes(state.nodes(), text).first().copied(),
            (None, None) => None,
        };
        let Some(node) = named else {
            return fail("Say which wheel to set: element (its number on the latest screen) or text (its words).");
        };
        match picker_of(state.nodes(), node) {
            Some(wheel) => Ok(wheel.clone()),
            None => fail(format!("That isn't a number wheel. {}", needs_update("set_value"))),
        }
    }

    /// One row first, to learn which way and how far a row moves the wheel, then as many rows at once as it shows, reading
    /// it after each drag.
    async fn drag_wheel(&self, args: &Fields) -> Done<String> {
        let value = trim(args.text("value").unwrap_or_default());
        let Some(want) = whole(value) else { return fail(needs_update("set_value")) };
        let wheel = self.wheel(args)?;
        let area = wheel.b;
        let label = node_label(&wheel, None);
        let read = || reading(self.state().nodes(), area);
        let mut per_row = 0.0;
        // Which way the one-row drags that learn the wheel go: the other way after one that didn't move it (an end of a
        // wheel that doesn't wrap).
        let mut probe_up = true;
        for _ in 0..DRAGS {
            let Some(now) = read() else { return fail(format!("Can't read what {label} shows. {}", needs_update("set_value"))) };
            if now.value == want {
                break;
            }
            let shown = now.rows.max(3);
            let left = want - now.value;
            let (rows, up) = if per_row == 0.0 {
                (1, probe_up)
            } else {
                (round(left.abs() as f64 / f64::abs(per_row)).min(shown - 1).max(1), (left > 0) == (per_row > 0.0))
            };
            let x = round(f64::midpoint(area[0], area[2]));
            let y = round(f64::midpoint(area[1], area[3]));
            let half = round((area[3] - area[1]) / shown as f64 * rows as f64 / 2.0);
            let (y1, y2) = if up { (y + half, y - half) } else { (y - half, y + half) };
            self.act_request(fields(json!({"action": "swipe", "x1": x, "y1": y1, "x2": x, "y2": y2, "ms": ROW_MS * rows})), false).await?;
            self.sleep(SETTLE).await;
            self.read_screen(false).await?;
            if per_row != 0.0 {
                continue;
            }
            let Some(after) = read() else { continue };
            let moved = after.value - now.value;
            if moved == 0 {
                probe_up = !probe_up;
            } else if in_reach(moved, &now, rows, wheel.rng) {
                per_row = moved as f64 / rows as f64 * if up { 1.0 } else { -1.0 };
            }
        }
        let now = read().map(|now| now.value);
        if now == Some(want) {
            return Ok(with_screen(&format!("Set {label} to {} by dragging it.", quoted(value)), &*self.read_screen(false).await?));
        }
        let now = now.map_or_else(|| "a value that can't be read".into(), |now| now.to_string());
        fail(format!("{label} is at {now}, could not reach {value} by dragging. {}", needs_update("set_value")))
    }
}
