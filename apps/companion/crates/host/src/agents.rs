//! Phone agents: their keys, the server they reach the phone through, and the apps set up to use it.

use calm_logic::time::now;
use calm_mcp::{MCP_PORT, agent_for_token, make_agent, mcp_url};
use calm_mcp_dev::install;
use calm_types::action::Secret;
use calm_types::bridge::{AgentAppId, AgentToken, NewAgent, Outcome};

use crate::engine::{Engine, Here};

pub(crate) fn failed(message: &str) -> Outcome {
    Outcome { ok: false, message: message.into() }
}

impl Engine {
    /// Starts or stops the server as Settings says.
    pub fn apply_agent_server(self: &Here) {
        if !self.about.network {
            return;
        }
        let engine = self.clone();
        self.spawn(async move {
            let server = &engine.parts().agents;
            let status = server.status();
            if engine.settings().agents_on {
                server.start().await;
            } else if status.on || status.error.is_some() {
                server.stop().await;
            }
            engine.changed();
        });
    }

    pub fn add_agent(&self, name: &str, app: Option<AgentAppId>) -> NewAgent {
        let (agent, token) = make_agent(name, now(), app);
        let made = NewAgent { id: agent.id.clone(), name: agent.name.clone(), token: Secret(token) };
        self.edit_settings(|settings| settings.agents.push(agent));
        self.changed();
        made
    }

    /// Takes these agents' keys away; what they have open ends.
    async fn drop_agents(&self, gone: impl Fn(&AgentToken) -> bool) {
        let ids: Vec<String> = self.settings().agents.iter().filter(|agent| gone(agent)).map(|agent| agent.id.clone()).collect();
        self.edit_settings(|settings| settings.agents.retain(|agent| !ids.contains(&agent.id)));
        for id in &ids {
            self.parts().agents.forget(id).await;
        }
        self.changed();
    }

    /// `from_app`: also out of the app it was installed in, unless another key is in use there.
    pub async fn remove_agent(&self, id: &str, from_app: bool) {
        let agent = self.settings().agents.iter().find(|agent| agent.id == id).cloned();
        let Some(agent) = agent else { return };
        self.drop_agents(|other| other.id == id).await;
        let Some(app) = agent.app.filter(|_| from_app && agent.installed == Some(true)) else { return };
        let used = self.settings().agents.iter().any(|other| other.app == Some(app) && other.installed == Some(true));
        if !used {
            install::uninstall(app).await;
        }
    }

    pub async fn install_agent(&self, app: AgentAppId, token: &str) -> Outcome {
        let id = agent_for_token(&self.settings().agents, token).map(|agent| agent.id.clone());
        let Some(id) = id else { return failed("That key was removed. Make a new key, then install again.") };
        let mut done = install::install(app, &mcp_url(MCP_PORT), token).await;
        if !done.ok {
            return done;
        }
        let older = |agent: &AgentToken| agent.app == Some(app) && agent.installed == Some(true) && agent.id != id;
        let replaced = self.settings().agents.iter().any(older);
        self.drop_agents(older).await;
        self.edit_settings(|settings| {
            if let Some(agent) = settings.agents.iter_mut().find(|agent| agent.id == id) {
                (agent.app, agent.installed) = (Some(app), Some(true));
            }
        });
        self.changed();
        if replaced {
            done.message.push_str(" Its old key no longer works.");
        }
        done
    }

    pub async fn uninstall_agent(&self, app: AgentAppId) -> Outcome {
        let done = install::uninstall(app).await;
        if done.ok {
            self.drop_agents(|agent| agent.app == Some(app) && agent.installed == Some(true)).await;
        }
        done
    }
}
