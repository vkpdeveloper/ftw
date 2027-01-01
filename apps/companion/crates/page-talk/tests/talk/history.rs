use std::time::Duration;

use calm_types::bridge::HistoryItem;
use calm_types::{Action, Millis, PushEvent, Reply, View};
use calm_ui::testing::{Live, Stage};
use rune::Key;

use crate::common::*;

fn some(now: Millis) -> Vec<HistoryItem> {
    let at = |minutes: i64| now - minutes * 60_000;
    vec![
        kept("h1", WHATSAPP, "Ananya", "Are we still on for dinner?", at(3)),
        kept("h2", WHATSAPP, "Ananya", "Hey!", at(5)),
        kept("h3", GMAIL, "Your order has shipped", "Arriving Thursday.", at(22)),
    ]
}

fn opened(stage: Stage) -> Live {
    let mut live = stage.open();
    live.press("History");
    live
}

fn with_some() -> (Live, Kept) {
    let stage = notifications();
    let kept = keep(&stage.host, some(stage.now));
    (opened(stage), kept)
}

fn rows(live: &Live) -> Vec<String> {
    places(live, "h").into_iter().map(|(key, _)| key).filter(|key| key[1..].parse::<u32>().is_ok()).collect()
}

fn type_words(live: &mut Live, words: &str) {
    live.write(words);
    live.wait(Duration::from_millis(100));
}

#[test]
fn typing_searches_once_and_a_close_match_says_it_is_one() {
    let (mut live, _) = with_some();
    assert_eq!(rows(&live), ["h1", "h2", "h3"]);
    assert_eq!(focused(&live).as_deref(), Some("find"), "it opens ready to type in");
    live.host.forget();
    for letter in ["h", "e", "y"] {
        live.rt.key(rune::KeyEvent::from(Key::Text(letter.into())));
        live.rt.frame(1.0 / 60.0);
    }
    live.wait(Duration::from_millis(100));
    assert_eq!(live.host.did("HistorySearch").len(), 1);
    assert_eq!(rows(&live), ["h2"]);
    assert!(live.shows("1 match") && !live.shows("No exact matches"));

    live.press("clear-search");
    assert_eq!(rows(&live).len(), 3);
    type_words(&mut live, "dinr");
    assert_eq!(rows(&live), ["h1"]);
    assert!(live.shows("No exact matches. Close matches:"));
    live.select_all();
    type_words(&mut live, "zebra ");
    assert!(live.shows("Nothing matches \"zebra\""));
}

#[test]
fn the_search_field_stays_put_while_what_it_finds_changes() {
    let stage = notifications();
    let many = (0..300).map(|i| kept(&format!("h{i}"), WHATSAPP, "Ananya", "Are we still on for dinner?", stage.now - i * 1000));
    keep(&stage.host, many.collect());
    let mut live = opened(stage);
    let (_, before) = live.find("find").unwrap();
    type_words(&mut live, "dinr");
    assert!(live.shows("No exact matches. Close matches:"));
    assert_eq!(live.find("find").unwrap().1, before);
}

#[test]
fn an_answer_to_an_older_search_is_dropped() {
    let stage = notifications();
    let late: std::sync::Arc<std::sync::Mutex<Vec<Reply<_>>>> = Default::default();
    let keeps = late.clone();
    stage.host.on(move |_, action| match action {
        Action::HistorySearch { query, reply } if query.text == "h" => {
            keeps.lock().unwrap().push(reply);
            None
        }
        other => Some(other),
    });
    keep(&stage.host, some(stage.now));
    let mut live = opened(stage);
    type_words(&mut live, "h");
    type_words(&mut live, "ey");
    assert_eq!(rows(&live), ["h2"]);
    let all = calm_types::bridge::HistoryPage { items: some(0), total: 3, ms: 1.0 };
    late.lock().unwrap().remove(0).send(all);
    live.settle();
    assert_eq!(rows(&live), ["h2"]);
}

#[test]
fn thousands_come_a_page_at_a_time_and_only_what_shows_is_built() {
    let stage = notifications();
    let many = (0..3000).map(|i| kept(&format!("h{i}"), WHATSAPP, "Ananya", &format!("Message {i}"), stage.now - i * 1000)).collect();
    keep(&stage.host, many);
    let mut live = opened(stage);
    assert!(live.shows("3,000 notifications"));
    assert_eq!(live.host.did("HistorySearch").len(), 1, "no more than what is near is asked for: {:?}", live.host.did("HistorySearch"));
    for _ in 0..600 {
        live.rt.wheel(540.0, 500.0, -400.0);
        live.rt.frame(1.0 / 60.0);
        assert!(rows(&live).len() < 80);
    }
    live.wait(Duration::from_secs(1));
    let asked = live.host.did("HistorySearch").len();
    let last: u32 = rows(&live).last().unwrap()[1..].parse().unwrap();
    assert!(asked > 5 && last > 300, "{asked} pages, down to {last}");
}

#[test]
fn load_more_is_off_while_a_page_is_on_its_way() {
    let stage = notifications();
    let first = some(stage.now);
    stage.host.on(move |_, action| match action {
        Action::HistorySearch { query, reply } => {
            // Only the first page comes; the rest stays on its way.
            if query.text.is_empty() && query.offset == Some(0) {
                reply.send(calm_types::bridge::HistoryPage { items: first.clone(), total: 5, ms: 1.0 });
            }
            None
        }
        other => Some(other),
    });
    keep(&stage.host, some(stage.now));
    let mut live = opened(stage);
    let off = |live: &Live| live.rt.elements().iter().find(|el| el.key.as_deref() == Some("load-more")).expect("the button").disabled;
    live.wait(Duration::from_millis(200));
    assert!(off(&live), "the end is in view, so the next page is asked for at once");
    type_words(&mut live, "d");
    assert!(!off(&live), "a new search lets go of that page");
}

#[test]
fn one_app_can_be_picked_and_forgotten() {
    let (mut live, kept) = with_some();
    live.press("app-com.whatsapp");
    assert_eq!(rows(&live), ["h1", "h2"]);
    assert!(live.shows("2 notifications from WhatsApp"));
    live.press("forget-history");
    live.press("keep-history");
    assert_eq!(kept.lock().unwrap().len(), 3);
    live.press("forget-history");
    live.press("delete-history");
    assert_eq!(kept.lock().unwrap().len(), 1);
    assert_eq!(rows(&live), ["h3"]);
    assert!(live.shows("Deleted WhatsApp's history"));
}

#[test]
fn long_text_opens_whole_also_when_only_a_part_came() {
    let stage = notifications();
    let long = "The trek starts at six in the morning from the lower car park. ".repeat(9);
    let mut items = vec![kept("h1", GMAIL, "Plans", &long, stage.now), kept("h2", GMAIL, "Short", "Words", stage.now - 1)];
    items[0].cut = Some(true);
    keep(&stage.host, items);
    let mut live = opened(stage);
    assert!(has(&live, "more-h1") && !has(&live, "more-h2"));
    assert!(live.shows("Show all"));
    let below = places(&live, "h2")[0].1;
    live.press("more-h1");
    assert!(live.shows("and the rest of it") && live.shows("Show less"));
    assert!(places(&live, "h2")[0].1 > below + 40.0);
    live.press("more-h1");
    assert!((places(&live, "h2")[0].1 - below).abs() < 1.0);
}

#[test]
fn what_comes_in_shows_without_losing_the_place() {
    let (mut live, kept_) = with_some();
    let now = time(&mut live);
    kept_.lock().unwrap().insert(0, kept("h9", GMAIL, "New one", "Just now", now));
    live.push(MAIN, &PushEvent::History);
    assert_eq!(rows(&live), ["h9", "h1", "h2", "h3"]);
    live.press("page-messages");
    live.host.forget();
    live.push(MAIN, &PushEvent::History);
    assert!(live.host.did("HistorySearch").is_empty(), "nobody looks at it");
}

#[test]
fn empty_and_off_each_say_what_to_do() {
    let live = opened(notifications());
    assert!(live.shows("Nothing saved yet"));
    let mut live = opened(notifications().snap(|snap| snap.settings.notif_history = false));
    assert!(live.shows("Notification history is off"));
    live.press("history-on");
    let set = live.host.did("SetSettings");
    assert!(set.len() == 1 && set[0].contains("notifHistory"), "{set:?}");
}

#[test]
fn how_long_it_is_kept_is_said_once() {
    let (mut live, _) = with_some();
    assert!(live.shows("Kept on this computer for 90 days."));
    live.press("On phone");
    live.press("History");
    assert!(!live.shows("Kept on this computer"));

    let (mut live, _) = with_some();
    live.press("change-kept");
    assert_eq!(live.state.view, View::Settings);
    // At the section that has it, not at the top.
    let (_, y) = live.find("history-days").expect("how long history is kept");
    assert!((60.0..500.0).contains(&y), "{y}");
}

#[test]
fn a_notification_the_phone_no_longer_shows_is_searched_for() {
    let stage = messages();
    keep(&stage.host, some(stage.now));
    let mut live = stage.open();
    live.push(MAIN, &PushEvent::HistoryShow("order".into()));
    assert_eq!(live.state.view, View::Notifications);
    assert!(live.shows("Notifications") && live.shows("order"));
    assert_eq!(live.host.did("HistorySearch").len(), 1);
}

#[test]
fn reads_well_to_a_screen_reader() {
    let (mut live, _) = with_some();
    audit(&mut live);
}
