//! How fast the bar is, as it measures itself on each use: shortcut to the bar on screen, keystroke
//! to the rows painted, Enter to a row's action done (most go to the phone and back), and Enter to
//! Ponshi's first words. Kept in memory only, and added to the phone screen's Copy stats as a "Bar"
//! block, so the targets are checked on the person's own computer.
//!
//! Ponshi's answer comes from a cloud model through the phone, so it takes seconds where a row takes
//! a round trip; it has its own line. The slowest row is named, so a slow one can be told apart.

use std::collections::{BTreeMap, VecDeque};

use calm_types::bar::{BarAction, BarTime, BarTimeKind};

/// Samples kept per kind, newest last.
const KEEP: usize = 200;
const MAX_MS: f64 = 600_000.0;

fn label(kind: BarTimeKind) -> &'static str {
    match kind {
        BarTimeKind::Open => "Shortcut to bar on screen",
        BarTimeKind::Key => "Keystroke to rows painted",
        BarTimeKind::Reply => "Enter to reply",
        BarTimeKind::Ponshi => "Enter to Ponshi's first words",
    }
}

/// The name a row's action is timed under ("app", "ring"). None for the ones that wait on the person
/// or on a transfer, not on the bar or a round trip: a photo the person takes on the phone, a photo
/// or file fetched from it, files or the clipboard sent to it.
pub fn timed_as(action: &BarAction) -> Option<String> {
    use BarAction::*;
    if matches!(action, Camera { .. } | LastPhoto | PhoneFile { .. } | SendFinder | SendClipboard) {
        return None;
    }
    serde_json::to_value(action).ok()?["do"].as_str().map(str::to_owned)
}

#[derive(Clone, Debug, Default, PartialEq)]
pub struct Slowest {
    pub ms: f64,
    /// The row's action.
    pub what: Option<String>,
}

#[derive(Clone, Debug, PartialEq)]
pub struct Stat {
    pub median: f64,
    pub p95: f64,
    pub count: usize,
    pub slowest: Slowest,
}

#[derive(Debug, Default)]
struct Samples {
    kept: VecDeque<f64>,
    slowest: Slowest,
}

#[derive(Debug, Default)]
pub struct BarTimes(BTreeMap<BarTimeKind, Samples>);

impl BarTimes {
    /// Adds samples from the bar; one that can't be right is dropped.
    pub fn add(&mut self, times: &[BarTime]) {
        for time in times.iter().filter(|t| (0.0..=MAX_MS).contains(&t.ms)) {
            let samples = self.0.entry(time.kind).or_default();
            samples.kept.push_back(time.ms);
            if samples.kept.len() > KEEP {
                samples.kept.pop_front();
            }
            if samples.kept.len() == 1 || time.ms > samples.slowest.ms {
                let named = |what: &&String| (1..=30).contains(&what.len()) && what.bytes().all(|b| b.is_ascii_alphabetic());
                samples.slowest = Slowest { ms: time.ms, what: time.what.as_ref().filter(named).cloned() };
            }
        }
    }

    /// None while nothing of that kind was timed this run.
    pub fn stat(&self, kind: BarTimeKind) -> Option<Stat> {
        let samples = self.0.get(&kind)?;
        let mut sorted: Vec<f64> = samples.kept.iter().copied().collect();
        sorted.sort_by(f64::total_cmp);
        let nearest = |percent: usize| sorted[(sorted.len() * percent).div_ceil(100).max(1) - 1];
        Some(Stat { median: nearest(50), p95: nearest(95), count: sorted.len(), slowest: samples.slowest.clone() })
    }

    /// The "Bar" block for Copy stats; empty while the bar has not been used this run.
    pub fn text(&self) -> String {
        if self.0.is_empty() {
            return String::new();
        }
        let ms = |v: f64| if v < 10.0 { format!("{v:.1} ms") } else { format!("{} ms", (v + 0.5).floor()) };
        let line = |kind: &BarTimeKind| {
            let Some(stat) = self.stat(*kind) else { return format!("{}: -", label(*kind)) };
            let line = format!("{}: {} median, {} p95 ({})", label(*kind), ms(stat.median), ms(stat.p95), stat.count);
            // A slow one stands out from the median: say which it was.
            match stat.slowest.what {
                Some(what) if *kind == BarTimeKind::Reply && stat.count > 1 => format!("{line}, slowest {} ({what})", ms(stat.slowest.ms)),
                _ => line,
            }
        };
        std::iter::once("Bar".to_owned()).chain(BarTimeKind::ALL.iter().map(line)).collect::<Vec<_>>().join("\n")
    }
}

#[cfg(test)]
mod tests {
    use calm_types::protocol::ShotMode;

    use super::*;

    fn time(kind: BarTimeKind, ms: f64, what: Option<&str>) -> BarTime {
        BarTime { kind, ms, what: what.map(str::to_owned) }
    }

    #[test]
    fn median_and_p95_per_step_with_the_slowest_row_named() {
        let mut times = BarTimes::default();
        assert_eq!(times.text(), "");
        times.add(&(1..=20).map(|i| time(BarTimeKind::Key, f64::from(i), None)).collect::<Vec<_>>());
        times.add(&[
            time(BarTimeKind::Key, -1.0, None),
            time(BarTimeKind::Reply, 180.0, Some("app")),
            time(BarTimeKind::Reply, 240.0, Some("ring")),
            time(BarTimeKind::Reply, 8183.0, Some("system")),
            time(BarTimeKind::Reply, 200.0, Some("not a name!")),
            time(BarTimeKind::Ponshi, 2400.0, None),
        ]);
        assert_eq!(
            times.text(),
            "Bar\n\
             Shortcut to bar on screen: -\n\
             Keystroke to rows painted: 10 ms median, 19 ms p95 (20)\n\
             Enter to reply: 200 ms median, 8183 ms p95 (4), slowest 8183 ms (system)\n\
             Enter to Ponshi's first words: 2400 ms median, 2400 ms p95 (1)"
        );
    }

    #[test]
    fn rows_that_wait_on_the_person_or_a_transfer_are_not_timed() {
        assert_eq!(timed_as(&BarAction::Ring { on: true }).as_deref(), Some("ring"));
        assert_eq!(timed_as(&BarAction::DeepEnd).as_deref(), Some("deepEnd"));
        for action in [BarAction::Camera { mode: ShotMode::Photo }, BarAction::LastPhoto, BarAction::SendFinder, BarAction::SendClipboard] {
            assert_eq!(timed_as(&action), None);
        }
    }
}
