//! What may be done with an attachment of a picture text. Anyone can text the phone and pick an
//! attachment's name.

use std::path::Path;

use crate::textmatch::utf16_prefix;

/// Whether this computer opens an attachment in its app. Anything else (a program, a script, a
/// shortcut) is only shown in its folder, never run.
pub fn is_openable_part(path: &str) -> bool {
    let ext = Path::new(path).extension().and_then(|ext| ext.to_str()).unwrap_or_default().to_ascii_lowercase();
    matches!(
        ext.as_str(),
        "jpg"
            | "jpeg"
            | "png"
            | "gif"
            | "webp"
            | "heic"
            | "heif"
            | "bmp"
            | "mp4"
            | "m4v"
            | "mov"
            | "3gp"
            | "3gpp"
            | "3g2"
            | "webm"
            | "mp3"
            | "m4a"
            | "aac"
            | "amr"
            | "awb"
            | "ogg"
            | "oga"
            | "opus"
            | "wav"
            | "vcf"
            | "pdf"
            | "txt"
    )
}

/// An MMS part id is the phone's row number: digits only, so it can name a folder as it is.
pub fn is_part_id(id: &str) -> bool {
    (1..=19).contains(&id.len()) && id.bytes().all(|b| b.is_ascii_digit())
}

/// The attachment's own name as a plain file name in its folder, or `fallback`.
pub fn part_file_name(name: Option<&str>, fallback: &str) -> String {
    let own = name.unwrap_or_default().rsplit(['/', '\\']).next().unwrap_or_default();
    let plain = own.replace(|c: char| c < ' ' || ":*?\"<>|".contains(c), "_");
    let plain = utf16_prefix(plain.trim_start_matches(|c: char| c == '.' || c.is_whitespace()), 120);
    if plain.is_empty() { fallback.to_owned() } else { plain.to_owned() }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pictures_sound_and_video_from_a_text_open_programs_and_scripts_do_not() {
        for name in ["IMG_1.JPG", "clip.mp4", "voice.amr", "card.vcf", "notes.txt"] {
            assert!(is_openable_part(name), "{name}");
        }
        let never = ["setup.exe", "run.bat", "a.hta", "a.lnk", "a.jpg.exe", "a.command", "a.desktop", "a.svg", "a.html", "a.exe.", "noext"];
        for name in never {
            assert!(!is_openable_part(name), "{name}");
        }
    }

    #[test]
    fn part_ids_are_the_phone_row_number_only() {
        assert!(is_part_id("42"));
        for bad in ["..", "1/2", "", "12345678901234567890"] {
            assert!(!is_part_id(bad), "{bad}");
        }
    }

    #[test]
    fn an_attachment_name_stays_in_its_folder() {
        assert_eq!(part_file_name(Some("../../evil.jpg"), "7"), "evil.jpg");
        assert_eq!(part_file_name(Some("..\\x\\a:b.png"), "7"), "a_b.png");
        assert_eq!(part_file_name(Some(".."), "7"), "7");
        assert_eq!(part_file_name(None, "7"), "7");
        assert_eq!(part_file_name(Some(&"a".repeat(300)), "7").len(), 120);
    }
}
