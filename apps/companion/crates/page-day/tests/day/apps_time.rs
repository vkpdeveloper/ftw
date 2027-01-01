use std::time::Duration;

use calm_types::View;
use calm_types::action::Action;
use calm_types::bridge::{DesktopAppTime, DesktopDay};
use calm_types::requests::{AppOpen, AppShortcutsGet, AppsList};

use crate::{has, reads_well, stage};

#[test]
fn an_app_opens_and_is_kept_as_recent() {
    let mut live = stage(View::Apps).open();
    live.write("ma");
    assert!(has(&live, "open-all-com.google.android.gm") && !has(&live, "open-all-com.slack"), "the field is ready to type in");
    live.press("open-all-com.google.android.apps.maps");
    assert_eq!(live.host.asked::<AppOpen>(), [AppOpen { pkg: "com.google.android.apps.maps".into(), shortcut_id: None }]);
    assert!(live.shows("Opened Maps on the phone"));
    live.press("page-home");
    live.press("page-apps");
    assert!(has(&live, "open-recent-com.google.android.apps.maps") && has(&live, "open-all-com.slack"), "the search starts over");
}

#[test]
fn a_shortcut_of_an_app() {
    let mut live = stage(View::Apps).open();
    live.write("what");
    let slot = "all-com.whatsapp";
    live.press(&format!("fold-{slot}"));
    live.press(&format!("shortcut-{slot}-ananya"));
    assert_eq!(live.host.asked::<AppOpen>(), [AppOpen { pkg: "com.whatsapp".into(), shortcut_id: Some("ananya".into()) }]);
    live.press(&format!("fold-{slot}"));
    live.press(&format!("fold-{slot}"));
    assert_eq!(live.host.asked::<AppShortcutsGet>().len(), 1, "they are kept");
}

#[test]
fn apps_that_do_not_load_or_match() {
    let refused = stage(View::Apps);
    refused.host.refuse::<AppsList>("failed", "The phone is busy");
    let live = refused.open();
    assert!(live.shows("Could not load apps") && live.shows("The phone is busy"));
    let mut live = stage(View::Apps).open();
    live.write("zzz");
    assert!(live.shows("No matches"));
}

#[test]
fn this_computers_time_is_asked_each_minute_while_it_shows() {
    let stage = stage(View::Time);
    stage.host.on(|_, action| match action {
        Action::DesktopTime { reply, .. } => {
            let date = calm_logic::time::local().date(calm_logic::time::now()).to_string();
            reply.send(vec![DesktopDay { date, apps: vec![DesktopAppTime { name: "Firefox".into(), minutes: 95.0 }] }]);
            None
        }
        other => Some(other),
    });
    let mut live = stage.open();
    assert!(live.shows("Firefox") && live.shows("1 h 35 min"), "{:?}", live.words());
    let asked = live.host.did("DesktopTime").len();
    live.wait(Duration::from_secs(61));
    assert_eq!(live.host.did("DesktopTime").len(), asked + 1);
    live.rt.update(|ui, tx| calm_page_day::window_shown(ui, false, tx));
    live.wait(Duration::from_secs(120));
    assert_eq!(live.host.did("DesktopTime").len(), asked + 1, "not behind a hidden window");
    live.rt.update(|ui, tx| calm_page_day::window_shown(ui, true, tx));
    live.settle();
    assert_eq!(live.host.did("DesktopTime").len(), asked + 2, "at once when it shows");
    live.press("page-home");
    live.wait(Duration::from_secs(120));
    assert_eq!(live.host.did("DesktopTime").len(), asked + 2, "and not after it");
}

#[test]
fn a_screen_reader_can_use_apps_and_time() {
    reads_well(View::Apps);
    reads_well(View::Time);
}
