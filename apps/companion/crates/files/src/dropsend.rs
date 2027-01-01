//! Files dropped on the phone screen window, sent to the phone one after another with the same
//! `file.offer` as Send files, so they show in the transfers list too. An APK goes to a phone with
//! Dev Mode as an app to install, as `dev_install` does it, and becomes a test app there. The rules
//! are [`calm_logic_mirror::drop_send`]'s.

use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_core::{Peer, RequestOptions};
use calm_logic_mirror::drop_send::{
    ApkMode, DROP_AGENT, DropRun, InstallEnd, MAX_APK, apk_mode, drop_paths, finish, installed_app, is_apk, refusal,
};
use calm_mcp_dev::apk::{Apk, InstallOutcome, InstallSteps, RESULT_WAIT, install_on};
use calm_mcp_dev::port::{Boxed, DevHost, DevPhone, Fields, SendWatch, ToolFail};
use calm_types::Millis;
use calm_types::bridge::{DropApp, DropProgress, DropResult};
use calm_types::protocol::Feature;
use serde_json::{Value, json};
use tokio::io::AsyncReadExt;

use crate::names::name_of;
use crate::stop::Stop;
use crate::transfers::Transfers;
use crate::{Changed, lock, now_ms};

/// How long the phone may take past the wait it was asked for.
const RESULT_LATE: Duration = Duration::from_secs(10);
const ADOPT_WAIT: Duration = Duration::from_secs(20);
/// Stands in for `dev.adopt`'s answer when the phone refused it: adb already put the app in, so it is
/// installed, only not as a test app.
const ADOPT_FAILED: &str = "adoptFailed";

/// One drop on its way. A clone is the same drop.
#[derive(Clone)]
pub struct DropSending(Arc<Inner>);

struct Inner {
    peer: Peer,
    transfers: Transfers,
    run: Mutex<DropRun>,
    stop: Stop,
    changed: Changed,
}

struct Dropped {
    path: PathBuf,
    size: u64,
    apk: bool,
}

impl DropSending {
    /// `changed` runs when [`DropSending::progress`] says something new; bytes that moved are told as `transfers` does.
    pub fn new(peer: Peer, transfers: Transfers, changed: Changed) -> Self {
        Self(Arc::new(Inner { peer, transfers, run: Mutex::new(DropRun::new(&[])), stop: Stop::new(), changed }))
    }

    /// Where the drop is, `None` before the first file.
    pub fn progress(&self) -> Option<DropProgress> {
        let run = lock(&self.0.run).clone();
        let row = run.row().and_then(|id| self.0.transfers.list().into_iter().find(|row| row.id == id));
        run.progress(row.map(|row| row.done.min(row.size)))
    }

    /// The person pressed Stop: the file going now ends on the wire, so the phone deletes its half
    /// file, and no more goes.
    pub fn cancel(&self) {
        let stream = {
            let mut run = lock(&self.0.run);
            if run.stopped() {
                return;
            }
            let copying = run.row().is_some();
            // `stop` ends a copy by itself.
            run.stop().filter(|_| !copying)
        };
        self.0.stop.stop();
        if let Some(stream) = stream {
            self.0.peer.cancel_outgoing(stream);
        }
    }

    /// Sends the drop. Only plain files go; folders are counted as skipped. APKs, when the phone has Dev
    /// Mode for this computer, are installed instead, one at a time with the rest; otherwise they are
    /// copied, and the result's hint says how to have them installed. With no phone connected, the
    /// result is [`refusal`]`(None)`.
    pub async fn send(&self, paths: impl IntoIterator<Item = PathBuf>, host: &dyn DevHost, phone: &dyn DevPhone) -> DropResult {
        let Inner { peer, transfers, stop, changed, .. } = &*self.0;
        // Dev Mode may go off since the drop started: each APK looks at them again.
        let features = || -> Vec<Feature> {
            [Feature::Files, Feature::Agent, Feature::Dev, Feature::DevDrop].into_iter().filter(|feature| phone.has(*feature)).collect()
        };
        if let Some(refused) = refusal(Some(&features())) {
            return refused;
        }
        let mut result = DropResult { sent: 0, failed: 0, skipped: 0, reason: None, cancelled: None, lost: None, apps: None, hint: None };
        let mut files = Vec::new();
        for path in drop_paths(paths) {
            match tokio::fs::metadata(&path).await {
                Ok(file) if file.is_file() => {
                    let apk = looks_like_apk(&path).await;
                    files.push(Dropped { path, size: file.len(), apk });
                }
                _ => result.skipped += 1,
            }
        }
        let sizes: Vec<_> = files.iter().map(|file| file.size).collect();
        {
            let mut run = lock(&self.0.run);
            let stopped = run.stopped();
            *run = DropRun::new(&sizes);
            if stopped {
                run.stop();
            }
        }
        let mut apps = Vec::new();
        for Dropped { path, size, apk } in &files {
            if stop.is_stopped() || peer.is_closed() {
                result.failed += 1;
                continue;
            }
            let name = name_of(path);
            let mode = apk.then(|| apk_mode(&features()));
            if mode == Some(ApkMode::Install) {
                lock(&self.0.run).next_app(&name, *size);
                changed();
                match self.install(path, &name, *size, host, phone).await {
                    Some(app) => apps.push(app),
                    None => result.failed += 1,
                }
                lock(&self.0.run).over(*size);
                continue;
            }
            lock(&self.0.run).next_file(&name);
            changed();
            let started = |stream, row: &str| lock(&self.0.run).streaming(stream, Some(row.to_owned()));
            let sent = transfers.send_with(peer, path, Some(stop), started, |_, _| {}).await.unwrap_or(false);
            lock(&self.0.run).over(*size);
            if sent {
                result.sent += 1;
            } else {
                result.failed += 1;
            }
            if let (true, Some(ApkMode::Copy { hint })) = (sent, mode) {
                result.hint = Some(hint.into());
            }
        }
        result.apps = (!apps.is_empty()).then_some(apps);
        finish(result, stop.is_stopped(), peer.is_closed())
    }

    /// One dropped APK onto the phone: over the cable, else the phone's own install, marked as the
    /// person's. `None` when it never got to the phone because of Stop or the phone going away.
    async fn install(&self, path: &Path, name: &str, size: u64, host: &dyn DevHost, phone: &dyn DevPhone) -> Option<DropApp> {
        let ended = |end: InstallEnd<'_>| installed_app(name, end, self.0.stop.is_stopped(), self.0.peer.is_closed());
        if size > MAX_APK {
            return ended(InstallEnd::TooBig);
        }
        let steps = Steps { sending: self, stream: Mutex::default() };
        let apk = Apk { path, size, agent: DROP_AGENT, grant: false, person: true };
        let outcome = install_on(host, phone, apk, &steps).await;
        if let Some(stream) = *lock(&steps.stream) {
            lock(&self.0.run).ended(stream);
        }
        match outcome {
            Ok(InstallOutcome::Cable(answer)) if answer.contains_key(ADOPT_FAILED) => ended(InstallEnd::CableNotAdopted),
            Ok(InstallOutcome::Cable(answer)) => ended(InstallEnd::Cable(&Value::Object(answer))),
            Ok(InstallOutcome::CableFailed(printed)) => ended(InstallEnd::CableFailed(&printed)),
            Ok(InstallOutcome::Unsent) => ended(InstallEnd::Unsent),
            Ok(InstallOutcome::Phone(answer)) => ended(InstallEnd::Phone(&Value::Object(answer))),
            Ok(InstallOutcome::Timeout) => ended(InstallEnd::Timeout),
            Ok(InstallOutcome::Stopped) => ended(InstallEnd::Stopped),
            Err(broke) => ended(InstallEnd::Broke(&broke.message)),
        }
    }

    async fn ask(&self, t: &str, params: Value, wait: Duration) -> Result<Fields, ToolFail> {
        let answer = self.0.peer.request(t, params, RequestOptions::timeout(wait)).await;
        answer.map(|answer| answer.fields).map_err(|refused| ToolFail { message: refused.msg.clone(), failure: Some(refused) })
    }
}

/// What an install tells the drop it is part of.
struct Steps<'a> {
    sending: &'a DropSending,
    stream: Mutex<Option<u32>>,
}

impl SendWatch for Steps<'_> {
    fn stream(&self, stream: u32) {
        *lock(&self.stream) = Some(stream);
        lock(&self.sending.0.run).streaming(stream, None);
    }

    fn sent(&self, bytes: u64) {
        let tell = lock(&self.sending.0.run).sent(bytes, now_ms());
        if tell {
            self.sending.0.transfers.progressed();
        }
    }
}

impl InstallSteps for Steps<'_> {
    fn result<'a>(&'a self, token: &'a str) -> Boxed<'a, Result<Fields, ToolFail>> {
        let params = json!({ "token": token, "waitMs": RESULT_WAIT.as_millis() as u64 });
        Box::pin(self.sending.ask("dev.result", params, RESULT_WAIT + RESULT_LATE))
    }

    fn adopt(&self, since: Millis) -> Boxed<'_, Result<Fields, ToolFail>> {
        Box::pin(async move {
            let params = json!({ "since": since, "agent": DROP_AGENT, "person": true });
            let adopted = self.sending.ask("dev.adopt", params, ADOPT_WAIT).await;
            Ok(adopted.unwrap_or_else(|_| Fields::from_iter([(ADOPT_FAILED.to_owned(), json!(true))])))
        })
    }

    fn installing(&self) {
        {
            let mut run = lock(&self.sending.0.run);
            // All of it is there: from here on Stop only ends the wait, and the install is left alone.
            if let Some(stream) = *lock(&self.stream) {
                run.ended(stream);
            }
            run.installing();
        }
        (self.sending.0.changed)();
    }

    fn stopped(&self) -> bool {
        self.sending.0.stop.is_stopped()
    }
}

async fn looks_like_apk(path: &Path) -> bool {
    let head = async {
        let mut head = [0; 4];
        tokio::fs::File::open(path).await?.read_exact(&mut head).await?;
        std::io::Result::Ok(head)
    };
    // The name first: most files are not opened for this.
    calm_logic_mirror::drop::apk_name(&name_of(path)) && head.await.is_ok_and(|head| is_apk(&name_of(path), &head))
}

#[cfg(test)]
mod tests;
