//! How a screen reads: its lines, its changes, and finding elements on it.

use serde_json::{Value, json};

use super::{changed, chat};
use crate::screen::{Screen, Seen, find_nodes, parse_screen, render_changes, render_screen, screen_lines};

fn screen(nodes: Vec<Value>) -> Screen {
    parse_screen(Some(&json!({"pkg": "p", "app": "A", "w": 1080, "h": 2400, "nodes": nodes, "snap": 1}))).unwrap()
}

/// The screen's lines without its header.
fn lines(nodes: Vec<Value>) -> Vec<String> {
    render_screen(&screen(nodes), false)
        .split('\n')
        .skip(1)
        .filter(|line| !line.starts_with("Little is readable"))
        .map(str::to_owned)
        .collect()
}

fn seen(screen: &Screen) -> Seen {
    Seen { pkg: screen.pkg.clone(), lines: screen_lines(screen, false) }
}

fn changes(before: &Screen, after: &Screen) -> Option<Vec<String>> {
    Some(render_changes(Some(&seen(before)), after)?.split('\n').skip(1).map(str::to_owned).collect())
}

#[test]
fn one_line_per_element_worth_one_indented_by_what_it_sits_in() {
    let raw = json!({"pkg": "com.whatsapp", "app": "WhatsApp", "w": 1080, "h": 2400, "keyboard": true, "nodes": chat(), "snap": 7});
    let chat = parse_screen(Some(&raw)).unwrap();
    let text = [
        "App: WhatsApp (com.whatsapp) · 1080×2400 · keyboard open · 6 elements",
        "[1] \"Mom\"",
        "[2] RecyclerView box=0,200,1080,2100 scroll",
        " [3] \"See you at 3\"",
        "[4] EditText hint=\"Message\" click edit focused",
        "[5] ImageButton desc=\"Send\" click",
    ];
    assert_eq!(render_screen(&chat, false), text.join("\n"));
    assert_eq!(render_screen(&chat, true).split('\n').nth(1), Some("[0] FrameLayout"));
}

#[test]
fn a_tappable_row_carries_its_plain_words_and_the_rest_keeps_its_own_line() {
    let settings = vec![
        json!({"i": 0, "cls": "RecyclerView", "b": [0, 0, 1080, 2400], "scroll": true}),
        json!({"i": 1, "cls": "LinearLayout", "b": [0, 0, 1080, 100], "click": true, "parent": 0}),
        json!({"i": 2, "cls": "TextView", "text": "Wi-Fi", "b": [0, 0, 800, 50], "parent": 1}),
        json!({"i": 3, "cls": "TextView", "text": "Home network", "b": [0, 50, 800, 100], "parent": 1}),
        json!({"i": 4, "cls": "Switch", "check": true, "checked": true, "click": true, "b": [900, 0, 1080, 100], "parent": 1}),
        json!({"i": 5, "cls": "SeekBar", "desc": "Brightness", "b": [0, 200, 1080, 260], "parent": 0}),
        json!({"i": 6, "cls": "ImageView", "id": "avatar", "b": [0, 300, 100, 400], "parent": 0}),
        json!({"i": 7, "cls": "ImageButton", "id": "more", "b": [980, 300, 1080, 400], "click": true, "parent": 0}),
    ];
    let expected = [
        "[0] RecyclerView box=0,0,1080,2400 scroll",
        " [1] \"Wi-Fi\" · \"Home network\" click",
        "  [4] Switch click on",
        " [5] SeekBar desc=\"Brightness\" box=0,200,1080,260",
        " [7] ImageButton id=more click",
    ];
    assert_eq!(lines(settings), expected);

    let row = vec![
        json!({"i": 0, "cls": "LinearLayout", "b": [0, 0, 1080, 300], "click": true}),
        json!({"i": 1, "cls": "TextView", "text": "Alice", "desc": "Alice, unread", "b": [0, 0, 500, 50], "parent": 0}),
        json!({"i": 2, "cls": "TextView", "text": "Bob", "desc": "Online", "b": [0, 50, 500, 100], "parent": 0}),
        json!({"i": 3, "cls": "TextView", "text": "Tab", "sel": true, "b": [0, 100, 500, 150], "parent": 0}),
        json!({"i": 4, "cls": "SeekBar", "desc": "Volume", "b": [0, 200, 1080, 260], "parent": 0}),
    ];
    let expected =
        ["[0] \"Alice, unread\" · \"Bob\" · \"Online\" click", " [3] \"Tab\" selected", " [4] SeekBar desc=\"Volume\" box=0,200,1080,260"];
    assert_eq!(lines(row), expected);
}

#[test]
fn a_child_focused_or_disabled_keeps_its_line_unless_the_row_says_so() {
    for (child, row, expected) in [
        (json!({}), json!({}), vec!["[0] \"Mobile data\" · \"Off\" click"]),
        (json!({"dis": true}), json!({}), vec!["[0] \"Off\" click", " [1] \"Mobile data\" disabled"]),
        (json!({"focus": true}), json!({}), vec!["[0] \"Off\" click", " [1] \"Mobile data\" focused"]),
        (json!({"dis": true}), json!({"dis": true}), vec!["[0] \"Mobile data\" · \"Off\" click disabled"]),
        (json!({"focus": true}), json!({"focus": true}), vec!["[0] \"Mobile data\" · \"Off\" click focused"]),
    ] {
        let nodes = vec![
            changed(&json!({"i": 0, "cls": "LinearLayout", "b": [0, 0, 1080, 100], "click": true}), row),
            changed(&json!({"i": 1, "cls": "TextView", "text": "Mobile data", "b": [0, 0, 800, 50], "parent": 0}), child),
            json!({"i": 2, "cls": "TextView", "text": "Off", "b": [0, 50, 800, 100], "parent": 0}),
        ];
        assert_eq!(lines(nodes), expected);
    }
}

#[test]
fn passwords_never_show_and_checkboxes_say_their_state() {
    let nodes = vec![
        json!({"i": 1, "cls": "EditText", "text": "hunter2", "desc": "pw", "pw": true, "edit": true, "b": [0, 0, 10, 10]}),
        json!({"i": 2, "cls": "CheckBox", "text": "Wi-Fi", "check": true, "checked": false, "b": [0, 10, 10, 20]}),
    ];
    assert_eq!(lines(nodes), ["[1] EditText edit password", "[2] CheckBox \"Wi-Fi\" off"]);
}

#[test]
fn a_screen_with_little_to_read_points_to_screenshots() {
    let game = render_screen(&screen(vec![json!({"i": 0, "cls": "SurfaceView", "b": [0, 0, 1080, 2400], "click": true})]), false);
    assert!(game.contains("call screenshot and tap by coordinates"));
    assert!(!render_screen(&screen(chat()), false).contains("screenshot"));
    assert!(render_screen(&screen(vec![]), false).contains("(nothing readable on screen)"));
}

#[test]
fn bad_elements_are_skipped_and_words_tidied() {
    let nodes = vec![
        json!({"i": 1}),
        json!({"i": "x", "b": [0, 0, 1, 1]}),
        json!({"i": 2, "cls": "TextView", "text": "  a \n  b ", "b": [0, 0, 2, 2]}),
        Value::Null,
    ];
    assert_eq!(lines(nodes), ["[2] \"a b\""]);
    assert_eq!(parse_screen(Some(&json!({"nodes": "no"}))), None);
    assert_eq!(parse_screen(Some(&Value::Null)), None);
}

#[test]
fn parents_in_a_ring_do_not_hang() {
    let ring = vec![
        json!({"i": 1, "cls": "A", "text": "a", "b": [0, 0, 1, 1], "parent": 2}),
        json!({"i": 2, "cls": "B", "text": "b", "b": [0, 0, 1, 1], "parent": 1}),
    ];
    assert_eq!(lines(ring).len(), 2);
}

#[test]
fn ids_show_only_on_elements_that_say_nothing_else_and_never_when_shared() {
    let row = |i: i64| json!({"i": i, "cls": "View", "id": "row", "b": [0, i * 100, 1080, i * 100 + 90], "click": true});
    let nodes = vec![
        row(0),
        row(1),
        json!({"i": 10, "cls": "ImageButton", "id": "send", "b": [0, 2000, 200, 2100], "click": true}),
        json!({"i": 11, "cls": "Button", "text": "Call", "id": "call", "b": [0, 2100, 200, 2200], "click": true}),
    ];
    assert_eq!(lines(nodes), ["[0] View click", "[1] View click", "[10] ImageButton id=send click", "[11] Button \"Call\" click"]);
}

#[test]
fn ranges_show_their_value_and_wheels_that_they_are_pickers() {
    let clock = screen(vec![
        json!({"i": 0, "cls": "LinearLayout", "b": [0, 0, 1080, 600], "click": true}),
        json!({"i": 1, "cls": "NumberPicker", "text": "14", "rng": [0, 59, 14], "pick": true, "scroll": true, "b": [0, 0, 300, 600], "parent": 0}),
        json!({"i": 2, "cls": "SeekBar", "desc": "Volume", "rng": [0, 1, 0.5], "b": [0, 700, 1080, 760]}),
        json!({"i": 3, "cls": "View", "rng": ["a", 1, 2], "b": [0, 800, 10, 810]}),
        json!({"i": 4, "cls": "SeekBar", "rng": [0, 0.004, 0.001], "b": [0, 700, 1080, 760]}),
        json!({"i": 5, "cls": "SeekBar", "rng": [-1.5, 1000, 12.3456], "b": [0, 800, 1080, 860]}),
        json!({"i": 6, "cls": "TextView", "text": "Timer", "b": [0, 900, 300, 960]}),
    ]);
    let expected = [
        "[0] LinearLayout click",
        " [1] NumberPicker \"14\" value=14 (0..59) box=0,0,300,600 scroll picker",
        "[2] SeekBar desc=\"Volume\" value=0.5 (0..1) box=0,700,1080,760",
        "[4] SeekBar value=0.001 (0..0.004) box=0,700,1080,760",
        "[5] SeekBar value=12.3456 (-1.5..1000) box=0,800,1080,860",
        "[6] \"Timer\"",
    ];
    assert_eq!(render_screen(&clock, false).split('\n').skip(1).collect::<Vec<_>>(), expected);
}

#[test]
fn a_slider_moved_by_a_hair_still_shows_as_changed() {
    // What the phone sends: 32-bit floats widened to doubles.
    let bar = |now: f32| screen(vec![json!({"i": 0, "cls": "SeekBar", "rng": [0, 0.01, f64::from(now)], "b": [0, 700, 1080, 760]})]);
    let moved = changes(&bar(0.001_231), &bar(0.001_234)).unwrap();
    assert_eq!(moved[1], "~ [0] SeekBar value=0.001234 (0..0.01) box=0,700,1080,760");
    assert_eq!(changes(&bar(0.001_231), &bar(0.001_231)).unwrap(), ["Nothing on screen changed."]);
}

#[test]
fn a_few_changes_are_listed_alone_and_many_send_the_whole_screen() {
    let rows: Vec<Value> = (0..10)
        .map(|k| json!({"i": k, "cls": "TextView", "text": format!("Row {k}"), "id": "row", "b": [0, k * 100, 1080, k * 100 + 90]}))
        .collect();
    let before = screen(rows.clone());
    let mut edited = rows.clone();
    edited[3]["text"] = "Row three".into();
    edited.pop();
    let expected = ["Changes only (2 of 9); every other element keeps its number and line:", "~ [3] \"Row three\"", "- gone: [9]"];
    assert_eq!(changes(&before, &screen(edited)).unwrap(), expected);
    let other = screen(rows.iter().map(|row| changed(row, json!({"text": format!("Other {}", row["i"])}))).collect());
    assert_eq!(changes(&before, &other), None);
    assert_eq!(changes(&before, &Screen { pkg: "com.other".into(), ..before.clone() }), None);
    assert_eq!(render_changes(None, &before), None);
}

#[test]
fn a_rows_child_turning_disabled_or_focused_shows_in_the_changes() {
    let settings = |child: Value| {
        let mut nodes = vec![json!({"i": 0, "cls": "RecyclerView", "b": [0, 0, 1080, 2400], "scroll": true})];
        for k in 0..4 {
            let (row, top) = (1 + k * 3, k * 100);
            nodes.push(json!({"i": row, "cls": "LinearLayout", "b": [0, top, 1080, top + 100], "click": true, "parent": 0}));
            let words =
                json!({"i": row + 1, "cls": "TextView", "text": format!("Setting {k}"), "b": [0, top, 800, top + 50], "parent": row});
            nodes.push(if k == 1 { changed(&words, child.clone()) } else { words });
            nodes.push(json!({"i": row + 2, "cls": "TextView", "text": "On", "b": [0, top + 50, 800, top + 100], "parent": row}));
        }
        screen(nodes)
    };
    let plain = settings(json!({}));
    let head = "Changes only (2 of 13); every other element keeps its number and line:";
    for (state, flag) in [(json!({"dis": true}), "disabled"), (json!({"focus": true}), "focused")] {
        let odd = settings(state);
        assert_eq!(changes(&plain, &odd).unwrap(), [head, "~ [4] \"On\" click", &format!("~ [5] \"Setting 1\" {flag}")]);
        assert_eq!(changes(&odd, &plain).unwrap(), [head, "~ [4] \"Setting 1\" · \"On\" click", "- gone: [5]"]);
    }
}

#[test]
fn find_puts_exact_matches_first_then_ones_that_take_a_tap() {
    let found = |nodes: Vec<Value>, query: &str| find_nodes(&screen(nodes).nodes, query).iter().map(|node| node.i).collect::<Vec<_>>();
    let sends = vec![
        json!({"i": 1, "cls": "T", "text": "Send it later", "b": [0, 0, 1, 1]}),
        json!({"i": 2, "cls": "B", "text": "Send later", "click": true, "b": [0, 0, 1, 1]}),
        json!({"i": 3, "cls": "T", "text": "send", "b": [0, 0, 1, 1]}),
    ];
    assert_eq!(found(chat(), "send"), [5]);
    assert_eq!(found(sends.clone(), "SEND"), [3, 2, 1]);
    assert_eq!(found(sends, "  "), [0; 0]);
}
