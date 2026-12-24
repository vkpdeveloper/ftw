//! How accelerators compare, and who holds one.

use calm_logic_host::hotkeys::*;
use calm_logic_host::plist::parse_plist_xml;
use calm_logic_host::settings::defaults_for;
use calm_logic_host::shortcuts::*;
use calm_logic_host::skhd::parse_skhd;
use calm_types::Settings;
use calm_types::bridge::OsName::{self, Darwin, Linux, Win32};
use calm_types::bridge::ShortcutId::{self, *};

const EVERY: [OsName; 3] = [Darwin, Win32, Linux];

fn settings(ask: &str, extras: &[(ShortcutId, &str)]) -> Settings {
    let shortcuts = extras.iter().map(|(id, key)| (*id, (*key).to_owned())).collect();
    Settings { shortcut: ask.into(), shortcuts, ..defaults_for(Linux, String::new()) }
}

#[test]
fn accelerators_compare_however_they_are_spelled() {
    for (a, b, os, same) in [
        ("CommandOrControl+Shift+Space", "Shift+Command+Space", Darwin, true),
        ("CmdOrCtrl+Shift+Space", "Cmd+Shift+space", Darwin, true),
        ("CommandOrControl+Shift+Space", "Control+Shift+Space", Darwin, false),
        ("CommandOrControl+Shift+Space", "Ctrl+Shift+Space", Win32, true),
        ("CommandOrControl+Shift+Space", "Ctrl+Shift+Space", Linux, true),
        ("Option+Command+P", "command+alt+p", Darwin, true),
        ("Super+L", "Command+L", Darwin, true),
        ("Super+L", "Control+L", Win32, false),
        ("Ctrl+Return", "Ctrl+Enter", Linux, true),
        ("Ctrl+Esc", "Ctrl+Escape", Linux, true),
        ("Ctrl+Plus", "Ctrl++", Linux, true),
        ("", "", Darwin, false),
    ] {
        assert_eq!(same_shortcut(a, b, os), same, "{a} / {b}");
    }
    for (text, os, want) in [
        ("Shift+Alt+Control+Command+P", Darwin, Some("cmd+ctrl+alt+shift+p")),
        ("CommandOrControl+Control+Alt+P", Darwin, Some("cmd+ctrl+alt+p")),
        ("CommandOrControl+Control+Alt+P", Linux, Some("ctrl+alt+p")),
        ("Super+L", Win32, Some("super+l")),
        ("Meta+L", Linux, Some("super+l")),
        ("Ctrl++", Linux, Some("ctrl++")),
        ("", Darwin, None),
        ("Command+", Darwin, None),
        ("Hyper+K", Darwin, None),
        ("Command+Shift", Darwin, None),
    ] {
        assert_eq!(normalize_accelerator(text, os).as_deref(), want, "{text}");
    }
}

#[test]
fn no_modifier_or_only_shift_is_unsafe_but_function_keys_may_stand_alone() {
    for (text, not_safe) in [
        ("K", true),
        ("Shift+K", true),
        ("Shift+5", true),
        ("Shift+Space", true),
        ("F5", false),
        ("Shift+F12", false),
        ("Alt+K", false),
        ("CommandOrControl+K", false),
    ] {
        for os in EVERY {
            assert_eq!(unsafe_shortcut(text, os), not_safe, "{text}");
        }
    }
}

#[test]
fn a_missing_shortcut_means_its_default_and_an_empty_one_means_off() {
    let set = settings("Alt+Space", &[(FindPhone, "Alt+F"), (Dnd, "")]);
    assert_eq!(configured_shortcut(&set, Ask, Darwin), "Alt+Space");
    assert_eq!(configured_shortcut(&set, FindPhone, Darwin), "Alt+F");
    assert_eq!(configured_shortcut(&set, Dnd, Darwin), "");
    assert_eq!(configured_shortcut(&set, CopyCode, Darwin), "CommandOrControl+Control+Alt+C");
    assert_eq!(configured_shortcut(&set, CopyCode, Win32), "CommandOrControl+Alt+Shift+C");
    assert_eq!(configured_shortcut(&set, Reply, Linux), "");
    assert!(is_default_shortcut(&set, ShowScreen));
    assert!(!is_default_shortcut(&set, Dnd) && !is_default_shortcut(&set, Ask));
}

#[test]
fn a_shortcut_is_at_its_default_until_changed() {
    for (ask, extras, id, os, want) in [
        (ASK_DEFAULT, vec![], Ask, Darwin, true),
        ("Shift+Command+Space", vec![], Ask, Darwin, true),
        ("Alt+Space", vec![], Ask, Darwin, false),
        (ASK_DEFAULT, vec![], ShowScreen, Linux, true),
        (ASK_DEFAULT, vec![(ShowScreen, "")], ShowScreen, Linux, false),
        (ASK_DEFAULT, vec![(FindPhone, "")], FindPhone, Linux, true),
        (ASK_DEFAULT, vec![(FindPhone, "Alt+F")], FindPhone, Linux, false),
    ] {
        assert_eq!(at_default(&settings(ask, &extras), id, os), want, "{ask} {extras:?}");
    }
}

fn system() -> Elsewhere {
    Elsewhere { system: system_shortcuts(None), skhd: vec![] }
}

fn holder(id: ShortcutId, accelerator: &str, os: OsName, own: &OwnShortcuts, elsewhere: &Elsewhere) -> Option<Holder> {
    find_holder(&ShortcutOwner::Action(id), accelerator, os, own, &[], elsewhere)
}

#[test]
fn the_defaults_are_clear_of_the_system_the_reserved_list_and_each_other() {
    for os in EVERY {
        let own: OwnShortcuts = [Ask, ShowScreen, CopyCode].map(|id| (id, default_shortcut(id, os).to_owned())).into();
        for (id, accelerator) in &own {
            assert_eq!(holder(*id, accelerator, os, &own, &system()), None);
        }
        for (accelerator, _) in reserved(os) {
            assert!(normalize_accelerator(accelerator, os).is_some(), "{accelerator}");
        }
    }
}

#[test]
fn who_holds_a_shortcut() {
    let own: OwnShortcuts =
        [(Ask, ASK_DEFAULT.to_owned()), (ShowScreen, "CommandOrControl+Control+Alt+P".into()), (FindPhone, String::new())].into();
    let path = "~/.config/skhd/skhdrc".to_owned();
    let skhd = vec![SkhdConfig { path: path.clone(), bindings: parse_skhd("alt - h : x\nctrl + alt - f : y\n") }];
    let mac = Elsewhere { skhd, ..system() };
    let named = |name: &str| Some(Holder::System(name.into()));
    for (id, accelerator, want) in [
        (FindPhone, "Shift+F", Some(Holder::Unsafe)),
        (FindPhone, "Nope+F", Some(Holder::Unreadable)),
        (FindPhone, "Shift+Command+Space", Some(Holder::Calmos(Ask))),
        (Ask, ASK_DEFAULT, None),
        (Dnd, "Control+Alt+Command+P", Some(Holder::Calmos(ShowScreen))),
        (FindPhone, "Command+Space", named("Spotlight search")),
        (FindPhone, "CommandOrControl+Tab", named("The app switcher")),
        (FindPhone, "Command+Control+Q", named("Lock screen")),
        (FindPhone, "Option+H", Some(Holder::Skhd { path: path.clone(), line: 1, mode: None })),
        (FindPhone, "Control+Alt+F", Some(Holder::Skhd { path: path.clone(), line: 2, mode: None })),
        (FindPhone, "Command+Control+Alt+F", None),
    ] {
        assert_eq!(holder(id, accelerator, Darwin, &own, &mac), want, "{accelerator}");
    }
    for (os, accelerator, want) in [
        (Win32, "Super+L", named("Lock screen")),
        (Win32, "Win+L", Some(Holder::Unreadable)),
        (Win32, "Ctrl+Shift+Esc", named("Task Manager")),
        (Win32, "Ctrl+Shift+Space", Some(Holder::Calmos(Ask))),
        (Win32, "Command+Space", None),
        (Linux, "CommandOrControl+Alt+T", named("Open a terminal")),
        (Linux, "Alt+F2", named("Run a command")),
    ] {
        assert_eq!(holder(FindPhone, accelerator, os, &own, &system()), want, "{accelerator}");
    }
}

#[test]
fn a_bar_row_holds_its_key_against_everything_but_itself() {
    let bar = [BarShortcut { id: "app:x".into(), title: "Open X".into(), accelerator: "Alt+X".into() }];
    let ask = |owner| find_holder(&owner, "Alt+X", Linux, &OwnShortcuts::new(), &bar, &Elsewhere::default());
    assert_eq!(ask(ShortcutOwner::Action(FindPhone)), Some(Holder::Bar("Open X".into())));
    assert_eq!(ask(ShortcutOwner::Bar("app:x".into())), None);
}

#[test]
fn refusals_read_as_plain_sentences() {
    let skhd = |mode: Option<&str>| Holder::Skhd { path: "~/.skhdrc".into(), line: 3, mode: mode.map(Into::into) };
    for (held, want) in [
        (Holder::System("Spotlight search".into()), "Spotlight search already uses this"),
        (Holder::Calmos(Dnd), "Do not disturb already uses this"),
        (Holder::Taken, "Another app is already using this"),
        (skhd(None), "Your skhd config uses this (~/.skhdrc, line 3)"),
        (skhd(Some("resize")), "Your skhd config uses this in its resize mode (~/.skhdrc, line 3)"),
        (Holder::Unsafe, "Use Command, Control or Option with it"),
    ] {
        assert_eq!(refusal(&held, Darwin), want);
    }
}

#[test]
fn macos_hotkeys_become_accelerators() {
    for (ascii, keycode, mask, want) in [
        (32, 49, 1_048_576, Some("Command+Space")),
        (32, 49, 1_572_864, Some("Command+Alt+Space")),
        (51, 20, 1_441_792, Some("Command+Control+Shift+3")),
        (65535, 126, 0x84_0000, Some("Control+Up")),
        (65535, 103, 0x80_0000, Some("F11")),
        (96, 50, 0x10_0000, Some("Command+`")),
        // An unknown key code falls back to its character, else nothing.
        (107, 9999, 0x10_0000, Some("Command+K")),
        (65535, 9999, 0x10_0000, None),
    ] {
        assert_eq!(mac_accelerator(ascii, keycode, mask).as_deref(), want);
    }
}

fn entry(id: u32, enabled: &str, params: Option<[u32; 3]>) -> String {
    let value = params.map(|p| {
        let numbers: String = p.iter().map(|n| format!("<integer>{n}</integer>")).collect();
        format!("<key>value</key><dict><key>parameters</key><array>{numbers}</array>\n<key>type</key><string>standard</string></dict>")
    });
    format!("<key>{id}</key>\n<dict><key>enabled</key>{enabled}{}</dict>\n", value.unwrap_or_default())
}

fn plist() -> String {
    let entries = [
        entry(64, "<false/>", Some([32, 49, 1_048_576])),
        entry(65, "<true/>", Some([112, 35, 1_835_008])),
        entry(118, "<integer>1</integer>", Some([65535, 18, 262_144])),
        entry(175, "<true/>", None),
        entry(999, "<true/>", Some([65535, 35, 1_179_648])),
        entry(28, "<false/>", None),
    ]
    .concat();
    format!(
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n\
         <plist version=\"1.0\">\n<dict><!-- note --><key>AppleSymbolicHotKeys</key><dict>{entries}</dict>\
         <key>Note</key><string>a &amp; b &lt;c&gt; &#x41;&nope;</string><key>Empty</key><dict/><key>Ratio</key><real>1.5</real></dict>\n</plist>\n"
    )
}

#[test]
fn property_lists_read_back_as_plain_values() {
    let list = parse_plist_xml(&plist()).unwrap();
    assert_eq!(list["Note"], "a & b <c> A&nope;");
    assert_eq!(list["Empty"], serde_json::json!({}));
    assert_eq!(list["Ratio"], 1.5);
    let keys = &list["AppleSymbolicHotKeys"];
    assert_eq!(keys["64"]["enabled"], false);
    assert_eq!(keys["65"]["value"]["parameters"], serde_json::json!([112, 35, 1_835_008]));
    for broken in ["<plist><dict><key>a</key>", "<plist><dict><integer>1</integer></dict></plist>", "<plist><array></dict></plist>"] {
        assert!(parse_plist_xml(broken).is_err(), "{broken}");
    }
}

#[test]
fn the_persons_list_decides_and_defaults_fill_the_rest() {
    let list = parse_plist_xml(&plist()).unwrap();
    let found = system_shortcuts(Some(&list));
    let name = |accelerator: &str| found.iter().find(|s| same_shortcut(&s.accelerator, accelerator, Darwin)).map(|s| s.name.as_str());
    for (accelerator, want) in [
        ("Command+Control+Alt+P", Some("Finder search window")),
        ("Control+1", Some("Switch to Desktop 1")),
        // Switched off, so free.
        ("Command+Space", None),
        ("Command+Shift+3", None),
        // Not mentioned, so as macOS ships them.
        ("Command+Shift+4", Some("Save picture of selected area as a file")),
        ("Command+Shift+5", Some("Screenshot and recording options")),
        ("Control+Up", Some("Mission Control")),
        ("Command+`", Some("Move focus to the next window")),
        ("Command+Shift+P", Some("A macOS system shortcut")),
    ] {
        assert_eq!(name(accelerator), want, "{accelerator}");
    }
    assert!(found.iter().all(|s| s.name != "Turn Do Not Disturb on or off"));
    let odd = serde_json::json!({ "AppleSymbolicHotKeys": "nope" });
    assert_eq!(system_shortcuts(Some(&odd)), system_shortcuts(None));
}
