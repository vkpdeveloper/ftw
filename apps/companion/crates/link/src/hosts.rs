//! What an address says about the way to a phone, and which addresses to dial for one.
//!
//! A host is an IP address, a Tailscale name, `usb:PORT` for a port forwarded over the cable, or
//! [`RELAY_HOST`].

use std::collections::HashSet;
use std::net::Ipv4Addr;

use calm_core::relay::RELAY_HOST;
use calm_types::bridge::{PathKind, TailnetVia};

use crate::store::PairedPhone;
use crate::tailscale::TailscalePeer;
use crate::usb::is_usb_host;

/// This computer's own networks.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct LocalNet {
    /// IPv4, each as `address/bits`.
    pub subnets: Vec<String>,
    /// Global IPv6, as /64 prefixes ([`v6_prefix64`]).
    pub v6: Vec<String>,
}

impl LocalNet {
    /// This computer's own IPv4 addresses.
    pub fn addresses(&self) -> Vec<String> {
        self.subnets.iter().map(|subnet| subnet.split('/').next().unwrap_or(subnet).to_owned()).collect()
    }
}

pub fn path_of(host: &str) -> PathKind {
    if is_usb_host(host) {
        return PathKind::Usb;
    }
    if host == RELAY_HOST {
        return PathKind::Relay;
    }
    let mut parts = host.split('.').map(|part| part.parse::<u32>().ok());
    let tailnet = parts.next() == Some(Some(100)) && matches!(parts.next(), Some(Some(64..=127))) && parts.next().is_some();
    if tailnet || host.to_ascii_lowercase().starts_with("fd7a:115c:a1e0:") { PathKind::Tailscale } else { PathKind::Lan }
}

/// Faster routes first: the USB cable, then the same Wi-Fi, then Tailscale.
pub fn route_rank(host: &str) -> u8 {
    match path_of(host) {
        PathKind::Usb => 0,
        PathKind::Lan => 1,
        PathKind::Tailscale => 2,
        PathKind::Relay => 3,
    }
}

fn is_v4(text: &str) -> bool {
    let groups: Vec<&str> = text.split('.').collect();
    groups.len() == 4 && groups.iter().all(|group| (1..=3).contains(&group.len()) && group.bytes().all(|b| b.is_ascii_digit()))
}

/// The address part of a `CurAddr`: `192.168.1.20:41641` or `[fd00::2]:41641`.
pub fn address_of(cur_addr: &str) -> Option<&str> {
    let (address, port) = match cur_addr.strip_prefix('[') {
        Some(rest) => rest.split_once(']').filter(|(address, _)| !address.is_empty())?,
        None => {
            let (address, port) = cur_addr.split_at(cur_addr.find(':').unwrap_or(cur_addr.len()));
            (Some(address).filter(|address| is_v4(address))?, port)
        }
    };
    let port_fits = |digits: &str| !digits.is_empty() && digits.bytes().all(|b| b.is_ascii_digit());
    (port.is_empty() || port.strip_prefix(':').is_some_and(port_fits)).then_some(address)
}

/// A private IPv4 address (10/8, 172.16/12, 192.168/16).
pub fn is_private_v4(address: &str) -> bool {
    address.parse::<Ipv4Addr>().is_ok_and(|address| address.is_private())
}

/// Whether IPv4 `address` is inside one of `cidrs` (`192.168.1.5/24`).
pub fn in_subnets(address: &str, cidrs: &[String]) -> bool {
    let Ok(address) = address.parse::<Ipv4Addr>() else { return false };
    cidrs.iter().any(|cidr| {
        let Some((base, bits)) = cidr.split_once('/') else { return false };
        let (Ok(base), Ok(bits @ 8..=32)) = (base.parse::<Ipv4Addr>(), bits.parse::<u32>()) else { return false };
        (address.to_bits() ^ base.to_bits()) >> (32 - bits) == 0
    })
}

/// The first 64 bits of an IPv6 address as four groups (`2401:4900:1c2a:7f10`).
pub fn v6_prefix64(address: &str) -> Option<String> {
    let plain = address.split('%').next()?;
    let parsed: std::net::Ipv6Addr = plain.parse().ok()?;
    let [a, b, c, d, ..] = parsed.segments();
    Some(format!("{a:x}:{b:x}:{c:x}:{d:x}"))
}

/// A global IPv6 address: not link-local, loopback, unique local or Tailscale's own range.
pub fn is_global_v6(address: &str) -> bool {
    let address = address.to_ascii_lowercase();
    address.contains(':') && address != "::1" && !["fe80", "fc", "fd"].iter().any(|local| address.starts_with(local))
}

/// Whether Tailscale reaches `peer` through a relay (a DERP server or a peer relay) rather than
/// directly: it names a relay and no direct address, while the peer is active. Tailscale always
/// names its home DERP region, so a relay alone is not enough.
pub fn is_relayed(peer: &TailscalePeer) -> bool {
    !peer.idle && peer.cur_addr.is_none() && peer.relay.is_some()
}

/// Where Tailscale reaches a phone, for the delay panel and the move to the same Wi-Fi: `Lan`,
/// directly at an address on this computer's own network; `Private`, directly at a private IPv4
/// address on another network; `Internet`, directly at a public address (the phone is on another
/// network or on mobile data); `Relay`, through a relay; `Unknown` when Tailscale does not say (not
/// read, idle, or no direct address).
pub fn tailnet_via(peer: Option<&TailscalePeer>, net: &LocalNet) -> TailnetVia {
    let Some(peer) = peer else { return TailnetVia::Unknown };
    if is_relayed(peer) {
        return TailnetVia::Relay;
    }
    let Some(address) = peer.cur_addr.as_deref().and_then(address_of) else { return TailnetVia::Unknown };
    if address.contains(':') {
        let here = is_global_v6(address) && v6_prefix64(address).is_some_and(|prefix| net.v6.contains(&prefix));
        return if here { TailnetVia::Lan } else { TailnetVia::Internet };
    }
    match is_private_v4(address) {
        false => TailnetVia::Internet,
        true if in_subnets(address, &net.subnets) => TailnetVia::Lan,
        true => TailnetVia::Private,
    }
}

/// Where Tailscale says `peer` is directly reachable on this computer's own network: its private
/// IPv4 address, or its IPv6 address in one of this computer's /64s, which Tailscale often prefers
/// on a home network that has IPv6. The app listens there too, so it is one more address to dial,
/// and the handshake checks the phone's key, so blocked mDNS no longer hides it.
pub fn lan_address_of<'a>(peer: &'a TailscalePeer, net: &LocalNet) -> Option<&'a str> {
    let address = peer.cur_addr.as_deref().and_then(address_of)?;
    (tailnet_via(Some(peer), net) == TailnetVia::Lan).then_some(address)
}

pub fn same_tailnet_name(a: &str, b: &str) -> bool {
    let plain = |name: &str| name.strip_suffix('.').unwrap_or(name).to_lowercase();
    !a.is_empty() && !b.is_empty() && plain(a) == plain(b)
}

/// What can be dialed for one phone now, from the parts of [`crate::Discovery`] that see it.
#[derive(Clone, Copy, Debug, Default)]
pub struct Seen<'a> {
    /// What mDNS or the sweep sees for its key.
    pub lan: &'a [String],
    /// This phone's forwarded USB address, when it is plugged in.
    pub usb: &'a [String],
    pub tailnet: &'a [TailscalePeer],
    /// Tailscale names of the other paired phones.
    pub claimed: &'a [String],
}

/// The addresses to dial for one paired phone, the USB cable first, then the same Wi-Fi.
///
/// On the tailnet, the phone's own Tailscale name wins. A phone paired on the same Wi-Fi (QR
/// pairing nearly always is) has no Tailscale name yet, so then every online Android peer no other
/// paired phone claims is tried too: the handshake checks the phone's key, so another device just
/// fails and the right one is learned ([`tailnet_name_of`]) for next time.
pub fn dial_hosts(phone: &PairedPhone, seen: Seen, net: &LocalNet) -> Vec<String> {
    let is_own = |peer: &&TailscalePeer| {
        phone.tailscale_name.as_deref().is_some_and(|name| same_tailnet_name(&peer.dns_name, name))
            || (!phone.id.is_empty() && peer.fingerprint.as_deref() == Some(&phone.id))
    };
    let own: Vec<_> = seen.tailnet.iter().filter(is_own).collect();
    let unclaimed = |peer: &&TailscalePeer| !seen.claimed.iter().any(|name| same_tailnet_name(name, &peer.dns_name));
    let tail = if own.is_empty() { seen.tailnet.iter().filter(unclaimed).collect() } else { own.clone() };
    // Tailscale reaches this phone directly on this computer's own Wi-Fi: dial it there too, even when mDNS is blocked.
    let near = own.iter().filter_map(|peer| lan_address_of(peer, net)).map(str::to_owned);
    // A saved USB address is an old forward: only the one plugged in now is dialed.
    let known = phone.addresses.iter().filter(|address| !is_usb_host(address)).cloned();
    let all = seen.usb.iter().chain(seen.lan).cloned().chain(near).chain(known).chain(tail.iter().map(|peer| peer.ip.clone()));
    let mut hosts = unique(all);
    hosts.sort_by_key(|host| route_rank(host));
    hosts
}

/// `all` without repeats, the first of each kept.
pub(crate) fn unique(all: impl IntoIterator<Item = String>) -> Vec<String> {
    let mut seen = HashSet::new();
    all.into_iter().filter(|host| seen.insert(host.clone())).collect()
}

/// The Tailscale name of the tailnet peer at `host`, if it is one. A typed name like
/// `pixel.tailnet.ts.net` counts as much as its address.
pub fn tailnet_name_of<'a>(host: &str, tailnet: &'a [TailscalePeer]) -> Option<&'a str> {
    let peer = tailnet.iter().find(|peer| peer.ip.eq_ignore_ascii_case(host) || same_tailnet_name(&peer.dns_name, host))?;
    Some(&peer.dns_name)
}

/// Pairing again with a phone the computer already knew (same key) keeps the addresses and
/// Tailscale name it had, so re-pairing on the same Wi-Fi does not drop the way back over Tailscale.
pub fn keep_known_routes(fresh: PairedPhone, before: Option<&PairedPhone>) -> PairedPhone {
    let Some(before) = before.filter(|before| before.public_key == fresh.public_key) else { return fresh };
    let mut addresses = unique(fresh.addresses.iter().chain(&before.addresses).cloned());
    addresses.truncate(MAX_ADDRESSES);
    PairedPhone { addresses, tailscale_name: fresh.tailscale_name.clone().or_else(|| before.tailscale_name.clone()), ..fresh }
}

/// How many addresses that worked are kept for a phone.
pub(crate) const MAX_ADDRESSES: usize = 6;

#[cfg(test)]
mod tests {
    use super::*;

    fn peer(name: &str, ip: &str) -> TailscalePeer {
        TailscalePeer { name: name.into(), dns_name: format!("{name}.tail1234.ts.net"), ip: ip.into(), ..Default::default() }
    }

    fn at(cur_addr: &str) -> TailscalePeer {
        TailscalePeer { cur_addr: Some(cur_addr.into()), ..peer("pixel", "100.90.1.2") }
    }

    fn phone(addresses: &[&str], tailscale_name: Option<&str>) -> PairedPhone {
        PairedPhone {
            addresses: addresses.iter().map(|address| address.to_string()).collect(),
            tailscale_name: tailscale_name.map(str::to_owned),
            ..Default::default()
        }
    }

    fn here() -> LocalNet {
        LocalNet { subnets: vec!["192.168.1.5/24".into()], v6: vec!["2401:4900:1c2a:7f10".into()] }
    }

    #[test]
    fn hosts_say_their_path() {
        for (host, path) in [
            ("usb:40001", PathKind::Usb),
            ("relay", PathKind::Relay),
            ("100.64.0.1", PathKind::Tailscale),
            ("100.128.0.1", PathKind::Lan),
            ("FD7A:115c:a1e0::5", PathKind::Tailscale),
            ("192.168.1.20", PathKind::Lan),
            ("2401:4900::1", PathKind::Lan),
        ] {
            assert_eq!(path_of(host), path, "{host}");
        }
    }

    #[test]
    fn a_phones_addresses_and_the_tailnet_make_what_is_dialed() {
        let tailnet = [peer("pixel", "100.101.2.3"), peer("tablet", "100.88.7.6")];
        let lan = ["192.168.1.20".to_string()];
        let dial = |phone: PairedPhone, lan: &[String], claimed: &[&str]| {
            let claimed: Vec<String> = claimed.iter().map(|name| name.to_string()).collect();
            dial_hosts(&phone, Seen { lan, tailnet: &tailnet, claimed: &claimed, ..Default::default() }, &here())
        };
        // Paired on Wi-Fi: the Tailscale peers no other phone holds come after the Wi-Fi addresses.
        assert_eq!(dial(phone(&["192.168.1.20"], None), &[], &[]), ["192.168.1.20", "100.101.2.3", "100.88.7.6"]);
        assert_eq!(dial(phone(&["192.168.1.20"], None), &[], &["tablet.tail1234.ts.net"]), ["192.168.1.20", "100.101.2.3"]);
        // Its own Tailscale name wins; one that is gone falls back to the unclaimed peers.
        assert_eq!(dial(phone(&[], Some("Pixel.tail1234.ts.net.")), &lan, &[]), ["192.168.1.20", "100.101.2.3"]);
        assert_eq!(dial(phone(&[], Some("old.tail1234.ts.net")), &[], &["pixel.tail1234.ts.net"]), ["100.88.7.6"]);
        // An old forward is not dialed.
        assert_eq!(
            dial(phone(&["usb:40001", "192.168.1.9"], None), &[], &["pixel.tail1234.ts.net", "tablet.tail1234.ts.net"]),
            ["192.168.1.9"]
        );
    }

    #[test]
    fn a_phone_is_found_on_the_tailnet_by_key_without_a_tailscale_name() {
        let tailnet = [
            TailscalePeer { fingerprint: Some("aa11".into()), ..peer("nord", "100.90.1.2") },
            TailscalePeer { fingerprint: Some("bb22".into()), ..peer("pixel", "100.90.1.3") },
        ];
        let phone = PairedPhone { id: "aa11".into(), ..phone(&["192.168.1.20"], None) };
        let seen = Seen { tailnet: &tailnet, ..Default::default() };
        assert_eq!(dial_hosts(&phone, seen, &here()), ["192.168.1.20", "100.90.1.2"]);
    }

    #[test]
    fn the_phones_own_direct_address_on_this_network_is_dialed_ahead_of_tailscale() {
        for (direct, address) in [("192.168.1.20:41641", "192.168.1.20"), ("[2401:4900:1c2a:7f10::20]:41641", "2401:4900:1c2a:7f10::20")] {
            let tablet = TailscalePeer { cur_addr: Some("192.168.1.30:41641".into()), ..peer("tablet", "100.90.1.3") };
            let tailnet = [at(direct), tablet];
            let seen = Seen { tailnet: &tailnet, ..Default::default() };
            let known = phone(&[], Some("pixel.tail1234.ts.net"));
            assert_eq!(dial_hosts(&known, seen, &here()), [address, "100.90.1.2"]);
            assert_eq!(dial_hosts(&known, seen, &LocalNet::default()), ["100.90.1.2"]);
            // A phone not yet known on the tailnet does not dial other peers' Wi-Fi addresses.
            assert_eq!(dial_hosts(&phone(&[], None), seen, &here()), ["100.90.1.2", "100.90.1.3"]);
        }
    }

    #[test]
    fn a_tailnet_name_is_found_by_address_or_typed_name() {
        let tailnet = [TailscalePeer { dns_name: "nord.tail1234.ts.net.".into(), ..peer("nord", "100.101.102.103") }];
        for (host, name) in [
            ("NORD.tail1234.ts.net", Some("nord.tail1234.ts.net.")),
            ("100.101.102.103", Some("nord.tail1234.ts.net.")),
            ("pixel.tail1234.ts.net", None),
            ("192.168.1.20", None),
        ] {
            assert_eq!(tailnet_name_of(host, &tailnet), name, "{host}");
        }
    }

    #[test]
    fn pairing_the_same_phone_again_keeps_its_name_and_addresses() {
        let before = PairedPhone { public_key: "aa".into(), ..phone(&["100.101.2.3"], Some("pixel.tail1234.ts.net")) };
        let fresh = PairedPhone { public_key: "aa".into(), ..phone(&["192.168.1.20"], None) };
        let kept = keep_known_routes(fresh.clone(), Some(&before));
        assert_eq!(kept.addresses, ["192.168.1.20", "100.101.2.3"]);
        assert_eq!(kept.tailscale_name, before.tailscale_name);
        // A different key is a different phone: nothing carries over.
        assert_eq!(keep_known_routes(fresh.clone(), Some(&PairedPhone { public_key: "bb".into(), ..before })), fresh);
    }

    #[test]
    fn reads_the_address_part_of_cur_addr() {
        for (text, address) in [
            ("192.168.1.20:41641", Some("192.168.1.20")),
            ("[fd00::2]:41641", Some("fd00::2")),
            ("192.168.1.20", Some("192.168.1.20")),
            ("", None),
            ("not an address", None),
        ] {
            assert_eq!(address_of(text), address, "{text}");
        }
    }

    #[test]
    fn private_addresses_and_subnets() {
        for address in ["10.1.2.3", "172.16.0.1", "172.31.255.1", "192.168.0.1"] {
            assert!(is_private_v4(address), "{address}");
        }
        for address in ["172.32.0.1", "100.90.1.2", "8.8.8.8", "192.169.0.1", "fd00::1", "300.1.1.1"] {
            assert!(!is_private_v4(address), "{address}");
        }
        for (address, cidr, inside) in [
            ("192.168.1.20", "192.168.1.5/24", true),
            ("192.168.2.20", "192.168.1.5/24", false),
            ("10.0.200.1", "10.0.0.4/16", true),
            ("10.0.0.4", "10.0.0.4/32", true),
            ("192.168.1.20", "192.168.1.5/0", false),
            ("192.168.1.20", "fe80::1/64", false),
            ("192.168.1.20", "junk", false),
        ] {
            assert_eq!(in_subnets(address, &[cidr.into()]), inside, "{address} in {cidr}");
        }
    }

    #[test]
    fn the_first_64_bits_of_an_ipv6_address() {
        for (address, prefix) in [
            ("2401:4900:1c2a:7f10:abcd::1", Some("2401:4900:1c2a:7f10")),
            ("2401:4900:01c2a:7f10::1", None),
            ("2401:4900::1", Some("2401:4900:0:0")),
            ("2401:4900:1C2A:0007:1:2:3:4", Some("2401:4900:1c2a:7")),
            ("fe80::1%en0", Some("fe80:0:0:0")),
            ("::ffff:192.168.1.2", Some("0:0:0:0")),
            ("192.168.1.2", None),
            ("1:2:3", None),
            ("1::2::3", None),
        ] {
            assert_eq!(v6_prefix64(address).as_deref(), prefix, "{address}");
        }
    }

    #[test]
    fn where_tailscale_reaches_the_phone() {
        assert_eq!(tailnet_via(None, &here()), TailnetVia::Unknown);
        assert_eq!(tailnet_via(Some(&peer("pixel", "100.90.1.2")), &here()), TailnetVia::Unknown);
        let relayed = TailscalePeer { relay: Some("blr".into()), ..peer("pixel", "100.90.1.2") };
        assert_eq!(tailnet_via(Some(&relayed), &here()), TailnetVia::Relay);
        assert_eq!(tailnet_via(Some(&TailscalePeer { idle: true, ..relayed }), &here()), TailnetVia::Unknown);
        let home_v6 = "2401:4900:1c2a:7f10:1234:5678:9abc:def0";
        for (address, via, dialed) in [
            ("192.168.1.20:41641", TailnetVia::Lan, Some("192.168.1.20")),
            ("192.168.7.20:41641", TailnetVia::Private, None),
            ("49.36.1.2:41641", TailnetVia::Internet, None),
            // Tailscale often picks IPv6 on a home network that has it.
            (&format!("[{home_v6}]:41641"), TailnetVia::Lan, Some(home_v6)),
            ("[2409:40f2:1:2:3:4:5:6]:41641", TailnetVia::Internet, None),
        ] {
            let peer = at(address);
            assert_eq!((tailnet_via(Some(&peer), &here()), lan_address_of(&peer, &here())), (via, dialed), "{address}");
        }
        // Public, though on a subnet of this computer's; and Tailscale's own range.
        let public = LocalNet { subnets: vec!["49.36.1.5/24".into()], v6: vec!["fd7a:115c:a1e0:0".into()] };
        assert_eq!(lan_address_of(&at("49.36.1.2:41641"), &public), None);
        assert_eq!(lan_address_of(&at("[fd7a:115c:a1e0::5]:41641"), &public), None);
    }
}
