//! Keeps the list of phones on a cable.

use std::collections::{HashMap, HashSet};
use std::future::pending;
use std::path::Path;
use std::pin::Pin;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_logic_host::address::PHONE_PORT;
use calm_logic_host::settings::this_os;
use tokio::io::AsyncReadExt;
use tokio::sync::mpsc::{UnboundedReceiver, UnboundedSender, unbounded_channel};
use tokio::sync::oneshot;
use tokio::time::{Instant, sleep_until};

use super::{AdbDevice, TrackParser, UsbPhone, UsbState, adb_commands, parse_devices, parse_forward_port, parse_forwards, usb_host};
use crate::lock;
use crate::process::{output, quiet};
use crate::sweep::{LanPhone, peek_phone};
use crate::timer::Task;

/// How often the device list is checked by hand besides `adb track-devices`, which tells of a plug
/// or unplug as it happens. Without adb this only looks again for adb, every [`LOOK_AGAIN`].
const SAFETY_POLL: Duration = Duration::from_secs(60);
/// The same while `adb track-devices` runs and has spoken.
const SAFETY_TRACKED: Duration = Duration::from_secs(10 * 60);
/// The first wait before `adb track-devices` starts again after it ended; doubled each time it ends
/// without a word.
const TRACK_RESTART: Duration = Duration::from_secs(1);
const TRACK_RESTART_MAX: Duration = Duration::from_secs(60);
/// After this many ends in a row without a word, adb is taken as gone and looked for again later.
const TRACK_GIVE_UP: u32 = 6;
/// How often adb is looked for again when it was not found, in case it was installed since.
const LOOK_AGAIN: Duration = Duration::from_secs(5 * 60);
const PEEK_EVERY: Duration = Duration::from_secs(2 * 60);
const PEEK_RETRY: Duration = Duration::from_secs(10);
const PEEK_RETRY_MAX: Duration = Duration::from_secs(60);
const ADB_TIMEOUT: Duration = Duration::from_secs(5);
const ADB_MOST: u64 = 1024 * 1024;

type Later<T> = Pin<Box<dyn Future<Output = T> + Send>>;

/// adb and the phones behind it, so tests can stand in for both.
pub(super) trait Cable: Send + Sync + 'static {
    /// Where adb may be, only paths that are there.
    fn commands(&self) -> Vec<String>;
    /// What adb prints, or `None` when it fails.
    fn run(&self, bin: &str, args: &[&str]) -> Later<Option<String>>;
    /// A long-running adb: its output goes to `out`, which is dropped when it ends.
    fn track(&self, bin: &str, args: &[&str], out: UnboundedSender<Vec<u8>>) -> Task;
    fn peek(&self, port: u16) -> Later<Option<LanPhone>>;
}

struct RealCable;

impl Cable for RealCable {
    fn commands(&self) -> Vec<String> {
        let home = std::env::home_dir().unwrap_or_default();
        let mut commands = adb_commands(this_os(), |name| std::env::var(name).ok(), &home.to_string_lossy());
        commands.retain(|bin| !bin.contains(['/', '\\']) || Path::new(bin).exists());
        commands
    }

    fn run(&self, bin: &str, args: &[&str]) -> Later<Option<String>> {
        let mut command = quiet(bin);
        command.args(args);
        Box::pin(async move { output(command, ADB_TIMEOUT, ADB_MOST).await.filter(|printed| printed.ok).map(|printed| printed.text) })
    }

    fn track(&self, bin: &str, args: &[&str], out: UnboundedSender<Vec<u8>>) -> Task {
        let mut command = quiet(bin);
        command.args(args);
        Task::spawn(async move {
            let Ok(mut child) = command.spawn() else { return };
            let Some(mut stdout) = child.stdout.take() else { return };
            let mut chunk = vec![0; 8192];
            while let Ok(read @ 1..) = stdout.read(&mut chunk).await {
                if out.send(chunk[..read].to_vec()).is_err() {
                    return;
                }
            }
            let _ = child.wait().await;
        })
    }

    fn peek(&self, port: u16) -> Later<Option<LanPhone>> {
        Box::pin(peek_phone("127.0.0.1".into(), port))
    }
}

/// The phone key a live session over a host has, so a connected phone is not peeked again.
pub(crate) type SessionOn = Box<dyn Fn(&str) -> Option<String> + Send + Sync>;

#[derive(Default)]
struct Seen {
    adb: Option<String>,
    devices: Vec<AdbDevice>,
    phones: Vec<UsbPhone>,
}

enum Job {
    /// A fresh `adb devices` list; the sender hears when it is done.
    Poll(oneshot::Sender<()>),
    PhoneConnected,
}

/// Finds adb, follows `adb track-devices` (one long-running adb rather than `adb devices` on a
/// timer), forwards each phone's link port (reusing a forward that is already there) and reads each
/// phone's key with a handshake peek. It stops when dropped.
pub struct UsbRoutes {
    seen: Arc<Mutex<Seen>>,
    jobs: UnboundedSender<Job>,
    _work: Task,
}

impl UsbRoutes {
    /// `on_change` runs when the list, or what adb says of a device, changes.
    pub(crate) fn start(session_on: SessionOn, on_change: impl Fn() + Send + 'static) -> Self {
        Self::over(RealCable, session_on, on_change)
    }

    pub(super) fn over(cable: impl Cable, session_on: SessionOn, on_change: impl Fn() + Send + 'static) -> Self {
        let seen = Arc::new(Mutex::new(Seen::default()));
        let (jobs, receiver) = unbounded_channel();
        let worker = Worker {
            cable: Box::new(cable),
            session_on,
            on_change: Box::new(on_change),
            seen: seen.clone(),
            looked_at: None,
            peeked: HashMap::new(),
            tracker: None,
            track_quiet: 0,
            track_long: true,
            restart_at: None,
            peek_at: None,
            listed_at: None,
        };
        Self { seen, jobs, _work: Task::spawn(worker.run(receiver)) }
    }

    pub fn list(&self) -> Vec<UsbPhone> {
        lock(&self.seen).phones.clone()
    }

    pub fn state(&self) -> UsbState {
        let seen = lock(&self.seen);
        UsbState { adb: seen.adb.is_some(), devices: seen.devices.clone() }
    }

    /// adb and the serial of the phone with key `fingerprint` on the cable now, for Dev Mode's
    /// installs, logs and shell.
    pub fn adb_for(&self, fingerprint: &str) -> Option<(String, String)> {
        let seen = lock(&self.seen);
        let phone = seen.phones.iter().find(|phone| phone.fingerprint.as_deref() == Some(fingerprint))?;
        Some((seen.adb.clone()?, phone.serial.clone()))
    }

    /// Lists the devices with `adb devices -l` and brings the forwards up to date. Runs whether or
    /// not it is awaited.
    pub fn poll(&self) -> impl Future<Output = ()> + Send + use<> {
        let (done, finished) = oneshot::channel();
        let _ = self.jobs.send(Job::Poll(done));
        async move { drop(finished.await) }
    }

    /// A phone just connected somewhere: one on the cable whose key was not read yet likely answers
    /// now, so it is read now.
    pub fn phone_connected(&self) {
        let _ = self.jobs.send(Job::PhoneConnected);
    }
}

#[derive(Clone)]
struct Peeked {
    host: String,
    fingerprint: Option<String>,
    name: Option<String>,
    /// `None`: read again now.
    at: Option<Instant>,
    misses: u32,
}

impl Peeked {
    /// When the key is due to be read again: one that was read after [`PEEK_EVERY`], one that was
    /// not after [`PEEK_RETRY`], then less often, up to [`PEEK_RETRY_MAX`].
    fn due(&self) -> Option<Instant> {
        let wait = match self.fingerprint {
            Some(_) => PEEK_EVERY,
            None => PEEK_RETRY.saturating_mul(1 << self.misses.saturating_sub(1).min(8)).min(PEEK_RETRY_MAX),
        };
        Some(self.at? + wait)
    }
}

struct Tracker {
    chunks: UnboundedReceiver<Vec<u8>>,
    parser: TrackParser,
    heard: bool,
    _task: Task,
}

/// Where the next device list comes from.
enum List {
    Ask,
    Given(Vec<AdbDevice>),
}

struct Worker {
    cable: Box<dyn Cable>,
    session_on: SessionOn,
    on_change: Box<dyn Fn() + Send>,
    seen: Arc<Mutex<Seen>>,
    looked_at: Option<Instant>,
    peeked: HashMap<String, Peeked>,
    tracker: Option<Tracker>,
    track_quiet: u32,
    /// Whether to ask for the long list (`-l`); an adb too old for it is asked without.
    track_long: bool,
    restart_at: Option<Instant>,
    peek_at: Option<Instant>,
    /// When adb was last asked for the list.
    listed_at: Option<Instant>,
}

async fn at(when: Option<Instant>) {
    match when {
        Some(when) => sleep_until(when).await,
        None => pending().await,
    }
}

async fn chunk(tracker: &mut Option<Tracker>) -> Option<Vec<u8>> {
    match tracker {
        Some(tracker) => tracker.chunks.recv().await,
        None => pending().await,
    }
}

impl Worker {
    async fn run(mut self, mut jobs: UnboundedReceiver<Job>) {
        loop {
            let mut waiting = Vec::new();
            let safety_at = self.safety_at();
            let mut list = tokio::select! {
                job = jobs.recv() => match job {
                    Some(job) => self.taken(job, &mut waiting),
                    None => return,
                },
                chunk = chunk(&mut self.tracker) => match chunk {
                    Some(chunk) => self.tracked(&chunk).map(List::Given),
                    None => self.track_ended().then(|| List::Given(Vec::new())),
                },
                () = at(self.restart_at) => {
                    self.restart_at = None;
                    // Whatever changed while it was down comes in its first message.
                    self.follow();
                    None
                }
                () = at(self.peek_at) => {
                    self.peek_at = None;
                    if self.key_due() {
                        Some(List::Given(lock(&self.seen).devices.clone()))
                    } else {
                        self.peek_later();
                        None
                    }
                }
                () = sleep_until(safety_at) => Some(List::Ask),
            };
            // A later job replaces one still waiting: either way the newest list is what counts.
            while let Ok(job) = jobs.try_recv() {
                list = self.taken(job, &mut waiting).or(list);
            }
            if let Some(list) = list {
                self.step(list).await;
            }
            for done in waiting {
                let _ = done.send(());
            }
        }
    }

    fn taken(&mut self, job: Job, waiting: &mut Vec<oneshot::Sender<()>>) -> Option<List> {
        match job {
            Job::Poll(done) => {
                waiting.push(done);
                Some(List::Ask)
            }
            Job::PhoneConnected => {
                let mut any = false;
                for peeked in self.peeked.values_mut().filter(|peeked| peeked.fingerprint.is_none()) {
                    peeked.at = None;
                    any = true;
                }
                any.then(|| List::Given(lock(&self.seen).devices.clone()))
            }
        }
    }

    async fn find_adb(&mut self) -> Option<String> {
        let known = lock(&self.seen).adb.clone();
        if known.is_some() || self.looked_at.is_some_and(|looked| looked.elapsed() < LOOK_AGAIN) {
            return known;
        }
        self.looked_at = Some(Instant::now());
        for bin in self.cable.commands() {
            if self.cable.run(&bin, &["version"]).await.is_some() {
                lock(&self.seen).adb = Some(bin.clone());
                return Some(bin);
            }
        }
        None
    }

    /// When the list is checked by hand next. A tracker that ends after a long run makes it due at once.
    fn safety_at(&self) -> Instant {
        let tracked = self.tracker.as_ref().is_some_and(|tracker| tracker.heard);
        let every = if tracked { SAFETY_TRACKED } else { SAFETY_POLL };
        self.listed_at.map_or_else(Instant::now, |listed| listed + every)
    }

    async fn step(&mut self, list: List) {
        if matches!(list, List::Ask) {
            self.listed_at = Some(Instant::now());
        }
        let had_adb = lock(&self.seen).adb.is_some();
        let adb = self.find_adb().await;
        let devices = match (list, &adb) {
            (List::Given(devices), _) => devices,
            (List::Ask, Some(adb)) => self.cable.run(adb, &["devices", "-l"]).await.map(|out| parse_devices(&out)).unwrap_or_default(),
            (List::Ask, None) => Vec::new(),
        };
        let phones = match &adb {
            Some(adb) => self.forward(adb, &devices).await,
            None => Vec::new(),
        };
        let plugged: HashSet<&str> = phones.iter().map(|phone| phone.serial.as_str()).collect();
        self.peeked.retain(|serial, _| plugged.contains(serial.as_str()));
        // The note in Settings follows adb and each device's state too, such as a phone that still has to allow debugging.
        let states = |devices: &[AdbDevice]| devices.iter().map(|d| (d.serial.clone(), d.state.clone())).collect::<Vec<_>>();
        let changed = {
            let mut seen = lock(&self.seen);
            let changed = seen.phones != phones || states(&seen.devices) != states(&devices) || had_adb != adb.is_some();
            seen.phones = phones;
            seen.devices = devices;
            changed
        };
        if changed {
            (self.on_change)();
        }
        self.follow();
        self.peek_later();
    }

    /// The phones ready on the cable, each with its link port forwarded and its key read.
    async fn forward(&mut self, adb: &str, devices: &[AdbDevice]) -> Vec<UsbPhone> {
        let ready: Vec<_> = devices.iter().filter(|device| device.state == "device" && device.is_cabled()).collect();
        if ready.is_empty() {
            return Vec::new();
        }
        let forwards = parse_forwards(&self.cable.run(adb, &["forward", "--list"]).await.unwrap_or_default());
        let link_port = format!("tcp:{PHONE_PORT}");
        let mut phones = Vec::new();
        for device in ready {
            let port = match forwards.get(&device.serial) {
                Some(port) => Some(*port),
                None => {
                    let made = self.cable.run(adb, &["-s", &device.serial, "forward", "tcp:0", &link_port]).await;
                    made.and_then(|out| parse_forward_port(&out))
                }
            };
            let Some(port) = port else { continue };
            let known = self.identify(&device.serial, port).await;
            let name = known.name.or_else(|| device.model.clone()).unwrap_or_else(|| "Android phone".into());
            phones.push(UsbPhone { serial: device.serial.clone(), name, host: known.host, fingerprint: known.fingerprint });
        }
        phones
    }

    /// The phone's key at `port`, read once in a while; a phone whose session runs over it is not
    /// peeked.
    async fn identify(&mut self, serial: &str, port: u16) -> Peeked {
        let host = usb_host(port);
        let now = Instant::now();
        let cached = self.peeked.get(serial).filter(|cached| cached.host == host).cloned();
        let known = if let Some(live) = (self.session_on)(&host) {
            let name =
                self.peeked.get(serial).filter(|cached| cached.fingerprint.as_ref() == Some(&live)).and_then(|cached| cached.name.clone());
            Peeked { host, fingerprint: Some(live), name, at: Some(now), misses: 0 }
        } else if let Some(cached) = cached.as_ref().filter(|cached| cached.due().is_some_and(|due| now < due)) {
            cached.clone()
        } else {
            let found = self.cable.peek(port).await;
            let misses = if found.is_some() { 0 } else { cached.map_or(0, |cached| cached.misses) + 1 };
            let (name, fingerprint) = found.map(|phone| (phone.name, phone.fingerprint)).unzip();
            Peeked { host, fingerprint: fingerprint.flatten(), name, at: Some(now), misses }
        };
        self.peeked.insert(serial.to_owned(), known.clone());
        known
    }

    /// Starts `adb track-devices` once adb is known, so a plug or unplug is heard as it happens.
    fn follow(&mut self) {
        if self.tracker.is_some() || self.restart_at.is_some() {
            return;
        }
        let Some(adb) = lock(&self.seen).adb.clone() else { return };
        let args: &[&str] = if self.track_long { &["track-devices", "-l"] } else { &["track-devices"] };
        let (out, chunks) = unbounded_channel();
        let task = self.cable.track(&adb, args, out);
        self.tracker = Some(Tracker { chunks, parser: TrackParser::default(), heard: false, _task: task });
    }

    /// The newest list in what the tracker printed.
    fn tracked(&mut self, chunk: &[u8]) -> Option<Vec<AdbDevice>> {
        let tracker = self.tracker.as_mut()?;
        let list = tracker.parser.push(chunk).pop()?;
        tracker.heard = true;
        self.track_quiet = 0;
        Some(parse_devices(&list))
    }

    /// Whether adb is given up on.
    fn track_ended(&mut self) -> bool {
        let heard = self.tracker.take().is_some_and(|tracker| tracker.heard);
        if !heard {
            self.track_quiet += 1;
            // An adb older than `track-devices -l` ends at once: the next try asks without -l, and the one after with it again.
            self.track_long = !self.track_long;
        }
        if self.track_quiet >= TRACK_GIVE_UP {
            // adb is gone or broken: look for it again after LOOK_AGAIN, as at the start.
            self.track_quiet = 0;
            lock(&self.seen).adb = None;
            self.looked_at = Some(Instant::now());
            // `step` compares with what it finds, so the note's change is told here.
            (self.on_change)();
            return true;
        }
        self.restart_at = Some(Instant::now() + TRACK_RESTART.saturating_mul(1 << self.track_quiet).min(TRACK_RESTART_MAX));
        false
    }

    /// Whether a phone's key is to be read now. A session over the cable proves its phone's key, so
    /// that one is put off without starting adb.
    fn key_due(&mut self) -> bool {
        let now = Instant::now();
        let mut due = false;
        for peeked in self.peeked.values_mut() {
            let live = (self.session_on)(&peeked.host);
            if live.is_some() && live == peeked.fingerprint {
                peeked.at = Some(now);
            } else {
                due |= peeked.due().is_none_or(|at| at <= now);
            }
        }
        due
    }

    /// The key of a phone on the cable is read again when due, without a timer otherwise.
    fn peek_later(&mut self) {
        let due = self.peeked.values().map(|peeked| peeked.due().unwrap_or_else(Instant::now)).min();
        self.peek_at = due.map(|due| due.max(Instant::now() + Duration::from_secs(1)));
    }
}

#[cfg(test)]
mod tests {
    use std::sync::atomic::{AtomicUsize, Ordering};

    use tokio::time::{advance, sleep};

    use super::super::tests::message;
    use super::*;

    /// The arguments a tracker was started with, and its output while it runs.
    type Tracker = (String, Option<UnboundedSender<Vec<u8>>>);

    #[derive(Default)]
    struct Fake {
        /// adb as the tests want it; `None` when it is not there.
        adb: Option<&'static str>,
        devices: Mutex<String>,
        forwards: &'static str,
        made: &'static [(&'static str, &'static str)],
        phones: Mutex<HashMap<u16, LanPhone>>,
        calls: Mutex<Vec<String>>,
        peeks: AtomicUsize,
        trackers: Mutex<Vec<Tracker>>,
    }

    impl Cable for Arc<Fake> {
        fn commands(&self) -> Vec<String> {
            vec!["/broken/adb".into(), "/sdk/adb".into()]
        }

        fn run(&self, bin: &str, args: &[&str]) -> Later<Option<String>> {
            lock(&self.calls).push(format!("{bin} {}", args.join(" ")));
            let answer = match args {
                _ if self.adb != Some(bin) => None,
                ["version"] => Some("Android Debug Bridge version 1.0.41".into()),
                ["devices", _] => Some(lock(&self.devices).clone()),
                ["forward", _] => Some(self.forwards.into()),
                ["-s", serial, ..] => self.made.iter().find(|(made, _)| made == serial).map(|(_, port)| port.to_string()),
                _ => None,
            };
            Box::pin(async { answer })
        }

        fn track(&self, _bin: &str, args: &[&str], out: UnboundedSender<Vec<u8>>) -> Task {
            lock(&self.trackers).push((args.join(" "), Some(out)));
            Task::spawn(async {})
        }

        fn peek(&self, port: u16) -> Later<Option<LanPhone>> {
            self.peeks.fetch_add(1, Ordering::Relaxed);
            let phone = lock(&self.phones).get(&port).cloned();
            Box::pin(async { phone })
        }
    }

    impl Fake {
        fn with(devices: &str) -> Self {
            let fake = Self { adb: Some("/sdk/adb"), forwards: "AAA tcp:41234 tcp:47811\n", ..Default::default() };
            *lock(&fake.devices) = devices.into();
            fake
        }

        fn answers(&self, port: u16) {
            let phone = LanPhone { name: "Pixel".into(), fingerprint: Some("aa11".into()), addresses: vec![], port };
            lock(&self.phones).insert(port, phone);
        }

        fn calls(&self, of: &str) -> usize {
            lock(&self.calls).iter().filter(|call| call.contains(of)).count()
        }

        fn started(&self) -> usize {
            lock(&self.trackers).len()
        }

        /// What the newest tracker prints.
        fn print(&self, list: &str) {
            let trackers = lock(&self.trackers);
            trackers.last().unwrap().1.as_ref().unwrap().send(message(list)).unwrap();
        }

        /// The newest tracker ends.
        fn end(&self) {
            lock(&self.trackers).last_mut().unwrap().1 = None;
        }
    }

    fn start(fake: Fake) -> (Arc<Fake>, UsbRoutes, Arc<AtomicUsize>) {
        let (fake, changes) = (Arc::new(fake), Arc::new(AtomicUsize::new(0)));
        let count = changes.clone();
        let usb = UsbRoutes::over(fake.clone(), Box::new(|_| None), move || {
            count.fetch_add(1, Ordering::Relaxed);
        });
        (fake, usb, changes)
    }

    async fn settle() {
        sleep(Duration::from_millis(1)).await;
    }

    fn hosts(usb: &UsbRoutes) -> Vec<(String, Option<String>)> {
        usb.list().into_iter().map(|phone| (phone.host, phone.fingerprint)).collect()
    }

    #[tokio::test(start_paused = true)]
    async fn a_plugged_in_phone_gets_a_forward_and_its_key_is_read() {
        let (fake, usb, changes) = start(Fake {
            made: &[("BBB", "41500\n")],
            ..Fake::with(
                "List of devices attached\nAAA device usb:1-1 model:Pixel_6\nBBB device usb:1-2 model:Nord\nCCC unauthorized usb:1-3\n",
            )
        });
        fake.answers(41234);
        settle().await;
        assert_eq!(fake.calls("-s BBB forward tcp:0 tcp:47811"), 1);
        assert_eq!(fake.calls("-s AAA"), 0, "the forward that was there is used");
        let phone = |serial: &str, name: &str, host: &str, key: Option<&str>| UsbPhone {
            serial: serial.into(),
            name: name.into(),
            host: host.into(),
            fingerprint: key.map(str::to_owned),
        };
        // Nord's key is not read yet (the app is off, say): it is listed, but no phone dials it.
        assert_eq!(usb.list(), [phone("AAA", "Pixel", "usb:41234", Some("aa11")), phone("BBB", "Nord", "usb:41500", None)]);
        assert_eq!(usb.adb_for("aa11"), Some(("/sdk/adb".into(), "AAA".into())));
        assert_eq!((changes.load(Ordering::Relaxed), fake.peeks.load(Ordering::Relaxed)), (1, 2));

        // The next poll does not read the keys again, and nothing changed.
        usb.poll().await;
        assert_eq!((changes.load(Ordering::Relaxed), fake.peeks.load(Ordering::Relaxed)), (1, 2));

        *lock(&fake.devices) = "List of devices attached\n".into();
        usb.poll().await;
        assert_eq!(usb.list(), []);
    }

    #[tokio::test(start_paused = true)]
    async fn without_adb_nothing_runs_again_for_minutes() {
        let (fake, usb, _) = start(Fake::default());
        usb.poll().await;
        sleep(Duration::from_secs(4 * 60)).await;
        assert_eq!(*lock(&fake.calls), ["/broken/adb version", "/sdk/adb version"]);
        assert_eq!((usb.state().adb, fake.started()), (false, 0));
        sleep(Duration::from_secs(2 * 60)).await;
        assert_eq!(fake.calls("version"), 4, "it may have been installed since");
    }

    #[tokio::test(start_paused = true)]
    async fn a_plug_and_an_unplug_come_from_track_devices_not_from_a_timer() {
        let (fake, usb, changes) = start(Fake::with("List of devices attached\n"));
        fake.answers(41234);
        settle().await;
        assert_eq!(lock(&fake.trackers)[0].0, "track-devices -l");
        let listed = fake.calls("devices -l");

        fake.print("AAA\tdevice usb:1-1 model:Pixel_6\n");
        settle().await;
        assert_eq!(hosts(&usb), [("usb:41234".into(), Some("aa11".into()))]);
        fake.print("");
        settle().await;
        assert_eq!(hosts(&usb), []);
        // adb found, the plug, the unplug.
        assert_eq!(changes.load(Ordering::Relaxed), 3);

        sleep(Duration::from_secs(5 * 60)).await;
        assert_eq!(fake.calls("devices -l"), listed);
        assert_eq!(fake.started(), 1);
        drop(usb);
        settle().await;
        assert!(lock(&fake.trackers)[0].1.as_ref().unwrap().is_closed());
    }

    #[tokio::test(start_paused = true)]
    async fn the_list_is_checked_by_hand_less_often_while_track_devices_speaks() {
        let (fake, _usb, _) = start(Fake::with("List of devices attached\n"));
        let listed = || fake.calls("devices -l");
        settle().await;
        fake.print("");
        sleep(Duration::from_secs(35 * 60)).await;
        assert_eq!(listed(), 4, "at the start, then every 10 minutes");
        // It ends: a list at once, then one a minute until the next one speaks.
        fake.end();
        settle().await;
        assert_eq!(listed(), 5);
        sleep(Duration::from_secs(3 * 60 + 1)).await;
        assert_eq!((listed(), fake.started()), (8, 2));
        fake.print("");
        sleep(Duration::from_secs(9 * 60)).await;
        assert_eq!(listed(), 8);
    }

    #[tokio::test(start_paused = true)]
    async fn a_key_is_read_again_every_two_minutes_but_not_while_a_session_runs_over_the_cable() {
        let fake = Arc::new(Fake::with("List of devices attached\nAAA device usb:1-1\n"));
        fake.answers(41234);
        let live = Arc::new(Mutex::new(None::<String>));
        let session = live.clone();
        let _usb = UsbRoutes::over(fake.clone(), Box::new(move |_| lock(&session).clone()), || {});
        settle().await;
        fake.print("AAA\tdevice usb:1-1\n");
        let asked = || (fake.peeks.load(Ordering::Relaxed), fake.calls("forward --list"));
        settle().await;
        assert_eq!(asked(), (1, 2));
        sleep(PEEK_EVERY + Duration::from_secs(1)).await;
        assert_eq!(asked(), (2, 3));
        *lock(&live) = Some("aa11".into());
        sleep(PEEK_EVERY * 2).await;
        assert_eq!(asked(), (2, 3));
        *lock(&live) = None;
        sleep(PEEK_EVERY).await;
        assert_eq!(asked(), (3, 4));
    }

    #[tokio::test(start_paused = true)]
    async fn track_devices_that_ends_starts_again_slower_each_time_it_said_nothing() {
        let (fake, usb, _) = start(Fake::with("List of devices attached\n"));
        settle().await;
        // It spoke, then ended (adb kill-server, say): back a second later.
        fake.print("");
        fake.end();
        settle().await;
        advance(Duration::from_millis(990)).await;
        settle().await;
        assert_eq!(fake.started(), 1);
        sleep(Duration::from_millis(20)).await;
        assert_eq!(fake.started(), 2);

        // An adb too old for -l ends at once: asked again without it, after a longer wait.
        fake.end();
        sleep(Duration::from_millis(1990)).await;
        assert_eq!(fake.started(), 2);
        sleep(Duration::from_millis(20)).await;
        assert_eq!(lock(&fake.trackers)[2].0, "track-devices");
        assert!(usb.state().adb);
    }

    #[tokio::test(start_paused = true)]
    async fn track_devices_that_never_speaks_is_given_up_on() {
        let (fake, usb, _) = start(Fake::with("List of devices attached\n"));
        settle().await;
        for _ in 0..6 {
            fake.end();
            sleep(Duration::from_secs(61)).await;
        }
        let (started, versions) = (fake.started(), fake.calls("version"));
        assert_eq!((usb.state().adb, started), (false, 6));
        // No spawn loop when adb is broken.
        sleep(Duration::from_secs(3 * 60)).await;
        assert_eq!((fake.started(), fake.calls("version")), (started, versions));
    }

    #[tokio::test(start_paused = true)]
    async fn a_key_that_was_not_read_is_read_again_when_a_phone_connects_or_when_due() {
        let (fake, usb, _) = start(Fake::with("List of devices attached\nAAA device usb:1-1\n"));
        settle().await;
        assert_eq!((fake.peeks.load(Ordering::Relaxed), hosts(&usb)), (1, vec![("usb:41234".into(), None)]));
        // Not read again until 10 s went by, then 20 s.
        sleep(Duration::from_secs(9)).await;
        assert_eq!(fake.peeks.load(Ordering::Relaxed), 1);
        sleep(Duration::from_secs(2)).await;
        assert_eq!(fake.peeks.load(Ordering::Relaxed), 2);
        // The app came up and the phone connected over Wi-Fi: its key is read on the cable now.
        fake.answers(41234);
        usb.phone_connected();
        settle().await;
        assert_eq!((fake.peeks.load(Ordering::Relaxed), hosts(&usb)), (3, vec![("usb:41234".into(), Some("aa11".into()))]));
    }
}
