//! Test switches (dark mode, text size and such, for the whole phone) and the accessibility check.

use calm_logic::textmatch::utf16_prefix;
use calm_types::protocol::Feature;
use serde_json::{Value, json};

use super::status::{is_true, text};
use super::{Answer, Session, fields, package_name};
use crate::port::{Fields, ToolFail};
use crate::report::{A11yCheck, A11yIssue, EventKind, count, rule_title};
use crate::runs::DevRun;

/// The switches dev_switch can set; each changes the whole phone until put back.
pub(super) const SWITCH_SETTINGS: [&str; 9] =
    ["dark", "font_scale", "density", "app_locale", "animations", "show_taps", "pointer_location", "dont_keep_activities", "layout_bounds"];

pub(super) const USE_SWITCH: &str = "That's a test switch: use dev_switch, so the phone keeps what it was and puts it back.";

/// A test switch the phone changed.
#[derive(Clone, Debug, PartialEq, Eq)]
pub(super) struct SwitchChange {
    pub before: String,
    pub now: String,
}

/// The phone's `{key: {before, now}}` map, as dev.switch and dev.status send it.
pub(super) fn parse_changed(raw: Option<&Value>) -> Vec<(String, SwitchChange)> {
    let changed = raw.and_then(Value::as_object).into_iter().flatten();
    changed
        .filter_map(|(key, change)| Some((key.clone(), change.as_object()?)))
        .map(|(key, change)| (key, SwitchChange { before: text(change.get("before")), now: text(change.get("now")) }))
        .collect()
}

/// One switch as an agent reads it: "dark yes (was no)"; an app's language names its app, and "" is the phone's own.
fn switch_text(key: &str, change: &SwitchChange) -> String {
    let word = |value: &str| if value.is_empty() { "system".to_owned() } else { value.to_owned() };
    let mut parts = key.split(':');
    let setting = parts.next().unwrap_or_default();
    let of = parts.next().filter(|pkg| !pkg.is_empty()).map_or_else(String::new, |pkg| format!(" for {pkg}"));
    format!("{setting}{of} {} (was {})", word(&change.now), word(&change.before))
}

fn switch_texts(changed: &[(String, SwitchChange)]) -> String {
    changed.iter().map(|(key, change)| switch_text(key, change)).collect::<Vec<_>>().join("; ")
}

/// dev_status's line on test switches.
pub(super) fn switches_line(changed: &[(String, SwitchChange)]) -> String {
    if changed.is_empty() {
        return format!("Test switches: none changed. dev_switch sets {} through the phone's debugging lane.", SWITCH_SETTINGS.join(", "));
    }
    format!(
        "Test switches changed on the phone (the whole phone, until put back): {}. dev_switch with restore true puts them back.",
        switch_texts(changed)
    )
}

/// What putting switches back came to, from the phone's dev.switch answer.
fn restore_text(reply: &Fields, phone: &str) -> String {
    let said = Some(text(reply.get("text"))).filter(|said| !said.is_empty()).unwrap_or_else(|| "Done.".into());
    if !lane_gone(reply) {
        return said;
    }
    format!("{said} {phone}'s debugging lane couldn't be reached, so the rest stay changed and its notification offers Restore.")
}

fn lane_gone(reply: &Fields) -> bool {
    is_true(reply.get("laneGone"))
}

/// Whether a dev_shell command is one of the switches that came with test switches (display size, show taps, pointer
/// location, don't keep activities, an app's language, layout bounds): those go through dev_switch, so the phone keeps
/// what each was and puts it back. The same as DevSwitchRules.isSwitchCommand on the phone.
pub(super) fn is_switch_command(argv: &[String]) -> bool {
    match argv.iter().map(String::as_str).collect::<Vec<_>>()[..] {
        ["wm", "density", _, ..] | ["cmd", "locale", ..] | ["setprop", ..] => true,
        ["settings", "put", _, key, ..] => matches!(key, "show_touches" | "pointer_location" | "always_finish_activities"),
        _ => false,
    }
}

/// What dev_switch was asked.
#[derive(Default)]
pub(super) struct SwitchAsk {
    pub setting: String,
    pub value: String,
    pub pkg: String,
    pub restore: bool,
}

impl Session<'_> {
    /// dev_switch: sets one test switch through the phone's debugging lane, or puts switches back. The phone keeps what
    /// each was before, so after a computer goes away the change stays but its notification offers Restore.
    pub(super) async fn switch(&self, ask: SwitchAsk) -> Answer {
        // In line with dev_start and dev_finish, so a run can't finish between a switch going on and the run noting it.
        let _turn = self.runs().turn_of(self.ctx.key).await;
        let phone = self.ctx.phone.name();
        if !self.ctx.phone.has(Feature::DevSwitches) {
            return Err(ToolFail::new(format!("CalmOS on {phone} is too old for test switches. Ask the person to update it.")));
        }
        let run = self.run();
        let SwitchAsk { setting, value, pkg, restore } = ask;
        let settings = SWITCH_SETTINGS.join(", ");
        if !setting.is_empty() && !SWITCH_SETTINGS.contains(&setting.as_str()) {
            return Err(ToolFail::new(format!("There is no test switch called {setting}. These are: {settings}.")));
        }
        if !pkg.is_empty() {
            package_name(&pkg)?;
        }
        if restore {
            return self.restore_switches(run.as_deref(), &setting, &pkg).await;
        }
        if setting.is_empty() {
            return Err(ToolFail::new(format!("Name the setting: {settings}; or pass restore true.")));
        }
        if value.is_empty() {
            return Err(ToolFail::new(r#"Give the value to set, such as "dark", "1.3", "largest", "hi", "off" or "on"."#));
        }
        let mut params = fields(json!({ "setting": setting, "value": value }));
        let mut key = setting.clone();
        if setting == "app_locale" {
            // An app's language is for a test app: the run's own when none is named.
            let app = if pkg.is_empty() { run.as_ref().map(|run| run.about.pkg.clone()) } else { Some(pkg) };
            let app = app.ok_or_else(|| ToolFail::new("app_locale needs package, the test app whose language changes."))?;
            key = format!("app_locale:{app}");
            params.insert("pkg".into(), app.into());
        }
        let reply = self.ctx.turn.agent("dev.switch", params).await.inspect_err(|_| {
            // A change that failed partway (one of the animation scales) is still kept on the phone: dev_finish asks for
            // it back too. A switch the phone never changed is simply not there to put back.
            if let Some(run) = &run {
                run.add_switches([key.as_str()]);
            }
        })?;
        let changed = parse_changed(reply.get("changed"));
        let lines = switch_texts(&changed);
        let after = if let Some(run) = &run {
            run.add_switches(changed.iter().map(|(key, _)| key.as_str()));
            run.note(self.now(), EventKind::Switch, lines.clone());
            "dev_finish puts it back unless keep_switches is true."
        } else {
            "Put it back with dev_switch restore true when you are done; the phone also offers Restore in its notification."
        };
        let set = if lines.is_empty() { setting } else { lines };
        let done = format!("Set on {phone}: {set}. This changes the whole phone, not just the test app. {after}");
        let note = text(reply.get("note"));
        Ok(if note.is_empty() { done } else { format!("{done} {note}") })
    }

    async fn restore_switches(&self, run: Option<&DevRun>, setting: &str, pkg: &str) -> Answer {
        let mut params = fields(json!({ "restore": true }));
        for (field, value) in [("setting", setting), ("pkg", pkg)] {
            if !value.is_empty() {
                params.insert(field.into(), value.into());
            }
        }
        // Putting back needs no agent session on the phone: it only undoes.
        let reply = self.ctx.turn.request("dev.switch", params, None).await?;
        if let Some(run) = run {
            let back = parse_changed(reply.get("changed"));
            let asked = |key: &str| {
                let app = key.strip_prefix("app_locale:");
                setting.is_empty() || key == setting || (setting == "app_locale" && app.is_some_and(|app| pkg.is_empty() || app == pkg))
            };
            // What the phone dealt with leaves the run's list; with the lane gone, only what went back does, so dev_finish
            // tries the rest again.
            let handled = !lane_gone(&reply);
            run.keep_switches(|key| !(back.iter().any(|(went, _)| went == key) || (handled && asked(key))));
            run.note(self.now(), EventKind::Switch, format!("restore: {}", text(reply.get("text"))));
        }
        Ok(restore_text(&reply, &self.ctx.phone.name()))
    }

    /// dev_finish: puts back what `run` switched, unless the agent keeps them; the line for the answer, if any.
    pub(super) async fn put_back_switches(&self, run: &DevRun, keep: bool) -> Option<String> {
        let keys = run.switches();
        if keys.is_empty() {
            return None;
        }
        if keep {
            let keys = keys.join(", ");
            return Some(format!(
                "Test switches left as set: {keys}. The phone's notification offers Restore, or call dev_switch restore true."
            ));
        }
        let params = fields(json!({ "restore": true, "keys": keys }));
        match self.ctx.turn.request("dev.switch", params, None).await {
            Ok(reply) => {
                let back = parse_changed(reply.get("changed"));
                let gone = lane_gone(&reply);
                run.keep_switches(|key| gone && !back.iter().any(|(went, _)| went == key));
                run.note(self.now(), EventKind::Switch, format!("restore: {}", text(reply.get("text"))));
                Some(format!("Test switches: {}", restore_text(&reply, &self.ctx.phone.name())))
            }
            Err(ToolFail { message, .. }) => {
                run.note(self.now(), EventKind::Switch, format!("restore failed: {message}"));
                let why = message.strip_suffix('.').unwrap_or(&message);
                Some(format!("Test switches couldn't be put back ({why}). The phone's notification still offers Restore; tell the person."))
            }
        }
    }

    /// check_accessibility: the phone's accessibility check on the screen this agent acts on (its run's test display, or
    /// the phone's), each issue with the element number read_screen gives it. Inside a run, dev_finish's report lists them.
    pub(super) async fn check_accessibility(&self) -> Answer {
        if !self.ctx.phone.has(Feature::DevInspect) {
            let phone = self.ctx.phone.name();
            return Err(ToolFail::new(format!("CalmOS on {phone} is too old for the accessibility check. Ask the person to update it.")));
        }
        let reply = self.ctx.turn.agent("dev.inspect", Fields::new()).await?;
        let check = A11yCheck { screen: screen_name(&reply), issues: parse_issues(reply.get("issues")) };
        let run = self.run();
        let said = a11y_text(&check, is_true(reply.get("cut")), is_true(reply.get("web")), run.is_some());
        if let Some(run) = run {
            run.accessibility(self.now(), check);
        }
        Ok(said)
    }
}

/// dev.inspect's issues: `{i?, rule, text}` each.
fn parse_issues(raw: Option<&Value>) -> Vec<A11yIssue> {
    let issues = raw.and_then(Value::as_array).into_iter().flatten().filter_map(Value::as_object);
    issues
        .map(|issue| A11yIssue {
            element: issue.get("i").and_then(Value::as_i64),
            rule: text(issue.get("rule")),
            text: utf16_prefix(&text(issue.get("text")), 500).to_owned(),
        })
        .filter(|issue| !issue.rule.is_empty() && !issue.text.is_empty())
        .collect()
}

/// "Todo (com.example.todo), MainActivity": the app and screen dev.inspect looked at.
fn screen_name(reply: &Fields) -> String {
    let [pkg, app, activity] = ["pkg", "app", "activity"].map(|key| text(reply.get(key)));
    let name = if !app.is_empty() && app != pkg {
        format!("{app} ({pkg})")
    } else if pkg.is_empty() {
        "the app".into()
    } else {
        pkg
    };
    if activity.is_empty() { name } else { format!("{name}, {activity}") }
}

/// check_accessibility's answer: a line per issue, led by its element number.
fn a11y_text(A11yCheck { screen, issues }: &A11yCheck, cut: bool, web: bool, in_run: bool) -> String {
    let found = if issues.is_empty() { "no issues found".into() } else { count(issues.len(), "issue", "issues") };
    let mut lines = vec![format!("{screen}: {found}.")];
    lines.extend(issues.iter().map(|issue| {
        let element = issue.element.map_or_else(String::new, |i| format!("[{i}] "));
        format!("- {element}{}: {}", rule_title(&issue.rule), issue.text)
    }));
    if issues.iter().any(|issue| issue.element.is_some()) {
        lines.push(
            "Numbers are the elements read_screen lists for this screen; call read_screen before acting on one. An issue with none is on a \
             view read_screen leaves out."
                .into(),
        );
    }
    if cut {
        lines.push("Only the first 6000 views were checked.".into());
    }
    if web {
        lines.push("Web content may be incomplete: accessibility shows only part of it.".into());
    }
    lines.push(if in_run {
        "Check each screen you reach; dev_finish's report lists every issue found.".into()
    } else {
        "Contrast is not checked.".into()
    });
    lines.join("\n")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn issues_the_phone_sends_are_kept_to_what_is_well_formed() {
        let raw = json!([
            { "i": 2, "rule": "no_label", "text": "x" },
            { "rule": "small_target", "text": "y" },
            { "i": 1.5, "rule": "r", "text": "t" },
            { "rule": "", "text": "z" },
            "bad",
        ]);
        let issue = |element, rule: &str, text: &str| A11yIssue { element, rule: rule.into(), text: text.into() };
        assert_eq!(parse_issues(Some(&raw)), [issue(Some(2), "no_label", "x"), issue(None, "small_target", "y"), issue(None, "r", "t")]);
    }

    #[test]
    fn only_the_new_switches_are_switch_commands() {
        let is = |line: &str| is_switch_command(&line.split(' ').map(str::to_owned).collect::<Vec<_>>());
        for line in ["wm density 480", "settings put system show_touches 1", "setprop debug.layout true", "cmd locale set-app-locales a.b"]
        {
            assert!(is(line), "{line}");
        }
        for line in ["wm density", "settings put global animator_duration_scale 0", "settings get system show_touches", "cmd package list"]
        {
            assert!(!is(line), "{line}");
        }
    }
}
