//! This computer's own network addresses.

use std::net::IpAddr;

use if_addrs::{IfAddr, Interface, get_if_addrs};

use crate::hosts::{LocalNet, is_global_v6, v6_prefix64};

/// Every address but loopback's, as the system lists them.
fn outside() -> Vec<Interface> {
    let mut all = get_if_addrs().unwrap_or_default();
    all.retain(|interface| !interface.is_loopback());
    all
}

/// This computer's IPv4 subnets and global IPv6 networks now.
pub fn local_net() -> LocalNet {
    let mut net = LocalNet::default();
    for interface in outside() {
        match interface.addr {
            IfAddr::V4(v4) => net.subnets.push(format!("{}/{}", v4.ip, v4.prefixlen)),
            IfAddr::V6(v6) => {
                let address = v6.ip.to_string();
                let prefix = v6_prefix64(&address).filter(|_| is_global_v6(&address));
                if let Some(prefix) = prefix.filter(|prefix| !net.v6.contains(prefix)) {
                    net.v6.push(prefix);
                }
            }
        }
    }
    net
}

/// This computer's IPv4 addresses.
pub fn own_v4() -> Vec<String> {
    let v4 = |interface: Interface| match interface.ip() {
        IpAddr::V4(ip) => Some(ip.to_string()),
        IpAddr::V6(_) => None,
    };
    outside().into_iter().filter_map(v4).collect()
}

/// Every address in one text that changes when this computer's network does, for
/// [`crate::NetWatch`].
pub fn signature() -> String {
    let mut all: Vec<String> = outside().iter().map(|interface| interface.ip().to_string()).collect();
    all.sort();
    all.dedup();
    all.join(" ")
}
