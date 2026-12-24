//! Opening apps, on the phone's screen or on this agent's own hidden display (a background run), and the old input some
//! open with.

use std::collections::HashSet;
use std::sync::Arc;

use calm_mcp_dev::apps::{self, PhoneApp};
use calm_types::Millis;
use serde_json::json;

use crate::browser::address_bar;
use crate::follow::Checked;
use crate::plan::{Plan, Said};
use crate::screen::{Node, node_label, parse_screen};
use crate::state::KnownApps;
use crate::text::{Fields, Read, fields, number_text, quoted, short, trim};
use crate::turn::{Aim, Done, Extra, Turn, fail, with_screen};
use crate::words::patterns;

const APPS_FRESH: Millis = 120_000;
/// What `agent.start`'s acts list says when the phone has background runs (BackgroundRules.ACT).
const BACKGROUND_ACT: &str = "hidden";

patterns! {
    /// The words of a calculator's button that clears its sum.
    CLEAR = "^(c|ac|clr|clear|all clear|clear all|clear everything)$";
    LINK = r"^(https?://|www\.)\S+$";
}

/// A text field that holds old input, such as a sum or a search.
fn old_input(nodes: &[Node]) -> Option<(i64, &str)> {
    let field = nodes.iter().find(|node| {
        let typed = node.text.as_ref().is_some_and(|text| node.text != node.hint && !LINK.is_match(text));
        node.edit && !node.pw && typed && !address_bar(node)
    })?;
    Some((field.i, field.text.as_deref()?))
}

/// Whether the screen has a calculator's keypad: at least 8 of the keys 0 to 9 as buttons. Clear is pressed only there.
fn has_keypad(nodes: &[Node]) -> bool {
    let is_digit = |key: &&str| key.len() == 1 && key.as_bytes()[0].is_ascii_digit();
    nodes.iter().filter(|node| node.click && !node.edit).filter_map(Node::words).filter(is_digit).collect::<HashSet<_>>().len() >= 8
}

fn clear_button(nodes: &[Node]) -> Option<&Node> {
    let says = |node: &Node| node.desc.as_deref().or(node.text.as_deref()).is_some_and(|words| CLEAR.is_match(words));
    nodes.iter().find(|node| node.click && !node.dis && !node.edit && says(node))
}

impl Turn<'_> {
    pub async fn apps(&self, fresh: bool) -> Done<Arc<Vec<PhoneApp>>> {
        let session = self.phone.session();
        if let Some(known) = &self.state().apps
            && !fresh
            && known.session == session
            && self.now() - known.at < APPS_FRESH
        {
            return Ok(known.list.clone());
        }
        let reply = self.request("apps.list", json!({})).await?;
        let list = Arc::new(apps::parse_apps(reply.get("apps")));
        self.state().apps = Some(KnownApps { session, at: self.now(), list: list.clone() });
        Ok(list)
    }

    /// `open_app`. A calculator keeps its last sum even through a fresh start, so when one asked for fresh still shows old
    /// input, its Clear button is pressed and the cleared screen returned.
    pub async fn open_app(&self, args: &Fields) -> Done<String> {
        let settle = args.flag("settle") != Some(false);
        let fresh = args.is("fresh");
        let background = args.flag("background");
        let (plan, app) = self.plan_open(args.text("app").unwrap_or_default(), fresh).await?;
        if background == Some(false) {
            self.end_background().await?;
        }
        let made = background == Some(true) && self.start_background().await?;
        let opened = self.open(&app.pkg, fresh, settle, &plan.said).await;
        if opened.is_err() && made {
            // The hidden display made for this call goes again: its app couldn't open there.
            let _ = self.end_background().await;
        }
        let out = opened?;
        if fresh && settle && apps::is_kind(&app.pkg, "calculator") {
            let line = format!("{}.", plan.said.text(&Fields::new()));
            if let Some(cleared) = self.clear_sum(&line).await? {
                return Ok(with_screen(&cleared.line, &cleared.screen));
            }
        }
        Ok(out)
    }

    /// One `agent.open`, answered with the app's screen.
    async fn open(&self, pkg: &str, fresh: bool, settle: bool, said: &Said) -> Done<String> {
        let mut params = fields(json!({"pkg": pkg, "settle": settle}));
        if fresh {
            params.insert("fresh".into(), true.into());
        }
        let reply = self.agent("agent.open", params).await?;
        let shown = self.refill(parse_screen(reply.get("screen")), settle).await?;
        let place = if self.state().hidden.is_some() { "In the background, on a hidden display: " } else { "" };
        let said = format!("{place}{}", said.text(&reply));
        let (line, after) = self.after_act(&said, &reply, shown.as_ref(), settle, Extra::Leftover { fresh });
        Ok(std::iter::once(line).chain(after).collect::<Vec<_>>().join("\n"))
    }

    /// Opens Dev Mode's test app by its package, from its first screen where the phone can.
    pub async fn open_test_app(&self, pkg: &str) -> Done<String> {
        let fresh = self.acts("fresh");
        let said = format!("Opened {pkg}{}", if fresh { " from its first screen" } else { "" });
        self.open(pkg, fresh, true, &Said::Plain(said)).await
    }

    async fn hidden(&self, op: &str) -> Done<Fields> {
        self.agent("agent.hidden", fields(json!({"op": op, "agent_key": self.agent.id}))).await
    }

    /// A background run for this agent: the phone makes (or keeps) its hidden display, and every call after names it. True
    /// when this call made it.
    async fn start_background(&self) -> Done<bool> {
        let info = self.start().await?;
        if !info.acts.iter().any(|act| act == BACKGROUND_ACT) {
            return fail(format!(
                "CalmOS on {} is too old for background runs. Ask the person to update it, or work on the phone's screen.",
                self.phone.name()
            ));
        }
        if self.deps.dev.runs().current(&self.agent.id).is_some() {
            return fail("Your Dev Mode run's calls act on its test display already. Finish it with dev_finish before a background run.");
        }
        let known = self.state().hidden;
        if known.is_some() {
            // Still open on the phone? It may have moved onto the person's screen (a hand-off tapped) or ended.
            let now = self.hidden("status").await;
            if now.is_ok_and(|now| now.is("open") && display_id(&now) == known) {
                return Ok(false);
            }
            self.state().forget_background();
        }
        let Some(display) = display_id(&self.hidden("open").await?) else {
            return fail(format!("{} didn't make a hidden display. Work on the phone's screen instead.", self.phone.name()));
        };
        let mut state = self.state();
        state.forget_background();
        state.hidden = Some(display);
        Ok(true)
    }

    /// Ends this agent's background run; its app's hidden screen goes with it (the app keeps running). Nothing to end is
    /// fine.
    async fn end_background(&self) -> Done<()> {
        if self.state().hidden.is_none() {
            return Ok(());
        }
        let closed = self.hidden("close").await;
        // A run the phone had already ended is forgotten by now; any other failure leaves it open, to try again.
        if self.state().hidden.is_some() {
            closed?;
        }
        self.state().forget_background();
        Ok(())
    }

    /// The background tool: status, show (its app onto the person's screen) or end.
    pub async fn background(&self, action: &str) -> Done<String> {
        if self.state().hidden.is_none() {
            return Ok(if action == "end" {
                "No background run to end.".into()
            } else {
                "No background run of yours is open, so your calls act on the phone's screen. open_app with background true starts one, when the person asked for it done in the background.".into()
            });
        }
        match action {
            "end" => {
                self.end_background().await?;
                Ok("Ended your background run: its app's hidden screen closed (the app itself keeps running), and your calls act on the phone's screen now.".into())
            }
            "show" => {
                let reply = self.hidden("show").await?;
                self.state().forget_background();
                let app =
                    [reply.said("label"), reply.said("pkg")].into_iter().find(|name| !name.is_empty()).unwrap_or_else(|| "The app".into());
                Ok(format!(
                    "{app} is on the person's screen now, as you left it, and your calls act on the phone's screen. For a step that's theirs, call hand_off, then wait_for with until \"person\"."
                ))
            }
            _ => {
                let reply = self.hidden("status").await?;
                if !reply.is("open") {
                    self.state().hidden = None;
                    return Ok(if reply.is("moved") {
                        "Your background run's app was moved onto the person's screen, so your calls act there now.".into()
                    } else {
                        "Your background run has ended, so your calls act on the phone's screen.".into()
                    });
                }
                let pkg = reply.said("pkg");
                let with = if pkg.is_empty() { pkg } else { format!(", with {pkg} on it") };
                Ok(format!(
                    "Your background run is open on hidden display {}{with}. Your calls act there until background end (or show, to hand its app to the person).",
                    number_text(reply.count("id"))
                ))
            }
        }
    }

    /// A calculator's old sum, on the last screen read, cleared with its Clear button; `None` when there is none to clear.
    /// `line` is the open's own line.
    pub async fn clear_sum(&self, line: &str) -> Done<Option<Checked>> {
        let clear = {
            let state = self.state();
            let nodes = state.nodes();
            clear_button(nodes).filter(|_| old_input(nodes).is_some() && has_keypad(nodes)).cloned()
        };
        let Some(clear) = clear else { return Ok(None) };
        let target = self.target(Aim::at(clear.i))?.expect("an element was given");
        self.act(&Plan::touch(target, false), false, Extra::None).await?;
        let screen = self.read_screen(false).await?;
        let now = match old_input(&screen.nodes) {
            Some((_, still)) => format!("It still holds {}: type over it with type_text.", quoted(&short(still, 60))),
            None => "It is clear now.".into(),
        };
        let line = line.strip_suffix('.').unwrap_or(line);
        let line = format!("{line}. Its old sum survived the restart, so I pressed {}. {now}", node_label(&clear, None));
        Ok(Some(Checked { line, screen }))
    }

    /// A note when the app opened on a text field that still holds old input. With `fresh` asked for already, it isn't
    /// offered again.
    pub fn leftover(&self, fresh: bool) -> Option<String> {
        let state = self.state();
        let (i, text) = old_input(state.nodes())?;
        let place = format!("[{i}] holds {}", quoted(&short(trim(text), 60)));
        let replace = format!("type_text with element {i} replaces it");
        Some(match fresh {
            false => format!("It opened on old input: {place}. {replace}, or open_app again with fresh: true."),
            true if state.acts("fresh") => format!("The app kept old input through the restart: {place}. {replace}."),
            true => format!("It opened on old input: {place}. {replace}."),
        })
    }
}

fn display_id(reply: &Fields) -> Option<i64> {
    reply.num("id").map(crate::text::round).filter(|id| *id != 0)
}
