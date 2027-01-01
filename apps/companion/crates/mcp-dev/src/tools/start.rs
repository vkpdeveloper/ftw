//! dev_start: watches an app for crashes, starts recording, and opens it on a test display or the phone's own screen.

use serde::Deserialize;
use serde_json::json;

use super::logs::SHELL_LIMIT;
use super::status::{DevStatus, Display, UnderWay, is_true, route_word, same_app_text, text, wait_text, whole};
use super::{Answer, Session, fields, package_name, say};
use crate::apk::last_line;
use crate::film::RecordMode;
use crate::port::{Fields, ToolFail};
use crate::report::Verdict;
use crate::runs::{NewRun, RUN_IDLE_MS};

/// Where a run's app shows: the test display, the phone's own screen, or whichever the phone can do.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "lowercase")]
pub(super) enum DisplayChoice {
    #[default]
    Auto,
    Test,
    Phone,
}

/// What dev_start was asked.
pub(super) struct Start {
    pub pkg: String,
    pub goal: String,
    /// Clear the app's data first.
    pub clear: bool,
    /// Open the app.
    pub launch: bool,
    pub display: DisplayChoice,
    pub record: RecordMode,
}

/// What dev_start says about `record`, if anything.
fn record_line(record: RecordMode) -> Option<&'static str> {
    match record {
        RecordMode::Off => None,
        RecordMode::Steps => Some(
            "dev_finish makes a step film of this run (film.mov in the run folder): one picture per step screenshot, captioned with its \
             step. Take screenshots where the film should show something.",
        ),
        RecordMode::Video => Some(
            "A video of the phone's screen during a run isn't available yet, so dev_finish makes the step film instead (film.mov in the \
             run folder): one picture per step screenshot, captioned with its step. Take screenshots where the film should show something.",
        ),
    }
}

impl Session<'_> {
    pub(super) async fn start(&self, start: Start) -> Answer {
        package_name(&start.pkg)?;
        // One start at a time on each phone, whichever agent: a run takes its app and screen before the next start checks
        // them.
        let _turn = self.runs().turn_of(self.ctx.key).await;
        let _phone = self.runs().turn_of(&format!("\0start:{}", self.ctx.phone.id())).await;
        self.start_now(start).await
    }

    /// Takes the phone's own screen for a run: refused while another run here tests on it; a run on it that went quiet
    /// for [`RUN_IDLE_MS`] is ended, so its agent's next call is told, rather than act on a screen another run now has.
    async fn take_phone_screen(&self, others: &[UnderWay], display: DisplayChoice, st: &DevStatus) -> Result<(), ToolFail> {
        if let Some(screen) = others.iter().find(|run| run.display.is_none() && run.mine) {
            let agent = if screen.agent.is_empty() { "another agent" } else { &screen.agent };
            let instead = if display == DisplayChoice::Phone && st.test_display_usable(self.ctx.phone.cable().is_some()) {
                " Or leave display out to test on a test display."
            } else {
                ""
            };
            let why = format!(
                "{} is being tested by {agent} on the phone's own screen, and two runs can't share it: wait until that run finishes, then \
                 call dev_start again.{instead}",
                screen.app()
            );
            return Err(ToolFail::new(wait_text(why, others, self.now())));
        }
        let here = self.ctx.phone.id();
        for (key, run) in self.runs().by_use(self.now()).1 {
            if key == self.ctx.key || run.display().is_some() || run.about.phone_id != here {
                continue;
            }
            let why = format!(
                "Your Dev Mode run for {} was ended after {} minutes with no calls, and another agent's run now uses the phone's screen. \
                 Call dev_start to test again; its steps so far weren't saved as a report.",
                run.about.pkg,
                RUN_IDLE_MS / 60_000
            );
            if self.runs().drop_run(&key, &run, why) {
                let _ = self.watch(&run, false).await;
            }
        }
        Ok(())
    }

    async fn start_now(&self, Start { pkg, goal, clear, launch, display, record }: Start) -> Answer {
        let mut lines = Vec::new();
        if let Some(old) = self.run() {
            // As a call of its own: making its film can take a minute, and clearing data below needs a newer status.
            let closing = Session::new(self.tools, self.ctx);
            closing.finish(Verdict::Blocked, "A new run started before this one was finished.", false).await?;
            lines.push(format!("The run for {} was still open, so it was closed as blocked.", old.about.pkg));
        }
        // Decided before the run starts, so a run that must wait, or an explicit "test" that can't be had, fails with
        // nothing begun.
        let st = self.status().await?;
        let others = self.under_way(&st);
        if let Some(same) = others.iter().find(|run| run.pkg == pkg) {
            return Err(ToolFail::new(same_app_text(same, &others, self.now())));
        }
        let on_test = display != DisplayChoice::Phone && self.wants_test_display(&st, display == DisplayChoice::Test)?;
        if !on_test {
            self.take_phone_screen(&others, display, &st).await?;
        }
        if clear {
            lines.push(self.reset(&pkg, "data").await?);
        }
        let phone = self.ctx.phone;
        let about = NewRun {
            pkg: pkg.clone(),
            goal,
            agent: self.ctx.agent.to_owned(),
            phone: phone.name(),
            phone_id: phone.id(),
            route: route_word(phone.path()).into(),
            record,
        };
        let run = self.runs().start(self.ctx.key, about, self.now());
        if let Err(fail) = self.watch(&run, true).await {
            self.runs().end(self.ctx.key, &run);
            return Err(fail);
        }
        let started = format!(
            "Run {} started for {pkg}. Every tool call is recorded, with screenshots, until dev_finish; CalmOS watches for crashes and \
             freezes meanwhile. Record what you verify with dev_check.",
            run.id
        );
        lines.splice(0..0, [started].into_iter().chain(record_line(record).map(str::to_owned)));
        let opened = |said: &str, args| run.step("open_app", &fields(args), &say(Ok(said.to_owned())), self.now());
        if on_test {
            match self.open_test_display(&pkg, launch).await {
                Ok((id, said)) => {
                    run.set_display(Some(id));
                    if launch {
                        opened(&said, json!({ "app": pkg, "fresh": true, "display": "test" }));
                    }
                    lines.extend([String::new(), said]);
                    return Ok(lines.join("\n"));
                }
                Err(ToolFail { message: why, failure }) => {
                    // The phone may have made the display before the app failed to open on it.
                    self.close_test_display().await;
                    // Every test display in use, or the app in another run: the run waits rather than take the person's
                    // screen. The phone's own screen too, while another run tests on it.
                    let refused = if failure.is_some_and(|failure| failure.code == "busy") {
                        Err(ToolFail::new(why.clone()))
                    } else if display == DisplayChoice::Test {
                        Err(ToolFail::new(format!("The test display couldn't be used: {why}")))
                    } else {
                        let because = why.strip_suffix('.').unwrap_or(&why);
                        self.take_phone_screen(&others, display, &st)
                            .await
                            .map_err(|fail| ToolFail::new(format!("The test display couldn't be used ({because}). {}", fail.message)))
                    };
                    if let Err(fail) = refused {
                        // Nothing of this run stays: its crash watch and the run itself go too.
                        let _ = self.watch(&run, false).await;
                        self.runs().end(self.ctx.key, &run);
                        return Err(fail);
                    }
                    lines.extend([
                        String::new(),
                        format!("The test display couldn't be used ({why}), so this run uses the phone's screen."),
                    ]);
                }
            }
        }
        if launch {
            let said = self.ctx.turn.open_package(&pkg).await?;
            opened(&said, json!({ "app": pkg, "fresh": true }));
            lines.extend([String::new(), said]);
        }
        Ok(lines.join("\n"))
    }

    /// Whether this run goes on the test display: when it can, or `must`.
    fn wants_test_display(&self, st: &DevStatus, must: bool) -> Result<bool, ToolFail> {
        if st.test_display_usable(self.ctx.phone.cable().is_some()) {
            return Ok(true);
        }
        if !must {
            return Ok(false);
        }
        Err(ToolFail::new(if st.display == Display::NeedsShell {
            let why = Some(st.display_why.as_str()).filter(|why| !why.is_empty());
            let why = why.unwrap_or("The test display needs the USB cable or the phone's debugging lane.");
            format!("{why} Use display \"phone\" to test on the phone's screen.")
        } else {
            st.display_line(false)
        }))
    }

    /// Opens the test display for `pkg` and, with `launch`, the app on it: the phone does it through its lane, else this
    /// computer's cable with am start --display. From then on this run's own calls name that display (targets). Its id,
    /// and what to say about it.
    async fn open_test_display(&self, pkg: &str, launch: bool) -> Result<(i64, String), ToolFail> {
        let key = self.ctx.key;
        let ask = json!({ "op": "open", "pkg": pkg, "fresh": true, "launch": launch, "targets": true, "agent_key": key });
        let mut reply = self.ctx.turn.agent("dev.display", fields(ask)).await?;
        let id = whole(reply.get("id"));
        if launch && !is_true(reply.get("launched")) {
            let component = text(reply.get("component"));
            let Some(cable) = self.ctx.phone.cable().filter(|_| !component.is_empty()) else {
                let why = Some(text(reply.get("why"))).filter(|why| !why.is_empty());
                return Err(ToolFail::new(why.unwrap_or_else(|| "the phone couldn't open the app there".into())));
            };
            let id = id.to_string();
            let args = ["-s", &cable.serial, "shell", "am", "start", "--display", &id, "-W", "-S", "-n", &component];
            let ran = self.host().adb(cable.bin.clone(), args.map(str::to_owned).to_vec(), SHELL_LIMIT).await;
            let said = format!("{}\n{}", ran.stdout, ran.stderr);
            if !ran.ok || said.lines().any(|line| line.starts_with("Error") || line.starts_with("Exception")) {
                let why = Some(last_line(&said)).filter(|why| !why.is_empty()).unwrap_or("no reason given");
                return Err(ToolFail::new(format!("adb couldn't open it there: {why}")));
            }
            let check = json!({ "op": "check", "pkg": pkg, "agent_key": key });
            reply.extend(self.ctx.turn.agent("dev.display", fields(check)).await?);
        }
        Ok((id, display_text(pkg, launch, id, &reply)))
    }

    /// Closes this computer's test display; its app goes with it. Nothing to close is fine.
    pub(super) async fn close_test_display(&self) {
        let params = json!({ "op": "close", "agent": self.ctx.agent, "agent_key": self.ctx.key });
        let _ = self.ctx.turn.request("dev.display", fields(params), None).await;
    }
}

/// How to use the test display that just opened.
fn display_text(pkg: &str, launch: bool, id: i64, reply: &Fields) -> String {
    let size = match (whole(reply.get("w")), whole(reply.get("h"))) {
        (0, _) | (_, 0) => String::new(),
        (width, height) => format!(" ({width}×{height})"),
    };
    let is_no = |key: &str| reply.get(key).is_some_and(|value| value == false);
    let no_tree = is_no("tree");
    let mut parts = vec![
        if launch {
            format!("Opened {pkg} on the test display{size}, a hidden screen of its own, so the person can keep using the phone.")
        } else {
            format!("The test display{size} is open for {pkg}; open_app opens it there.")
        },
        if no_tree {
            "The phone doesn't list that display's windows, so screen has no element list there: use screenshot, and tap or swipe with x \
             and y."
                .into()
        } else {
            format!(
                "screen, screenshot, taps and typing act on it as usual; Back needs the phone's debugging lane (over the cable: adb shell \
                 input -d {id} keyevent 4)."
            )
        },
        "Android's keyboard doesn't show there (type sets the text itself), and Home, recents and the notification shade belong to the \
         phone's screen."
            .into(),
    ];
    if launch && is_no("shown") && !no_tree {
        parts.push(format!("{pkg} didn't show on it yet; take a screenshot to see."));
    }
    parts.join(" ")
}
