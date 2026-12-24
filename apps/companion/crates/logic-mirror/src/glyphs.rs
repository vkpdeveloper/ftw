//! The status bar's shapes as SVG path data, ready for `Shape::fill_svg` and `Shape::stroke_svg`.

use crate::statusbar::{BarBattery, BarIcon};
use crate::util::round;

/// How a part is painted. An alpha multiplies the ink's own.
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Paint {
    /// Filled in the bar's ink.
    Fill { alpha: f64 },
    /// Stroked in the bar's ink, `width` wide, with round caps and joins.
    Stroke { width: f64, alpha: f64 },
    /// Filled in [`LOW_COLOR`]: the level of a battery that runs low.
    Low,
    /// Filled in the bar's own colour, which cuts the part out of what is under it.
    Cut,
}

pub const LOW_COLOR: [u8; 3] = [0xff, 0x5a, 0x4f];

#[derive(Clone, Debug, PartialEq)]
pub struct Part {
    pub d: String,
    pub paint: Paint,
}

/// A shape in a box of `width` by `height`, its parts painted in order.
#[derive(Clone, Debug, PartialEq)]
pub struct Glyph {
    pub width: f64,
    pub height: f64,
    pub parts: Vec<Part>,
}

const SOLID: Paint = Paint::Fill { alpha: 1.0 };
/// The part of a signal that is not there.
const FAINT: f64 = 0.3;

const ALARM: &str = "M22 5.72l-4.6-3.86-1.29 1.53 4.6 3.86L22 5.72zM7.88 3.39L6.6 1.86 2 5.71l1.29 1.53 4.59-3.85zM12.5 8H11v6l4.75 2.85.75-1.23-4-2.37V8zM12 4c-4.97 0-9 4.03-9 9s4.02 9 9 9c4.97 0 9-4.03 9-9s-4.03-9-9-9zm0 16c-3.87 0-7-3.13-7-7s3.13-7 7-7 7 3.13 7 7-3.13 7-7 7z";
const BLUETOOTH: &str = "M17.71 7.71L12 2h-1v7.59L6.41 5 5 6.41 10.59 12 5 17.59 6.41 19 11 14.41V22h1l5.71-5.71-4.3-4.29 4.3-4.29zM13 5.83l1.88 1.88L13 9.59V5.83zm1.88 10.46L13 18.17v-3.76l1.88 1.88z";
const BT_CONNECTED: &str = "M7 12l-2-2-2 2 2 2 2-2zm10.71-4.29L12 2h-1v7.59L6.41 5 5 6.41 10.59 12 5 17.59 6.41 19 11 14.41V22h1l5.71-5.71-4.3-4.29 4.3-4.29zM13 5.83l1.88 1.88L13 9.59V5.83zm1.88 10.46L13 18.17v-3.76l1.88 1.88zM19 10l-2 2 2 2 2-2-2-2z";
const VPN: &str = "M12.65 10C11.83 7.67 9.61 6 7 6c-3.31 0-6 2.69-6 6s2.69 6 6 6c2.61 0 4.83-1.67 5.65-4H17v4h4v-4h2v-4H12.65zM7 14c-1.1 0-2-.9-2-2s.9-2 2-2 2 .9 2 2-.9 2-2 2z";
const DND: &str = "M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm5 11H7v-2h10v2z";
const VIBRATE: &str = "M0 15h2V9H0v6zm3 2h2V7H3v10zm19-8v6h2V9h-2zm-3 8h2V7h-2v10zM16.5 3h-9C6.67 3 6 3.67 6 4.5v15c0 .83.67 1.5 1.5 1.5h9c.83 0 1.5-.67 1.5-1.5v-15c0-.83-.67-1.5-1.5-1.5zM16 19H8V5h8v14z";
const SILENT: &str = "M20 18.69L7.84 6.14 5.27 3.49 4 4.76l2.8 2.8v.01c-.52.99-.8 2.16-.8 3.42v5l-2 2v1h13.73l2 2L21 19.72l-1-1.03zM12 22c1.11 0 2-.89 2-2h-4c0 1.11.89 2 2 2zm6-7.32V11c0-3.08-1.64-5.64-4.5-6.32V4c0-.83-.67-1.5-1.5-1.5s-1.5.67-1.5 1.5v.68c-.15.03-.29.08-.42.12-.1.03-.2.07-.3.11h-.01c-.01 0-.01 0-.02.01-.23.09-.46.2-.68.31 0 0-.01 0-.01.01L18 14.68z";
const AIRPLANE: &str =
    "M21 16v-2l-8-5V3.5c0-.83-.67-1.5-1.5-1.5S10 2.67 10 3.5V9l-8 5v2l8-2.5V19l-2 1.5V22l3.5-1 3.5 1v-1.5L13 19v-5.5l8 2.5z";

/// A system icon's shape. The network's name of [`BarIcon::Cell`] is text, not part of it.
pub fn icon(icon: &BarIcon) -> Glyph {
    let filled = |d: &str| Glyph { width: 24.0, height: 24.0, parts: vec![Part { d: d.to_owned(), paint: SOLID }] };
    match icon {
        BarIcon::Alarm => filled(ALARM),
        BarIcon::Bluetooth { connected: false } => filled(BLUETOOTH),
        BarIcon::Bluetooth { connected: true } => filled(BT_CONNECTED),
        BarIcon::Vpn => filled(VPN),
        BarIcon::Dnd => filled(DND),
        BarIcon::Vibrate => filled(VIBRATE),
        BarIcon::Silent => filled(SILENT),
        BarIcon::Airplane => filled(AIRPLANE),
        BarIcon::Wifi { level } => wifi(*level),
        BarIcon::Cell { level, .. } => cell(*level),
        BarIcon::NoSim => {
            let mut glyph = cell(0);
            glyph.parts.push(Part { d: "M12.5 3.5l6 6m0-6l-6 6".into(), paint: Paint::Stroke { width: 1.8, alpha: 1.0 } });
            glyph
        }
    }
}

/// The Wi-Fi fan, filled from its point up to the level, the rest faint.
fn wifi(level: u8) -> Glyph {
    let fan = |share: f64, alpha| {
        let d = wedge(12.0, 20.5, 16.5 * share);
        [Part { d: d.clone(), paint: Paint::Fill { alpha } }, Part { d, paint: Paint::Stroke { width: 1.2, alpha } }]
    };
    let share = [0.0, 0.42, 0.62, 0.81, 1.0][usize::from(level.min(4))];
    let mut parts = fan(1.0, FAINT).to_vec();
    if share > 0.0 {
        parts.extend(fan(share, 1.0));
    }
    Glyph { width: 24.0, height: 24.0, parts }
}

/// A wedge with its point at (`cx`, `cy`), opening upward across 90 degrees, `r` long.
fn wedge(cx: f64, cy: f64, r: f64) -> String {
    let d = r * std::f64::consts::FRAC_1_SQRT_2;
    let at = |v: f64| round(v * 100.0) / 100.0;
    let (left, right, top, r) = (at(cx - d), at(cx + d), at(cy - d), at(r));
    format!("M{cx} {cy}L{left} {top}A{r} {r} 0 0 1 {right} {top}Z")
}

/// The mobile signal: four bars, filled up to the level.
fn cell(level: u8) -> Glyph {
    let bar = |(i, share): (u8, f64)| {
        let height = 17.0 * share;
        let alpha = if i < level { 1.0 } else { FAINT };
        Part { d: rounded(1.0 + f64::from(i) * 4.7, 19.0 - height, 3.4, height, 1.0), paint: Paint::Fill { alpha } }
    };
    Glyph { width: 20.0, height: 20.0, parts: (0..).zip([0.3, 0.53, 0.76, 1.0]).map(bar).collect() }
}

fn rounded(x: f64, y: f64, width: f64, height: f64, radius: f64) -> String {
    let r = radius.min(width / 2.0).min(height / 2.0);
    let (w, h) = (width - 2.0 * r, height - 2.0 * r);
    let at = |v: f64| round(v * 100.0) / 100.0;
    let (x, y, w, h, r) = (at(x + r), at(y), at(w), at(h), at(r));
    format!("M{x} {y}h{w}a{r} {r} 0 0 1 {r} {r}v{h}a{r} {r} 0 0 1 -{r} {r}h-{w}a{r} {r} 0 0 1 -{r} -{r}v-{h}a{r} {r} 0 0 1 {r} -{r}Z")
}

/// The bolt in a battery that charges.
const BOLT: [(f64, f64); 6] = [(12.4, 1.6), (7.6, 6.6), (10.8, 6.6), (9.6, 10.4), (14.4, 5.4), (11.2, 5.4)];

/// The battery, filled to its level, with a bolt while it charges; where the bolt crosses the level
/// it is cut out of it.
pub fn battery(battery: BarBattery) -> Glyph {
    let level = 17.0 * f64::from(battery.level) / 100.0;
    let mut parts = vec![
        Part { d: rounded(0.75, 0.75, 20.5, 10.5, 3.0), paint: Paint::Stroke { width: 1.5, alpha: 0.5 } },
        Part { d: rounded(22.25, 4.0, 1.75, 4.0, 0.8), paint: Paint::Fill { alpha: 0.5 } },
    ];
    let width = level.max(1.0);
    if level > 0.0 {
        let paint = if battery.low() { Paint::Low } else { SOLID };
        parts.push(Part { d: rounded(2.5, 2.5, width, 7.0, 1.6), paint });
    }
    if battery.charging {
        parts.push(Part { d: polygon(&BOLT), paint: SOLID });
        if level > 0.0 {
            let edges = [(1.0, 0.0, 2.5), (-1.0, 0.0, -(2.5 + width)), (0.0, 1.0, 2.5), (0.0, -1.0, -9.5)];
            let crossing = edges.into_iter().fold(BOLT.to_vec(), |shape, edge| clip(&shape, edge));
            if crossing.len() > 2 {
                parts.push(Part { d: polygon(&crossing), paint: Paint::Cut });
            }
        }
    }
    Glyph { width: 25.0, height: 12.0, parts }
}

/// The part of `shape` where `a * x + b * y >= c`.
fn clip(shape: &[(f64, f64)], (a, b, c): (f64, f64, f64)) -> Vec<(f64, f64)> {
    let inside = |(x, y): (f64, f64)| a * x + b * y - c;
    let mut out = Vec::new();
    for (i, &to) in shape.iter().enumerate() {
        let from = shape[(i + shape.len() - 1) % shape.len()];
        let (was, is) = (inside(from), inside(to));
        if (was >= 0.0) != (is >= 0.0) {
            let t = was / (was - is);
            out.push((from.0 + (to.0 - from.0) * t, from.1 + (to.1 - from.1) * t));
        }
        if is >= 0.0 {
            out.push(to);
        }
    }
    out
}

fn polygon(points: &[(f64, f64)]) -> String {
    let at = |v: f64| round(v * 100.0) / 100.0;
    let lines: Vec<_> = points.iter().map(|&(x, y)| format!("{} {}", at(x), at(y))).collect();
    format!("M{}Z", lines.join("L"))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn paints(glyph: &Glyph) -> Vec<Paint> {
        glyph.parts.iter().map(|p| p.paint).collect()
    }

    #[test]
    fn the_wifi_wedge_opens_upward_from_its_point() {
        assert_eq!(wedge(12.0, 20.0, 10.0), "M12 20L4.93 12.93A10 10 0 0 1 19.07 12.93Z");
        // No signal is the faint fan alone.
        assert_eq!(wifi(0).parts.len(), 2);
        assert_eq!(wifi(9), wifi(4));
        assert_eq!(wifi(4).parts[0].d, wifi(4).parts[2].d);
    }

    #[test]
    fn the_signal_fills_as_many_bars_as_its_level() {
        let lit = |level| cell(level).parts.iter().filter(|p| p.paint == SOLID).count();
        assert_eq!([0, 2, 4].map(lit), [0, 2, 4]);
        assert_eq!(cell(4).parts[3].d, "M16.1 2h1.4a1 1 0 0 1 1 1v15a1 1 0 0 1 -1 1h-1.4a1 1 0 0 1 -1 -1v-15a1 1 0 0 1 1 -1Z");
        assert_eq!(icon(&BarIcon::NoSim).parts.len(), 5);
    }

    #[test]
    fn the_bolt_is_cut_out_of_the_level_only_where_it_crosses_it() {
        let shape = |level, charging| battery(BarBattery { level, charging });
        assert_eq!(paints(&shape(80, false))[2..], [SOLID]);
        assert_eq!(paints(&shape(10, false))[2..], [Paint::Low]);
        assert_eq!(paints(&shape(0, true))[2..], [SOLID]);
        // The level ends left of the bolt.
        assert_eq!(paints(&shape(20, true))[2..], [SOLID, SOLID]);
        assert_eq!(paints(&shape(50, true))[2..], [SOLID, SOLID, Paint::Cut]);
        // Half way in, nothing of the cut lies past the level.
        let half: Vec<_> = BOLT.to_vec();
        let cut = clip(&half, (-1.0, 0.0, -11.0));
        assert!(cut.len() > 2 && cut.iter().all(|&(x, _)| x <= 11.0 + 1e-9));
    }
}
