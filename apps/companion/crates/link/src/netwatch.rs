//! Notices when this computer's own network addresses change (a Wi-Fi joined or left, a cable
//! plugged in, a wake from sleep), without looking every second.
//!
//! Where the system can tell of a change as it happens (macOS's `route monitor`, Linux's `ip
//! monitor address`, Windows's own notices), one long-running process or Windows itself says so and
//! the addresses are then looked at every second for a moment; otherwise, and as a fallback, they
//! are looked at on a slower timer.

#[cfg(windows)]
mod windows;

use std::future::pending;
use std::time::Duration;

use calm_logic_host::settings::this_os;
use calm_types::bridge::OsName;
use tokio::io::{AsyncBufReadExt, BufReader};
use tokio::sync::mpsc::{UnboundedReceiver, UnboundedSender, unbounded_channel};
use tokio::time::{Instant, sleep_until};

#[cfg(windows)]
use self::windows::notices;
use crate::process::quiet;
use crate::timer::Task;

/// While a change may be under way.
const FAST: Duration = Duration::from_secs(1);
/// The first look after the monitor tells of a change, once its burst of lines is out.
const FIRST_LOOK: Duration = Duration::from_millis(100);
/// How long the one-second looks go on after a sign of change.
const BURST: Duration = Duration::from_secs(5);
/// The fallback while the system's monitor runs.
const SLOW: Duration = Duration::from_secs(20);
/// With no monitor to tell of changes.
const POLL: Duration = Duration::from_secs(2);
const MONITOR_RESTART: Duration = Duration::from_secs(5);
const MONITOR_RESTART_MAX: Duration = Duration::from_secs(5 * 60);
/// A monitor that ends this many times in a row without a word is not started again.
const MONITOR_GIVE_UP: u32 = 5;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum NetEvent {
    /// The addresses just changed, before the change held: sessions are checked now, since one over
    /// an address that went is dead.
    Stir,
    /// The change held for two looks in a row.
    Changed,
}

/// A new set of addresses counts once it held for two looks in a row, so a blip while the Wi-Fi
/// reconnects drops nothing.
struct Settled {
    last: String,
    pending: Option<String>,
}

impl Settled {
    fn see(&mut self, now: String) -> Option<NetEvent> {
        if now == self.last {
            self.pending = None;
            return None;
        }
        if self.pending.as_ref() != Some(&now) {
            self.pending = Some(now);
            return Some(NetEvent::Stir);
        }
        self.pending = None;
        self.last = now;
        Some(NetEvent::Changed)
    }
}

/// The system's own change monitor, where that is a program.
fn monitor_command(os: OsName) -> Option<(&'static str, &'static [&'static str])> {
    match os {
        OsName::Darwin => Some(("/sbin/route", &["-n", "monitor"])),
        OsName::Linux => Some(("ip", &["monitor", "address"])),
        OsName::Win32 => None,
    }
}

/// Whether a line from the monitor means addresses may have changed. macOS's route monitor also
/// reports every neighbour and route it learns, so only address and interface messages count
/// there; every line `ip monitor address` prints is about an address.
fn address_event(line: &str, os: OsName) -> bool {
    match os {
        OsName::Darwin => {
            let mut words = line.split(|c: char| !c.is_ascii_alphanumeric() && c != '_');
            words.any(|word| matches!(word, "RTM_NEWADDR" | "RTM_DELADDR" | "RTM_IFINFO"))
        }
        _ => !line.trim().is_empty(),
    }
}

/// How long to look closely after the monitor spoke, at least once; `None` when it was not about an
/// address.
type Lasting = Option<Duration>;

/// One run of the monitor.
type StartMonitor = Box<dyn Fn(UnboundedSender<Lasting>) -> Task + Send>;

fn system_monitor() -> Option<StartMonitor> {
    let os = this_os();
    let Some((bin, args)) = monitor_command(os) else { return notices() };
    Some(Box::new(move |lines| {
        Task::spawn(async move {
            let Ok(mut child) = quiet(bin).args(args).spawn() else { return };
            let Some(stdout) = child.stdout.take() else { return };
            let mut reader = BufReader::new(stdout);
            let mut line = Vec::new();
            while let Ok(1..) = reader.read_until(b'\n', &mut line).await {
                let about_address = address_event(&String::from_utf8_lossy(&line), os);
                if lines.send(about_address.then_some(BURST)).is_err() {
                    return;
                }
                line.clear();
            }
            let _ = child.wait().await;
        })
    }))
}

#[cfg(not(windows))]
fn notices() -> Option<StartMonitor> {
    None
}

/// Watches until it is dropped.
pub struct NetWatch {
    bursts: UnboundedSender<()>,
    _task: Task,
}

impl NetWatch {
    /// `signature` is a text that changes with this computer's addresses, such as
    /// [`crate::interfaces::signature`].
    pub fn start(signature: impl Fn() -> String + Send + 'static) -> (Self, UnboundedReceiver<NetEvent>) {
        Self::with_monitor(signature, system_monitor())
    }

    fn with_monitor(signature: impl Fn() -> String + Send + 'static, monitor: Option<StartMonitor>) -> (Self, UnboundedReceiver<NetEvent>) {
        let (events, receiver) = unbounded_channel();
        let (bursts, asked) = unbounded_channel();
        let watch = Watch {
            settled: Settled { last: signature(), pending: None },
            signature: Box::new(signature),
            events,
            start_monitor: monitor,
            monitor: None,
            quiet: 0,
            restart_at: None,
            fast_until: Instant::now(),
            look_at: None,
        };
        (Self { bursts, _task: Task::spawn(watch.run(asked)) }, receiver)
    }

    /// Something suggests the network changed (a wake, an unlock): look every second for a moment.
    pub fn burst(&self) {
        let _ = self.bursts.send(());
    }
}

struct Watch {
    signature: Box<dyn Fn() -> String + Send>,
    settled: Settled,
    events: UnboundedSender<NetEvent>,
    start_monitor: Option<StartMonitor>,
    monitor: Option<Monitor>,
    /// How many times in a row the monitor ended without a word.
    quiet: u32,
    restart_at: Option<Instant>,
    fast_until: Instant,
    look_at: Option<Instant>,
}

struct Monitor {
    lines: UnboundedReceiver<Lasting>,
    heard: bool,
    _task: Task,
}

pub(crate) async fn at(when: Option<Instant>) {
    match when {
        Some(when) => sleep_until(when).await,
        None => pending().await,
    }
}

impl Watch {
    async fn run(mut self, mut bursts: UnboundedReceiver<()>) {
        self.monitor_again();
        self.schedule(None);
        loop {
            let line = async {
                match &mut self.monitor {
                    Some(monitor) => monitor.lines.recv().await,
                    None => pending().await,
                }
            };
            tokio::select! {
                asked = bursts.recv() => match asked {
                    Some(()) => self.burst(BURST, None),
                    None => return,
                },
                line = line => match line {
                    Some(lasting) => {
                        self.monitor.as_mut().expect("it just spoke").heard = true;
                        if let Some(lasting) = lasting {
                            self.burst(lasting, Some(FIRST_LOOK));
                        }
                    }
                    None => self.monitor_ended(),
                },
                () = at(self.restart_at) => {
                    self.restart_at = None;
                    self.monitor_again();
                }
                () = at(self.look_at) => self.look(),
            }
        }
    }

    fn burst(&mut self, lasting: Duration, first: Option<Duration>) {
        self.fast_until = self.fast_until.max(Instant::now() + lasting);
        self.schedule(first);
    }

    fn look(&mut self) {
        self.look_at = None;
        let seen = self.settled.see((self.signature)());
        if seen == Some(NetEvent::Changed) {
            // A change often comes in steps (link, then address): keep looking closely for a moment.
            self.fast_until = Instant::now() + BURST;
        }
        if let Some(seen) = seen {
            let _ = self.events.send(seen);
        }
        self.schedule(None);
    }

    /// Only ever sooner: a burst moves a far look closer, never a close one further.
    fn schedule(&mut self, soon: Option<Duration>) {
        let now = Instant::now();
        let wait = soon.unwrap_or(match () {
            () if self.settled.pending.is_some() || now < self.fast_until => FAST,
            () if self.monitor.is_some() => SLOW,
            () => POLL,
        });
        let next = now + wait;
        self.look_at = Some(self.look_at.map_or(next, |due| due.min(next)));
    }

    fn monitor_again(&mut self) {
        self.monitor = self.start_monitor.as_ref().map(|start| {
            let (out, lines) = unbounded_channel();
            Monitor { lines, heard: false, _task: start(out) }
        });
    }

    fn monitor_ended(&mut self) {
        let heard = self.monitor.take().is_some_and(|monitor| monitor.heard);
        self.quiet = if heard { 0 } else { self.quiet + 1 };
        // Missed changes while it was down are caught by the look this schedules.
        self.burst(BURST, None);
        if self.quiet < MONITOR_GIVE_UP {
            let wait = MONITOR_RESTART.saturating_mul(1 << self.quiet).min(MONITOR_RESTART_MAX);
            self.restart_at = Some(Instant::now() + wait);
        }
    }
}

#[cfg(test)]
mod tests {
    use std::sync::atomic::{AtomicUsize, Ordering};
    use std::sync::{Arc, Mutex};

    use tokio::time::sleep;

    use super::*;
    use crate::lock;

    #[test]
    fn new_addresses_count_once_they_held_for_a_second_look() {
        let mut settled = Settled { last: "A".into(), pending: None };
        let seen: Vec<_> = "ABBBCBDEE".chars().map(|now| settled.see(now.into())).collect();
        let (stir, changed) = (Some(NetEvent::Stir), Some(NetEvent::Changed));
        // C is a blip that goes back; D was still changing when E came.
        assert_eq!(seen, [None, stir, changed, None, stir, None, stir, stir, changed]);
    }

    #[test]
    fn only_address_and_interface_messages_count_on_a_mac() {
        for (line, os, counts) in [
            ("RTM_NEWADDR: address being added to iface: len 112, metric 0, flags:<UP>", OsName::Darwin, true),
            ("RTM_DELADDR: address being removed from iface: len 112", OsName::Darwin, true),
            ("RTM_IFINFO: iface status change: len 112, if# 15", OsName::Darwin, true),
            // A neighbour learned on the LAN is not a new network.
            ("RTM_ADD: Add Route: len 132, pid: 0, seq 0, errno 0", OsName::Darwin, false),
            ("got message of size 112 on Mon Dec 14 10:00:00 2026", OsName::Darwin, false),
            ("3: wlan0    inet 192.168.1.20/24 scope global dynamic wlan0", OsName::Linux, true),
            ("\n", OsName::Linux, false),
        ] {
            assert_eq!(address_event(line, os), counts, "{line}");
        }
    }

    struct Setup {
        watch: NetWatch,
        events: UnboundedReceiver<NetEvent>,
        signature: Arc<Mutex<String>>,
        looks: Arc<AtomicUsize>,
    }

    fn setup(monitor: Option<StartMonitor>) -> Setup {
        let (signature, looks) = (Arc::new(Mutex::new("A".to_string())), Arc::new(AtomicUsize::new(0)));
        let (held, count) = (signature.clone(), looks.clone());
        let look = move || {
            count.fetch_add(1, Ordering::Relaxed);
            lock(&held).clone()
        };
        let (watch, events) = NetWatch::with_monitor(look, monitor);
        looks.store(0, Ordering::Relaxed);
        Setup { watch, events, signature, looks }
    }

    #[tokio::test(start_paused = true)]
    async fn a_change_is_acted_on_after_it_held_and_a_burst_brings_the_next_look_closer() {
        let mut s = setup(None);
        let looks = || s.looks.swap(0, Ordering::Relaxed);
        // No monitor here: a look every 2 s, not every second.
        sleep(Duration::from_millis(8_010)).await;
        assert_eq!(looks(), 4);
        *lock(&s.signature) = "B".into();
        sleep(POLL).await;
        assert_eq!((s.events.try_recv(), s.events.try_recv().is_err()), (Ok(NetEvent::Stir), true));
        sleep(FAST).await;
        assert_eq!(s.events.try_recv(), Ok(NetEvent::Changed));
        // After the change, looks stay close for a moment, then slow down again.
        looks();
        sleep(BURST + POLL * 4).await;
        assert!((8..=10).contains(&looks()));

        // Just past a look, a wake: the next one comes within a second.
        sleep(Duration::from_millis(100)).await;
        looks();
        s.watch.burst();
        sleep(FAST + Duration::from_millis(10)).await;
        assert_eq!(looks(), 1);
        drop(s.watch);
        sleep(Duration::from_secs(60)).await;
        assert_eq!(s.looks.load(Ordering::Relaxed), 0);
    }

    #[tokio::test(start_paused = true)]
    async fn the_monitor_brings_a_look_at_once_and_is_given_up_on_when_it_never_speaks() {
        let runs = Arc::new(Mutex::new(Vec::new()));
        let started = runs.clone();
        let mut s = setup(Some(Box::new(move |lines| {
            lock(&started).push(Some(lines));
            Task::spawn(async {})
        })));
        sleep(Duration::from_secs(1)).await;
        *lock(&s.signature) = "B".into();
        lock(&runs)[0].as_ref().unwrap().send(Some(BURST)).unwrap();
        sleep(FIRST_LOOK + Duration::from_millis(10)).await;
        assert_eq!(s.events.try_recv(), Ok(NetEvent::Stir));
        sleep(FAST).await;
        assert_eq!(s.events.try_recv(), Ok(NetEvent::Changed));

        // It spoke, so its end does not count against it; after that it never does.
        for _ in 0..6 {
            *lock(&runs).last_mut().unwrap() = None;
            sleep(Duration::from_secs(170)).await;
        }
        assert_eq!(lock(&runs).len(), 6);
    }

    #[tokio::test(start_paused = true)]
    async fn a_late_address_is_seen_at_its_own_notice_and_a_renewed_one_costs_one_look() {
        let notices = Arc::new(Mutex::new(None::<UnboundedSender<Lasting>>));
        let started = notices.clone();
        let mut s = setup(Some(Box::new(move |told| {
            *lock(&started) = Some(told);
            Task::spawn(async {})
        })));
        let looks = || s.looks.swap(0, Ordering::Relaxed);
        let tell = |lasting| lock(&notices).as_ref().unwrap().send(Some(lasting)).unwrap();
        sleep(Duration::from_secs(60 * 60 + 1)).await;
        assert_eq!(looks(), 180, "4,320 a day");
        tell(Duration::ZERO);
        sleep(Duration::from_secs(10)).await;
        assert_eq!(looks(), 1);

        // The old address goes, and the new one comes only after the close looks for that are over.
        tell(BURST);
        sleep(Duration::from_secs(12)).await;
        assert!(s.events.try_recv().is_err());
        *lock(&s.signature) = "B".into();
        tell(Duration::ZERO);
        sleep(FIRST_LOOK + Duration::from_millis(10)).await;
        assert_eq!(s.events.try_recv(), Ok(NetEvent::Stir));
        sleep(FAST).await;
        assert_eq!(s.events.try_recv(), Ok(NetEvent::Changed));
    }
}
