//! Typing, and a browser's address bar: some take no Enter from accessibility, so what was typed is opened as a link.

use std::time::Duration;

use calm_mcp_dev::port::ToolFail;
use calm_types::Millis;
use calm_types::protocol::Feature;
use serde_json::json;
use url::Url;

use crate::needs::{missing_feature, needs_update};
use crate::plan::{Plan, address_or_search, check_link};
use crate::screen::Node;
use crate::text::{Fields, Read, fields, is_space, short, trim};
use crate::turn::{Done, Extra, Turn, fail, with_screen};
use crate::words::patterns;

/// How long `open_link` without an intent, and a route, are watched for the page they open.
const LINK_WAIT: Millis = 3_000;
pub(crate) const ROUTE_WAIT: Millis = 5_000;

patterns! {
    BAR_ID = r"(^|[/_:.])(url_bar|url_field|omnibox|location_bar|address_bar|search_box_text)$";
    BAR_HINT = r"type (a )?(url|web address)|enter (a )?(url|address)";
    WHOLE_LINK = r"^https?://";
    LOCALHOST = r"^localhost(:[0-9]+)?([/?#]\S*)?$";
    HOST = r"^[0-9a-z_-]+(\.[0-9a-z_-]+)+(:[0-9]+)?([/?#]\S*)?$";
    NO_ENTER = r"didn.t take Enter";
    ROUTE_LINK = r"google\.[a-z.]+/maps/dir/";
    /// A route's distance, as Maps shows it.
    DISTANCE = r"[0-9][0-9,.]*\s?(km|mi)\b";
}

/// A browser's address bar: Chrome's `url_bar`, or a field whose hint asks for an address.
pub(crate) fn address_bar(node: &Node) -> bool {
    node.id.as_deref().is_some_and(|id| BAR_ID.is_match(id)) || node.hint.as_deref().is_some_and(|hint| BAR_HINT.is_match(hint))
}

/// What was typed in an address bar as an address to open: a whole http or https link as it is, or a bare host (a dotted
/// name, or localhost) with https or http put first; `None` when it is words to search for.
pub(crate) fn typed_address(typed: &str) -> Option<String> {
    if typed.contains(is_space) {
        return None;
    }
    if WHOLE_LINK.is_match(typed) {
        return Url::parse(typed).is_ok_and(|url| url.has_host()).then(|| typed.to_owned());
    }
    if LOCALHOST.is_match(typed) {
        return Some(format!("http://{typed}"));
    }
    HOST.is_match(typed).then(|| format!("https://{typed}"))
}

/// What a text field held before typing: its text, unless that is only its hint.
fn before(field: Option<&Node>) -> &str {
    field.filter(|field| field.text != field.hint).and_then(|field| field.text.as_deref()).unwrap_or_default()
}

/// The phone's answer that Enter didn't go.
fn enter_failed(error: &ToolFail) -> bool {
    NO_ENTER.is_match(&error.message)
}

pub(crate) fn shows_distance(node: &Node) -> bool {
    DISTANCE.is_match(&both(node))
}

/// An element's text and description together.
pub(crate) fn both(node: &Node) -> String {
    node.texts().collect::<Vec<_>>().join(" ")
}

fn focused_bar(nodes: &[Node]) -> Option<&Node> {
    nodes.iter().find(|node| node.edit && node.focus && address_bar(node))
}

impl Turn<'_> {
    /// `type_text`. When a browser's address bar says no to Enter, or still holds what was typed with the keyboard up, what
    /// was typed is opened directly.
    pub async fn type_text(&self, args: &Fields) -> Done<String> {
        let plan = self.plan_type(args)?;
        let settle = args.flag("settle") != Some(false);
        let adds = args.flag("replace") == Some(false);
        let bar = plan.bar().filter(|_| args.is("submit"));
        // With replace false the text went after what the bar held.
        let typed = args.text("text").unwrap_or_default();
        let whole = if adds { format!("{}{typed}", before(bar)) } else { typed.to_owned() };
        match self.act(&plan, settle, Extra::None).await {
            Err(error) if bar.is_some() && enter_failed(&error) => {
                let held = if adds { self.bar_text(whole).await? } else { whole };
                self.open_typed(&held, settle, self.state_pkg()).await.map(|lines| lines.join("\n"))
            }
            Ok(_) if bar.is_some() && self.still_typed(&whole) => {
                self.open_typed(&whole, settle, self.state_pkg()).await.map(|lines| lines.join("\n"))
            }
            acted => Ok(acted?.text()),
        }
    }

    fn state_pkg(&self) -> Option<String> {
        self.state().seen_pkg()
    }

    /// What the focused address bar holds on the screen now, read without changing what the agent was last told;
    /// `fallback` when none shows.
    async fn bar_text(&self, fallback: String) -> Done<String> {
        let seen = self.state().seen.clone();
        let screen = self.read_screen(false).await;
        self.state().seen = seen;
        let held = screen.ok().and_then(|screen| focused_bar(&screen.nodes)?.text.clone());
        Ok(held.unwrap_or(fallback))
    }

    /// `press_key`. Enter that an address bar didn't take opens what it holds directly.
    pub async fn press_key(&self, args: &Fields) -> Done<String> {
        let held = focused_bar(self.state().nodes()).and_then(|bar| bar.text.clone());
        let settle = args.flag("settle") != Some(false);
        match (self.act(&self.plan_key(args), settle, Extra::None).await, held) {
            (Err(error), Some(held)) if args.text("key") == Some("enter") && enter_failed(&error) => {
                self.open_typed(&held, settle, self.state_pkg()).await.map(|lines| lines.join("\n"))
            }
            (acted, _) => Ok(acted?.text()),
        }
    }

    /// Whether the focused address bar on the screen now still holds `text`, so Enter didn't open it.
    fn still_typed(&self, text: &str) -> bool {
        let want = trim(text).to_lowercase();
        self.state().nodes().iter().any(|node| {
            node.edit && node.focus && address_bar(node) && trim(node.text.as_deref().unwrap_or_default()).to_lowercase() == want
        })
    }

    /// What was typed in an address bar, opened as a link in the browser on screen: the address itself, or a Google search
    /// for it. The answer's lines.
    async fn open_typed(&self, text: &str, settle: bool, pkg: Option<String>) -> Done<Vec<String>> {
        let url = address_or_search(trim(text));
        let why = format!("The address bar didn't take Enter, so opened {} directly", short(&url, 120));
        if self.has(Feature::AgentDo) {
            let acted = self.act(&Plan::view(&url, pkg, why), settle, Extra::None).await?;
            return Ok(std::iter::once(acted.line).chain(acted.after).collect());
        }
        let opened = self.open_link(&fields(json!({"url": url}))).await?;
        Ok(std::iter::once(format!("{why}.")).chain(opened.split('\n').skip(1).map(str::to_owned)).collect())
    }

    /// A `do_steps` type step stopped because a browser's address bar didn't take Enter: what the bar holds is opened
    /// directly, as `type_text` does. The answer's lines, the screen after used only when it was the `last` step; `None`
    /// when that isn't what stopped the step, or opening it failed.
    pub async fn enter_in_batch(&self, plan: &Plan, why: &str, reply: &Fields, last: bool) -> Option<Vec<String>> {
        if plan.params.text("action") != Some("type") || !plan.params.is("submit") || !NO_ENTER.is_match(why) {
            return None;
        }
        let screen = crate::screen::parse_screen(reply.get("screen"));
        let bar = screen.as_ref().and_then(|screen| focused_bar(&screen.nodes));
        if bar.is_none() && plan.bar().is_none() {
            return None;
        }
        let text = plan.params.text("text").unwrap_or_default();
        let typed = if plan.params.flag("replace") == Some(false) {
            let held = bar.and_then(|bar| bar.text.clone());
            held.unwrap_or_else(|| format!("{}{text}", before(plan.field.as_ref())))
        } else {
            text.to_owned()
        };
        let seen = self.state().seen.clone();
        let pkg = screen.map(|screen| screen.pkg).or_else(|| seen.as_ref().map(|seen| seen.pkg.clone()));
        let lines = self.open_typed(&typed, true, pkg).await.ok()?;
        // With steps still to go, the screen at the end is told against what the agent last saw.
        if !last {
            self.state().seen = seen;
        }
        Some(lines)
    }

    /// `open_link`: an intent on phones with `agentDo`; else `link.open`, which can't pick the app or a tab and answers
    /// before the page is up, so the screen is watched until another app or page shows. A route waits for its distance, as
    /// directions does.
    pub async fn open_link(&self, args: &Fields) -> Done<String> {
        let raw = args.text("url").unwrap_or_default();
        let route = ROUTE_LINK.is_match(raw);
        if self.has(Feature::AgentDo) {
            let out = self.act(&self.plan_link(args).await?, args.flag("settle") != Some(false), Extra::None).await?.text();
            return if route { self.until_distance(out).await } else { Ok(out) };
        }
        let url = check_link(raw, false)?;
        if args.text("app").is_some() || args.is("new_tab") {
            let update = needs_update("open_link");
            let update = update.strip_prefix("open_link ").unwrap_or(&update);
            return fail(format!("Opening a link in a chosen app or a new tab {update} Until then, call open_link with url alone."));
        }
        if !self.has(Feature::Links) {
            return fail(missing_feature(Feature::Links, &self.deps.host.computer_name()));
        }
        let (pkg, look) = {
            let state = self.state();
            (state.seen_pkg(), state.look.clone())
        };
        self.phone.send("link.open", fields(json!({"url": url})));
        let said = format!("Opened {}.", short(&url, 120));
        let start = self.now();
        let mut last = None;
        while self.now() - start < LINK_WAIT {
            let screen = self.look_again().await?;
            let new = !screen.nodes.is_empty() && (Some(&screen.pkg) != pkg.as_ref() || self.state().look != look);
            last = Some(screen);
            if new {
                break;
            }
        }
        let Some(screen) = last else { return Ok(format!("{said} Call read_screen to see it.")) };
        let out = with_screen(&said, &screen);
        if route { self.until_distance(out).await } else { Ok(out) }
    }

    /// `out` when the screen it ends with shows a distance; else the screen read again until one shows.
    async fn until_distance(&self, out: String) -> Done<String> {
        {
            let state = self.state();
            if state.screen.is_none() || state.nodes().iter().any(shows_distance) {
                return Ok(out);
            }
        }
        let first = out.split('\n').next().unwrap_or_default();
        let start = self.now();
        while self.now() - start < ROUTE_WAIT {
            let screen = self.look_again().await?;
            if screen.nodes.iter().any(shows_distance) {
                return Ok(with_screen(first, &screen));
            }
        }
        let line = format!("{first} No distance showed within {} s.", Duration::from_millis(ROUTE_WAIT.unsigned_abs()).as_secs());
        Ok(with_screen(&line, &*self.read_screen(false).await?))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn typed_addresses_open_as_links_and_words_do_not() {
        for (typed, link) in [
            ("https://a.example/x?q=1", Some("https://a.example/x?q=1")),
            ("example.com/path", Some("https://example.com/path")),
            ("localhost:3000/a", Some("http://localhost:3000/a")),
            ("10.0.2.2:8080", Some("https://10.0.2.2:8080")),
            ("https://", None),
            ("cats", None),
            ("what is example.com", None),
        ] {
            assert_eq!(typed_address(typed).as_deref(), link, "{typed}");
        }
    }
}
