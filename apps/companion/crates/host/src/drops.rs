//! Files sent to the phone: from Home, dropped on its screen, and with a chat message or a text.

use std::path::PathBuf;
use std::sync::Arc;

use calm_files::dropsend::DropSending;
use calm_files::names::mime_of;
use calm_files::work::Ended;
use calm_logic_host::notices::Notice;
use calm_logic_host::usage::UsageSource;
use calm_logic_mirror::drop::done_notice;
use calm_mcp_dev::port::ThisComputer;
use calm_types::WindowKind;
use calm_types::action::Answer;
use calm_types::bridge::{DropResult, Refused, UsageFeature, WorkKind};
use calm_types::protocol::Upload;
use serde_json::{Value, json};

use crate::engine::{Engine, Here, lock};
use crate::items::base_name;

/// Files dropped on the phone screen that went nowhere, and why.
pub(crate) fn not_dropped(why: &str) -> DropResult {
    DropResult { sent: 0, failed: 0, skipped: 0, reason: Some(why.into()), cancelled: None, lost: None, apps: None, hint: None }
}

impl Engine {
    pub async fn send_files(&self, paths: Vec<PathBuf>, source: UsageSource) {
        let Some((phone, peer)) = self.focused_peer().filter(|_| !paths.is_empty()) else { return };
        self.used(UsageFeature::SendFiles, source);
        let parts = self.parts();
        let names: Vec<_> = paths.iter().map(|path| base_name(path)).collect();
        let run = parts.work.start(WorkKind::Send, &names, Some(phone.name()));
        for (i, path) in paths.iter().enumerate() {
            run.part(i, 0, std::fs::metadata(path).map_or(0, |at| at.len()));
        }
        let mut sent = 0;
        for (i, path) in paths.iter().enumerate() {
            if run.stop().is_stopped() {
                break;
            }
            let progress = |done, size| run.part(i, done, size);
            if parts.transfers.send(&peer, path, Some(run.stop()), progress).await.unwrap_or(false) {
                sent += 1;
            }
        }
        let failed = paths.len() - sent;
        run.end(Ended { ok: failed == 0, failed: Some(failed), reason: Some("Try again from Home".into()), ..Ended::default() });
    }

    /// Files dropped on the phone screen: an APK goes in as a test app when the phone has Dev Mode for this
    /// computer, anything else lands in its files.
    pub async fn send_dropped(self: &Here, paths: Vec<PathBuf>) -> DropResult {
        // The phone whose screen shows; before or after a share, the one the window names.
        let Some(peer) = self.mirror_peer().or_else(|| Some(self.focused_peer()?.1)) else {
            return not_dropped("The phone is not connected.");
        };
        let Some(phone) = self.paired().into_iter().find(|phone| phone.is_on(&peer)) else {
            return not_dropped("The phone is not connected.");
        };
        self.used(UsageFeature::SendFiles, UsageSource::Mirror);
        let engine = self.clone();
        let sending = Arc::new(DropSending::new(peer, self.parts().transfers.clone(), Arc::new(move || engine.changed())));
        lock(&self.items.drops).push(sending.clone());
        let result = sending.send(paths, &ThisComputer, &self.agent_phone(&phone)).await;
        lock(&self.items.drops).retain(|drop| !Arc::ptr_eq(drop, &sending));
        self.changed();
        if let Some(done) = done_notice(&result, &phone.name()) {
            self.notice(Notice::new(done.title, done.body));
        }
        result
    }

    pub fn cancel_drops(&self) {
        let drops = lock(&self.items.drops).clone();
        for drop in drops {
            drop.cancel();
        }
    }

    // ---- with a message

    pub async fn send_chat(
        self: &Here,
        from: WindowKind,
        chat_id: Option<String>,
        text: String,
        paths: Vec<PathBuf>,
        tag: Option<String>,
    ) -> Answer<Value> {
        let mut params = json!({ "text": text });
        if let Some(id) = chat_id {
            params["chatId"] = id.into();
        }
        self.send_with(from, "chats.send", params, paths, true, tag).await
    }

    pub async fn send_mms(
        self: &Here,
        from: WindowKind,
        addresses: Vec<String>,
        body: Option<String>,
        paths: Vec<PathBuf>,
    ) -> Answer<Value> {
        let mut params = json!({ "addresses": addresses });
        if let Some(body) = body.filter(|body| !body.is_empty()) {
            params["body"] = body.into();
        }
        let some = !paths.is_empty();
        self.send_with(from, "mms.send", params, paths, some, None).await
    }

    /// The request goes out first; the phone takes the streams it names.
    async fn send_with(
        self: &Here,
        from: WindowKind,
        t: &'static str,
        mut params: Value,
        paths: Vec<PathBuf>,
        list: bool,
        tag: Option<String>,
    ) -> Answer<Value> {
        let refused = |msg: &str| Refused { code: "failed".into(), msg: msg.into() };
        let (_, peer) = self.focused_peer().ok_or_else(|| refused("Phone is not connected"))?;
        let mut files = Vec::new();
        for path in paths {
            let opened = tokio::fs::File::open(&path).await;
            let size = match &opened {
                Ok(file) => file.metadata().await.map(|at| at.len()),
                Err(_) => Ok(0),
            };
            let (Ok(file), Ok(size)) = (opened, size) else { return Err(refused("Couldn't open one of the files")) };
            let name = base_name(&path);
            files.push((Upload { stream: peer.alloc_stream(), size, mime: mime_of(&name).into(), name }, file));
        }
        if list {
            params["attachments"] = files.iter().map(|(upload, _)| json!(upload)).collect();
        }
        let request = self.request_for(from, t, params, tag);
        let streams = async {
            // One turn, so the request is on its way before the first chunk.
            tokio::task::yield_now().await;
            for (upload, file) in files {
                let sending = peer.send_stream(upload.stream, file, |_| {});
                self.spawn(async move {
                    let _ = sending.await;
                });
            }
        };
        tokio::join!(biased; request, streams).0
    }
}
