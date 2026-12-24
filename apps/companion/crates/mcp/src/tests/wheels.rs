//! Setting a number wheel by dragging it, on a phone that can't step one itself.

use serde_json::{Value, json};

use super::{Setup, chat, old_phone};

/// A wheel of minutes at `value`, with two rows shown each side. Its ends are 0 and 59 unless it goes round.
fn wheel(value: i64, round: bool) -> Vec<Value> {
    let mut nodes = vec![
        chat()[0].clone(),
        json!({"i": 1, "cls": "NumberPicker", "desc": "minutes", "b": [400, 1000, 700, 1600], "pick": true, "parent": 0}),
    ];
    for row in 0..5 {
        let shown = if round { (value + row - 2).rem_euclid(60) } else { value + row - 2 };
        if (0..60).contains(&shown) {
            let top = 1000 + row * 120;
            nodes.push(
                json!({"i": 2 + row, "cls": "TextView", "text": format!("{shown:02}"), "b": [400, top, 700, top + 120], "parent": 1}),
            );
        }
    }
    nodes
}

/// A finger moving up a row's height turns the wheel one value up.
fn with_wheel(start: i64, round: bool) -> Setup {
    let s = old_phone();
    s.phone().nodes = wheel(start, round);
    let mut value = start;
    s.phone().on("agent.batch", move |params, p| {
        let at = |key: &str| params["steps"][0][key].as_f64().unwrap();
        #[expect(clippy::cast_possible_truncation, reason = "a few rows")]
        let next = value + ((at("y1") - at("y2")) / 120.0).round() as i64;
        value = if round { next.rem_euclid(60) } else { next.clamp(0, 59) };
        p.nodes = wheel(value, round);
        Ok(json!({"steps": [{"done": true, "how": "gesture"}]}))
    });
    s
}

#[tokio::test]
async fn a_wheel_is_dragged_a_few_rows_at_a_time_to_its_value() {
    for (start, want, round, most) in [
        (15, 5, false, 5),
        // At the end the first drag up can't move it: the next goes down.
        (59, 50, false, 6),
        // The first drag jumps to 00, which says nothing of the rows' size, so it goes on up.
        (59, 3, true, 5),
        // A drag of one row to learn the wheel, then eleven of four: the last of the twelve lands on it.
        (10, 55, false, 12),
    ] {
        let s = with_wheel(start, round);
        s.read().await;
        let set = s.call("set_value", json!({"element": 1, "value": want.to_string()})).await;
        assert!(!set.is_error, "{}", set.text);
        set.starts(&format!("Set [1] NumberPicker \"minutes\" to \"{want}\" by dragging it."));
        assert_eq!(s.phone().nodes, wheel(want, round));
        assert!(s.phone().count("agent.batch") <= most);
    }
}

#[tokio::test]
async fn a_value_past_the_drags_allowed_is_not_called_set() {
    let s = with_wheel(0, false);
    s.read().await;
    let set = s.call("set_value", json!({"element": 1, "value": "59"})).await;
    assert!(set.is_error);
    assert_eq!(s.phone().count("agent.batch"), 12);
}
