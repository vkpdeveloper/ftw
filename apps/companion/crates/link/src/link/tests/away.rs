//! A phone that is away: when it is dialed.

use super::*;

/// How long after each dial the next one came, in seconds, over two hours.
async fn waits(rig: &Rig) -> Vec<u64> {
    rig.link.start();
    sleep(Duration::from_secs(2 * 60 * 60)).await;
    let dials: Vec<_> = lock(&rig.world.dials).drain(..).map(|(_, at)| at).collect();
    dials.windows(2).map(|pair| (pair[1] - pair[0]).as_secs()).collect()
}

#[tokio::test(start_paused = true)]
async fn dials_back_off_to_15_minutes_and_a_kick_dials_at_once_and_starts_over() {
    let rig = Rig::new(&["203.0.113.9"], None);
    let waits = waits(&rig).await;
    assert_eq!(waits[..10], [2, 4, 8, 16, 32, 64, 128, 256, 512, 900]);
    assert_eq!(waits.iter().max(), Some(&900));
    // A change of network, a wake, a beacon or Try now.
    rig.link.kick();
    settle().await;
    assert_eq!(rig.world.dialed().len(), 1);
    sleep(Duration::from_millis(2010)).await;
    assert_eq!(rig.world.dialed().len(), 1);
    assert!(rig.link.last_dial().is_some(), "Home says how each route went");
    rig.link.stop();
    sleep(Duration::from_secs(60 * 60)).await;
    assert_eq!(rig.world.dialed(), [""; 0]);
}

#[tokio::test(start_paused = true)]
async fn a_phone_last_on_a_network_where_mdns_has_not_shown_it_is_dialed_every_two_minutes() {
    // A typed name cannot be placed on a subnet, so it counts as on this network.
    let rig = Rig::new(&["pixel.local"], None);
    assert_eq!(waits(&rig).await.iter().max(), Some(&120));
    // Where mDNS showed it, mDNS tells of its return.
    let rig = Rig::new(&["pixel.local"], None);
    rig.world.mdns_saw.store(true, Ordering::Relaxed);
    assert_eq!(waits(&rig).await.iter().max(), Some(&900));
}

#[tokio::test(start_paused = true)]
async fn a_phone_that_turns_up_is_dialed_at_once_once_per_appearance() {
    let rig = Rig::new(&[], None);
    let discovered = async || {
        rig.link.discovered();
        settle().await;
        rig.world.dialed()
    };
    let lan = |addresses: &[&str]| *lock(&rig.world.lan) = addresses.iter().map(|host| host.to_string()).collect();
    assert_eq!(discovered().await, [""; 0]);
    lan(&[WIFI]);
    assert_eq!(discovered().await, [WIFI]);
    assert_eq!(discovered().await, [""; 0]);
    // Plugging in counts as turning up though it was already seen, once its key was read there.
    rig.world.on_cable(None);
    assert_eq!(discovered().await, [""; 0]);
    rig.world.on_cable(Some(rig.link.id()));
    assert_eq!(discovered().await, [CABLE, WIFI]);
    lock(&rig.world.usb).clear();
    assert_eq!(discovered().await, [""; 0]);
    lan(&[]);
    assert_eq!(discovered().await, [""; 0]);
    rig.world.on_tailnet();
    assert_eq!(discovered().await, [TAIL]);
}

#[tokio::test(start_paused = true)]
async fn what_is_found_during_a_dial_is_dialed_beside_it_the_better_route_first() {
    let (account, _calls) = Account::on(RelayAccess { url: "http://127.0.0.1:1".into(), token: "t".into() });
    let old = "10.0.0.2";
    let rig = Rig::new(&[old], Some(account.clone()));
    rig.world.fails_after(old, Duration::from_secs(2));
    rig.link.start();
    settle().await;
    let _there = rig.world.answers(WIFI);
    *lock(&rig.world.lan) = vec![WIFI.into()];
    account.set_since(Some(1));
    rig.link.kick();
    sleep(Duration::from_millis(500)).await;
    // The relay waits for the Wi-Fi, though nothing was near when the dial began.
    assert_eq!(rig.world.dialed(), [old, WIFI]);
    assert_eq!(rig.host().as_deref(), Some(WIFI));
}

#[tokio::test(start_paused = true)]
async fn a_dialed_phone_is_connected_and_what_worked_is_kept() {
    let mut rig = Rig::new(&["10.0.0.2"], None);
    rig.world.on_tailnet();
    let phone = rig.world.answers(TAIL);
    rig.link.start();
    phone.next("hello").await;
    settle().await;
    let kept = rig.link.phone();
    assert_eq!(kept.addresses, [TAIL, "10.0.0.2"]);
    assert_eq!(kept.last_path, Some(PathKind::Tailscale));
    assert_eq!(rig.link.live().path, Some(PathKind::Tailscale));
    let kinds: Vec<_> = std::iter::from_fn(|| rig.events.try_recv().ok())
        .filter_map(|event| match event {
            LinkEvent::Connected { hello, .. } => Some(hello.t),
            LinkEvent::Message { message, .. } if message.t != "pong" => Some(format!("then {}", message.t)),
            _ => None,
        })
        .collect();
    assert_eq!(kinds, ["hello", "then hello"]);

    phone.send("unpair", ());
    settle().await;
    assert!(std::iter::from_fn(|| rig.events.try_recv().ok()).any(|event| matches!(event, LinkEvent::Unpaired)));
}

#[tokio::test(start_paused = true)]
async fn another_phone_at_a_saved_address_is_not_taken_for_this_one() {
    let rig = Rig::new(&[WIFI], None);
    let other = Route { phone: Some(Arc::new(FakePhone::new("Other"))), cut: watch::channel(false).0, after: Duration::ZERO };
    lock(&rig.world.routes).insert(WIFI.into(), other);
    rig.link.start();
    settle().await;
    assert_eq!(rig.world.dialed(), [WIFI]);
    assert_eq!(rig.host(), None);
}
