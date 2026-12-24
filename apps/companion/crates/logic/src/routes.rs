//! What CalmOS tried on each route while a phone is away, and the words Home shows for it. The link
//! records how the last dial went on each route; the words also take what this computer knows (is
//! adb here, is Tailscale running).

use std::net::Ipv4Addr;

use calm_types::Millis;
use calm_types::bridge::{PathKind, PhoneWifi, RouteStatus};
use serde_json::Value;

/// How one route went in the last dial. Later ones say more: a phone that answered hides one that did not.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, PartialOrd, Ord)]
pub enum RouteResult {
    /// No address to dial on it.
    #[default]
    None,
    /// Dialed, nothing answered.
    NoAnswer,
    /// Something answered and the handshake did not finish.
    NotFinished,
    /// A different phone answered.
    OtherPhone,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct RouteTry {
    pub path: PathKind,
    pub result: RouteResult,
    /// The phone was seen on this route (mDNS, the tailnet, the cable) when the dial began.
    pub seen: bool,
}

/// One dial over every route: when it ended and how each route went.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct DialReport {
    pub at: Millis,
    pub tries: Vec<RouteTry>,
}

impl DialReport {
    fn on(&self, path: PathKind) -> Option<&RouteTry> {
        self.tries.iter().find(|tried| tried.path == path)
    }
}

/// What the cable looks like to adb here.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum CableState {
    NoAdb,
    #[default]
    None,
    Unauthorized,
    NoPermissions,
    Offline,
    Device,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum RelayHere {
    #[default]
    SignedOut,
    SignedIn,
    /// The phone said it is signed in with another Google account.
    OtherAccount,
}

#[derive(Clone, Copy, Debug, Default)]
pub struct RouteContext {
    pub cable: CableState,
    /// The Tailscale command answered on this computer.
    pub tailscale_here: bool,
    pub relay: RelayHere,
    /// A dial is under way now.
    pub dialing: bool,
}

/// Said wherever the phone's relay account is not this computer's (its hello's `relay`).
pub const RELAY_OTHER_ACCOUNT: &str = "Your phone is signed in to the relay with another Google account";

/// The order Home lists them in: the usual route first, the cable last.
pub const ROUTE_ORDER: [PathKind; 4] = [PathKind::Lan, PathKind::Tailscale, PathKind::Relay, PathKind::Usb];

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum DialStage {
    Connect,
    Handshake,
}

/// The outcome of one address's dial, from the error it ended with.
pub fn outcome_of(stage: DialStage, error: &str) -> RouteResult {
    match stage {
        DialStage::Connect => RouteResult::NoAnswer,
        DialStage::Handshake if error.to_ascii_lowercase().contains("different phone") => RouteResult::OtherPhone,
        DialStage::Handshake => RouteResult::NotFinished,
    }
}

/// The words for one route.
pub fn route_words(path: PathKind, tried: Option<&RouteTry>, ctx: &RouteContext) -> &'static str {
    use RouteResult::*;
    let result = tried.map(|tried| tried.result);
    match path {
        // The cable as adb sees it now comes first: an unplugged phone is not "no answer" from the last dial.
        PathKind::Usb => {
            return match ctx.cable {
                CableState::NoAdb => "Needs adb on this computer",
                CableState::Unauthorized => "Allow USB debugging on the phone",
                CableState::NoPermissions => "adb cannot open the phone",
                CableState::Offline => "Plugged in, but adb sees it offline",
                CableState::None => "Not plugged in",
                CableState::Device => match result.filter(|&result| result != None) {
                    Some(result) => answered(result, "Plugged in, no answer"),
                    _ if ctx.dialing => "Trying now",
                    _ => "Plugged in",
                },
            };
        }
        PathKind::Tailscale if !ctx.tailscale_here => return "Tailscale is not running here",
        PathKind::Relay if ctx.relay == RelayHere::OtherAccount => return "Phone uses another account",
        PathKind::Relay if ctx.relay == RelayHere::SignedOut => return "Not signed in",
        _ => {}
    }
    if ctx.dialing {
        return "Trying now";
    }
    let Some(tried) = tried else { return "Not tried yet" };
    // Old addresses and, on a tailnet, other phones are tried too: another device answering there only means this one is not.
    let result = if tried.result == OtherPhone && !tried.seen { NoAnswer } else { tried.result };
    let quiet = result == None || (result == NoAnswer && !tried.seen);
    match path {
        PathKind::Tailscale if quiet => "Phone offline on Tailscale",
        // Nothing in the room: the phone is offline, or CalmOS on it is not signed in to the relay.
        PathKind::Relay => answered(result, "Phone not on the relay"),
        _ if quiet => "Not found on this network",
        _ => answered(result, "Seen, but no answer"),
    }
}

fn answered(result: RouteResult, no_answer: &'static str) -> &'static str {
    match result {
        RouteResult::OtherPhone => "A different phone answered",
        RouteResult::NotFinished => "Answered, but did not finish connecting",
        _ => no_answer,
    }
}

/// Every route with its words, in [`ROUTE_ORDER`].
pub fn route_statuses(report: Option<&DialReport>, ctx: &RouteContext) -> Vec<RouteStatus> {
    ROUTE_ORDER
        .iter()
        .map(|&path| RouteStatus { path, result: route_words(path, report.and_then(|report| report.on(path)), ctx).to_owned() })
        .collect()
}

/// The report of a dial that found nothing: each route's most telling outcome, from each address tried on it.
pub fn dial_report(tried: &[(PathKind, RouteResult)], seen: impl Fn(PathKind) -> bool, at: Millis) -> DialReport {
    let most_telling = |path| tried.iter().filter(|(on, _)| *on == path).map(|&(_, result)| result).max().unwrap_or_default();
    DialReport { at, tries: ROUTE_ORDER.iter().map(|&path| RouteTry { path, result: most_telling(path), seen: seen(path) }).collect() }
}

#[derive(Clone, Copy, Debug, Default)]
pub struct HintContext {
    /// The Tailscale command answered on this computer.
    pub tailscale_here: bool,
    /// The phone said it is signed in to the relay with another Google account.
    pub relay_other_account: bool,
    /// The phone was reached over Tailscale before, so it is known there.
    pub phone_on_tailnet: bool,
}

/// The one thing most worth checking while the phone is away, picked from the last dial; `None`
/// before anything was tried. The route rows say what each route found; this says what to do about it.
pub fn things_to_check(report: Option<&DialReport>, ctx: &HintContext) -> Option<&'static str> {
    let report = report?;
    if report.tries.iter().any(|tried| tried.result == RouteResult::NotFinished) {
        return Some("The phone answered but didn't finish connecting. If this computer was removed on the phone, pair it again.");
    }
    if ctx.relay_other_account {
        return Some("Your phone is signed in to the relay with another Google account. Sign in with the same one on both.");
    }
    let silent = |path| report.on(path).is_some_and(|tried| tried.seen && tried.result <= RouteResult::NoAnswer);
    Some(if silent(PathKind::Lan) {
        "The phone is on this Wi-Fi but CalmOS isn't answering. Open it on the phone."
    } else if ctx.tailscale_here && silent(PathKind::Tailscale) {
        "The phone is on Tailscale but CalmOS isn't answering. Open it on the phone."
    } else if !ctx.tailscale_here && ctx.phone_on_tailnet {
        "Start Tailscale here to reach the phone away from home."
    } else {
        "Open CalmOS on the phone once; some phones stop apps in the background. Connect to computers must be on."
    })
}

/// Whether `host` is an IPv4 address on the /24 of one of this computer's; other hosts count as reachable.
pub fn on_local_subnet(host: &str, local_addresses: &[String]) -> bool {
    let net = |address: &str| address.parse::<Ipv4Addr>().ok().map(|a| [a.octets()[0], a.octets()[1], a.octets()[2]]);
    let Some(want) = net(host) else { return true };
    local_addresses.iter().any(|address| net(address) == Some(want))
}

/// The phone's own Wi-Fi addresses from its hello, or from the `lan` it sends when they change: none
/// for a phone with no Wi-Fi, `None` for a phone that does not say. Private IPv4 only, at most 4.
pub fn phone_lan_of(hello: &Value) -> Option<Vec<String>> {
    let mut addresses: Vec<String> = Vec::new();
    for address in hello.get("lan")?.as_array()?.iter().filter_map(Value::as_str) {
        let private = address.parse::<Ipv4Addr>().is_ok_and(|ip| ip.is_private());
        if private && addresses.len() < 4 && !addresses.iter().any(|known| known == address) {
            addresses.push(address.to_owned());
        }
    }
    Some(addresses)
}

/// Where the phone's own Wi-Fi is, as [`phone_lan_of`] its last hello said, against this computer's own addresses.
pub fn phone_wifi(phone_lan: Option<&[String]>, local_addresses: &[String]) -> Option<PhoneWifi> {
    Some(match phone_lan? {
        [] => PhoneWifi::None,
        lan if lan.iter().any(|address| on_local_subnet(address, local_addresses)) => PhoneWifi::Here,
        _ => PhoneWifi::Elsewhere,
    })
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;
    use PathKind::*;
    use RouteResult::{NoAnswer, NotFinished, OtherPhone};

    const CTX: RouteContext = RouteContext { cable: CableState::None, tailscale_here: true, relay: RelayHere::SignedOut, dialing: false };

    #[test]
    fn outcomes_from_how_a_dial_failed() {
        assert_eq!(outcome_of(DialStage::Connect, "timeout"), NoAnswer);
        assert_eq!(outcome_of(DialStage::Handshake, "a Different phone answered"), OtherPhone);
        assert_eq!(outcome_of(DialStage::Handshake, "closed"), NotFinished);
    }

    #[test]
    fn a_report_takes_the_most_telling_outcome_of_each_route() {
        let report = dial_report(&[(Lan, NoAnswer), (Lan, NotFinished), (Lan, NoAnswer), (Tailscale, NoAnswer)], |path| path == Lan, 42);
        let tried = |path, result, seen| RouteTry { path, result, seen };
        let tries = vec![
            tried(Lan, NotFinished, true),
            tried(Tailscale, NoAnswer, false),
            tried(Relay, RouteResult::None, false),
            tried(Usb, RouteResult::None, false),
        ];
        assert_eq!(report, DialReport { at: 42, tries });
    }

    #[test]
    fn before_any_dial_and_while_one_runs() {
        let words = |ctx: &RouteContext| route_statuses(None, ctx).into_iter().map(|status| status.result).collect::<Vec<_>>();
        assert_eq!(words(&CTX), ["Not tried yet", "Not tried yet", "Not signed in", "Not plugged in"]);
        let dialing = RouteContext { dialing: true, relay: RelayHere::SignedIn, ..CTX };
        assert_eq!(words(&dialing), ["Trying now", "Trying now", "Trying now", "Not plugged in"]);
    }

    #[test]
    fn what_each_route_found() {
        let signed_in = RouteContext { relay: RelayHere::SignedIn, ..CTX };
        let cable = |cable| RouteContext { cable, ..CTX };
        let cases = [
            (Lan, RouteResult::None, false, CTX, "Not found on this network"),
            (Lan, NoAnswer, false, CTX, "Not found on this network"),
            (Lan, NoAnswer, true, CTX, "Seen, but no answer"),
            (Lan, OtherPhone, true, CTX, "A different phone answered"),
            // Its old address now belongs to another device: it is simply not here.
            (Lan, OtherPhone, false, CTX, "Not found on this network"),
            (Tailscale, NoAnswer, true, RouteContext { tailscale_here: false, ..CTX }, "Tailscale is not running here"),
            (Tailscale, RouteResult::None, false, CTX, "Phone offline on Tailscale"),
            (Tailscale, NotFinished, true, CTX, "Answered, but did not finish connecting"),
            // With no Tailscale name yet, every phone on the tailnet is tried; others answering says nothing.
            (Tailscale, OtherPhone, false, CTX, "Phone offline on Tailscale"),
            (Tailscale, NoAnswer, true, CTX, "Seen, but no answer"),
            (Relay, NoAnswer, false, CTX, "Not signed in"),
            (Relay, NoAnswer, false, RouteContext { relay: RelayHere::OtherAccount, ..CTX }, "Phone uses another account"),
            (Relay, NoAnswer, false, signed_in, "Phone not on the relay"),
            (Relay, NotFinished, false, signed_in, "Answered, but did not finish connecting"),
            // The cable as it is now wins over the last dial on it.
            (Usb, NoAnswer, true, cable(CableState::NoAdb), "Needs adb on this computer"),
            (Usb, NoAnswer, true, cable(CableState::Unauthorized), "Allow USB debugging on the phone"),
            (Usb, NoAnswer, true, cable(CableState::Offline), "Plugged in, but adb sees it offline"),
            (Usb, NoAnswer, true, cable(CableState::None), "Not plugged in"),
            (Usb, NoAnswer, true, cable(CableState::Device), "Plugged in, no answer"),
            (Usb, NotFinished, true, cable(CableState::Device), "Answered, but did not finish connecting"),
            (Usb, RouteResult::None, false, cable(CableState::Device), "Plugged in"),
        ];
        for (path, result, seen, ctx, want) in cases {
            assert_eq!(route_words(path, Some(&RouteTry { path, result, seen }), &ctx), want, "{path} {result:?} seen {seen}");
        }
    }

    #[test]
    fn the_one_thing_to_check() {
        let ctx = HintContext { tailscale_here: true, ..Default::default() };
        let hint = |tried: &[(PathKind, RouteResult)], seen: &[PathKind], ctx: HintContext| {
            things_to_check(Some(&dial_report(tried, |path| seen.contains(&path), 1)), &ctx).unwrap()
        };
        assert_eq!(things_to_check(None, &ctx), None);
        assert!(hint(&[(Lan, NoAnswer)], &[], ctx).starts_with("Open CalmOS on the phone once"));
        assert!(hint(&[(Lan, NoAnswer)], &[Lan], ctx).starts_with("The phone is on this Wi-Fi but CalmOS isn't answering"));
        assert!(hint(&[(Tailscale, NoAnswer)], &[Tailscale], ctx).starts_with("The phone is on Tailscale"));
        assert!(hint(&[(Lan, NotFinished)], &[Lan], ctx).ends_with("pair it again."));
        let account = HintContext { relay_other_account: true, ..ctx };
        assert_eq!(hint(&[(Relay, NoAnswer)], &[], account), format!("{RELAY_OTHER_ACCOUNT}. Sign in with the same one on both."));
        // Tailscale stopped here matters only for a phone known there.
        let stopped = HintContext { phone_on_tailnet: true, ..Default::default() };
        assert_eq!(hint(&[], &[], stopped), "Start Tailscale here to reach the phone away from home.");
        assert!(hint(&[], &[], HintContext::default()).starts_with("Open CalmOS on the phone once"));
    }

    #[test]
    fn the_phones_own_wifi_addresses_from_its_hello() {
        assert_eq!(phone_lan_of(&json!({ "t": "hello" })), None);
        assert_eq!(phone_lan_of(&json!({ "lan": "x" })), None);
        assert_eq!(phone_lan_of(&json!({ "lan": [] })), Some(vec![]));
        let lan = json!({ "lan": ["192.168.1.20", 7, "100.90.1.2", "8.8.8.8", "192.168.1.20", "10.0.0.2"] });
        assert_eq!(phone_lan_of(&lan).unwrap(), ["192.168.1.20", "10.0.0.2"]);
    }

    #[test]
    fn where_the_phones_wifi_is() {
        let here = ["192.168.1.5".to_owned()];
        let wifi = |lan: &[&str]| phone_wifi(Some(&lan.iter().map(|a| (*a).to_owned()).collect::<Vec<_>>()), &here);
        assert_eq!(wifi(&["192.168.1.20"]), Some(PhoneWifi::Here));
        assert_eq!(wifi(&["192.168.7.20"]), Some(PhoneWifi::Elsewhere));
        assert_eq!(wifi(&[]), Some(PhoneWifi::None));
        assert_eq!(phone_wifi(None, &here), None);
    }
}
