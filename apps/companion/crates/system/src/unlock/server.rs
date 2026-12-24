//! The Unix socket pam_calmos and the CalmOSAuth plugin dial. sudo: the request goes to the phone as it is, and its
//! signature goes back to the module, which checks it against its own pinned key. Admin prompts: the phone also hands
//! back the key to the saved login password, which goes to the plugin sealed to its own key. Anything wrong answers NO
//! at once, so the usual password prompt shows.

use std::fs;
use std::io;
use std::os::unix::fs::{DirBuilderExt, PermissionsExt};
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::Duration;

use calm_types::protocol::Feature;
use serde_json::json;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{UnixListener, UnixStream};
use tokio::time::{sleep, timeout};
use zeroize::Zeroizing;

use super::signed::{Ask, What, reply_line, signature_in};
use super::{PhoneUnlock, password, rules};
use crate::{Task, from_b64, lock};

/// pam_calmos waits 20 s by default; the relay gives up a little before.
const RELAY: Duration = Duration::from_secs(19);
const MAX_LINE: usize = 8192;

/// Listens until dropped, then takes the socket away. Requests already in go on to their end.
pub(super) struct Server {
    _task: Task,
    /// Removed by the drop itself, not when the task gets to end: a new socket may be there by then.
    _socket: Socket,
}

pub(super) fn open(unlock: &Arc<PhoneUnlock>, path: &Path) -> io::Result<Server> {
    if let Some(dir) = path.parent() {
        fs::DirBuilder::new().recursive(true).mode(0o700).create(dir)?;
    }
    // One left from before.
    let _ = fs::remove_file(path);
    let listener = UnixListener::bind(path)?;
    let socket = Socket(path.into());
    fs::set_permissions(path, fs::Permissions::from_mode(0o600))?;
    let unlock = Arc::downgrade(unlock);
    let task = Task::spawn(async move {
        loop {
            match listener.accept().await {
                Ok((stream, _)) => {
                    let Some(unlock) = unlock.upgrade() else { return };
                    tokio::spawn(async move { unlock.serve(stream).await });
                }
                Err(_) => sleep(Duration::from_secs(1)).await,
            }
        }
    });
    Ok(Server { _task: task, _socket: socket })
}

struct Socket(PathBuf);

impl Drop for Socket {
    fn drop(&mut self) {
        let _ = fs::remove_file(&self.0);
    }
}

/// The first line; `None` when it left without one.
async fn read_line(stream: &mut UnixStream) -> Option<Result<String, &'static str>> {
    let mut line = Vec::new();
    let mut chunk = [0; 1024];
    loop {
        let n = stream.read(&mut chunk).await.ok().filter(|n| *n > 0)?;
        line.extend_from_slice(&chunk[..n]);
        if line.len() > MAX_LINE {
            return Some(Err("too long"));
        }
        if let Some(end) = line.iter().position(|b| *b == b'\n') {
            line.truncate(end + 1);
            return Some(Ok(String::from_utf8_lossy(&line).into_owned()));
        }
    }
}

impl PhoneUnlock {
    async fn serve(self: Arc<Self>, mut stream: UnixStream) {
        let Ok(Some(line)) = timeout(RELAY + Duration::from_secs(2), read_line(&mut stream)).await else { return };
        let answer = match line.map(|line| Ask::parse(&line)) {
            Err(why) => Err(why),
            Ok(None) => Err("bad request"),
            Ok(Some(ask)) => match &ask.what {
                What::Sudo { command } => self.sudo(&ask, command).await,
                What::Auth { right, client } => self.admin_prompt(&ask, right, client).await,
            },
        };
        let answer = Zeroizing::new(reply_line(answer));
        let _ = stream.write_all(answer.as_bytes()).await;
        let _ = stream.shutdown().await;
    }

    async fn sudo(&self, ask: &Ask, command: &str) -> Result<String, &'static str> {
        let settings = self.app.settings();
        let (on, phone, key) = {
            let state = lock(&self.state);
            (state.sudo_on(self.place.os, &settings), state.file.sudo_phone_id.clone(), state.file.sudo_key.clone())
        };
        if !on {
            return Err("sudo with phone is off");
        }
        let phone = self.phone(phone.as_deref()).filter(|phone| phone.offers(Feature::Sudo));
        let (Some(key), Some(peer)) = (key, phone.as_ref().and_then(|phone| phone.peer())) else { return Err("phone not connected") };
        let params = json!({ "nonce": ask.nonce, "user": ask.user, "host": ask.host, "command": command });
        let reply = peer.request("sudo.ask", params, RELAY).await.map_err(|_| "not approved")?;
        // pam_calmos checks it again against its own pinned key; this only keeps a bad answer from going there.
        signature_in(&reply["sig"], &key, &ask.payload()).map(str::to_owned).ok_or("bad signature")
    }

    async fn admin_prompt(self: &Arc<Self>, ask: &Ask, right: &str, client: &str) -> Result<String, &'static str> {
        let settings = self.app.settings();
        let (on, file) = {
            let state = lock(&self.state);
            (state.auth_on(self.place.os, &settings), state.file.clone())
        };
        let (true, Some(key), Some(sealed)) = (on, file.auth_key, file.sealed) else { return Err("admin prompts with phone are off") };
        if ask.user != self.place.user {
            return Err("another user");
        }
        let asker = rules::asker(client);
        // Anyone running as this person can ask over the socket, so the password only ever leaves sealed to the
        // plugin's root-only key.
        let Some(plugin_key) = self.place.auth.plugin_key() else {
            self.tell_password(asker, None);
            return Err("turn admin prompts with phone off and on again");
        };
        let phone = self.phone(file.auth_phone_id.as_deref()).filter(|phone| phone.offers(Feature::Unlock));
        let Some((phone, peer)) = phone.as_ref().and_then(|phone| Some((phone, phone.peer()?))) else {
            self.tell_password(asker, None);
            return Err("phone not connected");
        };
        self.app.notify(&format!("Approve on {}", phone.name), &format!("{asker} wants to change system settings"));

        let params = json!({ "nonce": ask.nonce, "user": ask.user, "host": ask.host, "right": right, "client": client });
        let reply = match peer.request("unlock.auth", params, RELAY).await {
            Ok(reply) => reply,
            Err(refused) => {
                // The phone lost its key for this Mac, or has no fingerprint: the person can fix those, so say so.
                let words = refused.msg.to_lowercase();
                let why = if words.contains("fingerprint") {
                    format!("Set up a fingerprint on {} first", phone.name)
                } else if words.contains("set up unlock") {
                    "Set up Unlock this Mac with my phone again".into()
                } else {
                    return Err("not approved");
                };
                self.tell_password(asker, Some(why));
                return Err("set up unlock again");
            }
        };
        // The plugin checks the signature again against its own pinned key; this only keeps a bad answer from going
        // there.
        let sig = signature_in(&reply["sig"], &key, &ask.payload()).ok_or("bad signature")?;
        let password = reply["k"].as_str().and_then(from_b64).and_then(|k| password::open(&k, &self.unwrap(&sealed)?));
        let for_plugin = password.and_then(|password| password::seal_for_plugin(&plugin_key, &ask.nonce, &password));
        for_plugin.map(|sealed| format!("{sig} {sealed}")).ok_or("set up unlock again")
    }
}
