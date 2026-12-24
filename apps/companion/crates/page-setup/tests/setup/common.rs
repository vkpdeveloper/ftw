//! A main window with these pages, over a host that answers what Settings reads.

use calm_page_setup::{OVERLAYS, PAGE};
use calm_types::action::Secret;
use calm_types::bridge::{
    AgentAppId, AgentAppState, CallAudioStatus, Check, InstallVia, MirrorPrefs, MirrorSize, NewAgent, OsName, Outcome, PhoneHeadsetStatus,
    PhoneMicStatus, Toggled,
};
use calm_types::{Action, View};
use calm_ui::shell::{PageSpec, Shell, main_view};
use calm_ui::testing::{Live, Stage};
use rune::clipboard::{MemoryClipboard, memory};

const HOME: PageSpec = PageSpec::new(View::Home, calm_page_setup::pairing);

pub const LINK: &str = "calmos://pair?host=192.168.1.20&port=47800&code=0123456789abcdef";
pub const PASSWORD: &str = "correct horse battery";

/// The main window on one of the two places these pages show in.
pub fn stage(view: View) -> Stage {
    stage_with(view, Some)
}

/// `first` hears each action before the usual answers, and gives back what it leaves to them.
pub fn stage_with(view: View, mut first: impl FnMut(Action) -> Option<Action> + Send + 'static) -> Stage {
    let stage = Stage::window(main_view).with(move |ui| {
        calm_page_setup::install(ui);
        let shell = OVERLAYS.into_iter().fold(Shell::new([HOME, PAGE]), Shell::overlay);
        ui.install(shell);
        ui.view = view;
    });
    stage.host.on(move |_, action| first(action).and_then(answer));
    stage
}

pub fn settings() -> Stage {
    stage(View::Settings)
}

pub fn settings_with(first: impl FnMut(Action) -> Option<Action> + Send + 'static) -> Stage {
    stage_with(View::Settings, first)
}

pub fn mac() -> Stage {
    settings().snap(|snap| snap.os = OsName::Darwin)
}

fn check(label: &str, ok: bool, detail: &str) -> Check {
    Check { label: label.into(), ok, detail: Some(detail.into()) }
}

fn done(message: &str) -> Outcome {
    Outcome { ok: true, message: message.into() }
}

pub fn prefs() -> MirrorPrefs {
    MirrorPrefs {
        on_top: true,
        all_desktops: false,
        size: MirrorSize::Medium,
        share: 0.5,
        framed: true,
        awake: false,
        sound: false,
        sound_level: 1.0,
        mute_phone: true,
        delay: false,
        low_latency: false,
        frame_rate60: false,
        thread_boost: false,
        thermal: false,
        protection_hint: true,
    }
}

pub fn mic() -> PhoneMicStatus {
    PhoneMicStatus {
        supported: true,
        ready: true,
        installed: false,
        can_install: true,
        reason: None,
        device: "CalmOS Phone Mic".into(),
        active: false,
        phone: None,
        hold: false,
        checks: vec![check("PipeWire", true, "It carries the sound")],
    }
}

pub fn headset() -> PhoneHeadsetStatus {
    PhoneHeadsetStatus {
        supported: true,
        ready: true,
        installed: true,
        can_install: true,
        reason: None,
        device: "CalmOS Phone".into(),
        active: true,
        phone: Some("Fake Pixel".into()),
        calling: false,
        auto: false,
        checks: vec![check("PipeWire", true, "It carries the sound")],
    }
}

pub fn calls(configured: bool) -> CallAudioStatus {
    let checks = vec![check("PipeWire", true, "It carries the sound"), check("Bluetooth", true, "On")];
    CallAudioStatus { supported: true, reason: None, checks, configured }
}

fn answer(action: Action) -> Option<Action> {
    match action {
        Action::CallAudioStatus { reply } => reply.send(calls(false)),
        Action::CallAudioSetup { reply } => reply.send(calls(true)),
        Action::PhoneMicStatus { reply } => reply.send(mic()),
        Action::PhoneMicInstall { reply, .. } => reply.send(done("Installed")),
        Action::PhoneMicToggle { on, reply } => reply.send(Toggled { on, pending: Some(true), error: None }),
        Action::PhoneHeadsetStatus { reply } => reply.send(headset()),
        Action::PhoneHeadsetInstall { reply, .. } => reply.send(done("Installed")),
        Action::PhoneHeadsetToggle { on, reply } => reply.send(Toggled { on, pending: None, error: None }),
        Action::MirrorPrefs { reply } | Action::MirrorSetPrefs { reply, .. } => reply.send(prefs()),
        Action::QrStart { reply } => reply.send(Some(LINK.into())),
        Action::AgentApps { reply } => reply.send(vec![
            AgentAppState { id: AgentAppId::Claude, found: true, connected: true, via: Some(InstallVia::Cli) },
            AgentAppState { id: AgentAppId::Codex, found: true, connected: false, via: Some(InstallVia::File) },
        ]),
        Action::AgentAdd { name, reply, .. } => reply.send(Some(NewAgent { id: "a9".into(), name, token: Secret("calmos_made".into()) })),
        Action::AgentInstall { reply, .. } => reply.send(done("CalmOS is in Codex now. Start a new session to use it.")),
        Action::AgentUninstall { reply, .. } => reply.send(done("CalmOS is out of its settings")),
        Action::AgentRemove { reply, .. } | Action::UnlockForget { reply } => reply.send(()),
        Action::UnlockSetup { reply, .. } => reply.send(done("Unlock with phone is on")),
        Action::SudoInstall { reply }
        | Action::SudoUninstall { reply }
        | Action::AuthInstall { reply }
        | Action::AuthUninstall { reply } => {
            reply.send(done("Done"));
        }
        Action::ChooseSaveFolder { reply } => reply.send(true),
        other => return Some(other),
    }
    None
}

/// Open in a window tall enough to show every section at once, with a clipboard of its own.
pub fn tall(stage: Stage) -> (Live, MemoryClipboard) {
    let mut live = stage.size(1080.0, 6400.0).open();
    let clipboard = memory();
    live.rt.use_clipboard(&clipboard);
    live.host.forget();
    (live, clipboard)
}

/// The settings a window asked to change since the last look, as `name=value`.
pub fn changed(live: &Live) -> Vec<String> {
    let said = live.host.did("SetSettings");
    live.host.forget();
    said
}

pub fn has(live: &Live, key: &str) -> bool {
    live.elements().iter().any(|el| !el.exiting && el.key.as_deref() == Some(key))
}

/// Tells which button, switch or field this is and what it is called, for one the test finds by key.
pub fn named(live: &Live, key: &str) -> Option<String> {
    live.elements().into_iter().find(|el| el.key.as_deref() == Some(key))?.accessible_name
}
