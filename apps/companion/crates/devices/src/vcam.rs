//! The phone camera as a camera that meeting apps can pick. Only Linux can do this without a signed
//! driver: a v4l2loopback device, fed by ffmpeg. CalmOS never loads the module or installs anything;
//! it shows the command instead.

pub mod feed;

use std::ffi::OsString;
use std::path::PathBuf;
use std::process::Stdio;
use std::time::Duration;

use calm_types::bridge::{Check, OsName, VirtualCameraStatus};

/// The label CalmOS suggests for its loopback device, so it can find it again.
pub const LOOPBACK_LABEL: &str = "CalmOS phone camera";
pub const SETUP_COMMAND: &str = r#"sudo modprobe v4l2loopback devices=1 video_nr=10 card_label="CalmOS phone camera" exclusive_caps=1"#;

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct LoopbackDevice {
    /// /dev/videoN
    pub path: PathBuf,
    pub name: String,
}

impl LoopbackDevice {
    fn writable(&self) -> bool {
        std::fs::OpenOptions::new().write(true).open(&self.path).is_ok()
    }
}

/// CalmOS's own device first, then any other loopback.
pub fn pick_loopback(devices: &[LoopbackDevice]) -> Option<&LoopbackDevice> {
    let named = |test: fn(&str) -> bool| devices.iter().find(|d| test(&d.name));
    named(|name| name == LOOPBACK_LABEL).or_else(|| named(|name| name.to_lowercase().contains("calmos"))).or(devices.first())
}

/// The virtual camera of this computer, where it has one.
#[derive(Clone, Debug)]
pub struct VirtualCamera {
    os: OsName,
    sys: PathBuf,
    dev: PathBuf,
    /// ffmpeg, and arguments that go before the rest.
    pub(crate) ffmpeg: Vec<OsString>,
}

impl VirtualCamera {
    pub fn new(os: OsName) -> Self {
        Self { os, sys: "/sys/class/video4linux".into(), dev: "/dev".into(), ffmpeg: vec!["ffmpeg".into()] }
    }

    /// Virtual video devices; v4l2loopback ones live under /devices/virtual, real cameras under a bus.
    fn loopbacks(&self) -> Vec<LoopbackDevice> {
        let number = |name: &str| name.strip_prefix("video").and_then(|n| n.parse::<u32>().ok());
        let entries = std::fs::read_dir(&self.sys).into_iter().flatten().flatten();
        let mut found: Vec<(u32, String)> = entries
            .filter_map(|entry| {
                let name = entry.file_name().into_string().ok()?;
                let real = std::fs::canonicalize(entry.path()).ok()?;
                real.components().any(|part| part.as_os_str() == "virtual").then_some((number(&name)?, name))
            })
            .collect();
        found.sort();
        let device = |(_, entry): (u32, String)| LoopbackDevice {
            // A device without a name is still usable.
            name: std::fs::read_to_string(self.sys.join(&entry).join("name")).unwrap_or_default().trim().to_owned(),
            path: self.dev.join(entry),
        };
        found.into_iter().map(device).collect()
    }

    /// Where the feed goes, or `None` when it can't run here.
    pub(crate) fn target(&self) -> Option<PathBuf> {
        if self.os != OsName::Linux {
            return None;
        }
        pick_loopback(&self.loopbacks()).filter(|device| device.writable()).map(|device| device.path.clone())
    }

    async fn has_ffmpeg(&self) -> bool {
        let mut command = tokio::process::Command::new(&self.ffmpeg[0]);
        command.args(&self.ffmpeg[1..]).args(["-hide_banner", "-version"]);
        command.stdin(Stdio::null()).stdout(Stdio::null()).stderr(Stdio::null()).kill_on_drop(true);
        matches!(tokio::time::timeout(Duration::from_secs(5), command.status()).await, Ok(Ok(status)) if status.success())
    }

    pub async fn status(&self) -> VirtualCameraStatus {
        let unsupported = |why: &str| VirtualCameraStatus {
            supported: false,
            ready: false,
            reason: Some(format!("{why} You can still share the Phone camera window in a meeting.")),
            device: None,
            setup: None,
            checks: Vec::new(),
        };
        match self.os {
            OsName::Darwin => {
                return unsupported("macOS only lets a signed camera extension add a camera, so meeting apps can't pick the phone yet.");
            }
            OsName::Win32 => {
                return unsupported("Windows needs a signed virtual camera for this, so meeting apps can't pick the phone yet.");
            }
            OsName::Linux => {}
        }
        let ffmpeg = self.has_ffmpeg().await;
        let devices = self.loopbacks();
        let device = pick_loopback(&devices);
        let can_write = device.is_some_and(LoopbackDevice::writable);
        let check = |label: &str, ok, detail: Option<String>| Check { label: label.to_owned(), ok, detail };
        let path = |device: &LoopbackDevice| device.path.display().to_string();
        let loopback = match device {
            Some(d) => format!("{} ({})", if d.name.is_empty() { "Unnamed" } else { &d.name }, path(d)),
            None => "Install v4l2loopback, then load it with the command below.".to_owned(),
        };
        let writes = device.map(|d| {
            let how = format!("Add yourself to the video group, or allow writing to {}.", path(d));
            check("Can write to it", can_write, (!can_write).then_some(how))
        });
        VirtualCameraStatus {
            supported: true,
            ready: ffmpeg && can_write,
            reason: None,
            device: device.map(|d| if d.name.is_empty() { path(d) } else { d.name.clone() }),
            setup: device.is_none().then(|| SETUP_COMMAND.to_owned()),
            checks: [
                check("ffmpeg", ffmpeg, (!ffmpeg).then(|| "Install ffmpeg with your package manager.".to_owned())),
                check("Loopback camera", device.is_some(), Some(loopback)),
            ]
            .into_iter()
            .chain(writes)
            .collect(),
        }
    }

    /// A computer with one real camera and two loopback ones, whose ffmpeg is a shell script.
    #[cfg(test)]
    pub(crate) fn fake(dir: &std::path::Path, script: &str) -> Self {
        for (entry, under, name) in [
            ("video0", "pci0000/usb1", "Integrated Camera"),
            ("video12", "virtual", "Other loopback"),
            ("video10", "virtual", LOOPBACK_LABEL),
        ] {
            let real = dir.join("devices").join(under).join("video4linux").join(entry);
            std::fs::create_dir_all(&real).unwrap();
            std::fs::create_dir_all(dir.join("class")).unwrap();
            std::fs::create_dir_all(dir.join("dev")).unwrap();
            std::fs::write(real.join("name"), format!("{name}\n")).unwrap();
            std::fs::write(dir.join("dev").join(entry), "").unwrap();
            #[cfg(unix)]
            std::os::unix::fs::symlink(&real, dir.join("class").join(entry)).unwrap();
        }
        let ffmpeg = dir.join("ffmpeg.sh");
        std::fs::write(&ffmpeg, format!("root=\"{}\"\n{script}\n", dir.display())).unwrap();
        Self { os: OsName::Linux, sys: dir.join("class"), dev: dir.join("dev"), ffmpeg: vec!["/bin/sh".into(), ffmpeg.into()] }
    }
}

#[cfg(all(test, unix))]
mod tests {
    use super::*;
    use crate::testing::Scratch;

    fn device(path: &str, name: &str) -> LoopbackDevice {
        LoopbackDevice { path: path.into(), name: name.into() }
    }

    #[test]
    fn only_virtual_devices_count_in_number_order_and_calmos_wins() {
        let dir = Scratch::new();
        let found = VirtualCamera::fake(&dir, "").loopbacks();
        let names: Vec<_> = found.iter().map(|d| (d.path.file_name().unwrap().to_str().unwrap(), d.name.as_str())).collect();
        assert_eq!(names, [("video10", LOOPBACK_LABEL), ("video12", "Other loopback")]);

        let obs = device("/dev/video3", "OBS Virtual Camera");
        let ours = device("/dev/video10", LOOPBACK_LABEL);
        assert_eq!(pick_loopback(&[obs.clone(), ours.clone()]), Some(&ours));
        assert_eq!(pick_loopback(std::slice::from_ref(&obs)), Some(&obs));
        assert_eq!(pick_loopback(&[]), None);
    }

    #[tokio::test]
    async fn status_says_what_is_missing() {
        let dir = Scratch::new();
        let camera = VirtualCamera::fake(&dir, "exit 0");
        let status = camera.status().await;
        assert!(status.ready && status.setup.is_none() && status.checks.len() == 3);
        assert_eq!(status.device.as_deref(), Some(LOOPBACK_LABEL));

        let none = VirtualCamera { sys: dir.join("nowhere"), ffmpeg: vec![dir.join("no-ffmpeg").into()], ..camera };
        let status = none.status().await;
        assert!(!status.ready && status.checks.iter().all(|c| !c.ok));
        assert_eq!(status.setup.as_deref(), Some(SETUP_COMMAND));
        assert!(!VirtualCamera::new(OsName::Win32).status().await.supported);
    }
}
