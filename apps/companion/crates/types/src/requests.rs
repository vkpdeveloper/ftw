//! Every request this computer sends the phone, with its params and its answer, checked by the
//! compiler at each call: `ui.request(SmsThreads { limit: Some(60) }, |ui, tx, answer| ..)`.

use serde::{Deserialize, Serialize, de::DeserializeOwned};

use crate::Millis;
use crate::protocol::*;

pub trait Request: Serialize + Clone + Send + 'static {
    /// The message's name on the wire.
    const T: &'static str;
    type Answer: DeserializeOwned + Clone + Send + Sync + 'static;
}

/// An answer with nothing in it.
#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
pub struct Empty {}

macro_rules! requests {
    ($($t:literal $name:ident { $($f:ident : $ft:ty),* } -> $answer:ty;)*) => {
        $(
            #[serde_with::skip_serializing_none]
            #[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
            #[serde(rename_all = "camelCase")]
            pub struct $name { $(pub $f: $ft),* }
            impl Request for $name { const T: &'static str = $t; type Answer = $answer; }
        )*
        /// Every request name, for checks at the edge.
        pub const REQUEST_NAMES: &[&str] = &[$($t),*];
    };
}

macro_rules! answers {
    ($($(#[$m:meta])* $name:ident { $($(#[$fm:meta])* $f:ident : $ft:ty),* $(,)? })*) => {$(
        $(#[$m])*
        #[serde_with::skip_serializing_none]
        #[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
        #[serde(rename_all = "camelCase")]
        pub struct $name { $($(#[$fm])* pub $f: $ft),* }
    )*};
}

answers! {
    Notifs { #[serde(deserialize_with = "each")] items: Vec<Notif> }
    LoggedNotifs { log: String, #[serde(deserialize_with = "each")] items: Vec<LoggedNotif>, last: i64 }
    Data { data: String }
    ThumbData { data: String, w: u32, h: u32 }
    Threads { #[serde(deserialize_with = "each")] threads: Vec<SmsThread> }
    Messages { #[serde(deserialize_with = "each")] messages: Vec<SmsMessage> }
    /// `name` is only there for a part of a text.
    StreamInfo { stream: u32, size: u64, mime: String, name: Option<String> }
    ReadHow { how: String }
    Contacts { #[serde(deserialize_with = "each")] contacts: Vec<Contact> }
    Calls { #[serde(deserialize_with = "each")] calls: Vec<CallLogEntry> }
    Photos { #[serde(deserialize_with = "each")] photos: Vec<Photo> }
    Roots { #[serde(deserialize_with = "each")] roots: Vec<StorageRoot> }
    Listing { path: String, #[serde(deserialize_with = "each")] entries: Vec<PhoneEntry> }
    Entry { entry: PhoneEntry }
    Entries { #[serde(deserialize_with = "each")] entries: Vec<PhoneEntry>, truncated: Option<bool>, failed: Option<u32> }
    Deleted { deleted: u32 }
    Trashed { #[serde(deserialize_with = "each")] items: Vec<TrashedEntry>, failed: Option<u32> }
    ProximityKeyAnswer { key: String, epoch_ms: i64, now: Option<Millis>, service: Option<String> }
    UnlockKeys { unlock_key: String, approve_key: Option<String> }
    UnlockSig { sig: String, key: Option<String>, k: String }
    KeyAnswer { key: String }
    SigAnswer { sig: String }
    Apps { #[serde(deserialize_with = "each")] apps: Vec<PhoneApp> }
    Shortcuts { #[serde(deserialize_with = "each")] shortcuts: Vec<AppShortcut> }
    SyncOne { item: SyncItem }
    TimeDays { #[serde(deserialize_with = "each")] days: Vec<ScreenTimeDay> }
    Chats { #[serde(deserialize_with = "each")] chats: Vec<ChatSummary>, bot: Option<String> }
    ChatMessages { #[serde(deserialize_with = "each")] messages: Vec<ChatMessage> }
    ChatSent { chat_id: String, title: Option<String>, text: Option<String>, #[serde(default, deserialize_with = "each_if_any")] messages: Option<Vec<ChatMessage>> }
    ControlAnswer { control: Option<bool> }
    /// The switches `screen.set` changed, as the phone echoes them.
    ScreenSetAnswer {
        width: u32, height: u32, awake: Option<bool>, low_latency: Option<bool>, interactive: Option<bool>, stats: Option<bool>, paused: Option<bool>,
        frame_rate60: Option<bool>, thread_boost: Option<bool>, thermal: Option<bool>,
    }
}

requests! {
    "notif.list" NotifList {} -> Notifs;
    "notif.history" NotifHistory { log: Option<String>, after: Option<i64>, off: Option<bool> } -> LoggedNotifs;
    "notif.reply" NotifReply { key: String, text: String } -> Empty;
    "notif.action" NotifActionRun { key: String, action_id: String } -> Empty;
    "notif.image" NotifImage { key: String, image_id: String } -> Data;
    "notif.open" NotifOpen { key: String } -> Empty;
    "app.icon" AppIcon { pkg: String } -> Data;
    "sms.threads" SmsThreads { limit: Option<u32> } -> Threads;
    "sms.messages" SmsMessages { thread_id: String, before: Option<Millis>, limit: Option<u32> } -> Messages;
    "sms.send" SmsSend { address: String, body: String } -> Empty;
    "sms.thumb" SmsThumb { part_id: String } -> ThumbData;
    "sms.part" SmsPart { part_id: String } -> StreamInfo;
    "mms.send" MmsSend { addresses: Vec<String>, body: Option<String>, attachments: Option<Vec<Upload>> } -> Empty;
    "sms.read" SmsRead { thread_id: String } -> ReadHow;
    "call.answer" CallAnswer {} -> Empty;
    "call.decline" CallDecline {} -> Empty;
    "call.dial" CallDial { number: String } -> Empty;
    "contacts.search" ContactsSearch { q: String } -> Contacts;
    "contacts.list" ContactsListGet { rev: Option<String> } -> ContactsList;
    "calllog.list" CalllogList { before: Option<Millis>, after: Option<Millis>, limit: Option<u32> } -> Calls;
    "photos.recent" PhotosRecent { limit: Option<u32>, before: Option<Millis> } -> Photos;
    "photos.thumb" PhotosThumb { photo_id: String } -> Data;
    "photos.get" PhotosGet { photo_id: String, offset: Option<u64>, length: Option<u64> } -> MediaPart;
    "files.roots" FilesRoots {} -> Roots;
    "files.list" FilesList { path: String } -> Listing;
    "files.stat" FilesStat { path: String } -> Entry;
    "files.search" FilesSearch { q: String, limit: Option<u32> } -> Entries;
    "files.get" FilesGet { path: String, offset: Option<u64>, length: Option<u64> } -> MediaPart;
    "files.put" FilesPut { path: String, name: String, size: u64, stream: u32 } -> Entry;
    "files.mkdir" FilesMkdir { path: String, name: String } -> Entry;
    "files.rename" FilesRename { path: String, name: String } -> Entry;
    "files.delete" FilesDelete { paths: Vec<String> } -> Deleted;
    "files.move" FilesMove { paths: Vec<String>, to: String } -> Entries;
    "files.thumb" FilesThumb { path: String } -> Data;
    "files.recent" FilesRecent { limit: Option<u32> } -> Entries;
    "files.usage" FilesUsage { path: String } -> StorageUse;
    "files.trash" FilesTrash { paths: Vec<String> } -> Trashed;
    "files.replace" FilesReplace { path: String, name: String } -> Entry;
    "files.trashed" FilesTrashed {} -> Trashed;
    "files.restore" FilesRestore { ids: Vec<String> } -> Entries;
    "files.trashEmpty" FilesTrashEmpty { ids: Option<Vec<String>> } -> Deleted;
    "device.status" DeviceStatusGet {} -> DeviceStatus;
    "ringer.set" RingerSet { mode: Ringer } -> Empty;
    "dnd.set" DndSet { on: bool } -> Empty;
    "device.volume" DeviceVolume { step: Option<i32>, level: Option<f64> } -> VolumeLevel;
    "find.ring" FindRing { on: bool } -> Empty;
    "screen.wake" ScreenWake {} -> ScreenWoken;
    "device.glance" DeviceGlanceGet {} -> DeviceGlance;
    "system.run" SystemRun { command: SystemCommand } -> SystemRunResult;
    "media.control" MediaControl { action: MediaAction } -> Empty;
    "proximity.key" ProximityKey {} -> ProximityKeyAnswer;
    "unlock.setup" UnlockSetup { k: String } -> UnlockKeys;
    "unlock.ping" UnlockPing {} -> Empty;
    "unlock.ask" UnlockAsk { nonce: String, t: Millis, ask_first: bool } -> UnlockSig;
    "unlock.keychain" UnlockKeychain { nonce: String } -> UnlockSig;
    "unlock.forget" UnlockForget {} -> Empty;
    "unlock.auth" UnlockAuth { nonce: String, user: String, host: String, right: String, client: String } -> UnlockSig;
    "sudo.key" SudoKey {} -> KeyAnswer;
    "sudo.ask" SudoAsk { nonce: String, user: String, host: String, command: String } -> SigAnswer;
    "apps.list" AppsList {} -> Apps;
    "app.open" AppOpen { pkg: String, shortcut_id: Option<String> } -> Empty;
    "app.shortcuts" AppShortcutsGet { pkg: String } -> Shortcuts;
    "launcher.caps" LauncherCapsGet {} -> LauncherCapsAnswer;
    "launcher.open" LauncherOpen { screen: LauncherTarget } -> Empty;
    "deep.state" DeepStateGet {} -> DeepState;
    "deep.start" DeepStart { goal: Option<String>, minutes: u32 } -> Empty;
    "deep.end" DeepEnd {} -> Empty;
    "profile.set" ProfileSet { profile_id: String } -> Empty;
    "sync.list" SyncList { kind: SyncKind } -> SyncItems;
    "sync.upsert" SyncUpsert { kind: SyncKind, item: serde_json::Map<String, serde_json::Value> } -> SyncOne;
    "sync.delete" SyncDelete { kind: SyncKind, item_id: String, date: Option<String> } -> Empty;
    "screentime.days" ScreentimeDays { days: u32 } -> TimeDays;
    "assistant.ask" AssistantAsk { text: Option<String>, chat_id: Option<String>, choice: Option<String> } -> AssistantAnswer;
    "chats.list" ChatsList {} -> Chats;
    "chats.get" ChatsGet { chat_id: String } -> ChatMessages;
    "chats.send" ChatsSend { chat_id: Option<String>, text: String, attachments: Option<Vec<Upload>> } -> ChatSent;
    "chats.thumb" ChatsThumb { attachment_id: String } -> Data;
    "chats.file" ChatsFile { attachment_id: String } -> StreamInfo;
    "screen.start" ScreenStart {
        max_size: Option<u32>, rotate: Option<bool>, bitrate: Option<u64>, start_bitrate: Option<u64>, low_latency: Option<bool>,
        frame_rate60: Option<bool>, thread_boost: Option<bool>, thermal: Option<bool>
    } -> ScreenStarted;
    "screen.resume" ScreenResume { stream: u32 } -> ScreenStarted;
    "screen.set" ScreenSet {
        max_size: Option<u32>, bitrate: Option<u64>, awake: Option<bool>, low_latency: Option<bool>, interactive: Option<bool>, stats: Option<bool>,
        paused: Option<bool>, frame_rate60: Option<bool>, thread_boost: Option<bool>, thermal: Option<bool>
    } -> ScreenSetAnswer;
    "screen.key" ScreenKey {} -> Empty;
    "screen.audio.set" ScreenAudioSet { on: bool, mute_phone: Option<bool> } -> ScreenAudio;
    "control.gesture" ControlGesture { path: Vec<f64>, wait: Option<bool> } -> Empty;
    "control.touch" ControlTouchDown { phase: TouchPhase, path: Vec<f64>, time: Option<bool> } -> TouchDown;
    "control.pinch" ControlPinchDown { phase: TouchPhase, path: Vec<f64> } -> Empty;
    "control.text" ControlText { text: String } -> Empty;
    "control.key" ControlKeyPress { key: InputKey } -> Empty;
    "control.nav" ControlNavPress { action: ControlNav } -> Empty;
    "control.input" ControlInput { ops: Vec<InputOp> } -> Empty;
    "control.stop" ControlStop {} -> Empty;
    "control.resume" ControlResume {} -> ControlAnswer;
    "camera.capture" CameraCapture { mode: ShotMode } -> CameraShot;
    "camera.start" CameraStart { facing: Option<Facing>, max_size: Option<u32> } -> CameraStarted;
    "camera.set" CameraSet { facing: Option<Facing>, torch: Option<bool> } -> CameraState;
    "camera.key" CameraKey {} -> Empty;
}

/// `clock.set` takes the tagged union itself as its params.
impl Request for ClockSet {
    const T: &'static str = "clock.set";
    type Answer = ClockHandedOff;
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct VolumeLevel {
    pub level: f64,
    #[serde(default)]
    pub min: f64,
    pub max: f64,
}

/// Older phones leave `dnd_access` out and have it.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LauncherCapsAnswer {
    pub screens: Vec<String>,
    #[serde(default = "yes")]
    pub dnd_access: bool,
}

fn yes() -> bool {
    true
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct SyncItems {
    /// One without an id cannot be shown or changed, so it is left out.
    #[serde(deserialize_with = "each")]
    pub items: Vec<SyncItem>,
}
