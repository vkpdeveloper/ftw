//! Settings > Phone as a mic, Phone as a headset, and Calls: the sound that goes between the two.

use calm_types::bridge::{CallAudioStatus, Check, OsName, Outcome, PhoneHeadsetStatus, PhoneMicStatus, Toggled};
use calm_types::{Action, Reply, WindowKind};
use calm_ui::kit::Parts;
use calm_ui::{Look, Ui};
use rune::{El, Tx, el};

use super::{here, here_mut, hold};
use crate::parts::{set, told};

/// What the host said about one of them, and whether it is being changed.
pub struct Device<T> {
    pub status: Option<T>,
    busy: bool,
}

impl<T> Default for Device<T> {
    fn default() -> Self {
        Self { status: None, busy: false }
    }
}

#[derive(Default)]
pub struct Sound {
    pub calls: Device<CallAudioStatus>,
    pub mic: Device<PhoneMicStatus>,
    pub headset: Device<PhoneHeadsetStatus>,
}

pub fn read_calls(ui: &mut Ui) {
    ui.ask(
        WindowKind::Main,
        |reply| Action::CallAudioStatus { reply },
        |ui, tx, status| {
            hold(ui, tx);
            here_mut(ui).sound.calls.status = Some(status);
        },
    );
}

pub fn read_mic(ui: &mut Ui) {
    ui.ask(
        WindowKind::Main,
        |reply| Action::PhoneMicStatus { reply },
        |ui, tx, status| {
            hold(ui, tx);
            here_mut(ui).sound.mic.status = Some(status);
        },
    );
}

pub fn read_headset(ui: &mut Ui) {
    ui.ask(
        WindowKind::Main,
        |reply| Action::PhoneHeadsetStatus { reply },
        |ui, tx, status| {
            hold(ui, tx);
            here_mut(ui).sound.headset.status = Some(status);
        },
    );
}

/// Mounts each time the window comes to the front, to read the headset again: CalmOS may have been switched on in
/// System Settings' Microphone pane meanwhile.
pub fn front(focused: bool) -> El {
    el().key(if focused { "in-front" } else { "behind" }).absolute(0.0, 0.0).size(0.0, 0.0).on_mount(|ui: &mut Ui, tx| {
        read_headset(ui);
        tx.live_only();
    })
}

fn check_rows(look: Look, checks: &[Check]) -> impl Iterator<Item = El> {
    checks.iter().map(move |check| {
        let word = if check.ok { look.text(13.5, "Ready").color(look.ink_at(0.6)) } else { look.text(13.5, "Missing") };
        match &check.detail {
            Some(words) => told(look, check.label.clone(), words.clone(), Some(word)),
            None => look.row(check.label.clone()).trailing(word).el(),
        }
    })
}

pub fn calls(ui: &Ui, look: Look) -> Option<El> {
    let calls = &here(ui).sound.calls;
    let status = calls.status.as_ref().filter(|status| status.supported)?;
    let (title, words) = if status.configured {
        ("Hands-free is set up", "Pair the phone with this computer over Bluetooth, then pick it as the call device on the phone")
    } else {
        ("Use this computer for call audio", "Lets PipeWire act as a Bluetooth headset for the phone")
    };
    let ready = !calls.busy && status.checks.iter().all(|check| check.ok);
    let set_up = look.pill(if status.configured { "Set up again" } else { "Set up" }).key("calls-set-up").press_if(ready, |ui: &mut Ui| {
        here_mut(ui).sound.calls.busy = true;
        ui.ask(
            WindowKind::Main,
            |reply| Action::CallAudioSetup { reply },
            |ui, _, status| here_mut(ui).sound.calls = Device { status: Some(status), busy: false },
        );
    });
    Some(look.group("Calls", check_rows(look, &status.checks).chain([told(look, title, words, Some(set_up))])))
}

/// Turns the phone's mic on or off from here, and installs the Mac driver once.
pub fn mic(ui: &Ui, look: Look) -> Option<El> {
    let mic = &here(ui).sound.mic;
    let status = mic.status.as_ref().filter(|status| status.supported)?;
    let (title, words) = if status.active {
        let held = if status.hold { " Held on the phone: it stops when you let go." } else { "" };
        let title = format!("{} is your mic", status.phone.as_deref().unwrap_or("The phone"));
        (title, format!("Pick “{}” as the input in any app.{held}", status.device))
    } else {
        let how =
            "Turn on “Use the phone as a mic” for this computer on the phone, then use the Phone mic tile, or hold to talk in its pad";
        ("Use the phone as a mic".to_owned(), how.to_owned())
    };
    let on = !status.active;
    let turn = look.pill(if status.active { "Stop" } else { "Turn on" }).key("mic-toggle").press_if(
        !mic.busy && (status.active || status.ready),
        move |ui: &mut Ui| {
            here_mut(ui).sound.mic.busy = true;
            ui.ask(
                WindowKind::Main,
                |reply| Action::PhoneMicToggle { on, reply },
                |ui, tx, answer: Toggled| {
                    here_mut(ui).sound.mic.busy = false;
                    if let Some(error) = answer.error {
                        ui.toast(tx, error);
                    } else if answer.pending == Some(true) {
                        ui.toast(tx, "Tap the notification on your phone to turn the mic on");
                    }
                    read_mic(ui);
                },
            );
        },
    );
    let driver = Driver {
        key: "mic-driver",
        name: "CalmOS Phone Mic",
        after: "Apps list “CalmOS Phone Mic” as an input. It is silent while the phone mic is off.",
        installed: status.installed,
        free: !mic.busy && (status.installed || status.can_install),
        install: |install, reply| Action::PhoneMicInstall { install, reply },
        busy: |ui, busy| here_mut(ui).sound.mic.busy = busy,
        read: read_mic,
    };
    let rows = [told(look, title, words, Some(turn))]
        .into_iter()
        .chain(check_rows(look, &status.checks))
        .chain((ui.snap.os == OsName::Darwin).then(|| driver.row(look)))
        .chain(not_ready(look, status.reason.as_ref()));
    Some(look.group("Phone as a mic", rows))
}

/// Sends this computer's sound to the phone, can start it on every connect, and installs the Mac driver once.
pub fn headset(ui: &Ui, look: Look) -> Option<El> {
    let headset = &here(ui).sound.headset;
    let status = headset.status.as_ref().filter(|status| status.supported)?;
    let (title, words) = if status.active {
        let title = format!("Sound plays on {}", status.phone.as_deref().unwrap_or("the phone"));
        let words = if status.calling {
            "Paused for a call on the phone. It plays again when the call ends.".to_owned()
        } else {
            format!("“{}” is the output, so this computer stays quiet. A call on the phone pauses what plays here.", status.device)
        };
        (title, words)
    } else {
        let how =
            "Turn on “Play the computer’s sound” for this computer on the phone, then hear this computer in whatever the phone plays to";
        ("Play sound on the phone".to_owned(), how.to_owned())
    };
    let on = !status.active;
    let turn = look.pill(if status.active { "Stop" } else { "Start" }).key("headset-toggle").press_if(
        !headset.busy && (status.active || status.ready),
        move |ui: &mut Ui| {
            here_mut(ui).sound.headset.busy = true;
            ui.ask(
                WindowKind::Main,
                |reply| Action::PhoneHeadsetToggle { on, reply },
                |ui, tx, answer: Toggled| {
                    here_mut(ui).sound.headset.busy = false;
                    if let Some(error) = answer.error {
                        ui.toast(tx, error);
                    }
                    read_headset(ui);
                },
            );
        },
    );
    let auto = status.auto;
    let starts = "Start when the phone connects";
    let switch = look.switch(auto, starts).key("set-headsetAuto").on_press(move |ui: &mut Ui| {
        set(ui, "headsetAuto", !auto);
        read_headset(ui);
    });
    let start = told(look, starts, "This computer’s sound goes to the phone each time it connects", Some(switch));
    let driver = Driver {
        key: "headset-driver",
        name: "CalmOS Phone",
        after: "The Sound menu lists “CalmOS Phone” as an output. CalmOS picks it while the phone plays, then puts your own output back.",
        installed: status.installed,
        free: !headset.busy && (status.installed || status.can_install),
        install: |install, reply| Action::PhoneHeadsetInstall { install, reply },
        busy: |ui, busy| here_mut(ui).sound.headset.busy = busy,
        read: read_headset,
    };
    let rows = [told(look, title, words, Some(turn)), start]
        .into_iter()
        .chain(check_rows(look, &status.checks))
        .chain((ui.snap.os == OsName::Darwin).then(|| driver.row(look)))
        .chain(not_ready(look, status.reason.as_ref()));
    Some(look.group("Phone as a headset", rows))
}

fn not_ready(look: Look, reason: Option<&String>) -> Option<El> {
    reason.map(|reason| told(look, "Not ready", reason.clone(), None))
}

/// The Mac's own driver behind a virtual input or output.
#[derive(Clone, Copy)]
struct Driver {
    key: &'static str,
    name: &'static str,
    after: &'static str,
    installed: bool,
    free: bool,
    install: fn(bool, Reply<Outcome>) -> Action,
    busy: fn(&mut Ui, bool),
    read: fn(&mut Ui),
}

impl Driver {
    fn row(self, look: Look) -> El {
        let (title, words) = if self.installed {
            (format!("{} driver is installed", self.name), self.after)
        } else {
            let asks = "Asks for your Mac password once, puts the driver in /Library/Audio/Plug-Ins/HAL and restarts Core Audio, so sound stops for a second";
            (format!("Install the {} driver", self.name), asks)
        };
        let press = move |ui: &mut Ui| {
            (self.busy)(ui, true);
            ui.ask(
                WindowKind::Main,
                |reply| (self.install)(!self.installed, reply),
                move |ui, tx: &mut Tx, outcome| {
                    (self.busy)(ui, false);
                    if !outcome.ok {
                        ui.toast(tx, outcome.message);
                    }
                    (self.read)(ui);
                },
            );
        };
        let button = look.pill(if self.installed { "Remove" } else { "Install" }).key(self.key).press_if(self.free, press);
        told(look, title, words, Some(button))
    }
}
