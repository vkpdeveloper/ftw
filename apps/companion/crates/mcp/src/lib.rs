//! The local MCP server that lets AI agents on this computer use the phone (docs/agents.md).
//!
//! [`AgentServer`] is the way in: the app implements [`AgentHost`], makes one server, and starts and stops it with
//! Settings > AI agents.

mod actions;
mod auth;
mod browser;
mod controls;
mod data;
mod draw;
mod follow;
mod host;
mod look;
mod needs;
mod notices;
mod open;
mod phone;
mod plan;
mod rpc;
mod schema;
mod screen;
mod server;
mod state;
mod steps;
#[cfg(test)]
mod tests;
mod text;
mod timer;
mod timings;
mod tools;
mod turn;
mod wait;
mod wheel;
mod words;

use std::sync::{Arc, Mutex, MutexGuard, PoisonError};

use calm_mcp_dev::port::DevHost;
use calm_mcp_dev::tools::DevTools;

pub use auth::{MCP_PATH, MCP_PORT, agent_for_token, clean_agent_name, clean_agents, make_agent, mcp_url};
pub use host::AgentHost;
pub use phone::{PeerPhone, Phone, Session};
pub use server::AgentServer;

use timings::AgentTimes;

/// What every call works with, whoever makes it.
pub(crate) struct Deps {
    pub host: Arc<dyn AgentHost>,
    pub dev: DevTools,
    times: Mutex<AgentTimes>,
}

impl Deps {
    pub fn new(host: Arc<dyn AgentHost>, computer: Arc<dyn DevHost>) -> Self {
        Self { host, dev: DevTools::new(computer), times: Mutex::default() }
    }

    pub fn times(&self) -> MutexGuard<'_, AgentTimes> {
        self.times.lock().unwrap_or_else(PoisonError::into_inner)
    }

    /// The test display of the Dev Mode run the agent with this id has under way, when it runs on one.
    pub fn run_display(&self, agent: &str) -> Option<i64> {
        self.dev.runs().current(agent)?.display()
    }
}
