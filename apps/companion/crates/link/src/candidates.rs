//! The phones this computer sees, one entry each, for the pairing page.

use calm_core::hex;
use calm_core::noise::fingerprint;
use calm_core::relay::account::AccountDevice;
use calm_core::relay::{RELAY_HOST, RelayRole};
use calm_logic_host::address::PHONE_PORT;
use calm_types::bridge::{Candidate, PathKind};

use crate::hosts::path_of;
use crate::store::PairedPhone;
use crate::sweep::LanPhone;
use crate::tailscale::TailscalePeer;
use crate::usb::UsbPhone;

fn candidate(key: String, name: &str, host: &str, port: u16, fingerprint: Option<&str>) -> Candidate {
    let path = path_of(host);
    Candidate {
        key,
        name: name.into(),
        host: host.into(),
        port,
        path,
        routes: Some(vec![path]),
        fingerprint: fingerprint.map(str::to_owned),
        tailscale_name: None,
        tailscale_host: None,
        usb_host: None,
        relay_key: None,
        paired: false,
    }
}

fn also(candidate: &mut Candidate, route: PathKind) {
    let routes = candidate.routes.get_or_insert_with(|| vec![candidate.path]);
    if !routes.contains(&route) {
        routes.push(route);
    }
}

fn is_paired(phones: &[PairedPhone], id: Option<&str>) -> bool {
    phones.iter().any(|phone| id == Some(phone.id.as_str()))
}

/// One entry per phone. A phone is known by its key, so the same phone seen on the same Wi-Fi and
/// on the tailnet is one candidate: it dials over Wi-Fi and carries its Tailscale name, so pairing
/// saves both routes. A tailnet peer is listed only once its key was read, which also leaves out
/// Android devices on the tailnet that do not run the app. A phone on the USB cable is one more
/// route of the same entry, or its own entry when it is seen nowhere else; it too is listed only
/// once its key was read.
pub fn merge_candidates(lan: &[LanPhone], tailnet: &[TailscalePeer], usb: &[UsbPhone], phones: &[PairedPhone]) -> Vec<Candidate> {
    let mut list: Vec<Candidate> = Vec::new();
    for phone in lan {
        let Some(address) = phone.addresses.first() else { continue };
        let id = phone.fingerprint.as_deref();
        let key = format!("lan:{}", id.unwrap_or(address));
        if list.iter().all(|candidate| candidate.key != key) {
            let paired = is_paired(phones, id);
            list.push(Candidate { paired, ..candidate(key, &phone.name, address, phone.port, id) });
        }
    }
    let on_lan = list.len();
    for peer in tailnet {
        let Some(id) = peer.fingerprint.as_deref() else { continue };
        match list.iter().position(|candidate| candidate.fingerprint.as_deref() == Some(id)) {
            Some(at) if at < on_lan => {
                list[at].tailscale_name = Some(peer.dns_name.clone());
                list[at].tailscale_host = Some(peer.ip.clone());
                also(&mut list[at], PathKind::Tailscale);
            }
            Some(_) => {}
            None => {
                let by_name = phones.iter().any(|phone| phone.tailscale_name.as_ref() == Some(&peer.dns_name));
                list.push(Candidate {
                    path: PathKind::Tailscale,
                    routes: Some(vec![PathKind::Tailscale]),
                    tailscale_name: Some(peer.dns_name.clone()),
                    paired: by_name || is_paired(phones, Some(id)),
                    ..candidate(format!("ts:{}", peer.dns_name), &peer.name, &peer.ip, PHONE_PORT, Some(id))
                });
            }
        }
    }
    for phone in usb {
        let Some(id) = phone.fingerprint.as_deref() else { continue };
        match list.iter_mut().find(|candidate| candidate.fingerprint.as_deref() == Some(id)) {
            Some(same) => {
                same.usb_host = Some(phone.host.clone());
                also(same, PathKind::Usb);
            }
            None => list.push(Candidate {
                usb_host: Some(phone.host.clone()),
                paired: is_paired(phones, Some(id)),
                ..candidate(format!("usb:{id}"), &phone.name, &phone.host, PHONE_PORT, Some(id))
            }),
        }
    }
    list
}

/// `list` with the phones on this computer's relay account: one already found gets the relay as
/// one more route (the same key is the same phone), and one found nowhere else is its own entry.
/// Either pairs over the relay.
pub fn with_account_phones(mut list: Vec<Candidate>, devices: &[AccountDevice], phones: &[PairedPhone]) -> Vec<Candidate> {
    for device in devices.iter().filter(|device| device.role == RelayRole::Phone) {
        let Some(id) = hex::decode(&device.key).map(|key| fingerprint(&key)) else { continue };
        match list.iter_mut().find(|candidate| candidate.fingerprint.as_ref() == Some(&id)) {
            Some(same) => {
                same.relay_key = Some(device.key.clone());
                also(same, PathKind::Relay);
            }
            None => {
                let name = if device.name.is_empty() { "Phone" } else { &device.name };
                list.push(Candidate {
                    relay_key: Some(device.key.clone()),
                    paired: is_paired(phones, Some(&id)),
                    ..candidate(format!("relay:{id}"), name, RELAY_HOST, PHONE_PORT, Some(&id))
                });
            }
        }
    }
    list
}

#[cfg(test)]
mod tests {
    use super::*;

    fn lan(id: &str) -> LanPhone {
        LanPhone { name: "Nord".into(), fingerprint: Some(id.into()), addresses: vec!["192.168.1.20".into()], port: PHONE_PORT }
    }

    fn peer(name: &str, ip: &str, id: Option<&str>) -> TailscalePeer {
        TailscalePeer {
            name: name.into(),
            dns_name: format!("{name}.tail1234.ts.net"),
            ip: ip.into(),
            fingerprint: id.map(str::to_owned),
            ..Default::default()
        }
    }

    fn cabled(host: &str, id: Option<&str>) -> UsbPhone {
        UsbPhone { serial: host.into(), name: "Pixel".into(), host: host.into(), fingerprint: id.map(str::to_owned) }
    }

    fn paired(id: &str) -> PairedPhone {
        PairedPhone { id: id.into(), ..Default::default() }
    }

    #[test]
    fn a_phone_seen_on_several_routes_is_one_entry_that_dials_wifi() {
        let tailnet = [peer("nord", "100.90.1.2", Some("aa11")), peer("pixel", "100.90.1.3", Some("bb22")), peer("tv", "100.90.1.4", None)];
        let usb = [cabled("usb:41234", Some("aa11")), cabled("usb:41500", Some("cc33")), cabled("usb:41600", None)];
        let list = merge_candidates(&[lan("aa11")], &tailnet, &usb, &[paired("cc33")]);
        // The tv and the last cable, whose keys could not be read, are not listed.
        let seen: Vec<_> = list.iter().map(|c| (c.key.as_str(), c.host.as_str(), c.routes.as_deref().unwrap(), c.paired)).collect();
        use PathKind::*;
        assert_eq!(
            seen,
            [
                ("lan:aa11", "192.168.1.20", [Lan, Tailscale, Usb].as_slice(), false),
                ("ts:pixel.tail1234.ts.net", "100.90.1.3", &[Tailscale], false),
                ("usb:cc33", "usb:41500", &[Usb], true),
            ]
        );
        let both = &list[0];
        assert_eq!(
            (both.tailscale_name.as_deref(), both.tailscale_host.as_deref(), both.usb_host.as_deref()),
            (Some("nord.tail1234.ts.net"), Some("100.90.1.2"), Some("usb:41234"))
        );
    }

    #[test]
    fn a_phone_paired_on_one_route_counts_as_paired_on_the_other() {
        let tailnet = [peer("nord", "100.90.1.2", Some("aa11")), peer("pixel", "100.90.1.3", Some("bb22"))];
        let by_name = PairedPhone { tailscale_name: Some("pixel.tail1234.ts.net".into()), ..paired("old") };
        let list = merge_candidates(&[], &tailnet, &[], &[paired("aa11"), by_name]);
        assert!(list.iter().all(|candidate| candidate.paired));
    }

    #[test]
    fn a_phone_on_the_relay_account_is_one_more_route_or_its_own_entry() {
        let device = |byte: u8, name: &str, role| AccountDevice {
            key: hex::encode(&[byte; 32]),
            name: name.into(),
            platform: "android".into(),
            role,
            since: 0,
        };
        let devices =
            [device(1, "OnePlus Nord 6", RelayRole::Phone), device(2, "", RelayRole::Phone), device(3, "Mac mini", RelayRole::Computer)];
        let (nord, away) = (fingerprint(&[1; 32]), fingerprint(&[2; 32]));
        let list = with_account_phones(merge_candidates(&[lan(&nord)], &[], &[], &[]), &devices, &[paired(&away)]);
        assert_eq!(list.len(), 2);
        assert_eq!(
            (list[0].host.as_str(), list[0].path, list[0].relay_key.as_ref()),
            ("192.168.1.20", PathKind::Lan, Some(&devices[0].key))
        );
        assert_eq!(list[0].routes, Some(vec![PathKind::Lan, PathKind::Relay]));
        assert_eq!((list[1].key.clone(), list[1].name.as_str(), list[1].host.as_str()), (format!("relay:{away}"), "Phone", "relay"));
        assert!(list[1].paired);
    }
}
