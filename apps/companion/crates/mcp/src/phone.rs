//! One paired phone as the tools use it, which one a call goes to, and what its refusals mean to an agent.

use std::collections::HashSet;
use std::path::Path;
use std::sync::LazyLock;
use std::time::Duration;

use calm_core::peer::{Peer, RequestOptions};
use calm_mcp_dev::port::{Boxed, Cable, DevPhone, SendWatch, ToolFail};
use calm_types::bridge::{PathKind, Refused};
use calm_types::protocol::Feature;
use regex::Regex;
use serde_json::Value;
use tokio::fs::File;

use crate::text::{Fields, Read, squash, trim};
use crate::words::regex;

/// Names one connection: a new connection means a new agent session on the phone.
pub type Session = [u8; 32];

/// A paired phone. Most of it is [`DevPhone`]; [`PeerPhone`] is the real one.
pub trait Phone: DevPhone {
    fn session(&self) -> Session;
    fn connected(&self) -> bool;
    /// One request, answered with the reply's fields. It goes out at the call, before the first poll.
    fn request(&self, t: &'static str, params: Fields, timeout: Duration) -> Boxed<'static, Result<Fields, Refused>>;
    /// One message with no answer, such as `notif.dismiss` or `clip.set`.
    fn send(&self, t: &'static str, fields: Fields);
}

/// A paired phone over its connection. The host makes one each time it is asked for its phones; keep none.
pub struct PeerPhone {
    pub id: String,
    pub name: String,
    /// Its connection, while it has one.
    pub peer: Option<Peer>,
    /// How it is connected now, or was last.
    pub path: Option<PathKind>,
    /// What its hello listed for this computer.
    pub features: HashSet<Feature>,
    /// This computer's adb and its serial, while it is on the USB cable with debugging allowed.
    pub cable: Option<Cable>,
}

impl DevPhone for PeerPhone {
    fn id(&self) -> String {
        if self.id.is_empty() { self.name.clone() } else { self.id.clone() }
    }

    fn name(&self) -> String {
        self.name.clone()
    }

    fn path(&self) -> Option<PathKind> {
        self.path
    }

    fn has(&self, feature: Feature) -> bool {
        self.features.contains(&feature)
    }

    fn cable(&self) -> Option<Cable> {
        self.cable.clone()
    }

    fn send_file<'a>(&'a self, t: &'static str, mut fields: Fields, path: &'a Path, watch: &'a dyn SendWatch) -> Boxed<'a, bool> {
        Box::pin(async move {
            let Some(peer) = &self.peer else { return false };
            let Ok(file) = File::open(path).await else { return false };
            let stream = peer.alloc_stream();
            watch.stream(stream);
            fields.insert("stream".into(), stream.into());
            let sending = peer.send_stream(stream, file, |sent| watch.sent(sent));
            peer.send(t, fields);
            sending.await.unwrap_or(false)
        })
    }
}

impl Phone for PeerPhone {
    fn session(&self) -> Session {
        self.peer.as_ref().map_or([0; 32], |peer| *peer.handshake_hash())
    }

    fn connected(&self) -> bool {
        self.peer.is_some()
    }

    fn request(&self, t: &'static str, params: Fields, timeout: Duration) -> Boxed<'static, Result<Fields, Refused>> {
        let asked = self.peer.as_ref().map(|peer| peer.request(t, params, RequestOptions::timeout(timeout)));
        Box::pin(async move {
            let Some(asked) = asked else { return Err(Refused { code: "failed".into(), msg: "Phone is not connected".into() }) };
            let mut answer = asked.await?.fields;
            answer.shift_remove("re");
            Ok(answer)
        })
    }

    fn send(&self, t: &'static str, fields: Fields) {
        if let Some(peer) = &self.peer {
            peer.send(t, fields);
        }
    }
}

fn path_words(path: PathKind) -> &'static str {
    match path {
        PathKind::Lan => "Wi-Fi",
        PathKind::Tailscale => "Tailscale",
        PathKind::Usb => "USB",
        PathKind::Relay => "the relay",
    }
}

/// One phone as `list_phones` and the "which phone" answer show it.
pub(crate) fn phone_line(phone: &dyn Phone, picked: bool) -> String {
    let how = match phone.path() {
        _ if !phone.connected() => "not connected".to_owned(),
        Some(path) => format!("connected over {}", path_words(path)),
        None => "connected".to_owned(),
    };
    let agents = if phone.connected() && !phone.has(Feature::Agent) { ", AI agents off" } else { "" };
    format!("- {} ({how}{agents}){}", phone.name(), if picked { ", in use" } else { "" })
}

pub(crate) const NOT_CONNECTED: &str = "Your phone isn't connected to CalmOS on this computer";

/// Which phone a call goes to: the one asked for, else the one this agent used, else the only one connected.
pub(crate) fn pick_phone<P: AsRef<dyn Phone>>(phones: &[P], asked: &str, last: Option<&str>) -> Result<usize, String> {
    let lines = |some: &[usize]| some.iter().map(|k| phone_line(phones[*k].as_ref(), false)).collect::<Vec<_>>().join("\n");
    let which = |test: &dyn Fn(&dyn Phone) -> bool| -> Vec<usize> { (0..phones.len()).filter(|k| test(phones[*k].as_ref())).collect() };
    let all = which(&|_| true);
    let asked = trim(asked);
    if !asked.is_empty() {
        let want = asked.to_lowercase();
        let mut found = which(&|phone| phone.id().to_lowercase() == want || phone.name().to_lowercase() == want);
        if found.is_empty() {
            found = which(&|phone| phone.name().to_lowercase().contains(&want));
        }
        return match found[..] {
            [one] => Ok(one),
            [] if phones.is_empty() => Err(format!("{NOT_CONNECTED}.")),
            [] => Err(format!("No phone called \"{asked}\". Phones on this computer:\n{}", lines(&all))),
            _ => Err(format!("More than one phone matches \"{asked}\". Use its full name:\n{}", lines(&all))),
        };
    }
    if let Some(kept) = last.and_then(|last| phones.iter().position(|phone| phone.as_ref().id() == last)) {
        return Ok(kept);
    }
    let connected = which(&|phone| phone.connected());
    match (&connected[..], &all[..]) {
        ([one], _) | ([], [one]) => Ok(*one),
        ([], _) => {
            Err(format!("{NOT_CONNECTED}. Ask the person to open CalmOS on the phone and check it shows as connected on this computer."))
        }
        _ => Err(format!(
            "{} phones are connected to CalmOS on this computer. Ask the person which one to use, then call again with device set to its name:\n{}",
            connected.len(),
            lines(&connected)
        )),
    }
}

/// `agent.start`'s answer.
#[derive(Clone, Debug, Default, PartialEq)]
pub(crate) struct StartInfo {
    pub w: f64,
    pub h: f64,
    sdk: f64,
    pub screenshot: bool,
    /// Android's version name ("16"), the security patch date, the maker, model and build; empty on phones that don't say.
    release: String,
    patch: String,
    maker: String,
    model: String,
    build: String,
    /// What this phone's agent requests also take: "into" (type into a field found by its words), "was" (an element
    /// found again by its words once the screen changed), "fresh" (open an app anew), "timers" (a clock app's notifications).
    pub acts: Vec<String>,
}

impl StartInfo {
    pub fn parse(data: &Fields) -> Self {
        let said = |key| calm_logic::textmatch::utf16_prefix(&squash(data.text(key).unwrap_or_default()), 100).to_owned();
        let acts = data.get("acts").and_then(Value::as_array).into_iter().flatten().filter_map(Value::as_str);
        Self {
            w: data.count("w"),
            h: data.count("h"),
            sdk: data.count("sdk"),
            screenshot: data.flag("screenshot") != Some(false),
            release: said("release"),
            patch: said("patch"),
            maker: said("maker"),
            model: said("model"),
            build: said("build"),
            acts: acts.take(20).map(str::to_owned).collect(),
        }
    }

    pub fn size(&self) -> Option<(f64, f64)> {
        (self.w > 0.0 && self.h > 0.0).then_some((self.w, self.h))
    }

    /// "Android 16 (API 36), security patch 2026-11-01, OnePlus CPH2xxx, build X", as far as the phone said.
    pub fn android_line(&self) -> String {
        let version = match (self.release.as_str(), self.sdk > 0.0) {
            ("", true) => format!("Android API {}", self.sdk),
            ("", false) => String::new(),
            (release, true) => format!("Android {release} (API {})", self.sdk),
            (release, false) => format!("Android {release}"),
        };
        let mut letters = self.maker.chars();
        let maker = letters.next().map_or_else(String::new, |first| first.to_uppercase().chain(letters).collect());
        let model = if maker.is_empty() || self.model.to_lowercase().starts_with(&maker.to_lowercase()) {
            self.model.clone()
        } else {
            trim(&format!("{maker} {}", self.model)).to_owned()
        };
        let after = |words: &str, said: &str| if said.is_empty() { String::new() } else { format!("{words} {said}") };
        let parts = [version, after("security patch", &self.patch), model, after("build", &self.build)];
        parts.into_iter().filter(|part| !part.is_empty()).collect::<Vec<_>>().join(", ")
    }
}

/// Timeouts by request: approvals on the phone wait up to 60 s; several steps may each settle or wait, and one may need
/// an approval.
pub(crate) fn timeout_for(t: &str) -> Duration {
    Duration::from_secs(match t {
        "agent.batch" => 240,
        "agent.act" | "agent.open" | "agent.ask" | "agent.start" => 75,
        "agent.screen" | "agent.screenshot" => 15,
        // The phone holds agent.wait up to 25 s (AgentWait.MAX_MS).
        "agent.wait" => 35,
        // The phone answers once its pointer has drawn the marks: up to about 30 s for 12.
        "agent.draw" => 45,
        // The phone plays a pointer test's motions for up to about 60 s.
        "agent.pointer_test" => 90,
        "dev.result" => 30,
        "dev.shell" => 70,
        // A switch reads and sets through the lane, and Restore may put back several, one command at a time.
        "dev.switch" => 150,
        // Opening an app on the test display, or showing a background run's app, waits for it up to 30 s on the phone.
        "dev.display" | "agent.hidden" => 50,
        _ => 20,
    })
}

pub(crate) const NO_SESSION: &str = "No agent session";
/// How the phone's answer starts when it ended this agent's background run (BackgroundRules.GONE).
pub(crate) const BACKGROUND_GONE: &str = "This agent's background run has ended";
/// The start of the phone's answer when a step is the person's to do (LinkAgent.PERSON_STEP).
pub(crate) const PERSON_STEP: &str = "This step is for the person to do on the phone";

fn is_card(digits: &[(u32, bool)]) -> bool {
    let same = digits.iter().all(|(d, _)| *d == digits[0].0);
    let luhn = digits.iter().rev().enumerate().map(|(i, (d, _))| match d * 2 {
        _ if i % 2 == 0 => *d,
        twice @ 10.. => twice - 9,
        twice => twice,
    });
    !same && luhn.sum::<u32>() % 10 == 0
}

/// Whether text holds a payment card number: 13 to 19 digits, maybe split by single spaces or dashes, that pass the
/// Luhn check.
pub(crate) fn has_card_number(text: &str) -> bool {
    static DIGITS: LazyLock<Regex> = LazyLock::new(|| regex("[0-9](?:[ -]?[0-9])*"));
    DIGITS.find_iter(text).any(|run| {
        // Each digit, and whether a group of them starts there: a card number is whole groups.
        let mut split = true;
        let digits: Vec<(u32, bool)> = run
            .as_str()
            .chars()
            .filter_map(|c| match c.to_digit(10) {
                Some(d) => Some((d, std::mem::take(&mut split))),
                None => {
                    split = true;
                    None
                }
            })
            .collect();
        let edge = |at: usize| digits.get(at).is_none_or(|(_, starts)| *starts);
        let mut at = 0;
        while at < digits.len() {
            let end = (at + 13..=(at + 19).min(digits.len())).rev().find(|end| edge(at) && edge(*end));
            if end.is_some_and(|end| is_card(&digits[at..end])) {
                return true;
            }
            at = end.unwrap_or(at + 1);
        }
        false
    })
}

/// What to tell an agent after the phone said no or failed: the phone's own words, then what to do next where that is clear.
pub(crate) fn explain(failure: &Refused) -> String {
    static NEXT: LazyLock<Vec<(Regex, &str)>> = LazyLock::new(|| {
        [
            ("not allowed on the phone", "The person said no or didn't answer within a minute. Don't try it again unless they ask, and don't look for another way to do it."),
            ("payment and banking", "These apps stay off-limits to agents. Tell the person if the task needs one; they can do that part themselves."),
            ("locked on the phone", "App lock keeps this app off-limits. Tell the person if the task needs it."),
            ("unlock the phone", "Ask the person to unlock their phone, then try again."),
            ("screen first", "Ask the person to turn on their phone's screen, then try again."),
            ("stopped on the phone", "The person stopped you. Steps before the Stop may have happened. Stop this task here: don't retry it or look for another way, and tell the person in one line where you stopped. When they ask you to go on, read the screen first and carry on from there; your next call starts again on its own, without asking them."),
            ("control from computers", "Ask the person to turn it on in Settings > Computers on the phone."),
            ("tap a text field first", "Pass element: the text field's number from the latest screen."),
            ("no element matches", "Use an element number from the latest screen, or scroll if it may be further down."),
            ("did not answer|didn't answer", "The phone didn't answer in time. It may be busy or the connection dropped. Try again in a moment."),
            ("not connected", "Ask the person to check the phone is connected in CalmOS on this computer."),
            ("turned off for this computer", "Ask the person to turn it on for this computer in Settings > Computers on the phone."),
        ]
        .map(|(pattern, next)| (regex(pattern), next))
        .into()
    });
    let words = failure.msg.trim_end_matches(|c| c == '.' || crate::text::is_space(c));
    let next = if failure.msg.starts_with(PERSON_STEP) {
        "It wasn't done, and the phone is showing the person what to do. Tell them in one line what's left for them, then call wait_for with until \"person\": it returns once they have done it, and you go on. Don't look for another way to do it."
    } else if let Some((_, next)) = NEXT.iter().find(|(pattern, _)| pattern.is_match(&failure.msg)) {
        next
    } else if failure.code == "not_found" {
        "It may have gone or changed. Read it again and use what is there now."
    } else {
        return format!("{words}.");
    };
    format!("{words}. {next}")
}

/// The phone's refusal as the tool's error.
pub(crate) fn failed(mut failure: Refused) -> ToolFail {
    if failure.msg.is_empty() {
        failure.msg = "Something went wrong on the phone".into();
    }
    ToolFail { message: explain(&failure), failure: Some(failure) }
}
