//! How long the link to the phone takes to come up, as this computer sees it, added to Copy stats as
//! a "Link" block. Kept in memory only.

use std::collections::VecDeque;

use calm_types::bridge::PathKind;

use crate::diagnostics::{keep_newest, percentile};
use crate::stats_text::{UNKNOWN, ms};

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ConnectKind {
    /// A dial after no session ran, with every route raced at once.
    Dial,
    /// A move to a nearer route beside a running session.
    Move,
    /// A dial beside a session that went quiet.
    Failover,
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct ConnectSample {
    pub kind: ConnectKind,
    pub path: PathKind,
    /// Dial start to a secure session.
    pub ms: f64,
    /// For a dial after a drop: how long the phone was gone, in ms.
    pub away_ms: Option<f64>,
}

/// Samples kept of each kind.
const KEEP: usize = 100;

fn fine(ms: f64) -> bool {
    (0.0..=3_600_000.0).contains(&ms)
}

type Samples = VecDeque<(f64, PathKind)>;

/// The last connects.
#[derive(Clone, Debug, Default)]
pub struct ConnectTimes {
    dials: Samples,
    moves: Samples,
    failovers: Samples,
    away: VecDeque<f64>,
}

impl ConnectTimes {
    pub fn add(&mut self, sample: ConnectSample) {
        if !fine(sample.ms) {
            return;
        }
        let list = match sample.kind {
            ConnectKind::Dial => &mut self.dials,
            ConnectKind::Move => &mut self.moves,
            ConnectKind::Failover => &mut self.failovers,
        };
        keep_newest(list, (sample.ms, sample.path), KEEP);
        if let (ConnectKind::Dial, Some(away)) = (sample.kind, sample.away_ms.filter(|ms| fine(*ms))) {
            keep_newest(&mut self.away, away, KEEP);
        }
    }

    /// The block for Copy stats, `None` before the link came up this run. `name`: the phone's, when
    /// there are several.
    pub fn text(&self, name: Option<&str>) -> Option<String> {
        if self.dials.is_empty() && self.moves.is_empty() && self.failovers.is_empty() {
            return None;
        }
        let mut lines = vec![name.map_or_else(|| "Link".to_owned(), |name| format!("Link, {name}"))];
        lines.push(line("Connect (dial to secure session)", &self.dials));
        if let Some(last) = self.away.back() {
            let median = percentile(self.away.iter().copied(), 50.0);
            lines.push(format!("Back after a drop: {} median, last {} ({})", ms(median), ms(Some(*last)), self.away.len()));
        }
        for (label, list) in [("Move to a nearer route", &self.moves), ("Failover from a quiet session", &self.failovers)] {
            if !list.is_empty() {
                lines.push(line(label, list));
            }
        }
        Some(lines.join("\n"))
    }
}

fn line(label: &str, list: &Samples) -> String {
    let Some(&(last, path)) = list.back() else { return format!("{label}: {UNKNOWN}") };
    let at = |p| ms(percentile(list.iter().map(|(ms, _)| *ms), p));
    let path = match path {
        PathKind::Lan => "same Wi-Fi",
        PathKind::Tailscale => "Tailscale",
        PathKind::Usb => "USB",
        PathKind::Relay => "relay",
    };
    format!("{label}: {} median, {} p95 ({}); last {} over {path}", at(50.0), at(95.0), list.len(), ms(Some(last)))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample(kind: ConnectKind, path: PathKind, ms: f64) -> ConnectSample {
        ConnectSample { kind, path, ms, away_ms: None }
    }

    #[test]
    fn dials_the_time_away_moves_and_failovers() {
        let mut t = ConnectTimes::default();
        assert_eq!(t.text(None), None);
        t.add(sample(ConnectKind::Move, PathKind::Lan, 300.0));
        assert!(t.text(None).unwrap().contains("Connect (dial to secure session): -\n"));
        t.add(sample(ConnectKind::Dial, PathKind::Tailscale, 1400.0));
        t.add(ConnectSample { away_ms: Some(12_000.0), ..sample(ConnectKind::Dial, PathKind::Lan, 600.0) });
        let expected = "Link\n\
            Connect (dial to secure session): 600 ms median, 1400 ms p95 (2); last 600 ms over same Wi-Fi\n\
            Back after a drop: 12000 ms median, last 12000 ms (1)\n\
            Move to a nearer route: 300 ms median, 300 ms p95 (1); last 300 ms over same Wi-Fi";
        assert_eq!(t.text(None).unwrap(), expected);
        t.add(sample(ConnectKind::Failover, PathKind::Relay, 2100.0));
        let named = t.text(Some("Nord 6")).unwrap();
        assert!(named.starts_with("Link, Nord 6\n"));
        assert!(named.ends_with("Failover from a quiet session: 2100 ms median, 2100 ms p95 (1); last 2100 ms over relay"));
    }

    #[test]
    fn nonsense_is_dropped_and_the_last_hundred_kept() {
        let mut t = ConnectTimes::default();
        t.add(sample(ConnectKind::Dial, PathKind::Lan, f64::NAN));
        t.add(sample(ConnectKind::Dial, PathKind::Lan, -5.0));
        assert_eq!(t.text(None), None);
        for i in 0..150 {
            t.add(sample(ConnectKind::Dial, PathKind::Lan, f64::from(i)));
        }
        assert!(t.text(None).unwrap().contains("(100); last 149 ms"));
    }
}
