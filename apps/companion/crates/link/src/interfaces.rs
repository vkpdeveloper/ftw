//! This computer's own network addresses.

use std::net::IpAddr;
use std::sync::Mutex;

use if_addrs::{IfAddr, Interface, get_if_addrs};

use crate::hosts::{LocalNet, is_global_v6, v6_prefix64};
use crate::lock;

/// The networks [`signature`] last read.
static LAST: Mutex<Option<LocalNet>> = Mutex::new(None);

/// Every address but loopback's, as the system lists them.
fn outside() -> Vec<Interface> {
    let mut all = get_if_addrs().unwrap_or_default();
    all.retain(|interface| !interface.is_loopback());
    all
}

fn net_of(all: &[Interface]) -> LocalNet {
    let mut net = LocalNet::default();
    for interface in all {
        match &interface.addr {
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

/// This computer's IPv4 subnets and global IPv6 networks now.
pub fn local_net() -> LocalNet {
    net_of(&outside())
}

/// The same as [`crate::NetWatch`] last saw them, for what is shown: a state is built far more often than they
/// change. A dial asks [`local_net`].
pub fn last_net() -> LocalNet {
    let last = lock(&LAST).clone();
    last.unwrap_or_else(local_net)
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
/// [`crate::NetWatch`]. Keeps what it read for [`last_net`].
pub fn signature() -> String {
    let now = outside();
    *lock(&LAST) = Some(net_of(&now));
    let mut all: Vec<String> = now.iter().map(|interface| interface.ip().to_string()).collect();
    all.sort();
    all.dedup();
    all.join(" ")
}
