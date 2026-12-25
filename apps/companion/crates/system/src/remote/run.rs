//! Does what the phone asks, one way after another.

use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_types::bridge::{OsName, Refused};
use calm_types::protocol::RemoteAction;
use serde_json::{Value, json};
use tokio::sync::{Notify, mpsc, watch};
use tokio::time::timeout;

use super::{SINK_PA, SINK_WP, Step, Tools, Volume, available, first_mpris_player, missing_words, plan};
use super::{parse_mac_volume, parse_pactl, parse_wpctl};
use crate::around::Peer;
use crate::machine::{Cmd, Lines, Machine, powershell};
use crate::{Task, lock};

/// Requests from the phone being worked on at once. Each starts a process, so a phone sending a flood cannot pile up
/// hundreds of them; a person tapping never comes near this.
const MAX_IN_FLIGHT: usize = 4;

pub struct Remote {
    machine: Arc<dyn Machine>,
    os: OsName,
    tools: Tools,
    in_flight: AtomicUsize,
    /// macOS: the system's Accessibility prompt is asked for once per run, however often the phone taps.
    prompted: AtomicBool,
    keys: Mutex<Option<KeyHelper>>,
}

fn refuse(code: &str, msg: &str) -> Refused {
    Refused { code: code.into(), msg: msg.into() }
}

/// Counts one request until it is answered.
struct InFlight<'a>(&'a AtomicUsize);

impl Drop for InFlight<'_> {
    fn drop(&mut self) {
        self.0.fetch_sub(1, Ordering::Relaxed);
    }
}

impl Remote {
    pub fn new(machine: Arc<dyn Machine>, os: OsName, tools: Tools) -> Self {
        Self { machine, os, tools, in_flight: AtomicUsize::new(0), prompted: AtomicBool::new(false), keys: Mutex::default() }
    }

    /// Answers `remote.state` and `remote.control` from the phone. `enabled` is the Let phone control this computer
    /// switch.
    pub async fn handle(&self, peer: &dyn Peer, message: &Value, enabled: bool) {
        let Some(id) = message["id"].as_u64() else { return };
        let answer = if enabled { self.answer(message).await } else { Err(refuse("denied", "Phone control is off on this computer")) };
        match answer {
            Ok(body) => peer.reply(id, body),
            Err(Refused { code, msg }) => peer.reply_error(id, &code, &msg),
        }
    }

    async fn answer(&self, message: &Value) -> Result<Value, Refused> {
        if self.in_flight.fetch_add(1, Ordering::Relaxed) >= MAX_IN_FLIGHT {
            self.in_flight.fetch_sub(1, Ordering::Relaxed);
            return Err(refuse("failed", "The computer is busy, try again"));
        }
        let _counted = InFlight(&self.in_flight);
        if message["t"] == "remote.state" {
            let mut state = json!(self.volume().await);
            state["actions"] = json!(available(self.os, &self.tools));
            return Ok(state);
        }
        let action = message["action"].as_str().and_then(RemoteAction::parse);
        let action = action.ok_or_else(|| refuse("unsupported", "This computer does not know that"))?;
        self.perform(action, &message["level"]).await.map(|volume| json!(volume))
    }

    /// Runs one action: the first way that works. A volume action says the volume it left.
    pub async fn perform(&self, action: RemoteAction, level: &Value) -> Result<Volume, Refused> {
        let steps = plan(self.os, action, &self.tools, level);
        if steps.is_empty() {
            return Err(refuse("unsupported", missing_words(self.os, action, &self.tools)));
        }
        let mut need_access = false;
        for step in steps {
            if matches!(step, Step::Exec { access: true, .. }) && !self.machine.may_press_keys(false) {
                need_access = true;
                continue;
            }
            if self.step(step).await {
                use RemoteAction::*;
                return Ok(if matches!(action, VolumeUp | VolumeDown | Mute | VolumeSet) {
                    self.volume().await
                } else {
                    Volume::default()
                });
            }
        }
        if !need_access {
            return Err(refuse("failed", "The computer could not do that"));
        }
        if !self.prompted.swap(true, Ordering::Relaxed) {
            self.machine.may_press_keys(true);
        }
        Err(refuse("denied", "Allow CalmOS under Privacy & Security > Accessibility on the Mac, then try again"))
    }

    /// Locks this computer, for Nearby. False when nothing worked.
    pub async fn lock_screen(&self) -> bool {
        self.perform(RemoteAction::Lock, &Value::Null).await.is_ok()
    }

    async fn run(&self, argv: &[&str], seconds: u64) -> Option<String> {
        let done = self.machine.run(Cmd::new(argv.iter().copied(), Duration::from_secs(seconds))).await;
        done.ok().then_some(done.stdout)
    }

    async fn step(&self, step: Step) -> bool {
        match step {
            Step::Exec { argv, .. } => self.machine.run(Cmd::new(argv, Duration::from_secs(5))).await.ok(),
            Step::Key(code) => self.press(code).await,
            Step::Mpris(method) => {
                let bus = "org.freedesktop.DBus";
                let list = [
                    "dbus-send",
                    "--session",
                    "--print-reply",
                    &format!("--dest={bus}"),
                    "/org/freedesktop/DBus",
                    &format!("{bus}.ListNames"),
                ];
                let Some(names) = self.run(&list, 5).await else { return false };
                let Some(player) = first_mpris_player(&names) else { return false };
                let (to, method) = (format!("--dest={player}"), format!("org.mpris.MediaPlayer2.Player.{method}"));
                self.run(&["dbus-send", "--session", "--type=method_call", &to, "/org/mpris/MediaPlayer2", &method], 5).await.is_some()
            }
        }
    }

    /// The output volume; empty where it cannot be read cheaply.
    pub async fn volume(&self) -> Volume {
        let read = match self.os {
            OsName::Darwin => self.run(&["osascript", "-e", "get volume settings"], 3).await.map(|out| parse_mac_volume(&out)),
            OsName::Linux if self.tools.has("wpctl") => self.run(&["wpctl", "get-volume", SINK_WP], 3).await.map(|out| parse_wpctl(&out)),
            OsName::Linux if self.tools.has("pactl") => {
                let (volume, mute) =
                    tokio::join!(self.run(&["pactl", "get-sink-volume", SINK_PA], 3), self.run(&["pactl", "get-sink-mute", SINK_PA], 3));
                volume.zip(mute).map(|(volume, mute)| parse_pactl(&volume, &mute))
            }
            _ => None,
        };
        read.unwrap_or_default()
    }

    async fn press(&self, code: u8) -> bool {
        let (mut done, pressed) = {
            let mut keys = lock(&self.keys);
            let helper = match &mut *keys {
                Some(helper) if helper.running() => helper,
                gone => gone.insert(KeyHelper::start(&*self.machine)),
            };
            helper.press(code)
        };
        // A helper that ended closes the count before it gets there.
        timeout(Duration::from_secs(8), done.wait_for(|n| *n >= pressed)).await.is_ok_and(|reached| reached.is_ok())
    }

    pub fn stop(&self) {
        *lock(&self.keys) = None;
    }
}

/// Windows: one PowerShell kept open while the remote is in use, so a tap does not wait for PowerShell to start. It
/// reads lines of hex virtual-key codes from the fixed table above, never anything from the phone.
struct KeyHelper {
    input: mpsc::UnboundedSender<Vec<u8>>,
    pressed: u64,
    /// How many presses it says are done. Counted, so one that answers late is not credited to the next.
    done: watch::Receiver<u64>,
    used: Arc<Notify>,
    _reader: Task,
}

const IDLE: Duration = Duration::from_secs(120);

impl KeyHelper {
    fn start(machine: &dyn Machine) -> Self {
        let mut running = machine.spawn(powershell(include_str!("../../scripts/keys-windows.ps1")));
        let input = running.input.clone();
        let (count, done) = watch::channel(0);
        let used = Arc::new(Notify::new());
        let again = used.clone();
        let reader = Task::spawn(async move {
            let mut lines = Lines::default();
            loop {
                tokio::select! {
                    bytes = running.output.recv() => {
                        let Some(bytes) = bytes else { break };
                        let new = lines.push(&bytes).iter().filter(|line| line.trim() == "DONE").count() as u64;
                        count.send_modify(|n| *n += new);
                    }
                    () = again.notified() => {}
                    () = tokio::time::sleep(IDLE) => break,
                }
            }
        });
        Self { input, pressed: 0, done, used, _reader: reader }
    }

    fn running(&self) -> bool {
        self.done.has_changed().is_ok()
    }

    fn press(&mut self, code: u8) -> (watch::Receiver<u64>, u64) {
        self.pressed += 1;
        self.used.notify_one();
        let _ = self.input.send(format!("{code:02x}\n").into_bytes());
        (self.done.clone(), self.pressed)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::fakes::{FakeMachine, FakePeer};

    fn remote(os: OsName, tools: &[&'static str]) -> (Arc<FakeMachine>, Remote) {
        let machine = Arc::new(FakeMachine::default());
        (machine.clone(), Remote::new(machine, os, Tools::new(tools, false)))
    }

    fn phone() -> Arc<FakePeer> {
        FakePeer::new(|_, _| Ok(json!({})))
    }

    #[tokio::test]
    async fn the_switch_off_denies_every_request() {
        let (machine, remote) = remote(OsName::Linux, &["loginctl"]);
        let peer = phone();
        remote.handle(&*peer, &json!({ "t": "remote.control", "id": 1, "action": "lock" }), false).await;
        remote.handle(&*peer, &json!({ "t": "remote.state", "id": 2 }), false).await;
        assert_eq!(*lock(&peer.replies), [(1, Err("denied".into())), (2, Err("denied".into()))]);
        assert!(machine.ran().is_empty());
    }

    #[tokio::test(start_paused = true)]
    async fn a_flood_of_requests_is_turned_away_instead_of_starting_a_process_each() {
        let (machine, remote) = remote(OsName::Linux, &["wpctl"]);
        machine.answers(&["wpctl", "get-volume"], "Volume: 0.40\n");
        *lock(&machine.takes) = Duration::from_millis(10);
        let peer = phone();
        let ask = async |id: u64| remote.handle(&*peer, &json!({ "t": "remote.state", "id": id }), true).await;
        tokio::join!(ask(1), ask(2), ask(3), ask(4), ask(5), ask(6));
        let busy: Vec<u64> = lock(&peer.replies).iter().filter(|(_, r)| r.is_err()).map(|(id, _)| *id).collect();
        assert_eq!(busy, [5, 6]);
        assert_eq!(machine.ran().len(), 4);
        // Once they finish, the next one is answered.
        ask(99).await;
        let actions = json!(["volume_up", "volume_down", "mute", "volume_set"]);
        assert_eq!(lock(&peer.replies).last().unwrap(), &(99, Ok(json!({ "actions": actions, "volume": 40, "muted": false }))));
    }

    #[tokio::test]
    async fn the_next_way_is_tried_when_one_fails() {
        let (machine, remote) = remote(OsName::Linux, &["playerctl", "dbus-send"]);
        machine.answers(&["dbus-send", "--session", "--print-reply"], r#"string "org.mpris.MediaPlayer2.mpv""#);
        machine.answers(&["dbus-send", "--session", "--type=method_call", "--dest=org.mpris.MediaPlayer2.mpv"], "");
        assert_eq!(remote.perform(RemoteAction::Next, &Value::Null).await, Ok(Volume::default()));
        assert_eq!(machine.ran().last().unwrap().last().unwrap(), "org.mpris.MediaPlayer2.Player.Next");
        assert_eq!(remote.perform(RemoteAction::Mute, &Value::Null).await.unwrap_err().code, "unsupported");
    }

    #[tokio::test]
    async fn the_mac_asks_for_accessibility_once_and_never_presses_without_it() {
        let (machine, remote) = remote(OsName::Darwin, &[]);
        machine.may_press.store(false, Ordering::Relaxed);
        for _ in 0..2 {
            assert_eq!(remote.perform(RemoteAction::SlideNext, &Value::Null).await.unwrap_err().code, "denied");
        }
        assert_eq!(machine.asked_to_press.load(Ordering::Relaxed), 1);
        assert!(machine.ran().is_empty());
    }

    #[tokio::test(start_paused = true)]
    async fn the_windows_key_helper_stays_open_and_a_late_answer_is_not_the_next_ones() {
        let (machine, remote) = remote(OsName::Win32, &[]);
        let next = RemoteAction::Next;
        // The first press times out, and its answer comes only then.
        assert_eq!(remote.perform(next, &Value::Null).await.unwrap_err().code, "failed");
        lock(&machine.spawned)[0].say("READY\r\nDONE\r");
        let (second, ()) = tokio::join!(remote.perform(next, &Value::Null), async {
            tokio::time::sleep(Duration::from_millis(50)).await;
            lock(&machine.spawned)[0].say("DONE\r");
        });
        assert!(second.is_ok());
        {
            let mut spawned = lock(&machine.spawned);
            assert_eq!(spawned.len(), 1);
            assert_eq!([spawned[0].typed.try_recv().unwrap(), spawned[0].typed.try_recv().unwrap()], [b"b0\n", b"b0\n"]);
        }
        // Unused, it goes; the next press starts another.
        tokio::time::sleep(IDLE + Duration::from_secs(1)).await;
        assert!(!lock(&machine.spawned)[0].running());
        let (third, ()) = tokio::join!(remote.perform(next, &Value::Null), async {
            tokio::time::sleep(Duration::from_millis(50)).await;
            lock(&machine.spawned)[1].say("DONE");
        });
        assert!(third.is_ok());
        remote.stop();
        tokio::task::yield_now().await;
        assert!(!lock(&machine.spawned)[1].running());
    }
}
