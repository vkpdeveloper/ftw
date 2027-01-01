//! Marks on the phone's screen, and its pointer test.

use std::sync::Arc;
use std::time::Duration;

use calm_types::protocol::Feature;
use serde_json::{Value, json};

use super::{Said, Setup, assert_asked, setup};

fn drawer(acts: Vec<&'static str>) -> Setup {
    let s = setup();
    s.phone().acts = acts;
    s.phone().on("agent.draw", |params, _| Ok(json!({"done": true, "drawn": params["marks"].as_array().map_or(0, Vec::len)})));
    s
}

async fn draw(s: &Setup, marks: Value) -> Said {
    s.call("draw_on_screen", json!({"marks": marks})).await
}

#[tokio::test]
async fn a_dev_check_answers_while_the_phone_still_draws_its_stamp() {
    let s = drawer(vec!["draw", "draw2"]);
    s.phone().features.insert(Feature::Dev);
    let started = s.call("dev_start", json!({"package": "com.example.todo", "launch": false})).await;
    assert!(!started.is_error, "{}", started.text);

    s.phone().hold = Some(("agent.draw", Arc::default()));
    let check = s.call("dev_check", json!({"what": "Task shows", "passed": true}));
    let said = tokio::time::timeout(Duration::from_secs(10), check).await.expect("an answer before the stamp is drawn");
    assert_eq!(said.text, "Recorded PASS: Task shows. 1 passed, 0 failed so far.");
    assert_asked(&s.phone().last("agent.draw"), json!({"marks": [{"kind": "tick", "id": "dev-check"}]}));
}

#[tokio::test]
async fn marks_go_by_element_or_pixels_with_only_the_fields_given() {
    let s = drawer(vec!["was", "draw", "draw2"]);
    s.read().await;
    let marks = json!([
        {"kind": "circle", "element": 5, "color": "Red", "id": "send"},
        {"kind": "text", "text": "5 + 5 = 10", "x": 100, "y": 400, "size": 64, "id": "sum"},
        {"kind": "path", "points": [[10, 20], [30, 40]], "width": 4, "color": "#00AAFF"},
    ]);
    let drawn = s.call("draw_on_screen", json!({"marks": marks, "clear": true})).await;
    assert_eq!(drawn.text, "Drew 3 marks. They stay until clear_drawing or your next action on the phone.");
    let asked = json!([
        {"kind": "circle", "i": 5, "snap": 1, "was": "Send", "id": "send", "color": "red"},
        {"kind": "text", "x": 100, "y": 400, "text": "5 + 5 = 10", "size": 64, "id": "sum"},
        {"kind": "path", "points": [[10, 20], [30, 40]], "width": 4, "color": "#00aaff"},
    ]);
    assert_asked(&s.phone().last("agent.draw"), json!({"clear": true, "marks": asked}));
    assert_eq!(s.phone().asked.last().unwrap().timeout.as_secs(), 45);

    let marks = json!([
        {"kind": "spotlight", "element": 5},
        {"kind": "underline", "x": 10, "y": 20, "w": 300, "h": 40},
        {"kind": "strike", "element": 5, "color": "red"},
        {"kind": "badge", "element": 5, "text": "1"},
        {"kind": "badge", "x": 100, "y": 200, "text": "2", "size": 40},
        {"kind": "tick"},
        {"kind": "cross", "x": 500, "y": 600},
    ]);
    draw(&s, marks).await.starts("Drew 7 marks.");
    let asked = json!([
        {"kind": "spotlight", "i": 5, "snap": 1, "was": "Send"},
        {"kind": "underline", "x": 10, "y": 20, "w": 300, "h": 40},
        {"kind": "strike", "i": 5, "snap": 1, "was": "Send", "color": "red"},
        {"kind": "badge", "i": 5, "snap": 1, "was": "Send", "text": "1"},
        {"kind": "badge", "x": 100, "y": 200, "text": "2", "size": 40},
        {"kind": "tick"},
        {"kind": "cross", "x": 500, "y": 600},
    ]);
    assert_eq!(s.phone().last("agent.draw")["marks"], asked);
}

#[tokio::test]
async fn screenshot_coordinates_scale_places_and_lengths_alike() {
    let s = drawer(vec!["draw", "draw2"]);
    s.call("screenshot", json!({})).await;
    let marks = json!([
        {"kind": "box", "x": 100, "y": 200, "w": 40, "h": 20},
        {"kind": "arrow", "x1": 0, "y1": 0, "x2": 288, "y2": 640},
        {"kind": "circle", "x": 288, "y": 640, "r": 10},
    ]);
    s.call("draw_on_screen", json!({"marks": marks, "coords": "screenshot"})).await;
    let asked = json!([
        {"kind": "box", "x": 188, "y": 375, "w": 75, "h": 38},
        {"kind": "arrow", "x1": 0, "y1": 0, "x2": 540, "y2": 1200},
        {"kind": "circle", "x": 540, "y": 1200, "r": 19},
    ]);
    assert_eq!(s.phone().last("agent.draw")["marks"], asked);
    let outside = json!([{"kind": "line", "x1": 0, "y1": 0, "x2": 600, "y2": 10}]);
    s.call("draw_on_screen", json!({"marks": outside, "coords": "screenshot"})).await.has("off the screen");
}

#[tokio::test]
async fn a_mark_missing_what_its_kind_needs_draws_nothing() {
    let s = drawer(vec!["draw", "draw2"]);
    s.read().await;
    let badge = "Mark 1 (badge) needs text of up to 3 characters, such as its step's number.";
    for (marks, said) in [
        (
            json!([{"kind": "circle", "x": 10, "y": 10, "r": 5}, {"kind": "arrow", "x1": 1, "y1": 2}]),
            "Mark 2 (arrow) needs x1, y1, x2, y2 or an element.",
        ),
        (json!([{"kind": "line", "element": 5}]), "Mark 1 (line) needs x1, y1, x2, y2, not an element."),
        (json!([{"kind": "box", "element": 5, "x": 1, "y": 1, "w": 9, "h": 9}]), "Mark 1 (box): give x, y, w, h or an element, not both."),
        (json!([{"kind": "text", "text": "Hi", "x": 5}]), "Mark 1 (text) needs x, y or an element."),
        (json!([{"kind": "path", "points": [[1, 2, 3], [4, 5]]}]), "\"marks\" item 1: \"points\" item 1 should hold at most 2."),
        (
            json!([{"kind": "box", "element": 5, "color": "teal"}]),
            "Mark 1 (box): color should be red, orange, yellow, green, blue, purple, pink, white, black or #RRGGBB.",
        ),
        (json!([{"kind": "badge", "x": 1, "y": 1}]), badge),
        (json!([{"kind": "badge", "x": 1, "y": 1, "text": "Step 1"}]), badge),
        (json!([{"kind": "badge", "text": "1"}]), "Mark 1 (badge) needs x, y or an element."),
        (json!([{"kind": "tick", "x": 5}]), "Mark 1 (tick) needs x, y or an element."),
        (json!([{"kind": "spotlight", "x": 5, "y": 5}]), "Mark 1 (spotlight) needs x, y, w, h or an element."),
    ] {
        assert_eq!(draw(&s, marks).await.text, said);
    }
    assert_eq!(s.phone().count("agent.draw"), 0);
}

#[tokio::test]
async fn a_drawing_clears_by_itself_unless_asked_to_stay() {
    let s = drawer(vec!["draw", "draw2", "drawClears"]);
    let mark = json!({"kind": "circle", "x": 10, "y": 10, "r": 5});
    for (args, said, clear_ms) in [
        (
            json!({"marks": [mark]}),
            "Drew 1 mark. It clears by itself in 15 s, or sooner on clear_drawing or your next action on the phone.",
            15_000,
        ),
        (
            json!({"marks": [mark, mark], "clear_after": 90}),
            "Drew 2 marks. They clear by themselves in 1 min 30 s, or sooner on clear_drawing or your next action on the phone.",
            90_000,
        ),
        (json!({"marks": [mark], "clear_after": 0}), "Drew 1 mark. It stays until clear_drawing or your next action on the phone.", 0),
    ] {
        assert_eq!(s.call("draw_on_screen", args).await.text, said);
        assert_eq!(s.phone().last("agent.draw")["clear_ms"], clear_ms);
    }
    assert_eq!(s.call("clear_drawing", json!({})).await.text, "Cleared.");
    assert_asked(&s.phone().last("agent.draw"), json!({"clear": true}));
    s.phone().refuse("agent.draw", "failed", "Show pointer is off on the phone");
    let refused = draw(&s, json!([{"kind": "text", "text": "Hi"}])).await;
    assert!(refused.is_error);
    assert_eq!(refused.text, "Show pointer is off on the phone.");
}

#[tokio::test]
async fn a_phone_that_draws_nothing_or_only_the_first_marks_says_to_update() {
    let s = drawer(vec!["was"]);
    let update = "needs a newer CalmOS on the phone: ask the person to update it.";
    let text = json!([{"kind": "text", "text": "Hi"}]);
    assert_eq!(draw(&s, text).await.text, format!("draw_on_screen {update} Until then, tell the person in your answer."));
    assert_eq!(s.call("clear_drawing", json!({})).await.text, format!("clear_drawing {update}"));
    assert_eq!(s.call("test_pointer", json!({"motions": ["all"]})).await.text, format!("test_pointer {update}"));

    s.phone().acts = vec!["draw"];
    s.new_connection();
    let circle = json!({"kind": "circle", "x": 10, "y": 10, "r": 5});
    assert_eq!(
        draw(&s, json!([circle, {"kind": "tick"}])).await.text,
        format!("Mark 2 (tick) {update} Until then, use circle, box, highlight, arrow, line, path, text.")
    );
    assert_eq!(s.phone().count("agent.draw"), 0);
    draw(&s, json!([circle])).await.starts("Drew 1 mark.");
}

#[tokio::test]
async fn the_pointer_test_says_how_each_motion_went() {
    let s = setup();
    s.phone().acts = vec!["pointer_test"];
    let results = json!([
        {"motion": "zigzag", "played": true},
        {"motion": "pinch", "played": true},
        {"motion": "carry", "played": false, "why": "the pointer stepped aside for the person"},
    ]);
    s.phone().answer("agent.pointer_test", json!({"on": true, "calm": false, "results": results, "unknown": ["moonwalk"]}));
    let motions = json!(["zigzag", "pinch", "copy", "moonwalk"]);
    let tested = s.call("test_pointer", json!({"motions": motions})).await;
    assert_asked(&s.phone().last("agent.pointer_test"), json!({"motions": motions}));
    let lines = tested.lines();
    let expected = [
        "Played on the phone: zigzag, pinch.",
        "Didn't play carry: the pointer stepped aside for the person.",
        "Nothing on the phone was touched. Ask the person whether each looked right.",
    ];
    assert_eq!(lines[..3], expected);
    assert!(lines[3].starts_with("Not pointer motions: moonwalk. They are: "));
    assert_eq!(s.phone().types(), ["agent.pointer_test"]);

    s.phone().answer("agent.pointer_test", json!({"on": false, "results": [{"motion": "tap", "played": false}]}));
    assert_eq!(
        s.call("test_pointer", json!({"motions": ["all"]})).await.text,
        "Show pointer is off on the phone, so nothing played. It's in CalmOS Settings > Labs: ask the person to turn it on, then test again."
    );
    s.phone().answer("agent.pointer_test", json!({"on": true, "calm": true, "results": [{"motion": "tap", "played": true}]}));
    let calm = s.call("test_pointer", json!({"motions": ["tap"]})).await;
    calm.has("Remove animations is on (Settings > Accessibility), so the pointer jumps");
    s.call("test_pointer", json!({"motions": [" "]})).await.starts("Name some motions, or \"all\":");
}
