//! What the viewer makes of a phone file, and the name its thumbnail is kept under.

use calm_types::Millis;

/// A phone file's picture is kept by its path, size and time, so a file that changed gets a new one.
pub fn thumb_id(path: &str, size: u64, modified: Millis) -> String {
    format!("{size}:{modified}:{path}")
}

/// The path in a [`thumb_id`].
pub fn file_of_thumb(id: &str) -> &str {
    let after = |text: &str| -> Option<usize> {
        let (size, rest) = text.split_once(':')?;
        let (modified, _) = rest.split_once(':')?;
        size.parse::<u64>().ok()?;
        modified.parse::<Millis>().ok()?;
        Some(size.len() + modified.len() + 2)
    };
    &id[after(id).unwrap_or(0)..]
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Preview {
    Image,
    Video,
    Pdf,
    Text,
    None,
}

/// How the viewer can show a file, from its name first, then the phone's mime type.
pub fn preview_of(name: &str, mime: Option<&str>) -> Preview {
    let ext = name.rsplit('.').next().unwrap_or_default().to_lowercase();
    let mime = mime.unwrap_or_default();
    match ext.as_str() {
        "jpg" | "jpeg" | "png" | "gif" | "webp" | "bmp" | "avif" | "svg" => Preview::Image,
        "mp4" | "webm" | "mov" | "m4v" | "mkv" | "3gp" => Preview::Video,
        "pdf" => Preview::Pdf,
        _ if mime == "application/pdf" => Preview::Pdf,
        "txt" | "md" | "csv" | "json" | "log" | "xml" | "html" | "htm" | "css" | "js" | "ts" | "kt" | "java" | "py" | "yml" | "yaml"
        | "ini" | "conf" | "srt" | "vtt" | "sh" => Preview::Text,
        _ if mime.starts_with("text/") => Preview::Text,
        _ => Preview::None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn previews_follow_the_extension_first_then_the_mime_type() {
        assert_eq!(preview_of("IMG.JPG", None), Preview::Image);
        assert_eq!(preview_of("clip.mp4", Some("text/plain")), Preview::Video);
        assert_eq!(preview_of("scan", Some("application/pdf")), Preview::Pdf);
        assert_eq!(preview_of("notes", Some("text/plain")), Preview::Text);
        assert_eq!(preview_of("app.apk", Some("application/vnd.android.package-archive")), Preview::None);
    }

    #[test]
    fn a_thumbnail_id_gives_its_path_back() {
        for (path, modified) in [("/s/a:1:b.jpg", 1_700_000_000_000), ("/s/old.jpg", -5)] {
            assert_eq!(file_of_thumb(&thumb_id(path, 12, modified)), path);
        }
        assert_eq!(file_of_thumb("/s/plain:1:x"), "/s/plain:1:x");
    }
}
