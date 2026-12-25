mod common;

use std::time::Duration;

use calm_types::{Action, PushEvent, WindowKind};
use calm_ui::testing::{Live, Stage};
use common::*;
use rune::Key;

fn made(before: impl Fn(i64) -> Vec<(WindowKind, PushEvent)>) -> Stage {
    let now = stage(banners_view, Vec::new()).now;
    stage(banners_view, before(now)).size(400.0, 800.0)
}

fn open(before: impl Fn(i64) -> Vec<(WindowKind, PushEvent)>) -> Live {
    ready(made(before)).open()
}

/// Points at the middle of a card.
fn point(live: &mut Live, key: &str) {
    let (x, y) = live.rt.find(key).unwrap_or_else(|| panic!("no {key}"));
    live.rt.pointer_move(x, y);
    live.settle();
    live.wait(Duration::from_millis(100));
}

fn leave(live: &mut Live) {
    live.rt.pointer_leave();
    live.settle();
}

fn cards(live: &Live) -> Vec<String> {
    ["t1", "s1", "g1", "w1"].into_iter().filter(|key| live.rt.find(key).is_some()).map(Into::into).collect()
}

#[test]
fn a_banner_leaves_after_its_time_unless_it_is_held() {
    let mut live = open(|now| vec![shown(banner(notif("a", "Slack", "Meera", "Hi", now)))]);
    live.wait(Duration::from_secs(5));
    point(&mut live, "a");
    assert_eq!(live.host.did("BannerMouse"), ["BannerMouse { on: true }"]);
    live.wait(Duration::from_secs(20));
    assert!(live.shows("Meera"), "held under the pointer");
    leave(&mut live);
    live.wait(Duration::from_secs(5));
    assert!(live.shows("Meera"), "its full time again");
    live.wait(Duration::from_secs(2));
    assert!(!live.shows("Meera"));
    let closed = live.host.did("Banner");
    assert!(closed.len() == 1 && closed[0].contains("Close"), "{closed:?}");
    assert_eq!(heights(&live.host, "BannerHeight").last(), Some(&0.0), "an empty window hides");
}

#[test]
fn one_without_a_life_stays_and_goes_when_the_phone_says() {
    let mut live = open(|now| {
        let mut stays = banner(notif("a", "Slack", "Meera", "Hi", now));
        stays.life = None;
        vec![shown(stays)]
    });
    live.wait(Duration::from_secs(60));
    assert!(live.shows("Meera"));
    live.push(WindowKind::Banner, &PushEvent::BannerGone("a".into()));
    assert!(!live.shows("Meera") && live.host.did("Banner").is_empty(), "the host knows already");
}

#[test]
fn the_stack_fans_out_only_after_the_window_has_room() {
    let mut live = open(messages);
    assert_eq!(cards(&live), ["t1"]);
    let before = *heights(&live.host, "BannerHeight").last().unwrap();
    let (x, y) = live.rt.find("t1").unwrap();
    live.rt.pointer_move(x, y);
    live.rt.frame(1.0 / 60.0);
    assert_eq!(cards(&live), ["t1"]);
    assert!(*heights(&live.host, "BannerHeight").last().unwrap() >= before + 4.0 * 126.0);
    live.settle();
    live.wait(Duration::from_millis(100));
    assert_eq!(cards(&live), ["t1", "s1", "g1", "w1"]);
    leave(&mut live);
    live.wait(Duration::from_millis(1200));
    assert_eq!(cards(&live), ["t1"]);
    let after = *heights(&live.host, "BannerHeight").last().unwrap();
    assert!((after - before).abs() < 1.0, "{after} after {before}");
}

#[test]
fn in_the_bottom_corner_the_stack_closes_as_the_pointer_moves_off_it_or_away() {
    let bottom = |now| {
        let mut all = messages(now);
        for (_, event) in &mut all {
            let PushEvent::Banner(banner) = event else { unreachable!() };
            banner.bottom = true;
        }
        all
    };
    for away in [false, true] {
        let mut live = open(bottom);
        point(&mut live, "t1");
        assert_eq!(cards(&live).len(), 4);
        if away {
            leave(&mut live)
        } else {
            live.rt.pointer_move(200.0, 20.0)
        }
        live.wait(Duration::from_millis(1200));
        assert_eq!(cards(&live), ["t1"]);
    }
}

#[test]
fn clear_all_closes_every_card_here() {
    let mut live = open(messages);
    point(&mut live, "t1");
    assert!(live.shows("Clear all") && !live.shows(" more"), "all four fit");
    live.press("clear-all");
    let closed = live.host.did("Banner");
    assert!(closed.len() == 4 && closed.iter().all(|did| did.contains("Close")), "{closed:?}");
    assert!(cards(&live).is_empty());
    assert_eq!(live.host.did("BannerMouse").last().unwrap(), "BannerMouse { on: false }");
}

#[test]
fn a_reply_holds_the_stack_and_stays_when_the_phone_did_not_take_it() {
    for sent in [true, false] {
        let stage = made(messages);
        stage.host.on(move |_, action| match action {
            Action::Banner { what: calm_types::bridge::BannerDo::Reply(_), reply, .. } => {
                reply.send(sent);
                None
            }
            other => Some(other),
        });
        let mut live = stage.open();
        live.push(WindowKind::Banner, &PushEvent::BannerReply("g1".into()));
        assert_eq!(live.host.did("BannerFocus"), ["BannerFocus { on: true }"]);
        live.wait(Duration::from_secs(30));
        assert!(live.shows("Priya Shah"), "typing holds them all");
        live.write("On it");
        key(&mut live, Key::Enter);
        let replies = live.host.did("Banner");
        assert!(replies[0].contains("On it") && replies[0].contains("g1"), "{replies:?}");
        assert_eq!(live.shows("Priya Shah"), !sent);
        if !sent {
            assert_eq!(live.host.did("BannerFocus").len(), 1);
            key(&mut live, Key::Escape);
            live.push(WindowKind::Banner, &PushEvent::BannerReply("g1".into()));
            key(&mut live, Key::Enter);
            assert!(live.host.did("Banner").last().unwrap().contains("On it"), "the words wait for another try");
        } else {
            assert_eq!(live.host.did("BannerFocus").last().unwrap(), "BannerFocus { on: false }");
        }
    }
}

#[test]
fn a_card_opens_answers_and_offers_its_menu() {
    let one = |plainly: bool| {
        open(move |now| {
            let card = banner(notif("a", "Slack", "Meera", "Hi", now));
            vec![shown(if plainly { plain(card) } else { card })]
        })
    };
    for plainly in [true, false] {
        for (press, does) in [("open", "Open"), ("a-read", "Action(\"read\")"), ("close", "Close")] {
            let mut live = one(plainly);
            point(&mut live, "a");
            live.press(press);
            let did = live.host.did("Banner");
            assert!(did.len() == 1 && did[0].contains(does), "{press}: {did:?}");
            assert!(!live.shows("Meera"));
        }
    }
    let mut live = one(false);
    let (x, y) = live.rt.find("a").unwrap();
    live.rt.secondary_down(x, y);
    live.rt.secondary_up(x, y);
    live.settle();
    assert_eq!(live.host.did("BannerMenu").len(), 1);
}

#[test]
fn a_notice_is_one_line_and_reads_out() {
    let mut live = open(|now| vec![shown(notice("Update ready", "click to restart now", Some("Restart"), now))]);
    assert!(live.shows("Restart"));
    let issues = live.a11y_audit();
    assert!(issues.is_empty(), "{issues:#?}");
    live.press("open");
    assert!(live.host.did("Banner")[0].contains("Open"));
}

#[test]
fn every_part_has_a_name() {
    let mut live = open(messages);
    point(&mut live, "t1");
    let issues = live.a11y_audit();
    assert!(issues.is_empty(), "{issues:#?}");
}

#[test]
fn a_new_banner_slides_over_the_edges_of_those_behind_it() {
    let mut live = open(messages);
    let new = PushEvent::Banner(Box::new(banner(notif("n1", "Slack", "Meera", "Hi", 0))));
    live.rt.update(|ui, tx| ui.take_push(WindowKind::Banner, &new, tx));
    live.rt.frame(1.0 / 60.0);
    let left = |live: &Live, key: &str, exiting: bool| {
        let found = live.rt.elements().into_iter().find(|el| el.exiting == exiting && el.key.as_deref() == Some(key));
        found.unwrap_or_else(|| panic!("no {key}")).rect[0]
    };
    assert!(left(&live, "slides", false) > 300.0, "the new card comes from the side");
    assert!((left(&live, "peek-1", false) - 28.0).abs() < 1.0, "the edges stay in their place");
    for _ in 0..5 {
        live.rt.frame(1.0 / 60.0);
    }
    assert!(left(&live, "t1", true) < 40.0, "the old card sinks behind, it does not slide out");
    live.settle();
    assert_eq!(cards(&live), Vec::<String>::new());
    assert!(live.rt.find("n1").is_some());
}
