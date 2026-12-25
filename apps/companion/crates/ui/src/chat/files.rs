use std::path::{Path, PathBuf};

use calm_logic::items::{Preview, preview_of};
use calm_types::bridge::ImageId;
use calm_types::protocol::{AttachmentKind, ChatAttachment};
use calm_types::{Action, WindowKind};
use rune::{El, SurfaceFit, col, el, row};

use crate::icons::{FILE_01, IMAGE_01};
use crate::kit::{Parts, media};
use crate::{Look, Picture, Ui};

pub(super) const MAX_FILES: usize = 10;
const MAX_BYTES: u64 = 20 * 1024 * 1024;

/// A file waiting in the composer.
#[derive(Clone, Debug, PartialEq)]
pub struct Draft {
    pub path: PathBuf,
    pub name: String,
    pub size: u64,
    pub image: bool,
}

/// A file from the picker or a drop, before it is checked.
pub(super) struct Picked {
    pub path: PathBuf,
    pub size: u64,
}

/// Adds files to `drafts`, checked the way the phone checks them. Gives what was wrong with the last one refused.
pub(super) fn add_drafts(picked: Vec<Picked>, drafts: &mut Vec<Draft>) -> Option<String> {
    let mut problem = None;
    for Picked { path, size } in picked {
        let name = path.file_name().unwrap_or_default().to_string_lossy().into_owned();
        if drafts.len() >= MAX_FILES {
            return Some(format!("Up to {MAX_FILES} photos or files at a time"));
        }
        if size > MAX_BYTES {
            problem = Some(format!("{name} is over 20 MB"));
            continue;
        }
        let ext = name.rsplit_once('.').map(|(_, ext)| ext.to_lowercase()).unwrap_or_default();
        let kind = preview_of(&name, None);
        let image = kind == Preview::Image || matches!(ext.as_str(), "heic" | "heif" | "tif" | "tiff" | "ico");
        if !image && !matches!(kind, Preview::Pdf | Preview::Text) {
            problem = Some(format!("Can't attach {name}. Photos, PDFs and text files work."));
            continue;
        }
        if !drafts.iter().any(|draft| draft.path == path) {
            drafts.push(Draft { path, name, size, image });
        }
    }
    problem
}

/// A file being sent, for the sent message until the phone saves it. Its id is its path.
pub fn draft_attachment(draft: &Draft) -> ChatAttachment {
    let kind = if draft.image { AttachmentKind::Image } else { AttachmentKind::File };
    ChatAttachment {
        id: draft.path.to_string_lossy().into_owned(),
        kind,
        name: draft.name.clone(),
        mime: String::new(),
        size: draft.size,
        w: None,
        h: None,
    }
}

pub fn file_size(bytes: u64) -> String {
    match bytes {
        0..1024 => format!("{bytes} B"),
        1024..1_048_576 => format!("{} KB", (bytes as f64 / 1024.0).round()),
        _ => format!("{:.1} MB", bytes as f64 / 1_048_576.0),
    }
}

pub(super) fn chip_words(name: &str, size: u64) -> String {
    let kind = name.rsplit_once('.').map_or("File".into(), |(_, ext)| ext.to_uppercase());
    format!("{kind} · {}", file_size(size))
}

impl Ui {
    /// The phone saved a photo this computer sent as `id`: keep showing the local picture for it.
    pub fn sent_photo(&mut self, id: String, path: PathBuf) {
        self.chat.sent.insert(id, path);
    }

    fn chat_photo(&self, id: &str) -> Option<Picture> {
        let sent = self.chat.sent.get(id).map(PathBuf::as_path);
        match sent.or_else(|| Some(Path::new(id)).filter(|path| path.is_absolute())) {
            Some(path) => self.local_image(path),
            None => self.image(&ImageId::ChatThumb(id.to_owned())),
        }
    }
}

fn opens(attachment: &ChatAttachment) -> impl Fn(&mut Ui) + 'static {
    let (id, name) = (attachment.id.clone(), attachment.name.clone());
    move |ui| ui.ask(WindowKind::Main, |reply| Action::ChatOpenFile { attachment_id: id.clone(), name: name.clone(), reply }, |_, _, _| {})
}

impl Look {
    /// A sent message's photos and files, right-aligned above its text: one photo keeps its shape, several sit as tiles.
    pub fn attachments(self, ui: &Ui, attachments: &[ChatAttachment]) -> El {
        let (photos, files): (Vec<_>, Vec<_>) = attachments.iter().partition(|attachment| attachment.kind == AttachmentKind::Image);
        let shown = match photos[..] {
            [] => None,
            [photo] => {
                let shape = match (photo.w, photo.h) {
                    (Some(w), Some(h)) if w > 0 && h > 0 => (w as f32 / h as f32).clamp(0.5, 2.0),
                    _ => 1.0,
                };
                Some(self.sent_photo(ui, photo, if shape >= 1.0 { [240.0, 240.0 / shape] } else { [240.0 * shape, 240.0] }))
            }
            _ => {
                let tiles = photos.iter().map(|photo| self.sent_photo(ui, photo, [96.0, 96.0]));
                Some(row().max_w_frac(0.8).flex_wrap().justify_end().gap(6.0).children(tiles))
            }
        };
        col().w_full().items_end().gap(6.0).maybe(shown).children(files.into_iter().map(|file| {
            self.file_chip(&file.name, &chip_words(&file.name, file.size), None)
                .key(format!("file-{}", file.id))
                .role("button")
                .on_press(opens(file))
        }))
    }

    fn sent_photo(self, ui: &Ui, photo: &ChatAttachment, [w, h]: [f32; 2]) -> El {
        let tile = el().key(format!("photo-{}", photo.id)).size(w, h).radius(18.0).clip_rounded(18.0).center().fill(self.ink_at(0.08));
        let tile = match ui.chat_photo(&photo.id) {
            Some(picture) => tile.child(media::shown(&picture, SurfaceFit::Fill)),
            None => crate::kit::settles(tile).child(self.icon(&IMAGE_01, 22.0).color(self.muted)),
        };
        tile.role("button").label("Photo").help(&*photo.name).on_press(opens(photo))
    }

    /// A file as a chip: its name and one line about it. Give it a press to make it a button.
    pub fn file_chip(self, name: &str, about: &str, trailing: Option<El>) -> El {
        self.rim(row().max_w(280.0).py(10.0).pl(14.0).pr(12.0).gap(10.0).center_y().radius(18.0).fill(self.surface))
            .label(format!("{name}, {about}"))
            .child(self.icon(&FILE_01, 20.0).color(self.ink_at(0.75)))
            .child(col().min_w(0.0).shrink().child(self.text(14.0, name)).child(self.text(12.5, about).color(self.muted)))
            .maybe(trailing)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn pick(name: &str, size: u64) -> Picked {
        Picked { path: Path::new("/tmp").join(name), size }
    }

    #[test]
    fn drafts_are_checked_the_way_the_phone_checks_them() {
        let mut drafts = Vec::new();
        assert_eq!(add_drafts(vec![pick("a.JPG", 5), pick("b.pdf", 5), pick("a.JPG", 5)], &mut drafts), None);
        assert_eq!(drafts.iter().map(|draft| (draft.name.as_str(), draft.image)).collect::<Vec<_>>(), [("a.JPG", true), ("b.pdf", false)]);
        assert_eq!(add_drafts(vec![pick("c.zip", 5)], &mut drafts).unwrap(), "Can't attach c.zip. Photos, PDFs and text files work.");
        assert_eq!(add_drafts(vec![pick("d.png", MAX_BYTES + 1), pick("e.txt", 1)], &mut drafts).unwrap(), "d.png is over 20 MB");
        assert_eq!(drafts.len(), 3);
        let many = (0..20).map(|i| pick(&format!("{i}.png"), 1)).collect();
        assert_eq!(add_drafts(many, &mut drafts).unwrap(), "Up to 10 photos or files at a time");
        assert_eq!(drafts.len(), 10);
    }

    #[test]
    fn sizes_read_as_on_the_phone() {
        for (bytes, words) in [(1023, "1023 B"), (1536, "2 KB"), (1_048_576, "1.0 MB"), (5_400_000, "5.1 MB")] {
            assert_eq!(file_size(bytes), words);
        }
        assert_eq!(chip_words("notes.md", 10), "MD · 10 B");
        assert_eq!(chip_words("LICENSE", 10), "File · 10 B");
    }
}
