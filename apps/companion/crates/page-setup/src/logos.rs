//! Each agent's own logo (assets/agents/README.md). Single colour ones take the text colour, so they read in light
//! and dark.

use calm_logic_host::agents::agent_app;
use calm_types::bridge::AgentAppId;
use calm_ui::Look;
use calm_ui::icons::AI_BRAIN_01;
use rune::{El, Icon, el};

macro_rules! logo {
    ($name:literal) => {{
        static LOGO: Icon = Icon::svg($name, include_str!(concat!("../assets/agents/", $name, ".svg")));
        &LOGO
    }};
}

fn logo_of(id: AgentAppId) -> Option<&'static Icon> {
    Some(match id {
        AgentAppId::Claude => logo!("claude"),
        AgentAppId::Codex => logo!("codex"),
        AgentAppId::Opencode => logo!("opencode"),
        AgentAppId::Antigravity => logo!("antigravity"),
        AgentAppId::Cursor => logo!("cursor"),
        AgentAppId::Copilot => logo!("copilot"),
        AgentAppId::Windsurf => logo!("devin"),
        AgentAppId::Zed => logo!("zed"),
        AgentAppId::Cline => logo!("cline"),
        AgentAppId::Goose => logo!("goose"),
        AgentAppId::Amp => logo!("amp"),
        AgentAppId::Kiro => logo!("kiro"),
        AgentAppId::Pi => logo!("pi"),
        AgentAppId::Droid | AgentAppId::Crush | AgentAppId::Other => return None,
    })
}

pub fn agent_logo(look: Look, id: AgentAppId, size: f32) -> El {
    if let Some(logo) = logo_of(id) {
        return look.icon(logo, size).a11y_hidden();
    }
    if id == AgentAppId::Other {
        return look.icon(&AI_BRAIN_01, size).color(look.ink_at(0.7)).a11y_hidden();
    }
    let letter = agent_app(id).name.chars().take(1).collect::<String>();
    el().size(size, size)
        .radius(8.0)
        .center()
        .fill(look.ink_at(0.08))
        .a11y_hidden()
        .child(look.text(size * 0.5, letter).font(look.weight(size * 0.5, 600.0)).color(look.ink_at(0.75)))
}
