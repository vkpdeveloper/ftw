//! `set_timer`'s check: that a countdown of the length asked is really running.

use std::sync::Arc;

use calm_types::Millis;
use serde_json::{Value, json};

use crate::follow::{Before, Checked, words};
use crate::screen::{Node, Screen};
use crate::text::{Fields, Read, fields, round};
use crate::turn::{Done, Extra, Turn};
use crate::words::{countdown_seconds, duration, patterns, time_left, timer_fits};

/// How long `set_timer` looks for its countdown running, pressing Start once if Clock only showed its picker.
const TIMER_WAIT: Millis = 2_500;

patterns! {
    START_BUTTON = "^(start|start timer|resume)$";
    PAUSE_BUTTON = "^(pause|pause timer)$";
    RESET_BUTTON = "^(reset|reset timer|delete|delete timer)$";
    RESUME = "^resume$";
    PAUSED = r"\bpaused\b";
    TIMER = "timer";
}

/// What a clock's notifications say of its timers.
enum Countdown {
    /// The phone can't tell.
    Unknown,
    /// Notifications aren't shared with computers.
    Off,
    /// The timer runs, with its time left when known.
    Running(Option<i64>),
    /// A countdown with a different time left.
    Other {
        paused: bool,
    },
    Paused,
    None,
}

/// The countdown's time left on a clock's screen: the first element whose own words are a duration.
fn shown_countdown(screen: &Screen) -> Option<i64> {
    screen.nodes.iter().flat_map(Node::texts).find_map(countdown_seconds)
}

/// A timer's number wheels, left to right.
fn wheels(screen: &Screen) -> Vec<&Node> {
    let mut wheels: Vec<&Node> = screen.nodes.iter().filter(|node| node.pick && !node.dis).collect();
    wheels.sort_by(|a, b| a.b[0].total_cmp(&b.b[0]));
    wheels
}

fn button<'a>(screen: &'a Screen, named: &regex::Regex) -> Option<&'a Node> {
    screen.nodes.iter().find(|node| !node.dis && named.is_match(words(screen, node)))
}

fn tappable(screen: &Screen, named: &regex::Regex) -> Option<i64> {
    screen.nodes.iter().find(|node| !node.dis && node.click && named.is_match(words(screen, node))).map(|node| node.i)
}

impl Turn<'_> {
    /// The countdown running, from the clock app's own notification (act "timers") or its Pause button. A clock that only
    /// opened its picker has Start pressed once. The line says what was seen, and never "Started" without a sign.
    pub async fn check_timer(&self, before: Before<'_>, what: &str, total: i64) -> Done<Checked> {
        // The app that took the intent: its notifications and screen are where the countdown shows.
        let to =
            before.reply.fields("to").map(|to| (to.said("pkg"), to.said("app"))).filter(|(pkg, _)| !pkg.is_empty() && pkg != "android");
        let mut screen = self.or_read(before.shown.clone()).await?;
        let (pkg, name) = to.unwrap_or_else(|| (screen.pkg.clone(), screen.app.clone()));
        let app = if name.is_empty() { pkg.clone() } else { format!("{name} ({pkg})") };
        let started = |how: String, screen| Ok(Checked { line: format!("Started {what} with {app}; checked: {how}"), screen });
        let start = self.now();
        let mut pressed = false;
        let mut reset = false;
        let mut wrong: Option<i64> = None;
        let status = loop {
            let status = self.timer_status(&pkg, total).await;
            if let Countdown::Running(left) = status {
                let left = left.map_or_else(String::new, |left| format!(", {} left", duration(left)));
                return started(format!("its notification shows it running{left}."), screen);
            }
            if screen.pkg == pkg {
                // A countdown in its notifications of another length may be this one wrong: the screen says.
                let paused = matches!(status, Countdown::Paused | Countdown::Other { paused: true });
                if !paused && button(&screen, &PAUSE_BUTTON).is_some() {
                    // Running, but for how long: a clock may start what its own wheels held and not the length asked.
                    let Some(left) = shown_countdown(&screen) else {
                        return started(
                            "it shows Pause, so it is running, but its time left isn't on screen to check the length.".into(),
                            screen,
                        );
                    };
                    if timer_fits(left, total) {
                        let fixed = wrong.map_or_else(String::new, |wrong| {
                            format!(
                                " (the clock first started {} from its own wheels, so that was reset and the wheels set)",
                                duration(wrong)
                            )
                        });
                        return started(format!("it shows Pause with {} left{fixed}.", time_left(left)), screen);
                    }
                    wrong.get_or_insert(left);
                    if reset {
                        break status;
                    }
                    reset = true;
                    match self.reset_timer(&screen, total).await? {
                        Some(fixed) => screen = fixed,
                        None => break status,
                    }
                    continue;
                }
                if !pressed && button(&screen, &START_BUTTON).is_some_and(|go| go.click) {
                    pressed = true;
                    screen = self.set_wheels(screen, total).await?;
                    if let Some(go) = tappable(&screen, &START_BUTTON) {
                        screen = self.press(go).await?;
                    }
                    continue;
                }
            }
            if self.now() - start >= TIMER_WAIT {
                break status;
            }
            screen = self.look_again().await?;
        };
        let said = before.said();
        if let Some(wrong) = wrong {
            let how = if reset {
                " and resetting it and setting its wheels did not fix it"
            } else {
                ", and its screen has no Reset and hour, minute and second wheels to fix it"
            };
            let line = format!(
                "{said}, but the clock is counting down {}, not {}{how}. Read the screen and set the wheels with set_value before saying it started.",
                time_left(wrong),
                duration(total)
            );
            return Ok(Checked { line, screen });
        }
        let pressed = |words: &'static str| if pressed { words } else { "" };
        let why = match status {
            Countdown::Off => {
                "the clock's notifications aren't shared with computers in CalmOS (Settings > Computers), and the screen shows no Pause"
                    .into()
            }
            Countdown::Other { .. } => format!(
                "the countdown in its notifications has a different time left, so it may be an older timer{}",
                pressed(", even after Start was pressed")
            ),
            Countdown::Paused => "its notification says it is paused".into(),
            Countdown::None | Countdown::Running(_) => {
                format!("no running countdown shows in its notifications{}", pressed(" after Start was pressed"))
            }
            Countdown::Unknown if self.acts("timers") => {
                "CalmOS on the phone has no notification access to see it, and the screen shows no Pause".into()
            }
            Countdown::Unknown => "CalmOS on the phone is too old to report timers, and the screen shows no Pause".into(),
        };
        Ok(Checked { line: format!("{said}, but it isn't confirmed running: {why}. Read the screen before saying it started."), screen })
    }

    /// A clock that started its own wheels' time and not `total` (OnePlus Clock takes the intent but keeps its wheels):
    /// paused, reset, its wheels set and Start pressed. `None` when its screen has no Reset or no wheels to set.
    async fn reset_timer(&self, screen: &Arc<Screen>, total: i64) -> Done<Option<Arc<Screen>>> {
        if tappable(screen, &RESET_BUTTON).is_none() {
            return Ok(None);
        }
        let mut screen = screen.clone();
        if let Some(pause) = tappable(&screen, &PAUSE_BUTTON) {
            screen = self.press(pause).await?;
        }
        let Some(reset) = tappable(&screen, &RESET_BUTTON) else { return Ok(None) };
        screen = self.press(reset).await?;
        if wheels(&screen).len() != 3 {
            return Ok(None);
        }
        screen = self.set_wheels(screen, total).await?;
        let Some(start) = tappable(&screen, &START_BUTTON) else { return Ok(None) };
        self.press(start).await.map(Some)
    }

    /// A timer's hour, minute and second wheels, when `screen` shows exactly those three, set to `total`: only the ones
    /// that differ.
    async fn set_wheels(&self, mut screen: Arc<Screen>, total: i64) -> Done<Arc<Screen>> {
        let wheels: Vec<(i64, Option<f64>)> = wheels(&screen).iter().map(|wheel| (wheel.i, wheel.rng.map(|rng| rng[2]))).collect();
        if wheels.len() != 3 {
            return Ok(screen);
        }
        for ((i, now), want) in wheels.into_iter().zip([total / 3600, total % 3600 / 60, total % 60]) {
            if now == Some(want as f64) {
                continue;
            }
            let plan = self.plan_set(&fields(json!({"element": i, "value": format!("{want:02}")})))?;
            screen = self.or_read(self.act(&plan, true, Extra::None).await?.shown).await?;
        }
        Ok(screen)
    }

    /// What `pkg`'s notifications say of its timers (`agent.timers`).
    async fn timer_status(&self, pkg: &str, total: i64) -> Countdown {
        if pkg.is_empty() || !self.acts("timers") {
            return Countdown::Unknown;
        }
        let Ok(reply) = self.agent("agent.timers", fields(json!({"pkg": pkg}))).await else { return Countdown::Unknown };
        if reply.is("off") {
            return Countdown::Off;
        }
        if !reply.is("access") {
            return Countdown::Unknown;
        }
        let now = Some(reply.count("now")).filter(|now| *now != 0.0).unwrap_or(self.now() as f64);
        let (mut running, mut paused, mut other) = (false, false, false);
        for timer in reply.items("timers") {
            let words = [timer.said("title"), timer.said("text"), timer.said("sub")].join(" · ");
            let has = |named: &regex::Regex| buttons(timer).any(|label| named.is_match(label));
            if !timer.is("countdown") && !TIMER.is_match(&format!("{words} {}", timer.said("channel"))) {
                continue;
            }
            if has(&RESUME) || PAUSED.is_match(&words) {
                paused = true;
                continue;
            }
            let counts = timer.is("chrono") && timer.is("countdown");
            let left = if counts { round((timer.count("when") - now) / 1000.0) } else { 0 };
            if left > 0 {
                // Only a countdown with about the time asked left is this timer: an older one may be running too.
                if timer_fits(left, total) {
                    return Countdown::Running(Some(left));
                }
                other = true;
                continue;
            }
            // Running, with no time to match it by: it counts only when no other countdown or paused timer is there.
            running |= timer.is("ongoing") || has(&PAUSE_BUTTON);
        }
        match (other, paused, running) {
            (true, ..) => Countdown::Other { paused },
            (_, true, _) => Countdown::Paused,
            (_, _, true) => Countdown::Running(None),
            _ => Countdown::None,
        }
    }
}

fn buttons(timer: &Fields) -> impl Iterator<Item = &str> {
    timer.get("buttons").and_then(Value::as_array).into_iter().flatten().filter_map(Value::as_str)
}
