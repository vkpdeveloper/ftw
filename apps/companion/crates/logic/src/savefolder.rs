//! Where CalmOS saves screenshots, recordings, photos, scans and files from the phone.

use std::path::Path;

use calm_types::bridge::SaveTo;

/// The folder inside Downloads that CalmOS saves to unless another one is chosen.
pub const SAVE_SUBFOLDER: &str = "CalmOS";

/// A folder the person chose wins while it is there; when it is gone (a drive that was unplugged)
/// the choice is kept, so it comes back with the drive, and the default is used meanwhile. The
/// default is a CalmOS folder in Downloads, or in the home folder on a system with no Downloads.
pub fn resolve_save_folder(chosen: &str, downloads: Option<&Path>, home: &Path, is_dir: impl Fn(&Path) -> bool) -> SaveTo {
    let picked = chosen.trim();
    if !picked.is_empty() && is_dir(Path::new(picked)) {
        let name = Path::new(picked).file_name().map_or(picked.into(), |name| name.to_string_lossy());
        return SaveTo { label: name.into_owned(), path: picked.to_owned(), chosen: true, missing: false };
    }
    let (parent, label) = match downloads.filter(|dir| is_dir(dir)) {
        Some(downloads) => (downloads, format!("Downloads/{SAVE_SUBFOLDER}")),
        None => (home, format!("{SAVE_SUBFOLDER} in your home folder")),
    };
    SaveTo { label, path: parent.join(SAVE_SUBFOLDER).to_string_lossy().into_owned(), chosen: false, missing: !picked.is_empty() }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn resolve(chosen: &str, downloads: Option<&str>, present: &[&str]) -> (String, String, bool, bool) {
        let is_dir = |path: &Path| present.iter().any(|p| Path::new(p) == path);
        let to = resolve_save_folder(chosen, downloads.map(Path::new), Path::new("/home/me"), is_dir);
        (to.path, to.label, to.chosen, to.missing)
    }

    fn joined(dir: &str) -> String {
        Path::new(dir).join("CalmOS").to_string_lossy().into_owned()
    }

    #[test]
    fn the_chosen_folder_wins_while_it_is_there() {
        assert_eq!(
            resolve("/Volumes/Work/Phone", Some("/d"), &["/Volumes/Work/Phone", "/d"]),
            ("/Volumes/Work/Phone".into(), "Phone".into(), true, false)
        );
        assert_eq!(resolve("/Volumes/Work/Phone", Some("/d"), &["/d"]), (joined("/d"), "Downloads/CalmOS".into(), false, true));
        // A drive's root keeps a readable name.
        assert_eq!(resolve("/", Some("/d"), &["/", "/d"]).1, "/");
    }

    #[test]
    fn the_default_is_in_downloads_else_in_the_home_folder() {
        assert_eq!(resolve("   ", Some("/d"), &["/d"]), (joined("/d"), "Downloads/CalmOS".into(), false, false));
        let home = (joined("/home/me"), "CalmOS in your home folder".to_owned(), false, false);
        assert_eq!(resolve("", None, &[]), home);
        assert_eq!(resolve("", Some("/d"), &[]), home);
    }
}
