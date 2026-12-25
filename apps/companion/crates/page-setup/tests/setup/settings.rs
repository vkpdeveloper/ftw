use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_logic_host::settingstree::SettingsSection;
use calm_types::bridge::{BarShortcutState, HistoryStats, KeyState, MirrorSize, NearbyKind, OsName, UpdateStatus};
use calm_types::{Action, PushEvent, View, WindowKind};
use calm_ui::testing::Live;
use rune::{Key, KeyEvent, Mods};

use crate::common::{PASSWORD, changed, has, headset, mac, mic, named, prefs, settings, settings_with, tall};

fn press_keys(live: &mut Live, key: Key, mods: Mods) {
    live.key(KeyEvent { key, mods });
    live.settle();
}

/// Ctrl on Linux is what Rune calls both.
fn ctrl_alt() -> Mods {
    Mods { ctrl: true, cmd: true, alt: true, ..Mods::default() }
}

#[test]
fn each_system_shows_its_own_rows() {
    let of = |os| tall(settings().snap(move |snap| snap.os = os)).0;
    let (linux, mac, windows) = (of(OsName::Linux), of(OsName::Darwin), of(OsName::Win32));
    for (words, on_linux, on_mac, on_windows) in [
        ("Adds Send to phone to Files, Dolphin and Nemo", true, false, false),
        ("Right-click a file, then Send to > Phone (CalmOS)", false, false, true),
        ("Send to phone from Finder", false, true, false),
        ("Show in the Dock only while the window is open", false, true, false),
        ("Glass", false, true, false),
        ("Show on all desktops", false, true, false),
        ("Keys need Accessibility", false, true, false),
        ("Install the CalmOS Phone Mic driver", false, true, false),
        ("CalmOS Phone driver is installed", false, true, false),
    ] {
        assert_eq!([linux.shows(words), mac.shows(words), windows.shows(words)], [on_linux, on_mac, on_windows], "{words}");
    }
}

#[test]
fn sections_the_computer_cannot_do_are_gone_from_the_page_the_list_and_the_search() {
    let stage = settings_with(|action| match action {
        Action::CallAudioStatus { reply } => {
            reply.send(calm_types::bridge::CallAudioStatus { supported: false, reason: None, checks: Vec::new(), configured: false });
            None
        }
        Action::PhoneMicStatus { reply } => {
            reply.send(calm_types::bridge::PhoneMicStatus { supported: false, ..mic() });
            None
        }
        other => Some(other),
    });
    let (mut live, _) = tall(stage);
    for section in ["Calls", "Mic"] {
        assert!(!has(&live, &format!("list-{section}")) && !has(&live, &format!("settings-{section}")), "{section}");
    }
    assert!(has(&live, "list-Headset"));
    live.press("find");
    live.write("hands-free");
    assert!(live.shows("Nothing in Settings matches \"hands-free\""));
}

#[test]
fn a_search_leaves_what_matches_and_can_be_cleared() {
    let mut live = settings().open();
    live.press("find");
    live.write("banner");
    assert!(has(&live, "settings-Notifications") && !has(&live, "settings-Phones"));
    assert!(has(&live, "list-Phones"), "the list only dims the rest");

    live.press("clear-search");
    assert!(has(&live, "settings-Phones"));
    assert!(live.elements().iter().any(|el| el.focused && el.role == "textbox"), "ready for another word");

    live.write("banner");
    live.press("list-About");
    let (_, y) = live.find("settings-About").expect("every section is back");
    assert!(y < 740.0, "and it went to the one that was picked: {y}");
    assert_eq!(current(&live), "About");
}

/// Which section the list marks as the one being read.
fn current(live: &Live) -> String {
    let marked: Vec<String> =
        live.elements().into_iter().filter(|el| !el.exiting).filter_map(|el| Some(el.key?.strip_prefix("reading-")?.to_owned())).collect();
    marked.join(" and ")
}

/// Where a section's top is, from the top of the window.
fn top(live: &Live, section: SettingsSection) -> f32 {
    let key = format!("settings-{section:?}");
    live.elements().into_iter().find(|el| el.key.as_ref() == Some(&key)).expect("the section").rect[1]
}

#[test]
fn the_list_follows_the_scroll_and_jumps() {
    let mut live = settings().open();
    assert_eq!(current(&live), "Phones");
    for (section, reads) in [
        (SettingsSection::Shortcuts, "Shortcuts"),
        (SettingsSection::Notifications, "Notifications"),
        // Too short to reach the top: at the end the last one is read.
        (SettingsSection::About, "About"),
    ] {
        live.press(&format!("list-{section:?}"));
        assert_eq!(current(&live), reads);
        assert!((0.0..700.0).contains(&top(&live, section)), "{reads} is on screen");
    }
    live.press("list-Phones");
    live.wheel(600.0, 400.0, -700.0);
    live.settle();
    assert_ne!(current(&live), "Phones");
}

#[test]
fn the_mark_in_the_list_glides_to_the_section() {
    let mut live = settings().open();
    let mark = |live: &Live| {
        let is_mark = |key: &Option<String>| key.as_ref().is_some_and(|key| key.starts_with("reading-"));
        live.elements().into_iter().find(|el| !el.exiting && is_mark(&el.key)).unwrap().rect[1]
    };
    let from = mark(&live);
    live.click("list-History");
    let on_the_way: Vec<f32> = (0..12).map(|_| (live.frame(1.0 / 60.0), mark(&live)).1).collect();
    live.settle();
    let to = mark(&live);
    assert!(to > from + 60.0, "{from} to {to}");
    assert!(on_the_way.iter().any(|y| (from + 5.0..to - 5.0).contains(y)), "{from} to {to}: {on_the_way:?}");
}

/// Long sentences go on a second line and names fit their controls.
#[test]
fn no_words_are_cut() {
    for stage in [settings(), mac(), settings().narrow(), mac().narrow()] {
        let live = stage.open();
        let cut: Vec<_> = live.elements().into_iter().filter(|el| el.text_cut).filter_map(|el| el.text).collect();
        assert!(cut.is_empty(), "{cut:?}");
    }
}

#[test]
fn opened_at_a_section_it_stays_there_while_answers_come() {
    let sections = [SettingsSection::History, SettingsSection::Shortcuts, SettingsSection::Agents];
    for section in sections {
        let mut live = settings().open();
        live.rt.update(move |ui, _| {
            ui.go(View::Home, true);
            calm_page_setup::open_at(ui, section);
        });
        live.settle();
        assert_eq!(current(&live), format!("{section:?}"));
        let at = top(&live, section);
        assert!((40.0..70.0).contains(&at), "{section:?} is at the top of the page: {at}");
    }
}

#[test]
fn a_narrow_window_has_the_sections_in_a_row() {
    let mut live = settings().narrow().open();
    assert!(!has(&live, "list-Phones"));
    live.press("chip-Notifications");
    assert!((0.0..100.0).contains(&top(&live, SettingsSection::Notifications)));
}

#[test]
fn a_switch_and_a_choice_ask_for_one_setting_each() {
    let (mut live, _) = tall(mac().snap(|snap| snap.settings.nearby_lock = true));
    for (key, asked) in [
        ("set-bannerShow", r#""bannerShow": Bool(false)"#),
        ("banner-keep/Until dismissed", r#""bannerKeepS": Number(0)"#),
        ("banner-corner/Bottom right", r#""bannerCorner": String("bottom")"#),
        ("banner-display/Main display", r#""bannerDisplay": String("main")"#),
        ("set-notifPictures", r#""notifPictures": Bool(false)"#),
        ("set-batteryLowBanner", r#""batteryLowBanner": Bool(false)"#),
        ("set-batteryFullBanner", r#""batteryFullBanner": Bool(false)"#),
        ("set-notifHistory", r#""notifHistory": Bool(false)"#),
        ("history-days/1 year", r#""notifHistoryDays": Number(365)"#),
        ("set-phoneRemote", r#""phoneRemote": Bool(false)"#),
        ("set-nearbyLock", r#""nearbyLock": Bool(false)"#),
        ("nearby-grace/2 min", r#""nearbyGraceS": Number(120)"#),
        ("nearby-range/Close by", r#""nearbyRange": String("close")"#),
        ("set-headsetAuto", r#""headsetAuto": Bool(true)"#),
        ("set-startAtLogin", r#""startAtLogin": Bool(true)"#),
        ("set-clipboardSync", r#""clipboardSync": Bool(false)"#),
        ("look/Glass", r#""look": String("liquid")"#),
        ("set-hideDockInBackground", r#""hideDockInBackground": Bool(true)"#),
        ("set-shareUsage", r#""shareUsage": Bool(false)"#),
        ("set-barContacts", r#""barContacts": Bool(false)"#),
        ("set-agentsOn", r#""agentsOn": Bool(true)"#),
    ] {
        live.press(key);
        assert_eq!(changed(&live), [format!("SetSettings {{ patch: {{{asked}}} }}")], "{key}");
    }
}

#[test]
fn nearby_says_what_stands_in_its_way() {
    for (state, near, reason, words, switch) in [
        (NearbyKind::Unsupported, false, None, "Nearby is not available on this computer", false),
        (NearbyKind::PhoneOff, false, None, "Turn on Nearby on your phone first, in Settings > Computers", true),
        (NearbyKind::Blocked, false, None, "Bluetooth is off on this computer", true),
        (NearbyKind::Blocked, false, Some("No adapter"), "No adapter", true),
        (NearbyKind::Listening, true, None, "Your phone is near", true),
        (NearbyKind::Listening, false, None, "Your phone is not near", true),
    ] {
        let (live, _) = tall(settings().snap(move |snap| {
            let nearby = &mut snap.nearby;
            (nearby.state, nearby.near, nearby.reason) = (state, near, reason.map(str::to_owned));
        }));
        assert!(live.shows(words), "{words}");
        assert_eq!(has(&live, "set-nearbyLock"), switch, "{words}");
    }
}

#[test]
fn unpairing_asks_first() {
    let (mut live, _) = tall(settings());
    live.press("unpair-fake-pixel");
    assert!(live.shows("Fake Pixel will need to pair again. History on this computer stays."));
    live.press("keep-fake-pixel");
    assert!(live.host.did("Unpair").is_empty() && live.shows("Same Wi-Fi, connected"));
    live.press("unpair-fake-pixel");
    live.press("unpair-now-fake-pixel");
    assert_eq!(live.host.did("Unpair"), [r#"Unpair { phone_id: "fake-pixel" }"#]);
}

#[test]
fn a_phone_that_is_away_says_when_it_was_last_here() {
    let (live, _) = tall(settings().away());
    assert!(live.shows("Away, last seen 20 min ago"), "{:?}", live.words());
}

#[test]
fn the_relay_signs_in_and_out() {
    for (email, signing_in, error, words, button, asked) in [
        (None, false, None, "Sign in with Google", "Sign in with Google", "RelaySignIn"),
        (None, true, Some("Hidden while it runs"), "Continue in your browser", "Cancel", "RelayCancel"),
        (Some("me@example.org"), false, None, "me@example.org", "Sign out", "RelaySignOut"),
        (None, false, Some("The browser was closed"), "The browser was closed", "Sign in with Google", "RelaySignIn"),
    ] {
        let (mut live, _) = tall(settings().snap(move |snap| {
            let relay = &mut snap.relay;
            (relay.email, relay.signing_in, relay.error) = (email.map(str::to_owned), signing_in, error.map(str::to_owned));
        }));
        assert!(live.shows(words) && live.shows(button), "{words}");
        assert!(!live.shows("Hidden while it runs"));
        live.press("relay");
        assert_eq!(live.host.did(asked).len(), 1, "{asked}");
    }
}

#[test]
fn clearing_the_history_asks_then_counts_again() {
    let count = Arc::new(Mutex::new(1234));
    let left = Arc::clone(&count);
    let stage = settings_with(move |action| {
        match action {
            Action::HistoryStats { reply } => {
                let count = *left.lock().unwrap();
                reply.send(HistoryStats { count, bytes: 2048, apps: Vec::new(), phones: Vec::new(), loading: false });
            }
            Action::HistoryClear { reply } => {
                *left.lock().unwrap() = 0;
                reply.send(());
            }
            other => return Some(other),
        }
        None
    });
    let (mut live, _) = tall(stage);
    assert!(live.shows("1,234 notifications") && live.shows("2 KB on disk"), "{:?}", live.words());
    live.press("history-clear");
    assert!(live.shows("Delete all 1,234 notifications from this computer?") && live.shows("This can't be undone."));
    live.press("history-keep");
    assert!(!live.shows("This can't be undone."));
    live.press("history-clear");
    live.press("history-clear-all");
    assert!(live.shows("0 notifications") && live.shows("Notification history cleared"));
    live.host.forget();
    live.press("history-clear");
    assert!(!live.shows("This can't be undone."), "nothing is left to clear");

    *count.lock().unwrap() = 1;
    live.push(WindowKind::Main, &PushEvent::History);
    assert!(live.shows("1 notification"));
}

#[test]
fn muted_apps_can_come_back() {
    let (mut live, _) = tall(settings().snap(|snap| {
        snap.settings.banner_muted = [("com.b".to_owned(), "Beta".to_owned()), ("com.a".to_owned(), "Alpha".to_owned())].into();
    }));
    assert!(!live.shows("None. Right-click a notification"));
    let alpha = live.find("muted-com.a").unwrap().1;
    assert!(alpha < live.find("muted-com.b").unwrap().1, "by name");
    live.press("unmute-com.a");
    assert_eq!(live.host.did("MuteBanners"), [r#"MuteBanners { pkg: "com.a", app_name: "Alpha", on: false }"#]);
}

#[test]
fn what_is_kept_from_the_phone_can_go() {
    let (mut live, _) = tall(settings());
    assert!(live.shows("22.9 MB"));
    live.press("cache-clear");
    assert_eq!((live.host.did("CacheClear").len(), live.host.did("CacheSize").len()), (1, 1), "cleared, then measured again");
    assert!(live.shows("Cache cleared"));
    live.press("bar-clear");
    assert_eq!(live.host.did("BarRemember"), ["BarRemember(Clear)"]);
    live.press("test-notice");
    assert_eq!(live.host.did("TestNotice").len(), 1);
}

#[test]
fn the_phone_screens_choices_show_at_once_and_follow_its_own_menu() {
    let (mut live, _) = tall(settings());
    live.press("screen-sound");
    live.press("mirror-size/Large");
    assert_eq!(
        live.host.did("MirrorSetPrefs"),
        [
            r#"MirrorSetPrefs { patch: {"sound": Bool(true)}, reply: Reply }"#,
            r#"MirrorSetPrefs { patch: {"size": String("large")}, reply: Reply }"#
        ]
    );
    live.push(WindowKind::Main, &PushEvent::MirrorPrefs(calm_types::bridge::MirrorPrefs { size: MirrorSize::Custom, ..prefs() }));
    assert!(live.shows("Resized by hand. Pick one to go back to it."));
}

#[test]
fn a_shortcut_is_recorded_saved_and_says_why_it_is_refused() {
    let stage = settings_with(|action| match action {
        Action::SetShortcut { accelerator, reply, .. } if accelerator.ends_with('K') => {
            reply.send(Err("Already used by Copy last code".into()));
            None
        }
        other => Some(other),
    });
    let (mut live, _) = tall(stage);
    let said = |live: &Live| {
        let said: Vec<String> = live.host.seen().into_iter().map(|seen| seen.action).filter(|said| said.contains("Shortcut")).collect();
        live.host.forget();
        said
    };
    live.press("shortcut-findPhone-set");
    assert!(live.shows("Press the new keys, or Esc"));
    assert_eq!(said(&live), ["ShortcutRecording { on: true }"]);

    // Not a shortcut: it waits for another.
    press_keys(&mut live, Key::Text("j".into()), Mods::default());
    assert!(live.shows("Press the new keys, or Esc") && said(&live).is_empty());

    press_keys(&mut live, Key::Command('k'), ctrl_alt());
    assert_eq!(
        said(&live),
        [r#"SetShortcut { id: FindPhone, accelerator: "CommandOrControl+Alt+K", reply: Reply }"#, "ShortcutRecording { on: false }"]
    );
    assert!(live.shows("Already used by Copy last code"));

    // Trying again takes the reason away. Another row takes over without giving the keys back in between.
    live.press("shortcut-findPhone-set");
    assert!(!live.shows("Already used by Copy last code"));
    live.press("shortcut-dnd-set");
    assert_eq!(said(&live), ["ShortcutRecording { on: true }"]);
    press_keys(&mut live, Key::Escape, Mods::default());
    assert_eq!(said(&live), ["ShortcutRecording { on: false }"]);
    assert!(!live.shows("Press the new keys, or Esc"));

    live.press("shortcut-dnd-set");
    live.press("page-home");
    assert_eq!(said(&live), ["ShortcutRecording { on: true }", "ShortcutRecording { on: false }"], "leaving the page ends it");
}

#[test]
fn a_shortcut_can_go_off_or_back_to_the_one_it_came_with() {
    let (mut live, _) = tall(settings().snap(|snap| {
        snap.shortcuts.get_mut(&calm_types::bridge::ShortcutId::ShowScreen).unwrap().at_default = false;
        let state = KeyState { accelerator: "Control+Alt+T".into(), on: false, note: Some("Another app has these keys".into()) };
        snap.bar_shortcuts = vec![BarShortcutState { id: "app:maps".into(), title: "Maps".into(), state }];
    }));
    assert!(!has(&live, "shortcut-ask-reset"), "nothing to put back");
    live.press("shortcut-ask-off");
    live.press("shortcut-showScreen-reset");
    assert_eq!(live.host.did("SetShortcut"), [r#"SetShortcut { id: Ask, accelerator: "", reply: Reply }"#]);
    assert_eq!(live.host.did("ResetShortcut"), ["ResetShortcut { id: ShowScreen, reply: Reply }"]);

    assert!(live.shows("From the bar") && live.shows("Another app has these keys"));
    assert_eq!(named(&live, "shortcut-bar:app:maps-off").as_deref(), Some("Remove the Maps shortcut"));
    live.press("shortcut-bar:app:maps-off");
    assert_eq!(live.host.did("SetBarShortcut"), [r#"SetBarShortcut { id: "app:maps", accelerator: "", row: None, reply: Reply }"#]);
}

#[test]
fn deep_modes_lists_take_each_thing_once() {
    let (mut live, clipboard) = tall(settings().snap(|snap| {
        snap.settings.blocked_apps = vec!["Slack".into()];
        snap.settings.blocked_sites = vec!["example.com".into()];
    }));
    live.press("deep-apps");
    live.press("deep-app");
    live.write("slack");
    press_keys(&mut live, Key::Enter, Mods::default());
    assert!(changed(&live).is_empty(), "it is on the list already");
    live.press("suggest-Firefox");
    assert_eq!(changed(&live), [r#"SetSettings { patch: {"blockedApps": Array [String("Slack"), String("Firefox")]} }"#]);
    live.press("remove-Slack");
    assert_eq!(changed(&live), [r#"SetSettings { patch: {"blockedApps": Array []} }"#]);
    press_keys(&mut live, Key::Escape, Mods::default());

    live.press("deep-sites");
    live.press("deep-site");
    live.write("https://www.News.org/today");
    press_keys(&mut live, Key::Enter, Mods::default());
    assert_eq!(changed(&live), [r#"SetSettings { patch: {"blockedSites": Array [String("example.com"), String("news.org")]} }"#]);

    live.press("extension-copy-key");
    assert_eq!(clipboard.text().as_deref().map(String::as_str), Some("0".repeat(32).as_str()));
    live.press("extension-new-key");
    let made = changed(&live).remove(0);
    let key = made.split('"').nth(3).expect("a key");
    assert!(key.len() == 32 && key.chars().all(|c| c.is_ascii_hexdigit()) && key != "0".repeat(32), "{made}");
}

#[test]
fn the_phones_mic_and_headset_say_what_happened() {
    let (mut live, _) = tall(mac());
    live.press("mic-toggle");
    assert!(live.shows("Tap the notification on your phone to turn the mic on"));
    assert_eq!((live.host.did("PhoneMicToggle").len(), live.host.did("PhoneMicStatus").len()), (1, 1), "and it is read again");
    live.press("mic-driver");
    assert_eq!(live.host.did("PhoneMicInstall"), ["PhoneMicInstall { install: true, reply: Reply }"]);
    live.press("headset-driver");
    assert_eq!(live.host.did("PhoneHeadsetInstall"), ["PhoneHeadsetInstall { install: false, reply: Reply }"]);
    live.press("headset-toggle");
    assert_eq!(live.host.did("PhoneHeadsetToggle"), ["PhoneHeadsetToggle { on: false, reply: Reply }"]);

    live.press("calls-set-up");
    assert!(live.shows("Hands-free is set up") && live.shows("Set up again"));

    // Allowed in System Settings meanwhile.
    live.host.forget();
    live.rt.window_focus(false);
    live.settle();
    live.rt.window_focus(true);
    live.settle();
    assert!(!live.host.did("PhoneHeadsetStatus").is_empty());
}

#[test]
fn a_mic_that_is_not_ready_cannot_be_turned_on() {
    let stage = settings_with(|action| match action {
        Action::PhoneMicStatus { reply } => {
            reply.send(calm_types::bridge::PhoneMicStatus { ready: false, reason: Some("PipeWire is not running".into()), ..mic() });
            None
        }
        Action::PhoneHeadsetStatus { reply } => {
            reply.send(calm_types::bridge::PhoneHeadsetStatus { calling: true, ..headset() });
            None
        }
        other => Some(other),
    });
    let (mut live, _) = tall(stage);
    assert!(live.shows("Not ready") && live.shows("PipeWire is not running"));
    assert!(live.shows("Paused for a call on the phone. It plays again when the call ends."));
    live.press("mic-toggle");
    assert!(live.host.did("PhoneMicToggle").is_empty());
}

#[test]
fn updates_and_the_rest_of_about() {
    for (update, words, button) in [
        (UpdateStatus::Idle { checked: Some(true) }, "Version 1.0.0 · Up to date", Some("Check")),
        (UpdateStatus::Downloading { version: "1.1.0".into() }, "1.1.0", None),
        (UpdateStatus::Ready { version: "1.1.0".into() }, "1.1.0 is ready", Some("Restart to update")),
    ] {
        let (mut live, _) = tall(settings().snap(move |snap| snap.update = update));
        assert!(live.shows(words), "{words}");
        if let Some(button) = button {
            assert!(live.shows(button), "{button}");
            live.press("update");
            assert_eq!(live.host.did("UpdateCheck").len(), 1);
        }
    }
    let (mut live, _) = tall(settings());
    live.press("whats-new");
    live.press("diagnostics");
    assert_eq!((live.host.did("WhatsNew").len(), live.host.did("CopyDiagnostics").len()), (1, 1));
}

#[test]
fn the_folder_things_are_saved_in() {
    let (mut live, _) = tall(settings());
    assert!(!has(&live, "save-reset"));
    live.press("save-show");
    live.press("save-change");
    assert_eq!((live.host.did("ShowSaveFolder").len(), live.host.did("ChooseSaveFolder").len()), (1, 1));

    let (mut live, _) = tall(settings().snap(|snap| snap.save_to.missing = true));
    assert!(live.shows("The folder you chose isn't there now, so things go to Downloads/CalmOS meanwhile"));
    live.press("save-reset");
    assert_eq!(live.host.did("ResetSaveFolder").len(), 1);
    assert!(live.shows("Saving to Downloads/CalmOS"));
}

#[test]
fn the_password_goes_to_the_host_and_nowhere_else() {
    let heard: Arc<Mutex<Vec<String>>> = Arc::default();
    let hears = Arc::clone(&heard);
    let mut tries = 0;
    let stage = settings_with(move |action| match action {
        Action::UnlockSetup { password, reply } => {
            hears.lock().unwrap().push(password.0);
            tries += 1;
            let message = if tries == 1 { "That is not the password" } else { "Unlock with phone is on" };
            reply.send(calm_types::bridge::Outcome { ok: tries > 1, message: message.into() });
            None
        }
        other => Some(other),
    });
    let (mut live, _) = tall(stage.snap(|snap| snap.os = OsName::Darwin));
    let kept = |live: &Live| {
        let written = live.elements().into_iter().flat_map(|el| [el.text, el.label, el.accessible_name]).flatten();
        let asked = live.host.seen().into_iter().map(|seen| seen.action);
        written.chain(asked).find(|words| words.contains(PASSWORD))
    };
    live.press("unlock-switch");
    assert!(live.elements().iter().any(|el| el.focused && el.key.as_deref() == Some("unlock-password")), "ready to type");
    live.press("unlock-set-up");
    assert!(heard.lock().unwrap().is_empty(), "nothing typed yet");
    live.press("unlock-password");
    live.write(PASSWORD);
    assert_eq!(kept(&live), None);
    press_keys(&mut live, Key::Enter, Mods::default());
    assert!(live.shows("That is not the password") && live.shows("Set up"), "it can be typed again");

    // The field is empty: the wrong one is gone.
    live.press("unlock-set-up");
    assert_eq!(heard.lock().unwrap().len(), 1);
    live.press("unlock-password");
    live.write(PASSWORD);
    live.press("unlock-set-up");
    assert_eq!(*heard.lock().unwrap(), [PASSWORD, PASSWORD]);
    assert_eq!(kept(&live), None);
    assert!(!has(&live, "unlock-password") && live.shows("Unlock with phone is on"));

    // Closed half way, it does not come back.
    live.press("unlock-switch");
    live.write(PASSWORD);
    live.press("unlock-cancel");
    live.press("unlock-switch");
    live.press("unlock-set-up");
    assert_eq!(heard.lock().unwrap().len(), 2);
}

#[test]
fn unlock_sudo_and_admin_each_follow_what_the_phone_allows() {
    // What the phone offers, what is on, the switch, and what pressing it does.
    let cases: [(bool, bool, &str, &str); 7] = [
        (false, false, "unlock-switch", "Turn on Unlock this computer for this Mac on your phone first"),
        (false, false, "sudo-switch", "Turn on Approve admin commands for this Mac on your phone first"),
        (true, false, "admin-switch", "Set up Unlock this Mac with my phone first"),
        (true, false, "sudo-switch", "SudoInstall"),
        (true, true, "sudo-switch", "SudoUninstall"),
        (true, true, "admin-switch", "AuthUninstall"),
        (true, true, "unlock-switch", "UnlockForget"),
    ];
    for (offers, on, key, then) in cases {
        let (mut live, _) = tall(mac().snap(move |snap| {
            let unlock = &mut snap.unlock;
            (unlock.phone_offers_unlock, unlock.phone_offers_sudo) = (offers, offers);
            (unlock.unlock_on, unlock.sudo_on, unlock.auth_on) = (on, on, on);
        }));
        live.press(key);
        assert!(live.shows(then) || live.host.did(then).len() == 1, "{key}: {then}");
    }
}

#[test]
fn a_screen_reader_finds_names_for_everything() {
    for (what, stage) in [("Linux", settings()), ("Mac", mac()), ("no phone", settings().no_phone())] {
        let (mut live, _) = tall(stage);
        let issues = live.a11y_audit();
        assert!(issues.is_empty(), "{what}: {issues:#?}");
        for open in ["deep-apps", "deep-sites", "connect-agent", "add-phone"] {
            live.press(open);
            let issues = live.a11y_audit();
            assert!(issues.is_empty(), "{what}, {open}: {issues:#?}");
            press_keys(&mut live, Key::Escape, Mods::default());
            live.wait(Duration::from_millis(100));
        }
    }
}
