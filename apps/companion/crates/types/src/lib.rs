//! The contract every CalmOS companion crate shares: the phone's wire messages ([`protocol`]),
//! what the windows see of the host ([`bridge`]), and what they ask of it ([`action`]).
//!
//! Field names serialize as the phone and the Electron app's saved files write them, so an
//! installed profile and a paired phone keep working.

/// Plain data: cloneable, comparable, camelCase on the wire, and `None` left out rather than null.
macro_rules! model {
    ($($(#[$m:meta])* pub struct $name:ident { $($body:tt)* })*) => {$(
        $(#[$m])*
        #[serde_with::skip_serializing_none]
        #[derive(Clone, Debug, PartialEq, serde::Serialize, serde::Deserialize)]
        #[serde(rename_all = "camelCase")]
        pub struct $name { $($body)* }
    )*};
}

/// A closed set of names. [`Self::ALL`] keeps the order they are declared in.
macro_rules! names {
    ($($(#[$m:meta])* pub enum $name:ident { $($(#[$vm:meta])* $v:ident = $s:literal),* $(,)? })*) => {$(
        $(#[$m])*
        #[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, PartialOrd, Ord, serde::Serialize, serde::Deserialize)]
        pub enum $name { $($(#[$vm])* #[serde(rename = $s)] $v),* }
        impl $name {
            pub const ALL: &'static [Self] = &[$(Self::$v),*];
            pub const fn as_str(self) -> &'static str { match self { $(Self::$v => $s),* } }
            pub fn parse(text: &str) -> Option<Self> { match text { $($s => Some(Self::$v),)* _ => None } }
        }
        impl std::fmt::Display for $name {
            fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result { f.write_str(self.as_str()) }
        }
    )*};
}

pub mod action;
pub mod bar;
pub mod bridge;
pub mod protocol;
pub mod requests;

pub use action::{Action, Host, HostEvent, Reply, Sink};
pub use bridge::{PushEvent, Settings, Snapshot, View, WindowKind};

/// Unix time in milliseconds, as the phone and the saved files write it.
pub type Millis = i64;
