use std::future::pending;

use calm_core::noise::KeyPair;
use calm_core::relay::RELAY_HOST;
use calm_core::{initiate, respond};
use tokio::io::duplex;
use tokio::sync::mpsc::unbounded_channel;
use tokio::time::sleep;

use super::*;

const TIMING: RaceTiming = RaceTiming {
    stagger: ms(30),
    usb_after: ms(100),
    tailnet_after: ms(120),
    lan_grace: ms(150),
    lan_connect: ms(400),
    tailnet_connect: ms(400),
    relay_after: ms(60),
};
const USB: &str = "usb:41234";
const LAN: &str = "192.168.1.20";
const LAN_2: &str = "192.168.1.21";
const LAN_3: &str = "192.168.1.22";
const TAIL: &str = "100.101.2.3";

/// How long an address takes to connect and to shake hands, in ms; `Err` when it fails after that.
#[derive(Clone, Copy)]
struct Plan {
    connect: Result<u64, u64>,
    handshake: Result<u64, u64>,
}

fn answers(connect: u64, handshake: u64) -> Plan {
    Plan { connect: Ok(connect), handshake: Ok(handshake) }
}

fn refuses(connect: u64) -> Plan {
    Plan { connect: Err(connect), handshake: Ok(0) }
}

fn hangs_up(connect: u64, handshake: u64) -> Plan {
    Plan { connect: Ok(connect), handshake: Err(handshake) }
}

type Plans<'a> = &'a [(&'a str, Plan)];
/// Each address dialed, and how many ms after the race began.
type Starts<'a> = &'a [(&'a str, u128)];
/// How many of the plan's addresses are known from this many ms on. Each time all of them are sent, as
/// a link does.
type Found<'a> = &'a [(u64, usize)];

const SILENT: u64 = 100_000;

async fn step(takes: Result<u64, u64>) -> Result<(), String> {
    sleep(ms(takes.unwrap_or_else(|ms| ms))).await;
    takes.map(drop).map_err(|_| "failed".to_owned())
}

struct Ran {
    won: Result<String, RaceError>,
    /// When each address was dialed, in ms after the race began.
    started: Vec<(String, u128)>,
    claimed: Vec<String>,
}

async fn run(plan: Plans<'_>, at_first: usize, later: Found<'_>, timing: RaceTiming, cancel: impl Future<Output = ()>) -> Ran {
    let hosts: Vec<_> = plan.iter().map(|(host, _)| host.to_string()).collect();
    let of = |host: &str| plan.iter().find(|(known, _)| *known == host).unwrap().1;
    let (started, claimed) = (Mutex::new(Vec::new()), Mutex::new(Vec::new()));
    let (began, claims) = (Instant::now(), &claimed);
    let connect = |host: String, _| {
        let plan = of(&host);
        lock(&started).push((host, began.elapsed().as_millis()));
        step(plan.connect)
    };
    let handshake = |(), host: String, claim: Claim| {
        let plan = of(&host);
        async move {
            step(plan.handshake).await?;
            if !claim.take() {
                return Err("another address answered first".into());
            }
            lock(claims).push(host);
            Ok(())
        }
    };
    let (add, more) = unbounded_channel();
    let find = async {
        for (at, known) in later {
            sleep_until(began + ms(*at)).await;
            let _ = add.send(hosts[..*known].to_vec());
        }
    };
    let race = race_hosts(&hosts[..at_first], more, |_| timing, connect, handshake, cancel);
    let (won, ()) = tokio::join!(race, find);
    let won = won.map(|((), host)| host);
    Ran { won, started: started.into_inner().unwrap(), claimed: claimed.into_inner().unwrap() }
}

async fn race(plan: Plans<'_>) -> Ran {
    run(plan, plan.len(), &[], TIMING, pending()).await
}

fn at(times: Starts) -> Vec<(String, u128)> {
    times.iter().map(|(host, at)| (host.to_string(), *at)).collect()
}

fn assert_ran(what: &str, ran: &Ran, winner: &str, started: Starts) {
    assert_eq!(ran.won.as_deref(), Ok(winner), "{what}");
    // The clock ticks in whole milliseconds, so each wait may end one late.
    let off = |(got, want): (&(String, u128), (String, u128))| got.0 != want.0 || got.1.abs_diff(want.1) > 3;
    let wrong = ran.started.len() != started.len() || ran.started.iter().zip(at(started)).any(off);
    assert!(!wrong, "{what}: {:?}", ran.started);
    // The slower ones never claim after losing.
    assert_eq!(ran.claimed, [winner], "{what}");
}

/// Which address wins, and when each was dialed.
#[tokio::test(start_paused = true)]
async fn routes_start_in_turn_and_the_first_handshake_wins() {
    let cases: &[(&str, Plans, &str, Starts)] = &[
        (
            "the first address to finish its handshake wins",
            &[(LAN, answers(10, 200)), (LAN_2, answers(5, 60)), (LAN_3, answers(300, 0))],
            LAN_2,
            &[(LAN, 0), (LAN_2, 30), (LAN_3, 60)],
        ),
        (
            "a failure starts the next address at once",
            &[(LAN, refuses(5)), (LAN_2, answers(1000, 0)), (LAN_3, answers(5, 5))],
            LAN_3,
            &[(LAN, 0), (LAN_2, 5), (LAN_3, 35)],
        ),
        ("Wi-Fi wins over a faster Tailscale address", &[(LAN, answers(20, 60)), (TAIL, answers(0, 0))], LAN, &[(LAN, 0)]),
        ("Tailscale holds off for a Wi-Fi address in its handshake", &[(LAN, answers(10, 140)), (TAIL, answers(0, 0))], LAN, &[(LAN, 0)]),
        (
            "Tailscale starts after its head start when Wi-Fi says nothing",
            &[(LAN, answers(1000, 0)), (TAIL, answers(5, 5))],
            TAIL,
            &[(LAN, 0), (TAIL, 120)],
        ),
        (
            "Tailscale starts right away once every Wi-Fi address failed",
            &[(LAN, refuses(5)), (TAIL, answers(5, 5))],
            TAIL,
            &[(LAN, 0), (TAIL, 5)],
        ),
        ("Tailscale alone dials at once", &[(TAIL, answers(5, 5))], TAIL, &[(TAIL, 0)]),
        ("Wi-Fi waits its turn behind the cable", &[(LAN, answers(0, 0)), (USB, answers(0, 40))], USB, &[(USB, 0)]),
        (
            "Wi-Fi starts at once when the cable fails",
            &[(USB, hangs_up(0, 5)), (LAN, answers(5, 5)), (TAIL, answers(0, 0))],
            LAN,
            &[(USB, 0), (LAN, 5)],
        ),
        (
            "Wi-Fi starts after the cable's head start when the cable says nothing",
            &[(USB, answers(0, 1000)), (LAN, answers(5, 5))],
            LAN,
            &[(USB, 0), (LAN, 100)],
        ),
        (
            "the relay starts last",
            &[(LAN, answers(SILENT, 0)), (TAIL, answers(SILENT, 0)), (RELAY_HOST, answers(0, 0))],
            RELAY_HOST,
            &[(LAN, 0), (TAIL, 120), (RELAY_HOST, 180)],
        ),
        (
            "the relay starts at once when every other route failed",
            &[(LAN, refuses(0)), (TAIL, refuses(0)), (RELAY_HOST, answers(0, 0))],
            RELAY_HOST,
            &[(LAN, 0), (TAIL, 0), (RELAY_HOST, 0)],
        ),
        ("the relay alone dials at once", &[(RELAY_HOST, answers(0, 0))], RELAY_HOST, &[(RELAY_HOST, 0)]),
    ];
    for (what, plan, winner, started) in cases {
        assert_ran(what, &race(plan).await, winner, started);
    }
}

#[tokio::test(start_paused = true)]
async fn an_address_found_during_the_race_joins_it_in_its_routes_turn() {
    let cases: &[(&str, Plans, usize, Found, &str, Starts)] = &[
        (
            "a new address wins while the old one hangs",
            &[(LAN, answers(SILENT, 0)), (LAN_2, answers(5, 5))],
            1,
            &[(50, 2)],
            LAN_2,
            &[(LAN, 0), (LAN_2, 50)],
        ),
        (
            "a relay found late, and past its time, still holds off for a Wi-Fi address in its handshake",
            &[(LAN, answers(100, 140)), (RELAY_HOST, answers(0, 0))],
            1,
            &[(200, 2)],
            LAN,
            &[(LAN, 0)],
        ),
        (
            "an address known already is not dialed again, failed or under way",
            &[(LAN, refuses(5)), (LAN_2, answers(SILENT, 0)), (TAIL, answers(5, 5))],
            2,
            &[(20, 3), (40, 3)],
            TAIL,
            &[(LAN, 0), (LAN_2, 5), (TAIL, 120)],
        ),
    ];
    for (what, plan, at_first, later, winner, started) in cases {
        assert_ran(what, &run(plan, *at_first, later, TIMING, pending()).await, winner, started);
    }
}

#[tokio::test(start_paused = true)]
async fn a_race_where_nothing_answers_or_the_wrong_phone_does_fails() {
    assert_eq!(race(&[(LAN, refuses(0)), (TAIL, hangs_up(0, 0))]).await.won, Err(RaceError::NoAnswer));
    assert_eq!(race(&[]).await.won, Err(RaceError::NoAnswer));
    // Nor does it wait for more once one found late failed too.
    let ran = run(&[(LAN, refuses(50)), (LAN_2, refuses(50))], 1, &[(40, 2)], TIMING, pending()).await;
    assert_eq!((ran.won, ran.started.len()), (Err(RaceError::NoAnswer), 2));
}

#[tokio::test(start_paused = true)]
async fn after_a_route_failed_every_other_dials_beside_it_at_once_and_the_relay_a_moment_later() {
    let silent = answers(SILENT, 0);
    // It connects and then stalls: that holds nothing back.
    let stalls = answers(0, SILENT);
    let cases: &[(Plans, PathKind, Starts)] = &[
        (&[(LAN, silent), (TAIL, silent), (RELAY_HOST, silent)], PathKind::Lan, &[(LAN, 0), (TAIL, 0), (RELAY_HOST, 500)]),
        (&[(LAN, stalls), (TAIL, silent), (RELAY_HOST, silent)], PathKind::Lan, &[(LAN, 0), (TAIL, 0), (RELAY_HOST, 500)]),
        (&[(LAN, silent), (RELAY_HOST, silent)], PathKind::Lan, &[(LAN, 0), (RELAY_HOST, 0)]),
        (&[(TAIL, silent), (RELAY_HOST, silent)], PathKind::Tailscale, &[(TAIL, 0), (RELAY_HOST, 0)]),
    ];
    for (plan, failed, started) in cases {
        let hosts: Vec<_> = plan.iter().map(|(host, _)| host.to_string()).collect();
        let ran = run(plan, plan.len(), &[], RaceTiming::failover(&hosts, *failed), sleep(ms(1000))).await;
        assert_eq!(ran.won, Err(RaceError::Cancelled));
        assert_eq!(ran.started, at(started));
    }
}

#[tokio::test]
async fn the_phone_gets_one_session_when_two_addresses_answer_at_once() {
    let (computer, phone) = (&KeyPair::generate(), Arc::new(KeyPair::generate()));
    let answered = Arc::new(Mutex::new(Vec::new()));
    let connect = |host: String, _| {
        let (near, far) = duplex(64 * 1024);
        let (phone, answered) = (phone.clone(), answered.clone());
        tokio::spawn(async move {
            let session = respond(far, &phone, b"{}").await;
            lock(&answered).push((host, session.is_ok()));
        });
        async { Ok(near) }
    };
    let handshake = |stream, _, claim: Claim| async move {
        let session = initiate(stream, computer, |_, _| if claim.take() { Ok(b"{}".to_vec()) } else { Err("lost") });
        session.await.map_err(|error| error.to_string())
    };
    let hosts = [LAN.to_string(), LAN_2.to_string()];
    let timing = |_: &[String]| RaceTiming { stagger: ms(0), ..TIMING };
    let (session, won) = race_hosts(&hosts, unbounded_channel().1, timing, connect, handshake, pending()).await.unwrap();
    while lock(&answered).len() < 2 {
        sleep(ms(1)).await;
    }
    for (host, has_session) in lock(&answered).iter() {
        assert_eq!(*has_session, *host == won, "{host}");
    }
    drop(session);
}

fn here() -> LocalNet {
    LocalNet { subnets: vec!["192.168.1.40/24".into()], v6: vec!["2401:4900:1c2a:7f10".into()] }
}

#[test]
fn a_saved_address_on_this_network_or_one_mdns_saw_could_be_the_phone() {
    for (host, near) in [
        ("192.168.1.23", true),
        ("10.0.0.8", true),
        ("2401:4900:1c2a:7f10::5", true),
        ("fe80::1%en0", true),
        // Not placed on any network.
        ("pixel.local", true),
        (USB, true),
        ("192.168.0.23", false),
        ("2401:4900:9999:1::5", false),
        ("100.101.102.103", false),
        (RELAY_HOST, false),
    ] {
        assert_eq!(near_host(host, &["10.0.0.8".into()], &here()), near, "{host}");
    }
}

#[test]
fn away_from_home_tailscale_and_the_relay_wait_for_nothing_that_cannot_answer() {
    let usual = RaceTiming::USUAL;
    let no_wait = RaceTiming { tailnet_after: ms(0), ..usual };
    for (hosts, timing) in [
        (&["192.168.0.23", TAIL][..], no_wait),
        (&["192.168.1.23", TAIL], usual),
        (&["192.168.0.23", TAIL, RELAY_HOST], no_wait),
        (&["192.168.0.23", RELAY_HOST], RaceTiming { relay_after: ms(0), ..no_wait }),
        (&["192.168.1.23", RELAY_HOST], usual),
    ] {
        let hosts: Vec<_> = hosts.iter().map(|host| host.to_string()).collect();
        assert_eq!(usual.of(&hosts, |host| near_host(host, &[], &here())), timing, "{hosts:?}");
    }
}
