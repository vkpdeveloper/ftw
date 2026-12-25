//! Where screenshots, recordings, photos, scans and files from the phone go.

use std::path::{Path, PathBuf};

use calm_types::bridge::SaveTo;

/// The folder inside Downloads that CalmOS saves to unless another one is chosen.
pub const SAVE_SUBFOLDER: &str = "CalmOS";

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SaveFolder {
    pub dir: PathBuf,
    /// The folder's name as notices and Settings say it: "Downloads/CalmOS", or a chosen folder's own name.
    pub label: String,
    /// A folder the person chose, and it is there.
    pub chosen: bool,
    /// A folder was chosen but is not there now (a drive that was unplugged): the default is used meanwhile.
    pub missing: bool,
}

impl SaveFolder {
    pub fn for_windows(&self) -> SaveTo {
        SaveTo { label: self.label.clone(), path: self.dir.to_string_lossy().into_owned(), chosen: self.chosen, missing: self.missing }
    }
}

/// Where CalmOS saves things. A folder the person chose wins while it is there; when it is gone the
/// choice is kept, so it comes back with the drive, and the default is used meanwhile. The default
/// is a CalmOS folder in Downloads, or in the home folder on a system with no Downloads.
pub fn resolve_save_folder(chosen: &str, downloads: Option<&Path>, home: &Path, is_dir: impl Fn(&Path) -> bool) -> SaveFolder {
    let picked = Some(chosen.trim()).filter(|p| !p.is_empty()).map(Path::new);
    if let Some(dir) = picked.filter(|dir| is_dir(dir)) {
        let name = dir.file_name().unwrap_or(dir.as_os_str());
        return SaveFolder { dir: dir.into(), label: name.to_string_lossy().into_owned(), chosen: true, missing: false };
    }
    let (parent, label) = match downloads.filter(|dir| is_dir(dir)) {
        Some(downloads) => (downloads, format!("Downloads/{SAVE_SUBFOLDER}")),
        None => (home, format!("{SAVE_SUBFOLDER} in your home folder")),
    };
    SaveFolder { dir: parent.join(SAVE_SUBFOLDER), label, chosen: false, missing: picked.is_some() }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_chosen_folder_wins_while_it_is_there() {
        let downloads = "/me/Downloads";
        let in_downloads = ("/me/Downloads/CalmOS", "Downloads/CalmOS");
        let at_home = ("/me/CalmOS", "CalmOS in your home folder");
        for (choice, there, (dir, label), chosen, missing) in [
            ("", vec![downloads], in_downloads, false, false),
            ("/drive/Phone", vec!["/drive/Phone", downloads], ("/drive/Phone", "Phone"), true, false),
            ("/drive/Phone", vec![downloads], in_downloads, false, true),
            ("", vec![], at_home, false, false),
            // A blank choice is no choice, and a drive's root keeps a readable name.
            ("   ", vec![downloads, "   "], in_downloads, false, false),
            ("/", vec!["/", downloads], ("/", "/"), true, false),
        ] {
            let found =
                resolve_save_folder(choice, Some(Path::new(downloads)), Path::new("/me"), |p| there.iter().any(|d| Path::new(d) == p));
            assert_eq!(found, SaveFolder { dir: dir.into(), label: label.into(), chosen, missing }, "{choice:?}");
        }
    }
}
