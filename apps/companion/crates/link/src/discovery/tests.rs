use std::sync::atomic::AtomicUsize;

use tokio::sync::Semaphore;
use tokio::time::{advance, sleep};

use super::*;

fn link(host: Option<&str>) -> LinkView {
    LinkView { id: "a".into(), name: "A".into(), host: host.map(str::to_owned) }
}

const ON_WIFI: Option<&str> = Some("192.168.1.20");
const ON_TAILSCALE: Option<&str> = Some("100.101.2.3");
const ON_CABLE: Option<&str> = Some("usb:41234");

#[test]
fn the_sweep_backs_off_from_30_seconds_to_15_minutes() {
    let waits = std::iter::successors(Some(SWEEP_FIRST), |wait| Some(next_sweep(*wait))).take(7);
    assert_eq!(waits.map(|wait| wait.as_secs()).collect::<Vec<_>>(), [30, 60, 120, 240, 480, 900, 900]);
}

#[test]
fn the_sweep_slows_once_every_paired_phone_is_connected_nearby() {
    let half_a_minute = Some(Duration::from_secs(30));
    for (mdns, swept, links, since_last, due) in [
        (0, 1, vec![], half_a_minute, true),
        (0, 1, vec![link(ON_WIFI)], half_a_minute, false),
        (0, 1, vec![link(ON_CABLE)], half_a_minute, false),
        (0, 1, vec![link(ON_WIFI)], Some(SETTLED_SWEEP), true),
        // A phone away, or on Tailscale where a Wi-Fi route may turn up.
        (0, 1, vec![link(ON_WIFI), link(None)], half_a_minute, true),
        (0, 1, vec![link(ON_TAILSCALE)], half_a_minute, true),
        // mDNS sees the phones and the sweep found none.
        (1, 0, vec![], half_a_minute, false),
    ] {
        assert_eq!(sweep_due(mdns, swept, &links, since_last), due, "{mdns} {swept} {links:?} {since_last:?}");
    }
}

#[test]
fn the_tailnet_is_read_every_minute_through_the_api_while_it_may_tell_of_something() {
    for (has_api, links, every) in [
        (true, vec![link(None)], TAILNET_API),
        (true, vec![link(ON_TAILSCALE)], TAILNET_API),
        (true, vec![link(ON_WIFI)], TAILNET_SLOW),
        // No phone to hear of; the pairing page asks by itself.
        (true, vec![], TAILNET_SLOW),
        // The CLI starts a process each time.
        (false, vec![link(None)], TAILNET_SLOW),
    ] {
        assert_eq!(tailnet_every(has_api, &links), every, "{has_api} {links:?}");
    }
}

#[test]
fn extra_phones_are_listed_by_name_and_address() {
    let phones = extra_phones("Fake Pixel@127.0.0.1:47811, broken, Nord@10.0.0.2:x");
    let fake = LanPhone { name: "Fake Pixel".into(), fingerprint: None, addresses: vec!["127.0.0.1".into()], port: 47811 };
    assert_eq!(phones, [fake]);
}

/// A network that counts what is asked of it.
struct Fake {
    sweeps: AtomicUsize,
    /// Each tailnet read: whether it was a fresh one.
    reads: Mutex<Vec<bool>>,
    /// Reads take one each to finish.
    lets_read: Arc<Semaphore>,
    swept: Mutex<Vec<LanPhone>>,
    targets: Mutex<Vec<String>>,
    tailnet: Mutex<Vec<TailscalePeer>>,
    peeks: Mutex<Vec<String>>,
}

impl Fake {
    fn new() -> Arc<Self> {
        Arc::new(Self {
            sweeps: AtomicUsize::new(0),
            reads: Mutex::default(),
            lets_read: Arc::new(Semaphore::new(1000)),
            swept: Mutex::default(),
            targets: Mutex::default(),
            tailnet: Mutex::default(),
            peeks: Mutex::default(),
        })
    }

    fn sweeps(&self) -> usize {
        self.sweeps.load(Ordering::Relaxed)
    }

    fn reads(&self) -> Vec<bool> {
        lock(&self.reads).clone()
    }
}

impl Network for Arc<Fake> {
    fn own_v4(&self) -> Vec<String> {
        vec!["192.168.1.5".into()]
    }

    fn sweep(&self, targets: Vec<String>) -> Later<Vec<LanPhone>> {
        self.sweeps.fetch_add(1, Ordering::Relaxed);
        *lock(&self.targets) = targets;
        let swept = lock(&self.swept).clone();
        Box::pin(async { swept })
    }

    fn tailnet(&self, fresh: bool) -> Later<Tailnet> {
        lock(&self.reads).push(fresh);
        let (peers, lets_read) = (lock(&self.tailnet).clone(), self.lets_read.clone());
        Box::pin(async move {
            lets_read.acquire().await.unwrap().forget();
            Tailnet { peers, here: true, has_api: true }
        })
    }

    fn peek(&self, host: String) -> Later<Option<LanPhone>> {
        lock(&self.peeks).push(host);
        Box::pin(async { None })
    }
}

fn start(network: &Arc<Fake>, links: Vec<LinkView>) -> Discovery {
    Discovery::over(network.clone(), Box::new(move || links.clone()), false).0
}

/// Lets the discovery's own tasks run.
async fn settle() {
    sleep(Duration::from_millis(1)).await;
}

#[tokio::test(start_paused = true)]
async fn the_pairing_page_sweeps_and_reads_the_tailnet_at_most_once_per_gap() {
    let network = Fake::new();
    let discovery = start(&network, vec![]);
    settle().await;
    // The first read of the tailnet comes with the start, the timer's first sweep 5 s later.
    assert_eq!((network.sweeps(), network.reads()), (0, vec![true]));
    for (wait, sweeps, reads) in [(20, 2, 2), (5, 2, 2), (8, 3, 3)] {
        sleep(Duration::from_secs(wait)).await;
        discovery.refresh(Refresh::Pairing).await;
        assert_eq!((network.sweeps(), network.reads().len()), (sweeps, reads), "{wait} s later");
    }
    assert_eq!(network.reads(), [true, false, false]);
}

#[tokio::test(start_paused = true)]
async fn asks_share_a_tailnet_read_but_a_change_of_network_during_one_reads_it_fresh_after_it() {
    let network = Fake::new();
    network.lets_read.forget_permits(1000);
    let discovery = start(&network, vec![]);
    settle().await;
    let changes = [discovery.refresh(Refresh::Network), discovery.refresh(Refresh::Network)];
    settle().await;
    assert_eq!(network.reads(), [true]);
    network.lets_read.add_permits(2);
    for change in changes {
        change.await;
    }
    assert_eq!(network.reads(), [true, true]);
}

#[tokio::test(start_paused = true)]
async fn a_change_of_network_sweeps_at_once_and_starts_the_backoff_over() {
    let network = Fake::new();
    let discovery = start(&network, vec![]);
    // Long enough for the wait to have grown to its longest.
    sleep(Duration::from_secs(2 * 60 * 60)).await;
    discovery.refresh(Refresh::Network).await;
    let (began, first) = (Instant::now(), network.sweeps());
    for (at, sweeps) in [(29, 0), (31, 1), (89, 1), (91, 2)] {
        advance(began + Duration::from_secs(at) - Instant::now()).await;
        settle().await;
        assert_eq!(network.sweeps() - first, sweeps, "after {at} s");
    }
}

#[tokio::test(start_paused = true)]
async fn the_sweep_rests_while_mdns_shows_a_phone_and_goes_on_once_it_is_gone() {
    let network = Fake::new();
    let discovery = start(&network, vec![]);
    let shown = LanPhone { name: "A".into(), fingerprint: Some("a".into()), addresses: vec!["192.168.1.20".into()], port: PHONE_PORT };
    discovery.inner.note_mdns(&[shown]);
    sleep(Duration::from_secs(60 * 60)).await;
    assert_eq!(network.sweeps(), 0);
    discovery.inner.note_mdns(&[]);
    sleep(SWEEP_MAX).await;
    assert_eq!((network.sweeps() > 0, discovery.mdns_saw("a")), (true, true));
}

#[tokio::test(start_paused = true)]
async fn a_connected_phone_is_neither_peeked_nor_forgotten() {
    let network = Fake::new();
    let tail = |ip: &str| TailscalePeer { ip: ip.into(), ..Default::default() };
    *lock(&network.tailnet) = vec![tail("100.101.2.3"), tail("100.101.2.4")];
    let discovery = start(&network, vec![link(ON_WIFI), LinkView { id: "b".into(), ..link(ON_TAILSCALE) }]);
    discovery.refresh(Refresh::Network).await;
    let on_wifi = LanPhone { name: "A".into(), fingerprint: Some("a".into()), addresses: vec!["192.168.1.20".into()], port: PHONE_PORT };
    assert_eq!(discovery.lan_phones(), [on_wifi]);
    assert!(!lock(&network.targets).contains(&"192.168.1.20".to_owned()));
    let keys: Vec<_> = discovery.tailnet_phones().into_iter().map(|peer| peer.fingerprint).collect();
    assert_eq!(keys, [Some("b".into()), None]);
    // The other did not answer, and is not tried again with every read.
    assert_eq!(*lock(&network.peeks), ["100.101.2.4"]);
    sleep(PEEK_RETRY).await;
    discovery.refresh(Refresh::Network).await;
    assert_eq!(lock(&network.peeks).len(), 2);
}
