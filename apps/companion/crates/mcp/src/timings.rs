//! How long the agents' phone calls take, per tool: the round trip seen here, and the phone's own parts of it (action,
//! settle, screen read) from the `ms` each `agent.*` answer carries. Kept in memory only and added to Copy stats as a
//! "Phone agents" block; agents never see it.

use std::collections::VecDeque;

use serde_json::Value;

use crate::text::{Fields, Read};

/// The phone's parts of a call, as its `ms` object names them.
const PHONE_PARTS: [&str; 3] = ["act", "settle", "read"];
/// Samples kept per tool.
const KEEP: usize = 200;

#[derive(Default)]
struct Samples(VecDeque<f64>);

impl Samples {
    fn add(&mut self, value: f64) {
        self.0.push_back(value);
        if self.0.len() > KEEP {
            self.0.pop_front();
        }
    }

    /// The `p` percentile by nearest rank; 0 with no samples.
    fn percentile(&self, p: usize) -> f64 {
        let mut sorted: Vec<f64> = self.0.iter().copied().collect();
        sorted.sort_by(f64::total_cmp);
        sorted.get((p * sorted.len()).div_ceil(100).saturating_sub(1)).copied().unwrap_or(0.0)
    }

    /// "median/p95", or nothing with no samples.
    fn pair(&self, name: &str) -> Option<String> {
        let ms = |p| {
            let value = self.percentile(p);
            if value < 10.0 { format!("{value:.1}") } else { format!("{value:.0}") }
        };
        (!self.0.is_empty()).then(|| format!("{name} {}/{}", ms(50), ms(95)))
    }
}

#[derive(Default)]
struct Tool {
    name: String,
    trip: Samples,
    parts: [Samples; 3],
    /// The round trip less the phone's parts: the link, and this computer.
    link: Samples,
    nodes: Samples,
    steps: Samples,
}

#[derive(Default)]
pub(crate) struct AgentTimes(Vec<Tool>);

fn fine(phone: &Fields, key: &str, max: f64) -> Option<f64> {
    phone.num(key).filter(|value| (0.0..=max).contains(value))
}

impl AgentTimes {
    /// One phone answer to `tool`: `trip` ms measured here, `ms` the phone's own timing object, if it sent one.
    pub fn add(&mut self, tool: &str, trip: f64, ms: Option<&Value>) {
        const MAX: f64 = 600_000.0;
        if !(0.0..=MAX).contains(&trip) {
            return;
        }
        let at = self.0.iter().position(|known| known.name == tool).unwrap_or_else(|| {
            self.0.push(Tool { name: tool.to_owned(), ..Tool::default() });
            self.0.len() - 1
        });
        let times = &mut self.0[at];
        times.trip.add(trip);
        let Some(phone) = ms.and_then(Value::as_object) else { return };
        let mut spent = None;
        for (part, samples) in PHONE_PARTS.iter().zip(&mut times.parts) {
            if let Some(value) = fine(phone, part, MAX) {
                samples.add(value);
                spent = Some(spent.unwrap_or(0.0) + value);
            }
        }
        if let Some(spent) = spent {
            times.link.add((trip - spent).max(0.0));
        }
        if let Some(nodes) = fine(phone, "nodes", 100_000.0) {
            times.nodes.add(nodes);
        }
        if let Some(steps) = fine(phone, "steps", 100.0) {
            times.steps.add(steps);
        }
    }

    /// The "Phone agents" block for Copy stats; empty before any agent used the phone this run.
    pub fn text(&self) -> String {
        if self.0.is_empty() {
            return String::new();
        }
        let mut tools: Vec<&Tool> = self.0.iter().collect();
        tools.sort_by_key(|tool| std::cmp::Reverse(tool.trip.0.len()));
        let mut lines = vec!["Phone agents, median/p95 ms".to_owned()];
        lines.extend(tools.into_iter().map(|tool| {
            let parts = tool.trip.pair("round trip").into_iter();
            let parts = parts.chain(PHONE_PARTS.iter().zip(&tool.parts).filter_map(|(name, samples)| samples.pair(name)));
            let parts: Vec<String> = parts.chain(tool.link.pair("link")).collect();
            let extra: Vec<String> = [(&tool.nodes, "elements"), (&tool.steps, "steps")]
                .into_iter()
                .filter(|(samples, _)| !samples.0.is_empty())
                .map(|(samples, name)| format!("{:.0} {name}", samples.percentile(50)))
                .collect();
            let extra = if extra.is_empty() { String::new() } else { format!("; {}", extra.join(", ")) };
            format!("{} ({}): {}{extra}", tool.name, tool.trip.0.len(), parts.join(", "))
        }));
        lines.join("\n")
    }
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;

    #[test]
    fn only_sane_samples_are_kept_and_only_the_newest() {
        let mut times = AgentTimes::default();
        times.add("tap", -1.0, None);
        assert_eq!(times.text(), "");
        for k in 0..500 {
            let (trip, settle) = if k < 300 { (1000.0, 900) } else { (10.0, 5) };
            times.add("tap", trip, Some(&json!({"settle": settle, "act": "x"})));
        }
        assert_eq!(times.text(), "Phone agents, median/p95 ms\ntap (200): round trip 10/10, settle 5.0/5.0, link 5.0/5.0");
    }

    #[test]
    fn each_part_and_the_phones_counts_show() {
        let mut times = AgentTimes::default();
        times.add("read_screen", 30.0, None);
        for _ in 0..2 {
            times.add("do_steps", 700.0, Some(&json!({"act": 40, "settle": 600, "read": 30, "nodes": 6, "steps": 1})));
        }
        assert_eq!(
            times.text(),
            "Phone agents, median/p95 ms\n\
             do_steps (2): round trip 700/700, act 40/40, settle 600/600, read 30/30, link 30/30; 6 elements, 1 steps\n\
             read_screen (1): round trip 30/30"
        );
    }
}
