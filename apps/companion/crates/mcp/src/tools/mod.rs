//! The tools: their definitions for tools/list, and which part of [`Turn`] each one runs.

mod aliases;

use std::sync::{Arc, LazyLock, Mutex, PoisonError};

use calm_mcp_dev::port::{CallContext, ToolFail};
use calm_mcp_dev::tool::{Content, ToolOutput};
use calm_mcp_dev::tools::DevTools;
use calm_types::Millis;
use calm_types::protocol::Feature;
use serde::Deserialize;
use serde_json::{Value, json};

pub(crate) use aliases::fix_args;

use crate::Deps;
use crate::needs::{agents_off, missing_feature, needs_update};
use crate::phone::{Phone, phone_line, pick_phone, timeout_for};
use crate::schema::{ObjectSchema, check_args};
use crate::screen::render_screen;
use crate::state::AgentState;
use crate::text::{Fields, Read, fields, round};
use crate::turn::{Caller, Done, Extra, Turn};
use crate::words::plural;

/// The tools `do_steps` can run, each with its own arguments.
pub(crate) const STEP_TOOLS: [&str; 21] = [
    "tap",
    "type_text",
    "scroll",
    "swipe",
    "press_key",
    "navigate",
    "open_app",
    "wait",
    "set_value",
    "open_link",
    "set_timer",
    "set_alarm",
    "web_search",
    "search_in_app",
    "directions",
    "create_note",
    "open_settings",
    "read_screen",
    "set_clipboard",
    "phone_status",
    "run_app_action",
];

pub(crate) struct Tool {
    pub name: String,
    pub schema: ObjectSchema,
    /// As tools/list gives it.
    listed: Value,
    /// Dev Mode's: listed only while a phone offers Dev Mode.
    dev: bool,
}

impl Tool {
    fn new(listed: Value, dev: bool) -> Self {
        let name = listed["name"].as_str().expect("every tool has a name").to_owned();
        let schema = ObjectSchema::deserialize(&listed["inputSchema"]).unwrap_or_else(|error| panic!("{name}'s schema: {error}"));
        Self { name, schema, listed, dev }
    }

    /// The phone feature it needs besides `agent`.
    fn needs(&self) -> Option<Feature> {
        if self.dev { Some(Feature::Dev) } else { needs(&self.name) }
    }
}

static TOOLS: LazyLock<Vec<Tool>> = LazyLock::new(|| {
    let phone: Vec<Value> = serde_json::from_str(include_str!("tools.json")).expect("tools.json is a list of tools");
    let dev = DevTools::defs().into_iter().map(|def| {
        json!({
            "name": def.name,
            "title": def.title,
            "description": def.description,
            "inputSchema": def.input_schema,
            "annotations": def.annotations,
        })
    });
    phone.into_iter().map(|tool| Tool::new(tool, false)).chain(dev.map(|tool| Tool::new(tool, true))).collect()
});

pub(crate) fn tool_named(name: &str) -> Option<&'static Tool> {
    TOOLS.iter().find(|tool| tool.name == name)
}

/// The tools for tools/list; Dev Mode's only when `dev` (a phone offers it), so other agents don't carry them.
pub(crate) fn list_tools(dev: bool) -> Value {
    TOOLS.iter().filter(|tool| dev || !tool.dev).map(|tool| tool.listed.clone()).collect()
}

fn needs(tool: &str) -> Option<Feature> {
    Some(match tool {
        "wait_for" => Feature::AgentWait,
        "hand_off" => Feature::AgentHandoff,
        "set_timer" | "set_alarm" | "web_search" | "search_in_app" | "directions" | "create_note" | "open_settings" | "app_actions"
        | "run_app_action" | "draw_on_screen" | "clear_drawing" | "test_pointer" => Feature::AgentDo,
        "list_apps" => Feature::Apps,
        "list_notifications" | "open_notification" | "dismiss_notification" | "reply_notification" | "notification_action" => {
            Feature::Notifications
        }
        "list_text_threads" | "read_text_thread" | "send_text" => Feature::Sms,
        "call" | "answer_call" | "decline_call" | "search_contacts" => Feature::Calls,
        "call_log" => Feature::Calllog,
        "list_files" => Feature::Phonefiles,
        "search_files" => Feature::FilesSearch,
        "recent_photos" | "get_photo" => Feature::Photos,
        "media_control" => Feature::Media,
        "set_volume" => Feature::Launcher,
        "set_dnd" | "ring_phone" => Feature::Device,
        "unlock_phone" => Feature::ScreenWake,
        "set_clipboard" => Feature::Clipboard,
        "install_app" => Feature::AgentInstall,
        _ => return None,
    })
}

fn say(text: impl Into<String>) -> ToolOutput {
    ToolOutput { content: vec![Content::Text(text.into())], ..ToolOutput::default() }
}

fn refuse(text: impl Into<String>) -> ToolOutput {
    ToolOutput { is_error: true, ..say(text) }
}

fn list_phones(phones: &[Arc<dyn Phone>], used: Option<&str>) -> String {
    if phones.is_empty() {
        return "No phone is paired with CalmOS on this computer. Ask the person to pair one in the CalmOS app.".into();
    }
    let connected = phones.iter().filter(|phone| phone.connected()).count();
    let head = format!("{} phone{}, {connected} connected:", phones.len(), plural(phones.len()));
    let line = |phone: &Arc<dyn Phone>| phone_line(&**phone, Some(&*phone.id()) == used);
    std::iter::once(head).chain(phones.iter().map(line)).collect::<Vec<_>>().join("\n")
}

/// One agent as the server knows it between calls.
pub(crate) struct Agent {
    pub caller: Mutex<Caller>,
    pub state: Mutex<AgentState>,
}

impl Agent {
    pub fn caller(&self) -> Caller {
        self.caller.lock().unwrap_or_else(PoisonError::into_inner).clone()
    }

    fn with_state<T>(&self, work: impl FnOnce(&mut AgentState) -> T) -> T {
        work(&mut self.state.lock().unwrap_or_else(PoisonError::into_inner))
    }

    /// Tells the phone the agent last used that it is done, when it has a session on the connection that is up now. The
    /// message goes out at the call.
    pub fn end(&self, phones: &[Arc<dyn Phone>]) -> Option<impl Future<Output = ()> + Send + 'static + use<>> {
        let (started, used) = self.with_state(|state| (state.started.take(), state.phone_id.clone()));
        let phone = phones.iter().find(|phone| Some(phone.id()) == used).or(match phones {
            [one] => Some(one),
            _ => None,
        })?;
        if !phone.connected() || started?.session != phone.session() {
            return None;
        }
        let ending = phone.request("agent.end", fields(json!({"agent": self.caller().name})), timeout_for("agent.end"));
        Some(async move {
            // The phone ends the session by itself in time, should this not reach it.
            let _ = ending.await;
        })
    }

    /// The phone this agent uses is `id` now: what it knew of another's screen no longer holds.
    fn use_phone(&self, id: String, phones: &[Arc<dyn Phone>]) {
        let last = self.with_state(|state| state.phone_id.clone());
        if last.as_ref() == Some(&id) {
            return;
        }
        if last.is_some_and(|last| phones.iter().any(|phone| phone.id() == last))
            && let Some(ending) = self.end(phones)
        {
            tokio::spawn(ending);
        }
        self.with_state(|state| *state = AgentState { phone_id: Some(id), ..AgentState::default() });
    }
}

/// Runs one tools/call for one agent. Phone failures and bad arguments come back as the tool's error, for the agent to
/// read and correct; `None` when there is no such tool.
pub(crate) async fn call_tool(name: &str, args: &Value, agent: &Agent, deps: &Deps) -> Option<ToolOutput> {
    let tool = tool_named(name)?;
    Some(run_tool(tool, args, agent, deps).await.unwrap_or_else(refuse))
}

async fn run_tool(tool: &Tool, args: &Value, agent: &Agent, deps: &Deps) -> Result<ToolOutput, String> {
    let name = tool.name.as_str();
    let args = check_args(&tool.schema, &fix_args(name, args))?;
    let phones = deps.host.phones();
    let used = agent.with_state(|state| state.phone_id.clone());
    if name == "list_phones" {
        return Ok(say(list_phones(&phones, used.as_deref())));
    }
    let phone = &phones[pick_phone(&phones, args.text("device").unwrap_or_default(), used.as_deref())?];
    agent.use_phone(phone.id(), &phones);
    if !phone.connected() {
        return Err(format!(
            "{} isn't connected to CalmOS on this computer. Ask the person to open CalmOS on the phone and check it shows as connected.",
            phone.name()
        ));
    }
    if !phone.has(Feature::Agent) {
        return Err(agents_off(&phone.name(), &deps.host.computer_name()));
    }
    match tool.needs().filter(|feature| !phone.has(*feature)) {
        Some(Feature::AgentDo) => return Err(needs_update(name)),
        Some(feature) => return Err(missing_feature(feature, &deps.host.computer_name())),
        None => {}
    }
    let caller = agent.caller();
    // A run another agent's start ended while this agent was quiet: said once, instead of acting on a screen it no
    // longer has.
    let runs = deps.dev.runs();
    if name != "dev_start"
        && let Some(dropped) = runs.take_dropped(&caller.id)
    {
        return Err(dropped);
    }
    // The run as the call starts: a step that ends after dev_finish and a new dev_start isn't put in the new run.
    let run = runs.current(&caller.id);
    let turn = Turn { phone, state: &agent.state, agent: &caller, deps, tool: name, later: false };
    // On the heap: the largest tools keep a lot across their waits.
    let output = match Box::pin(turn.run(tool, &args)).await {
        Ok(output) => output,
        Err(ToolFail { message, .. }) => refuse(message),
    };
    if let Some(run) = run.filter(|_| !DevTools::records_itself(name)) {
        run.step(name, &args, &output, deps.host.now());
    }
    Ok(output)
}

impl Turn<'_> {
    async fn run(&self, tool: &Tool, args: &Fields) -> Done<ToolOutput> {
        self.start().await?;
        if tool.dev {
            let ctx = CallContext { phone: &**self.phone, turn: self, agent: &self.agent.name, key: &self.agent.id };
            let output = self.deps.dev.call(&tool.name, args.clone().into(), ctx).await;
            return Ok(output.unwrap_or_else(|| refuse(format!("There is no tool \"{}\".", tool.name))));
        }
        match &*tool.name {
            "screenshot" => self.screenshot(args).await,
            "get_photo" => self.photo(args.text("photo_id").unwrap_or_default()).await,
            "do_steps" => self.steps(args.get("steps").and_then(Value::as_array).map_or(&[], Vec::as_slice)).await,
            name => self.run_text(name, args).await.map(say),
        }
    }

    /// The tools that answer in words alone.
    async fn run_text(&self, name: &str, args: &Fields) -> Done<String> {
        let text = |key| args.text(key).unwrap_or_default();
        let settle = args.flag("settle") != Some(false);
        let act = async |plan| Ok(self.act(&plan, settle, Extra::None).await?.text());
        match name {
            "read_screen" if args.is("text_only") => self.read_text().await,
            "read_screen" => {
                let all = args.is("all");
                Ok(render_screen(&*self.read_screen(all).await?, all))
            }
            "tap" => act(self.plan_touch(args)?).await,
            "type_text" => self.type_text(args).await,
            "scroll" => {
                let look = self.state().look.clone();
                Ok(self.act(&self.plan_scroll(args)?, settle, Extra::ScrolledFrom(look)).await?.text())
            }
            "swipe" => act(self.plan_swipe(args)?).await,
            "press_key" => self.press_key(args).await,
            "navigate" => act(self.plan_nav(args)).await,
            "open_app" => self.open_app(args).await,
            "background" => self.background(text("action")).await,
            "wait" => self.wait(args.num("ms").map_or(1000, |ms| -> Millis { round(ms) }), args.text("until_text")).await,
            "wait_for" => self.wait_for(args).await,
            "hand_off" => self.hand_off(args).await,
            "find" => self.find(text("text")).await,
            "set_timer" => self.act_follow(&self.plan_timer(args)?, settle).await,
            "set_alarm" => act(self.plan_alarm(args)?).await,
            "web_search" => self.act_follow(&self.plan_search(args).await?, settle).await,
            "search_in_app" => self.act_follow(&self.plan_app_search(args).await?, settle).await,
            "directions" => self.act_follow(&self.plan_directions(args).await?, settle).await,
            "create_note" => self.act_follow(&self.plan_note(args).await?, settle).await,
            "open_settings" => act(self.plan_settings(args)?).await,
            "set_value" => self.set_value(args).await,
            "app_actions" => self.app_actions(args).await,
            "run_app_action" => act(self.plan_app_action(args).await?).await,
            "draw_on_screen" => self.draw(args).await,
            "clear_drawing" => self.clear_drawing().await,
            "test_pointer" => self.test_pointer(args).await,
            "phone_status" => self.status().await,
            "list_apps" => self.list_apps(text("query")).await,
            "list_notifications" => self.list_notifications().await,
            "open_notification" => self.open_notification(text("key")).await,
            "dismiss_notification" => self.dismiss_notification(text("key")).await,
            "reply_notification" => self.reply_notification(text("key"), text("text")).await,
            "notification_action" => self.notification_action(text("key"), text("action_id")).await,
            "list_text_threads" => self.text_threads(args).await,
            "read_text_thread" => self.text_thread(args).await,
            "send_text" => self.send_text(text("to"), text("body")).await,
            "call" => self.call(args).await,
            "answer_call" => self.request("call.answer", json!({})).await.map(|_| "Answered.".into()),
            "decline_call" => self.request("call.decline", json!({})).await.map(|_| "Declined.".into()),
            "call_log" => self.call_log(args).await,
            "search_contacts" => self.contacts(text("query")).await,
            "list_files" => self.list_files(text("path")).await,
            "search_files" => self.search_files(args).await,
            "recent_photos" => self.recent_photos(args).await,
            "media_control" => self.request("media.control", json!({"action": text("action")})).await.map(|_| "Done.".into()),
            "set_volume" => self.set_volume(args).await,
            "set_dnd" => self.set_dnd(args.is("on")).await,
            "unlock_phone" => self.unlock().await,
            "ring_phone" => self.ring(args.is("on")).await,
            "set_clipboard" => {
                self.set_clipboard(text("text"));
                Ok("On the phone’s clipboard.".into())
            }
            "open_link" => self.open_link(args).await,
            "install_app" => self.install(text("path")).await,
            _ => crate::turn::fail(format!("There is no tool \"{name}\".")),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tools_list_is_the_one_agents_know() {
        let known: Value = serde_json::from_str(include_str!("../../tests/fixtures/tools-list.json")).unwrap();
        assert_eq!(list_tools(true), known);
        let phone = known.as_array().unwrap().iter().take(56).cloned().collect::<Value>();
        assert_eq!(list_tools(false), phone);
    }

    #[test]
    fn every_step_is_a_tool_do_steps_offers() {
        let steps = &tool_named("do_steps").unwrap().listed["inputSchema"]["properties"]["steps"]["items"]["properties"]["tool"]["enum"];
        assert_eq!(steps, &json!(STEP_TOOLS));
        assert!(STEP_TOOLS.iter().all(|step| tool_named(step).is_some()));
    }
}
