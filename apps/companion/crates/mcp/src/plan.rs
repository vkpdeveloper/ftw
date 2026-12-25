//! What each screen action asks of the phone, whether it goes alone or as a step of `do_steps`.

use std::collections::HashSet;

use calm_mcp_dev::apps::{self, PhoneApp};
use calm_types::protocol::Feature;
use serde_json::{Value, json};
use url::Url;

use crate::browser::address_bar;
use crate::needs::{missing_feature, needs_update};
use crate::screen::{Node, find_nodes, node_label};
use crate::text::{Fields, Read, encode_component, fields, number, quoted, round, short, trim};
use crate::turn::{Aim, Done, Target, Turn, element, fail, on_screenshot};
use crate::words::{duration, note_lines, plural};

pub(crate) const MAPS: &str = "com.google.android.apps.maps";
const YOUTUBE: &str = "com.google.android.youtube";
const PLAY: &str = "com.android.vending";

/// Settings pages `open_settings` opens, and their names on the phone.
pub(crate) const SETTINGS_PAGES: [(&str, &str); 11] = [
    ("about", "About phone"),
    ("wifi", "Wi-Fi"),
    ("bluetooth", "Bluetooth"),
    ("display", "Display"),
    ("sound", "Sound"),
    ("battery", "Battery"),
    ("storage", "Storage"),
    ("date", "Date and time"),
    ("language", "Languages"),
    ("apps", "Apps"),
    ("main", "Settings"),
];

/// What a screen action asks of the phone (`agent.act`'s fields, or a `do_steps` step), and what comes with it.
#[derive(Default)]
pub(crate) struct Plan {
    pub params: Fields,
    pub said: Said,
    /// Phone steps that go first, such as a tap on the field to type into on a phone that can't find it by its words.
    pub pre: Vec<Fields>,
    /// The text field typed into, as the last screen showed it, when known.
    pub field: Option<Node>,
    /// Work after the step that a batch can't carry: `do_steps` ends a batch at such a step.
    pub follow: Option<Follow>,
    /// A `do_steps` step done here, with no phone step.
    pub local: Option<Local>,
}

/// What to tell the agent once done.
pub(crate) enum Said {
    Plain(String),
    /// An app was opened: how many app actions it has is worth a mention.
    Opened {
        said: String,
        app: PhoneApp,
    },
    /// The app that took it goes between the two parts: the one the phone names, else `app`.
    By {
        before: String,
        after: String,
        app: Option<PhoneApp>,
    },
    /// A control was set: the phone says to what.
    Set {
        label: String,
        value: String,
    },
}

impl Default for Said {
    fn default() -> Self {
        Self::Plain(String::new())
    }
}

/// The check or work that follows a step. Its line replaces the step's.
pub(crate) enum Follow {
    /// `what` ("a 5 min timer") is counting down from `total` seconds.
    Timer { what: String, total: i64 },
    /// The results for `query` loaded.
    Results { query: String },
    /// `app` shows `query`.
    Search { app: PhoneApp, query: String },
    /// Maps shows a distance.
    Route,
    /// The note is saved in `app`; `typed` holds its own lines.
    Note { app: PhoneApp, typed: HashSet<String> },
    /// A calculator's old sum is cleared.
    ClearSum,
}

pub(crate) enum Local {
    ReadText,
    ReadScreen { all: bool },
    Clipboard(String),
    Status,
}

impl Local {
    /// Whether it gave the screen's words: a `do_steps` call that ends on it sends no screen after.
    pub fn reads(&self) -> bool {
        matches!(self, Self::ReadText | Self::ReadScreen { .. })
    }
}

pub(crate) fn app_name(app: &PhoneApp) -> String {
    format!("{} ({})", app.label, app.pkg)
}

/// The app that took an intent, from the reply's "to", as "Chrome (com.android.chrome)".
fn handler(reply: &Fields) -> Option<String> {
    let to = reply.fields("to")?;
    let (pkg, app) = (to.said("pkg"), to.said("app"));
    match (pkg.as_str(), app.as_str()) {
        ("android", _) => Some("the app chooser now on screen".into()),
        ("", "") => None,
        ("", app) => Some(app.into()),
        (pkg, app) if app.is_empty() || app == pkg => Some(pkg.into()),
        (pkg, app) => Some(format!("{app} ({pkg})")),
    }
}

impl Said {
    /// What was done, worded from the phone's reply.
    pub fn text(&self, reply: &Fields) -> String {
        match self {
            Self::Plain(said) => said.clone(),
            Self::Opened { said, app } => {
                let count = reply.count("actions");
                if count < 1.0 {
                    return said.clone();
                }
                let count = round(count).unsigned_abs() as usize;
                format!("{said}. {} has {count} app action{}: app_actions lists them", app.label, plural(count))
            }
            Self::By { before, after, app } => {
                let by = handler(reply).or_else(|| app.as_ref().map(app_name));
                format!("{before}{}{after}", by.as_deref().unwrap_or("the phone"))
            }
            Self::Set { label, value } => {
                let now = reply.said("value");
                format!("Set {label} to {}", quoted(if now.is_empty() { value } else { &now }))
            }
        }
    }
}

impl Plan {
    fn new(params: Value, said: String) -> Self {
        Self { params: fields(params), said: Said::Plain(said), ..Self::default() }
    }

    fn local(local: Local) -> Self {
        Self { local: Some(local), ..Self::default() }
    }

    /// The same plan, aimed at `target`.
    fn at(mut self, target: Option<Target>) -> Self {
        self.params.extend(target.into_iter().flat_map(|target| target.params));
        self
    }

    fn then(self, follow: Follow) -> Self {
        Self { follow: Some(follow), ..self }
    }

    pub fn touch(target: Target, long: bool) -> Self {
        let (action, did) = if long { ("long_press", "Long pressed") } else { ("tap", "Tapped") };
        Self::new(json!({"action": action}), format!("{did} {}", target.label)).at(Some(target))
    }

    /// An address opened in place of an address bar that wouldn't take Enter.
    pub fn view(url: &str, pkg: Option<String>, said: String) -> Self {
        let mut plan = Self::new(json!({"action": "intent", "kind": "view", "url": url}), said);
        plan.params.extend(pkg.filter(|pkg| !pkg.is_empty()).map(|pkg| ("pkg".to_owned(), pkg.into())));
        plan
    }
}

/// A link the phone may open: http or https, and geo when `geo`.
pub(crate) fn check_link(raw: &str, geo: bool) -> Done<String> {
    let Ok(url) = Url::parse(trim(raw)) else { return fail("That is not a link. Give a full http or https address.") };
    match url.scheme() {
        "http" | "https" => Ok(url.into()),
        "geo" if geo => Ok(url.into()),
        _ if geo => fail("Only http, https and geo links can be opened."),
        _ => fail("Only http and https links can be opened."),
    }
}

fn google(query: &str) -> String {
    format!("https://www.google.com/search?q={}", encode_component(query))
}

/// An address to open, or a Google search for the words.
pub(crate) fn address_or_search(typed: &str) -> String {
    crate::browser::typed_address(typed).unwrap_or_else(|| google(typed))
}

/// The label a timer, alarm or note has, as the answer adds it.
fn labelled(label: &str) -> String {
    if label.is_empty() { String::new() } else { format!(" {}", quoted(label)) }
}

impl Turn<'_> {
    pub fn plan_touch(&self, args: &Fields) -> Done<Plan> {
        let long = args.is("long");
        let Some(target) = self.target(Aim::of(args))? else {
            let verb = if long { "press" } else { "tap" };
            return fail(format!("Say what to {verb}: element (its number on the latest screen), text (its words), or both x and y."));
        };
        Ok(Plan::touch(target, long))
    }

    pub fn plan_type(&self, args: &Fields) -> Done<Plan> {
        let into = trim(args.text("into").unwrap_or_default());
        let element = element(args);
        if !into.is_empty() && element.is_some() {
            return fail("Give element or into, not both.");
        }
        let mut target = self.target(Aim::element(args))?;
        let mut field = element.and_then(|i| self.state().node(i).cloned());
        let mut pre = Vec::new();
        if !into.is_empty() {
            // A field on the last screen, by its words, hint or id, unless an earlier step moved on from it; else the phone
            // finds it, or a tap on it goes first.
            field = if self.later { None } else { find_nodes(self.state().nodes(), into).into_iter().find(|node| node.edit).cloned() };
            let label = format!("the field matching {}", quoted(into));
            target = Some(match &field {
                Some(field) => self.at_node(field),
                None if self.acts("into") => Target::new(json!({"into": into}), label),
                None => {
                    pre.push(fields(json!({"action": "tap", "text": into})));
                    Target::new(json!({}), label)
                }
            });
        }
        if target.is_none() {
            field = self.state().nodes().iter().find(|node| node.edit && node.focus).cloned();
        }
        let text = args.text("text").unwrap_or_default();
        let replace = args.flag("replace") != Some(false);
        let submit = args.is("submit");
        let label = target.as_ref().map_or("the focused field", |target| &target.label);
        let plan = if text.is_empty() && replace && !submit {
            Plan::new(json!({"action": "clear"}), format!("Cleared {label}"))
        } else {
            let into = target.as_ref().map_or_else(String::new, |_| format!(" into {label}"));
            let said = format!(
                "{} {}{into}{}",
                if replace { "Typed" } else { "Added" },
                quoted(&short(text, 80)),
                if submit { " and pressed Enter" } else { "" }
            );
            Plan::new(json!({"action": "type", "text": text, "replace": replace, "submit": submit}), said)
        };
        Ok(Plan { pre, field, ..plan.at(target) })
    }

    pub fn plan_scroll(&self, args: &Fields) -> Done<Plan> {
        let target = self.target(Aim::element_or_text(args))?;
        let direction = args.text("direction").unwrap_or_default();
        let amount = if args.text("amount") == Some("half") { "half" } else { "page" };
        let place = target.as_ref().map_or_else(String::new, |target| format!(" in {}", target.label));
        Ok(Plan::new(json!({"action": "scroll", "direction": direction, "amount": amount}), format!("Scrolled {direction}{place}"))
            .at(target))
    }

    pub fn plan_key(&self, args: &Fields) -> Plan {
        let key = args.text("key").unwrap_or_default();
        Plan::new(json!({"action": "key", "key": key}), format!("Pressed {key}"))
    }

    pub fn plan_nav(&self, args: &Fields) -> Plan {
        let nav = args.text("action").unwrap_or_default();
        Plan::new(json!({"action": "nav", "nav": nav}), format!("Pressed {}", nav.replacen('_', " ", 1)))
    }

    /// `open_app`'s app, found by name or package. `fresh` starts it at its first screen, where the phone can.
    pub async fn plan_open(&self, query: &str, fresh: bool) -> Done<(Plan, PhoneApp)> {
        let (app, note) = self.find_app(query, "open_app").await?;
        let restart = match fresh {
            false => "",
            true if self.acts("fresh") => " from its first screen",
            true => ". CalmOS on this phone can't restart apps yet, so it may show what was left there",
        };
        let said = format!("{}{restart}", note.unwrap_or_else(|| format!("Opened {}", app_name(&app))));
        let mut params = fields(json!({"action": "open", "pkg": app.pkg}));
        if fresh {
            params.insert("fresh".into(), true.into());
        }
        Ok((Plan { params, said: Said::Opened { said, app: app.clone() }, ..Plan::default() }, app))
    }

    /// The app `query` names, through the app list; without it, a package name or a well-known app's. `tool` names what
    /// to call again. The note says when the app has another name than the one asked for.
    pub async fn find_app(&self, query: &str, tool: &str) -> Done<(PhoneApp, Option<String>)> {
        if self.has(Feature::Apps) {
            let mut found = apps::resolve_app(&self.apps(false).await?, query);
            // Installed since the list was read: ask once more.
            if found.is_err() && self.state().apps.as_ref().is_some_and(|known| self.now() - known.at > 2_000) {
                found = apps::resolve_app(&self.apps(true).await?, query);
            }
            return match found {
                Ok(found) => Ok((found.app, found.note)),
                Err(error) => fail(error.replacen("Call open_app again", &format!("Call {tool} again"), 1)),
            };
        }
        let Some(pkg) = apps::known_package(query) else {
            let missing = missing_feature(Feature::Apps, &self.deps.host.computer_name());
            return fail(format!("{missing} Or call {tool} with the app's package name."));
        };
        Ok((PhoneApp { pkg, label: trim(query).to_owned() }, None))
    }

    async fn find_named(&self, args: &Fields, tool: &str) -> Done<Option<PhoneApp>> {
        match args.text("app") {
            Some(app) => Ok(Some(self.find_app(app, tool).await?.0)),
            None => Ok(None),
        }
    }

    /// An intent (protocol.md, section 3) for `app`, or any app; the one that took it is named between `before` and `after`.
    fn plan_intent(&self, tool: &str, params: Value, before: String, after: &str, app: Option<PhoneApp>) -> Done<Plan> {
        self.need_do(tool)?;
        let mut params = fields(params);
        params.insert("action".into(), "intent".into());
        Ok(Plan { params, said: Said::By { before, after: after.into(), app }, ..Plan::default() })
    }

    /// The same, sent to `app` when one was picked.
    fn plan_view(&self, tool: &str, url: &str, before: String, app: Option<PhoneApp>) -> Done<Plan> {
        let mut params = json!({"kind": "view", "url": url});
        if let Some(app) = &app {
            params["pkg"] = app.pkg.as_str().into();
        }
        self.plan_intent(tool, params, before, "", app)
    }

    pub fn plan_timer(&self, args: &Fields) -> Done<Plan> {
        let total = round(args.count("hours") * 3600.0 + args.count("minutes") * 60.0 + args.count("seconds"));
        if total < 1 {
            return fail("Give the timer a length: hours, minutes and/or seconds, such as {minutes: 5}.");
        }
        if total > 86_400 {
            return fail("A timer can run at most 24 hours.");
        }
        let label = trim(args.text("label").unwrap_or_default());
        let what = format!("a {} timer{}", duration(total), labelled(label));
        let mut params = json!({"kind": "timer", "seconds": total, "show": args.flag("show") != Some(false)});
        if !label.is_empty() {
            params["message"] = label.into();
        }
        Ok(self.plan_intent("set_timer", params, "Asked ".into(), &format!(" to start {what}"), None)?.then(Follow::Timer { what, total }))
    }

    pub fn plan_alarm(&self, args: &Fields) -> Done<Plan> {
        let (hour, minute) = (round(args.count("hour")), round(args.count("minute")));
        let label = trim(args.text("label").unwrap_or_default());
        let mut params = json!({"kind": "alarm", "hour": hour, "minutes": minute, "show": args.flag("show") != Some(false)});
        if !label.is_empty() {
            params["message"] = label.into();
        }
        self.plan_intent("set_alarm", params, format!("Set an alarm for {hour:02}:{minute:02}{} with ", labelled(label)), "", None)
    }

    pub async fn plan_search(&self, args: &Fields) -> Done<Plan> {
        self.need_do("web_search")?;
        let query = trim(args.text("query").unwrap_or_default());
        let app = self.find_named(args, "web_search").await?;
        let plan = self.plan_view("web_search", &google(query), format!("Searched Google for {} in ", quoted(&short(query, 80))), app)?;
        Ok(plan.then(Follow::Results { query: query.into() }))
    }

    pub async fn plan_app_search(&self, args: &Fields) -> Done<Plan> {
        self.need_do("search_in_app")?;
        let query = trim(args.text("query").unwrap_or_default());
        let (app, _) = self.find_app(args.text("app").unwrap_or_default(), "search_in_app").await?;
        let q = encode_component(query);
        let url = match app.pkg.as_str() {
            YOUTUBE => Some(format!("https://www.youtube.com/results?search_query={q}")),
            PLAY => Some(format!("https://play.google.com/store/search?q={q}")),
            MAPS => Some(format!("https://www.google.com/maps/search/?api=1&query={q}")),
            _ => None,
        };
        let params = match url {
            Some(url) => json!({"kind": "view", "url": url, "pkg": app.pkg}),
            None => json!({"kind": "search", "query": query, "pkg": app.pkg}),
        };
        let after = format!(" to search for {}", quoted(&short(query, 80)));
        let plan = self.plan_intent("search_in_app", params, "Asked ".into(), &after, Some(app.clone()))?;
        Ok(plan.then(Follow::Search { app, query: query.into() }))
    }

    pub async fn plan_directions(&self, args: &Fields) -> Done<Plan> {
        self.need_do("directions")?;
        let to = trim(args.text("to").unwrap_or_default());
        let from = trim(args.text("from").unwrap_or_default());
        let mode = args.text("mode").filter(|mode| !mode.is_empty()).unwrap_or("driving");
        let (origin, from) = match from {
            "" => (String::new(), String::new()),
            from => (format!("&origin={}", encode_component(from)), format!("from {} ", quoted(&short(from, 60)))),
        };
        let url = format!("https://www.google.com/maps/dir/?api=1{origin}&destination={}&travelmode={mode}", encode_component(to));
        let maps = if self.has(Feature::Apps) && self.apps(false).await?.iter().any(|app| app.pkg == MAPS) {
            Some(PhoneApp { pkg: MAPS.into(), label: "Maps".into() })
        } else {
            None
        };
        let said = format!("Opened {mode} directions {from}to {} in ", quoted(&short(to, 60)));
        Ok(self.plan_view("directions", &url, said, maps)?.then(Follow::Route))
    }

    pub async fn plan_note(&self, args: &Fields) -> Done<Plan> {
        self.need_do("create_note")?;
        let app = match self.find_named(args, "create_note").await? {
            Some(app) => app,
            None if !self.has(Feature::Apps) => {
                let missing = missing_feature(Feature::Apps, &self.deps.host.computer_name());
                return fail(format!("{missing} Or pass app with the notes app's package name."));
            }
            None => match apps::app_of_kind(&self.apps(false).await?, "notes app") {
                Some(app) => app.clone(),
                None => return fail("No notes app is on the phone. Pass app with the app to write in, or ask the person which to use."),
            },
        };
        let text = args.text("text").unwrap_or_default();
        let title = trim(args.text("title").unwrap_or_default());
        let mut params = json!({"kind": "share", "pkg": app.pkg, "text": text});
        if !title.is_empty() {
            params["subject"] = title.into();
        }
        let after = ". If it shows Save, Done or a tick, tap it to keep the note";
        let plan = self.plan_intent("create_note", params, "Opened a new note with the text in ".into(), after, Some(app.clone()))?;
        Ok(plan.then(Follow::Note { app, typed: note_lines(title, text) }))
    }

    pub fn plan_settings(&self, args: &Fields) -> Done<Plan> {
        let page = args.text("page").unwrap_or_default();
        let Some((_, name)) = SETTINGS_PAGES.iter().find(|(known, _)| *known == page) else {
            return fail(format!("Say which page: {}.", SETTINGS_PAGES.map(|(page, _)| page).join(", ")));
        };
        self.need_do("open_settings")?;
        // Some makers' About page shows their own version, not Android's: the phone's own answer goes with it.
        let about =
            self.state().started.as_ref().filter(|_| page == "about").map_or_else(String::new, |started| started.info.android_line());
        let place = if page == "main" { "Settings".to_owned() } else { format!("the {name} page of Settings") };
        let about = if about.is_empty() { about } else { format!(". The phone says: {about}") };
        Ok(Plan::new(json!({"action": "intent", "kind": "settings", "page": page}), format!("Opened {place}{about}")))
    }

    pub async fn plan_app_action(&self, args: &Fields) -> Done<Plan> {
        self.need_act("appActions", "run_app_action")?;
        let (app, _) = self.find_app(args.text("app").unwrap_or_default(), "run_app_action").await?;
        let id = trim(args.text("id").unwrap_or_default());
        // action_id: a request's own number goes out as id and replaces it there. id stays for phones that read only id,
        // which still find it in a do_steps step (no request number).
        let mut params = fields(json!({"action": "app_action", "pkg": app.pkg, "action_id": id, "id": id}));
        params.extend(args.fields("params").filter(|given| !given.is_empty()).map(|given| ("params".to_owned(), given.clone().into())));
        let said = Said::By { before: format!("Started {id} in "), after: String::new(), app: Some(app) };
        Ok(Plan { params, said, ..Plan::default() })
    }

    pub fn plan_set(&self, args: &Fields) -> Done<Plan> {
        self.need_do("set_value")?;
        let Some(target) = self.target(Aim::element_or_text(args))? else {
            return fail("Say which control to set: element (its number on the latest screen) or text (its words).");
        };
        let value = args.text("value").unwrap_or_default().to_owned();
        let mut params = target.params;
        params.extend(fields(json!({"action": "set", "value": value})));
        Ok(Plan { params, said: Said::Set { label: target.label, value }, ..Plan::default() })
    }

    /// `open_link` with `agentDo`: a view intent, in an app or a new tab if asked.
    pub async fn plan_link(&self, args: &Fields) -> Done<Plan> {
        self.need_do("open_link")?;
        let url = check_link(args.text("url").unwrap_or_default(), true)?;
        let app = self.find_named(args, "open_link").await?;
        let tab = args.is("new_tab");
        let said = format!("Opened {}{} in ", short(&url, 120), if tab { " in a new tab" } else { "" });
        let mut plan = self.plan_view("open_link", &url, said, app)?;
        plan.params.insert("new_tab".into(), tab.into());
        Ok(plan)
    }

    pub fn plan_swipe(&self, args: &Fields) -> Done<Plan> {
        if let Some(zoom) = args.text("zoom").filter(|zoom| !zoom.is_empty()) {
            return self.plan_pinch(zoom, args);
        }
        let ms = number(args.num("duration_ms").unwrap_or(300.0));
        let swipe = |[x1, y1, x2, y2]: [i64; 4], said| {
            Plan::new(json!({"action": "swipe", "x1": x1, "y1": y1, "x2": x2, "y2": y2, "ms": ms}), said)
        };
        let direction = args.text("direction").unwrap_or_default();
        let element = element(args);
        if !direction.is_empty() {
            // The finger goes across the middle 40% of the element, or of the screen.
            let state = self.state();
            let node = element.and_then(|i| state.node(i));
            if let (Some(i), None) = (element, node) {
                return fail(format!("There is no element [{i}] on the last screen read. Use a number from the latest screen."));
            }
            let size = state.size.or_else(|| state.started.as_ref()?.info.size());
            let Some([l, t, r, b]) = node.map(|node| node.b).or_else(|| size.map(|(w, h)| [0.0, 0.0, w, h])) else {
                return fail("The screen size is not known yet. Call read_screen first.");
            };
            let (cx, cy) = (round((l + r) / 2.0), round((t + b) / 2.0));
            let (dx, dy) = (round((r - l) * 0.2), round((b - t) * 0.2));
            let way = match direction {
                "up" => [cx, cy + dy, cx, cy - dy],
                "down" => [cx, cy - dy, cx, cy + dy],
                "left" => [cx + dx, cy, cx - dx, cy],
                _ => [cx - dx, cy, cx + dx, cy],
            };
            let place = node.map_or_else(String::new, |node| format!(" on {}", node_label(node, None)));
            return Ok(swipe(way, format!("Swiped {direction}{place}")));
        }
        if element.is_some() {
            return fail("Give direction with element: up, down, left or right.");
        }
        let [Some(x1), Some(y1), Some(x2), Some(y2)] = ["x1", "y1", "x2", "y2"].map(|key| args.num(key)) else {
            return fail("Give direction (up, down, left or right), or x1, y1, x2 and y2.");
        };
        let (x1, y1) = self.point(x1, y1, on_screenshot(args))?;
        let (x2, y2) = self.point(x2, y2, on_screenshot(args))?;
        Ok(swipe([x1, y1, x2, y2], format!("Swiped from {x1},{y1} to {x2},{y2}")))
    }

    /// Two fingers pinch apart (in) or together (out), round the element, x1,y1 or the screen's middle.
    fn plan_pinch(&self, zoom: &str, args: &Fields) -> Done<Plan> {
        if !self.acts("pinch") {
            return fail("Pinching needs a newer CalmOS on the phone: ask the person to update it.");
        }
        // An element goes as act's own target fields, so the phone finds it again (or refuses it) when a step before moved it.
        let element = self.target(Aim::element(args))?;
        let place = element.as_ref().map_or_else(String::new, |target| format!(" on {}", target.label));
        let at = match (element, args.num("x1"), args.num("y1")) {
            (None, Some(x), Some(y)) => {
                self.target(Aim { x: Some(x), y: Some(y), on_screenshot: on_screenshot(args), ..Aim::default() })?
            }
            (element, ..) => element,
        };
        Ok(Plan::new(json!({"action": "pinch", "zoom": zoom}), format!("Pinched to zoom {zoom}{place}")).at(at))
    }

    /// `wait` as a step: the phone waits, and reads the screen until the text shows.
    fn plan_wait(args: &Fields) -> Plan {
        let ms = args.num("ms").unwrap_or(1000.0);
        let mut plan = Plan::new(json!({"action": "wait", "ms": number(ms)}), format!("Waited {ms} ms"));
        if let Some(until) = args.text("until_text") {
            plan.params.insert("until".into(), until.into());
            plan.said = Said::Plain(format!("{} showed", quoted(until)));
        }
        plan
    }

    /// A `do_steps` step's plan. `tool` is one of its tools, and `args` are checked.
    pub async fn plan(&self, tool: &str, args: &Fields) -> Done<Plan> {
        match tool {
            "swipe" => self.plan_swipe(args),
            "set_value" => self.plan_set(args),
            "open_link" => self.plan_link(args).await,
            "set_timer" => self.plan_timer(args),
            "set_alarm" => self.plan_alarm(args),
            "web_search" => self.plan_search(args).await,
            "search_in_app" => self.plan_app_search(args).await,
            "directions" => self.plan_directions(args).await,
            "create_note" => self.plan_note(args).await,
            "open_settings" => self.plan_settings(args),
            "tap" => self.plan_touch(args),
            "type_text" => self.plan_type(args),
            "scroll" => self.plan_scroll(args),
            "press_key" => Ok(self.plan_key(args)),
            "navigate" => Ok(self.plan_nav(args)),
            "open_app" => {
                let fresh = args.is("fresh");
                let (plan, app) = self.plan_open(args.text("app").unwrap_or_default(), fresh).await?;
                Ok(if fresh && apps::is_kind(&app.pkg, "calculator") { plan.then(Follow::ClearSum) } else { plan })
            }
            "wait" => Ok(Self::plan_wait(args)),
            "read_screen" if args.flag("text_only") == Some(false) => Ok(Plan::local(Local::ReadScreen { all: args.is("all") })),
            "read_screen" => Ok(Plan::local(Local::ReadText)),
            "set_clipboard" if !self.has(Feature::Clipboard) => fail(missing_feature(Feature::Clipboard, &self.deps.host.computer_name())),
            "set_clipboard" => Ok(Plan::local(Local::Clipboard(args.text("text").unwrap_or_default().to_owned()))),
            "phone_status" => Ok(Plan::local(Local::Status)),
            "run_app_action" => self.plan_app_action(args).await,
            _ => fail(needs_update(tool)),
        }
    }
}

impl Plan {
    /// The field typed into, when it is a browser's address bar.
    pub fn bar(&self) -> Option<&Node> {
        self.field.as_ref().filter(|field| address_bar(field))
    }
}
