//! What the dev tools need of the phone, of the agent's turn on it, and of this computer.

use std::future::Future;
use std::path::{Path, PathBuf};
use std::pin::Pin;
use std::time::Duration;
use std::{fs, io};

use calm_types::Millis;
use calm_types::bridge::{PathKind, Refused};
use calm_types::protocol::Feature;
use serde_json::{Map, Value};

use crate::film::FilmFrame;
use crate::{command, filmmaker};

pub type Boxed<'a, T> = Pin<Box<dyn Future<Output = T> + Send + 'a>>;

/// The fields of a request to the phone, or of its answer.
pub type Fields = Map<String, Value>;

/// Why a tool can't do what it was asked, worded for the agent.
#[derive(Clone, Debug, PartialEq)]
pub struct ToolFail {
    pub message: String,
    /// The phone's own refusal, when that is why.
    pub failure: Option<Refused>,
}

impl ToolFail {
    pub fn new(message: impl Into<String>) -> Self {
        Self { message: message.into(), failure: None }
    }
}

/// This computer's adb and the phone's serial, while the phone is on the USB cable.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Cable {
    pub bin: String,
    pub serial: String,
}

/// Follows a file on its way to the phone.
pub trait SendWatch: Send + Sync {
    /// The stream it goes on, so it can be cancelled.
    fn stream(&self, _stream: u32) {}
    /// Bytes on the wire so far.
    fn sent(&self, _bytes: u64) {}
}

/// The phone a tool acts on.
pub trait DevPhone: Send + Sync {
    /// Its id; its name while it has none.
    fn id(&self) -> String;
    fn name(&self) -> String;
    fn path(&self) -> Option<PathKind>;
    fn has(&self, feature: Feature) -> bool;
    fn cable(&self) -> Option<Cable>;
    /// Announces the file at `path` with a message `t` and streams it. False when the phone didn't take all of it.
    fn send_file<'a>(&'a self, t: &'static str, fields: Fields, path: &'a Path, watch: &'a dyn SendWatch) -> Boxed<'a, bool>;
}

/// The tool call under way: requests go through it, so a refusal is worded as this agent's error.
pub trait DevTurn: Send + Sync {
    /// The phone's answer to `t`; the usual timeout for `t` when none is given.
    fn request(&self, t: &'static str, params: Fields, timeout: Option<Duration>) -> Boxed<'_, Result<Fields, ToolFail>>;
    /// The same with the agent's name on it, once the phone knows the agent is at work.
    fn agent(&self, t: &'static str, params: Fields) -> Boxed<'_, Result<Fields, ToolFail>>;
    /// The same, never waited on, for what only shows on the phone: nobody hears its answer.
    fn tell(&self, t: &'static str, params: Fields);
    /// Whether the phone's agent side lists `act` (`draw2`).
    fn acts(&self, act: &str) -> bool;
    /// Opens the app fresh and answers with its screen, as `open_app` does.
    fn open_package<'a>(&'a self, pkg: &'a str) -> Boxed<'a, Result<String, ToolFail>>;
}

/// Whose call this is, and on which phone.
#[derive(Clone, Copy)]
pub struct CallContext<'a> {
    pub phone: &'a dyn DevPhone,
    pub turn: &'a dyn DevTurn,
    /// The agent's name, for reports.
    pub agent: &'a str,
    /// The agent's id, which no other agent shares; its name when it has none.
    pub key: &'a str,
}

/// What a command on this computer came to.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct Ran {
    pub ok: bool,
    pub stdout: String,
    /// Its error output, or why it never ran.
    pub stderr: String,
}

/// This computer. Every method has the real thing as its default, so the host only implements what it changes.
pub trait DevHost: Send + Sync {
    fn now(&self) -> Millis {
        calm_logic::time::now()
    }

    /// Where test runs go, as `<package>/<when>`.
    fn runs_dir(&self) -> PathBuf {
        std::env::home_dir().unwrap_or_default().join("CalmOS").join("Dev runs")
    }

    /// Saves a file of a run, making its folder.
    fn write(&self, path: &Path, data: &[u8]) -> io::Result<()> {
        if let Some(folder) = path.parent() {
            fs::create_dir_all(folder)?;
        }
        fs::write(path, data)
    }

    /// Runs adb with no shell in between.
    fn adb(&self, bin: String, args: Vec<String>, timeout: Duration) -> Boxed<'static, Ran> {
        Box::pin(command::run_adb(bin, args, timeout))
    }

    /// Draws a run's film to `out`; false when it can't be made here, and the run gets a flip-book instead.
    fn make_film(&self, frames: Vec<FilmFrame>, out: PathBuf) -> Boxed<'static, bool> {
        Box::pin(filmmaker::make_film(frames, out))
    }
}

/// This computer as it is.
pub struct ThisComputer;

impl DevHost for ThisComputer {}
