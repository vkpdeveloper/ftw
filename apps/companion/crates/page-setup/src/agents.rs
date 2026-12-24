//! Settings > AI agents: the switch for the local MCP server, the agents that may connect, and connecting one.

use std::collections::BTreeSet;
use std::time::Duration;

use calm_logic::time::time_ago;
use calm_logic_host::agents::{AGENT_APPS, AgentApp, agent_app};
use calm_logic_host::agentsetup::{setup_command, setup_prompt, setup_snippet};
use calm_types::action::Secret;
use calm_types::bridge::{AgentAppId, AgentAppState, AgentToken, InstallVia, NewAgent, OsName, Outcome};
use calm_types::protocol::Feature;
use calm_types::{Action, Millis, WindowKind};
use calm_ui::icons::{ADD_01, ARROW_LEFT_01, CHECKMARK_CIRCLE_02, COPY_01};
use calm_ui::kit::Parts;
use calm_ui::{Look, Ui, motion, now};
use rune::{Cx, El, ScrollSpec, TextEdit, Tx, col, el, row};

use crate::logos::agent_logo;
use crate::parts::{detail, row_of, setting_switch, snug, swaps, told};
use crate::settings::{here, here_mut};

/// Shown in place of the key until one is made, so the lines can be read first.
const KEY_PLACEHOLDER: &str = "calmos_••••••••";

#[derive(Default)]
pub struct Agents {
    /// The agents asked about before their key goes.
    removing: BTreeSet<String>,
    connecting: bool,
    apps: Option<Vec<AgentAppState>>,
    setup: Option<Setup>,
}

/// One agent being connected. Its key is made on the first Install or Copy, and kept only while this is open.
struct Setup {
    app: AgentAppId,
    name: TextEdit,
    made: Option<NewAgent>,
    making: bool,
    busy: bool,
    result: Option<Outcome>,
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Copied {
    Command,
    Snippet,
    Prompt,
}

/// What the key is for, once there is one.
#[derive(Clone, Copy)]
enum Next {
    Install,
    Copy(Copied),
}

/// Whether agents can reach the phone now, and if not, what to do.
fn status_words(ui: &Ui) -> String {
    let snap = &ui.snap;
    if !snap.settings.agents_on {
        return "Off".into();
    }
    if let Some(error) = &snap.agent_server.error {
        return error.clone();
    }
    if !snap.agent_server.on {
        return "Starting…".into();
    }
    match ui.phone().filter(|phone| phone.connected) {
        None => "Your phone isn't connected, so agents have nothing to use yet".into(),
        Some(phone) if !phone.features.contains(&Feature::Agent) => {
            format!("Turn on AI agents for {} on the phone. It needs the full build of CalmOS.", snap.desktop_name)
        }
        Some(_) => format!("Ready at {}", snap.agent_server.url),
    }
}

pub fn section(ui: &Ui, look: Look, cx: &Cx<Ui>) -> Vec<El> {
    let settings = &ui.snap.settings;
    let now = now(cx, (!settings.agents.is_empty()).then(|| Duration::from_secs(30)));
    let lets = "Let AI agents use your phone";
    let mut rows = vec![told(look, lets, status_words(ui), Some(setting_switch(look, lets, "agentsOn", settings.agents_on)))];
    rows.extend(settings.agents.iter().map(|agent| motion::row(agent_row(ui, look, agent, now).key(format!("agent-{}", agent.id)), 0)));
    let connect = look
        .row("Connect an agent")
        .detail("Claude Code, Codex, OpenCode, Antigravity and more")
        .trailing(look.icon(&ADD_01, 17.0).color(look.ink_at(0.5)))
        .on_press(|ui: &mut Ui| {
            here_mut(ui).agents.connecting = true;
            read_apps(ui);
        });
    rows.push(connect.el().key("connect-agent"));
    let about = [
        "An agent on this computer can see your phone's screen, tap, type and open apps, and use your notifications, texts, calls and files.".to_owned(),
        format!("On the phone, turn on Settings > Computers > {} > AI agents, and Control from computers.", ui.snap.desktop_name),
        "Agents work in Auto: what you ask for just happens. Installs, payments, card numbers and security settings stay with you, payment and banking apps stay off-limits, and Stop in the phone's notification cuts agents off.".to_owned(),
    ];
    let about = about.map(|words| snug(look, 12.5, words).color(look.muted));
    vec![look.group("AI agents", rows), col().w_full().px(6.0).pt(8.0).gap(6.0).children(about)]
}

/// One agent's key: when it was last used, and Remove, which can also take CalmOS out of the settings Install wrote.
fn agent_row(ui: &Ui, look: Look, agent: &AgentToken, now: Millis) -> El {
    let asking = here(ui).agents.removing.contains(&agent.id);
    let app = agent.app.map(agent_app);
    let installed = app.filter(|_| agent.installed == Some(true));
    let words = if asking {
        format!("{} won't be able to use your phone anymore", agent.name)
    } else {
        let used = agent.last_used.map_or("Not used yet".to_owned(), |at| format!("Last used {}", time_ago(Some(at), now).to_lowercase()));
        match installed {
            Some(app) => format!("{used}, in {}’s settings", app.name),
            None => used,
        }
    };
    let id = &agent.id;
    let ask = |on: bool| {
        let id = id.clone();
        move |ui: &mut Ui| {
            let removing = &mut here_mut(ui).agents.removing;
            if on {
                removing.insert(id.clone())
            } else {
                removing.remove(&id)
            };
        }
    };
    let remove = |from_app: bool| {
        let agent = agent.clone();
        move |ui: &mut Ui| remove(ui, &agent, from_app)
    };
    let trailing = if asking {
        let buttons = row().gap(8.0).child(look.pill("Keep").key(format!("keep-{id}")).on_press(ask(false)));
        match installed {
            Some(app) => buttons
                .child(look.pill("Key only").key(format!("remove-key-{id}")).on_press(remove(false)))
                .child(look.pill_on(format!("Remove from {}", app.name), true).key(format!("remove-app-{id}")).on_press(remove(true))),
            None => buttons.child(look.pill_on("Remove", true).key(format!("remove-now-{id}")).on_press(remove(false))),
        }
    } else {
        look.pill("Remove").key(format!("remove-{id}")).on_press(ask(true))
    };
    // While agents are off a key does nothing, but it can still be removed.
    let ink = if ui.snap.settings.agents_on || asking { look.ink } else { look.ink_at(0.6) };
    let words = [look.text(15.0, agent.name.clone()).color(ink), detail(look, words)];
    let logo = app.map(|app| agent_logo(look, app.id, 22.0));
    row_of(logo, words, Some(swaps(trailing, &format!("agent-buttons-{id}"), asking)))
}

fn remove(ui: &mut Ui, agent: &AgentToken, from_app: bool) {
    here_mut(ui).agents.removing.remove(&agent.id);
    let done = match agent.app.filter(|_| from_app) {
        Some(app) => format!("Removed from {}", agent_app(app).name),
        None => format!("{} can't use your phone anymore", agent.name),
    };
    let id = agent.id.clone();
    ui.ask(WindowKind::Main, |reply| Action::AgentRemove { id, from_app, reply }, |ui, tx, ()| ui.toast(tx, done));
}

fn read_apps(ui: &mut Ui) {
    ui.ask(
        WindowKind::Main,
        |reply| Action::AgentApps { reply },
        |ui, tx, apps| {
            here_mut(ui).agents.apps = Some(apps);
            tx.animated();
        },
    );
}

fn close(ui: &mut Ui, _: &mut Tx) {
    let agents = &mut here_mut(ui).agents;
    (agents.connecting, agents.setup) = (false, None);
}

/// Pick an agent, then Install, a command, or a prompt for it.
pub fn sheet(ui: &Ui, look: Look) -> Option<El> {
    let agents = &here(ui).agents;
    if !agents.connecting {
        return None;
    }
    let sheet = look.sheet("connect-agent-sheet", close);
    Some(match &agents.setup {
        Some(setup) => sheet.el([motion::fade(setup_el(ui, look, setup).key(format!("setup-{}", setup.app)))]),
        None => sheet.title("Connect an agent").el([motion::fade(picker(look, agents.apps.as_deref()).key("pick"))]),
    })
}

fn picker(look: Look, apps: Option<&[AgentAppState]>) -> El {
    let state = |app: &AgentApp| apps.unwrap_or_default().iter().find(|state| state.id == app.id);
    let known = AGENT_APPS.iter().filter(|app| app.id != AgentAppId::Other);
    let (found, rest): (Vec<_>, Vec<_>) = known.partition(|app| state(app).is_some_and(|state| state.found));
    let tiles = |label: &str, apps: &[&'static AgentApp], at: usize| {
        let tiles = apps.iter().map(|app| tile(look, app, state(app).is_some_and(|state| state.connected)));
        motion::section(col().key(label.to_owned()), at)
            .w_full()
            .gap(8.0)
            .child(heading(look, label))
            .child(el().w_full().auto_fill_columns(120.0).gap(8.0).children(tiles))
    };
    let intro = "Pick the agent you use. CalmOS adds itself to that agent's settings, or gives you a command or a prompt for it.";
    let other = look
        .row("Another agent")
        .detail("Any agent that can use an MCP server")
        .leading(agent_logo(look, AgentAppId::Other, 22.0))
        .on_press(|ui: &mut Ui| pick(ui, AgentAppId::Other));
    col()
        .w_full()
        .gap(16.0)
        .px(4.0)
        .pb(8.0)
        .child(snug(look, 13.5, intro).color(look.muted))
        .maybe(apps.is_none().then(|| look.text(13.0, "Looking for agents on this computer…").color(look.muted).key("looking")))
        .maybe((!found.is_empty()).then(|| tiles("On this computer", &found, 0)))
        .maybe(apps.is_some().then(|| tiles(if found.is_empty() { "Agents" } else { "More agents" }, &rest, 1)))
        .child(look.control(other.el().key("pick-other").radius(16.0)))
}

fn heading(look: Look, words: &str) -> El {
    look.text(13.0, words.to_owned()).font(look.weight(13.0, 600.0)).color(look.muted)
}

fn tile(look: Look, app: &'static AgentApp, connected: bool) -> El {
    let name = row()
        .max_w_frac(1.0)
        .gap(4.0)
        .center_y()
        .child(look.text(12.5, app.name).min_w(0.0))
        .maybe(connected.then(|| look.icon(&CHECKMARK_CIRCLE_02, 13.0).color(look.ink_at(0.55)).label("Connected")));
    motion::pressable(look.control(col().key(format!("pick-{}", app.id)).h(86.0).radius(16.0)))
        .center()
        .gap(8.0)
        .px(8.0)
        .role("button")
        .child(agent_logo(look, app.id, 28.0))
        .child(name)
        .on_press(|ui: &mut Ui| pick(ui, app.id))
}

fn pick(ui: &mut Ui, id: AgentAppId) {
    let name = if id == AgentAppId::Other { "My agent" } else { agent_app(id).name };
    here_mut(ui).agents.setup = Some(Setup { app: id, name: TextEdit::new(name), made: None, making: false, busy: false, result: None });
}

/// The one being set up, if it is still `app`: answers may come after the person went back.
fn setup_of(ui: &mut Ui, app: AgentAppId) -> Option<&mut Setup> {
    here_mut(ui).agents.setup.as_mut().filter(|setup| setup.app == app)
}

/// Makes a key for this agent, then does what it is for.
fn make_key(ui: &mut Ui, id: AgentAppId, then: Option<Next>) {
    let Some(setup) = setup_of(ui, id).filter(|setup| !setup.making) else { return };
    setup.making = true;
    let name = setup.name.text.trim();
    let name = if name.is_empty() { agent_app(id).name.to_owned() } else { name.to_owned() };
    ui.ask(
        WindowKind::Main,
        |reply| Action::AgentAdd { name, app: Some(id), reply },
        move |ui, tx, made: Option<NewAgent>| {
            let token = made.as_ref().map(|made| made.token.clone());
            if let Some(setup) = setup_of(ui, id) {
                setup.making = false;
                if made.is_some() {
                    setup.made = made;
                }
            }
            match (token, then) {
                (Some(token), Some(next)) => use_key(ui, tx, id, token, next),
                (Some(_), None) => {
                    if let Some(setup) = setup_of(ui, id) {
                        setup.result = None;
                    }
                    ui.toast(tx, "New key made. Install or copy again to use it.");
                }
                (None, _) => set_busy(ui, id, false),
            }
        },
    );
}

fn set_busy(ui: &mut Ui, id: AgentAppId, busy: bool) {
    if let Some(setup) = setup_of(ui, id) {
        setup.busy = busy;
    }
}

/// The key is made once, on the first Install or Copy.
fn with_key(ui: &mut Ui, tx: &mut Tx, id: AgentAppId, next: Next) {
    match setup_of(ui, id).map(|setup| setup.made.as_ref().map(|made| made.token.clone())) {
        Some(Some(token)) => use_key(ui, tx, id, token, next),
        Some(None) => make_key(ui, id, Some(next)),
        None => {}
    }
}

fn use_key(ui: &mut Ui, tx: &mut Tx, id: AgentAppId, token: Secret, next: Next) {
    let what = match next {
        Next::Copy(what) => what,
        Next::Install => {
            return ui.ask(
                WindowKind::Main,
                |reply| Action::AgentInstall { app: id, token, reply },
                move |ui, tx, outcome| installed(ui, tx, id, outcome, true),
            );
        }
    };
    let (url, os) = (&ui.snap.agent_server.url, ui.snap.os);
    let text = match what {
        Copied::Command => setup_command(id, url, &token.0, os),
        Copied::Snippet => setup_snippet(id, url, &token.0, os).map(|snippet| snippet.text),
        Copied::Prompt => Some(setup_prompt(id, url, &token.0, os)),
    };
    let Some(text) = text else { return };
    tx.copy_then(text, move |ui: &mut Ui, copied, tx| {
        let words = match copied {
            Err(_) => "Couldn't copy".to_owned(),
            Ok(()) if what == Copied::Prompt => format!("Copied. Paste it into {}.", called(id)),
            Ok(()) => "Copied".to_owned(),
        };
        ui.toast(tx, words);
    });
}

fn installed(ui: &mut Ui, tx: &mut Tx, id: AgentAppId, outcome: Outcome, say: bool) {
    if say {
        ui.toast(tx, outcome.message.clone());
    }
    if let Some(setup) = setup_of(ui, id) {
        (setup.busy, setup.result) = (false, Some(outcome));
    }
    read_apps(ui);
}

fn install(ui: &mut Ui, tx: &mut Tx, id: AgentAppId) {
    if setup_of(ui, id).is_some_and(|setup| !setup.busy && !setup.making) {
        set_busy(ui, id, true);
        with_key(ui, tx, id, Next::Install);
    }
}

fn uninstall(ui: &mut Ui, id: AgentAppId) {
    set_busy(ui, id, true);
    ui.ask(
        WindowKind::Main,
        |reply| Action::AgentUninstall { app: id, reply },
        move |ui, tx, outcome| installed(ui, tx, id, outcome, false),
    );
}

/// The agent's name in a sentence.
fn called(id: AgentAppId) -> &'static str {
    if id == AgentAppId::Other { "your agent" } else { agent_app(id).name }
}

/// What Install will do, for an agent CalmOS can set up by itself.
fn install_words(app: &AgentApp, via: Option<InstallVia>, os: OsName) -> Option<String> {
    match via? {
        InstallVia::Cli => Some(format!("Runs {}'s own command to add CalmOS for your user.", app.name)),
        InstallVia::File => {
            let file = setup_snippet(app.id, "", "", os)?.file;
            Some(format!("Adds CalmOS to {file}, keeping everything else in it. A copy of the file is kept next to it."))
        }
    }
}

fn setup_el(ui: &Ui, look: Look, setup: &Setup) -> El {
    let app = agent_app(setup.app);
    let id = app.id;
    let (url, os) = (&ui.snap.agent_server.url, ui.snap.os);
    let state = here(ui).agents.apps.iter().flatten().find(|state| state.id == id);
    let (found, connected) = state.map_or((false, false), |state| (state.found, state.connected));
    let via = state.and_then(|state| state.via);
    let token = setup.made.as_ref().map_or(KEY_PLACEHOLDER, |made| &made.token.0);
    let how = install_words(app, via, os);
    let state = if connected {
        "CalmOS is already in its settings"
    } else if found {
        "On this computer"
    } else {
        "Not found on this computer"
    };
    let title = if id == AgentAppId::Other { "Another agent".to_owned() } else { format!("Connect {}", app.name) };
    let back =
        look.round_button(&ARROW_LEFT_01, "All agents", 36.0).key("all-agents").on_press(|ui: &mut Ui| here_mut(ui).agents.setup = None);
    let names = col()
        .grow(1.0)
        .min_w(0.0)
        .child(look.display(22.0, title).role("heading").level(1))
        .child(look.text(12.5, state).color(look.muted));
    let header = row().w_full().gap(12.0).pt(4.0).center_y().child(back).child(agent_logo(look, id, 30.0)).child(names);
    let name = (id == AgentAppId::Other).then(|| {
        let field = look.pill_field("agent-name", "Agent name", &setup.name, name_edit).el();
        col().w_full().gap(6.0).child(heading(look, "Its name on the phone")).child(field)
    });
    let command = setup_command(id, url, token, os);
    let snippet = if command.is_none() { setup_snippet(id, url, token, os) } else { None };
    let set_up = heading(look, if how.is_some() { "Or set it up yourself" } else { "Set it up" });
    let block = |label: String, text: String, what: Copied| setup_block(look, id, &label, text, what);
    let about_key = if setup.made.is_some() {
        "This key is shown only while this is open. It works until you remove it in Settings."
    } else {
        "Install or Copy makes a key for this agent. Each agent gets its own, and only this computer can use it."
    };
    let uninstalls = (connected && via.is_some()).then(|| {
        look.pill(format!("Remove from {}", app.name)).key("agent-uninstall").press_if(!setup.busy, move |ui: &mut Ui| uninstall(ui, id))
    });
    let new_key =
        setup.made.is_some().then(|| look.pill("Make a new key").key("agent-new-key").on_press(move |ui: &mut Ui| make_key(ui, id, None)));
    col()
        .w_full()
        .gap(16.0)
        .px(4.0)
        .pb(8.0)
        .child(header)
        .maybe(app.note.map(|note| snug(look, 13.5, note).color(look.muted)))
        .maybe(name)
        .maybe(how.map(|how| install_card(look, setup, connected, how)))
        .child(set_up)
        .maybe(command.map(|text| block("Command for your terminal".into(), text, Copied::Command)))
        .maybe(snippet.map(|snippet| block(format!("Add to {}", snippet.file), snippet.text, Copied::Snippet)))
        .child(block(format!("Prompt for {}", called(id)), setup_prompt(id, url, token, os), Copied::Prompt))
        .child(snug(look, 12.5, about_key).color(look.muted))
        .child(row().w_full().flex_wrap().justify_end().gap(8.0).pt(4.0).maybe(uninstalls).maybe(new_key))
}

fn name_edit(ui: &mut Ui) -> &mut TextEdit {
    &mut here_mut(ui).agents.setup.as_mut().expect("its field shows only while an agent is set up").name
}

fn install_card(look: Look, setup: &Setup, connected: bool, how: String) -> El {
    let id = setup.app;
    let label = if setup.busy {
        "Installing…"
    } else if connected {
        "Install again"
    } else {
        "Install"
    };
    let button =
        look.small_solid_button(label).key("agent-install").press_if(!setup.busy, move |ui: &mut Ui, tx: &mut Tx| install(ui, tx, id));
    let result = setup.result.as_ref().map(|result| {
        let words = snug(look, 13.0, result.message.clone()).color(if result.ok { look.ink } else { look.muted });
        motion::rise(words.key("agent-result"), 6.0)
    });
    let again = (connected && setup.result.is_none())
        .then(|| look.words(12.5, "Installing again puts in a new key and stops the old one.").color(look.muted));
    col()
        .w_full()
        .gap(8.0)
        .child(row().w_full().gap(12.0).center_y().child(snug(look, 13.5, how).grow(1.0).min_w(0.0)).child(button))
        .maybe(result)
        .maybe(again)
}

fn setup_block(look: Look, id: AgentAppId, label: &str, text: String, what: Copied) -> El {
    let (key, tall) = match what {
        Copied::Command => ("command", 224.0),
        Copied::Snippet => ("snippet", 224.0),
        Copied::Prompt => ("prompt", 160.0),
    };
    let copy = look
        .icon_pill(&COPY_01, "Copy")
        .key(format!("copy-{key}"))
        .on_press(move |ui: &mut Ui, tx: &mut Tx| with_key(ui, tx, id, Next::Copy(what)));
    let words = look.words(12.0, text).font(look.mono(12.0).lh(12.0 * 1.625)).wrap_anywhere().selectable(true);
    let header =
        row().w_full().gap(12.0).center_y().child(look.text(13.0, label.to_owned()).color(look.muted).grow(1.0).min_w(0.0)).child(copy);
    let lines = col()
        .key(format!("lines-{key}"))
        .w_full()
        .max_h(tall)
        .px(16.0)
        .py(12.0)
        .radius(16.0)
        .clip_rounded(16.0)
        .fill(look.surface)
        .scroll(ScrollSpec::default())
        .child(words);
    col().w_full().gap(8.0).child(header).child(lines)
}
