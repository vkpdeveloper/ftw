//! The Android phones on this computer's tailnet, asked of Tailscale itself.

use std::collections::BTreeMap;
use std::path::Path;
use std::time::Duration;

use calm_logic_host::settings::this_os;
use calm_types::bridge::OsName;
use serde::Deserialize;
use serde_json::{Map, Value};
use tokio::time::Instant;

use crate::process::{output, quiet};
use crate::tsapi::{LocalApi, MOST_STATUS, ask_status, find_apis};

const CLI_TIMEOUT: Duration = Duration::from_secs(5);
/// With no LocalAPI answering, it is looked for again this often (the App Store app's needs an
/// lsof), and on a change of network.
const API_LOOK_EVERY: Duration = Duration::from_secs(5 * 60);

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct TailscalePeer {
    pub name: String,
    pub dns_name: String,
    pub ip: String,
    /// The phone's key fingerprint, once a peek at its handshake read it; how one phone is told
    /// apart from another.
    pub fingerprint: Option<String>,
    /// Where Tailscale reaches the phone directly (`CurAddr`, an address and port), when it does;
    /// `None` while it goes through a relay or is idle.
    pub cur_addr: Option<String>,
    /// The relay Tailscale would go through (`Relay`, a DERP region, or `PeerRelay`), when it says.
    pub relay: Option<String>,
    /// Tailscale said this peer is not active, so no `cur_addr` says nothing about the route.
    pub idle: bool,
}

/// Where the Tailscale CLI may live, tried in order until one answers. An app opened from Finder,
/// the Dock, at login or from the Start menu does not get the shell's PATH, so the usual install
/// spots are listed by full path.
fn tailscale_commands(os: OsName, program_files: Option<String>) -> Vec<String> {
    match os {
        OsName::Darwin => [
            // Mac App Store and standalone app: the app binary is the CLI.
            "/Applications/Tailscale.app/Contents/MacOS/Tailscale",
            // Standalone app's CLI integration, Homebrew on Intel and Apple silicon.
            "/usr/local/bin/tailscale",
            "/opt/homebrew/bin/tailscale",
            "tailscale",
        ]
        .map(str::to_owned)
        .into(),
        OsName::Win32 => {
            let program_files = program_files.unwrap_or_else(|| "C:\\Program Files".into());
            vec![format!("{program_files}\\Tailscale\\tailscale.exe"), "tailscale".into()]
        }
        OsName::Linux => ["/usr/bin/tailscale", "/usr/local/bin/tailscale", "/snap/bin/tailscale", "tailscale"].map(str::to_owned).into(),
    }
}

/// Online Android peers in `tailscale status --json` output; none when it is not that.
pub fn android_peers(json: &str) -> Vec<TailscalePeer> {
    #[derive(Deserialize)]
    #[serde(rename_all = "PascalCase")]
    struct Peer {
        host_name: String,
        #[serde(rename = "DNSName")]
        dns_name: String,
        #[serde(rename = "OS")]
        os: String,
        online: bool,
        #[serde(rename = "TailscaleIPs", default)]
        ips: Option<Vec<String>>,
        /// Not every Tailscale version has the rest: only what is there, and of the right kind, is kept.
        #[serde(flatten)]
        others: Map<String, Value>,
    }
    #[derive(Deserialize)]
    struct Status {
        #[serde(rename = "Peer", default)]
        peers: Option<BTreeMap<String, Value>>,
    }
    let Ok(Status { peers: Some(peers) }) = serde_json::from_str(json) else { return Vec::new() };
    let android = |peer: Value| {
        let peer = Peer::deserialize(peer).ok().filter(|peer| peer.os == "android" && peer.online)?;
        let text = |field: &str| peer.others.get(field)?.as_str().map(str::trim).filter(|text| !text.is_empty()).map(str::to_owned);
        Some(TailscalePeer {
            ip: peer.ips?.into_iter().next()?,
            cur_addr: text("CurAddr"),
            relay: text("Relay").or_else(|| text("PeerRelay")),
            idle: peer.others.get("Active") == Some(&Value::Bool(false)),
            dns_name: peer.dns_name.strip_suffix('.').unwrap_or(&peer.dns_name).to_owned(),
            name: peer.host_name,
            fingerprint: None,
        })
    };
    peers.into_values().filter_map(android).collect()
}

/// Whether `text` is `tailscale status --json` output.
fn is_status_json(text: &str) -> bool {
    let status: Map<String, Value> = serde_json::from_str(text).unwrap_or_default();
    ["BackendState", "Peer", "Self"].iter().any(|field| status.contains_key(*field))
}

/// Reads the tailnet: from tailscaled's LocalAPI where it answers, else from the CLI. It remembers
/// what answered.
#[derive(Default)]
pub(crate) struct Tailscale {
    command: Option<String>,
    api: Option<LocalApi>,
    api_looked_at: Option<Instant>,
}

impl Tailscale {
    /// Whether Tailscale answered here the last time the tailnet was read.
    pub fn is_here(&self) -> bool {
        self.api.is_some() || self.command.is_some()
    }

    /// Whether the tailnet is read through the LocalAPI, which costs no process, so it can be read
    /// often.
    pub fn has_api(&self) -> bool {
        self.api.is_some()
    }

    /// Online Android peers. `fresh` looks for the LocalAPI again now (the network changed).
    pub async fn peers(&mut self, fresh: bool) -> Vec<TailscalePeer> {
        self.status(fresh).await.map(|status| android_peers(&status)).unwrap_or_default()
    }

    async fn status(&mut self, mut fresh: bool) -> Option<String> {
        if let Some(api) = &self.api {
            if let Some(status) = ask_status(api).await.filter(|status| is_status_json(status)) {
                return Some(status);
            }
            self.api = None;
            fresh = true;
        }
        if fresh || self.api_looked_at.is_none_or(|looked| looked.elapsed() >= API_LOOK_EVERY) {
            self.api_looked_at = Some(Instant::now());
            for api in find_apis().await {
                if let Some(status) = ask_status(&api).await.filter(|status| is_status_json(status)) {
                    self.api = Some(api);
                    return Some(status);
                }
            }
        }
        let mut commands = tailscale_commands(this_os(), std::env::var("ProgramFiles").ok());
        commands.retain(|bin| !bin.contains(['/', '\\']) || Path::new(bin).exists());
        if let Some(working) = self.command.take() {
            commands.retain(|bin| *bin != working);
            commands.insert(0, working);
        }
        for bin in commands {
            if let Some(status) = cli_status(&bin).await {
                self.command = Some(bin);
                return Some(status);
            }
        }
        None
    }
}

async fn cli_status(bin: &str) -> Option<String> {
    let mut command = quiet(bin);
    // The Mac app binary runs as the CLI only when it sees a shell (SHLVL, TERM, ...). Started from
    // CalmOS opened from Finder, the Dock or at login, it opened the Tailscale app instead and
    // printed nothing, so no phone on the tailnet was ever found. TAILSCALE_BE_CLI forces CLI mode
    // (Tailscale's own documented switch); other platforms ignore it.
    command.args(["status", "--json"]).env("TAILSCALE_BE_CLI", "1");
    // `status` can fail (for example with a version warning) yet still print the JSON.
    let printed = output(command, CLI_TIMEOUT, MOST_STATUS as u64).await?;
    Some(printed.text).filter(|text| is_status_json(text))
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;

    #[test]
    fn online_android_peers_come_out_of_the_status() {
        let status = json!({
            "Self": { "HostName": "macmini", "OS": "macOS" },
            "Peer": {
                "a": { "HostName": "nord", "DNSName": "nord.tail1234.ts.net.", "OS": "android", "Online": true, "TailscaleIPs": ["100.90.1.2", "fd7a::1"] },
                "b": { "HostName": "iphone", "DNSName": "iphone.tail1234.ts.net.", "OS": "iOS", "Online": true, "TailscaleIPs": ["100.90.1.3"] },
                "c": { "HostName": "old", "DNSName": "old.tail1234.ts.net.", "OS": "android", "Online": false, "TailscaleIPs": ["100.90.1.4"] },
                "d": { "HostName": "new", "DNSName": "new.tail1234.ts.net.", "OS": "android", "Online": true, "TailscaleIPs": null },
            },
        });
        let nord =
            TailscalePeer { name: "nord".into(), dns_name: "nord.tail1234.ts.net".into(), ip: "100.90.1.2".into(), ..Default::default() };
        assert_eq!(android_peers(&status.to_string()), [nord]);
        for text in ["", "Tailscale is stopped.", "{}"] {
            assert_eq!(android_peers(text), [], "{text}");
        }
    }

    #[test]
    fn how_tailscale_reaches_a_peer_is_kept_when_it_says() {
        for (said, cur_addr, relay, idle) in [
            (json!({ "CurAddr": "192.168.1.20:41641", "Relay": "blr", "Active": true }), Some("192.168.1.20:41641"), Some("blr"), false),
            (json!({ "CurAddr": "", "Relay": "blr", "Active": false }), None, Some("blr"), true),
            (json!({ "PeerRelay": "10.0.0.9:7777" }), None, Some("10.0.0.9:7777"), false),
            // Fields of the wrong kind, as on other versions.
            (json!({ "CurAddr": 42, "Relay": null, "Active": "yes" }), None, None, false),
        ] {
            let mut peer =
                json!({ "HostName": "p", "DNSName": "p.ts.net.", "OS": "android", "Online": true, "TailscaleIPs": ["100.90.1.2"] });
            peer.as_object_mut().unwrap().extend(said.as_object().unwrap().clone());
            let read = android_peers(&json!({ "Peer": { "a": peer } }).to_string()).remove(0);
            assert_eq!((read.cur_addr.as_deref(), read.relay.as_deref(), read.idle), (cur_addr, relay, idle), "{said}");
        }
    }

    #[test]
    fn only_real_status_output_counts_as_an_answer() {
        for (text, real) in [(r#"{"BackendState":"Running","Peer":{}}"#, true), ("", false), (r#"{"error":"x"}"#, false)] {
            assert_eq!(is_status_json(text), real, "{text}");
        }
    }

    #[test]
    fn the_cli_is_looked_for_by_full_path_before_path() {
        for (os, first) in [
            (OsName::Darwin, "/Applications/Tailscale.app/Contents/MacOS/Tailscale"),
            (OsName::Win32, "D:\\Apps\\Tailscale\\tailscale.exe"),
            (OsName::Linux, "/usr/bin/tailscale"),
        ] {
            let commands = tailscale_commands(os, Some("D:\\Apps".into()));
            assert_eq!((commands[0].as_str(), commands.last().unwrap().as_str()), (first, "tailscale"));
        }
    }
}
