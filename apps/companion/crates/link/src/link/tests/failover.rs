//! A session that stops answering, and the routes dialed beside it.

use calm_core::relay::RELAY_HOST;

use super::*;

/// Long enough for a cut session to count as quiet: its next ping is due, and got no answer.
const GOES_QUIET: Duration = Duration::from_millis(1300);
/// ... and to be given up on.
const GIVEN_UP: Duration = Duration::from_secs(7);

/// A session over `from` with a phone in use, and an address where the phone is not (yet).
async fn cut_from(from: &str) -> (Rig, Arc<FakePhone>) {
    let (rig, phone) = Rig::on(from).await;
    // Its answer to the ping its hello brought starts the close watch.
    sleep(Duration::from_millis(20)).await;
    rig.world.on_tailnet();
    rig.world.cut(from, true);
    (rig, phone)
}

#[tokio::test(start_paused = true)]
async fn a_phone_that_left_the_wifi_is_reached_another_way_in_a_moment() {
    let (mut rig, _phone) = cut_from(WIFI).await;
    let _there = rig.world.answers(TAIL);
    sleep(Duration::from_millis(500)).await;
    assert_eq!(rig.world.dialed(), [""; 0]);
    sleep(GOES_QUIET - Duration::from_millis(500)).await;
    assert_eq!(rig.host().as_deref(), Some(TAIL));
    assert_eq!(rig.ended(), ["no reply"]);
}

#[tokio::test(start_paused = true)]
async fn a_session_that_answers_again_stays_and_the_dials_are_called_off() {
    let (mut rig, _phone) = cut_from(WIFI).await;
    let there = rig.world.answers_after(TAIL, Duration::from_secs(1));
    // Only the session there comes back, not a new dial.
    let wifi = lock(&rig.world.routes).remove(WIFI).unwrap();
    sleep(GOES_QUIET).await;
    // Still on the Wi-Fi while the other routes are dialed.
    assert_eq!(rig.world.dialed(), [WIFI, TAIL]);
    assert_eq!(rig.host().as_deref(), Some(WIFI));
    wifi.cut.send_replace(false);
    sleep(Duration::from_secs(3)).await;
    assert_eq!((rig.host().as_deref(), rig.ended()), (Some(WIFI), vec![]));
    assert!(there.peer().is_none());
    assert!(rig.link.0.state().failover.is_none());
}

#[tokio::test(start_paused = true)]
async fn news_during_a_failover_moves_the_session_once_that_failover_ends() {
    // The phone joins the Wi-Fi: its Tailscale session stalls a moment, and the failover starts.
    let (mut rig, phone) = cut_from(TAIL).await;
    let _there = rig.world.answers(WIFI);
    sleep(GOES_QUIET).await;
    assert_eq!(rig.world.dialed(), [TAIL]);
    rig.world.cut(TAIL, false);
    phone.send("lan", json!({ "lan": [WIFI] }));
    // What the host does with `lan`.
    rig.link.reroute(true);
    settle().await;
    settle().await;
    assert_eq!(rig.world.dialed(), [WIFI]);
    assert_eq!((rig.host().as_deref(), rig.ended()), (Some(WIFI), vec!["moved to the same Wi-Fi".into()]));
}

#[tokio::test(start_paused = true)]
async fn a_session_that_goes_quiet_during_a_move_fails_over_once_that_gets_nowhere() {
    let (rig, _phone) = cut_from(TAIL).await;
    rig.world.fails_after(WIFI, Duration::from_secs(2));
    *lock(&rig.world.lan) = vec![WIFI.into()];
    rig.link.reroute(false);
    sleep(GOES_QUIET).await;
    assert!(rig.link.peer().unwrap().is_quiet());
    assert_eq!(rig.world.dialed(), [WIFI]);
    sleep(Duration::from_secs(2) - GOES_QUIET + Duration::from_millis(10)).await;
    assert_eq!(rig.world.dialed(), [WIFI, TAIL]);
    assert_eq!(rig.host().as_deref(), Some(TAIL));
}

#[tokio::test(start_paused = true)]
async fn a_session_that_drops_during_its_failover_is_replaced_by_what_answers_with_no_second_dial() {
    let (rig, _phone) = cut_from(WIFI).await;
    let _there = rig.world.answers_after(TAIL, GIVEN_UP + Duration::from_secs(1));
    sleep(GIVEN_UP).await;
    assert!(rig.link.peer().is_none());
    // Nor from a network change meanwhile.
    rig.link.kick();
    settle().await;
    assert_eq!(rig.world.dialed(), [WIFI, TAIL]);
    sleep(Duration::from_secs(3)).await;
    assert_eq!(rig.host().as_deref(), Some(TAIL));
    assert_eq!(rig.world.dialed(), [""; 0]);
}

#[tokio::test(start_paused = true)]
async fn a_failover_that_reaches_nothing_after_its_session_dropped_dials_again_at_once() {
    let (rig, _phone) = cut_from(WIFI).await;
    // It takes the connection and says nothing until after the session is gone.
    let _slow = rig.world.answers(TAIL);
    rig.world.cut(TAIL, true);
    sleep(GIVEN_UP).await;
    assert!(rig.link.peer().is_none());
    assert_eq!(rig.world.dialed(), [WIFI, TAIL]);
    rig.world.answers(WIFI);
    lock(&rig.world.routes).remove(TAIL);
    sleep(Duration::from_secs(10)).await;
    assert_eq!(rig.host().as_deref(), Some(WIFI));
}

#[tokio::test(start_paused = true)]
async fn a_session_that_ran_a_while_is_dialed_again_at_once_and_a_young_one_after_a_pause() {
    let (rig, phone) = Rig::on(WIFI).await;
    rig.world.on_tailnet();
    sleep(Duration::from_secs(11)).await;
    lock(&rig.world.routes).clear();
    phone.hang_up();
    settle().await;
    settle().await;
    // On every route at once: the one that dropped may be gone.
    assert_eq!(rig.world.dialed(), [WIFI, TAIL]);

    let phone = rig.connect(WIFI).await;
    lock(&rig.world.routes).clear();
    phone.hang_up();
    sleep(Duration::from_millis(1900)).await;
    assert_eq!(rig.world.dialed(), [""; 0]);
    sleep(Duration::from_millis(200)).await;
    assert_eq!(rig.world.dialed(), [WIFI, TAIL]);
}

/// A relay session whose phone is on the account.
async fn on_relay() -> (Rig, Arc<FakePhone>, Arc<Account>) {
    let (account, _calls) = Account::on(RelayAccess { url: "http://127.0.0.1:1".into(), token: "t".into() });
    account.set_since(Some(1));
    let rig = Rig::new(&[], Some(account.clone()));
    let phone = rig.connect(RELAY_HOST).await;
    sleep(Duration::from_millis(20)).await;
    (rig, phone, account)
}

impl Rig {
    /// The phone's account connection opened again, as on a new network.
    fn comes_back(&self, account: &Account) {
        account.set_since(Some(2));
        self.link.account_changed();
    }
}

#[tokio::test(start_paused = true)]
async fn a_quiet_relay_session_is_not_joined_again_until_the_phone_comes_back_to_the_account() {
    let (mut rig, _phone, account) = on_relay().await;
    rig.world.on_tailnet();
    rig.world.cut(RELAY_HOST, true);
    sleep(GOES_QUIET).await;
    assert_eq!(rig.world.dialed(), [TAIL]);
    assert_eq!(rig.ended(), [""; 0]);
    let _there = rig.world.answers(RELAY_HOST);
    rig.comes_back(&account);
    settle().await;
    settle().await;
    assert_eq!(rig.ended(), ["no reply"]);
    assert_eq!(rig.host().as_deref(), Some(RELAY_HOST));
}

#[tokio::test(start_paused = true)]
async fn a_relay_session_is_dialed_beside_only_when_silent_since_the_phone_came_back() {
    for (cut_before, joins) in [(false, false), (true, true)] {
        let (rig, _phone, account) = on_relay().await;
        sleep(Duration::from_secs(1)).await;
        rig.world.cut(RELAY_HOST, cut_before);
        rig.comes_back(&account);
        // Answered at once: the session outlived the phone's new connection.
        settle().await;
        rig.world.cut(RELAY_HOST, true);
        sleep(GOES_QUIET).await;
        assert_eq!(rig.world.dialed().contains(&RELAY_HOST.to_owned()), joins, "cut before: {cut_before}");
    }
}

impl Rig {
    /// A session over `host` with a phone whose screen is off, so its next ping is minutes away.
    async fn idle_on(&self, host: &str) -> Arc<FakePhone> {
        let phone = self.connect(host).await;
        sleep(Duration::from_millis(20)).await;
        phone.send("pong", json!({ "screenOff": true }));
        settle().await;
        phone
    }

    /// What the host does once this computer woke, and long enough for a dead session to count as quiet.
    async fn wakes(&self) {
        self.link.probe();
        self.link.kick();
        sleep(Duration::from_millis(800)).await;
    }
}

#[tokio::test(start_paused = true)]
async fn a_session_that_died_while_the_computer_slept_is_replaced_as_it_wakes() {
    let rig = Rig::new(&[], None);
    let _phone = rig.idle_on(WIFI).await;
    rig.world.on_tailnet();
    rig.world.cut(WIFI, true);
    let _there = rig.world.answers(TAIL);
    rig.wakes().await;
    assert_eq!(rig.host().as_deref(), Some(TAIL));
}

#[tokio::test(start_paused = true)]
async fn a_wake_before_the_wifi_is_up_keeps_the_session_that_comes_back_with_it() {
    let mut rig = Rig::new(&[], None);
    let _phone = rig.idle_on(WIFI).await;
    rig.world.on_tailnet();
    rig.world.cut(WIFI, true);
    // No new connection gets anywhere either.
    let wifi = lock(&rig.world.routes).remove(WIFI).unwrap();
    rig.wakes().await;
    assert_eq!(rig.world.dialed(), [WIFI, TAIL]);
    sleep(Duration::from_secs(10)).await;
    assert!(rig.link.peer().unwrap().is_quiet());
    wifi.cut.send_replace(false);
    settle().await;
    assert!(!rig.link.peer().unwrap().is_quiet());
    assert_eq!((rig.host().as_deref(), rig.ended()), (Some(WIFI), vec![]));
}

#[tokio::test(start_paused = true)]
async fn a_phone_only_the_relay_reaches_after_a_wake_is_dialed_there_once_the_relay_is_back() {
    let (account, _calls) = Account::on(RelayAccess { url: "http://127.0.0.1:1".into(), token: "t".into() });
    account.set_since(Some(1));
    let rig = Rig::new(&[], Some(account.clone()));
    let _phone = rig.idle_on(WIFI).await;
    rig.world.cut(WIFI, true);
    let _there = rig.world.answers(RELAY_HOST);
    // A wake opens the account connection anew, and its list is empty until then.
    account.set_since(None);
    rig.link.account_changed();
    rig.wakes().await;
    assert_eq!(rig.world.dialed(), [WIFI]);
    account.set_since(Some(1));
    rig.link.account_changed();
    sleep(Duration::from_millis(20)).await;
    assert_eq!(rig.host().as_deref(), Some(RELAY_HOST));
}
