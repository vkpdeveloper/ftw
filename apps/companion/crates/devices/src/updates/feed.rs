//! The release feed electron-builder writes, and the downloads it names.

use std::fs::File;
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::time::Duration;

use base64::Engine;
use base64::prelude::BASE64_STANDARD;
use calm_logic_host::updates::{newer_than, pick_mac_zip};
use calm_types::bridge::OsName;
use rune_update::feed::electron_yaml::parse_electron_yaml;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha512};

use super::{UpdateConfig, install};
use crate::now_ms;

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ReleaseFile {
    pub url: String,
    /// In base64.
    pub sha512: String,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Release {
    pub version: String,
    pub files: Vec<ReleaseFile>,
    /// A system version it needs that this computer is behind.
    pub needs: Option<String>,
}

impl Release {
    pub fn parse(yaml: &str) -> Result<Self, String> {
        let read = parse_electron_yaml(yaml).map_err(|e| e.to_string())?;
        let mut files: Vec<_> = read.files.into_iter().map(|file| ReleaseFile { url: file.url, sha512: file.sha512 }).collect();
        // Older feeds name their one file at the top.
        if let (true, Some(url), Some(sha512)) = (files.is_empty(), read.path, read.sha512) {
            files.push(ReleaseFile { url, sha512 });
        }
        let needs = yaml.lines().find_map(|line| line.strip_prefix("minimumSystemVersion:"));
        Ok(Self { version: read.version, files, needs: needs.map(|v| v.trim().trim_matches(['\'', '"']).to_owned()) })
    }

    /// The file for this computer.
    pub fn pick(&self, os: OsName, arch: &str, translated: bool) -> Option<&ReleaseFile> {
        if os == OsName::Darwin {
            let urls: Vec<&str> = self.files.iter().map(|file| file.url.as_str()).collect();
            let zip = pick_mac_zip(&urls, arch, translated)?;
            return self.files.iter().find(|file| file.url == zip);
        }
        let ext = if os == OsName::Win32 { ".exe" } else { ".appimage" };
        let ours = || self.files.iter().filter(|file| file.url.to_ascii_lowercase().ends_with(ext));
        ours().find(|file| file.url.contains(arch)).or_else(|| ours().next())
    }
}

/// update-info.json beside a finished download, as electron-updater writes it.
#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct Pending {
    file_name: String,
    sha512: String,
    #[serde(default)]
    is_admin_rights_required: bool,
}

/// Every call blocks.
#[derive(Clone)]
pub struct Feed {
    config: UpdateConfig,
    agent: ureq::Agent,
}

impl Feed {
    pub fn new(config: &UpdateConfig) -> Self {
        let agent = ureq::Agent::config_builder()
            .timeout_connect(Some(Duration::from_secs(30)))
            .timeout_recv_response(Some(Duration::from_secs(60)))
            // A download that hangs ends some time, so a later check can try again.
            .timeout_recv_body(Some(Duration::from_secs(60 * 60)))
            .build();
        Self { config: config.clone(), agent: agent.into() }
    }

    fn get(&self, url: &str) -> Result<ureq::Body, String> {
        match self.agent.get(url).call() {
            Ok(answer) => Ok(answer.into_body()),
            Err(ureq::Error::StatusCode(status)) => Err(format!("download returned {status}")),
            Err(error) => Err(error.to_string()),
        }
    }

    fn url(&self, file: &str) -> String {
        if file.contains("://") {
            file.to_owned()
        } else {
            format!("{}/{}", self.config.feed.trim_end_matches('/'), file.replace(' ', "%20"))
        }
    }

    pub fn newest(&self) -> Result<Release, String> {
        let name = match (self.config.os, self.config.arch.as_str()) {
            (OsName::Win32, _) => "latest.yml".to_owned(),
            (OsName::Darwin, _) => "latest-mac.yml".to_owned(),
            (OsName::Linux, "x64") => "latest-linux.yml".to_owned(),
            (OsName::Linux, arch) => format!("latest-linux-{arch}.yml"),
        };
        // Past any cache on the way.
        let mut body = self.get(&format!("{}?noCache={:x}", self.url(&name), now_ms()))?;
        let mut release = Release::parse(&body.read_to_string().map_err(|e| e.to_string())?)?;
        release.needs = release.needs.filter(|needs| install::system_version(self.config.os).is_some_and(|here| newer_than(needs, &here)));
        Ok(release)
    }

    /// Downloads the file for this computer and checks it. What [`install`] needs comes back: the
    /// new AppImage or installer, or a Mac's unpacked app.
    pub fn stage(&self, release: &Release) -> Result<PathBuf, String> {
        let UpdateConfig { os, arch, root, .. } = &self.config;
        let translated = *os == OsName::Darwin && arch != "arm64" && install::translated(root);
        let file = release.pick(*os, arch, translated).ok_or_else(|| {
            let kind = match os {
                OsName::Darwin => "zip",
                OsName::Win32 => "installer",
                OsName::Linux => "AppImage",
            };
            format!("no {kind} for {arch} in the release")
        })?;
        if *os == OsName::Darwin {
            let stage = self.config.stage();
            std::fs::create_dir_all(&stage).map_err(|e| e.to_string())?;
            let zip = stage.join("update.zip");
            self.download(file, &zip)?;
            return install::unpack_mac(root, &zip, &stage);
        }
        self.pending(file).map_err(|e| e.to_string())
    }

    /// The download in the cache folder, kept over restarts until it is installed.
    fn pending(&self, file: &ReleaseFile) -> Result<PathBuf, String> {
        let dir = self.config.cache.join("pending");
        let info = dir.join("update-info.json");
        let plain = |name: &&str| !matches!(*name, "" | "." | "..") && !name.contains(['\\', ':', '?']);
        let name = file.url.rsplit('/').next().filter(plain).ok_or("the release names no file")?;
        let done = dir.join(name);
        let kept = std::fs::read(&info).ok().and_then(|bytes| serde_json::from_slice::<Pending>(&bytes).ok());
        if kept.is_some_and(|kept| kept.file_name == name && kept.sha512 == file.sha512)
            && hash(&done).is_ok_and(|hash| hash == file.sha512)
        {
            return Ok(done);
        }
        std::fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
        let part = dir.join(format!("temp-{name}"));
        self.download(file, &part)?;
        // The version before it, if it was never installed.
        for old in std::fs::read_dir(&dir).into_iter().flatten().flatten().filter(|old| old.path() != part) {
            let _ = std::fs::remove_file(old.path());
        }
        let finish = || {
            #[cfg(unix)]
            std::fs::set_permissions(&part, std::os::unix::fs::PermissionsExt::from_mode(0o755))?;
            std::fs::rename(&part, &done)?;
            let kept = Pending { file_name: name.to_owned(), sha512: file.sha512.clone(), is_admin_rights_required: false };
            std::fs::write(&info, serde_json::to_vec(&kept)?)
        };
        finish().map_err(|e: std::io::Error| e.to_string())?;
        Ok(done)
    }

    /// Writes the file to `to`, which is gone again when its checksum is wrong.
    fn download(&self, file: &ReleaseFile, to: &Path) -> Result<(), String> {
        let mut from = self.get(&self.url(&file.url))?.into_reader();
        let done = File::create(to).and_then(|mut out| copy_hashed(&mut from, &mut out)).map_err(|e| e.to_string());
        let right = done.and_then(|hash| if hash == file.sha512 { Ok(()) } else { Err("checksum mismatch".to_owned()) });
        if right.is_err() {
            let _ = std::fs::remove_file(to);
        }
        right
    }
}

/// Copies, and says the SHA-512 of it all in base64.
fn copy_hashed(from: &mut impl Read, to: &mut impl Write) -> std::io::Result<String> {
    let (mut hash, mut buf) = (Sha512::new(), vec![0; 64 * 1024]);
    loop {
        match from.read(&mut buf) {
            Ok(0) => return Ok(BASE64_STANDARD.encode(hash.finalize())),
            Ok(n) => {
                hash.update(&buf[..n]);
                to.write_all(&buf[..n])?;
            }
            Err(e) if e.kind() == std::io::ErrorKind::Interrupted => {}
            Err(e) => return Err(e),
        }
    }
}

fn hash(file: &Path) -> std::io::Result<String> {
    copy_hashed(&mut File::open(file)?, &mut std::io::sink())
}
