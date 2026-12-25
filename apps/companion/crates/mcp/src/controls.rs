//! The phone as a whole: its status, small controls, clipboard, apps and installs.

use std::path::{Path, PathBuf};

use calm_mcp_dev::port::SendWatch;
use calm_types::protocol::Feature;
use serde_json::json;

use crate::needs::missing_feature;
use crate::phone::timeout_for;
use crate::text::{Fields, Read, fields, number_text};
use crate::turn::{Done, Turn, fail};
use crate::words::{bytes, plural};

/// Larger than any app an agent is likely to build; the phone refuses more (AgentInstall.MAX_BYTES).
const MAX_APK: u64 = 1024 * 1024 * 1024;

/// What `phone_status` says of each switch.
const GROUPS: [(Feature, &str); 12] = [
    (Feature::Notifications, "notifications"),
    (Feature::Sms, "texts"),
    (Feature::Calls, "calls and contacts"),
    (Feature::Calllog, "call history"),
    (Feature::Phonefiles, "files"),
    (Feature::Photos, "photos"),
    (Feature::Media, "music"),
    (Feature::Device, "Do not disturb and ringing"),
    (Feature::Launcher, "volume"),
    (Feature::Apps, "app list"),
    (Feature::Clipboard, "clipboard"),
    (Feature::Links, "links"),
];

/// Nobody follows an agent's install on this computer: the phone shows it.
struct Unwatched;

impl SendWatch for Unwatched {}

/// `set_volume`'s answer: the level and range, and for a step that changed nothing, why (a phone from before "was" can't
/// say).
fn volume_line(step: f64, data: &Fields) -> Done<String> {
    let (level, min, max) = (data.count("level"), data.count("min"), data.count("max"));
    let line = format!("Volume {} (from {} to {})", number_text(level), number_text(min), number_text(max));
    if step == 0.0 || data.num("was") != Some(level) {
        return Ok(format!("{line}."));
    }
    if step > 0.0 && level >= max {
        return Ok(format!("{line}: already at the top."));
    }
    if step < 0.0 && level <= min {
        return Ok(format!("{line}: already at the bottom."));
    }
    fail(format!("{line}: the phone kept it where it was. Try a level instead."))
}

fn on_off(on: bool) -> &'static str {
    if on { "on" } else { "off" }
}

impl Turn<'_> {
    pub async fn list_apps(&self, query: &str) -> Done<String> {
        let apps = self.apps(true).await?;
        let want = query.to_lowercase();
        let shown: Vec<String> = apps
            .iter()
            .filter(|app| app.label.to_lowercase().contains(&want) || app.pkg.to_lowercase().contains(&want))
            .map(|app| format!("{} ({})", app.label, app.pkg))
            .collect();
        Ok(match shown.len() {
            0 if want.is_empty() => "No apps.".into(),
            0 => format!("No app matches \"{query}\"."),
            count => format!("{count} app{}:\n{}", plural(count), shown.join("\n")),
        })
    }

    pub async fn set_volume(&self, args: &Fields) -> Done<String> {
        let step = args.count("step");
        let params = match args.get("level") {
            Some(level) => json!({"level": level}),
            None if step == 0.0 => return fail("Give level, or step 1 or -1."),
            None => json!({"step": args.get("step")}),
        };
        volume_line(step, &self.request("device.volume", params).await?)
    }

    pub async fn set_dnd(&self, on: bool) -> Done<String> {
        self.request("dnd.set", json!({"on": on})).await?;
        Ok(format!("Do not disturb is {}.", on_off(on)))
    }

    pub async fn unlock(&self) -> Done<String> {
        let woke = self.request("screen.wake", json!({})).await?;
        Ok(match (woke.is("asked"), woke.is("locked")) {
            (false, _) => "The screen is already on and unlocked.",
            (true, false) => "The screen is on.",
            (true, true) => "The screen is on and the phone's unlock step is up. Face unlock may open it; if not, ask the person to unlock it. Never type a PIN or password. Then read the screen.",
        }
        .into())
    }

    pub async fn ring(&self, on: bool) -> Done<String> {
        self.request("find.ring", json!({"on": on})).await?;
        Ok(if on { "Ringing." } else { "Stopped ringing." }.into())
    }

    /// Puts `text` on the phone's clipboard, and has it ride the pointer there.
    pub fn set_clipboard(&self, text: &str) {
        self.phone.send("clip.set", fields(json!({"text": text})));
        self.cue("carry", Some(text));
    }

    /// `install_app`: the APK goes to the phone, whose installer asks the person.
    pub async fn install(&self, raw: &str) -> Done<String> {
        let path = match raw.strip_prefix("~/") {
            Some(rest) => std::env::home_dir().unwrap_or_default().join(rest),
            None => PathBuf::from(raw),
        };
        if !path.is_absolute() {
            return fail("Give the absolute path to the .apk on this computer.");
        }
        if !path.extension().is_some_and(|end| end.eq_ignore_ascii_case("apk")) {
            return fail(
                "Only .apk files can be installed. Build the app first, for example with ./gradlew assembleDebug, and pass the APK it writes.",
            );
        }
        let Some(size) = std::fs::metadata(&path).ok().filter(std::fs::Metadata::is_file).map(|file| file.len()) else {
            return fail(format!("There is no file at {}.", path.display()));
        };
        #[expect(clippy::cast_precision_loss, reason = "a file's size, shown rounded")]
        let shown = bytes(size as f64);
        if size == 0 || size > MAX_APK {
            return fail(format!("That APK is {shown}, which the phone won't take."));
        }
        let name = path.file_name().unwrap_or(Path::new("app.apk").as_os_str()).to_string_lossy();
        let phone = self.phone.name();
        let announce = fields(json!({"name": name, "size": size, "agent": self.agent.name}));
        if !self.phone.send_file("agent.install", announce, &path, &Unwatched).await {
            return fail(format!(
                "{phone} didn't take {name}. Check that AI agents are still on for this computer on the phone and that the phone stayed connected, then try again."
            ));
        }
        Ok(format!(
            "Sent {name} ({shown}) to {phone}. Android's Install screen is up there, and installing is the person's step: ask them to tap Install (the first time, Android may ask them to allow installs from CalmOS). Then call wait_for with until \"person\", which returns once it's installed, and open_app it to test."
        ))
    }

    /// `phone_status`: Android, battery and ringer, and which tools work.
    pub async fn status(&self) -> Done<String> {
        let info = self.start().await?;
        let mut lines = vec![format!("Phone: {}, connected.", self.phone.name())];
        let android = info.android_line();
        if !android.is_empty() {
            lines.push(format!("{android}."));
        }
        if self.has(Feature::Device)
            && let Ok(device) = self.phone.request("device.status", Fields::new(), timeout_for("device.status")).await
        {
            let ringer = device.said("ringer");
            lines.push(format!(
                "Battery {}%{}. Ringer {}. Do not disturb {}.",
                number_text(device.count("battery")),
                if device.is("charging") { ", charging" } else { "" },
                if ringer.is_empty() { "unknown" } else { &ringer },
                on_off(device.is("dnd"))
            ));
        }
        let size = self.state().size.or_else(|| info.size());
        let size = size.map_or_else(String::new, |(w, h)| format!(", {}×{}", number_text(w), number_text(h)));
        lines.push(format!("Screen control: on{size}; screenshots {}.", if info.screenshot { "yes" } else { "no (needs Android 11)" }));
        let direct = if self.has(Feature::AgentDo) { "yes" } else { "need a newer CalmOS on the phone" };
        lines.push(format!("Direct tools (set_timer, web_search, directions, create_note, set_value…): {direct}."));
        let (on, off): (Vec<_>, Vec<_>) = GROUPS.into_iter().partition(|(feature, _)| self.has(*feature));
        if !on.is_empty() {
            lines.push(format!("Also works: {}.", on.into_iter().map(|(_, label)| label).collect::<Vec<_>>().join(", ")));
        }
        if !off.is_empty() {
            let computer = self.deps.host.computer_name();
            lines.push("Off for this computer:".into());
            lines.extend(off.into_iter().map(|(feature, _)| format!("- {}", missing_feature(feature, &computer))));
        }
        Ok(lines.join("\n"))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_volume_step_that_changed_nothing_says_why() {
        let at = |level: i64, was: i64| fields(json!({"level": level, "min": 0, "max": 15, "was": was}));
        for (step, data, said) in [
            (1.0, at(6, 5), "Volume 6 (from 0 to 15)."),
            (0.0, at(6, 6), "Volume 6 (from 0 to 15)."),
            (1.0, at(15, 15), "Volume 15 (from 0 to 15): already at the top."),
            (-1.0, at(0, 0), "Volume 0 (from 0 to 15): already at the bottom."),
            (1.0, fields(json!({"level": 5, "min": 0, "max": 15})), "Volume 5 (from 0 to 15)."),
        ] {
            assert_eq!(volume_line(step, &data).as_deref(), Ok(said));
        }
        assert!(volume_line(1.0, &at(5, 5)).unwrap_err().message.contains("kept it where it was"));
    }
}
