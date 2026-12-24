//! Drawing on the phone's screen for the person, and the pointer's own test.

use serde_json::{Value, json};

use crate::text::{Fields, Read, fields, round, trim, units};
use crate::turn::{Aim, Done, Turn, element, fail, on_screenshot};
use crate::words::{duration, patterns, plural};

/// The act a phone lists when its pointer takes `agent.draw` (AgentMarks.kt).
const DRAW: &str = "draw";
/// How many seconds a drawing stays when draw_on_screen doesn't say (AgentPointerRules.CLEAR_AFTER_MS).
const CLEAR_AFTER_S: i64 = 15;
/// Most characters on a badge (AgentMarks.MAX_BADGE).
const MAX_BADGE: usize = 3;
const COLORS: [&str; 9] = ["red", "orange", "yellow", "green", "blue", "purple", "pink", "white", "black"];

/// The motions `test_pointer` plays (AgentPointerTestRules.kt).
pub(crate) const MOTIONS: [&str; 21] = [
    "travel",
    "tap",
    "long_press",
    "swipe",
    "scroll",
    "zigzag",
    "slider",
    "type",
    "pinch",
    "wait",
    "read",
    "miss",
    "done",
    "shortcut",
    "carry",
    "nav",
    "screenshot",
    "your_turn",
    "yield",
    "park",
    "colors",
];

/// What places a kind of mark: all of `fields`, or an element where `element` says so.
struct Place {
    kind: &'static str,
    fields: &'static [&'static str],
    element: bool,
    /// It may have neither, and goes in the middle.
    optional: bool,
    /// It needs a phone that lists `draw2`.
    newer: bool,
}

const fn place(kind: &'static str, fields: &'static [&'static str]) -> Place {
    Place { kind, fields, element: true, optional: false, newer: false }
}

const BOX: &[&str] = &["x", "y", "w", "h"];
const LINE: &[&str] = &["x1", "y1", "x2", "y2"];
const POINT: &[&str] = &["x", "y"];

const PLACES: [Place; 13] = [
    place("circle", &["x", "y", "r"]),
    place("box", BOX),
    place("highlight", BOX),
    Place { newer: true, ..place("underline", BOX) },
    Place { newer: true, ..place("strike", BOX) },
    Place { newer: true, ..place("spotlight", BOX) },
    place("arrow", LINE),
    Place { element: false, ..place("line", LINE) },
    Place { element: false, ..place("path", &["points"]) },
    Place { newer: true, ..place("badge", POINT) },
    Place { newer: true, optional: true, ..place("tick", POINT) },
    Place { newer: true, optional: true, ..place("cross", POINT) },
    Place { optional: true, ..place("text", POINT) },
];

patterns! {
    HEX_COLOR = "^#[0-9a-f]{6}$";
}

impl Turn<'_> {
    /// `draw_on_screen`: every mark checked and put in screen pixels, then the phone's pointer draws them.
    pub async fn draw(&self, args: &Fields) -> Done<String> {
        self.need_act(DRAW, "draw_on_screen")?;
        let on_screenshot = on_screenshot(args);
        let marks: Vec<Fields> =
            args.items("marks").into_iter().enumerate().map(|(k, mark)| self.mark(mark, k + 1, on_screenshot)).collect::<Done<_>>()?;
        // Clears by itself unless clear_after: 0 asks to keep it; a phone from before that keeps every drawing.
        let timed = self.acts("drawClears");
        let after = args.num("clear_after").map_or(CLEAR_AFTER_S, round);
        let mut params = json!({"marks": marks});
        if args.is("clear") {
            params["clear"] = true.into();
        }
        if timed {
            params["clear_ms"] = (after * 1000).into();
        }
        let reply = self.agent("agent.draw", fields(params)).await?;
        let drawn = reply.num("drawn").map_or(marks.len(), |drawn| round(drawn).unsigned_abs() as usize);
        let until = match (timed && after > 0, drawn == 1) {
            (true, true) => format!("It clears by itself in {}, or sooner on", duration(after)),
            (true, false) => format!("They clear by themselves in {}, or sooner on", duration(after)),
            (false, true) => "It stays until".into(),
            (false, false) => "They stay until".into(),
        };
        Ok(format!("Drew {drawn} mark{}. {until} clear_drawing or your next action on the phone.", plural(drawn)))
    }

    /// Mark `k` as `agent.draw` takes it: its element sent as a tap sends one, or its own fields in screen pixels
    /// (positions as [`Turn::point`] reads them, lengths scaled alike), with only the fields given.
    fn mark(&self, mark: &Fields, k: usize, on_screenshot: bool) -> Done<Fields> {
        let kind = mark.text("kind").unwrap_or_default();
        let about = format!("Mark {k} ({kind})");
        let Some(place) = PLACES.iter().find(|place| place.kind == kind) else { return fail(format!("{about} is not a kind of mark.")) };
        let names = place.fields.join(", ");
        let given: Vec<&str> = place.fields.iter().copied().filter(|field| mark.contains_key(*field)).collect();
        let element = element(mark);
        if place.newer && !self.acts("draw2") {
            let first: Vec<&str> = PLACES.iter().filter(|place| !place.newer).map(|place| place.kind).collect();
            return fail(format!(
                "{about} needs a newer CalmOS on the phone: ask the person to update it. Until then, use {}.",
                first.join(", ")
            ));
        }
        if kind == "text" && mark.text("text").is_none() {
            return fail(format!("{about} needs text."));
        }
        if kind == "badge" && !mark.text("text").is_some_and(|text| units(trim(text)) <= MAX_BADGE) {
            return fail(format!("{about} needs text of up to {MAX_BADGE} characters, such as its step's number."));
        }
        if element.is_some() && !place.element {
            return fail(format!("{about} needs {names}, not an element."));
        }
        if element.is_some() && !given.is_empty() {
            return fail(format!("{about}: give {names} or an element, not both."));
        }
        if element.is_none() && given.len() < place.fields.len() && !(given.is_empty() && place.optional) {
            return fail(format!("{about} needs {names}{}.", if place.element { " or an element" } else { "" }));
        }
        let color = trim(mark.text("color").unwrap_or_default()).to_lowercase();
        if !color.is_empty() && !COLORS.contains(&&*color) && !HEX_COLOR.is_match(&color) {
            return fail(format!("{about}: color should be {} or #RRGGBB.", COLORS.join(", ")));
        }
        let mut out = fields(json!({"kind": kind}));
        if let Some(i) = element {
            out.extend(self.target(Aim::at(i))?.into_iter().flat_map(|target| target.params));
        }
        for (x_name, y_name) in [("x", "y"), ("x1", "y1"), ("x2", "y2")] {
            if given.contains(&x_name) {
                let (x, y) = self.point(mark.count(x_name), mark.count(y_name), on_screenshot)?;
                out.extend([(x_name.to_owned(), x.into()), (y_name.to_owned(), y.into())]);
            }
        }
        // Lengths come after the positions, whose point() says when coords "screenshot" has no screenshot to scale by.
        let scale = if on_screenshot { self.state().shot.unwrap_or(1.0) } else { 1.0 };
        for name in ["w", "h", "r"] {
            if given.contains(&name) {
                out.insert(name.to_owned(), round(mark.count(name) * scale).into());
            }
        }
        if given.contains(&"points") {
            let points = mark.get("points").and_then(Value::as_array).into_iter().flatten();
            let at = |point: &Value, k: usize| point.get(k).and_then(Value::as_f64).unwrap_or(0.0);
            let points = points.map(|point| self.point(at(point, 0), at(point, 1), on_screenshot)).collect::<Done<Vec<_>>>()?;
            out.insert("points".into(), json!(points));
        }
        for name in ["text", "size", "width", "id"] {
            out.extend(mark.get(name).map(|value| (name.to_owned(), value.clone())));
        }
        if !color.is_empty() {
            out.insert("color".into(), color.into());
        }
        Ok(out)
    }

    pub async fn clear_drawing(&self) -> Done<String> {
        self.need_act(DRAW, "clear_drawing")?;
        self.agent("agent.draw", fields(json!({"clear": true}))).await?;
        Ok("Cleared.".into())
    }

    /// `test_pointer`: the phone's pointer plays the motions named, as animation alone, and says how each went. With Show
    /// pointer off nothing plays; the switch is the person's to turn on.
    pub async fn test_pointer(&self, args: &Fields) -> Done<String> {
        self.need_act("pointer_test", "test_pointer")?;
        let motions = words(args, "motions");
        if motions.is_empty() {
            return fail(format!("Name some motions, or \"all\": {}.", MOTIONS.join(", ")));
        }
        let reply = self.agent("agent.pointer_test", fields(json!({"motions": motions}))).await?;
        let mut out = Vec::new();
        if reply.flag("on") == Some(false) {
            out.push("Show pointer is off on the phone, so nothing played. It's in CalmOS Settings > Labs: ask the person to turn it on, then test again.".into());
        } else {
            let (played, skipped): (Vec<_>, Vec<_>) = reply.items("results").into_iter().partition(|result| result.is("played"));
            let played: Vec<String> = played.into_iter().map(|result| result.said("motion")).collect();
            if !played.is_empty() {
                out.push(format!("Played on the phone: {}.", played.join(", ")));
            }
            for result in skipped {
                let why = result.said("why");
                out.push(format!("Didn't play {}: {}.", result.said("motion"), if why.is_empty() { "no reason given" } else { &why }));
            }
            if reply.is("calm") {
                out.push("Remove animations is on (Settings > Accessibility), so the pointer jumps and its effects hold still.".into());
            }
            if !played.is_empty() {
                out.push("Nothing on the phone was touched. Ask the person whether each looked right.".into());
            }
        }
        let unknown = words(&reply, "unknown");
        if !unknown.is_empty() {
            out.push(format!("Not pointer motions: {}. They are: {}.", unknown.join(", "), MOTIONS.join(", ")));
        }
        if out.is_empty() {
            out.push("Nothing played.".into());
        }
        Ok(out.join("\n"))
    }
}

/// The texts of a list, trimmed, without empty ones.
fn words<'a>(from: &'a Fields, key: &str) -> Vec<&'a str> {
    let list = from.get(key).and_then(Value::as_array).into_iter().flatten();
    list.filter_map(Value::as_str).map(trim).filter(|word| !word.is_empty()).collect()
}
