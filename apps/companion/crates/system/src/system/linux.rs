use std::path::{Path, PathBuf};
use std::{fs, io};

use crate::machine::Machine;

fn autostart_file() -> Option<PathBuf> {
    let config = std::env::var_os("XDG_CONFIG_HOME").map(PathBuf::from);
    let config = config.or_else(|| std::env::home_dir().map(|home| home.join(".config")))?;
    Some(config.join("autostart/calmos.desktop"))
}

pub async fn set_start_at_login(_machine: &dyn Machine, on: bool, app: &Path) -> io::Result<()> {
    write(&autostart_file().ok_or(io::ErrorKind::NotFound)?, on, app)
}

fn write(file: &Path, on: bool, app: &Path) -> io::Result<()> {
    if !on {
        return fs::remove_file(file).or_else(|e| if e.kind() == io::ErrorKind::NotFound { Ok(()) } else { Err(e) });
    }
    if let Some(folder) = file.parent() {
        fs::create_dir_all(folder)?;
    }
    let exec = app.display();
    fs::write(file, format!("[Desktop Entry]\nType=Application\nName=CalmOS\nExec=\"{exec}\" --hidden\nX-GNOME-Autostart-enabled=true\n"))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::fakes::TempDir;

    #[test]
    fn the_autostart_entry_is_the_one_the_electron_app_writes_and_removes() {
        let dir = TempDir::new();
        let file = dir.path().join("autostart/calmos.desktop");
        write(&file, true, Path::new("/opt/Calm OS/calmos")).unwrap();
        let entry =
            "[Desktop Entry]\nType=Application\nName=CalmOS\nExec=\"/opt/Calm OS/calmos\" --hidden\nX-GNOME-Autostart-enabled=true\n";
        assert_eq!(fs::read_to_string(&file).unwrap(), entry);
        write(&file, false, Path::new("")).unwrap();
        assert!(!file.exists());
        write(&file, false, Path::new("")).unwrap();
    }
}
