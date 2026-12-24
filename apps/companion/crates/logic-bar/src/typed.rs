//! Rows made from the typed text itself: a sum, "deep 50 the report", "alarm 7am", "call sam".
//! Asked on every keystroke, so nothing here waits on anything.

use std::sync::LazyLock;

use calm_types::Millis;
use calm_types::bar::{BarAction, BarData};
use calm_types::protocol::{ClockSet, Feature, SystemCommand};
use regex::{Captures, Regex};

use crate::calc::calculate;
use crate::clock::parse_clock;
use crate::here::Here;
use crate::people;
use crate::row::{Enter, Glyph, PaletteRow, RowKind};
use crate::rows::{act, copy, lists};
use crate::task_line::{parse_task_line, today};
use crate::textmatch::{clip, fold};
use crate::words::{join, some_text};

/// A calculated row comes first; a typed command just under it.
const CALC_SCORE: f64 = 50.0;
pub(crate) const PARSED_SCORE: f64 = 5.0;

macro_rules! patterns {
    ($($name:ident = $pattern:literal;)*) => {
        $(static $name: LazyLock<Regex> = LazyLock::new(|| Regex::new($pattern).expect("a pattern written here"));)*
    };
}

patterns! {
    DEEP = r"(?i)^(?:deep|focus)(?:\s+mode)?\s+(25|50|90)(?:\s*(?:min|mins|minutes|m))?(?:\s+(.+))?$";
    TASK = r"(?i)^(?:add task|add a task|new task|task|todo|remind me to)\s+(.+)$";
    SPEND = r"(?i)^(?:spent|spend|paid)\s+([0-9.,]+)\s*(?:(?:on|for)\s+)?(.*)$";
    DONE = r"(?i)^(?:done|did|finished)\s+(.+)$";
    TORCH = r"(?i)^(?:turn\s+)?(?:the\s+)?(?:torch|flashlight|flash light)\s+(on|off)$|^turn\s+(on|off)\s+(?:the\s+)?(?:torch|flashlight|flash light)$";
    CALL = r"(?i)^(?:call|dial)\s+(.+)$";
    TEXT = r"(?i)^(?:text|sms)\s+(.+)$";
    REPLY = r"(?i)^(?:reply|respond)(?:\s+to)?\s+(.+)$";
    // A number typed after "call": digits with the usual marks.
    NUMBER = r"^\+?[0-9\s().-]+$";
    // Words that can start an alarm or a timer.
    CLOCK = r"(?i)^(?:set|start|alarm|wake|timer|[0-9]|an? |half)";
}

/// The bar's data as a typed row reads it.
pub(crate) struct Typing<'a> {
    pub data: &'a BarData,
    /// [`people::contact_names`] of the data's contacts.
    pub names: &'a [Vec<Vec<char>>],
    pub here: &'a Here,
    pub now: Millis,
}

impl Typing<'_> {
    pub fn rows(&self, text: &str) -> Vec<PaletteRow> {
        let text = text.trim();
        let mut out = Vec::new();
        out.extend(self.calc(text));
        out.extend(self.deep(text));
        out.extend(self.task(text));
        out.extend(self.spend(text));
        out.extend(self.clock(text));
        out.extend(self.torch(text));
        if let Some(who) = self.said(&CALL, text, Feature::Calls) {
            out.extend(self.call(group(&who, 1).trim()));
        }
        // The Play build never lists sms, so it gets no text rows.
        if let Some(rest) = self.said(&TEXT, text, Feature::Sms) {
            out.extend(people::text_rows(self.data, self.names, group(&rest, 1), self.now));
        }
        if let Some(rest) = self.said(&REPLY, text, Feature::Notifications) {
            out.extend(people::reply_rows(self.data, group(&rest, 1), self.here, self.now));
        }
        if let Some(name) = self.said(&DONE, text, Feature::Sync) {
            out.extend(self.habits(group(&name, 1)));
        }
        out
    }

    /// The match, when the phone can do what the pattern asks for.
    fn said<'t>(&self, pattern: &Regex, text: &'t str, feature: Feature) -> Option<Captures<'t>> {
        pattern.captures(text).filter(|_| lists(self.data, feature))
    }

    fn calc(&self, text: &str) -> Option<PaletteRow> {
        let answer = calculate(text, self.data.rates.as_ref(), self.here, self.now)?;
        Some(PaletteRow {
            detail: some_text(answer.detail),
            score: Some(CALC_SCORE),
            fill: some_text(answer.copy.clone()),
            enter: if answer.missing { Enter::Nothing } else { Enter::Run(copy("Copy", &answer.copy)) },
            value: Some(answer.copy),
            ..PaletteRow::new("q:calc", RowKind::Calc, answer.title, Glyph::Calc)
        })
    }

    fn deep(&self, text: &str) -> Option<PaletteRow> {
        let said = self.said(&DEEP, text, Feature::Deep)?;
        if self.data.deep.as_ref().is_some_and(|d| d.active) {
            return None;
        }
        let minutes = group(&said, 1).parse().ok()?;
        let goal = some_text(clip(group(&said, 2).trim(), 120).to_owned());
        let title = goal.as_ref().map_or_else(|| format!("Deep mode {minutes} min"), |goal| format!("Deep mode {minutes} min: {goal}"));
        Some(typed("q:deep", title, Glyph::Deep, "Start", BarAction::DeepStart { minutes, goal }))
    }

    fn task(&self, text: &str) -> Option<PaletteRow> {
        let said = self.said(&TASK, text, Feature::Sync)?;
        let line = parse_task_line(group(&said, 1), self.here, self.now);
        let body = clip(line.text.trim(), 500);
        if body.is_empty() {
            return None;
        }
        let detail = join([Some(line.date.clone().unwrap_or_else(|| "Today".to_owned())), line.time.clone()]);
        let date = line.date.unwrap_or_else(|| today(self.here, self.now));
        let add = BarAction::Task { text: body.to_owned(), date, time: line.time };
        Some(PaletteRow { detail: Some(detail), ..typed("q:task", format!("Add task: {body}"), Glyph::Task, "Add", add) })
    }

    fn spend(&self, text: &str) -> Option<PaletteRow> {
        let said = self.said(&SPEND, text, Feature::Sync)?;
        let shown = group(&said, 1);
        let amount = shown.replace(',', "").parse().ok().filter(|a: &f64| *a > 0.0)?;
        let note = some_text(clip(group(&said, 2).trim(), 200).to_owned());
        let title = note.as_ref().map_or_else(|| format!("Log spend: {shown}"), |note| format!("Log spend: {shown} on {note}"));
        Some(typed("q:spend", title, Glyph::Spend, "Log", BarAction::Spend { amount, note }))
    }

    fn clock(&self, text: &str) -> Option<PaletteRow> {
        self.said(&CLOCK, text, Feature::Clock)?;
        let parsed = parse_clock(text, self.here, self.now)?;
        let glyph = if matches!(parsed.set, ClockSet::Timer { .. }) { Glyph::Timer } else { Glyph::Alarm };
        Some(PaletteRow {
            detail: Some(parsed.detail),
            ..typed("q:clock", parsed.title, glyph, "Set", BarAction::Clock { set: parsed.set })
        })
    }

    fn torch(&self, text: &str) -> Option<PaletteRow> {
        let said = self.said(&TORCH, text, Feature::System)?;
        let on = said.get(1).or(said.get(2))?.as_str().eq_ignore_ascii_case("on");
        let (title, label, command) =
            if on { ("Torch on", "Turn on", SystemCommand::TorchOn) } else { ("Torch off", "Turn off", SystemCommand::TorchOff) };
        Some(typed("q:torch", title.to_owned(), Glyph::Torch, label, BarAction::System { command, mirror: None }))
    }

    fn call(&self, who: &str) -> Vec<PaletteRow> {
        if NUMBER.is_match(who) && who.chars().filter(char::is_ascii_digit).count() >= 3 {
            let dial = BarAction::Dial { number: who.to_owned(), name: None };
            return vec![PaletteRow {
                value: Some(who.to_owned()),
                ..typed("q:call:number", format!("Call {who}"), Glyph::Call, "Call", dial)
            }];
        }
        people::call_someone(self.data, self.names, who, self.now)
    }

    fn habits(&self, name: &str) -> impl Iterator<Item = PaletteRow> {
        let want = fold(name).trim().to_owned();
        self.data.habits.iter().filter(move |h| !h.done_today && fold(&h.name).contains(&want)).take(3).enumerate().map(|(i, h)| {
            PaletteRow {
                detail: Some("Habit, today".to_owned()),
                score: Some(PARSED_SCORE - i as f64 * 0.01),
                ..typed(
                    &format!("q:habit:{}", h.id),
                    format!("Mark {} done", h.name),
                    Glyph::Habit,
                    "Mark",
                    BarAction::Habit { id: h.id.clone() },
                )
            }
        })
    }
}

fn group<'t>(said: &Captures<'t>, at: usize) -> &'t str {
    said.get(at).map_or("", |m| m.as_str())
}

fn typed(id: &str, title: String, glyph: Glyph, label: &'static str, action: BarAction) -> PaletteRow {
    PaletteRow {
        on_phone: true,
        score: Some(PARSED_SCORE),
        enter: Enter::Run(act(label, action)),
        ..PaletteRow::new(id, RowKind::Command, title, glyph)
    }
}
