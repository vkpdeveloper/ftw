//! One APK onto one phone with Dev Mode (Settings > Labs on the phone): over the USB cable when the phone is on it,
//! else streamed to the phone, which installs it itself. dev_install and an APK dropped on the phone screen window
//! both use it.

use std::future::Future;
use std::path::Path;
use std::time::Duration;

use calm_types::Millis;
use serde_json::{Value, json};

use crate::port::{Boxed, DevHost, DevPhone, Fields, SendWatch, ToolFail};

pub const CALMOS: &str = "com.vkpdeveloper.ftw";
/// How long one dev.result waits on the phone.
pub const RESULT_WAIT: Duration = Duration::from_secs(20);
/// How long the install may take as a whole.
pub const INSTALL_LIMIT: Duration = Duration::from_secs(5 * 60);
/// How often a wait looks at [`InstallSteps::stopped`].
const STOP_POLL: Duration = Duration::from_millis(200);

pub struct Apk<'a> {
    pub path: &'a Path,
    pub size: u64,
    /// The name the phone keeps for who installed it: the agent's, or "CalmOS" for the person.
    pub agent: &'a str,
    /// Grant the app's runtime permissions as it goes in.
    pub grant: bool,
    /// The person started it on this computer: the phone takes it with no agent session (needs its `devDrop`).
    pub person: bool,
}

/// What an install asks of its caller, and tells it.
pub trait InstallSteps: SendWatch {
    /// One dev.result for `token`, waiting [`RESULT_WAIT`] on the phone.
    fn result<'a>(&'a self, token: &'a str) -> Boxed<'a, Result<Fields, ToolFail>>;
    /// dev.adopt after a cable install: the phone names what went in since then and adds it to its test apps.
    fn adopt(&self, since: Millis) -> Boxed<'_, Result<Fields, ToolFail>>;
    /// The APK is on the phone (or adb is at it), and the install itself is under way.
    fn installing(&self) {}
    /// The person stopped: waiting for adb or the phone's answer ends at once. The install itself may still finish.
    fn stopped(&self) -> bool {
        false
    }
}

/// How an install went, before anyone words it.
#[derive(Clone, Debug, PartialEq)]
pub enum InstallOutcome {
    /// adb said Success, and the phone adopted the app.
    Cable(Fields),
    /// adb couldn't install it; all it said.
    CableFailed(String),
    /// The phone didn't take the APK, or the stream was stopped.
    Unsent,
    /// The phone's final dev.result: installed, failed or person.
    Phone(Fields),
    /// The phone took it but never said it went in.
    Timeout,
    /// [`InstallSteps::stopped`] held while adb or the phone was at it; it may still go in.
    Stopped,
}

/// The last line that says something, cut to 300 characters.
pub fn last_line(text: &str) -> &str {
    let line = text.lines().rev().map(str::trim).find(|line| !line.is_empty()).unwrap_or_default();
    calm_logic::textmatch::utf16_prefix(line, 300)
}

/// Whether `text` has `word` as a word of its own.
pub(crate) fn has_word(text: &str, word: &str) -> bool {
    text.split(|c: char| !(c.is_ascii_alphanumeric() || c == '_')).any(|part| part == word)
}

/// `work`, or `None` as soon as the person stops it.
async fn unless_stopped<T>(work: impl Future<Output = T>, steps: &dyn InstallSteps) -> Option<T> {
    let stop = async {
        while !steps.stopped() {
            tokio::time::sleep(STOP_POLL).await;
        }
    };
    tokio::select! {
        biased;
        () = stop => None,
        done = work => Some(done),
    }
}

/// Puts `apk` onto `phone`: over its cable when there is one, else with a dev.install stream and dev.result.
pub async fn install_on(
    host: &dyn DevHost,
    phone: &dyn DevPhone,
    apk: Apk<'_>,
    steps: &dyn InstallSteps,
) -> Result<InstallOutcome, ToolFail> {
    let began = host.now();
    if let Some(cable) = phone.cable() {
        steps.installing();
        let mut args = vec!["-s", &cable.serial, "install", "-r", "-t"];
        if apk.grant {
            args.push("-g");
        }
        let path = apk.path.to_string_lossy();
        args.extend(["-i", CALMOS, &path]);
        let args = args.into_iter().map(str::to_owned).collect();
        // Spawned, as an install the person stops waiting for goes on by itself.
        let adb = tokio::spawn(host.adb(cable.bin, args, INSTALL_LIMIT));
        let Some(ran) = unless_stopped(adb, steps).await else { return Ok(InstallOutcome::Stopped) };
        let ran = ran.unwrap_or_default();
        let text = format!("{}\n{}", ran.stdout, ran.stderr);
        if !ran.ok || !has_word(&text, "Success") {
            return Ok(InstallOutcome::CableFailed(text));
        }
        return Ok(match unless_stopped(steps.adopt(began - 5_000), steps).await {
            Some(adopted) => InstallOutcome::Cable(adopted?),
            None => InstallOutcome::Stopped,
        });
    }
    let mut token = [0; 8];
    getrandom::fill(&mut token).map_err(|error| ToolFail::new(error.to_string()))?;
    let token: String = token.iter().map(|byte| format!("{byte:02x}")).collect();
    let name = apk.path.file_name().unwrap_or_default().to_string_lossy();
    let mut fields = Fields::from_iter([
        ("name".to_owned(), json!(name)),
        ("size".to_owned(), json!(apk.size)),
        ("agent".to_owned(), json!(apk.agent)),
        ("token".to_owned(), json!(token)),
        ("grant".to_owned(), json!(apk.grant)),
    ]);
    if apk.person {
        fields.insert("person".into(), json!(true));
    }
    if !phone.send_file("dev.install", fields, apk.path, steps).await {
        return Ok(InstallOutcome::Unsent);
    }
    steps.installing();
    while host.now() - began < INSTALL_LIMIT.as_millis() as Millis {
        let Some(reply) = unless_stopped(steps.result(&token), steps).await else { return Ok(InstallOutcome::Stopped) };
        let reply = reply?;
        if matches!(reply.get("state").and_then(Value::as_str), Some("installed" | "failed" | "person")) {
            return Ok(InstallOutcome::Phone(reply));
        }
    }
    Ok(InstallOutcome::Timeout)
}
