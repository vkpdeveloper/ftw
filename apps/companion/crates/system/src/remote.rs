//! The phone remote (`remote` in docs/companion-protocol-remote.md): media keys, volume, lock and presentation keys,
//! each a fixed command per system. This file is the mapping; [`run`] does it.

use calm_types::bridge::OsName;
use calm_types::protocol::RemoteAction;
use serde::Serialize;
use serde_json::Value;

mod run;

pub use run::Remote;

/// One way to do an action.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Step {
    /// `access`: macOS needs CalmOS allowed under Accessibility for it.
    Exec { argv: Vec<String>, access: bool },
    /// A Windows virtual-key code pressed through the key helper.
    Key(u8),
    /// Linux without playerctl: the first MPRIS player on the session bus.
    Mpris(&'static str),
}

fn exec(argv: &[&str]) -> Step {
    Step::Exec { argv: argv.iter().map(|a| (*a).to_owned()).collect(), access: false }
}

/// What this computer has to do it with.
#[derive(Clone, Debug, Default)]
pub struct Tools {
    found: Vec<&'static str>,
    pub wayland: bool,
}

const TOOLS: [&str; 10] =
    ["playerctl", "dbus-send", "wpctl", "pactl", "loginctl", "xdg-screensaver", "wtype", "xdotool", "bluetoothctl", "busctl"];

impl Tools {
    pub fn new(found: &[&'static str], wayland: bool) -> Self {
        Self { found: found.to_vec(), wayland }
    }

    /// Looks for them on PATH, once per run.
    pub fn find() -> Self {
        let path = std::env::var_os("PATH").unwrap_or_default();
        let has = |name: &&str| std::env::split_paths(&path).any(|dir| !dir.as_os_str().is_empty() && runnable(&dir.join(name)));
        let set = |name| std::env::var(name).is_ok_and(|v| !v.is_empty());
        Self {
            found: TOOLS.into_iter().filter(has).collect(),
            wayland: std::env::var("XDG_SESSION_TYPE").is_ok_and(|v| v == "wayland") || set("WAYLAND_DISPLAY"),
        }
    }

    pub fn has(&self, name: &str) -> bool {
        self.found.contains(&name)
    }
}

fn runnable(path: &std::path::Path) -> bool {
    let Ok(meta) = path.metadata() else { return false };
    #[cfg(unix)]
    let runs = std::os::unix::fs::PermissionsExt::mode(&meta.permissions()) & 0o111 != 0;
    #[cfg(not(unix))]
    let runs = true;
    meta.is_file() && runs
}

/// How much one tap changes the volume, in percent.
const STEP: u32 = 6;

/// A level the phone sent, as a whole number from 0 to 100 before it reaches a command.
fn clamp_level(level: &Value) -> Option<u8> {
    let level = level.as_f64().or_else(|| level.as_str()?.trim().parse().ok()).filter(|n| n.is_finite())?;
    Some(level.round().clamp(0.0, 100.0) as u8)
}

/// Ways to do `action` on `os`, best first. Empty when this computer cannot do it.
pub fn plan(os: OsName, action: RemoteAction, tools: &Tools, level: &Value) -> Vec<Step> {
    match os {
        OsName::Darwin => plan_mac(action, level),
        OsName::Win32 => plan_windows(action),
        OsName::Linux => plan_linux(action, tools, level),
    }
}

/// JavaScript for Automation that presses one media key (an NX_KEYTYPE code) the way the keyboard's own keys do.
fn mac_media(code: u8) -> Step {
    let script = include_str!("../scripts/media-mac.js").replace("@KEY@", &code.to_string());
    Step::Exec { argv: ["osascript", "-l", "JavaScript", "-e", &script].map(String::from).into(), access: true }
}

fn plan_mac(action: RemoteAction, level: &Value) -> Vec<Step> {
    use RemoteAction::*;
    let osa = |script: &str| exec(&["osascript", "-e", script]);
    let pressed = |script: &str| Step::Exec { argv: ["osascript", "-e", script].map(String::from).into(), access: true };
    let key = |code: u8| pressed(&format!(r#"tell application "System Events" to key code {code}"#));
    let volume = "(output volume of (get volume settings))";
    match action {
        PlayPause => vec![mac_media(16)],
        Next => vec![mac_media(17)],
        Prev => vec![mac_media(18)],
        VolumeUp => vec![osa(&format!("set volume output volume ({volume} + {STEP}) without output muted"))],
        VolumeDown => vec![osa(&format!("set volume output volume ({volume} - {STEP})"))],
        Mute => vec![osa("set volume output muted (not (output muted of (get volume settings)))")],
        VolumeSet => clamp_level(level).map(|value| osa(&format!("set volume output volume {value}"))).into_iter().collect(),
        // At once through the login framework, as the menu bar's Lock Screen does; else its shortcut.
        Lock => vec![
            exec(&["osascript", "-l", "JavaScript", "-e", include_str!("../scripts/lock-mac.js")]),
            pressed(r#"tell application "System Events" to keystroke "q" using {control down, command down}"#),
        ],
        SlideNext => vec![key(121)],
        SlidePrev => vec![key(116)],
        // No one key starts a show in every Mac app.
        SlidesStart => vec![],
        SlidesEnd => vec![key(53)],
    }
}

fn plan_windows(action: RemoteAction) -> Vec<Step> {
    use RemoteAction::*;
    let key = match action {
        VolumeSet => return vec![],
        Lock => return vec![exec(&["rundll32.exe", "user32.dll,LockWorkStation"])],
        PlayPause => 0xb3,
        Next => 0xb0,
        Prev => 0xb1,
        VolumeUp => 0xaf,
        VolumeDown => 0xae,
        Mute => 0xad,
        SlideNext => 0x22,
        SlidePrev => 0x21,
        SlidesStart => 0x74,
        SlidesEnd => 0x1b,
    };
    vec![Step::Key(key)]
}

const SINK_WP: &str = "@DEFAULT_AUDIO_SINK@";
const SINK_PA: &str = "@DEFAULT_SINK@";

fn plan_linux(action: RemoteAction, tools: &Tools, level: &Value) -> Vec<Step> {
    use RemoteAction::*;
    let ways = |ways: &[&[&str]]| ways.iter().filter(|argv| tools.has(argv[0])).map(|argv| exec(argv)).collect::<Vec<_>>();
    let media = |verb, method| {
        let mut steps = ways(&[&["playerctl", verb]]);
        steps.extend(tools.has("dbus-send").then_some(Step::Mpris(method)));
        steps
    };
    let key = |name| if tools.wayland { ways(&[&["wtype", "-k", name]]) } else { ways(&[&["xdotool", "key", name]]) };
    match action {
        PlayPause => media("play-pause", "PlayPause"),
        Next => media("next", "Next"),
        Prev => media("previous", "Previous"),
        VolumeUp => ways(&[
            &["wpctl", "set-volume", "-l", "1.0", SINK_WP, &format!("{STEP}%+")],
            &["pactl", "set-sink-volume", SINK_PA, &format!("+{STEP}%")],
        ]),
        VolumeDown => {
            ways(&[&["wpctl", "set-volume", SINK_WP, &format!("{STEP}%-")], &["pactl", "set-sink-volume", SINK_PA, &format!("-{STEP}%")]])
        }
        Mute => ways(&[&["wpctl", "set-mute", SINK_WP, "toggle"], &["pactl", "set-sink-mute", SINK_PA, "toggle"]]),
        VolumeSet => clamp_level(level).map_or_else(Vec::new, |value| {
            let share = format!("{:.2}", f64::from(value) / 100.0);
            ways(&[&["wpctl", "set-volume", SINK_WP, &share], &["pactl", "set-sink-volume", SINK_PA, &format!("{value}%")]])
        }),
        Lock => ways(&[&["loginctl", "lock-session"], &["xdg-screensaver", "lock"]]),
        SlideNext => key("Next"),
        SlidePrev => key("Prior"),
        SlidesStart => key("F5"),
        SlidesEnd => key("Escape"),
    }
}

/// What to tell the phone when an action has no way on this computer.
pub fn missing_words(os: OsName, action: RemoteAction, tools: &Tools) -> &'static str {
    use RemoteAction::*;
    match (os, action) {
        (OsName::Darwin, SlidesStart) => "Start the show on the Mac itself",
        (OsName::Win32, VolumeSet) => "Windows can only step the volume up or down",
        (OsName::Darwin | OsName::Win32, _) => "Not on this computer",
        (OsName::Linux, PlayPause | Next | Prev) => "Install playerctl on this computer",
        (OsName::Linux, Lock) => "This computer has no loginctl or xdg-screensaver to lock it",
        (OsName::Linux, SlideNext | SlidePrev | SlidesStart | SlidesEnd) if tools.wayland => "Install wtype on this computer for slides",
        (OsName::Linux, SlideNext | SlidePrev | SlidesStart | SlidesEnd) => "Install xdotool on this computer for slides",
        (OsName::Linux, VolumeUp | VolumeDown | Mute | VolumeSet) => "Install PipeWire (wpctl) or PulseAudio (pactl) on this computer",
    }
}

/// Actions this computer can do with the tools it has.
pub fn available(os: OsName, tools: &Tools) -> Vec<RemoteAction> {
    RemoteAction::ALL.iter().copied().filter(|action| !plan(os, *action, tools, &50.into()).is_empty()).collect()
}

/// This computer's output volume, as far as it says. Whole numbers: the phone reads an integer.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize)]
pub struct Volume {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub volume: Option<u8>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub muted: Option<bool>,
}

/// The text after `label`, to the next character `keep` turns away.
fn after<'a>(text: &'a str, label: &str, keep: impl Fn(char) -> bool) -> Option<&'a str> {
    let rest = text.split_once(label)?.1.trim_start();
    let end = rest.find(|c| !keep(c)).unwrap_or(rest.len());
    Some(&rest[..end]).filter(|found| !found.is_empty())
}

fn percent(digits: &str) -> Option<u8> {
    digits.parse::<u32>().ok().map(|n| n.min(100) as u8)
}

/// "output volume:50, input volume:75, alert volume:100, output muted:false"
fn parse_mac_volume(text: &str) -> Volume {
    let volume = after(text, "output volume:", |c| c.is_ascii_digit()).and_then(percent);
    let muted = after(text, "output muted:", |c| c.is_ascii_alphabetic()).and_then(|word| word.parse().ok());
    Volume { volume, muted }
}

/// "Volume: 0.40" or "Volume: 0.40 [MUTED]"
fn parse_wpctl(text: &str) -> Volume {
    let level = after(text, "Volume:", |c| c.is_ascii_digit() || c == '.').and_then(|n| n.parse::<f64>().ok());
    match level {
        Some(level) => Volume { volume: Some((level * 100.0).round().min(100.0) as u8), muted: Some(text.contains("[MUTED]")) },
        None => Volume::default(),
    }
}

/// "Volume: front-left: 26214 /  40% / ..." and "Mute: no"
fn parse_pactl(volume: &str, mute: &str) -> Volume {
    let level = volume.split('/').find_map(|part| part.trim().strip_suffix('%')).and_then(percent);
    let muted = match after(mute, "Mute:", |c| c.is_ascii_alphabetic()) {
        Some("yes") => Some(true),
        Some("no") => Some(false),
        _ => None,
    };
    Volume { volume: level, muted }
}

/// The first MPRIS player name in `dbus-send ... ListNames` output.
fn first_mpris_player(names: &str) -> Option<&str> {
    names.split('"').find(|name| name.strip_prefix("org.mpris.MediaPlayer2.").is_some_and(|rest| !rest.is_empty()))
}

#[cfg(test)]
mod tests {
    use RemoteAction::*;
    use serde_json::json;

    use super::*;

    fn steps(os: OsName, action: RemoteAction, tools: &[&'static str], level: Value) -> Vec<String> {
        let steps = plan(os, action, &Tools::new(tools, false), &level);
        steps.into_iter().map(|s| if let Step::Exec { argv, .. } = s { argv.join(" ") } else { format!("{s:?}") }).collect()
    }

    #[test]
    fn windows_presses_the_media_and_volume_keys_and_locks_with_lockworkstation() {
        let one = |action| plan(OsName::Win32, action, &Tools::default(), &json!(50));
        for (action, key) in [
            (PlayPause, 0xb3),
            (Next, 0xb0),
            (Prev, 0xb1),
            (VolumeUp, 0xaf),
            (VolumeDown, 0xae),
            (Mute, 0xad),
            (SlideNext, 0x22),
            (SlidePrev, 0x21),
            (SlidesStart, 0x74),
            (SlidesEnd, 0x1b),
        ] {
            assert_eq!(one(action), [Step::Key(key)]);
        }
        assert_eq!(steps(OsName::Win32, Lock, &[], Value::Null), ["rundll32.exe user32.dll,LockWorkStation"]);
        assert_eq!(one(VolumeSet), []);
    }

    #[test]
    fn linux_prefers_playerctl_and_wpctl_then_falls_back() {
        let all = ["playerctl", "dbus-send", "wpctl", "pactl", "loginctl", "xdotool"];
        let linux = |action| steps(OsName::Linux, action, &all, Value::Null);
        assert_eq!(linux(PlayPause), ["playerctl play-pause", r#"Mpris("PlayPause")"#]);
        assert_eq!(linux(VolumeUp), ["wpctl set-volume -l 1.0 @DEFAULT_AUDIO_SINK@ 6%+", "pactl set-sink-volume @DEFAULT_SINK@ +6%"]);
        assert_eq!(linux(VolumeDown), ["wpctl set-volume @DEFAULT_AUDIO_SINK@ 6%-", "pactl set-sink-volume @DEFAULT_SINK@ -6%"]);
        assert_eq!(linux(Mute), ["wpctl set-mute @DEFAULT_AUDIO_SINK@ toggle", "pactl set-sink-mute @DEFAULT_SINK@ toggle"]);
        assert_eq!(linux(Lock), ["loginctl lock-session"]);
        assert_eq!(linux(SlidePrev), ["xdotool key Prior"]);
        let wayland = |tools: &[&'static str]| plan(OsName::Linux, SlideNext, &Tools::new(tools, true), &Value::Null);
        assert_eq!(wayland(&["wtype", "xdotool"]), [exec(&["wtype", "-k", "Next"])]);
        assert_eq!(wayland(&["xdotool"]), []);
        assert_eq!(missing_words(OsName::Linux, SlideNext, &Tools::new(&[], true)), "Install wtype on this computer for slides");
    }

    #[test]
    fn a_volume_level_from_the_phone_is_a_whole_number_before_it_reaches_a_command() {
        let linux = |level| steps(OsName::Linux, VolumeSet, &["wpctl"], level);
        assert_eq!(linux(json!(42.6)), ["wpctl set-volume @DEFAULT_AUDIO_SINK@ 0.43"]);
        assert_eq!(linux(json!(900)), ["wpctl set-volume @DEFAULT_AUDIO_SINK@ 1.00"]);
        assert_eq!(linux(Value::Null), [""; 0]);
        let mac = |level| steps(OsName::Darwin, VolumeSet, &[], level);
        assert_eq!(mac(json!("-5")), ["osascript -e set volume output volume 0"]);
        for bad in [json!(r#"1; do shell script "x""#), json!("inf"), json!("NaN"), json!([1]), json!({})] {
            assert_eq!(mac(bad), [""; 0]);
        }
    }

    #[test]
    fn macos_needs_accessibility_only_for_pressed_keys() {
        let access = |action| {
            let steps = plan(OsName::Darwin, action, &Tools::default(), &json!(1));
            steps.iter().map(|s| matches!(s, Step::Exec { access: true, .. })).collect::<Vec<_>>()
        };
        assert_eq!(access(PlayPause), [true]);
        assert_eq!(access(VolumeUp), [false]);
        assert_eq!(access(Lock), [false, true]);
        assert_eq!(access(SlidesStart), [false; 0]);
        assert!(steps(OsName::Darwin, Next, &[], Value::Null)[0].contains("(17 << 16)"));
        assert_eq!(
            steps(OsName::Darwin, VolumeUp, &[], Value::Null),
            ["osascript -e set volume output volume ((output volume of (get volume settings)) + 6) without output muted"]
        );
        assert!(!available(OsName::Darwin, &Tools::default()).contains(&SlidesStart));
        assert!(!available(OsName::Win32, &Tools::default()).contains(&VolumeSet));
    }

    #[test]
    fn volumes_read_from_each_tool() {
        let v = |volume, muted| Volume { volume, muted };
        assert_eq!(parse_mac_volume("output volume:50, input volume:75, alert volume:100, output muted:false"), v(Some(50), Some(false)));
        assert_eq!(
            parse_mac_volume("output volume:missing value, input volume:75, alert volume:100, output muted:missing value"),
            Volume::default()
        );
        assert_eq!(parse_wpctl("Volume: 0.40 [MUTED]\n"), v(Some(40), Some(true)));
        assert_eq!(parse_wpctl("Volume: 1.20"), v(Some(100), Some(false)));
        assert_eq!(parse_wpctl("no sink"), Volume::default());
        let pactl = "Volume: front-left: 26214 /  40% / -23.88 dB,   front-right: 26214 /  40% / -23.88 dB";
        assert_eq!(parse_pactl(pactl, "Mute: no"), v(Some(40), Some(false)));
        assert_eq!(json!(v(Some(40), None)), json!({ "volume": 40 }));
    }

    #[test]
    fn the_mpris_player_comes_from_the_bus_list() {
        let names = "array [\n string \"org.freedesktop.DBus\"\n string \"org.mpris.MediaPlayer2.spotify\"\n]";
        assert_eq!(first_mpris_player(names), Some("org.mpris.MediaPlayer2.spotify"));
        assert_eq!(first_mpris_player("array [ string \"org.freedesktop.DBus\" ]"), None);
    }
}
