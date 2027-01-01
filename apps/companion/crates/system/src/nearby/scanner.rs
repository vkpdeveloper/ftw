//! Keeps the system's Bluetooth scanner running, and starts it again when it ends.

use std::sync::Arc;
use std::time::Duration;

use calm_types::bridge::OsName;
use tokio::sync::mpsc::UnboundedSender;
use tokio::time::{interval, sleep};

use super::Listener;
use crate::machine::{Cmd, Lines, Machine, Running, powershell};
use crate::proximity::{ScanLine, ScanMode, ScanPlan, mac_scanner, parse_bluez, parse_scan_line};

const RESTART: Duration = Duration::from_secs(5);
const RESTART_MAX: Duration = Duration::from_mins(5);
const BLUEZ_POLL: Duration = Duration::from_secs(3);
/// In bursts, the times of scan-mac.js: a phone that comes back is heard within about 12 s.
const BURST: Duration = Duration::from_secs(3);
const BURST_REST: Duration = Duration::from_secs(9);
/// While Bluetooth is off: a look every 30 s.
const OFF_REST: Duration = Duration::from_secs(27);

/// Linux: bluetoothctl keeps an LE discovery open while its input stays open.
const BLUETOOTHCTL_SCAN: &str = "menu scan\ntransport le\nduplicate-data on\nback\nscan on\n";

pub(super) async fn keep_scanning(machine: Arc<dyn Machine>, os: OsName, plan: ScanPlan, listener: Listener) {
    let mut wait = RESTART;
    loop {
        // One that listened starts again soon; one that never gets there is tried less and less.
        let mut hear = |line: ScanLine| {
            if line == ScanLine::Ready {
                wait = RESTART;
            }
            listener.heard(line);
        };
        match os {
            OsName::Darwin => {
                let script = mac_scanner(plan);
                read_lines(machine.spawn(["osascript", "-l", "JavaScript", "-e", &script].map(String::from).into()), &mut hear).await;
            }
            OsName::Win32 => read_lines(machine.spawn(powershell(include_str!("../../scripts/scan-windows.ps1"))), &mut hear).await,
            OsName::Linux => {
                let mut running = machine.spawn(vec!["bluetoothctl".into()]);
                let input = running.input.clone();
                let _ = input.send(BLUETOOTHCTL_SCAN.into());
                let ended = async { while running.output.recv().await.is_some() {} };
                let poll = async {
                    match plan.mode {
                        ScanMode::Continuous => poll_bluez(&*machine, &mut hear).await,
                        ScanMode::Burst => poll_bluez_in_bursts(&*machine, &input, &mut hear).await,
                    }
                };
                tokio::select! { () = ended => {}, () = poll => {} }
            }
        }
        listener.ended();
        sleep(wait).await;
        wait = (wait * 2).min(RESTART_MAX);
    }
}

async fn read_lines(mut running: Running, hear: &mut impl FnMut(ScanLine)) {
    let mut lines = Lines::default();
    while let Some(bytes) = running.output.recv().await {
        lines.push(&bytes).iter().filter_map(|line| parse_scan_line(line)).for_each(&mut *hear);
    }
}

async fn poll_bluez(machine: &dyn Machine, hear: &mut impl FnMut(ScanLine)) {
    let mut every = interval(BLUEZ_POLL);
    let mut ready = false;
    loop {
        every.tick().await;
        read_bluez(machine, &mut ready, hear).await;
    }
}

/// BlueZ drops every RSSI when discovery stops, so each burst is read before `scan off`, and a reading never comes from
/// an earlier burst.
async fn poll_bluez_in_bursts(machine: &dyn Machine, input: &UnboundedSender<Vec<u8>>, hear: &mut impl FnMut(ScanLine)) {
    let mut ready = false;
    loop {
        sleep(BURST).await;
        read_bluez(machine, &mut ready, hear).await;
        let _ = input.send("scan off\n".into());
        sleep(if ready { BURST_REST } else { OFF_REST }).await;
        if ready {
            hear(ScanLine::Tick);
        }
        let _ = input.send("scan on\n".into());
    }
}

/// One reading of what BlueZ heard. `ready` is whether Bluetooth was on when it last answered.
async fn read_bluez(machine: &dyn Machine, ready: &mut bool, hear: &mut impl FnMut(ScanLine)) {
    let argv = ["busctl", "--system", "--json=short", "call", "org.bluez", "/", "org.freedesktop.DBus.ObjectManager", "GetManagedObjects"];
    let done = machine.run(Cmd::new(argv, Duration::from_millis(2500))).await;
    if !done.ok() {
        return;
    }
    let (powered, adverts) = parse_bluez(&done.stdout);
    if !powered {
        *ready = false;
        hear(ScanLine::Off("bluetooth".into()));
        return;
    }
    if !*ready {
        *ready = true;
        hear(ScanLine::Ready);
    }
    hear(ScanLine::Tick);
    adverts.into_iter().map(ScanLine::Advert).for_each(&mut *hear);
}
