use std::time::{Duration, SystemTime, UNIX_EPOCH};

use calm_types::bridge::{OsName, PairStage, Pairing};
use calm_types::{Action, Millis, View};
use calm_ui::testing::{Live, Stage};
use rune::{Key, KeyEvent, Mods};

use crate::common::{changed, has, settings, stage, stage_with, tall};

const NAME: &str = "Fake Pixel";

fn home() -> Stage {
    stage(View::Home).no_phone()
}

fn at(stage: PairStage) -> Option<Pairing> {
    Some(Pairing { asked: None, stage })
}

/// A minute and 42 seconds from now, which is when the window opened.
fn until() -> Millis {
    SystemTime::now().duration_since(UNIX_EPOCH).unwrap().as_millis() as Millis + 102_000
}

fn confirm() -> PairStage {
    PairStage::Confirm { name: NAME.into(), code: "123456".into(), until: until() }
}

fn done() -> Option<Pairing> {
    at(PairStage::Done { name: NAME.into() })
}

fn count(live: &Live, action: &str) -> usize {
    live.host.did(action).len()
}

fn press_key(live: &mut Live, key: Key) {
    live.key(KeyEvent { key, mods: Mods::default() });
    live.settle();
}

#[test]
fn it_looks_every_fifteen_seconds_while_it_shows() {
    let mut live = home().open();
    assert_eq!((count(&live, "RefreshCandidates"), count(&live, "QrStart")), (1, 1));
    live.wait(Duration::from_secs(14));
    assert_eq!(count(&live, "RefreshCandidates"), 1);
    live.wait(Duration::from_secs(2));
    assert_eq!(count(&live, "RefreshCandidates"), 2);

    live.press("page-settings");
    assert_eq!(count(&live, "QrStop"), 1, "no code stays up behind another page");
    live.host.forget();
    live.wait(Duration::from_secs(40));
    assert_eq!(count(&live, "RefreshCandidates"), 0);
}

#[test]
fn a_code_is_fresh_and_up_only_while_someone_can_scan_it() {
    let mut live = home().open();
    live.find_by_role("img", "Pairing QR code").expect("the code");
    live.wait(Duration::from_secs(101));
    assert_eq!((count(&live, "QrStart"), count(&live, "QrStop")), (2, 0), "a new one before the first lapses");

    live.host.forget();
    live.rt.update(|ui, tx| calm_page_setup::window_shown(ui, false, tx));
    live.settle();
    assert_eq!((count(&live, "QrStop"), count(&live, "QrStart")), (1, 0), "the window was hidden");
    assert!(live.find_by_role("img", "Pairing QR code").is_err());
    live.wait(Duration::from_secs(40));
    assert_eq!(count(&live, "RefreshCandidates"), 0, "nothing looks for phones behind it");
    live.rt.update(|ui, tx| calm_page_setup::window_shown(ui, true, tx));
    live.settle();
    assert_eq!((count(&live, "QrStart"), count(&live, "RefreshCandidates")), (1, 1), "both start at once");
    live.wait(Duration::from_secs(16));
    assert_eq!(count(&live, "RefreshCandidates"), 2, "and it goes on looking");

    live.host.forget();
    let stage = confirm();
    live.state(|snap| snap.pairing = at(stage));
    assert_eq!(count(&live, "QrStop"), 1, "a phone scanned it");
    live.state(|snap| snap.pairing = None);
    assert_eq!(count(&live, "QrStart"), 1, "and a fresh one comes when that pairing ends");
}

#[test]
fn a_found_phone_or_a_typed_address_pairs() {
    let stage = stage_with(View::Home, |action| match action {
        Action::Pair { candidate, reply } => {
            reply.send(!candidate.contains("nonsense"));
            None
        }
        other => Some(other),
    });
    let mut live = stage.no_phone().open();
    live.press("candidate-lan:pixel");
    live.press("type-address");
    live.press("address-pair");
    assert_eq!(count(&live, "Pair"), 1, "nothing typed yet");
    live.press("address");
    live.write(" nonsense ");
    press_key(&mut live, Key::Enter);
    let pairs = live.host.did("Pair");
    assert!(pairs[0].contains("\"lan:pixel\"") && pairs[1].contains(":nonsense\""), "{pairs:?}");
    assert!(live.shows("That is not an address"));
}

#[test]
fn after_a_while_with_no_phone_it_says_what_to_check() {
    let mut live = home().snap(|snap| (snap.candidates, snap.os) = (Vec::new(), OsName::Darwin)).size(1080.0, 1600.0).open();
    assert!(live.shows("Looking for phones"));
    live.wait(Duration::from_secs(18));
    assert!(!live.shows("Not finding your phone? Check these"));
    live.wait(Duration::from_secs(3));
    assert!(live.shows("Not finding your phone? Check these"));
    live.press("local-network");
    assert_eq!(count(&live, "OpenLocalNetworkSettings"), 1);
}

#[test]
fn with_no_phone_near_the_page_draws_only_to_look_again() {
    let mut live = home().snap(|snap| snap.candidates = Vec::new()).open();
    live.wait(Duration::from_secs(5));
    assert!(live.next_wake() > Some(Duration::from_secs(5)), "before the help is due: {:?}", live.next_wake());
    live.wait(Duration::from_secs(18));
    assert!(live.shows("Not finding your phone? Check these"));
    assert!(live.next_wake() > Some(Duration::from_secs(5)), "after the help shows: {:?}", live.next_wake());
}

#[test]
fn each_stage_of_a_pairing_has_its_words_and_buttons() {
    let mut live = home().open();
    live.state(|snap| snap.pairing = at(PairStage::Connecting { name: NAME.into() }));
    assert!(live.shows("Pairing with Fake Pixel") && live.shows("Connecting"));

    live.state(|snap| snap.pairing = at(PairStage::Code { name: NAME.into(), code: "123456".into(), until: until() }));
    assert!(live.shows("123 456") && live.shows("Open for 1:4"));
    assert!(live.shows("Tap Pair on the phone if it shows the same code.") && !has(&live, "pair-confirm"));
    live.wait(Duration::from_secs(60));
    assert!(live.shows("Open for 0:4"), "it counts down");
    live.press("pair-cancel");
    assert_eq!(count(&live, "PairCancel"), 1);

    let stage = confirm();
    live.state(|snap| snap.pairing = at(stage));
    assert!(live.shows("Pair with Fake Pixel?") && live.shows("Pair only if it's yours"));
    live.press("pair-confirm");
    assert_eq!(count(&live, "QrConfirm"), 1);

    let failed = |retry: Option<&str>| PairStage::Failed {
        name: NAME.into(),
        message: "The phone did not answer.".into(),
        retry: retry.map(str::to_owned),
        waiting: Some(retry.is_some()),
    };
    live.state(|snap| snap.pairing = at(failed(None)));
    assert!(live.shows("The phone did not answer.") && !has(&live, "pair-retry") && !live.shows("CalmOS tries again by itself"));
    live.state(|snap| snap.pairing = at(failed(Some("lan:pixel"))));
    assert!(live.shows("CalmOS tries again by itself as soon as it opens…"));
    live.press("pair-retry");
    assert!(live.host.did("Pair")[0].contains("\"lan:pixel\""));
    live.press("pair-back");
    assert_eq!(count(&live, "PairCancel"), 2);
}

#[test]
fn no_words_are_cut() {
    for stage in [None, at(PairStage::Connecting { name: NAME.into() }), at(confirm())] {
        for home in [home(), home().narrow()] {
            let stage = stage.clone();
            let live = home.snap(move |snap| snap.pairing = stage).open();
            let cut: Vec<_> = live.elements().into_iter().filter(|el| el.text_cut).filter_map(|el| el.text).collect();
            assert!(cut.is_empty(), "{cut:?}");
        }
    }
}

#[test]
fn a_phone_that_asks_is_asked_about_over_any_page() {
    let mut live = stage(View::Home).no_phone().open();
    let stage = confirm();
    live.state(|snap| snap.pairing = Some(Pairing { asked: Some(true), stage }));
    live.find_by_role("dialog", "Pair with Fake Pixel?").expect("the sheet");
    assert!(live.shows("Pair only if you asked on your phone and it shows the same code."));
    assert!(!live.shows("Pairing with Fake Pixel"), "the page itself stays as it was");
    press_key(&mut live, Key::Escape);
    assert_eq!(count(&live, "PairCancel"), 1);
}

#[test]
fn another_phone_pairs_in_a_sheet_and_closing_it_cancels() {
    let mut live = settings().open();
    live.press("add-phone");
    live.find_by_role("dialog", "Add a phone").expect("the sheet");
    let stage = confirm();
    live.state(|snap| snap.pairing = at(stage));
    live.find_by_role("dialog", "Pair with Fake Pixel?").expect("the same sheet");
    live.press("pair-cancel");
    assert_eq!(count(&live, "PairCancel"), 1);
    assert!(!has(&live, "add-phone-sheet"));

    // One begun from the tray or on the phone brings the sheet with it.
    live.state(|snap| snap.pairing = None);
    let stage = confirm();
    live.state(|snap| snap.pairing = at(stage));
    live.find_by_role("dialog", "Pair with Fake Pixel?").expect("the sheet");
    live.state(|snap| snap.pairing = done());
    assert!(live.find_by_role("dialog", "Pair with Fake Pixel?").is_err());
    live.find_by_role("dialog", "You're set").expect("which makes way for this");
}

#[test]
fn youre_set_keeps_only_what_was_changed() {
    let mut live = settings().open();
    live.state(|snap| snap.pairing = done());
    assert!(live.shows("Fake Pixel is paired with this computer.") && live.shows("Share clipboard with Fake Pixel"));
    live.press("set-up-Share clipboard");
    live.state(|snap| snap.pairing = None);
    assert!(live.shows("Fake Pixel is paired with this computer."), "it stays until it is closed");
    live.host.forget();
    live.press("youre-set-done");
    assert_eq!(changed(&live), [r#"SetSettings { patch: {"clipboardSync": Bool(false), "startAtLogin": Bool(true)} }"#]);
    assert!(!live.shows("Fake Pixel is paired with this computer."));

    let mut live = settings().snap(|snap| (snap.pairing, snap.settings.start_at_login) = (done(), true)).open();
    press_key(&mut live, Key::Escape);
    assert!(changed(&live).is_empty(), "nothing was different");
}

#[test]
fn without_a_place_for_keys_there_is_no_pairing() {
    let live = home().snap(|snap| snap.keys_available = false).open();
    assert!(live.shows("Pairing is off") && live.shows("There is no safe place to keep the pairing key."));
    assert_eq!((count(&live, "RefreshCandidates"), count(&live, "QrStart")), (0, 0));
    let (live, _) = tall(settings().snap(|snap| (snap.keys_available, snap.notes.keys) = (false, Some("The keyring is locked.".into()))));
    assert!(live.shows("The keyring is locked.") && !has(&live, "add-phone"));
}

#[test]
fn a_screen_reader_finds_names_for_everything() {
    let mut live = home().open();
    let stage = confirm();
    for pairing in [None, at(stage.clone()), Some(Pairing { asked: Some(true), stage }), done()] {
        live.state(|snap| snap.pairing = pairing.clone());
        let issues = live.a11y_audit();
        assert!(issues.is_empty(), "{pairing:?}: {issues:#?}");
    }
}
