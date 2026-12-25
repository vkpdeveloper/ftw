//! What the tools remember for one agent between calls.

use std::sync::Arc;

use calm_mcp_dev::apps::PhoneApp;
use calm_types::Millis;

use crate::phone::{Session, StartInfo};
use crate::screen::{Node, Screen, Seen, screen_lines};

#[derive(Clone)]
pub(crate) struct Started {
    pub session: Session,
    pub at: Millis,
    pub info: StartInfo,
}

pub(crate) struct KnownApps {
    pub session: Session,
    pub at: Millis,
    pub list: Arc<Vec<PhoneApp>>,
}

#[derive(Default)]
pub(crate) struct AgentState {
    /// The phone this agent uses, once picked.
    pub phone_id: Option<String>,
    /// The last `agent.start`, on which connection, and its answer.
    pub started: Option<Started>,
    /// The snapshot element numbers refer to, and its elements.
    pub snap: Option<i64>,
    pub screen: Option<Arc<Screen>>,
    /// The screen read before that one, so a number from it is found again by its words.
    pub prev: Option<Arc<Screen>>,
    /// That screen's snapshot number, sent with the words to a phone that finds the element again itself.
    pub prev_snap: Option<i64>,
    /// The screen's size as last read, in pixels.
    pub size: Option<(f64, f64)>,
    /// Whether the keyboard was open on the screen last read.
    pub keyboard: Option<bool>,
    /// What the elements said, to notice a scroll that changed nothing.
    pub look: Option<Arc<str>>,
    /// The lines of the screen the agent last got, for telling it only what changed next.
    pub seen: Option<Seen>,
    /// How many screen pixels one pixel of the last screenshot is.
    pub shot: Option<f64>,
    pub apps: Option<KnownApps>,
    /// When recent texts and replies went out, for a burst check.
    pub sends: Vec<Millis>,
    /// The `wait_for` under way: what it waits for and since when, so calling it again carries on.
    pub waiting: Option<(String, Millis)>,
    /// This agent's background run: the phone's hidden display its calls act on.
    pub hidden: Option<i64>,
}

/// What a screen says and where, whatever its numbers.
fn look(screen: &Screen) -> Arc<str> {
    use std::fmt::Write;
    let mut look = screen.pkg.clone();
    for node in &screen.nodes {
        let _ = write!(look, "\n{}|{}|{:?}", node.text.as_deref().unwrap_or_default(), node.desc.as_deref().unwrap_or_default(), node.b);
    }
    look.into()
}

impl AgentState {
    pub fn remember(&mut self, screen: &Arc<Screen>, all: bool) {
        if self.screen.is_some() && self.snap != Some(screen.snap) {
            self.prev = self.screen.take();
            self.prev_snap = self.snap;
        }
        self.snap = Some(screen.snap);
        self.screen = Some(screen.clone());
        if screen.w > 0.0 && screen.h > 0.0 {
            self.size = Some((screen.w, screen.h));
        }
        self.keyboard = Some(screen.keyboard);
        self.seen = Some(Seen { pkg: screen.pkg.clone(), lines: screen_lines(screen, all) });
        self.look = Some(look(screen));
    }

    /// Nothing known of the screen: it shows an app agents can't use.
    pub fn forget_screen(&mut self) {
        self.snap = None;
        self.screen = None;
        self.prev = None;
        self.prev_snap = None;
        self.look = None;
        self.seen = None;
        self.keyboard = None;
    }

    /// The background run is over, and its screen with it.
    pub fn forget_background(&mut self) {
        self.hidden = None;
        self.screen = None;
        self.seen = None;
    }

    pub fn nodes(&self) -> &[Node] {
        self.screen.as_ref().map_or(&[], |screen| &screen.nodes)
    }

    pub fn node(&self, i: i64) -> Option<&Node> {
        self.screen.as_ref()?.node(i)
    }

    /// The app the agent last saw on screen.
    pub fn seen_pkg(&self) -> Option<String> {
        self.seen.as_ref().map(|seen| seen.pkg.clone())
    }

    pub fn acts(&self, name: &str) -> bool {
        self.started.as_ref().is_some_and(|started| started.info.acts.iter().any(|act| act == name))
    }
}
