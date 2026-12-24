//! The rows that come from the phone's data and this app: commands, phone actions, inline answers,
//! apps, pages, notes, tasks and chats. The index is built from these when the data changes, off the
//! keystroke path.

use calm_types::Millis;
use calm_types::bar::{BarAction, BarData};
use calm_types::bridge::{OsName, View};
use calm_types::protocol::*;

use crate::here::Here;
use crate::row::{Enter, Glyph, PaletteRow, RowAction, RowIcon, RowKind, Tab};
use crate::textmatch::clip;
use crate::words::{alarm_when, as_of, first_line, join, minutes_text, some_text};

const MINUTE: i64 = 60_000;
/// A sign-in code can be copied this long after it came.
pub const CODE_FRESH_MS: i64 = 10 * MINUTE;

/// Whether the phone lists `feature`; with none paired, nothing does.
pub fn lists(data: &BarData, feature: Feature) -> bool {
    data.phone.as_ref().is_some_and(|p| p.features.contains(&feature))
}

pub(crate) fn act(label: &'static str, action: BarAction) -> RowAction {
    RowAction { label, action }
}

pub(crate) fn copy(label: &'static str, text: &str) -> RowAction {
    act(label, BarAction::Copy { text: text.to_owned() })
}

fn command(
    id: impl Into<String>,
    title: impl Into<String>,
    keywords: &str,
    glyph: Glyph,
    label: &'static str,
    action: BarAction,
) -> PaletteRow {
    let title = title.into();
    PaletteRow {
        keywords: Some(keywords.to_owned()),
        on_phone: true,
        fill: Some(title.clone()),
        enter: Enter::Run(act(label, action)),
        ..PaletteRow::new(id, RowKind::Command, title, glyph)
    }
}

/// An answer on the row itself; Enter copies `value` unless the caller says otherwise.
fn answer(id: &str, title: String, detail: String, keywords: &str, glyph: Glyph, value: String) -> PaletteRow {
    PaletteRow {
        detail: some_text(detail),
        keywords: Some(keywords.to_owned()),
        enter: Enter::Run(copy("Copy", &value)),
        value: Some(value),
        ..PaletteRow::new(id, RowKind::Answer, title, glyph)
    }
}

/// "as of 12 min ago" while the phone is away; nothing while it is here.
fn stale(data: &BarData, at: Millis, now: Millis) -> Option<String> {
    (!data.phone.as_ref().is_some_and(|p| p.connected)).then(|| as_of(at, now))
}

fn phone_name(data: &BarData) -> Option<String> {
    data.phone.as_ref().map(|p| p.name.clone())
}

/// The sign-in code, while it is fresh.
pub(crate) fn fresh_code(data: &BarData, now: Millis) -> Option<&Otp> {
    data.otp.as_ref().filter(|otp| now - otp.time < CODE_FRESH_MS)
}

/// The rows that don't need a person's name, in the order that breaks ties.
pub(crate) fn fixed_rows(data: &BarData, here: &Here, now: Millis) -> Vec<PaletteRow> {
    let mut out = command_rows(data, here, now);
    out.extend(app_rows(data));
    out.extend(page_rows(data));
    out
}

/// Phone actions, inline answers and moves between the two devices.
fn command_rows(data: &BarData, here: &Here, now: Millis) -> Vec<PaletteRow> {
    let mut out = Vec::new();
    let has = |feature| lists(data, feature);
    if has(Feature::Device) {
        device_rows(data, now, &mut out);
        if has(Feature::Launcher) {
            out.push(command("cmd:volume:up", "Volume up", "louder sound media", Glyph::Volume, "Up", BarAction::Volume { step: 1 }));
            out.push(command(
                "cmd:volume:down",
                "Volume down",
                "quieter softer sound media",
                Glyph::Volume,
                "Down",
                BarAction::Volume { step: -1 },
            ));
        }
    }
    phone_action_rows(data, here, now, &mut out);
    if has(Feature::Deep) {
        match data.deep.as_ref().filter(|d| d.active) {
            Some(deep) => {
                let left = deep.ends_at.filter(|at| *at != 0).map(|at| ((at - now) as f64 / MINUTE as f64).ceil().max(0.0));
                out.push(PaletteRow {
                    detail: some_text(join([left.map(|m| format!("{} left", minutes_text(m))), deep.goal.clone()])),
                    ..command("cmd:deepEnd", "End deep mode", "deep focus stop finish", Glyph::Deep, "End", BarAction::DeepEnd)
                });
            }
            None => out.extend([25, 50, 90].map(|minutes| PaletteRow {
                fill: Some(format!("deep {minutes} ")),
                ..command(
                    format!("cmd:deep:{minutes}"),
                    format!("Deep mode {minutes} min"),
                    "deep focus start",
                    Glyph::Deep,
                    "Start",
                    BarAction::DeepStart { minutes, goal: None },
                )
            })),
        }
    }
    if has(Feature::Camera) {
        let camera = |mode| BarAction::Camera { mode };
        out.push(command("cmd:photo", "Take a photo", "camera picture snap shot", Glyph::Camera, "Take", camera(ShotMode::Photo)));
        out.push(command("cmd:scan", "Scan a document", "camera paper page receipt", Glyph::Scan, "Scan", camera(ShotMode::Document)));
    }
    if has(Feature::Media) {
        media_rows(data, now, &mut out);
    }
    if let Some(profile) = data.profile.as_ref().filter(|_| has(Feature::Profiles)) {
        out.extend(profile.profiles.iter().map(|p| PaletteRow {
            detail: (p.id == profile.id).then(|| "Now".to_owned()),
            fill: Some(format!("profile {}", p.name)),
            ..command(
                format!("cmd:profile:{}", p.id),
                format!("Profile {}", p.name),
                "switch mode",
                Glyph::Profile,
                "Switch",
                BarAction::Profile { id: p.id.clone() },
            )
        }));
    }
    if has(Feature::Screen) {
        out.push(command("cmd:mirror", "Show phone screen", "mirror screen view cast", Glyph::Screen, "Show", BarAction::Mirror));
    }
    if data.phone.is_some() {
        out.push(command(
            "cmd:sendClipboard",
            "Send clipboard to phone",
            "paste copy share",
            Glyph::Clipboard,
            "Send",
            BarAction::SendClipboard,
        ));
    }
    if has(Feature::Files) && data.os == OsName::Darwin {
        out.push(command(
            "cmd:sendFinder",
            "Send Finder selection to phone",
            "file files share selected",
            Glyph::File,
            "Send",
            BarAction::SendFinder,
        ));
    }
    if has(Feature::Links) {
        out.push(command("cmd:clipLink", "Open clipboard link on phone", "url web browser", Glyph::Link, "Open", BarAction::ClipLink));
    }
    if has(Feature::Otp) || data.otp.is_some() {
        let code = fresh_code(data, now);
        let title = code.map_or("Copy last code".to_owned(), |c| format!("Copy code {}", c.code));
        out.push(PaletteRow {
            detail: code.map(|c| format!("From {}", c.app_name)),
            on_phone: false,
            ..command("cmd:copyCode", title, "otp sign in code verification", Glyph::Code, "Copy", BarAction::CopyCode)
        });
    }
    if has(Feature::Photos) {
        out.push(PaletteRow {
            detail: data.last_photo.as_ref().map(|p| here.locale.day_time(here.wall(p.time))),
            ..command(
                "cmd:lastPhoto",
                "Last photo to this computer",
                "latest picture download save",
                Glyph::Photo,
                "Get",
                BarAction::LastPhoto,
            )
        });
    }
    if let Some(time) = data.screen_time.as_ref().filter(|_| has(Feature::Screentime)) {
        let value = minutes_text(time.minutes);
        let top = time.top.iter().map(|a| format!("{} {}", a.label, minutes_text(a.minutes))).collect::<Vec<_>>().join(", ");
        out.push(PaletteRow {
            enter: Enter::Run(act("Open", BarAction::View { view: View::Time })),
            ..answer(
                "answer:screentime",
                format!("Screen time today {value}"),
                join([Some(top), stale(data, time.at, now)]),
                "screen time usage phone today",
                Glyph::Time,
                value,
            )
        });
    }
    if has(Feature::Notifications) {
        let texts = if has(Feature::Sms) { data.threads.iter().filter(|t| t.unread).count() } else { 0 };
        let texts = (texts > 0).then(|| if texts == 1 { "1 unread text".to_owned() } else { format!("{texts} unread texts") });
        let title = match data.notifications {
            0 => "No notifications".to_owned(),
            1 => "1 notification".to_owned(),
            n => format!("{n} notifications"),
        };
        out.push(PaletteRow {
            enter: Enter::Run(act("Open", BarAction::View { view: View::Notifications })),
            ..answer(
                "answer:unread",
                title,
                join([Some("In the shade".to_owned()), texts, stale(data, data.device_at, now)]),
                "unread notifications shade",
                Glyph::Notification,
                data.notifications.to_string(),
            )
        });
    }
    if let Some(call) = data.call.as_ref().filter(|c| c.state == CallPhase::Ringing && has(Feature::Calls)) {
        let who = [&call.name, &call.number].into_iter().flatten().find(|w| !w.is_empty()).map_or("Unknown", String::as_str);
        out.push(PaletteRow {
            alt: Some(act("Decline", BarAction::DeclineCall)),
            ..command("cmd:answer", format!("Answer call from {who}"), "call phone pick up", Glyph::Call, "Answer", BarAction::AnswerCall)
        });
    }
    out
}

fn device_rows(data: &BarData, now: Millis, out: &mut Vec<PaletteRow>) {
    out.push(if data.ringing {
        command("cmd:ring", "Stop ringing", "ring find phone locate stop", Glyph::Ring, "Stop", BarAction::Ring { on: false })
    } else {
        command("cmd:ring", "Ring my phone", "find locate lost where", Glyph::Ring, "Ring", BarAction::Ring { on: true })
    });
    let quiet = data.device.as_ref().is_some_and(|d| d.dnd);
    let (title, label) = if quiet { ("Do not disturb off", "Turn off") } else { ("Do not disturb on", "Turn on") };
    out.push(command("cmd:dnd", title, "dnd quiet focus silence", Glyph::Dnd, label, BarAction::Dnd { on: !quiet }));
    for (mode, title, keywords) in [
        (Ringer::Normal, "Ringer on", "ring sound loud normal ringer"),
        (Ringer::Vibrate, "Vibrate", "ringer buzz"),
        (Ringer::Silent, "Silent", "ringer mute quiet"),
    ] {
        out.push(PaletteRow {
            detail: data.device.as_ref().filter(|d| d.ringer == mode).map(|_| "Now".to_owned()),
            ..command(format!("cmd:ringer:{mode}"), title, keywords, Glyph::Ringer, "Set", BarAction::Ringer { mode })
        });
    }
    if let Some(device) = &data.device
        && let Some(battery) = device.battery
    {
        let value = format!("{battery}%{}", if device.charging { ", charging" } else { "" });
        out.push(answer(
            "answer:battery",
            format!("Battery {value}"),
            join([phone_name(data), stale(data, data.device_at, now)]),
            "battery charge power level",
            Glyph::Battery,
            value,
        ));
    }
}

fn media_rows(data: &BarData, now: Millis, out: &mut Vec<PaletteRow>) {
    let control = |action| BarAction::Media { action };
    let playing = data.media.as_ref().is_some_and(|m| m.playing);
    let (switch, toggle) = if playing { ("Pause", MediaAction::Pause) } else { ("Play", MediaAction::Play) };
    let song = data.media.as_ref().filter(|m| m.title.as_ref().is_some_and(|t| !t.is_empty()));
    let song = song.map(|m| (m, join([m.title.clone(), m.artist.clone()])));
    out.push(PaletteRow {
        detail: song.as_ref().map(|(_, name)| name.clone()),
        ..command("cmd:media:play", switch, "music media song resume stop", Glyph::Media, switch, control(toggle))
    });
    out.push(command("cmd:media:next", "Next track", "music media song skip", Glyph::Media, "Next", control(MediaAction::Next)));
    out.push(command("cmd:media:prev", "Previous track", "music media song back", Glyph::Media, "Back", control(MediaAction::Prev)));
    if let Some((media, name)) = song {
        out.push(PaletteRow {
            enter: Enter::Run(act(switch, control(toggle))),
            alt: Some(act("Next", control(MediaAction::Next))),
            ..answer(
                "answer:playing",
                format!("{}: {name}", if playing { "Playing" } else { "Paused" }),
                join([media.app_name.clone(), stale(data, data.media_at, now)]),
                "now playing music song media",
                Glyph::Media,
                name,
            )
        });
    }
}

/// The phone's panels and screens `system.run` opens.
const PANELS: [(SystemCommand, &str, &str, Glyph); 7] = [
    (SystemCommand::Notifications, "Notification shade", "notifications pull down status bar", Glyph::Notification),
    (SystemCommand::QuickSettings, "Quick settings", "toggles tiles shade", Glyph::Panel),
    (SystemCommand::Recents, "Recent apps", "recents overview switcher multitask", Glyph::Recents),
    (SystemCommand::WifiPanel, "Wi-Fi panel", "wifi wireless network", Glyph::Wifi),
    (SystemCommand::BluetoothPanel, "Bluetooth panel", "bt headphones earbuds pair", Glyph::Bluetooth),
    (SystemCommand::InternetPanel, "Internet panel", "mobile data network connectivity", Glyph::Internet),
    (SystemCommand::VolumePanel, "Volume panel", "sound sliders levels ringer", Glyph::Volume),
];

/// The phone's own commands (torch, lock, screenshot, panels), alarms and timers, and the glance's answers.
fn phone_action_rows(data: &BarData, here: &Here, now: Millis, out: &mut Vec<PaletteRow>) {
    let system = |command, mirror| BarAction::System { command, mirror };
    if lists(data, Feature::System) {
        let (title, label, run, now_text) = match data.torch {
            Some(true) => ("Torch off", "Turn off", SystemCommand::TorchOff, Some("On now")),
            Some(false) => ("Torch on", "Turn on", SystemCommand::TorchOn, Some("Off now")),
            None => ("Torch on or off", "Switch", SystemCommand::TorchToggle, None),
        };
        out.push(PaletteRow {
            detail: now_text.map(str::to_owned),
            ..command("cmd:torch", title, "torch flashlight flash light lamp", Glyph::Torch, label, system(run, None))
        });
        out.push(command("cmd:lock", "Lock phone", "lock screen sleep", Glyph::Lock, "Lock", system(SystemCommand::Lock, None)));
        let shot = system(SystemCommand::Screenshot, None);
        out.push(PaletteRow {
            detail: Some("Of the phone, to the clipboard here".to_owned()),
            ..command("cmd:screenshot", "Take a screenshot", "screenshot screen capture grab phone", Glyph::Screenshot, "Take", shot)
        });
        let mirror = lists(data, Feature::Screen);
        out.extend(PANELS.map(|(panel, title, keywords, glyph)| PaletteRow {
            alt: mirror.then(|| act("Open on phone only", system(panel, Some(false)))),
            ..command(format!("cmd:system:{panel}"), title, keywords, glyph, "Open", system(panel, Some(mirror)))
        }));
    }
    if lists(data, Feature::Clock) {
        // Typing the rest makes the row that sets it.
        let starts = |id: &str, title: &str, keywords: &str, glyph, fill: &str, detail: &str| PaletteRow {
            detail: Some(detail.to_owned()),
            keywords: Some(keywords.to_owned()),
            on_phone: true,
            fill: Some(fill.to_owned()),
            enter: Enter::Fill,
            ..PaletteRow::new(id, RowKind::Command, title, glyph)
        };
        let alarm = r#"Type "alarm 7am" or "alarm in 20 min""#;
        out.push(starts("cmd:alarm", "Set an alarm", "alarm clock wake", Glyph::Alarm, "alarm ", alarm));
        let timer = r#"Type "timer 10 min" or "timer 1h30 for pasta""#;
        out.push(starts("cmd:timer", "Start a timer", "timer countdown clock", Glyph::Timer, "timer ", timer));
    }
    let Some(glance) = data.glance.as_ref().filter(|_| lists(data, Feature::Glance)) else { return };
    let detail = join([phone_name(data), stale(data, glance.at, now)]);
    // An alarm time that has passed says nothing about the next one.
    match glance.next_alarm {
        Some(at) if at > now => {
            let when = alarm_when(at, now, here);
            out.push(answer("answer:alarm", format!("Next alarm {when}"), detail.clone(), "alarm next wake clock", Glyph::Alarm, when));
        }
        None => out.push(PaletteRow {
            enter: Enter::Fill,
            fill: Some("alarm ".to_owned()),
            value: None,
            ..answer("answer:alarm", "No alarm set".to_owned(), detail.clone(), "alarm next wake clock", Glyph::Alarm, String::new())
        }),
        Some(_) => {}
    }
    if let Some(steps) = glance.steps {
        let value = here.locale.integer(steps);
        out.push(answer("answer:steps", format!("Steps today {value}"), detail, "steps walk walking health today", Glyph::Steps, value));
    }
}

/// The phone's apps: Enter opens one with the phone screen, Alt+Enter on the phone only.
fn app_rows(data: &BarData) -> impl Iterator<Item = PaletteRow> {
    let mirror = lists(data, Feature::Screen);
    let apps = if lists(data, Feature::Apps) { data.apps.as_slice() } else { &[] };
    apps.iter().map(move |app| {
        let open = |mirror| BarAction::App { pkg: app.pkg.clone(), shortcut_id: None, mirror };
        PaletteRow {
            keywords: Some(app.pkg.split('.').skip(1).collect::<Vec<_>>().join(" ")),
            on_phone: true,
            icon: RowIcon::App { pkg: app.pkg.clone(), label: app.label.clone() },
            enter: Enter::Run(act("Open", open(mirror))),
            alt: mirror.then(|| act("Open on phone only", open(false))),
            tab: Some(Tab::App { pkg: app.pkg.clone(), label: app.label.clone() }),
            ..PaletteRow::new(format!("app:{}", app.pkg), RowKind::App, &app.label, Glyph::Phone)
        }
    })
}

/// This app's own pages, opened in the main window. These work without the phone.
const PAGES: [(View, &str, &str); 11] = [
    (View::Home, "Home", "calmos start"),
    (View::Notifications, "Notifications", "calmos history"),
    (View::Messages, "Messages", "calmos texts sms"),
    (View::Calls, "Calls", "calmos phone dial"),
    (View::Photos, "Photos", "calmos pictures gallery"),
    (View::Files, "Files", "calmos phone files"),
    (View::Apps, "Apps", "calmos"),
    (View::Lists, "Lists", "calmos tasks notes habits spends"),
    (View::Chats, "Chats", "calmos ponshi assistant"),
    (View::Time, "Screen time", "calmos usage"),
    (View::Settings, "Settings", "calmos preferences options"),
];

/// The phone's home screen pages, and CalmOS's own.
fn page_rows(data: &BarData) -> Vec<PaletteRow> {
    let screens = if lists(data, Feature::Launcher) { LauncherScreen::ALL } else { &[] };
    let phone = screens.iter().map(|screen| {
        let name = match screen {
            LauncherScreen::Notifications => "Notifications",
            LauncherScreen::Apps => "All apps",
            LauncherScreen::Search => "Search",
            LauncherScreen::Tasks => "Tasks",
            LauncherScreen::Settings => "Settings",
        };
        PaletteRow {
            keywords: Some("open phone launcher home screen".to_owned()),
            on_phone: true,
            enter: Enter::Run(act("Open", BarAction::Launcher { screen: *screen })),
            ..PaletteRow::new(format!("launcher:{screen}"), RowKind::Page, format!("{name} on phone"), Glyph::Phone)
        }
    });
    let own = PAGES.iter().map(|(view, title, keywords)| PaletteRow {
        detail: Some("CalmOS".to_owned()),
        keywords: Some((*keywords).to_owned()),
        enter: Enter::Run(act("Open", BarAction::View { view: *view })),
        ..PaletteRow::new(format!("page:{view}"), RowKind::Page, *title, Glyph::Page)
    });
    phone.chain(own).collect()
}

/// Notes, open tasks and Ponshi's chats, from the lists this computer keeps. These open in CalmOS.
pub(crate) fn item_rows(data: &BarData) -> impl Iterator<Item = PaletteRow> {
    let list = |kind| Enter::Run(act("Open", BarAction::List { kind }));
    let tasks = data.tasks.iter().filter(|t| !t.done && !t.text.trim().is_empty()).map(move |task| PaletteRow {
        detail: Some("Task".to_owned()),
        enter: list(SyncKind::Tasks),
        value: Some(task.text.clone()),
        ..PaletteRow::new(format!("task:{}", task.id), RowKind::Note, first_line(&task.text), Glyph::Task)
    });
    let notes = data.notes.iter().filter(|n| !n.text.trim().is_empty()).map(move |note| PaletteRow {
        detail: Some("Note".to_owned()),
        keywords: Some(clip(&note.text, 400).to_owned()),
        enter: list(SyncKind::Notes),
        value: Some(note.text.clone()),
        ..PaletteRow::new(format!("note:{}", note.id), RowKind::Note, first_line(&note.text), Glyph::Note)
    });
    let chats = data.chats.iter().map(|chat| PaletteRow {
        detail: Some("Chat with Ponshi".to_owned()),
        enter: Enter::Run(act("Open", BarAction::Chat { chat_id: Some(chat.id.clone()) })),
        ..PaletteRow::new(
            format!("chat:{}", chat.id),
            RowKind::Chat,
            if chat.title.is_empty() { "Untitled chat" } else { &chat.title },
            Glyph::Chat,
        )
    });
    tasks.chain(notes).chain(chats)
}
