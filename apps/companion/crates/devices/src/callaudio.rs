//! Linux only: PipeWire's Bluetooth stack can play the hands-free (headset) role, so the phone
//! sends call audio to this computer like to earbuds. Not tested on hardware; it needs a Bluetooth
//! adapter and a phone to pair.

use std::path::PathBuf;

use calm_types::bridge::{CallAudioStatus, Check, OsName};

use crate::computer::Computer;

const NEW_CONFIG: &str = r#"# Written by CalmOS: lets this computer act as a hands-free headset for a phone.
monitor.bluez.properties = {
  bluez5.roles = [ a2dp_sink a2dp_source bap_sink bap_source hsp_hs hsp_ag hfp_hf hfp_ag ]
  bluez5.hfphsp-backend = "native"
}
"#;

const OLD_CONFIG: &str = r#"-- Written by CalmOS: lets this computer act as a hands-free headset for a phone.
bluez_monitor.properties["bluez5.headset-roles"] = "[ hsp_hs hsp_ag hfp_hf hfp_ag ]"
bluez_monitor.properties["bluez5.hfphsp-backend"] = "native"
"#;

pub struct CallAudio {
    computer: Computer,
    /// The person's config folder: `$XDG_CONFIG_HOME`, or `~/.config`.
    config: PathBuf,
}

impl CallAudio {
    pub fn new(computer: Computer, config: PathBuf) -> Self {
        Self { computer, config: config.join("wireplumber") }
    }

    fn new_config(&self) -> PathBuf {
        self.config.join("wireplumber.conf.d/51-calmos-hfp.conf")
    }

    fn old_config(&self) -> PathBuf {
        self.config.join("bluetooth.lua.d/51-calmos-hfp.lua")
    }

    /// Like `0.5.2`, from the first thing in what it prints that looks like one.
    async fn wireplumber_version(&self) -> Option<String> {
        let said = self.computer.run("wireplumber", &["--version"]).await.ok()?;
        let mut words = said.split(|c: char| !(c.is_ascii_digit() || c == '.'));
        words.find(|word| word.split('.').count() >= 3 && word.split('.').all(|part| !part.is_empty())).map(str::to_owned)
    }

    pub async fn status(&self) -> CallAudioStatus {
        let unsupported =
            |reason: &str| CallAudioStatus { supported: false, reason: Some(reason.to_owned()), checks: Vec::new(), configured: false };
        match self.computer.os {
            OsName::Darwin => return unsupported("macOS cannot act as a Bluetooth headset for a phone, so calls stay on the phone."),
            OsName::Win32 => {
                return unsupported("Windows has no public way for apps to act as a headset for a phone yet, so calls stay on the phone.");
            }
            OsName::Linux => {}
        }
        let (pactl, wireplumber, bluetooth) =
            tokio::join!(self.computer.run("pactl", &["info"]), self.wireplumber_version(), self.computer.run("bluetoothctl", &["show"]),);
        let pipewire = pactl.is_ok_and(|info| info.to_ascii_lowercase().contains("pipewire"));
        let bluetooth = bluetooth.unwrap_or_default();
        let adapter = bluetooth.contains("Controller");
        let configured = self.new_config().exists() || self.old_config().exists();
        let check = |label: &str, ok, detail: Option<&str>| Check { label: label.to_owned(), ok, detail: detail.map(str::to_owned) };
        let adapter_says = match (adapter, bluetooth.contains("Powered: yes")) {
            (false, _) => "No adapter found.",
            (true, true) => "On",
            (true, false) => "Turn Bluetooth on.",
        };
        CallAudioStatus {
            supported: true,
            reason: None,
            configured,
            checks: vec![
                check("PipeWire sound", pipewire, (!pipewire).then_some("This needs PipeWire with its Pulse layer.")),
                check("WirePlumber", wireplumber.is_some(), Some(wireplumber.as_deref().unwrap_or("Not found."))),
                check("Bluetooth adapter", adapter, Some(adapter_says)),
                check("Headset role turned on", configured, None),
            ],
        }
    }

    /// Writes the WirePlumber config for the hands-free role and restarts WirePlumber (user session only).
    pub async fn setup(&self) -> CallAudioStatus {
        if self.computer.os == OsName::Linux {
            let old = self.wireplumber_version().await.is_some_and(|version| version.starts_with("0.4"));
            let (file, text) = if old { (self.old_config(), OLD_CONFIG) } else { (self.new_config(), NEW_CONFIG) };
            let written = file.parent().map_or(Ok(()), std::fs::create_dir_all).and_then(|()| std::fs::write(&file, text));
            // The status below says it is not set up when it could not be written.
            if written.is_ok() {
                let _ = self.computer.run("systemctl", &["--user", "restart", "wireplumber"]).await;
            }
        }
        self.status().await
    }
}

// The tools are shell scripts here.
#[cfg(all(test, unix))]
mod tests {
    use super::*;
    use crate::testing::Scratch;

    #[tokio::test]
    async fn setup_writes_the_config_for_the_wireplumber_here() {
        for (version, file) in
            [("0.5.2", "wireplumber/wireplumber.conf.d/51-calmos-hfp.conf"), ("0.4.17", "wireplumber/bluetooth.lua.d/51-calmos-hfp.lua")]
        {
            let dir = Scratch::new();
            dir.tool("pactl", "echo 'Server Name: PulseAudio (on PipeWire 1.0.5)'");
            dir.tool("wireplumber", &format!("echo 'wireplumber'; echo 'Compiled with libwireplumber {version}'"));
            dir.tool("bluetoothctl", "echo 'Controller 00:11 [default]'; echo 'Powered: no'");
            dir.tool("systemctl", "");
            let audio = CallAudio::new(Computer::fake(OsName::Linux, &dir), dir.to_path_buf());
            assert!(!audio.status().await.configured);
            let status = audio.setup().await;
            assert!(status.configured && dir.join(file).exists());
            assert!(dir.log().contains(&"systemctl --user restart wireplumber".to_owned()));
            let details: Vec<_> = status.checks.iter().map(|c| (c.ok, c.detail.as_deref())).collect();
            assert_eq!(details, [(true, None), (true, Some(version)), (true, Some("Turn Bluetooth on.")), (true, None)]);
        }
    }
}
