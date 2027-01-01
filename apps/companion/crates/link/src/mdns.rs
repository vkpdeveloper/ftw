//! Phones that announce `_calmos._tcp` on the local network.

use std::net::IpAddr;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_logic_host::address::PHONE_PORT;
use mdns_sd::{ResolvedService, ServiceDaemon, ServiceEvent, instance_name_unescaped};
use tokio::sync::Notify;
use tokio::time::Instant;

use crate::lock;
use crate::netwatch::at;
use crate::sweep::LanPhone;
use crate::timer::Task;

const SERVICE: &str = "_calmos._tcp.local.";
/// Before asking again when the browse ended by itself.
const AGAIN: Duration = Duration::from_secs(5);
/// How often, in seconds, the daemon lists this computer's network interfaces to browse on a new
/// one. [`crate::NetWatch`] tells of a change, so this is only a fallback ...
const CHECK_SLOW: u32 = 300;
/// ... but for [`SETTLE`] after a change, as addresses come one by one.
const CHECK_FAST: u32 = 1;
const SETTLE: Duration = Duration::from_secs(5);

/// Each phone by its service name, in the order they came.
type Found = Arc<Mutex<Vec<(String, LanPhone)>>>;

/// Browses until it is dropped.
pub(crate) struct Mdns {
    found: Found,
    again: Arc<Notify>,
    /// The network changed since the daemon was last told to look closely.
    moved: Arc<AtomicBool>,
    _task: Task,
}

impl Mdns {
    /// `on_change` gets the phones when one comes, goes or changes.
    pub fn start(on_change: impl Fn(&[LanPhone]) + Send + 'static) -> Self {
        // A start counts as a change: an interface may come up before NetWatch's first look.
        let (found, again, moved) = (Found::default(), Arc::new(Notify::new()), Arc::new(AtomicBool::new(true)));
        let task = Task::spawn(browse(found.clone(), again.clone(), moved.clone(), on_change));
        Self { found, again, moved, _task: task }
    }

    /// Asks the network again now, rather than when the next query is due. `moved`: the network
    /// changed, so the interfaces are looked at closely for a moment too.
    pub fn ask_again(&self, moved: bool) {
        if moved {
            self.moved.store(true, Ordering::Relaxed);
        }
        self.again.notify_one();
    }

    pub fn phones(&self) -> Vec<LanPhone> {
        phones(&self.found)
    }
}

fn phones(found: &Found) -> Vec<LanPhone> {
    lock(found).iter().map(|(_, phone)| phone.clone()).collect()
}

/// The daemon's thread ends with this.
struct Daemon(ServiceDaemon);

impl Drop for Daemon {
    fn drop(&mut self) {
        let _ = self.0.shutdown();
    }
}

async fn browse(found: Found, again: Arc<Notify>, moved: Arc<AtomicBool>, on_change: impl Fn(&[LanPhone]) + Send) {
    let daemon = match ServiceDaemon::new() {
        Ok(daemon) => Daemon(daemon),
        // A network with no multicast route: discovery goes quiet, and the sweep looks instead.
        Err(error) => return eprintln!("mdns: {error}"),
    };
    let mut settled_at = None;
    loop {
        if moved.swap(false, Ordering::Relaxed) {
            let _ = daemon.0.set_ip_check_interval(CHECK_FAST);
            settled_at = Some(Instant::now() + SETTLE);
        }
        // Browsing again sends the query again, and tells of what is already known.
        let events = match daemon.0.browse(SERVICE) {
            Ok(events) => events,
            Err(error) => return eprintln!("mdns: {error}"),
        };
        loop {
            let event = tokio::select! {
                event = events.recv_async() => event,
                () = again.notified() => break,
                () = at(settled_at) => {
                    settled_at = None;
                    let _ = daemon.0.set_ip_check_interval(CHECK_SLOW);
                    continue;
                }
            };
            let changed = match event {
                Ok(ServiceEvent::ServiceResolved(service)) => put(&found, &service),
                Ok(ServiceEvent::ServiceRemoved(_, name)) => remove(&found, &name),
                Ok(_) => false,
                Err(_) => {
                    tokio::time::sleep(AGAIN).await;
                    break;
                }
            };
            if changed {
                on_change(&phones(&found));
            }
        }
    }
}

fn remove(found: &Found, name: &str) -> bool {
    let mut found = lock(found);
    let before = found.len();
    found.retain(|(service, _)| service != name);
    found.len() < before
}

fn put(found: &Found, service: &ResolvedService) -> bool {
    let Some(phone) = phone_of(service) else { return remove(found, &service.fullname) };
    let mut found = lock(found);
    match found.iter_mut().find(|(name, _)| *name == service.fullname) {
        Some((_, known)) if *known == phone => false,
        Some((_, known)) => {
            *known = phone;
            true
        }
        None => {
            found.push((service.fullname.clone(), phone));
            true
        }
    }
}

/// `None` for a service without an address that can be dialed.
fn phone_of(service: &ResolvedService) -> Option<LanPhone> {
    let mut all: Vec<IpAddr> = service.addresses.iter().map(|address| address.to_ip_addr()).collect();
    all.sort();
    let link_local = |address: &IpAddr| matches!(address, IpAddr::V6(v6) if v6.is_unicast_link_local());
    let text = |of: &dyn Fn(&IpAddr) -> bool| all.iter().filter(|address| of(address)).map(IpAddr::to_string).collect::<Vec<_>>();
    let mut addresses = text(&IpAddr::is_ipv4);
    if addresses.is_empty() {
        addresses = text(&|address| !link_local(address));
    }
    if addresses.is_empty() {
        return None;
    }
    let said = |key: &str| service.txt_properties.get_property_val_str(key).map(str::to_owned);
    Some(LanPhone {
        name: said("name").unwrap_or_else(|| instance_name_unescaped(&service.fullname)),
        fingerprint: said("id"),
        addresses,
        port: if service.port == 0 { PHONE_PORT } else { service.port },
    })
}

#[cfg(test)]
mod tests {
    use mdns_sd::ServiceInfo;

    use super::*;

    fn service(addresses: &str, port: u16, txt: &[(&str, &str)]) -> ResolvedService {
        ServiceInfo::new(SERVICE, "Pixel.6", "pixel.local.", addresses, port, txt).unwrap().as_resolved_service()
    }

    #[test]
    fn a_service_reads_as_a_phone() {
        let named = service("fe80::1,192.168.1.20,2401::5", 4000, &[("name", "Nord"), ("id", "aa11")]);
        let phone = LanPhone { name: "Nord".into(), fingerprint: Some("aa11".into()), addresses: vec!["192.168.1.20".into()], port: 4000 };
        assert_eq!(phone_of(&named), Some(phone));
        // Without its own fields: the service's name and the usual port, and IPv6 when there is no IPv4.
        let bare = LanPhone { name: "Pixel.6".into(), fingerprint: None, addresses: vec!["2401::5".into()], port: PHONE_PORT };
        assert_eq!(phone_of(&service("fe80::1,2401::5", 0, &[])), Some(bare));
        assert_eq!(phone_of(&service("fe80::1", 4000, &[])), None);
    }

    #[test]
    fn a_phone_that_comes_back_the_same_changes_nothing() {
        let found = Found::default();
        let first = service("192.168.1.20", 4000, &[("id", "aa11")]);
        assert!(put(&found, &first));
        assert!(!put(&found, &first));
        assert!(put(&found, &service("192.168.1.21", 4000, &[("id", "aa11")])));
        assert!(remove(&found, &first.fullname));
        assert!(!remove(&found, &first.fullname));
    }
}
