//! Tailscale's LocalAPI: the same status `tailscale status --json` prints, asked of tailscaled
//! directly, so reading the tailnet starts no process.
//!
//! tailscaled listens on a Unix socket (Linux, and the open-source tailscaled on macOS) or a named
//! pipe (Windows); the Mac apps listen on a localhost port with a token instead, which the
//! standalone app keeps in /Library/Tailscale and the App Store app in its sandbox, found the way
//! Tailscale's own CLI finds it (lsof on the IPNExtension, once). Where none answers,
//! [`crate::tailscale`] falls back to the CLI, less often.

use std::fs;
use std::path::Path;
use std::time::Duration;

use base64::Engine;
use base64::engine::general_purpose::STANDARD as BASE64;
use calm_logic_host::settings::this_os;
use calm_types::bridge::OsName;
use tokio::net::TcpStream;
use tokio::time::timeout;

use crate::http::{Request, Transport, exchange};

const STATUS_PATH: &str = "/localapi/v0/status";
/// The Host Tailscale's own client sends; tailscaled checks it.
const API_HOST: &str = "local-tailscaled.sock";
const TIMEOUT: Duration = Duration::from_secs(3);
pub(crate) const MOST_STATUS: usize = 4 * 1024 * 1024;
const MACSYS_DIR: &str = "/Library/Tailscale";
const MAC_APP: &str = "/Applications/Tailscale.app";

#[derive(Clone, PartialEq, Eq)]
pub enum LocalApi {
    /// A Unix socket, or a named pipe on Windows.
    Socket(String),
    Port {
        port: u16,
        token: String,
    },
}

impl std::fmt::Debug for LocalApi {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::Socket(path) => write!(f, "Socket({path})"),
            Self::Port { port, .. } => write!(f, "Port({port})"),
        }
    }
}

/// Where tailscaled's own socket or pipe may be, tried in order.
fn socket_paths(os: OsName) -> &'static [&'static str] {
    match os {
        OsName::Darwin => &["/var/run/tailscaled.socket"],
        OsName::Win32 => &[r"\\.\pipe\ProtectedPrefix\Administrators\Tailscale\tailscaled"],
        OsName::Linux => &["/var/run/tailscale/tailscaled.sock", "/run/tailscale/tailscaled.sock"],
    }
}

fn port_and_token(port: &str, token: &str) -> Option<LocalApi> {
    let digits = (1..=5).contains(&port.len()) && port.bytes().all(|b| b.is_ascii_digit());
    let port = port.parse().ok().filter(|port| digits && *port > 0)?;
    let fits = (1..=128).contains(&token.len()) && token.bytes().all(|b| b.is_ascii_alphanumeric() || matches!(b, b'_' | b'-'));
    fits.then(|| LocalApi::Port { port, token: token.into() })
}

/// The standalone Mac app: `ipnport` is a link whose target is the port, and
/// `sameuserproof-<port>` holds the token.
fn macsys_endpoint(dir: &Path) -> Option<LocalApi> {
    let port = fs::read_link(dir.join("ipnport")).ok()?;
    let port = port.to_str()?.trim();
    // Checked before it becomes part of a path.
    port.parse::<u16>().ok()?;
    let token = fs::read_to_string(dir.join(format!("sameuserproof-{port}"))).ok()?;
    port_and_token(port, token.trim())
}

/// The App Store app, from `lsof -n -a -u<uid> -c IPNExtension -F`: the file it holds open,
/// `.../<group>.io.tailscale.ipn.macos/sameuserproof-<port>-<token>`.
fn lsof_endpoint(output: &str) -> Option<LocalApi> {
    output.lines().find_map(|line| {
        let (_, proof) = line.split_once(".tailscale.ipn.macos/sameuserproof-")?;
        let (port, token) = proof.trim().split_once('-')?;
        port_and_token(port, token)
    })
}

fn status_request(api: &LocalApi) -> Request<'_> {
    let mut request = Request::get(API_HOST, STATUS_PATH).header("Sec-Tailscale", "localapi");
    if let LocalApi::Port { token, .. } = api {
        request = request.header("Authorization", format!("Basic {}", BASE64.encode(format!(":{token}"))));
    }
    request
}

async fn connect(api: &LocalApi) -> std::io::Result<Box<dyn Transport>> {
    match api {
        LocalApi::Port { port, .. } => Ok(Box::new(TcpStream::connect(("127.0.0.1", *port)).await?)),
        #[cfg(unix)]
        LocalApi::Socket(path) => Ok(Box::new(tokio::net::UnixStream::connect(path).await?)),
        #[cfg(windows)]
        LocalApi::Socket(path) => Ok(Box::new(tokio::net::windows::named_pipe::ClientOptions::new().open(path)?)),
    }
}

/// The status JSON from `api`, or `None` when it does not answer with one.
pub async fn ask_status(api: &LocalApi) -> Option<String> {
    let ask = async { exchange(connect(api).await.ok()?, status_request(api), MOST_STATUS).await.ok() };
    let answer = timeout(TIMEOUT, ask).await.ok()??;
    if answer.status != 200 {
        return None;
    }
    String::from_utf8(answer.body).ok()
}

#[cfg(target_os = "macos")]
async fn lsof_api() -> Option<LocalApi> {
    use std::os::unix::fs::MetadataExt;

    // The home folder's owner is this user, which saves an FFI call for the uid.
    let uid = fs::metadata(std::env::home_dir()?).ok()?.uid();
    let mut command = crate::process::quiet("/usr/sbin/lsof");
    command.args(["-n", "-a", &format!("-u{uid}"), "-c", "IPNExtension", "-F"]);
    lsof_endpoint(&crate::process::output(command, Duration::from_secs(5), MOST_STATUS as u64).await?.text)
}

#[cfg(not(target_os = "macos"))]
async fn lsof_api() -> Option<LocalApi> {
    lsof_endpoint("")
}

/// Every LocalAPI endpoint worth trying here, cheapest first; the App Store app's needs one lsof,
/// skipped only when the standalone app's files lead to an endpoint that answers: they stay behind
/// when it is removed.
pub async fn find_apis() -> Vec<LocalApi> {
    let os = this_os();
    // Windows pipes are not files that can be looked for: tried as they are.
    let there = |path: &&&str| os == OsName::Win32 || Path::new(path).exists();
    let mut found: Vec<_> = socket_paths(os).iter().filter(there).map(|path| LocalApi::Socket(path.to_string())).collect();
    if os != OsName::Darwin {
        return found;
    }
    let macsys = macsys_endpoint(Path::new(MACSYS_DIR));
    let answers = match &macsys {
        Some(api) => ask_status(api).await.is_some(),
        None => false,
    };
    found.extend(macsys);
    if !answers && Path::new(MAC_APP).exists() {
        found.extend(lsof_api().await);
    }
    found
}

#[cfg(test)]
mod tests {
    use super::*;
    #[cfg(unix)]
    use crate::tailscale::android_peers;
    #[cfg(unix)]
    use crate::testing::TempDir;
    use crate::testing::answer_http;

    const STATUS: &str = r#"{"BackendState":"Running","Peer":{"a":{"HostName":"pixel","DNSName":"pixel.tail1234.ts.net.","OS":"android","Online":true,"TailscaleIPs":["100.101.2.3"]}}}"#;

    #[cfg(unix)]
    #[test]
    fn the_standalone_mac_apps_port_and_token() {
        let dir = TempDir::new();
        assert_eq!(macsys_endpoint(dir.path()), None);
        let link = dir.path().join("ipnport");
        fs::write(dir.path().join("sameuserproof-49152"), "a1b2c3d4e5\n").unwrap();
        fs::write(dir.path().join("sameuserproof-49153"), "has spaces in it").unwrap();
        for (target, token) in [("49152", Some("a1b2c3d4e5")), ("49153", None), ("not-a-port", None), ("70000", None)] {
            let _ = fs::remove_file(&link);
            std::os::unix::fs::symlink(target, &link).unwrap();
            assert_eq!(macsys_endpoint(dir.path()), token.map(|token| LocalApi::Port { port: 49152, token: token.into() }), "{target}");
        }
    }

    #[test]
    fn the_app_store_apps_proof_file_as_lsof_lists_it() {
        let output = "p812\ncIPNExtension\nf12\nn/Users/me/Library/Group Containers/W5364U7YZB.io.tailscale.ipn.macos/sameuserproof-61577-2ae2ec9e0aa2005784f1\n";
        assert_eq!(lsof_endpoint(output), Some(LocalApi::Port { port: 61577, token: "2ae2ec9e0aa2005784f1".into() }));
        assert_eq!(lsof_endpoint("p812\nn/dev/null\n"), None);
        assert_eq!(lsof_endpoint("n/x.io.tailscale.ipn.macos/sameuserproof-99999999-abc"), None);
    }

    #[cfg(unix)]
    #[tokio::test]
    async fn status_over_a_unix_socket_reads_as_the_cli_output_does() {
        let dir = TempDir::new();
        let path = dir.path().join("tailscaled.sock");
        let listener = tokio::net::UnixListener::bind(&path).unwrap();
        let served = tokio::spawn(async move { answer_http(listener.accept().await.unwrap().0, 200, STATUS).await });
        let status = ask_status(&LocalApi::Socket(path.to_str().unwrap().into())).await.unwrap();
        assert_eq!(android_peers(&status)[0].ip, "100.101.2.3");
        let asked = served.await.unwrap().to_lowercase();
        for line in ["get /localapi/v0/status http/1.1\r\n", "host: local-tailscaled.sock\r\n", "sec-tailscale: localapi\r\n"] {
            assert!(asked.contains(line), "{asked}");
        }
        assert!(!asked.contains("authorization"));
        assert_eq!(ask_status(&LocalApi::Socket(dir.path().join("none.sock").to_str().unwrap().into())).await, None);
    }

    #[tokio::test]
    async fn status_over_a_port_carries_the_token_and_a_refusal_is_no_answer() {
        for (status, body) in [(200, Some(STATUS)), (403, None)] {
            let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
            let port = listener.local_addr().unwrap().port();
            let served = tokio::spawn(async move { answer_http(listener.accept().await.unwrap().0, status, STATUS).await });
            let api = LocalApi::Port { port, token: "tok".into() };
            assert_eq!(ask_status(&api).await.as_deref(), body);
            assert!(served.await.unwrap().contains("Authorization: Basic OnRvaw==\r\n"));
        }
    }
}
