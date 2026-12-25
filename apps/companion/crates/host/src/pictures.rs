//! Small pictures of the phone (thumbnails, app icons, notification images), and pictures for the clipboard.

use std::collections::VecDeque;
use std::io::Cursor;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::Duration;

use base64::Engine as _;
use base64::prelude::BASE64_STANDARD;
use calm_core::peer::{Peer, RequestOptions};
use calm_logic::richnotif::{IMAGE_TIMEOUT_MS, KEEP_IMAGES, image_bytes, may_ask_image};
use calm_types::bridge::ImageId;
use serde_json::{Value, json};

use crate::engine::{Engine, Here, lock};
use crate::shell::Clip;

pub(crate) fn to_base64(bytes: &[u8]) -> String {
    BASE64_STANDARD.encode(bytes)
}

/// The phone, the notification and the picture in it.
type NotifImageId = (String, String, String);

/// Pictures inside notifications, for this run only.
#[derive(Default)]
pub(crate) struct NotifImages(VecDeque<(NotifImageId, Arc<[u8]>)>);

impl NotifImages {
    fn get(&self, id: &NotifImageId) -> Option<Arc<[u8]>> {
        self.0.iter().find(|(kept, _)| kept == id).map(|(_, bytes)| bytes.clone())
    }

    fn keep(&mut self, id: NotifImageId, bytes: Arc<[u8]>) {
        self.0.push_back((id, bytes));
        while self.0.len() > KEEP_IMAGES {
            self.0.pop_front();
        }
    }
}

/// The request for a picture, with how long it may take; `None` for one that is not asked for by itself.
fn request_of(image: &ImageId) -> Option<(&'static str, Value, Duration)> {
    let slow = Duration::from_secs(20);
    Some(match image {
        ImageId::PhotoThumb(id) => ("photos.thumb", json!({ "photoId": id }), slow),
        ImageId::ChatThumb(id) => ("chats.thumb", json!({ "attachmentId": id }), slow),
        ImageId::FileThumb { path, .. } => ("files.thumb", json!({ "path": path }), slow),
        ImageId::AppIcon(pkg) => ("app.icon", json!({ "pkg": pkg }), Duration::from_secs(4)),
        ImageId::SmsThumb(id) => ("sms.thumb", json!({ "partId": id }), slow),
        ImageId::Notif { .. } | ImageId::Art(_) => return None,
    })
}

async fn fetch(peer: Option<Peer>, image: ImageId) -> Option<Vec<u8>> {
    let (t, params, timeout) = request_of(&image)?;
    let answer = peer?.request(t, params, RequestOptions::timeout(timeout)).await.ok()?;
    BASE64_STANDARD.decode(answer.str("data")?).ok()
}

impl Engine {
    /// From the disk or the phone. Asked twice at once, it is fetched once.
    pub async fn picture(&self, phone_id: &str, image: ImageId) -> Option<Arc<[u8]>> {
        match image {
            ImageId::Art(url) => lock(&self.parts().media_art).bytes(&url),
            ImageId::Notif { key, image } => self.notif_picture(phone_id, key, image).await,
            image => {
                let peer = self.phone(phone_id).and_then(|phone| phone.peer());
                let wanted = image.clone();
                self.parts().disk.image(phone_id, &image, move || fetch(peer, wanted)).await
            }
        }
    }

    async fn notif_picture(&self, phone_id: &str, key: String, image: String) -> Option<Arc<[u8]>> {
        if !self.settings().notif_pictures || !may_ask_image(&key, &image) {
            return None;
        }
        let id = (phone_id.to_owned(), key, image);
        if let Some(kept) = lock(&self.items.notif_images).get(&id) {
            return Some(kept);
        }
        let peer = self.phone(phone_id)?.peer()?;
        let params = json!({ "key": id.1, "imageId": id.2 });
        let options = RequestOptions::timeout(Duration::from_millis(IMAGE_TIMEOUT_MS as u64));
        let answer = peer.request("notif.image", params, options).await.ok()?;
        let bytes: Arc<[u8]> = image_bytes(answer.str("data")?)?.into();
        lock(&self.items.notif_images).keep(id, bytes.clone());
        Some(bytes)
    }

    pub fn forget_notif_images(&self, phone_id: &str) {
        lock(&self.items.notif_images).0.retain(|((phone, ..), _)| phone != phone_id);
    }

    /// A picture file on the clipboard. False for one this computer can't read.
    pub async fn copy_picture(self: &Here, file: PathBuf) -> bool {
        let png = tokio::task::spawn_blocking(move || png_of(&file)).await;
        match png.ok().flatten() {
            Some(png) => self.shell.set_clip(Clip::Image(png)).await,
            None => false,
        }
    }
}

/// A picture file as PNG, turned the way its EXIF says.
fn png_of(file: &Path) -> Option<Vec<u8>> {
    use image::ImageDecoder;
    let bytes = std::fs::read(file).ok()?;
    let mut decoder = image::ImageReader::new(Cursor::new(bytes)).with_guessed_format().ok()?.into_decoder().ok()?;
    let turn = decoder.orientation().ok()?;
    let mut picture = image::DynamicImage::from_decoder(decoder).ok()?;
    picture.apply_orientation(turn);
    encode(&picture)
}

fn encode(picture: &image::DynamicImage) -> Option<Vec<u8>> {
    let mut png = Cursor::new(Vec::new());
    picture.write_to(&mut png, image::ImageFormat::Png).ok()?;
    Some(png.into_inner())
}

/// A smaller copy of a PNG, `height` pixels high, to hold under the pointer.
pub(crate) fn small_png(png: &[u8], height: u32) -> Option<Vec<u8>> {
    let picture = image::load_from_memory_with_format(png, image::ImageFormat::Png).ok()?;
    encode(&picture.thumbnail(u32::MAX, height))
}
