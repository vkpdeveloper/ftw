//! Looking at the phone: `find`, `screenshot` and a photo.

use base64::Engine;
use base64::alphabet::STANDARD;
use base64::engine::{DecodePaddingMode, GeneralPurpose, GeneralPurposeConfig};
use calm_mcp_dev::tool::{Content, ToolOutput};
use serde_json::json;

use crate::screen::{find_nodes, node_line};
use crate::text::{Fields, Read, fields, number_text, quoted};
use crate::turn::{Done, Turn, fail};

const JPEG: &str = "image/jpeg";

/// A picture as the phone sends it, in base64.
fn picture(data: &Fields) -> Option<Vec<u8>> {
    const ANY: GeneralPurpose =
        GeneralPurpose::new(&STANDARD, GeneralPurposeConfig::new().with_decode_padding_mode(DecodePaddingMode::Indifferent));
    let mut text = data.said("data").into_bytes();
    text.retain(|byte| !byte.is_ascii_whitespace());
    ANY.decode(text).ok().filter(|bytes| !bytes.is_empty())
}

fn with_picture(bytes: Vec<u8>, mime: String, words: String) -> ToolOutput {
    ToolOutput { content: vec![Content::Image { bytes, mime }, Content::Text(words)], ..ToolOutput::default() }
}

impl Turn<'_> {
    pub async fn find(&self, query: &str) -> Done<String> {
        let screen = self.read_screen(false).await?;
        let found = find_nodes(&screen.nodes, query);
        let query = quoted(query);
        let place = if screen.name().is_empty() { String::new() } else { format!(" in {}", screen.name()) };
        let head = match found.len() {
            0 => {
                return Ok(format!(
                    "Nothing on screen{place} matches {query}. It may be further down (scroll), behind a menu, or drawn as a picture (screenshot)."
                ));
            }
            1 => format!("1 element matches {query}{place}:"),
            count => format!("{count} elements match {query}{place}:"),
        };
        Ok(std::iter::once(head).chain(found.into_iter().map(|node| node_line(node, false, &[]))).collect::<Vec<_>>().join("\n"))
    }

    pub async fn screenshot(&self, args: &Fields) -> Done<ToolOutput> {
        let info = self.start().await?;
        if !info.screenshot {
            return fail("Screenshots need Android 11 or newer on the phone. Use read_screen instead.");
        }
        let max_size = args.get("max_size").cloned().unwrap_or_else(|| 1024.into());
        let data = self.agent("agent.screenshot", fields(json!({"maxSize": max_size, "quality": 70}))).await?;
        let Some(image) = picture(&data) else { return fail("The phone sent no picture. Try again, or use read_screen.") };
        let (w, h) = (data.count("w"), data.count("h"));
        let size = |w: f64, h: f64| format!("{}×{}", number_text(w), number_text(h));
        let mut words = format!("Screenshot, {} pixels.", size(w, h));
        {
            let mut state = self.state();
            state.shot = None;
            if let Some((a, b)) = state.size.or_else(|| info.size()).filter(|_| w > 0.0 && h > 0.0) {
                // The picture says which way round the phone is held now.
                let (real_w, real_h) = if w >= h { (a.max(b), a.min(b)) } else { (a.min(b), a.max(b)) };
                let scale = real_w / w;
                state.shot = Some(scale);
                state.size = Some((real_w, real_h));
                words = format!("Screenshot, {} pixels, of the {} screen.", size(w, h), size(real_w, real_h));
                if (scale - 1.0).abs() > 0.001 {
                    let times = format!("{scale:.4}");
                    let times = times.trim_end_matches('0').trim_end_matches('.');
                    words += &format!(
                        " To act on what you see here, pass its position with coords \"screenshot\", or multiply by {times} for screen pixels."
                    );
                }
            }
        }
        if data.is("blank") {
            words += " This hidden display drew black, which an app that blocks screenshots does there. read_screen still reads it.";
        }
        let mime = Some(data.said("mime")).filter(|mime| !mime.is_empty()).unwrap_or_else(|| JPEG.into());
        Ok(with_picture(image, mime, words))
    }

    pub async fn photo(&self, id: &str) -> Done<ToolOutput> {
        let data = self.request("photos.thumb", json!({"photoId": id})).await?;
        match picture(&data) {
            Some(image) => Ok(with_picture(image, JPEG.into(), format!("Preview of photo {id}."))),
            None => fail("The phone sent no picture for that photo."),
        }
    }
}
