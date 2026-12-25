//! Where things from the phone are saved (Settings > This computer > Save to).

use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};

use calm_logic::savefolder::resolve_save_folder;
use calm_types::bridge::SaveTo;

use crate::lock;

/// This person's own Downloads, wherever they moved it to. A Linux system that says nothing of it still has the
/// folder by its usual name.
pub fn downloads(home: &Path) -> PathBuf {
    dirs::download_dir().unwrap_or_else(|| home.join("Downloads"))
}

/// Shared: a clone follows the same choice.
#[derive(Clone, Debug)]
pub struct SaveFolder(Arc<Inner>);

#[derive(Debug)]
struct Inner {
    /// The folder picked in Settings; empty for the default.
    chosen: Mutex<String>,
    downloads: Option<PathBuf>,
    home: PathBuf,
}

impl SaveFolder {
    pub fn new(downloads: Option<PathBuf>, home: PathBuf) -> Self {
        Self(Arc::new(Inner { chosen: Mutex::default(), downloads, home }))
    }

    pub fn choose(&self, path: &str) {
        path.clone_into(&mut lock(&self.0.chosen));
    }

    /// Where things are saved now, without making the folder.
    pub fn now(&self) -> SaveTo {
        resolve_save_folder(&lock(&self.0.chosen), self.0.downloads.as_deref(), &self.0.home, Path::is_dir)
    }

    /// The folder to save into, made if it is not there yet. Downloads itself when the CalmOS
    /// folder can't be made in it.
    pub fn make(&self) -> SaveTo {
        let folder = self.now();
        if std::fs::create_dir_all(&folder.path).is_ok() {
            return folder;
        }
        let downloads = self.0.downloads.as_ref().unwrap_or(&self.0.home);
        SaveTo { label: "Downloads".into(), path: downloads.to_string_lossy().into_owned(), chosen: false, missing: folder.missing }
    }

    pub(crate) fn dir(&self) -> PathBuf {
        self.make().path.into()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn makes_the_folder_and_falls_back_to_downloads() {
        let home = tempfile::tempdir().unwrap();
        let downloads = home.path().join("Downloads");
        std::fs::create_dir(&downloads).unwrap();
        let folder = SaveFolder::new(Some(downloads.clone()), home.path().into());
        assert_eq!(folder.now().path, downloads.join("CalmOS").to_string_lossy());
        assert!(!downloads.join("CalmOS").exists(), "looking makes nothing");
        assert_eq!(folder.make().label, "Downloads/CalmOS");
        assert!(downloads.join("CalmOS").is_dir());

        let drive = home.path().join("Drive");
        std::fs::create_dir(&drive).unwrap();
        folder.choose(&drive.to_string_lossy());
        assert_eq!(folder.dir(), drive);
        // Unplugged: the default meanwhile, and the choice is kept.
        std::fs::remove_dir(&drive).unwrap();
        assert!(folder.make().missing);

        // A file has the folder's name.
        std::fs::remove_dir(downloads.join("CalmOS")).unwrap();
        std::fs::write(downloads.join("CalmOS"), "x").unwrap();
        assert_eq!((folder.make().label.as_str(), folder.dir()), ("Downloads", downloads));
    }

    /// Asked by a run of its own, as the system reads it from the environment.
    #[cfg(target_os = "linux")]
    #[test]
    fn downloads_are_where_the_person_moved_them() {
        const HOME: &str = "CALMOS_TEST_HOME";
        if let Some(home) = std::env::var_os(HOME) {
            return print!("<{}>", downloads(Path::new(&home)).display());
        }
        let home = tempfile::tempdir().unwrap();
        let ask = || {
            let mut run = std::process::Command::new(std::env::current_exe().unwrap());
            run.args(["--exact", "savefolder::tests::downloads_are_where_the_person_moved_them", "--nocapture"]);
            run.env(HOME, home.path()).env("HOME", home.path()).env("XDG_CONFIG_HOME", home.path().join("config"));
            String::from_utf8(run.output().unwrap().stdout).unwrap()
        };
        let is = |name: &str| format!("<{}>", home.path().join(name).display());
        assert!(ask().contains(&is("Downloads")), "nothing is said of it");
        std::fs::create_dir(home.path().join("config")).unwrap();
        std::fs::write(home.path().join("config/user-dirs.dirs"), "XDG_DOWNLOAD_DIR=\"$HOME/Hämtningar\"\n").unwrap();
        assert!(ask().contains(&is("Hämtningar")), "{}", ask());
    }
}
