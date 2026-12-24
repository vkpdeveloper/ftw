//! Files between the phone's storage and this computer, and the attachments of chats and texts opened here.

use std::path::{Path, PathBuf};
use std::time::UNIX_EPOCH;

use calm_files::names::segment;
use calm_files::phonefiles::{Replacing, download_all};
use calm_files::receive::receive_to;
use calm_files::upload::upload_paths;
use calm_files::work::Ended;
use calm_logic::safeopen::safe_to_open;
use calm_logic::textparts::{is_openable_part, is_part_id, part_file_name};
use calm_logic_host::usage::UsageSource;
use calm_types::WindowKind;
use calm_types::bridge::{Named, NamedAt, UsageFeature, WorkKind};
use calm_types::protocol::{FileOffer, PhoneEntry};
use serde_json::{Value, json};

use crate::engine::{Engine, Here};
use crate::items::base_name;

/// What is at `path` on this computer, called `name`; `None` for nothing.
fn named_at(path: &Path, name: String) -> Option<Named> {
    let at = std::fs::metadata(path).ok()?;
    let modified = at.modified().ok()?.duration_since(UNIX_EPOCH).map_or(0, |since| since.as_millis() as i64);
    Some(Named { name, dir: at.is_dir(), size: if at.is_dir() { 0 } else { at.len() }, modified })
}

pub(crate) fn local_files(paths: Vec<PathBuf>) -> Vec<NamedAt> {
    let at = |path: PathBuf| Some(NamedAt { named: named_at(&path, base_name(&path))?, path: path.to_string_lossy().into_owned() });
    paths.into_iter().filter_map(at).collect()
}

/// A name with nothing in it a folder could take for more than a name.
fn plain_name(name: &str) -> String {
    let base = name.rsplit(['/', '\\']).next().unwrap_or_default();
    base.chars().map(|c| if matches!(c, ':' | '*' | '?' | '"' | '<' | '>' | '|') || (c as u32) < 0x20 { '_' } else { c }).collect()
}

fn plain_id(id: &str) -> String {
    id.chars().map(|c| if c.is_ascii_alphanumeric() || matches!(c, '.' | '-') { c } else { '_' }).collect()
}

/// Where an attachment of a chat is kept: one folder each keeps the file's own name. None for an id that is no name.
fn attachment_path(id: &str, name: &str) -> Option<PathBuf> {
    // "." and ".." would be the folder itself or the one above.
    let is_name = |name: &String| !name.trim_matches(['.', ' ']).is_empty();
    let id = Some(plain_id(id)).filter(is_name)?;
    let name = Some(plain_name(name)).filter(is_name).unwrap_or_else(|| id.clone());
    Some(Path::new(&id).join(name))
}

impl Engine {
    /// Which of these names are in the save folder already.
    pub fn saved_names(&self, names: Vec<String>) -> Vec<Named> {
        let folder = PathBuf::from(self.parts().save_folder.now().path);
        names.into_iter().filter_map(|name| named_at(&folder.join(segment(&name)), name)).collect()
    }

    /// Saves files and folders of the phone. How many came.
    pub async fn download_files(&self, entries: Vec<PhoneEntry>, replace: Vec<String>, source: UsageSource) -> usize {
        let Some((_, peer)) = self.focused_peer() else { return 0 };
        self.used(UsageFeature::FileGet, source);
        let parts = self.parts();
        let names: Vec<_> = entries.iter().map(|entry| entry.name.clone()).collect();
        let run = parts.work.start(WorkKind::Download, &names, Some(parts.save_folder.now().label));
        let replacing = Replacing::new(replace);
        let saved = download_all(&peer, &entries, &parts.transfers, Some(&run), Some((&replacing, &parts.trash))).await;
        let failed = entries.len() - saved.len();
        run.end(Ended {
            ok: failed == 0,
            failed: Some(failed),
            reason: Some(self.why_not().into()),
            note: replacing.note(),
            path: saved.first().map(|path| path.to_string_lossy().into_owned()),
        });
        saved.len()
    }

    /// Puts files and folders of this computer into one on the phone. How many arrived.
    pub async fn upload_files(&self, folder: &str, paths: Vec<PathBuf>, label: String, replace: Vec<String>, source: UsageSource) -> usize {
        let Some((_, peer)) = self.focused_peer().filter(|_| !paths.is_empty()) else { return 0 };
        self.used(UsageFeature::FilePut, source);
        let parts = self.parts();
        let names: Vec<_> = paths.iter().map(|path| base_name(path)).collect();
        let run = parts.work.start(WorkKind::Upload, &names, Some(label));
        let replacing = Replacing::new(replace);
        let sent = upload_paths(&peer, folder, &paths, &parts.transfers, Some(&run), Some(&replacing)).await;
        let why = if self.focused_peer().is_some() { "The phone did not take it" } else { "The phone is away" };
        run.end(Ended {
            ok: sent == paths.len(),
            failed: Some(paths.len() - sent),
            reason: Some(why.into()),
            note: replacing.note(),
            path: None,
        });
        sent
    }

    // ---- attachments

    /// An attachment of an assistant chat, in the app for it.
    pub async fn open_chat_file(self: &Here, from: WindowKind, id: &str, name: &str) -> bool {
        let Some(path) = attachment_path(id, name) else { return false };
        let target = std::env::temp_dir().join("CalmOS chats").join(path);
        if !self.fetch_attachment(from, "chats.file", json!({ "attachmentId": id }), name, &target).await {
            return false;
        }
        // Only types that cannot run code open directly; anything else shows in its folder.
        let opens = safe_to_open(&target.to_string_lossy());
        self.open_or_reveal(target, opens).await
    }

    /// A picture, sound or video of a text.
    pub async fn open_text_part(self: &Here, from: WindowKind, id: &str, name: Option<&str>) -> bool {
        if !is_part_id(id) {
            return false;
        }
        let target = std::env::temp_dir().join("CalmOS texts").join(id).join(part_file_name(name, id));
        if !self.fetch_attachment(from, "sms.part", json!({ "partId": id }), name.unwrap_or(id), &target).await {
            return false;
        }
        // A stranger can name what they text: only pictures, sound, video and a few plain kinds open.
        let opens = is_openable_part(&target.to_string_lossy());
        self.open_or_reveal(target, opens).await
    }

    async fn fetch_attachment(self: &Here, from: WindowKind, t: &'static str, params: Value, name: &str, target: &Path) -> bool {
        if target.exists() {
            return true;
        }
        let Some((_, peer)) = self.focused_peer() else { return false };
        let Ok(Value::Object(mut fields)) = self.request_for(from, t, params, None).await else { return false };
        fields.insert("name".into(), name.into());
        let Ok(offer) = serde_json::from_value::<FileOffer>(Value::Object(fields)) else { return false };
        let made = target.parent().is_some_and(|folder| std::fs::create_dir_all(folder).is_ok());
        made && receive_to(&peer, &offer, target, None, |_| {}).await
    }

    async fn open_or_reveal(&self, file: PathBuf, opens: bool) -> bool {
        if opens {
            return self.shell.open_path(file).await;
        }
        self.shell.reveal(file);
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn an_attachments_name_stays_one_name_in_its_own_folder() {
        for (name, plain) in
            [("a.pdf", "a.pdf"), ("../../etc/passwd", "passwd"), ("c:\\x\\y?.txt", "y_.txt"), ("a\u{1}b", "a_b"), ("dir/", "")]
        {
            assert_eq!(plain_name(name), plain, "{name}");
        }
        assert_eq!(plain_id("a/../b:c-1.2"), "a_.._b_c-1.2");
        for (id, name, path) in [
            ("7", "a.pdf", Some("7/a.pdf")),
            ("7", "..", Some("7/7")),
            ("7", "x/.", Some("7/7")),
            ("..", "a.pdf", None),
            (".", "a.pdf", None),
            ("", "a.pdf", None),
        ] {
            assert_eq!(attachment_path(id, name), path.map(PathBuf::from), "{id} {name}");
        }
    }
}
