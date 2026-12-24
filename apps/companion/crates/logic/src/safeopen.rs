//! File types safe to hand to the system's default app.

use std::path::Path;

/// Whether a file may be opened with its default app rather than shown in its folder: pictures,
/// video, audio, PDF, plain text and macro-free office documents. Anything else (programs, scripts,
/// web pages, installers, shortcuts) could run code when opened.
pub fn safe_to_open(name: &str) -> bool {
    let ext = Path::new(name).extension().and_then(|ext| ext.to_str()).unwrap_or_default().to_ascii_lowercase();
    matches!(
        ext.as_str(),
        "jpg"
            | "jpeg"
            | "png"
            | "gif"
            | "webp"
            | "heic"
            | "heif"
            | "avif"
            | "bmp"
            | "tif"
            | "tiff"
            | "mp4"
            | "m4v"
            | "mov"
            | "webm"
            | "mkv"
            | "avi"
            | "3gp"
            | "mp3"
            | "m4a"
            | "aac"
            | "wav"
            | "ogg"
            | "oga"
            | "opus"
            | "flac"
            | "amr"
            | "pdf"
            | "txt"
            | "md"
            | "csv"
            | "docx"
            | "xlsx"
            | "pptx"
            | "odt"
            | "ods"
            | "odp"
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pictures_video_audio_and_documents_open() {
        for name in ["IMG_1.JPG", "clip.mp4", "note.m4a", "scan.pdf", "list.txt", "report.docx", "sheet.xlsx", "a.b.png"] {
            assert!(safe_to_open(name), "{name}");
        }
    }

    #[test]
    fn programs_scripts_pages_and_anything_unknown_only_show_in_their_folder() {
        let never = [
            "setup.exe",
            "run.bat",
            "script.ps1",
            "page.html",
            "page.htm",
            "drawing.svg",
            "app.dmg",
            "x.app",
            "tool.jar",
            "link.lnk",
            "site.url",
            "go.command",
            "go.sh",
            "macro.docm",
            "old.doc",
            "pkg.apk",
            "archive.zip",
            "photo.jpg.exe",
            "trailing.pdf.",
            "noextension",
            ".pdf",
            "",
        ];
        for name in never {
            assert!(!safe_to_open(name), "{name}");
        }
    }
}
