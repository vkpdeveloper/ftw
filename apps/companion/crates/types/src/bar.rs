//! What Search or ask reads and runs (`src/shared/bar.ts`, `palette.ts`, `barcalc.ts`, `bartiming.ts`).

use std::collections::BTreeMap;

use serde::{Deserialize, Serialize};

use crate::Millis;
use crate::bridge::{OsName, PathKind, View};
use crate::protocol::*;

names! { pub enum BarTimeKind { Open = "open", Key = "key", Reply = "reply", Ponshi = "ponshi" } }

model! {
    pub struct Rates { pub date: String, pub fetched: Millis, pub rates: BTreeMap<String, f64> }
    pub struct BarPhone {
        pub id: String, pub name: String, pub connected: bool, pub path: Option<PathKind>, pub relayed: bool, pub features: Vec<Feature>,
        pub last_seen: Option<Millis>, pub next_try: Option<Millis>,
    }
    pub struct BarContact { pub id: String, pub name: String, pub numbers: Vec<String>, pub starred: bool, pub times: Option<i64>, pub last: Option<Millis> }
    pub struct BarGlance { pub next_alarm: Option<Millis>, pub steps: Option<i64>, pub at: Millis }
    pub struct BarCall { pub number: String, pub name: Option<String>, #[serde(rename = "type")] pub kind: CallLogType, pub time: Millis }
    pub struct BarThread {
        pub thread_id: String, pub address: String, pub name: Option<String>, pub snippet: String, pub time: Millis, pub unread: bool, pub group: Option<bool>,
    }
    pub struct BarReplyable { pub key: String, pub pkg: String, pub app_name: String, pub title: String, pub senders: Vec<String>, pub time: Millis }
    pub struct BarTask { pub id: String, pub text: String, pub done: bool, pub date: Option<String> }
    pub struct BarNote { pub id: String, pub text: String }
    pub struct BarHabit { pub id: String, pub name: String, pub done_today: bool }
    pub struct BarPhoto { pub id: String, pub name: String, pub time: Millis }
    pub struct BarMedia { pub playing: bool, pub title: Option<String>, pub artist: Option<String>, pub app_name: Option<String> }
    pub struct BarScreenTime { pub minutes: f64, pub top: Vec<BarTimeApp>, pub at: Millis }
    pub struct BarTimeApp { pub label: String, pub minutes: f64 }
    pub struct Pick { pub n: f64, pub at: Millis, pub hours: Option<Vec<f64>> }
    pub struct RecentPick { pub id: String, pub at: Millis }
    pub struct BarData {
        pub os: OsName, pub phone: Option<BarPhone>, pub device: Option<DeviceStatus>, pub device_at: Millis, pub deep: Option<DeepState>,
        pub media: Option<BarMedia>, pub media_at: Millis, pub profile: Option<ProfileState>, pub otp: Option<Otp>, pub ringing: bool,
        pub call: Option<CallState>, pub apps: Vec<PhoneApp>, pub screen_time: Option<BarScreenTime>, pub notifications: usize,
        pub tasks: Vec<BarTask>, pub notes: Vec<BarNote>, pub habits: Vec<BarHabit>, pub chats: Vec<ChatSummary>, pub last_photo: Option<BarPhoto>,
        pub contacts: Vec<BarContact>, pub calls: Vec<BarCall>, pub threads: Vec<BarThread>, pub replies: Vec<BarReplyable>,
        pub glance: Option<BarGlance>, pub torch: Option<bool>, pub rates: Option<Rates>, pub memory: PaletteMemory, pub keys: BTreeMap<String, String>,
    }
    pub struct BarOutcome { pub ok: bool, pub msg: Option<String>, pub stay: Option<bool> }
    pub struct BarTime { pub kind: BarTimeKind, pub ms: f64, pub what: Option<String> }
}

/// Picks, pins and hidden rows, as kept in `bar.json`.
#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct PaletteMemory {
    pub picks: BTreeMap<String, BTreeMap<String, Pick>>,
    pub all: BTreeMap<String, Pick>,
    pub pins: Vec<String>,
    pub hidden: Vec<String>,
    pub recent: Vec<RecentPick>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(tag = "t", rename_all = "camelCase")]
pub enum MemoryChange {
    Pick { id: String, prefix: String, at: Millis },
    Pin { id: String, on: bool },
    Hide { id: String },
    Clear,
}

/// What a row runs in the host. Saved with keys given to rows, so the tags are the Electron app's.
#[serde_with::skip_serializing_none]
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(tag = "do", rename_all = "camelCase", rename_all_fields = "camelCase")]
pub enum BarAction {
    Ring { on: bool },
    Dnd { on: bool },
    Ringer { mode: Ringer },
    DeepStart { minutes: u32, goal: Option<String> },
    DeepEnd,
    Camera { mode: ShotMode },
    Volume { step: i32 },
    Media { action: MediaAction },
    Profile { id: String },
    App { pkg: String, shortcut_id: Option<String>, mirror: bool },
    Launcher { screen: LauncherScreen },
    View { view: View },
    Mirror,
    SendClipboard,
    SendFinder,
    CopyCode,
    LastPhoto,
    ClipLink,
    Notif { phone_id: String, pkg: String, title: String, time: Millis, search: String, here: Option<bool> },
    List { kind: SyncKind },
    Chat { chat_id: Option<String> },
    Task { text: String, date: String, time: Option<String> },
    Spend { amount: f64, note: Option<String> },
    Habit { id: String },
    Copy { text: String },
    AnswerCall,
    DeclineCall,
    System { command: SystemCommand, mirror: Option<bool> },
    Clock { set: ClockSet },
    Dial { number: String, name: Option<String> },
    PhoneFile { entry: PhoneEntry, reveal: bool },
    Sms { address: String, body: String, name: Option<String> },
    Reply { key: String, text: String, to: String },
    Thread { thread_id: String, address: String, name: Option<String> },
}
