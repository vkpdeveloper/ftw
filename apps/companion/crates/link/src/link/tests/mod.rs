//! A link between a real [`Peer`] on each side, over connections in memory that a test can cut, delay
//! or refuse.

use std::collections::HashMap;
use std::future::pending;
use std::pin::Pin;
use std::sync::atomic::{AtomicBool, Ordering};

use calm_core::noise::fingerprint;
use calm_core::testing::FakePhone;
use tokio::io::{AsyncReadExt, AsyncWriteExt, DuplexStream, duplex, split};
use tokio::sync::watch;
use tokio::time::sleep;

use super::*;
use crate::dial::ByteStream;
use crate::sweep::LanPhone;
use crate::tailscale::TailscalePeer;
use crate::testing::{Account, computer};
use crate::usb::UsbPhone;

mod away;
mod failover;
mod moves;
mod relay;

const WIFI: &str = "192.168.1.20";
const TAIL: &str = "100.64.0.9";
const CABLE: &str = "usb:41234";

/// An address that answers, or fails, a while after it is dialed.
struct Route {
    phone: Option<Arc<FakePhone>>,
    /// Whether anything gets through.
    cut: watch::Sender<bool>,
    after: Duration,
}

/// What discovery, the network and the owner say, and where the phone answers.
struct World {
    key: KeyPair,
    /// Where mDNS sees the phone.
    lan: Mutex<Vec<String>>,
    tailnet: Mutex<Vec<TailscalePeer>>,
    usb: Mutex<Vec<UsbPhone>>,
    mdns_saw: AtomicBool,
    busy: AtomicBool,
    /// This computer's address.
    own: Mutex<String>,
    routes: Mutex<HashMap<String, Route>>,
    dials: Mutex<Vec<(String, Instant)>>,
}

impl World {
    /// The phone answers at `host` from now on, a while after it is dialed.
    fn answers_after(&self, host: &str, after: Duration) -> Arc<FakePhone> {
        let phone = Arc::new(FakePhone::with_key("Pixel", self.key.clone()));
        let route = Route { phone: Some(phone.clone()), cut: watch::channel(false).0, after };
        lock(&self.routes).insert(host.into(), route);
        phone
    }

    fn answers(&self, host: &str) -> Arc<FakePhone> {
        self.answers_after(host, Duration::ZERO)
    }

    fn fails_after(&self, host: &str, after: Duration) {
        lock(&self.routes).insert(host.into(), Route { phone: None, cut: watch::channel(false).0, after });
    }

    /// Stops everything on the way to `host` without either side closing, as a phone leaving the Wi-Fi does.
    fn cut(&self, host: &str, cut: bool) {
        lock(&self.routes)[host].cut.send_replace(cut);
    }

    fn set_busy(&self, busy: bool) {
        self.busy.store(busy, Ordering::Relaxed);
    }

    fn on_cable(&self, fingerprint: Option<String>) {
        let phone = UsbPhone { serial: "AAA".into(), name: "Pixel".into(), host: CABLE.into(), fingerprint };
        *lock(&self.usb) = vec![phone];
    }

    fn on_tailnet(&self) {
        *lock(&self.tailnet) =
            vec![TailscalePeer { name: "pixel".into(), dns_name: "Pixel.tail1.ts.net.".into(), ip: TAIL.into(), ..Default::default() }];
    }

    /// The addresses dialed since last asked.
    fn dialed(&self) -> Vec<String> {
        lock(&self.dials).drain(..).map(|(host, _)| host).collect()
    }

    fn dial(&self, host: String) -> impl Future<Output = Result<ByteStream, String>> + Send + use<> {
        lock(&self.dials).push((host.clone(), Instant::now()));
        let route = lock(&self.routes).get(&host).map(|route| (route.phone.clone(), route.cut.subscribe(), route.after));
        async move {
            let (phone, cut, after) = route.ok_or("refused")?;
            sleep(after).await;
            let phone = phone.ok_or("refused")?;
            let (near, far) = cuttable(cut);
            tokio::spawn(async move { drop(phone.accept(far).await) });
            Ok::<ByteStream, String>(Box::new(near))
        }
    }
}

fn cuttable(cut: watch::Receiver<bool>) -> (DuplexStream, DuplexStream) {
    let ((near, near_end), (far_end, far)) = (duplex(64 * 1024), duplex(64 * 1024));
    let ((from_near, to_near), (from_far, to_far)) = (split(near_end), split(far_end));
    for (mut from, mut to) in [(from_near, to_far), (from_far, to_near)] {
        let mut cut = cut.clone();
        tokio::spawn(async move {
            let mut chunk = vec![0; 16 * 1024];
            while let Ok(read @ 1..) = from.read(&mut chunk).await {
                if cut.wait_for(|cut| !cut).await.is_err() || to.write_all(&chunk[..read]).await.is_err() {
                    break;
                }
            }
            let _ = to.shutdown().await;
        });
    }
    (near, far)
}

struct Seen(Arc<World>);

impl Sightings for Seen {
    fn lan_phones(&self) -> Vec<LanPhone> {
        let addresses = lock(&self.0.lan).clone();
        let phone = LanPhone { name: "Pixel".into(), fingerprint: Some(fingerprint(&self.0.key.public)), addresses, port: 47811 };
        if phone.addresses.is_empty() { Vec::new() } else { vec![phone] }
    }

    fn tailnet_phones(&self) -> Vec<TailscalePeer> {
        lock(&self.0.tailnet).clone()
    }

    fn usb_phones(&self) -> Vec<UsbPhone> {
        lock(&self.0.usb).clone()
    }

    fn mdns_saw(&self, _fingerprint: &str) -> bool {
        self.0.mdns_saw.load(Ordering::Relaxed)
    }
}

impl LinkHooks for Seen {
    fn is_busy(&self, _peer: &Peer) -> bool {
        self.0.busy.load(Ordering::Relaxed)
    }
}

struct Rig {
    world: Arc<World>,
    link: PhoneLink,
    events: LinkEvents,
}

fn paired(key: &KeyPair) -> PairedPhone {
    PairedPhone {
        id: fingerprint(&key.public),
        public_key: calm_core::hex::encode(&key.public),
        name: "Pixel".into(),
        tailscale_name: Some("pixel.tail1.ts.net".into()),
        ..Default::default()
    }
}

impl Rig {
    fn new(addresses: &[&str], relay: Option<Arc<dyn RelayLocal>>) -> Self {
        let world = Arc::new(World {
            key: KeyPair::generate(),
            lan: Mutex::default(),
            tailnet: Mutex::default(),
            usb: Mutex::default(),
            mdns_saw: AtomicBool::default(),
            busy: AtomicBool::default(),
            own: Mutex::new("192.168.1.5/24".into()),
            routes: Mutex::default(),
            dials: Mutex::default(),
        });
        let phone = PairedPhone { addresses: addresses.iter().map(|host| host.to_string()).collect(), ..paired(&world.key) };
        let seen = || Seen(world.clone());
        let (here, dialed) = (world.clone(), world.clone());
        let net = move || LocalNet { subnets: vec![lock(&here.own).clone()], v6: Vec::new() };
        let dial =
            move |host: String, _| -> Pin<Box<dyn Future<Output = Result<ByteStream, String>> + Send>> { Box::pin(dialed.dial(host)) };
        let nets = (Box::new(net.clone()) as Net, Box::new(net) as Net);
        let (link, events) =
            PhoneLink::over(phone, computer(relay), Arc::new(seen()), Box::new(seen()), nets, Box::new(dial), Rings::default());
        Self { world, link, events }
    }

    /// A link with a session over `host`, and the phone there.
    async fn on(host: &str) -> (Self, Arc<FakePhone>) {
        let rig = Self::new(&[], None);
        let phone = rig.connect(host).await;
        (rig, phone)
    }

    async fn connect(&self, host: &str) -> Arc<FakePhone> {
        let phone = self.world.answers(host);
        let won = self.link.0.race(&[host.into()], unbounded_channel().1, None, &Default::default(), pending()).await;
        let ((peer, events), host) = won.expect("the phone answers");
        self.link.0.adopt(peer, events, &host, false);
        settle().await;
        self.world.dialed();
        phone
    }

    async fn reroute(&self, fresh: bool) {
        self.link.0.reroute_soon(fresh).await;
        settle().await;
    }

    async fn release_held(&self) {
        self.link.release_held();
        settle().await;
    }

    fn host(&self) -> Option<String> {
        self.link.session_host()
    }

    /// Why each session since last asked ended.
    fn ended(&mut self) -> Vec<String> {
        let mut ended = Vec::new();
        while let Ok(event) = self.events.try_recv() {
            if let LinkEvent::Disconnected { reason, .. } = event {
                ended.push(reason.unwrap_or_default());
            }
        }
        ended
    }
}

/// Lets everything that waits for no timer run.
async fn settle() {
    sleep(Duration::from_millis(1)).await;
}
