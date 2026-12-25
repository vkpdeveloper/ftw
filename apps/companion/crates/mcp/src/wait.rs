//! Waiting for a screen, for the person, or for something on the phone.

use std::time::Duration;

use calm_types::Millis;
use calm_types::protocol::Feature;
use serde_json::{Value, json};

use crate::screen::{Screen, render_screen, screen_has};
use crate::text::{Fields, Read, fields, quoted, short, trim};
use crate::turn::{Done, Turn, fail};
use crate::words::{patterns, seconds};

/// How soon `wait` reads the screen again on a phone that can't wait itself; each gap is longer, up to the second.
const STEP: Millis = 400;
const STEP_MAX: Millis = 1_500;
/// One `wait_for` call returns within this, under the time MCP clients give a tool; the agent calls again to keep waiting.
const CALL_MAX: Millis = 50_000;
/// One `agent.wait` on the phone (AgentWait.MAX_MS), and the shortest worth asking for.
const PHONE_MAX: Millis = 25_000;
const PHONE_MIN: Millis = 300;
/// The phone's answer when nothing was handed to the person (AgentWait.NOTHING_HANDED).
const NOTHING_HANDED: &str = "Nothing was handed to the person";
const REASON_MAX: usize = 160;

patterns! {
    PACKAGE = r"^[a-z][0-9a-z_]*(\.[0-9a-z_]+)+$";
}

/// What a `wait_for` waits for, in a few words.
fn wait_what(until: &str, app: &str, text: &str) -> String {
    let some = if app.is_empty() { "an app" } else { app };
    match until {
        "person" => "the person to do their step".into(),
        "installed" => format!("{some} to be installed"),
        "removed" => format!("{some} to be removed"),
        "open" => format!("{app} to be open"),
        "text" => format!("{} on screen", quoted(text)),
        "gone" => format!("{} to leave the screen", quoted(text)),
        _ => "the phone to be unlocked".into(),
    }
}

fn millis(ms: Millis) -> Duration {
    Duration::from_millis(ms.max(0).unsigned_abs())
}

impl Turn<'_> {
    /// `wait`: up to `ms`, or until `until` shows. A phone that waits itself (`agentWait`) watches its own screen and
    /// answers once, so the screen crosses the link once at the end; an older one is read again and again, less often the
    /// longer it takes.
    pub async fn wait(&self, ms: Millis, until: Option<&str>) -> Done<String> {
        let start = self.now();
        let Some(until) = until else {
            self.sleep(millis(ms)).await;
            return Ok(format!("Waited {ms} ms.\n\n{}", render_screen(&*self.read_screen(false).await?, false)));
        };
        let words = quoted(until);
        let found = |screen: &Screen, waited: Millis| {
            let after = if waited >= 50 { format!(" after {waited} ms") } else { String::new() };
            Ok(format!("{words} is on screen{after}.\n\n{}", render_screen(screen, false)))
        };
        let missed = |screen: &Screen| Ok(format!("{words} did not show within {ms} ms.\n\n{}", render_screen(screen, false)));
        if self.has(Feature::AgentWait)
            && let Some(met) = self.wait_on_phone(until, ms).await?
        {
            let waited = self.now() - start;
            let screen = self.read_screen(false).await?;
            // Newer phones match as screen_has does (text, description, hint or id, case and accents ignored); an older
            // one matched only text and descriptions, so either is enough.
            return if met || screen_has(&screen, until) { found(&screen, waited) } else { missed(&screen) };
        }
        let mut step = STEP;
        loop {
            let screen = self.read_screen(false).await?;
            let waited = self.now() - start;
            if screen_has(&screen, until) {
                return found(&screen, waited);
            }
            // The whole budget is used: the last sleep is what is left of it, and a last read follows.
            if waited >= ms {
                return missed(&screen);
            }
            self.sleep(millis(step.min(ms - waited))).await;
            step = STEP_MAX.min(step * 2);
        }
    }

    /// `agent.wait` for `text` on the phone, for up to `ms`: whether it showed, or `None` when this phone can't wait for
    /// text after all.
    async fn wait_on_phone(&self, text: &str, ms: Millis) -> Done<Option<bool>> {
        let params = json!({"until": "text", "text": text, "ms": ms.clamp(PHONE_MIN, PHONE_MAX)});
        match self.agent("agent.wait", fields(params)).await {
            Ok(reply) => Ok(Some(reply.is("met"))),
            Err(error) if error.failure.as_ref().is_some_and(|failure| failure.code == "unsupported") => Ok(None),
            Err(error) => Err(error),
        }
    }

    /// `hand_off`: the person gets the step on the phone, with Done and Cancel.
    pub async fn hand_off(&self, args: &Fields) -> Done<String> {
        let reason = args.text("reason").unwrap_or_default();
        self.check_secret(reason)?;
        let reason = short(reason, REASON_MAX);
        let mut params = json!({"reason": reason});
        if let Some(gone) = args.text("done_when_gone") {
            params["until_gone"] = short(gone, REASON_MAX).into();
        }
        let reply = self.agent("agent.handoff", fields(params)).await?;
        let watch = match reply.text("anchor") {
            Some("field") => "until the field on screen is gone",
            Some("words") => "until those words are gone",
            Some("screen") => "until the screen changes",
            _ => "until they tap Done",
        };
        Ok(format!(
            "The phone is showing the person: {}. Call wait_for with until \"person\"; it waits {watch}, or for Done or Cancel. Leaving the app doesn't count.",
            quoted(&reason)
        ))
    }

    /// `wait_for`: `agent.wait` on the phone in turns of up to `PHONE_MAX`, for up to `CALL_MAX` a call and `timeout_s`
    /// in all.
    pub async fn wait_for(&self, args: &Fields) -> Done<String> {
        let until = args.text("until").unwrap_or_default();
        let app = trim(args.text("app").unwrap_or_default());
        let text = args.text("text").unwrap_or_default();
        if matches!(until, "text" | "gone") && text.is_empty() {
            return fail("Say which text to wait for.");
        }
        if until == "open" && args.text("app").is_none() {
            return fail("Say which app to wait for.");
        }
        let limit = args.get("timeout_s").and_then(Value::as_i64).unwrap_or(300) * 1000;
        let mut params = json!({"until": until});
        if !app.is_empty() {
            params[if PACKAGE.is_match(app) { "pkg" } else { "name" }] = app.into();
        }
        if !text.is_empty() {
            params["text"] = text.into();
        }
        let what = wait_what(until, app, text);
        let key = params.to_string();
        let start = self.now();
        let since = {
            let mut state = self.state();
            let since = state.waiting.as_ref().filter(|(kept, _)| *kept == key).map_or(start, |(_, since)| *since);
            state.waiting = Some((key, since));
            since
        };
        let end = (start + CALL_MAX).min(since + limit);
        loop {
            let ms = PHONE_MAX.min(end - self.now());
            if ms < PHONE_MIN {
                break;
            }
            let mut asked = params.clone();
            asked["ms"] = ms.into();
            let reply = self.agent("agent.wait", fields(asked)).await?;
            if reply.is("met") {
                self.state().waiting = None;
                let said = reply.said("what");
                let after = seconds(self.now() - since);
                return Ok(match reply.text("why") {
                    _ if said == NOTHING_HANDED => "Nothing is waiting on the person. Read the screen and go on.".into(),
                    Some("cancelled") => {
                        format!("The person cancelled the step after {after}. Ask them how they want to go on; don't do it another way.")
                    }
                    Some("changed") => {
                        format!("The screen moved on after {after}: {said}. Read the screen to check the step is done, then go on.")
                    }
                    _ => format!("Done: {}, after {after}. Go on with the task.", if said.is_empty() { &what } else { &said }),
                });
            }
        }
        let total = self.now() - since;
        if total >= limit {
            self.state().waiting = None;
            return Ok(format!(
                "Still not done after {}. Ask the person whether they're on it, then call wait_for again if they are.",
                seconds(total)
            ));
        }
        Ok(format!("Still waiting for {what} ({} so far). Call wait_for again with the same arguments.", seconds(total)))
    }
}
