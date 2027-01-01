//! One tool call for one agent: its phone, its memory, and how it asks the phone to act.

use std::sync::{Arc, Mutex, MutexGuard, PoisonError};
use std::time::{Duration, Instant};

use calm_mcp_dev::port::{Boxed, DevTurn, ToolFail};
use calm_types::Millis;
use calm_types::bridge::{AgentAppId, Refused};
use calm_types::protocol::Feature;
use serde_json::{Value, json};

use crate::Deps;
use crate::needs::needs_update;
use crate::phone::{BACKGROUND_GONE, NO_SESSION, Phone, StartInfo, failed, has_card_number, timeout_for};
use crate::plan::Plan;
use crate::screen::{Node, Screen, node_label, parse_screen, render_changes, render_screen, row_words, screen_text};
use crate::state::{AgentState, Started};
use crate::text::{Fields, Read, fields, number_text, quoted, round, short, trim};

/// A screen with no elements is read again this many times, this long apart.
const EMPTY_READS: usize = 2;
const EMPTY_WAIT: Duration = Duration::from_millis(300);
/// Between looks at a screen something should show on.
pub(crate) const LOOK_STEP: Duration = Duration::from_millis(400);
/// `agent.start` is sent again after this long, or on a new connection.
const START_EVERY: Millis = 60_000;
/// More texts and replies than this in `BURST_FOR` wait for the person's OK, as on the phone.
const BURST: usize = 20;
const BURST_FOR: Millis = 60_000;

pub(crate) type Done<T> = Result<T, ToolFail>;

pub(crate) fn fail<T>(message: impl Into<String>) -> Done<T> {
    Err(ToolFail::new(message))
}

/// Whether the phone refused because it is too old for the request, not because the app is off-limits.
pub(crate) fn too_old(error: &ToolFail) -> bool {
    error
        .failure
        .as_ref()
        .is_some_and(|failure| failure.code == "unsupported" && !failure.msg.to_lowercase().contains("payment and banking"))
}

/// The agent whose call it is.
#[derive(Clone)]
pub(crate) struct Caller {
    /// Its key's id: no other agent shares it, though two can share a name.
    pub id: String,
    pub name: String,
    /// The coding agent its key was made for, so the phone's status bar shows that agent's mark.
    pub app: Option<AgentAppId>,
}

#[derive(Clone, Copy)]
pub(crate) struct Turn<'a> {
    pub phone: &'a Arc<dyn Phone>,
    pub state: &'a Mutex<AgentState>,
    pub agent: &'a Caller,
    pub deps: &'a Deps,
    /// The tool this turn runs, for the timings.
    pub tool: &'a str,
    /// While do_steps plans a step after the first, whose screen may not be the last one read.
    pub later: bool,
}

/// What to act on.
#[derive(Clone, Copy, Default)]
pub(crate) struct Aim<'a> {
    pub element: Option<i64>,
    pub text: Option<&'a str>,
    pub x: Option<f64>,
    pub y: Option<f64>,
    /// x and y are the last screenshot's.
    pub on_screenshot: bool,
}

impl<'a> Aim<'a> {
    pub fn at(i: i64) -> Self {
        Self { element: Some(i), ..Self::default() }
    }

    pub fn element(args: &Fields) -> Self {
        Self { element: element(args), ..Self::default() }
    }

    pub fn element_or_text(args: &'a Fields) -> Self {
        Self { text: args.text("text"), ..Self::element(args) }
    }

    pub fn of(args: &'a Fields) -> Self {
        Self { x: args.num("x"), y: args.num("y"), on_screenshot: on_screenshot(args), ..Self::element_or_text(args) }
    }
}

pub(crate) fn element(args: &Fields) -> Option<i64> {
    args.get("element")?.as_i64()
}

pub(crate) fn on_screenshot(args: &Fields) -> bool {
    args.text("coords") == Some("screenshot")
}

/// What to act on as the phone takes it, and in words for the answer.
#[derive(Clone, Debug, PartialEq)]
pub(crate) struct Target {
    pub params: Fields,
    pub label: String,
}

impl Target {
    pub fn new(params: Value, label: String) -> Self {
        Self { params: fields(params), label }
    }
}

/// More to say on an action's first line, once its screen is known.
#[derive(Clone)]
pub(crate) enum Extra {
    None,
    /// A scroll that left the screen looking like this went nowhere.
    ScrolledFrom(Option<Arc<str>>),
    /// An app opened on a field that still holds old input; `fresh` was asked for already.
    Leftover {
        fresh: bool,
    },
}

/// An action's answer.
pub(crate) struct Acted {
    /// What was done, with its full stop.
    pub line: String,
    /// The screen after, as lines.
    pub after: Vec<String>,
    pub reply: Fields,
    /// The app the action's own screen showed, before an empty one was read again; `None` when it sent none.
    pub landed: Option<String>,
    /// The screen it ended on; `None` when it sent none.
    pub shown: Option<Arc<Screen>>,
}

impl Acted {
    pub fn text(self) -> String {
        std::iter::once(self.line).chain(self.after).collect::<Vec<_>>().join("\n")
    }
}

/// `line`, then the whole screen.
pub(crate) fn with_screen(line: &str, screen: &Screen) -> String {
    format!("{line}\n\n{}", render_screen(screen, false))
}

fn merged(mut params: Fields, more: Value) -> Fields {
    params.extend(fields(more));
    params
}

impl Turn<'_> {
    /// The agent's memory, for a moment: never held over a wait.
    pub fn state(&self) -> MutexGuard<'_, AgentState> {
        self.state.lock().unwrap_or_else(PoisonError::into_inner)
    }

    pub fn now(&self) -> Millis {
        self.deps.host.now()
    }

    pub async fn sleep(&self, time: Duration) {
        self.deps.host.sleep(time).await;
    }

    /// Waits a moment, then looks at the screen again.
    pub async fn look_again(&self) -> Done<Arc<Screen>> {
        self.sleep(LOOK_STEP).await;
        self.read_screen(false).await
    }

    pub fn has(&self, feature: Feature) -> bool {
        self.phone.has(feature)
    }

    /// Whether the phone said it takes `name` in an action.
    pub fn acts(&self, name: &str) -> bool {
        self.state().acts(name)
    }

    /// For a step that needs `agentDo`: a clear error on a phone without it.
    pub fn need_do(&self, tool: &str) -> Done<()> {
        if self.has(Feature::AgentDo) { Ok(()) } else { fail(needs_update(tool)) }
    }

    /// For a tool the phone takes once `agent.start` lists `act` (app actions, drawing).
    pub fn need_act(&self, act: &str, tool: &str) -> Done<()> {
        self.need_do(tool)?;
        if self.acts(act) { Ok(()) } else { fail(needs_update(tool)) }
    }

    /// A plain request; a refusal becomes the tool's error.
    pub async fn request(&self, t: &'static str, params: Value) -> Done<Fields> {
        self.request_for(t, fields(params), timeout_for(t)).await
    }

    pub async fn request_for(&self, t: &'static str, params: Fields, timeout: Duration) -> Done<Fields> {
        self.phone.request(t, params, timeout).await.map_err(failed)
    }

    /// `agent.start`, unless one went on this connection in the last minute.
    pub async fn start(&self) -> Done<StartInfo> {
        let session = self.phone.session();
        let now = self.now();
        let known = self
            .state()
            .started
            .as_ref()
            .filter(|started| started.session == session && now - started.at < START_EVERY)
            .map(|started| started.info.clone());
        match known {
            Some(info) => Ok(info),
            None => self.start_again().await,
        }
    }

    async fn start_again(&self) -> Done<StartInfo> {
        let mut params = json!({"agent": self.agent.name});
        if let Some(app) = self.agent.app.filter(|app| *app != AgentAppId::Other) {
            params["app"] = app.as_str().into();
        }
        let info = StartInfo::parse(&self.request("agent.start", params).await?);
        self.state().started = Some(Started { session: self.phone.session(), at: self.now(), info: info.clone() });
        Ok(info)
    }

    /// The display this agent's calls act on when it isn't the phone's screen: its own Dev Mode run's test display, or
    /// its background run's hidden one. The agent's key goes with it: two agents can share a name, and the phone keeps
    /// their displays apart by it.
    fn display(&self) -> Value {
        let key = &self.agent.id;
        if let Some(display) = self.deps.run_display(key) {
            return json!({"agent_key": key, "test_display": display});
        }
        match self.state().hidden {
            Some(display) => json!({"agent_key": key, "test_display": display, "hidden": true}),
            None => json!({}),
        }
    }

    async fn ask_as_agent(&self, t: &'static str, params: Fields) -> Result<Fields, Refused> {
        let params = merged(merged(params, self.display()), json!({"agent": self.agent.name}));
        let began = Instant::now();
        let reply = self.phone.request(t, params, timeout_for(t)).await?;
        let took = began.elapsed().as_secs_f64() * 1000.0;
        self.deps.times().add(if self.tool.is_empty() { t } else { self.tool }, took, reply.get("ms"));
        Ok(reply)
    }

    /// An `agent.*` request; when the phone has no session for it, one `agent.start` and one try more.
    pub async fn agent(&self, t: &'static str, params: Fields) -> Done<Fields> {
        let refused = match self.ask_as_agent(t, params.clone()).await {
            Ok(reply) => return Ok(reply),
            Err(refused) => refused,
        };
        // The phone ended this agent's background run (Stop, the setting, a long pause): later calls go to its screen.
        if refused.msg.starts_with(BACKGROUND_GONE) {
            self.state().hidden = None;
        }
        if refused.msg != NO_SESSION {
            return Err(failed(refused));
        }
        self.state().started = None;
        self.start_again().await?;
        self.ask_as_agent(t, params).await.map_err(failed)
    }

    /// A cue for the phone's pointer, on a phone that takes them: `done` pops a check when a result was checked, `carry`
    /// has clipboard text ride the pointer. Never waited on, and never fails the tool.
    pub fn cue(&self, cue: &str, text: Option<&str>) {
        if !self.acts("cue") {
            return;
        }
        let mut params = merged(fields(json!({"cue": cue, "agent": self.agent.name})), self.display());
        params.extend(text.map(|text| ("text".to_owned(), text.into())));
        tokio::spawn(self.phone.request("agent.cue", params, timeout_for("agent.cue")));
    }

    /// `line`, with a check popped on the phone when it says the result held.
    pub fn cue_checked(&self, line: &str) {
        if line.contains("; checked: ") {
            self.cue("done", None);
        }
    }

    /// Card numbers are the person's to give; a message that holds one doesn't go.
    pub fn check_secret(&self, text: &str) -> Done<()> {
        if !has_card_number(text) {
            return Ok(());
        }
        fail(format!(
            "{}. Card numbers, PINs, CVVs and passwords stay with them, so this wasn't sent. Ask the person to send it themselves. Don't look for another way to do it.",
            crate::phone::PERSON_STEP
        ))
    }

    /// Counts a send; past `BURST` in a minute, the person says whether it goes on.
    pub async fn count_send(&self) -> Done<()> {
        let now = self.now();
        let sent = {
            let sends = &mut self.state().sends;
            sends.retain(|at| now - at < BURST_FOR);
            sends.push(now);
            sends.len()
        };
        if sent <= BURST {
            return Ok(());
        }
        let action = format!("keep sending after {BURST} messages in a minute");
        if !self.agent("agent.ask", fields(json!({"action": action}))).await?.is("allowed") {
            return Err(ToolFail::new(crate::phone::explain(&Refused { code: "denied".into(), msg: "Not allowed on the phone".into() })));
        }
        self.state().sends.clear();
        Ok(())
    }

    // The screen.

    pub async fn read_screen(&self, all: bool) -> Done<Arc<Screen>> {
        let params = if all { json!({"all": true}) } else { json!({}) };
        let Some(screen) = parse_screen(Some(&self.agent("agent.screen", fields(params)).await?.into())) else {
            return fail("The phone sent a screen this version of CalmOS cannot read. Update CalmOS on the phone and on this computer.");
        };
        let screen = Arc::new(screen);
        self.state().remember(&screen, all);
        Ok(screen)
    }

    /// The screen's words. The agent saw no element lines, so the next action sends the whole screen.
    pub async fn read_text(&self) -> Done<String> {
        let screen = self.read_screen(false).await?;
        self.state().seen = None;
        Ok(screen_text(&screen))
    }

    /// Coordinates in screen pixels, from the agent's x and y.
    pub fn point(&self, x: f64, y: f64, on_screenshot: bool) -> Done<(i64, i64)> {
        let state = self.state();
        let scale = match state.shot {
            _ if !on_screenshot => 1.0,
            Some(scale) => scale,
            None => return fail("coords \"screenshot\" needs a screenshot first. Call screenshot, or give x and y in screen pixels."),
        };
        let (x, y) = (round(x * scale), round(y * scale));
        if let Some((w, h)) = state.size.filter(|(w, h)| x as f64 >= *w || y as f64 >= *h) {
            let hint = if on_screenshot { "" } else { " If you measured on a screenshot, pass coords \"screenshot\"." };
            return fail(format!("{x},{y} is off the screen, which is {}×{} pixels.{hint}", number_text(w), number_text(h)));
        }
        Ok((x, y))
    }

    /// What to act on, as the phone takes it; `None` when nothing was given.
    pub fn target(&self, aim: Aim) -> Done<Option<Target>> {
        if aim.x.is_some() != aim.y.is_some() {
            return fail("Give both x and y, or use element instead.");
        }
        if usize::from(aim.element.is_some()) + usize::from(aim.text.is_some()) + usize::from(aim.x.is_some()) > 1 {
            return fail("Give one target: element, text, or x and y.");
        }
        if let Some(i) = aim.element {
            return self.element_number(i).map(Some);
        }
        if let Some(text) = aim.text {
            // A view id given as text ("login_phone_field"): the phone finds it by id, where no element shows those
            // words. Not for a later step, whose screen may not be the last one read: the phone falls back to ids itself.
            let id = trim(text);
            return Ok(Some(if !self.later && id_only(self.state().nodes(), id) {
                Target::new(json!({"view_id": id}), format!("the element with id {}", quoted(id)))
            } else {
                Target::new(json!({"text": text}), format!("the element matching {}", quoted(text)))
            }));
        }
        let (Some(x), Some(y)) = (aim.x, aim.y) else { return Ok(None) };
        let (x, y) = self.point(x, y, aim.on_screenshot)?;
        Ok(Some(Target::new(json!({"x": x, "y": y}), format!("{x},{y}"))))
    }

    fn element_number(&self, i: i64) -> Done<Target> {
        let state = self.state();
        let Some(snap) = state.snap else {
            return fail("Element numbers come from read_screen. Call read_screen first, then use a number from it.");
        };
        let Some(screen) = &state.screen else { return Ok(Target::new(json!({"i": i, "snap": snap}), format!("[{i}]"))) };
        if let Some(node) = screen.node(i) {
            return Ok(element_target(&state, screen, node));
        }
        // A number from the screen before the last one: found again by its words, where exactly one element shows them (as
        // the phone's own check does), on the last screen or, for a later step of do_steps, on the phone.
        if let Some(old) = state.prev.as_ref().and_then(|prev| prev.node(i))
            && let Some(words) = old.words().or(old.hint.as_deref())
        {
            if self.later {
                if state.acts("was") {
                    let params = json!({"i": i, "snap": state.prev_snap, "was": short(words, 300)});
                    return Ok(Target::new(params, node_label(old, None)));
                }
            } else {
                let want = trim(words).to_lowercase();
                let says =
                    |node: &&Node| [&node.text, &node.desc, &node.hint].into_iter().flatten().any(|w| trim(w).to_lowercase() == want);
                let mut same = screen.nodes.iter().filter(says);
                if let (Some(node), None) = (same.next(), same.next()) {
                    return Ok(element_target(&state, screen, node));
                }
            }
        }
        fail(format!("There is no element [{i}] on the last screen read. Use a number from the latest screen, or its text."))
    }

    /// Element `node` of the last screen as a target.
    pub fn at_node(&self, node: &Node) -> Target {
        let state = self.state();
        match &state.screen {
            Some(screen) => element_target(&state, screen, node),
            None => Target::new(json!({"i": node.i, "snap": state.snap}), node_label(node, None)),
        }
    }

    // Acting.

    /// One `agent.act`, answered with what was done and the settled screen.
    pub async fn act(&self, plan: &Plan, settle: bool, extra: Extra) -> Done<Acted> {
        for step in &plan.pre {
            self.act_request(step.clone(), true).await?;
        }
        let reply = self.act_request(plan.params.clone(), settle).await?;
        let own = parse_screen(reply.get("screen"));
        let landed = own.as_ref().map(|screen| screen.pkg.clone());
        let shown = self.refill(own, settle).await?;
        let (line, after) = self.after_act(&plan.said.text(&reply), &reply, shown.as_ref(), settle, extra);
        Ok(Acted { line, after, reply, landed, shown })
    }

    /// Taps element `i` of the last screen, and gives the screen after.
    pub async fn press(&self, i: i64) -> Done<Arc<Screen>> {
        let plan = Plan::touch(self.target(Aim::at(i))?.expect("an element was given"), false);
        match self.act(&plan, true, Extra::None).await?.shown {
            Some(screen) => Ok(screen),
            None => self.read_screen(false).await,
        }
    }

    /// One `agent.act`. A phone without `agentDo` takes the request number ("id") for a view id when an action has no
    /// element, so there it goes as a batch of one step, whose steps carry no id, and the batch's answer is read as an
    /// act's. A phone too old for batches gets the plain act.
    pub async fn act_request(&self, params: Fields, settle: bool) -> Done<Fields> {
        let plain = merged(params.clone(), json!({"settle": settle}));
        if self.has(Feature::AgentDo) {
            return self.agent("agent.act", plain).await;
        }
        let step = if settle { params } else { plain.clone() };
        let mut reply = match self.agent("agent.batch", fields(json!({"steps": [step]}))).await {
            Err(error) if too_old(&error) => return self.agent("agent.act", plain).await,
            reply => reply?,
        };
        let Some(mut step) = reply.items("steps").first().map(|step| (*step).clone()) else {
            return fail("The phone did not run it. Read the screen and try again.");
        };
        if let Some(refused) = step_error(&step) {
            return Err(failed(refused));
        }
        for key in ["screen", "blocked"] {
            step.extend(reply.shift_remove(key).map(|value| (key.to_owned(), value)));
        }
        Ok(step)
    }

    /// `screen`, read again up to twice when it came back with no elements: an app still drawing its next page shows none
    /// for a moment.
    pub async fn refill(&self, mut screen: Option<Screen>, settle: bool) -> Done<Option<Arc<Screen>>> {
        for _ in 0..EMPTY_READS {
            if !settle || screen.as_ref().is_none_or(|screen| !screen.nodes.is_empty()) {
                break;
            }
            self.sleep(EMPTY_WAIT).await;
            screen = parse_screen(Some(&self.agent("agent.screen", Fields::new()).await?.into()));
        }
        Ok(screen.map(Arc::new))
    }

    pub fn after_act(&self, done: &str, reply: &Fields, screen: Option<&Arc<Screen>>, settle: bool, extra: Extra) -> (String, Vec<String>) {
        let mut line = format!("{done}.");
        let (shown, after) = self.screen_after(reply, screen, settle);
        let extra = match extra {
            Extra::ScrolledFrom(before) if shown && before.is_some() && before == self.state().look => {
                Some("Nothing changed: this is probably the end in that direction.".into())
            }
            Extra::Leftover { fresh } if shown => self.leftover(fresh),
            _ => None,
        };
        if let Some(extra) = extra {
            line = format!("{line} {extra}");
        }
        (line, after)
    }

    /// The lines that follow an action: the new screen (or its changes), or why there is none. True when it is shown.
    pub fn screen_after(&self, reply: &Fields, screen: Option<&Arc<Screen>>, settle: bool) -> (bool, Vec<String>) {
        let mut state = self.state();
        if let Some(blocked) = reply.text("blocked").filter(|blocked| !blocked.is_empty()) {
            state.forget_screen();
            let blocked = blocked.trim_end_matches(|c| c == '.' || crate::text::is_space(c));
            let line = format!(
                "{blocked}. The screen now shows an app agents can't use. Use navigate with back or home to leave it, or tell the person."
            );
            return (false, vec![String::new(), line]);
        }
        let Some(screen) = screen else {
            let line = if settle {
                "Call read_screen to see the screen now."
            } else {
                "The screen was not read. Call read_screen before using element numbers again."
            };
            return (false, vec![line.into()]);
        };
        let changes = render_changes(state.seen.as_ref(), screen);
        let mut lines = vec![String::new()];
        // The keyboard opening or closing moves the fields under it, and numbers them again.
        if changes.is_none() && state.keyboard.is_some_and(|before| before != screen.keyboard) {
            let went = if screen.keyboard { "opened" } else { "closed" };
            lines.push(format!("The keyboard {went}, so element numbers changed: use the ones below."));
        }
        state.remember(screen, false);
        lines.push(changes.unwrap_or_else(|| render_screen(screen, false)));
        (true, lines)
    }
}

/// Why a step of a batch failed, when it did.
pub(crate) fn step_error(step: &Fields) -> Option<Refused> {
    Some(Refused { msg: step.text("error")?.to_owned(), code: step.text("code").unwrap_or("failed").to_owned() })
}

/// Element `node`, with its words (or a field's hint) for a phone that finds it again by them once the screen moved.
fn element_target(state: &AgentState, screen: &Screen, node: &Node) -> Target {
    let was = node.words().or(node.hint.as_deref());
    let row = if was.is_none() { row_words(&screen.nodes, node.i) } else { None };
    let mut params = json!({"i": node.i, "snap": state.snap});
    if let Some(was) = was.filter(|_| state.acts("was")) {
        params["was"] = short(was, 300).into();
    }
    Target::new(params, node_label(node, row))
}

/// Whether `text` is the id of an element and in the words of none.
fn id_only(nodes: &[Node], text: &str) -> bool {
    let want = text.to_lowercase();
    let said = |node: &Node| [&node.text, &node.desc, &node.hint].into_iter().flatten().any(|w| w.to_lowercase().contains(&want));
    let named = |node: &Node| {
        let id = node.id.as_deref().unwrap_or_default().to_lowercase();
        id == want || id.strip_suffix(&want).is_some_and(|rest| rest.ends_with('/'))
    };
    !want.is_empty() && !nodes.iter().any(said) && nodes.iter().any(named)
}

impl DevTurn for Turn<'_> {
    fn request(&self, t: &'static str, params: Fields, timeout: Option<Duration>) -> Boxed<'_, Done<Fields>> {
        Box::pin(self.request_for(t, params, timeout.unwrap_or_else(|| timeout_for(t))))
    }

    fn agent(&self, t: &'static str, params: Fields) -> Boxed<'_, Done<Fields>> {
        Box::pin(Turn::agent(self, t, params))
    }

    fn tell(&self, t: &'static str, params: Fields) {
        let params = merged(merged(params, self.display()), json!({"agent": self.agent.name}));
        tokio::spawn(self.phone.request(t, params, timeout_for(t)));
    }

    fn acts(&self, act: &str) -> bool {
        Turn::acts(self, act)
    }

    fn open_package<'a>(&'a self, pkg: &'a str) -> Boxed<'a, Done<String>> {
        Box::pin(self.open_test_app(pkg))
    }
}
