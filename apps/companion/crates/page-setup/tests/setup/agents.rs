use calm_types::Action;
use calm_types::bridge::{AgentAppId, AgentToken, Outcome};
use calm_types::protocol::Feature;
use calm_ui::testing::Stage;

use crate::common::{has, settings, settings_with, tall};

fn with_agents(stage: Stage) -> Stage {
    let agent = |id: &str, name: &str, app, installed| AgentToken {
        id: id.into(),
        name: name.into(),
        hash: String::new(),
        created_at: 0,
        last_used: None,
        app,
        installed,
    };
    stage.snap(|snap| {
        snap.settings.agents_on = true;
        snap.agent_server.on = true;
        snap.settings.agents =
            vec![agent("a1", "Claude Code", Some(AgentAppId::Claude), Some(true)), agent("a2", "My agent", Some(AgentAppId::Other), None)];
    })
}

type Change = fn(&mut calm_types::Snapshot);

#[test]
fn the_switch_says_whether_agents_can_reach_the_phone() {
    let words = |change: Change| {
        let (live, _) = tall(with_agents(settings()).snap(change));
        live.words()
    };
    let cases: [(Change, &str); 6] = [
        (|_| {}, "Ready at http://127.0.0.1:47813/mcp"),
        (|snap| snap.settings.agents_on = false, "Off"),
        (|snap| snap.agent_server.on = false, "Starting…"),
        (|snap| snap.agent_server.error = Some("Port 47813 is taken".into()), "Port 47813 is taken"),
        (|snap| snap.phone.as_mut().unwrap().connected = false, "Your phone isn't connected, so agents have nothing to use yet"),
        (
            |snap| snap.phone.as_mut().unwrap().features.retain(|feature| *feature != Feature::Agent),
            "Turn on AI agents for Studio on the phone. It needs the full build of CalmOS.",
        ),
    ];
    for (change, expected) in cases {
        let words = words(change);
        assert!(words.iter().any(|word| word == expected), "{expected}: {words:?}");
    }
}

#[test]
fn removing_an_agent_can_take_it_out_of_the_apps_settings_too() {
    let (mut live, _) = tall(with_agents(settings()));
    assert!(live.shows("Not used yet, in Claude Code’s settings"));
    live.press("remove-a1");
    assert!(live.shows("Claude Code won't be able to use your phone anymore"));
    live.press("keep-a1");
    assert!(live.host.did("AgentRemove").is_empty() && has(&live, "remove-a1"));

    live.press("remove-a1");
    live.press("remove-key-a1");
    assert!(live.shows("Claude Code can't use your phone anymore"));
    live.press("remove-a1");
    live.press("remove-app-a1");
    assert!(live.shows("Removed from Claude Code"));
    live.press("remove-a2");
    assert!(!has(&live, "remove-key-a2"), "nothing was installed for it");
    live.press("remove-now-a2");
    assert_eq!(
        live.host.did("AgentRemove"),
        [("a1", false), ("a1", true), ("a2", false)]
            .map(|(id, app)| format!("AgentRemove {{ id: {id:?}, from_app: {app}, reply: Reply }}"))
    );
}

#[test]
fn one_key_is_made_for_everything_done_with_an_agent() {
    let (mut live, clipboard) = tall(with_agents(settings()));
    live.press("connect-agent");
    assert!(live.shows("On this computer") && live.shows("More agents"));
    live.press("pick-codex");
    assert!(live.shows("Connect Codex") && live.shows("calmos_••••••••"));
    live.press("agent-install");
    assert!(live.shows("CalmOS is in Codex now. Start a new session to use it.") && live.shows("calmos_made"));
    live.press("copy-prompt");
    assert!(live.shows("Copied. Paste it into Codex."));
    assert!(clipboard.text().is_some_and(|text| text.contains("calmos_made")));
    live.press("copy-command");
    assert!(clipboard.text().is_some_and(|text| text.contains("codex") && text.contains("calmos_made")));
    assert_eq!(live.host.did("AgentAdd").len(), 1);
    assert_eq!(live.host.did("AgentInstall").len(), 1);

    live.press("agent-new-key");
    assert!(live.shows("New key made. Install or copy again to use it."));
    assert_eq!(live.host.did("AgentAdd").len(), 2);

    // The key is gone from the window once this closes.
    live.press("all-agents");
    live.press("pick-codex");
    assert!(!live.shows("calmos_made"));
}

#[test]
fn an_agent_of_another_kind_gets_the_name_it_is_given() {
    let (mut live, clipboard) = tall(with_agents(settings()));
    live.press("connect-agent");
    live.press("pick-other");
    assert!(!has(&live, "agent-install"), "CalmOS cannot set it up by itself");
    live.press("agent-name");
    live.write(" 2");
    live.press("copy-prompt");
    let added = live.host.did("AgentAdd").remove(0);
    assert!(added.contains("My agent 2") && added.contains("Other"), "{added}");
    assert!(clipboard.text().is_some_and(|text| text.contains("calmos_made")) && live.shows("Copied. Paste it into your agent."));
}

#[test]
fn an_install_that_fails_says_why_and_one_that_is_there_can_go() {
    let stage = settings_with(|action| match action {
        Action::AgentInstall { reply, .. } => {
            reply.send(Outcome { ok: false, message: "The claude command was not found".into() });
            None
        }
        other => Some(other),
    });
    let (mut live, _) = tall(with_agents(stage));
    live.press("connect-agent");
    live.press("pick-claude");
    assert!(live.shows("Installing again puts in a new key and stops the old one.") && live.shows("Install again"));
    live.press("agent-install");
    assert!(live.shows("The claude command was not found") && !live.shows("Installing…"));
    live.press("agent-uninstall");
    assert_eq!(live.host.did("AgentUninstall"), ["AgentUninstall { app: Claude, reply: Reply }"]);
    assert!(live.shows("CalmOS is out of its settings"));
    let issues = live.a11y_audit();
    assert!(issues.is_empty(), "{issues:#?}");
}
