//! Watches the local network for `_calmos._tcp`, this computer's own Wi-Fi, the tailnet and the USB
//! cable for phones.

use std::collections::{HashMap, HashSet};
use std::pin::Pin;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_logic_host::address::PHONE_PORT;
use calm_types::bridge::{Candidate, PathKind};
use tokio::sync::mpsc::{UnboundedReceiver, UnboundedSender, unbounded_channel};
use tokio::sync::oneshot;
use tokio::time::{Instant, sleep_until, timeout_at};

use crate::candidates::merge_candidates;
use crate::hosts::path_of;
use crate::interfaces::own_v4;
use crate::lock;
use crate::mdns::Mdns;
use crate::store::PairedPhone;
use crate::sweep::{LanPhone, peek_phone, sweep_lan, sweep_targets};
use crate::tailscale::{Tailscale, TailscalePeer};
use crate::timer::Task;
use crate::usb::{UsbPhone, UsbRoutes, UsbState};

const PEEK_EVERY: Duration = Duration::from_secs(2 * 60);
/// How soon a tailnet phone that did not answer the key read is tried again.
const PEEK_RETRY: Duration = Duration::from_secs(10);
/// How often the Wi-Fi is swept while every paired phone is connected over it.
const SETTLED_SWEEP: Duration = Duration::from_secs(5 * 60);
/// The first sweep after a start comes this soon (mDNS answers first) ...
const SWEEP_START: Duration = Duration::from_secs(5);
/// ... the next this long after it, each wait after that twice the one before ...
const SWEEP_FIRST: Duration = Duration::from_secs(30);
/// ... up to this. A phone that turns up meanwhile is found by mDNS, the tailnet, the cable, Nearby,
/// or its own dials.
const SWEEP_MAX: Duration = Duration::from_secs(15 * 60);
/// The pairing page asks for a fresh look every `PAIRING_REFRESH_MS`; a sweep or tailnet read for it
/// never comes sooner than this after the last (a timer's jitter, two pages open).
const PAIRING_MIN_GAP: Duration = Duration::from_secs(12);
/// The tailnet through the LocalAPI, while some paired phone is away or on Tailscale.
const TAILNET_API: Duration = Duration::from_secs(60);
/// The tailnet otherwise: through the LocalAPI with every phone on the cable or Wi-Fi or none
/// paired, or through the CLI.
const TAILNET_SLOW: Duration = Duration::from_secs(5 * 60);

/// A paired phone, and the address its session runs over while connected.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct LinkView {
    pub id: String,
    pub name: String,
    pub host: Option<String>,
}

/// Why [`Discovery::refresh`] is asked for.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Refresh {
    /// A change of network, a wake: everything now, the sweep's backoff from the start, the
    /// LocalAPI looked for again.
    Network,
    /// The pairing page, every `PAIRING_REFRESH_MS`: mDNS asked again, and a sweep and a tailnet
    /// read unless one ran in the last 12 s.
    Pairing,
}

/// The list of phones changed.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct DiscoveryEvent;

/// What a [`crate::PhoneLink`] asks of discovery.
pub trait Sightings: Send + Sync {
    /// Phones on the same Wi-Fi: what mDNS sees, plus what the sweep found that mDNS did not.
    fn lan_phones(&self) -> Vec<LanPhone>;
    fn tailnet_phones(&self) -> Vec<TailscalePeer>;
    fn usb_phones(&self) -> Vec<UsbPhone>;
    /// Whether mDNS showed the phone with this key since the network last changed.
    fn mdns_saw(&self, fingerprint: &str) -> bool;
}

/// The wait before the sweep after one that waited `previous`.
fn next_sweep(previous: Duration) -> Duration {
    (previous * 2).clamp(SWEEP_FIRST, SWEEP_MAX)
}

/// Every paired phone is connected over the cable or the same Wi-Fi.
fn settled(links: &[LinkView]) -> bool {
    let near = |link: &LinkView| link.host.as_deref().is_some_and(|host| matches!(path_of(host), PathKind::Lan | PathKind::Usb));
    !links.is_empty() && links.iter().all(near)
}

/// How long until the tailnet is read again. Through the LocalAPI (no process), every minute while
/// it may tell of something: a phone that is away coming online, or how a Tailscale session runs.
/// The CLI starts a process each time, so with it, and while no phone is paired or every phone is
/// on the cable or the same Wi-Fi, only every few minutes; a change of network, a wake and the
/// pairing page read it sooner.
fn tailnet_every(has_api: bool, links: &[LinkView]) -> Duration {
    if has_api && !links.is_empty() && !settled(links) { TAILNET_API } else { TAILNET_SLOW }
}

/// Whether the sweep timer sweeps the Wi-Fi now. Only while mDNS sees no phone or the sweep found
/// one, as mDNS tracks phones by itself; and once every paired phone is connected over Wi-Fi, only
/// every few minutes. A phone that drops or moves to Tailscale brings the next tick back.
fn sweep_due(mdns: usize, swept: usize, links: &[LinkView], since_last: Option<Duration>) -> bool {
    (mdns == 0 || swept > 0) && (!settled(links) || since_last.is_none_or(|since| since >= SETTLED_SWEEP))
}

/// Development only: `CALMOS_EXTRA_PHONES="Fake Pixel@127.0.0.1:47811"` lists phones that mDNS
/// cannot see, such as the fake phone on a host that blocks multicast. Comma separated.
fn extra_phones(list: &str) -> Vec<LanPhone> {
    let phone = |entry: &str| {
        let (name, address) = entry.trim().rsplit_once('@')?;
        let (host, port) = address.split_once(':')?;
        let port = port.parse().ok()?;
        (!name.is_empty() && !host.is_empty()).then(|| LanPhone {
            name: name.into(),
            fingerprint: None,
            addresses: vec![host.into()],
            port,
        })
    };
    list.split(',').filter_map(phone).collect()
}

type Later<T> = Pin<Box<dyn Future<Output = T> + Send>>;

#[derive(Default)]
struct Tailnet {
    peers: Vec<TailscalePeer>,
    /// Tailscale answered.
    here: bool,
    has_api: bool,
}

/// The network, so tests can stand in for it.
trait Network: Send + Sync + 'static {
    fn own_v4(&self) -> Vec<String>;
    fn sweep(&self, targets: Vec<String>) -> Later<Vec<LanPhone>>;
    fn tailnet(&self, fresh: bool) -> Later<Tailnet>;
    fn peek(&self, host: String) -> Later<Option<LanPhone>>;
}

#[derive(Default)]
struct RealNetwork {
    tailscale: Arc<tokio::sync::Mutex<Tailscale>>,
}

impl Network for RealNetwork {
    fn own_v4(&self) -> Vec<String> {
        own_v4()
    }

    fn sweep(&self, targets: Vec<String>) -> Later<Vec<LanPhone>> {
        Box::pin(sweep_lan(targets, PHONE_PORT))
    }

    fn tailnet(&self, fresh: bool) -> Later<Tailnet> {
        let tailscale = self.tailscale.clone();
        Box::pin(async move {
            let mut tailscale = tailscale.lock().await;
            let peers = tailscale.peers(fresh).await;
            Tailnet { peers, here: tailscale.is_here(), has_api: tailscale.has_api() }
        })
    }

    fn peek(&self, host: String) -> Later<Option<LanPhone>> {
        Box::pin(peek_phone(host, PHONE_PORT))
    }
}

struct Peeked {
    fingerprint: Option<String>,
    at: Instant,
}

#[derive(Default)]
struct State {
    tailnet: Tailnet,
    tailnet_at: Option<Instant>,
    /// Phones found by trying this computer's own Wi-Fi subnets, for when mDNS finds none.
    swept: Vec<LanPhone>,
    swept_at: Option<Instant>,
    /// The phone key read at each tailnet address.
    peeked: HashMap<String, Peeked>,
    /// Phones mDNS has shown since the network last changed: there mDNS works, so their coming back
    /// is heard.
    mdns_seen: HashSet<String>,
    /// How many phones mDNS shows now.
    mdns_shown: usize,
}

type Links = Box<dyn Fn() -> Vec<LinkView> + Send + Sync>;

struct Inner {
    network: Box<dyn Network>,
    links: Links,
    changes: UnboundedSender<DiscoveryEvent>,
    extra: Vec<LanPhone>,
    state: Mutex<State>,
    sweeping: AtomicBool,
}

struct SweepAsk {
    /// The backoff starts over.
    restart: bool,
    /// Sweep now, and say when it is done.
    now: Option<oneshot::Sender<()>>,
}

struct TailnetAsk {
    fresh: bool,
    done: oneshot::Sender<()>,
}

/// Looks for phones until it is dropped.
pub struct Discovery {
    inner: Arc<Inner>,
    /// Neither runs in tests.
    mdns: Option<Mdns>,
    usb: Option<UsbRoutes>,
    sweeps: UnboundedSender<SweepAsk>,
    tailnet: UnboundedSender<TailnetAsk>,
    _tasks: [Task; 2],
}

impl Discovery {
    /// `links` tells of the paired phones and their sessions: connected phones are not peeked again.
    pub fn start(links: impl Fn() -> Vec<LinkView> + Send + Sync + 'static) -> (Arc<Self>, UnboundedReceiver<DiscoveryEvent>) {
        let (discovery, changes) = Self::over(RealNetwork::default(), Box::new(links), true);
        (Arc::new(discovery), changes)
    }

    fn over(network: impl Network, links: Links, watch: bool) -> (Self, UnboundedReceiver<DiscoveryEvent>) {
        let (changes, receiver) = unbounded_channel();
        let extra = extra_phones(&std::env::var("CALMOS_EXTRA_PHONES").unwrap_or_default());
        let state = Mutex::default();
        let inner = Arc::new(Inner { network: Box::new(network), links, changes, extra, state, sweeping: AtomicBool::new(false) });
        let mdns = watch.then(|| {
            let weak = Arc::downgrade(&inner);
            Mdns::start(move |phones| {
                if let Some(inner) = weak.upgrade() {
                    inner.note_mdns(phones);
                    inner.changed();
                }
            })
        });
        let usb = watch.then(|| {
            let weak = Arc::downgrade(&inner);
            let session_on = move |host: &str| {
                let links = (weak.upgrade()?.links)();
                links.into_iter().find(|link| link.host.as_deref() == Some(host)).map(|link| link.id)
            };
            let weak = Arc::downgrade(&inner);
            let changed = move || {
                if let Some(inner) = weak.upgrade() {
                    inner.changed();
                }
            };
            UsbRoutes::start(Box::new(session_on), changed)
        });
        let ((sweeps, sweep_asks), (tailnet, tailnet_asks)) = (unbounded_channel(), unbounded_channel());
        let tasks = [Task::spawn(sweep_on(inner.clone(), sweep_asks)), Task::spawn(read_on(inner.clone(), tailnet_asks))];
        (Self { inner, mdns, usb, sweeps, tailnet, _tasks: tasks }, receiver)
    }

    /// A fresh look now. The asking happens at the call; the future is ready once the look is done.
    pub fn refresh(&self, why: Refresh) -> impl Future<Output = ()> + Send + use<> {
        let network = why == Refresh::Network;
        if let Some(mdns) = &self.mdns {
            mdns.ask_again(network);
        }
        let (tailnet_at, swept_at) = {
            let mut state = lock(&self.inner.state);
            if network {
                state.mdns_seen.clear();
            }
            (state.tailnet_at, state.swept_at)
        };
        if let Some(mdns) = self.mdns.as_ref().filter(|_| network) {
            self.inner.note_mdns(&mdns.phones());
        }
        let due = |last: Option<Instant>| network || last.is_none_or(|last| last.elapsed() >= PAIRING_MIN_GAP);
        let mut waiting = Vec::new();
        if due(tailnet_at) {
            let (done, finished) = oneshot::channel();
            let _ = self.tailnet.send(TailnetAsk { fresh: network, done });
            waiting.push(finished);
        }
        let now = (due(swept_at) && !self.inner.sweeping.load(Ordering::Relaxed)).then(|| {
            let (done, finished) = oneshot::channel();
            waiting.push(finished);
            done
        });
        let _ = self.sweeps.send(SweepAsk { restart: network, now });
        let usb = self.usb.as_ref().map(UsbRoutes::poll);
        async move {
            for finished in waiting {
                let _ = finished.await;
            }
            if let Some(usb) = usb {
                usb.await;
            }
        }
    }

    /// The phones to offer for pairing, those in `phones` marked as paired.
    pub fn candidates(&self, phones: &[PairedPhone]) -> Vec<Candidate> {
        merge_candidates(&self.lan_phones(), &self.tailnet_phones(), &self.usb_phones(), phones)
    }

    /// Whether Tailscale answered on this computer the last time the tailnet was read.
    pub fn tailscale_here(&self) -> bool {
        lock(&self.inner.state).tailnet.here
    }

    pub fn usb_state(&self) -> UsbState {
        self.usb.as_ref().map(UsbRoutes::state).unwrap_or_default()
    }

    /// adb and the serial of the phone with this key on the cable now, for Dev Mode.
    pub fn adb_for(&self, fingerprint: &str) -> Option<(String, String)> {
        self.usb.as_ref()?.adb_for(fingerprint)
    }

    /// A phone just connected, not over the cable: one on the cable whose key was not read yet is
    /// read now.
    pub fn phone_connected(&self) {
        if let Some(usb) = &self.usb {
            usb.phone_connected();
        }
    }
}

impl Sightings for Discovery {
    fn lan_phones(&self) -> Vec<LanPhone> {
        let mut found = self.mdns.as_ref().map(Mdns::phones).unwrap_or_default();
        let known: HashSet<_> = found.iter().filter_map(|phone| phone.fingerprint.clone()).collect();
        let swept = lock(&self.inner.state).swept.clone();
        found.extend(swept.into_iter().filter(|phone| phone.fingerprint.as_ref().is_none_or(|id| !known.contains(id))));
        found.extend(self.inner.extra.iter().cloned());
        found
    }

    fn tailnet_phones(&self) -> Vec<TailscalePeer> {
        lock(&self.inner.state).tailnet.peers.clone()
    }

    fn usb_phones(&self) -> Vec<UsbPhone> {
        self.usb.as_ref().map(UsbRoutes::list).unwrap_or_default()
    }

    fn mdns_saw(&self, fingerprint: &str) -> bool {
        lock(&self.inner.state).mdns_seen.contains(fingerprint)
    }
}

async fn sweep_on(inner: Arc<Inner>, mut asks: UnboundedReceiver<SweepAsk>) {
    // Give mDNS a few seconds to answer before sweeping.
    let mut next = Instant::now() + SWEEP_START;
    let mut wait = SWEEP_FIRST;
    loop {
        tokio::select! {
            ask = asks.recv() => {
                let Some(ask) = ask else { return };
                if ask.restart {
                    next = Instant::now() + SWEEP_FIRST;
                    wait = next_sweep(SWEEP_FIRST);
                }
                if let Some(done) = ask.now {
                    inner.sweep().await;
                    let _ = done.send(());
                }
            }
            () = sleep_until(next) => {
                inner.sweep_if_due().await;
                next = Instant::now() + wait;
                wait = next_sweep(wait);
            }
        }
    }
}

/// Reads the tailnet when asked and on its own timer. Asks that come during a read share it, except
/// that one for a fresh read (a change of network) is about something newer than what that read
/// began with, so one fresh read follows, shared by every such ask.
async fn read_on(inner: Arc<Inner>, mut asks: UnboundedReceiver<TailnetAsk>) {
    let mut fresh = true;
    let mut waiting: Vec<oneshot::Sender<()>> = Vec::new();
    loop {
        inner.read_tailnet(fresh).await;
        fresh = false;
        while let Ok(ask) = asks.try_recv() {
            if ask.fresh && !fresh {
                fresh = true;
                for done in waiting.drain(..) {
                    let _ = done.send(());
                }
            }
            waiting.push(ask.done);
        }
        if fresh {
            continue;
        }
        for done in waiting.drain(..) {
            let _ = done.send(());
        }
        let links = (inner.links)();
        let wait = tailnet_every(lock(&inner.state).tailnet.has_api, &links);
        match timeout_at(Instant::now() + wait, asks.recv()).await {
            Ok(Some(ask)) => {
                fresh = ask.fresh;
                waiting.push(ask.done);
            }
            Ok(None) => return,
            Err(_) => {}
        }
        while let Ok(ask) = asks.try_recv() {
            fresh |= ask.fresh;
            waiting.push(ask.done);
        }
    }
}

impl Inner {
    fn note_mdns(&self, phones: &[LanPhone]) {
        let mut state = lock(&self.state);
        state.mdns_seen.extend(phones.iter().filter_map(|phone| phone.fingerprint.clone()));
        state.mdns_shown = phones.len();
    }

    fn changed(&self) {
        let _ = self.changes.send(DiscoveryEvent);
    }

    async fn sweep_if_due(&self) {
        let links = (self.links)();
        let due = {
            let state = lock(&self.state);
            sweep_due(state.mdns_shown, state.swept.len(), &links, state.swept_at.map(|at| at.elapsed()))
        };
        if due {
            self.sweep().await;
        }
    }

    async fn sweep(&self) {
        self.sweeping.store(true, Ordering::Relaxed);
        let before = {
            let mut state = lock(&self.state);
            state.swept_at = Some(Instant::now());
            state.swept.clone()
        };
        // A connected phone is not peeked: it stays listed as it was, or as its session knows it.
        let links = (self.links)();
        let mut kept = Vec::new();
        let mut targets = sweep_targets(&self.network.own_v4());
        targets.retain(|host| {
            let Some(link) = links.iter().find(|link| link.host.as_ref() == Some(host)) else { return true };
            let listed = before.iter().find(|phone| phone.addresses.first() == Some(host) && phone.fingerprint.as_ref() == Some(&link.id));
            kept.push(listed.cloned().unwrap_or_else(|| LanPhone {
                name: link.name.clone(),
                fingerprint: Some(link.id.clone()),
                addresses: vec![host.clone()],
                port: PHONE_PORT,
            }));
            false
        });
        let mut swept = self.network.sweep(targets).await;
        swept.extend(kept);
        swept.sort_by(|a, b| a.addresses.cmp(&b.addresses));
        self.sweeping.store(false, Ordering::Relaxed);
        if swept != before {
            lock(&self.state).swept = swept;
            self.changed();
        }
    }

    async fn read_tailnet(&self, fresh: bool) {
        lock(&self.state).tailnet_at = Some(Instant::now());
        let mut tailnet = self.network.tailnet(fresh).await;
        let connected: Vec<LinkView> = (self.links)().into_iter().filter(|link| link.host.is_some()).collect();
        // Read each phone's key once in a while, so a phone seen on both Wi-Fi and Tailscale is one phone.
        let mut peeks = Vec::new();
        {
            let now = Instant::now();
            let mut state = lock(&self.state);
            for (at, peer) in tailnet.peers.iter_mut().enumerate() {
                let cached = state.peeked.get(&peer.ip);
                let known = cached.and_then(|cached| cached.fingerprint.clone());
                // A connected phone's key is known: its session runs over this address, or a read here found it before.
                let live = connected.iter().find(|link| link.host.as_ref() == Some(&peer.ip) || known.as_ref() == Some(&link.id));
                if let Some(live) = live {
                    peer.fingerprint = Some(live.id.clone());
                    state.peeked.insert(peer.ip.clone(), Peeked { fingerprint: peer.fingerprint.clone(), at: now });
                } else if cached.is_some_and(|cached| now - cached.at < if known.is_some() { PEEK_EVERY } else { PEEK_RETRY }) {
                    // A phone that did not answer is tried again soon: it may just have turned on Computers.
                    peer.fingerprint = known;
                } else {
                    peeks.push((at, now, tokio::spawn(self.network.peek(peer.ip.clone()))));
                }
            }
        }
        for (index, at, peek) in peeks {
            let phone = peek.await.ok().flatten();
            let peer = &mut tailnet.peers[index];
            peer.fingerprint = phone.and_then(|phone| phone.fingerprint);
            lock(&self.state).peeked.insert(peer.ip.clone(), Peeked { fingerprint: peer.fingerprint.clone(), at });
        }
        let changed = {
            let mut state = lock(&self.state);
            let changed = state.tailnet.peers != tailnet.peers;
            state.tailnet = tailnet;
            changed
        };
        if changed {
            self.changed();
        }
    }
}

#[cfg(test)]
mod tests;
