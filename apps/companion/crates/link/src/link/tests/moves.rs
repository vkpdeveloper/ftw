//! Moves to a better route, and the ones a share holds.

use super::*;

const HERE: Option<PhoneWifi> = Some(PhoneWifi::Here);

/// The phone says its own Wi-Fi addresses.
async fn says_lan(phone: &FakePhone, lan: &[&str]) {
    phone.send("lan", json!({ "lan": lan }));
    settle().await;
}

#[tokio::test(start_paused = true)]
async fn a_session_moves_to_a_better_route() {
    for (from, to, why) in
        [(TAIL, WIFI, "moved to the same Wi-Fi"), (TAIL, CABLE, "moved to the USB cable"), (WIFI, CABLE, "moved to the USB cable")]
    {
        let (mut rig, _phone) = Rig::on(from).await;
        rig.reroute(false).await;
        assert_eq!(rig.world.dialed(), [""; 0]);
        let _there = rig.world.answers(to);
        match to {
            CABLE => {
                // Another phone's cable is no route.
                rig.world.on_cable(Some("someone else".into()));
                rig.reroute(false).await;
                assert_eq!(rig.world.dialed(), [""; 0]);
                rig.world.on_cable(Some(rig.link.id()));
            }
            _ => *lock(&rig.world.lan) = vec![to.into()],
        }
        rig.reroute(false).await;
        assert_eq!(rig.world.dialed(), [to]);
        assert_eq!((rig.ended(), rig.host().as_deref()), (vec![why.into()], Some(to)));
    }
}

#[tokio::test(start_paused = true)]
async fn a_busy_session_stays_put_and_moves_once_it_is_not() {
    for (from, to) in [(TAIL, WIFI), (WIFI, CABLE)] {
        let (mut rig, _phone) = Rig::on(from).await;
        let _there = rig.world.answers(to);
        if to == CABLE {
            rig.world.on_cable(Some(rig.link.id()));
        } else {
            *lock(&rig.world.lan) = vec![to.into()];
        }
        rig.world.set_busy(true);
        rig.reroute(false).await;
        assert!(rig.link.is_route_held());
        rig.release_held().await;
        assert_eq!((rig.world.dialed(), rig.host().as_deref()), (vec![], Some(from)));
        rig.world.set_busy(false);
        rig.release_held().await;
        assert_eq!((rig.host().as_deref(), rig.link.is_route_held()), (Some(to), false));
        assert_eq!(rig.ended().len(), 1);
    }
}

#[tokio::test(start_paused = true)]
async fn a_held_move_is_dropped_when_the_better_route_is_gone() {
    let (rig, _phone) = Rig::on(TAIL).await;
    *lock(&rig.world.lan) = vec![WIFI.into()];
    rig.world.set_busy(true);
    rig.reroute(false).await;
    assert!(rig.link.is_route_held());
    lock(&rig.world.lan).clear();
    rig.world.set_busy(false);
    rig.release_held().await;
    assert_eq!(rig.world.dialed(), [""; 0]);
    assert_eq!((rig.host().as_deref(), rig.link.is_route_held()), (Some(TAIL), false));
}

#[tokio::test(start_paused = true)]
async fn a_share_that_starts_while_the_new_route_is_dialed_keeps_the_old_session() {
    let (rig, _phone) = Rig::on(TAIL).await;
    let there = rig.world.answers_after(WIFI, Duration::from_millis(50));
    *lock(&rig.world.lan) = vec![WIFI.into()];
    rig.link.reroute(false);
    settle().await;
    rig.world.set_busy(true);
    sleep(Duration::from_millis(60)).await;
    assert_eq!(rig.world.dialed(), [WIFI]);
    assert_eq!((rig.host().as_deref(), rig.link.is_route_held()), (Some(TAIL), true));
    there.next_connection().await;
    assert!(there.peer().is_none(), "the new session is closed");
}

#[tokio::test(start_paused = true)]
async fn a_pulled_cable_or_a_left_network_ends_even_a_busy_session() {
    let (mut rig, _phone) = Rig::on(CABLE).await;
    rig.world.set_busy(true);
    rig.world.on_cable(Some(rig.link.id()));
    rig.reroute(false).await;
    assert_eq!(rig.host().as_deref(), Some(CABLE));
    lock(&rig.world.usb).clear();
    rig.reroute(false).await;
    assert_eq!(rig.ended(), ["unplugged"]);

    let (mut rig, _phone) = Rig::on(WIFI).await;
    rig.world.set_busy(true);
    *lock(&rig.world.own) = "10.0.0.3/24".into();
    rig.reroute(false).await;
    assert_eq!(rig.ended(), ["left that network"]);

    // This computer itself is no network to leave.
    let (mut rig, _phone) = Rig::on("127.0.0.1").await;
    rig.reroute(false).await;
    assert_eq!((rig.ended(), rig.host().as_deref()), (vec![], Some("127.0.0.1")));
}

#[tokio::test(start_paused = true)]
async fn a_new_session_moves_to_a_plugged_in_cable_once_it_settled() {
    let rig = Rig::new(&[], None);
    rig.world.on_cable(Some(rig.link.id()));
    let _cable = rig.world.answers(CABLE);
    let _phone = rig.connect(WIFI).await;
    assert_eq!(rig.host().as_deref(), Some(WIFI));
    sleep(Duration::from_millis(1010)).await;
    assert_eq!(rig.host().as_deref(), Some(CABLE));
    // The forward ends with the cable, so it is not kept.
    assert_eq!(rig.link.phone().addresses, [WIFI]);
}

#[tokio::test(start_paused = true)]
async fn a_phone_that_says_it_is_on_this_wifi_is_moved_there_unseen_by_mdns() {
    let (rig, phone) = Rig::on(TAIL).await;
    let _there = rig.world.answers(WIFI);
    assert_eq!(rig.link.route().phone_wifi, None);
    for (lan, wifi) in [(&["192.168.7.20"][..], PhoneWifi::Elsewhere), (&[], PhoneWifi::None)] {
        says_lan(&phone, lan).await;
        assert_eq!(rig.link.route().phone_wifi, Some(wifi));
        rig.reroute(true).await;
        assert_eq!(rig.world.dialed(), [""; 0]);
    }
    says_lan(&phone, &[WIFI]).await;
    assert_eq!(rig.link.route().phone_wifi, HERE);
    rig.reroute(false).await;
    assert_eq!(rig.host().as_deref(), Some(WIFI));
}

#[tokio::test(start_paused = true)]
async fn a_wifi_address_that_did_not_answer_is_dialed_again_only_for_news_or_after_a_while() {
    let (rig, phone) = Rig::on(TAIL).await;
    says_lan(&phone, &[WIFI]).await;
    rig.reroute(false).await;
    assert_eq!(rig.world.dialed(), [WIFI]);
    assert!(rig.link.route().lan_refused);
    rig.reroute(false).await;
    assert_eq!(rig.world.dialed(), [""; 0]);
    // A new address is worth a try, and so is a change of network, and the same address later.
    says_lan(&phone, &["192.168.1.21"]).await;
    rig.reroute(false).await;
    assert_eq!(rig.world.dialed(), ["192.168.1.21"]);
    rig.reroute(true).await;
    assert_eq!(rig.world.dialed(), ["192.168.1.21"]);
    sleep(MOVE_RETRY).await;
    assert!(!rig.link.route().lan_refused);
    rig.reroute(false).await;
    assert_eq!(rig.world.dialed(), ["192.168.1.21"]);
    // News while a share runs counts once the share ends.
    rig.world.set_busy(true);
    rig.reroute(true).await;
    assert!(rig.link.is_route_held());
    rig.world.set_busy(false);
    rig.release_held().await;
    assert_eq!(rig.world.dialed(), ["192.168.1.21"]);
}

#[tokio::test(start_paused = true)]
async fn a_share_moves_its_session_to_the_same_wifi_first() {
    let (rig, phone) = Rig::on(TAIL).await;
    let _there = rig.world.answers(WIFI);
    // No known Wi-Fi address: it starts at once.
    rig.link.prefer_lan().await;
    assert_eq!(rig.world.dialed(), [""; 0]);
    says_lan(&phone, &[WIFI]).await;
    rig.link.prefer_lan().await;
    assert_eq!(rig.host().as_deref(), Some(WIFI));
    assert_eq!(rig.world.dialed(), [WIFI]);
    rig.link.prefer_lan().await;
    assert_eq!(rig.world.dialed(), [""; 0]);
}

#[tokio::test(start_paused = true)]
async fn a_slow_move_does_not_hold_a_share_up_and_is_dropped_once_the_share_runs() {
    let (rig, phone) = Rig::on(TAIL).await;
    let _there = rig.world.answers_after(WIFI, Duration::from_millis(1500));
    says_lan(&phone, &[WIFI]).await;
    let began = Instant::now();
    rig.link.prefer_lan().await;
    assert!(began.elapsed() < PRE_SHARE_WAIT + Duration::from_millis(10));
    rig.world.set_busy(true);
    sleep(Duration::from_secs(1)).await;
    assert_eq!((rig.host().as_deref(), rig.link.is_route_held()), (Some(TAIL), true));
}

#[tokio::test(start_paused = true)]
async fn a_session_over_a_relayed_tailscale_path_says_so() {
    let (rig, _phone) = Rig::on(TAIL).await;
    rig.world.on_tailnet();
    let relayed = |cur_addr: Option<&str>| {
        let peer = &mut lock(&rig.world.tailnet)[0];
        (peer.relay, peer.cur_addr) = (Some("blr".into()), cur_addr.map(str::to_owned));
    };
    relayed(None);
    let route = rig.link.route();
    assert_eq!((route.relayed, route.tailnet_via), (true, Some(TailnetVia::Relay)));
    relayed(Some("49.36.1.2:41641"));
    let route = rig.link.route();
    assert_eq!((route.relayed, route.tailnet_via), (false, Some(TailnetVia::Internet)));
    let (rig, _phone) = Rig::on(WIFI).await;
    assert_eq!(rig.link.route(), RouteNow::default());
}
