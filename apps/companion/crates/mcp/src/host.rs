//! What the agents' server needs of the app around it.

use std::sync::Arc;
use std::time::Duration;

use calm_mcp_dev::port::Boxed;
use calm_types::Millis;
use calm_types::bridge::AgentToken;

use crate::phone::Phone;

/// The app the server runs in. Every call must answer at once, and none may call back into the server.
///
/// The host keeps the settings (the agents and their token hashes) and the phones' connections; the server keeps what
/// each agent saw of the screen. The host starts and stops the server with Settings > AI agents, and calls
/// [`AgentServer::forget`](crate::AgentServer::forget) when a key is removed.
pub trait AgentHost: Send + Sync + 'static {
    /// Every paired phone, connected or not, the focused one first. Asked for each call, so a
    /// [`PeerPhone`](crate::PeerPhone) made on the spot is right.
    fn phones(&self) -> Vec<Arc<dyn Phone>>;

    /// This computer's name, as the phone lists it under Settings > Computers.
    fn computer_name(&self) -> String;

    /// The agents that may connect now, from settings.
    fn agents(&self) -> Vec<AgentToken>;

    /// The agent with this id made a call at `at`: save it as `last_used`. At most once a minute for each agent.
    fn used(&self, id: &str, at: Millis);

    /// The server started, stopped or failed to start: show its new [`status`](crate::AgentServer::status).
    fn changed(&self);

    fn now(&self) -> Millis {
        calm_logic::time::now()
    }

    /// The waits between looks at the screen.
    fn sleep(&self, time: Duration) -> Boxed<'static, ()> {
        Box::pin(tokio::time::sleep(time))
    }
}
