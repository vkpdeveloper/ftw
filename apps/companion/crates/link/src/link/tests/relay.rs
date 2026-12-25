//! A link over a relay on loopback.

use calm_core::relay::{RELAY_HOST, RelayOpen, RelayRole, open_relay, relay_room};
use calm_core::testing::{FakeRelay, REGION};
use tokio::sync::mpsc::UnboundedReceiver;

use super::*;
use crate::testing::Call;

struct Nowhere;

impl Sightings for Nowhere {
    fn lan_phones(&self) -> Vec<LanPhone> {
        Vec::new()
    }

    fn tailnet_phones(&self) -> Vec<TailscalePeer> {
        Vec::new()
    }

    fn usb_phones(&self) -> Vec<UsbPhone> {
        Vec::new()
    }

    fn mdns_saw(&self, _fingerprint: &str) -> bool {
        false
    }
}

impl LinkHooks for Nowhere {}

struct OnRelay {
    relay: FakeRelay,
    phone: FakePhone,
    account: Arc<Account>,
    calls: UnboundedReceiver<Call>,
    room: String,
    link: PhoneLink,
    events: LinkEvents,
}

async fn start() -> OnRelay {
    let relay = FakeRelay::start().await;
    let (account, calls) = Account::on(relay.access());
    let key = KeyPair::generate();
    let computer = computer(Some(account.clone()));
    let room = relay_room(&key.public, &computer.key.public);
    let (link, events) = PhoneLink::new(paired(&key), computer, Arc::new(Nowhere), Nowhere);
    link.start();
    OnRelay { relay, phone: FakePhone::with_key("Pixel", key), account, calls, room, link, events }
}

impl OnRelay {
    /// The phone joins the room it was called into.
    async fn answer(&self) {
        let open = RelayOpen {
            room: self.room.clone(),
            role: RelayRole::Phone,
            open_within: Duration::from_secs(5),
            peer_wait: None,
            ping_every: Duration::from_secs(30),
        };
        let room = open_relay(&self.relay.access(), open, |_| Ok(())).await.expect("the room opens");
        self.phone.accept(room).await.expect("the handshake works");
    }

    async fn call(&mut self) -> Call {
        timeout(Duration::from_secs(5), self.calls.recv()).await.expect("the phone is called").unwrap()
    }

    async fn until(&mut self, what: impl Fn(&PhoneLink) -> bool) {
        let wait = async {
            while !what(&self.link) {
                self.events.recv().await;
            }
        };
        timeout(Duration::from_secs(5), wait).await.expect("it comes");
    }
}

#[tokio::test]
async fn a_link_uses_the_relay_only_while_the_phone_is_on_the_account_and_signed_in() {
    let mut t = start().await;
    t.phone.set_hello(json!({ "v": 1, "app": "1", "features": [], "relay": "acct-2" }));
    sleep(Duration::from_millis(80)).await;
    assert_eq!((t.relay.rooms(), t.calls.is_empty()), (0, true));

    // On the account: dialed at once.
    t.account.set_since(Some(1));
    t.link.account_changed();
    assert_eq!(t.call().await, Call { to: t.phone.key_hex(), region: REGION.into(), pair: false });
    t.answer().await;
    assert_eq!(t.phone.next("hello").await.str("relay"), Some("acct-1"));
    t.until(PhoneLink::is_relay_other_account).await;
    assert_eq!(t.link.session_host().as_deref(), Some(RELAY_HOST));
    let phone = t.link.phone();
    assert_eq!((phone.last_path, phone.addresses.len()), (Some(PathKind::Relay), 0));
    t.phone.send("hello", json!({ "v": 1, "app": "1", "features": [], "relay": "acct-1" }));
    t.until(|link| !link.is_relay_other_account()).await;

    // Signed out: the session on the relay ends, and nothing stays there.
    *lock(&t.account.access) = None;
    t.link.relay_changed();
    assert!(t.link.peer().is_none());
    while !t.relay.in_room(&t.room).is_empty() {
        sleep(Duration::from_millis(5)).await;
    }
}

#[tokio::test]
async fn a_lost_call_rings_again_once_the_phone_is_back_on_the_account() {
    let mut t = start().await;
    t.account.set_since(Some(1));
    t.link.kick();
    // This one went to the phone's connection on the Wi-Fi it just left.
    t.call().await;
    t.account.set_since(Some(2));
    t.link.account_changed();
    t.call().await;
    t.answer().await;
    t.until(|link| link.session_host().as_deref() == Some(RELAY_HOST)).await;
}

#[tokio::test(start_paused = true)]
async fn a_phone_that_comes_onto_the_account_is_dialed_each_time() {
    let (account, _calls) = Account::on(RelayAccess { url: "http://127.0.0.1:1".into(), token: "t".into() });
    let rig = Rig::new(&[], Some(account.clone()));
    // It joined; another device joined; this computer's connection was down, whose list was empty,
    // and came back; the phone came back on a new network.
    for (since, dialed) in [(None, false), (Some(10), true), (Some(10), false), (None, false), (Some(10), true), (Some(20), true)] {
        account.set_since(since);
        rig.link.account_changed();
        settle().await;
        assert_eq!(rig.world.dialed(), vec![RELAY_HOST; dialed.into()], "{since:?}");
    }
}

#[tokio::test(start_paused = true)]
async fn a_relay_session_moves_to_tailscale_once_the_phone_is_seen_there() {
    let (mut rig, _phone) = Rig::on(RELAY_HOST).await;
    let _there = rig.world.answers(TAIL);
    rig.reroute(false).await;
    assert_eq!(rig.world.dialed(), [""; 0]);
    rig.world.on_tailnet();
    rig.reroute(false).await;
    assert_eq!(rig.world.dialed(), [TAIL]);
    assert_eq!((rig.ended(), rig.host().as_deref()), (vec!["moved to Tailscale".into()], Some(TAIL)));
}
