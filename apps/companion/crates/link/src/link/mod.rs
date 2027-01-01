//! One paired phone, kept connected.

use std::sync::{Arc, Mutex, MutexGuard};
use std::time::Duration;

use calm_core::noise::KeyPair;
use calm_core::relay::{RELAY_HOST, RelayAccess};
use calm_core::{Peer, PeerEvents, ReplyCache, Wire};
use calm_logic::routes::{DialReport, phone_wifi};
use calm_logic_mirror::linktiming::ConnectTimes;
use calm_types::Millis;
use calm_types::bridge::{LivePhone, PathKind, PhoneWifi, TailnetVia};
use calm_types::protocol::{Feature, Platform};
use serde_json::{Map, Value, json};
use tokio::sync::Notify;
use tokio::sync::mpsc::{UnboundedReceiver, UnboundedSender, unbounded_channel};
use tokio::time::{Instant, timeout};

use self::dialing::{Dial, MIN_RETRY};
use crate::dial::Rings;
use crate::discovery::{LinkView, Sightings};
use crate::hosts::{LocalNet, is_relayed, path_of, tailnet_via};
use crate::interfaces::local_net;
use crate::live::empty_live;
use crate::pairing::Paired;
use crate::store::PairedPhone;
use crate::timer::Task;
use crate::{lock, now_ms};

mod dialing;
mod routes;
mod session;
#[cfg(test)]
mod tests;

/// How long a move to a better route that did not answer is not tried again at the same addresses.
const MOVE_RETRY: Duration = Duration::from_secs(2 * 60);
/// How long a share waits for its session to move to the same Wi-Fi first ([`PhoneLink::prefer_lan`]).
const PRE_SHARE_WAIT: Duration = Duration::from_millis(1200);

/// What a link needs of the relay: the sign-in ([`crate::RelayAuth`]) and the account connection
/// (`calm_core::relay::account`).
pub trait RelayLocal: Send + Sync {
    /// Where the relay is, the token, and the relay's id for the account; `None` while signed out.
    fn access(&self) -> Option<(RelayAccess, String)>;
    /// The relay turned the token away (401): signed out.
    fn refused(&self);
    /// When the device with this static public key (hex) came onto the account's device list; `None`
    /// while it is not on it.
    fn since(&self, key: &str) -> Option<Millis>;
    /// Calls the phone `to` into the pair's room in `region` on the account connection; false while
    /// that is not open.
    fn call(&self, to: &str, region: &str, pair: bool) -> bool;
}

/// This computer, as phones know it.
pub struct Computer {
    pub key: KeyPair,
    pub name: String,
    pub platform: Platform,
    pub version: String,
    /// What this computer offers right now, for `hello.features`.
    pub features: Box<dyn Fn() -> Vec<Feature> + Send + Sync>,
    pub relay: Option<Arc<dyn RelayLocal>>,
}

/// Questions a link asks its owner. They are asked from the link's own tasks, never inside a call to
/// one of its methods, so the owner may lock its own state to answer.
pub trait LinkHooks: Send + Sync {
    /// Whether the session on `peer` is in the middle of something a route change would end: a screen
    /// share or its consent prompt, a recording, the live camera. The phone stops those when their
    /// session closes, so a move to a better route waits until this says false. Failures never wait.
    fn is_busy(&self, _peer: &Peer) -> bool {
        false
    }

    /// Tailscale names other paired phones hold, so this phone never dials them.
    fn tailnet_names_of_others(&self) -> Vec<String> {
        Vec::new()
    }
}

/// What happened on a link, in order.
#[derive(Debug)]
pub enum LinkEvent {
    /// Every hello: the first after connecting, and again when the phone's features change. The same
    /// message follows as [`Self::Message`].
    Connected { peer: Peer, hello: Wire },
    /// A phone message that is not a reply, after it was taken into the live state.
    Message { peer: Peer, message: Wire },
    /// The session on `peer` ended.
    Disconnected { peer: Peer, reason: Option<String> },
    /// Something the windows show changed.
    Changed,
    /// The phone removed this computer.
    Unpaired,
    /// What the store keeps of the phone changed.
    PhoneUpdated(PairedPhone),
    /// A move to a better route waits for the session to stop being busy: call
    /// [`PhoneLink::release_held`] every second or so until [`PhoneLink::is_route_held`] is false.
    Held,
}

pub type LinkEvents = UnboundedReceiver<LinkEvent>;

/// How the current session began, for the connect notice.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct SessionStart {
    pub just_paired: bool,
    /// When the session before it in this run ended.
    pub away_since: Option<Millis>,
}

/// The addresses a move did not reach, and when.
struct MoveFailed {
    hosts: Vec<String>,
    at: Instant,
}

struct State {
    phone: PairedPhone,
    live: LivePhone,
    peer: Option<Peer>,
    /// The address the current session runs over, or the last one did.
    host: Option<String>,
    start: SessionStart,
    began: Instant,
    /// When the last session in this run ended.
    lost_at: Option<Millis>,
    connects: ConnectTimes,
    next_try: Option<Millis>,
    last_dial: Option<DialReport>,
    /// The next wait between dials.
    retry: Duration,
    /// The next dial.
    timer: Option<Task>,
    /// The move to the cable once a new session settled.
    settle: Option<Task>,
    /// The dial under way, and where it takes addresses found since it began.
    attempting: Option<UnboundedSender<Vec<String>>>,
    /// A kick came in while a dial was running: dial again right after it.
    again: bool,
    stopped: bool,
    /// Whether discovery saw this phone last time it changed.
    visible: bool,
    /// Whether this phone was on the USB cable last time discovery changed.
    plugged: bool,
    /// A move to a better route or a failover dials beside the session.
    rerouting: bool,
    /// Fresh news asked for a reroute while one ran: it runs once that one ends.
    reroute_next: bool,
    /// Calls off the failover under way, once the session it would replace answers again.
    failover: Option<Arc<Notify>>,
    /// The route of a session that just dropped, which may be gone: the next dial goes on every route
    /// at once.
    dropped: Option<PathKind>,
    /// A move to a better route waits for the session to stop being busy.
    held: bool,
    /// The phone's own Wi-Fi addresses, from its last hello or `lan`; `None` while it has not said.
    phone_lan: Option<Vec<String>>,
    /// The last move to the same Wi-Fi that found nothing there.
    lan_failed: Option<MoveFailed>,
    /// The same for a move from the relay to Tailscale.
    tail_failed: Option<MoveFailed>,
    /// The relay account the phone's last hello named.
    phone_relay: Option<String>,
    /// When the phone's account connection opened, as last seen in the device list; `None` while it is
    /// not on it.
    account_since: Option<Millis>,
    /// The session when `account_since` last changed (the phone came back to the account, most likely
    /// on a new network), and how much had come in over it then ([`Peer::inputs`]).
    account_change: Option<(Peer, u64)>,
}

struct Shared {
    computer: Arc<Computer>,
    sightings: Arc<dyn Sightings>,
    hooks: Box<dyn LinkHooks>,
    /// This computer's networks now.
    net: Box<dyn Fn() -> LocalNet + Send + Sync>,
    dial: Dial,
    /// Where relay tries wait for the phone.
    rings: Rings,
    events: UnboundedSender<LinkEvent>,
    /// This phone's last lists, kept across its connections so a list asked again can come back as
    /// `same`.
    replies: ReplyCache,
    state: Mutex<State>,
}

impl Drop for Shared {
    fn drop(&mut self) {
        if let Some(peer) = self.state().peer.take() {
            peer.close();
        }
    }
}

/// Keeps one paired phone connected: dials every known address, backs off, reconnects, and moves to a
/// better route when there is one. Clones share it; it stops with [`Self::stop`] or the last of them.
#[derive(Clone)]
pub struct PhoneLink(Arc<Shared>);

impl PhoneLink {
    /// It does nothing until [`Self::start`] or [`Self::adopt`].
    pub fn new(
        phone: PairedPhone,
        computer: Arc<Computer>,
        sightings: Arc<dyn Sightings>,
        hooks: impl LinkHooks + 'static,
    ) -> (Self, LinkEvents) {
        let rings = Rings::default();
        let dial = dialing::real_dial(computer.clone(), phone.public_key.clone(), rings.clone());
        Self::over(phone, computer, sightings, Box::new(hooks), Box::new(local_net), dial, rings)
    }

    fn over(
        phone: PairedPhone,
        computer: Arc<Computer>,
        sightings: Arc<dyn Sightings>,
        hooks: Box<dyn LinkHooks>,
        net: Box<dyn Fn() -> LocalNet + Send + Sync>,
        dial: Dial,
        rings: Rings,
    ) -> (Self, LinkEvents) {
        let (events, receiver) = unbounded_channel();
        let state = State {
            live: empty_live(&phone),
            peer: None,
            host: None,
            start: SessionStart::default(),
            began: Instant::now(),
            lost_at: None,
            connects: ConnectTimes::default(),
            next_try: None,
            last_dial: None,
            retry: MIN_RETRY,
            timer: None,
            settle: None,
            attempting: None,
            again: false,
            stopped: false,
            visible: false,
            plugged: false,
            rerouting: false,
            reroute_next: false,
            failover: None,
            dropped: None,
            held: false,
            phone_lan: None,
            lan_failed: None,
            tail_failed: None,
            phone_relay: None,
            account_since: computer.relay.as_ref().and_then(|relay| relay.since(&phone.public_key)),
            account_change: None,
            phone,
        };
        let state = Mutex::new(state);
        let shared = Shared { computer, sightings, hooks, net, dial, rings, events, replies: ReplyCache::default(), state };
        (Self(Arc::new(shared)), receiver)
    }

    pub fn start(&self) {
        self.0.schedule(Duration::ZERO);
    }

    /// Ends the session and every dial. The link is of no use after it.
    pub fn stop(&self) {
        let peer = {
            let mut state = self.0.state();
            state.stopped = true;
            state.timer = None;
            state.settle = None;
            state.peer.clone()
        };
        if let Some(peer) = peer {
            peer.close();
            self.0.closed(&peer, None);
        }
    }

    /// Takes over the session a pairing made.
    pub fn adopt(&self, paired: Paired) {
        self.0.adopt(paired.peer, paired.events, &paired.host, true);
    }

    /// Try now: the network changed, the computer woke, or the person asked. Does nothing while
    /// connected.
    pub fn kick(&self) {
        self.0.kick();
    }

    /// Discovery changed. A phone that just turned up on the Wi-Fi or the tailnet is dialed now, not
    /// when the backoff says.
    pub fn discovered(&self) {
        let on = self.0.seen_on();
        let plugged = on.usb;
        let appeared = {
            let mut state = self.0.state();
            // Plugging in counts as turning up even when the phone was already seen on the Wi-Fi.
            let appeared = (on.any() && !state.visible) || (plugged && !state.plugged);
            state.visible = on.any();
            state.plugged = plugged;
            appeared
        };
        if appeared {
            self.kick();
        }
    }

    /// Checks now that the session is still there ([`Peer::probe`]).
    pub fn probe(&self) {
        if let Some(peer) = self.peer() {
            peer.probe();
        }
    }

    /// The computer's networks or the phones it sees changed: the session ends or moves when its route
    /// is gone or a better one is there.
    ///
    /// `fresh` news (this computer changed networks, the phone's Wi-Fi changed) dials addresses that
    /// did not answer a moment ago too, and runs once a move or failover under way ends, since that
    /// began before the news.
    pub fn reroute(&self, fresh: bool) {
        drop(self.0.reroute_soon(fresh));
    }

    /// Before a share starts: a Tailscale or relay session moves to the same Wi-Fi first when the phone
    /// is known to be there, since a share holds the session where it is until it ends. Waits a moment
    /// at most; a move that takes longer is dropped once the share starts, as any move is.
    pub async fn prefer_lan(&self) {
        let far = self.session_host().is_some_and(|host| matches!(path_of(&host), PathKind::Tailscale | PathKind::Relay));
        if far && !self.0.lan_routes().is_empty() {
            let _ = timeout(PRE_SHARE_WAIT, self.0.reroute_soon(false)).await;
        }
    }

    /// Makes the move that waited for the session to stop being busy, once it has, if that route is
    /// still the better one. Cheap to call often.
    pub fn release_held(&self) {
        let (link, held) = (self.0.clone(), self.is_route_held());
        if held {
            tokio::spawn(async move { link.release_held().await });
        }
    }

    /// Signing in to the relay or out of it: the phone hears of it in a new hello; signed in, the phone
    /// is dialed now; signed out, a session on the relay ends.
    pub fn relay_changed(&self) {
        self.say_hello();
        if self.0.relay_account().is_some() {
            return self.kick();
        }
        if self.session_host().as_deref() == Some(RELAY_HOST) {
            self.0.end("signed out of the relay");
        }
    }

    /// The account's device list changed. A phone that came onto it is dialed now, on every route: it
    /// came on the relay, came back to it (a new network, a wake: its `since` changed), or this
    /// computer's own connection came back, whose list was empty while it was down. A phone with a
    /// session most likely changed networks, so the session is checked now, and one that already
    /// stopped answering has every route dialed again at once. Relay tries still waiting call
    /// the phone again, since their call may have gone to a connection that was going away; the phone
    /// takes a second call for a room it is joining as the same one.
    pub fn account_changed(&self) {
        let Some(relay) = &self.0.computer.relay else { return };
        let key = self.0.state().phone.public_key.clone();
        for region in self.0.rings.regions() {
            relay.call(&key, &region, false);
        }
        let since = relay.since(&key);
        let (peer, on_relay) = {
            let mut state = self.0.state();
            let before = std::mem::replace(&mut state.account_since, since);
            if since.is_none() || since == before {
                return;
            }
            state.account_change = state.peer.clone().map(|peer| (peer.clone(), peer.inputs()));
            (state.peer.clone(), state.host.as_deref() == Some(RELAY_HOST))
        };
        match peer {
            Some(peer) if peer.is_quiet() => {
                // A failover under way began without this news, so maybe without the relay.
                self.0.call_off_failover();
                if on_relay {
                    self.0.end("no reply");
                } else {
                    self.reroute(true);
                }
            }
            Some(peer) => peer.probe(),
            None => {}
        }
        self.kick();
    }

    /// Sends hello again, so the phone learns a feature changed.
    pub fn say_hello(&self) {
        self.0.say_hello();
    }

    /// Keeps `last_seen` fresh while connected.
    pub fn touch(&self) {
        let mut state = self.0.state();
        if state.peer.is_some() {
            state.phone.last_seen = Some(now_ms());
        }
    }

    pub fn id(&self) -> String {
        self.0.state().phone.id.clone()
    }

    /// The phone as the store keeps it.
    pub fn phone(&self) -> PairedPhone {
        self.0.state().phone.clone()
    }

    /// The caller saves it.
    pub fn edit_phone<R>(&self, edit: impl FnOnce(&mut PairedPhone) -> R) -> R {
        edit(&mut self.0.state().phone)
    }

    /// What the phone said about itself. The route fields (`relayed`, `tailnet_via`, `phone_wifi`,
    /// `route_held` and so on) are not kept here: see [`Self::route`].
    pub fn live(&self) -> LivePhone {
        self.0.state().live.clone()
    }

    /// For what the host reads itself: lists, notifications, recent calls.
    pub fn edit_live<R>(&self, edit: impl FnOnce(&mut LivePhone) -> R) -> R {
        edit(&mut self.0.state().live)
    }

    /// The session now.
    pub fn peer(&self) -> Option<Peer> {
        self.0.state().peer.clone()
    }

    pub fn session_start(&self) -> SessionStart {
        self.0.state().start
    }

    /// The address the session runs over, while connected.
    pub fn session_host(&self) -> Option<String> {
        self.0.state().session_host().map(str::to_owned)
    }

    /// For [`crate::Discovery::start`].
    pub fn view(&self) -> LinkView {
        let state = self.0.state();
        LinkView { id: state.phone.id.clone(), name: state.phone.name.clone(), host: state.session_host().map(str::to_owned) }
    }

    /// When the next dial is due while away; `None` while connected or dialing.
    pub fn next_try(&self) -> Option<Millis> {
        let state = self.0.state();
        state.next_try.filter(|_| state.peer.is_none())
    }

    /// How the last dial that found nothing went on each route, for Home while away; `None` once
    /// connected.
    pub fn last_dial(&self) -> Option<DialReport> {
        self.0.state().last_dial.clone()
    }

    /// How long dials, moves and failovers took this run, for Copy stats.
    pub fn connects(&self) -> ConnectTimes {
        self.0.state().connects.clone()
    }

    /// The phone's last hello said it is signed in to the relay with another Google account than this
    /// computer.
    pub fn is_relay_other_account(&self) -> bool {
        let mine = self.0.relay_account();
        let state = self.0.state();
        mine.is_some() && state.phone_relay.is_some() && state.phone_relay != mine
    }

    /// Whether a move to a better route waits for a share, recording or live camera to end.
    pub fn is_route_held(&self) -> bool {
        let state = self.0.state();
        state.held && state.peer.is_some()
    }

    /// What there is to say about the session's route now.
    pub fn route(&self) -> RouteNow {
        let net = (self.0.net)();
        let (host, phone_lan, lan_failed) = {
            let state = self.0.state();
            let lan_failed = state.lan_failed.as_ref().is_some_and(|failed| failed.at.elapsed() < MOVE_RETRY);
            (state.session_host().map(str::to_owned), state.phone_lan.clone(), lan_failed)
        };
        let on_tailnet = host.filter(|host| path_of(host) == PathKind::Tailscale);
        let tailnet = if on_tailnet.is_some() { self.0.sightings.tailnet_phones() } else { Vec::new() };
        let at_host = on_tailnet.as_ref().and_then(|host| tailnet.iter().find(|peer| peer.ip.eq_ignore_ascii_case(host)));
        RouteNow {
            relayed: at_host.is_some_and(is_relayed),
            tailnet_via: on_tailnet.as_ref().map(|_| tailnet_via(at_host.or_else(|| self.0.own_peer(&tailnet)), &net)),
            phone_wifi: phone_wifi(phone_lan.as_deref(), &net.addresses()),
            lan_refused: lan_failed,
            held: self.is_route_held(),
        }
    }
}

/// The session's route, as this computer, Tailscale and the phone know it now.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct RouteNow {
    /// The session runs over Tailscale through a relay (DERP), not directly, as Tailscale last said.
    pub relayed: bool,
    /// Where Tailscale reaches the phone for a session over Tailscale. [`TailnetVia::Lan`]: the phone
    /// is on the same Wi-Fi, but the session still goes through Tailscale.
    pub tailnet_via: Option<TailnetVia>,
    /// Where the phone's own Wi-Fi is, as the phone last said; `None` for a phone that does not say.
    pub phone_wifi: Option<PhoneWifi>,
    /// The last move to the same Wi-Fi was dialed and nothing answered there (a network that keeps
    /// devices apart, a firewall).
    pub lan_refused: bool,
    /// See [`PhoneLink::is_route_held`].
    pub held: bool,
}

impl State {
    fn session_host(&self) -> Option<&str> {
        self.host.as_deref().filter(|_| self.peer.is_some())
    }

    /// The path of the current session, or of the last one.
    fn path(&self) -> Option<PathKind> {
        self.host.as_deref().map(path_of)
    }
}

impl Shared {
    fn state(&self) -> MutexGuard<'_, State> {
        lock(&self.state)
    }

    fn emit(&self, event: LinkEvent) {
        let _ = self.events.send(event);
    }

    fn runs_on(&self, peer: &Peer) -> bool {
        self.state().peer.as_ref() == Some(peer)
    }

    /// The account this computer is signed in to the relay with.
    fn relay_account(&self) -> Option<String> {
        Some(self.computer.relay.as_ref()?.access()?.1)
    }

    fn say_hello(&self) {
        let Some(peer) = self.state().peer.clone() else { return };
        let features = (self.computer.features)();
        let mut hello: Map<String, Value> = Map::new();
        hello.insert("v".into(), json!(1));
        hello.insert("app".into(), json!(self.computer.version));
        hello.insert("features".into(), json!(features));
        if let Some(account) = self.relay_account() {
            hello.insert("relay".into(), json!(account));
        }
        peer.send("hello", hello);
    }
}

/// A session a dial won.
type Session = (Peer, PeerEvents);
