//! The title row: the drag area on macOS, the deep mode line and the phone. Home's phone card says both, so on Home
//! it is only the drag area, except deep mode while the phone is away, and the phone when there are several to pick from.

use std::time::Duration;

use calm_types::View;
use calm_types::bridge::OsName;
use calm_types::protocol::DeepState;
use rune::{Cx, El, el, row};

use super::phone;
use crate::kit::Parts;
use crate::{Look, Ui, motion, now};

pub(super) fn view(ui: &Ui, look: Look, cx: &Cx<Ui>) -> El {
    let mac = ui.snap.os == OsName::Darwin;
    let home = ui.view == View::Home;
    let deep = ui.phone().and_then(|phone| phone.deep.as_ref()).filter(|deep| deep.active && (!home || !ui.connected()));
    row()
        .key("title")
        .role("banner")
        .w_full()
        .h(if mac { 52.0 } else { 44.0 })
        .pl(if mac { 88.0 } else { 24.0 })
        .pr(20.0)
        .gap(12.0)
        .center_y()
        .when(mac, El::window_drag)
        .child(row().grow(1.0).min_w(0.0).center_y().maybe(deep.map(|deep| deep_line(look, cx, deep))))
        .maybe(phone::pill(ui, look))
}

fn deep_line(look: Look, cx: &Cx<Ui>, deep: &DeepState) -> El {
    let now = now(cx, deep.ends_at.map(|_| Duration::from_secs(15)));
    let line = motion::fade(el().key("deep")).min_w(0.0).shrink().child(look.text(12.5, deep_words(deep, now)).color(look.ink_at(0.8)));
    if look.glass.is_some() { look.control(line.px(12.0).py(6.0).radius(15.0)) } else { line }
}

fn deep_words(deep: &DeepState, now: calm_types::Millis) -> String {
    let goal = deep.goal.as_deref().filter(|goal| !goal.is_empty()).map(|goal| format!(": {goal}")).unwrap_or_default();
    let left = deep.ends_at.map(|at| format!(", {} min left", ((at - now + 59_999).div_euclid(60_000)).max(0))).unwrap_or_default();
    format!("Deep mode{goal}{left}")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_deep_line_rounds_minutes_up_and_never_goes_below_none() {
        let deep = |goal: &str, ends_at| DeepState { active: true, goal: Some(goal.into()), ends_at, started_at: None };
        assert_eq!(deep_words(&deep("Write", Some(90_000)), 0), "Deep mode: Write, 2 min left");
        assert_eq!(deep_words(&deep("", Some(60_000)), 0), "Deep mode, 1 min left");
        assert_eq!(deep_words(&deep("", Some(60_000)), 500_000), "Deep mode, 0 min left");
        assert_eq!(deep_words(&deep("Read", None), 0), "Deep mode: Read");
    }
}
