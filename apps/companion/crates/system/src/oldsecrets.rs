//! Passwords and SSH keys (saved secrets, the calmos CLI, the Git helper and the phone's SSH key) was taken out.
//! Installs that had it may still hold its sockets, its sealed secrets and its settings; these clear them on start.
//! Unlock and sudo with phone keep their own files.

use std::path::{Path, PathBuf};

use calm_types::bridge::OsName;
use serde_json::{Map, Value};

use crate::Profile;

/// Settings only Passwords and SSH keys used.
const RETIRED_SETTINGS: [&str; 3] = ["secretsWithPhone", "secretApprover", "sshWithPhone"];

/// A save goes through a `.tmp` copy, so one cut short can leave that too.
const OLD_FILES: [&str; 2] = ["secrets.json", "secrets.json.tmp"];

/// Takes the retired keys out of what settings.json held.
pub fn drop_retired_settings(settings: &mut Map<String, Value>) {
    settings.retain(|key, _| !RETIRED_SETTINGS.contains(&key.as_str()));
}

/// The sockets the old feature listened on, beside the app's data on macOS and in the runtime folder on Linux.
fn old_sockets(os: OsName, home: &Path, uid: u32) -> Vec<PathBuf> {
    let folder = match os {
        OsName::Darwin => home.join("Library/Application Support/CalmOS"),
        OsName::Linux => Path::new("/run/user").join(uid.to_string()),
        OsName::Win32 => return Vec::new(),
    };
    vec![folder.join("calmos-secret.sock"), folder.join("calmos-ssh.sock")]
}

/// Clears what the old feature left. The sockets sit outside the profile, so only the installed app with its own
/// profile removes them (`installed`, with the home folder and user id); a dev or test run leaves them to it.
pub fn clean(os: OsName, profile: &Profile, installed: Option<(&Path, u32)>) {
    if os == OsName::Win32 {
        return;
    }
    let sockets = installed.map(|(home, uid)| old_sockets(os, home, uid)).unwrap_or_default();
    for path in sockets.into_iter().chain(OLD_FILES.map(|name| profile.path(name))) {
        // Missing, or left for the next start.
        let _ = std::fs::remove_file(path);
    }
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;
    use crate::fakes::TempDir;

    #[test]
    fn the_retired_settings_leave_and_the_rest_stays() {
        let Value::Object(mut settings) = json!({
            "unlockWithPhone": true, "sudoWithPhone": true, "unlockAskFirst": false,
            "secretsWithPhone": true, "secretApprover": "either", "sshWithPhone": true,
        }) else {
            unreachable!()
        };
        drop_retired_settings(&mut settings);
        assert_eq!(Value::Object(settings), json!({ "unlockWithPhone": true, "sudoWithPhone": true, "unlockAskFirst": false }));
    }

    #[test]
    fn the_old_sockets_are_where_the_feature_opened_them() {
        let names = |os, home: &str, uid| old_sockets(os, Path::new(home), uid);
        assert_eq!(
            names(OsName::Darwin, "/Users/v", 501),
            [
                PathBuf::from("/Users/v/Library/Application Support/CalmOS/calmos-secret.sock"),
                PathBuf::from("/Users/v/Library/Application Support/CalmOS/calmos-ssh.sock")
            ]
        );
        assert_eq!(
            names(OsName::Linux, "/home/v", 1000),
            [PathBuf::from("/run/user/1000/calmos-secret.sock"), PathBuf::from("/run/user/1000/calmos-ssh.sock")]
        );
    }

    #[test]
    fn a_dev_run_clears_its_own_files_and_leaves_the_installed_apps_sockets() {
        let dir = TempDir::new();
        let profile = Profile::new(dir.path());
        let sockets = dir.path().join("Library/Application Support/CalmOS");
        std::fs::create_dir_all(&sockets).unwrap();
        let socket = sockets.join("calmos-secret.sock");
        for path in [&socket, &profile.path("secrets.json"), &profile.path("secrets.json.tmp"), &profile.path("settings.json")] {
            std::fs::write(path, "x").unwrap();
        }
        clean(OsName::Darwin, &profile, None);
        assert!(!profile.path("secrets.json").exists() && !profile.path("secrets.json.tmp").exists());
        assert!(profile.path("settings.json").exists() && socket.exists());
        clean(OsName::Darwin, &profile, Some((dir.path(), 501)));
        assert!(!socket.exists());
    }
}
