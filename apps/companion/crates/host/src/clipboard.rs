//! Share clipboard: what is copied here goes to the phones, and what a phone copies lands here.

use std::sync::Arc;
use std::time::Duration;

use calm_core::peer::Peer;
use calm_files::clipimage;
use calm_logic_host::clipimage::{ImageLook, clip_look_due, image_read_due, raw_image_type, sampled_hash};
use calm_logic_host::usage::UsageSource;
use calm_types::Millis;
use calm_types::bridge::UsageFeature;
use calm_types::protocol::{Feature, FileOffer};
use serde_json::json;

use crate::engine::{Engine, Here, lock, now};
use crate::shell::Clip;

const LOOK_EVERY: Duration = Duration::from_secs(1);
/// The longest text sent by itself.
const MAX_TEXT: usize = 1_000_000;
const PNG: &str = "image/png";

#[derive(Default)]
pub(crate) struct ClipState {
    /// The text last seen on, or written to, the clipboard.
    text: String,
    /// Fingerprint of the image last seen on, or written to, it; `None` when it holds none.
    image: Option<u64>,
    /// Counts the codes shown in the menu bar, so an old wait does not take a newer one away.
    pub codes_shown: u64,
}

/// What the watch remembers between two looks.
struct Watch {
    was_on: bool,
    /// The formats on the clipboard at the last image read, and when that was.
    types: Option<Vec<String>>,
    image_at: Millis,
    look_at: Millis,
}

impl Engine {
    pub fn write_clipboard(self: &Here, text: &str) {
        text.clone_into(&mut lock(&self.clip).text);
        let write = self.shell.set_clip(Clip::Text(text.into()));
        self.spawn(async move {
            write.await;
        });
    }

    /// Looks at the clipboard every second while someone is at the keys, and now and then otherwise. Text and the
    /// list of formats are cheap and compared first; image bytes are read only when those changed, or when an image
    /// with the same formats has sat there a while with input since.
    pub async fn watch_clipboard(self: Here) {
        let text = self.shell.clip_text().await;
        lock(&self.clip).text = text;
        let mut watch = Watch { was_on: self.settings().clipboard_sync, types: None, image_at: 0, look_at: 0 };
        loop {
            tokio::time::sleep(LOOK_EVERY).await;
            // An image from the phone is being written: the look waits for the next turn.
            if let Ok(_turn) = self.clip_turn.try_lock() {
                self.look_at_clipboard(&mut watch).await;
            } else {
                watch.was_on &= self.clip_shared();
            }
        }
    }

    /// With sync off, or no phone connected to send to, there is nothing to watch.
    fn clip_shared(&self) -> bool {
        self.settings().clipboard_sync && self.paired().iter().any(|phone| phone.peer().is_some())
    }

    async fn look_at_clipboard(self: &Here, watch: &mut Watch) {
        if !self.clip_shared() {
            // Starting again takes what is on the clipboard then as the starting point, not as a new copy.
            (watch.was_on, watch.types) = (false, None);
            return;
        }
        let at = now();
        let idle_s = self.shell.idle_seconds();
        // Nobody has touched the keys since the last look: a copy is unlikely, so look only now and then.
        if watch.was_on && !clip_look_due(at, idle_s, watch.look_at) {
            return;
        }
        watch.look_at = at;
        let fresh = std::mem::replace(&mut watch.was_on, true);
        let text = self.shell.clip_text().await;
        let new = {
            let mut clip = lock(&self.clip);
            let new = clip.text != text;
            clip.text.clone_from(&text);
            new
        };
        if new && fresh && !text.is_empty() && text.encode_utf16().count() <= MAX_TEXT {
            for phone in self.paired() {
                if let Some(peer) = phone.peer().filter(|_| phone.has(Feature::Clipboard)) {
                    peer.send("clip.set", json!({ "text": text }));
                }
            }
            self.used(UsageFeature::ClipboardSync, UsageSource::Computer);
        }
        // Text first: an image only when there is no text.
        let types = if text.is_empty() { self.shell.clip_types().await } else { Vec::new() };
        let has_image = types.iter().any(|kind| kind == PNG);
        let look = ImageLook { signals_changed: watch.types.as_ref() != Some(&types), has_image, idle_s, last_read: watch.image_at };
        if !image_read_due(look, at) {
            return;
        }
        let image = self.image_mark(&types).await;
        (watch.types, watch.image_at) = (Some(types), at);
        let new = std::mem::replace(&mut lock(&self.clip).image, image) != image;
        if new && fresh && image.is_some() {
            self.send_clip_image().await;
        }
    }

    /// A cheap fingerprint of the picture there, from its raw form where the system keeps one: reading PNG makes it again.
    async fn image_mark(&self, types: &[String]) -> Option<u64> {
        if !types.iter().any(|kind| kind == PNG) {
            return None;
        }
        let names: Vec<&str> = types.iter().map(String::as_str).collect();
        let bytes = self.shell.clip_bytes(raw_image_type(&names).unwrap_or(PNG)).await?;
        Some(sampled_hash(&bytes))
    }

    async fn send_clip_image(self: &Here) {
        let takes = |phone: &Arc<crate::phones::Paired>| phone.has(Feature::Clipboard) && phone.has(Feature::Clipimage);
        let targets: Vec<Peer> = self.paired().iter().filter(|phone| takes(phone)).filter_map(|phone| phone.peer()).collect();
        if targets.is_empty() {
            return;
        }
        let Some(original) = self.shell.clip_bytes(PNG).await else { return };
        let Some(png) = clipimage::png_to_send(original).await else { return };
        self.spawn(async move { clipimage::send_clip_image(&targets, png).await });
        self.used(UsageFeature::ClipboardSync, UsageSource::Computer);
    }

    /// An image the phone copied, put on the clipboard so Cmd/Ctrl+V pastes it.
    pub fn clip_image_came(self: &Here, peer: &Peer, offer: &FileOffer) {
        let coming = clipimage::receive_clip_image(peer, offer);
        let engine = self.clone();
        self.spawn(async move {
            let Some(png) = coming.await else { return };
            let _turn = engine.clip_turn.lock().await;
            engine.shell.set_clip(Clip::Image(png)).await;
            // Seen already, so the watch does not send it straight back.
            let types = engine.shell.clip_types().await;
            let image = engine.image_mark(&types).await;
            let mut clip = lock(&engine.clip);
            clip.text.clear();
            clip.image = image;
        });
    }
}
