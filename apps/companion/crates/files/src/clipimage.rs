//! A copied picture on its way to phones, and one a phone copied on its way here. What is sent and
//! when the clipboard is looked at are [`calm_logic_host::clipimage`]'s; the clipboard is the shell's.

use std::io::Cursor;
use std::sync::{Arc, Mutex};

use bytes::Bytes;
use calm_core::{AcceptOptions, Peer, sink};
use calm_logic_host::clipimage::{MAX_BYTES, MAX_EDGE, fit_within, is_png};
use calm_types::protocol::FileOffer;
use futures_util::future::join_all;
use image::imageops::FilterType;
use image::{DynamicImage, ImageFormat, ImageReader};
use serde_json::json;
use tokio::sync::oneshot;
use tokio::task::spawn_blocking;

use crate::lock;

/// A copied PNG as phones take it: scaled down when it is bigger than they show. `None` when it is no
/// picture, or too big to send.
pub async fn png_to_send(png: Vec<u8>) -> Option<Vec<u8>> {
    let fit = move || {
        let (width, height) = reader(&png)?.into_dimensions().ok()?;
        match fit_within(width, height, MAX_EDGE) {
            Some((width, height)) => encode(&reader(&png)?.decode().ok()?.resize_exact(width, height, FilterType::Triangle)),
            None => Some(png),
        }
    };
    spawn_blocking(fit).await.ok()?.filter(|png| png.len() <= MAX_BYTES)
}

/// Sends a picture from [`png_to_send`] to each phone, and waits until all have it or are gone.
pub async fn send_clip_image(peers: &[Peer], png: Vec<u8>) {
    let png = Bytes::from(png);
    let sends = peers.iter().map(|peer| {
        let stream = peer.alloc_stream();
        let sending = peer.send_stream(stream, Cursor::new(png.clone()), |_| {});
        let offer = json!({ "stream": stream, "name": "Clipboard.png", "size": png.len(), "mime": "image/png", "clip": true });
        peer.send("file.offer", offer);
        sending
    });
    join_all(sends).await;
}

/// A picture the phone copied, as a PNG for the clipboard: a photo may come as the JPEG it is. `None`
/// when it is too big, did not all come, or is no picture. Its bytes are taken from the call on.
pub fn receive_clip_image(peer: &Peer, offer: &FileOffer) -> impl Future<Output = Option<Vec<u8>>> + Send + use<> {
    let stream = offer.stream;
    let (done, ended) = oneshot::channel();
    let picture = Arc::new(Mutex::new(Vec::new()));
    if offer.size > MAX_BYTES as u64 {
        peer.send("stream.cancel", json!({ "stream": stream }));
        drop(done);
    } else {
        let (coming, canceller) = (picture.clone(), peer.clone());
        let data = move |chunk: Bytes| {
            let mut picture = lock(&coming);
            if picture.len() + chunk.len() <= MAX_BYTES {
                picture.extend_from_slice(&chunk);
                return;
            }
            drop(picture);
            canceller.cancel_incoming(stream);
        };
        let end = move |ok| {
            let _ = done.send(ok);
        };
        peer.accept_stream(stream, sink(data, end), AcceptOptions::default());
    }
    async move {
        if ended.await != Ok(true) {
            return None;
        }
        let bytes = std::mem::take(&mut *lock(&picture));
        let as_png = move || {
            let read = reader(&bytes)?;
            if is_png(&bytes) { read.into_dimensions().is_ok().then_some(bytes) } else { encode(&read.decode().ok()?) }
        };
        spawn_blocking(as_png).await.ok()?
    }
}

fn reader(bytes: &[u8]) -> Option<ImageReader<Cursor<&[u8]>>> {
    ImageReader::new(Cursor::new(bytes)).with_guessed_format().ok()
}

fn encode(image: &DynamicImage) -> Option<Vec<u8>> {
    let mut png = Cursor::new(Vec::new());
    image.write_to(&mut png, ImageFormat::Png).ok()?;
    Some(png.into_inner())
}

#[cfg(test)]
mod tests {
    use calm_core::Wire;
    use calm_core::testing::pair;

    use super::*;

    fn picture(width: u32, height: u32, format: ImageFormat) -> Vec<u8> {
        let mut bytes = Cursor::new(Vec::new());
        DynamicImage::new_rgb8(width, height).write_to(&mut bytes, format).unwrap();
        bytes.into_inner()
    }

    fn size(bytes: &[u8]) -> (u32, u32) {
        reader(bytes).unwrap().into_dimensions().unwrap()
    }

    #[tokio::test]
    async fn a_big_picture_is_scaled_and_a_small_one_goes_as_it_is() {
        let small = picture(40, 20, ImageFormat::Png);
        assert_eq!(png_to_send(small.clone()).await, Some(small));
        assert_eq!(size(&png_to_send(picture(8192, 16, ImageFormat::Png)).await.unwrap()), (4096, 8));
        assert_eq!(png_to_send(b"no picture".to_vec()).await, None);
    }

    #[tokio::test]
    async fn a_copied_picture_goes_out_and_a_jpeg_comes_in_as_png() {
        let ((peer, _events), (phone, mut news)) = pair().await;
        let png = picture(4, 4, ImageFormat::Png);
        let sending = tokio::spawn({
            let (peer, png) = (peer.clone(), png.clone());
            async move { send_clip_image(&[peer], png).await }
        });
        let offer: Wire = loop {
            if let calm_core::PeerEvent::Message(message) = news.recv().await.unwrap() {
                break message;
            }
        };
        assert_eq!((offer.t.as_str(), offer.bool("clip"), offer.str("name")), ("file.offer", Some(true), Some("Clipboard.png")));
        let got = calm_core::testing::collect(&phone, offer.stream().unwrap(), AcceptOptions::default()).await;
        assert_eq!(got, Some(png));
        sending.await.unwrap();

        for (bytes, want) in [(picture(6, 3, ImageFormat::Jpeg), Some((6, 3))), (b"junk".to_vec(), None)] {
            let stream = phone.alloc_stream();
            let offer = FileOffer { stream, name: "x".into(), size: bytes.len() as u64, mime: String::new(), clip: Some(true) };
            let coming = receive_clip_image(&peer, &offer);
            let sent = phone.send_stream(stream, Cursor::new(bytes), |_| {});
            let (came, _) = tokio::join!(coming, sent);
            assert_eq!(came.as_deref().map(size), want);
            assert!(came.is_none_or(|png| is_png(&png)));
        }
    }
}
