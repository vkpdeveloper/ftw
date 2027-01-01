//! Message shapes from docs/companion-protocol.md (`src/shared/protocol.ts`).

use std::collections::BTreeMap;

use serde::{Deserialize, Deserializer, Serialize, de::DeserializeOwned};
use serde_json::{Map, Value};

use crate::Millis;

names! {
    /// What a side lists in its `hello`. docs/protocol.md says what each one means.
    pub enum Feature {
        Notifications = "notifications", NotifHistory = "notifHistory", Otp = "otp", Sms = "sms", Mms = "mms",
        ReadSync = "readSync", Calls = "calls", Contacts = "contacts", Calllog = "calllog", Clipboard = "clipboard",
        Clipimage = "clipimage", Clipjpeg = "clipjpeg", Files = "files", Links = "links", Photos = "photos",
        Videos = "videos", Phonefiles = "phonefiles", FilesSearch = "filesSearch", FilesManager = "filesManager",
        FilesReplace = "filesReplace", FilesRange = "filesRange", Device = "device", System = "system", Clock = "clock",
        Glance = "glance", Media = "media", Remote = "remote", Proximity = "proximity", Apps = "apps",
        AppsChanged = "appsChanged", Launcher = "launcher", Deep = "deep", Profiles = "profiles", Sync = "sync",
        Screentime = "screentime", Assistant = "assistant", Chats = "chats", Screen = "screen",
        ScreenResume = "screenResume", ScreenWake = "screenWake", MirrorAudio = "mirror.audio",
        MirrorAudioMute = "mirror.audio.mute", MirrorTests = "mirrorTests", Control = "control", Typing = "typing",
        Pinch = "pinch", ControlResume = "controlResume", Camera = "camera", LiveAck = "liveAck",
        CameraKeys = "cameraKeys", AdaptiveBitrate = "adaptiveBitrate", InteractiveVideo = "interactiveVideo",
        MirrorStatusBar = "mirror.statusBar", MirrorProtection = "mirror.protection", MirrorNudge = "mirror.nudge",
        SlowPing = "slowPing", Same = "same", Zjson = "zjson", Agent = "agent", AgentInstall = "agentInstall",
        AgentWait = "agentWait", AgentHandoff = "agentHandoff", Dev = "dev", DevSwitches = "devSwitches",
        DevDrop = "devDrop", DevInspect = "devInspect", DevRecord = "devRecord", AgentDo = "agentDo",
        FineAck = "fineAck", Unlock = "unlock", LoginKeychain = "loginKeychain", Sudo = "sudo", Mic = "mic",
        Headset = "headset",
    }
    pub enum Platform { Android = "android", Macos = "macos", Linux = "linux", Windows = "windows" }
    pub enum CallLogType { In = "in", Out = "out", Missed = "missed", Rejected = "rejected", Blocked = "blocked", Voicemail = "voicemail" }
    pub enum CallPhase { Ringing = "ringing", Active = "active", Idle = "idle" }
    pub enum Ringer { Normal = "normal", Vibrate = "vibrate", Silent = "silent" }
    pub enum MediaAction { Play = "play", Pause = "pause", Next = "next", Prev = "prev", VolumeUp = "volume_up", VolumeDown = "volume_down" }
    pub enum SystemCommand {
        TorchOn = "torch_on", TorchOff = "torch_off", TorchToggle = "torch_toggle", Lock = "lock", Screenshot = "screenshot",
        Notifications = "notifications", QuickSettings = "quick_settings", Recents = "recents", WifiPanel = "wifi_panel",
        BluetoothPanel = "bluetooth_panel", InternetPanel = "internet_panel", VolumePanel = "volume_panel",
    }
    pub enum RemoteAction {
        PlayPause = "play_pause", Next = "next", Prev = "prev", VolumeUp = "volume_up", VolumeDown = "volume_down", Mute = "mute",
        VolumeSet = "volume_set", Lock = "lock", SlideNext = "slide_next", SlidePrev = "slide_prev", SlidesStart = "slides_start", SlidesEnd = "slides_end",
    }
    pub enum SyncKind { Tasks = "tasks", Spends = "spends", Habits = "habits", Notes = "notes" }
    pub enum StepKind { Thought = "thought", Tool = "tool" }
    pub enum StepState { Active = "active", Done = "done", Failed = "failed" }
    pub enum AttachmentKind { Image = "image", File = "file" }
    pub enum Theme { Dark = "dark", Light = "light" }
    pub enum Protection { On = "on", Off = "off", Unknown = "unknown" }
    /// A part of a touch or pinch sent as it happens.
    pub enum TouchPhase { Down = "down", Move = "move", Up = "up", Cancel = "cancel" }
    /// A key `control.input` takes. `control.key` takes all but the last four.
    pub enum InputKey {
        Backspace = "backspace", Delete = "delete", Enter = "enter", Tab = "tab", Left = "left", Right = "right", Up = "up", Down = "down",
        Home = "home", End = "end", SelectAll = "select_all", Copy = "copy", Cut = "cut",
        Undo = "undo", Redo = "redo", PageUp = "page_up", PageDown = "page_down",
    }
    pub enum InputBy { Word = "word", Line = "line", Doc = "doc" }
    pub enum ControlNav {
        Back = "back", Home = "home", Recents = "recents", Notifications = "notifications", QuickSettings = "quick_settings",
        Lock = "lock", VolumeUp = "volume_up", VolumeDown = "volume_down",
    }
    pub enum Facing { Back = "back", Front = "front", External = "external" }
    pub enum ShotMode { Photo = "photo", Document = "document" }
    /// on: the phone is quiet. unsupported: its own volume lowers the shared sound too, so it keeps playing.
    pub enum PhoneMuteState { On = "on", Off = "off", Unsupported = "unsupported" }
    pub enum LauncherScreen { Notifications = "notifications", Apps = "apps", Search = "search", Tasks = "tasks", Settings = "settings" }
    pub enum LauncherTarget {
        Notifications = "notifications", Apps = "apps", Search = "search", Tasks = "tasks", Settings = "settings", DndAccess = "dnd_access",
    }
    pub enum Semantic {
        Reply = "reply", MarkRead = "mark_read", MarkUnread = "mark_unread", Delete = "delete", Archive = "archive", Mute = "mute",
        Unmute = "unmute", ThumbsUp = "thumbs_up", ThumbsDown = "thumbs_down", Call = "call",
        Priority = "mark_conversation_as_priority", Phishing = "conversation_is_phishing",
    }
}

model! {
    pub struct ScreenWoken { pub was_on: bool, pub locked: bool, pub asked: bool }

    /// A notification, with the richer fields newer phones send (`src/shared/richnotif.ts`). Only its key and app
    /// must be there: anything else a phone sends differently counts as missing, so the notification is still shown.
    #[serde_with::apply(_ => #[serde(default, deserialize_with = "or_default")])]
    pub struct Notif {
        #[serde_with(skip_apply)] pub key: String,
        #[serde_with(skip_apply)] pub pkg: String,
        pub app_name: String, pub title: String, pub text: String, pub time: Millis,
        pub can_reply: bool,
        #[serde_with(skip_apply)] #[serde(default, deserialize_with = "each_or_none")] pub actions: Vec<NotifAction>,
        #[serde_with(skip_apply)] #[serde(default, deserialize_with = "each_if_any")] pub messages: Option<Vec<NotifMessage>>,
        pub silent: bool,
        pub dnd_silenced: Option<bool>,
        pub can_open: Option<bool>, pub sub_text: Option<String>, pub category: Option<String>,
        /// The app's accent, `#RRGGBB`.
        pub color: Option<String>,
        /// Image ids for `notif.image`.
        pub picture: Option<String>, pub avatar: Option<String>,
        pub progress: Option<NotifProgress>, pub conversation: Option<Conversation>,
        pub replies: Option<Vec<String>>, pub lines: Option<Vec<String>>,
    }
    pub struct NotifAction {
        pub id: String, pub title: String,
        #[serde(default, deserialize_with = "or_default")] pub semantic: Option<Semantic>,
    }
    #[serde_with::apply(_ => #[serde(default, deserialize_with = "or_default")])]
    pub struct NotifMessage {
        pub sender: String, pub text: String, pub time: Millis,
        pub me: Option<bool>, pub avatar: Option<String>, pub picture: Option<String>,
    }
    pub struct NotifProgress { pub value: f64, pub max: f64, pub indeterminate: bool }
    pub struct Conversation { pub id: String, pub title: Option<String>, pub group: bool }
    /// A notification as the phone kept it for the history; `n` always goes up.
    #[serde_with::apply(_ => #[serde(default, deserialize_with = "or_default")])]
    pub struct LoggedNotif {
        #[serde_with(skip_apply)] pub n: i64,
        #[serde_with(skip_apply)] pub key: String,
        #[serde_with(skip_apply)] pub pkg: String,
        pub app_name: String, pub title: String, pub text: String, pub time: Millis,
        #[serde_with(skip_apply)] #[serde(default, deserialize_with = "each_if_any")] pub messages: Option<Vec<NotifMessage>>,
        pub sub_text: Option<String>, pub category: Option<String>,
        pub conversation: Option<Conversation>, pub lines: Option<Vec<String>>, pub code_hidden: Option<bool>,
    }
    pub struct Otp { pub code: String, pub app_name: String, pub time: Millis }

    pub struct SmsThread {
        #[serde(deserialize_with = "id_text")] pub thread_id: String, pub address: String, pub name: Option<String>, pub snippet: String, pub time: Millis,
        #[serde(default, deserialize_with = "any_unread")] pub unread: bool,
        pub addresses: Option<Vec<String>>, pub names: Option<Vec<String>>, pub group: Option<bool>,
    }
    pub struct SmsMessage {
        #[serde(deserialize_with = "id_text")] pub id: String,
        #[serde(deserialize_with = "id_text")] pub thread_id: String, pub address: String, pub body: String, pub time: Millis, pub out: bool,
        pub mms: Option<bool>, #[serde(default, deserialize_with = "each_if_any")] pub parts: Option<Vec<MmsPart>>, pub recipients: Option<Vec<String>>, pub name: Option<String>, pub waiting: Option<bool>,
    }
    pub struct MmsPart { pub part_id: String, pub mime: String, pub name: Option<String> }
    pub struct CallLogEntry {
        pub call_id: String, pub number: String, pub name: Option<String>, #[serde(rename = "type")] pub kind: CallLogType,
        pub time: Millis, pub duration: i64, pub new: Option<bool>, pub hidden: Option<bool>, pub video: Option<bool>,
    }
    /// A file whose bytes follow the request on `stream` (mms.send, chats.send).
    pub struct Upload { pub stream: u32, pub name: String, pub size: u64, pub mime: String }
    pub struct CallState { pub state: CallPhase, pub number: Option<String>, pub name: Option<String> }
    pub struct Contact { pub name: String, pub numbers: Vec<String> }
    pub struct PhoneContact {
        pub id: String, pub name: String, pub numbers: Vec<String>, #[serde(default)] pub starred: bool,
        pub times_contacted: Option<i64>, pub last_contacted: Option<Millis>,
    }
    /// The whole list, or `unchanged` when the computer already holds `rev`.
    pub struct ContactsList { pub rev: String, pub unchanged: Option<bool>, #[serde(default, deserialize_with = "each_if_any")] pub contacts: Option<Vec<PhoneContact>>, pub truncated: Option<bool> }

    pub struct FileOffer { pub stream: u32, pub name: String, pub size: u64, pub mime: String, pub clip: Option<bool> }
    pub struct Photo {
        pub id: String, pub name: String, pub time: Millis, pub width: u32, pub height: u32, pub size: u64,
        /// "video", or missing for a photo.
        pub kind: Option<String>, pub duration: Option<i64>, pub mime: Option<String>,
    }
    /// A ranged photos.get or files.get answer; `size` is the whole file's.
    pub struct MediaPart {
        pub stream: u32, pub name: String, pub size: u64, pub mime: String,
        pub offset: Option<u64>, pub length: Option<u64>, pub modified: Option<Millis>,
    }
    pub struct PhoneEntry {
        pub name: String, pub path: String, pub dir: bool, pub size: u64, pub modified: Millis, pub mime: Option<String>, pub added: Option<Millis>,
    }
    pub struct TrashedEntry { #[serde(flatten)] pub entry: PhoneEntry, pub id: String, pub deleted: Millis }
    pub struct UsedEntry { #[serde(flatten)] pub entry: PhoneEntry, pub files: u64 }
    pub struct StorageUse { pub path: String, pub total: u64, #[serde(deserialize_with = "each")] pub items: Vec<UsedEntry>, #[serde(deserialize_with = "each")] pub biggest: Vec<PhoneEntry>, pub trash: u64, pub partial: Option<bool> }
    pub struct StorageRoot { pub path: String, pub name: String, pub free: u64, pub total: u64 }

    pub struct DeviceStatus {
        /// None when the phone cannot tell.
        pub battery: Option<i32>, pub charging: bool, pub ringer: Ringer, pub dnd: bool, pub dnd_sync: Option<bool>, pub dnd_show: Option<bool>,
    }
    pub struct MediaState {
        pub playing: bool, pub title: Option<String>, pub artist: Option<String>, pub app_name: Option<String>, pub pkg: Option<String>,
        pub position: Option<f64>, pub duration: Option<f64>, pub art: Option<String>,
    }
    pub struct LiveUpdate {
        pub key: String, pub pkg: String, pub app_name: String, pub title: String, pub status: String, pub trip: bool, pub percent: Option<f64>,
    }
    pub struct SystemRunResult { pub command: SystemCommand, pub message: String, pub torch: Option<bool>, pub to_clipboard: Option<bool> }
    pub struct ClockHandedOff {
        pub handed_off: bool, pub kind: String, pub hour: Option<u32>, pub minute: Option<u32>, pub seconds: Option<u32>, pub label: Option<String>, pub message: String,
    }
    pub struct DeviceGlance {
        pub next_alarm: Option<Millis>, pub steps: Option<i64>, pub screen_time_minutes: Option<f64>, pub battery: Option<i32>, pub charging: Option<bool>, pub deep: Option<bool>,
    }
    pub struct RemoteVolume { pub volume: Option<f64>, pub muted: Option<bool> }
    pub struct PhoneApp { pub pkg: String, pub label: String }
    pub struct AppShortcut { pub id: String, pub label: String }
    pub struct DeepState { pub active: bool, pub goal: Option<String>, pub ends_at: Option<Millis>, pub started_at: Option<Millis> }
    pub struct ProfileState { pub id: String, pub name: String, #[serde(deserialize_with = "each")] pub profiles: Vec<Profile> }
    pub struct Profile { pub id: String, pub name: String }
    /// Whatever the phone's own models serialize to. Fields not read here go back untouched.
    pub struct SyncItem { pub id: String, #[serde(flatten)] pub fields: Map<String, Value> }
    pub struct ScreenTimeDay { pub date: String, #[serde(deserialize_with = "each")] pub apps: Vec<ScreenTimeApp> }
    pub struct ScreenTimeApp { pub pkg: String, pub label: String, pub minutes: f64 }

    pub struct ChatSummary { pub id: String, pub title: String, pub updated: Millis }
    #[derive(Hash)]
    pub struct ChatAttachment {
        pub id: String, pub kind: AttachmentKind, pub name: String, pub mime: String, pub size: u64, pub w: Option<u32>, pub h: Option<u32>,
    }
    #[derive(Hash)]
    pub struct ChatStep { pub kind: StepKind, pub label: String, pub detail: Option<String>, pub state: StepState }
    pub struct AssistantAnswer {
        pub text: Option<String>, pub chat_id: Option<String>, pub failed: Option<bool>, #[serde(default, deserialize_with = "each_if_any")] pub choices: Option<Vec<Choice>>, pub sources: Option<Vec<String>>,
    }
    pub struct Choice { pub id: String, pub label: String, pub detail: Option<String> }
    pub struct Appearance { pub theme: Theme, pub ink: String, pub font: String }

    pub struct ScreenStarted {
        pub stream: u32, pub width: u32, pub height: u32, pub codec: String, pub control: Option<bool>, pub key_frames: Option<bool>,
        pub touch: Option<bool>, pub low_latency: Option<bool>, pub frame_rate60: Option<bool>, pub thread_boost: Option<bool>,
        pub thermal: Option<bool>,
        #[serde(default, deserialize_with = "protection")] pub protection: Option<Protection>,
    }
    pub struct TouchDown { pub pts_us: Option<i64> }
    pub struct ScreenAudio {
        pub on: bool, pub reason: Option<String>, pub stream: Option<u32>, pub codec: Option<String>, pub rate: Option<u32>, pub channels: Option<u32>,
    }
    /// What the phone's own status bar shows. Every field may be missing.
    pub struct ScreenStatusBar {
        pub h24: Option<bool>, pub zone: Option<String>, pub offset: Option<i32>, pub battery: Option<i32>, pub charging: Option<bool>,
        pub ringer: Option<Ringer>, pub dnd: Option<bool>, pub wifi: Option<bool>, pub wifi_level: Option<i32>, pub cell: Option<i32>,
        pub cell_type: Option<String>, pub data: Option<bool>, pub no_sim: Option<bool>, pub airplane: Option<bool>, pub bluetooth: Option<bool>,
        pub bt_connected: Option<bool>, pub vpn: Option<bool>, pub alarm: Option<bool>, pub apps: Option<Vec<String>>, pub icons: Option<BTreeMap<String, String>>,
    }
    pub struct ScreenStats {
        pub bitrate: Option<f64>, pub frames: Option<f64>, pub dropped: Option<f64>, pub ms: Option<f64>, pub unacked: Option<f64>,
        pub nudge: Option<bool>, pub wifi_lock: Option<Vec<String>>, pub in_front: Option<bool>,
        pub net: Option<String>, pub rssi: Option<f64>, pub idle_ms: Option<f64>, pub held: Option<bool>, pub nudges_seen: Option<f64>,
    }
    pub struct CameraState { pub rotation: u16, pub facing: Facing, pub torch: bool, pub has_torch: bool, pub can_switch: bool }
    pub struct CameraStarted {
        #[serde(flatten)] pub state: CameraState,
        pub stream: u32, pub width: u32, pub height: u32, pub codec: String, pub key_frames: Option<bool>,
    }
    pub struct CameraShot { pub stream: u32, pub name: String, pub size: u64, pub mime: String, pub mode: ShotMode, pub pages: Option<u32> }
}

/// clock.set: an alarm at a time or in some minutes, or a timer.
#[serde_with::skip_serializing_none]
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "camelCase", rename_all_fields = "camelCase")]
pub enum ClockSet {
    Alarm { hour: Option<u32>, minute: Option<u32>, in_minutes: Option<u32>, label: Option<String> },
    Timer { seconds: u32, label: Option<String> },
}

/// One row of a chat as the phone shows it; each persona bubble is its own assistant row.
#[serde_with::skip_serializing_none]
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(tag = "role", rename_all = "camelCase")]
pub enum ChatMessage {
    User {
        text: String,
        time: Millis,
        #[serde(default, deserialize_with = "each_if_any")]
        attachments: Option<Vec<ChatAttachment>>,
    },
    Assistant {
        text: String,
        time: Millis,
        sources: Option<Vec<String>>,
    },
    Step {
        time: Millis,
        #[serde(flatten)]
        step: ChatStep,
    },
}

/// One part of a `control.input`, in the order typed.
#[serde_with::skip_serializing_none]
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(untagged)]
pub enum InputOp {
    /// Committed at the cursor after taking back `replace` UTF-16 units before it.
    Text {
        text: String,
        replace: Option<u32>,
    },
    Key {
        key: InputKey,
        shift: Option<bool>,
        by: Option<InputBy>,
        count: Option<u32>,
    },
}

fn readable<T: DeserializeOwned>(items: Vec<Value>) -> Vec<T> {
    items.into_iter().filter_map(|item| serde_json::from_value(item).ok()).collect()
}

/// A list where one item this version cannot read is left out, so it does not cost the rest.
pub(crate) fn each<'de, D: Deserializer<'de>, T: DeserializeOwned>(from: D) -> Result<Vec<T>, D::Error> {
    Vec::deserialize(from).map(readable)
}

/// [`each`] for a list that may be missing.
pub(crate) fn each_if_any<'de, D: Deserializer<'de>, T: DeserializeOwned>(from: D) -> Result<Option<Vec<T>>, D::Error> {
    Ok(match Value::deserialize(from)? {
        Value::Array(items) => Some(readable(items)),
        _ => None,
    })
}

fn each_or_none<'de, D: Deserializer<'de>, T: DeserializeOwned>(from: D) -> Result<Vec<T>, D::Error> {
    each_if_any(from).map(Option::unwrap_or_default)
}

/// A value this version cannot read counts as missing.
fn or_default<'de, D: Deserializer<'de>, T: DeserializeOwned + Default>(from: D) -> Result<T, D::Error> {
    Ok(serde_json::from_value(Value::deserialize(from)?).unwrap_or_default())
}

/// Phones send ids as text or as a number.
fn id_text<'de, D: Deserializer<'de>>(from: D) -> Result<String, D::Error> {
    match Value::deserialize(from)? {
        Value::String(id) => Ok(id),
        Value::Number(id) => Ok(id.to_string()),
        _ => Err(serde::de::Error::custom("an id is text or a number")),
    }
}

/// Phones send a count of unread texts, or yes and no.
fn any_unread<'de, D: Deserializer<'de>>(from: D) -> Result<bool, D::Error> {
    Ok(match Value::deserialize(from)? {
        Value::Bool(unread) => unread,
        Value::Number(count) => count.as_f64().is_some_and(|count| count > 0.0),
        _ => false,
    })
}

/// A newer phone's word for it must not cost the whole answer.
fn protection<'de, D: Deserializer<'de>>(from: D) -> Result<Option<Protection>, D::Error> {
    let word = Option::<Value>::deserialize(from)?;
    Ok(word.map(|word| word.as_str().and_then(Protection::parse).unwrap_or(Protection::Unknown)))
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;
    use crate::requests::Calls;

    #[test]
    fn reads_what_phones_really_send() {
        let thread = |id: &str, unread: &str| {
            let text = format!(r#"{{"threadId":{id},"address":"1","snippet":"","time":1,"unread":{unread}}}"#);
            serde_json::from_str::<SmsThread>(&text).unwrap()
        };
        assert_eq!((thread("7", "2").thread_id.as_str(), thread("7", "2").unread), ("7", true));
        assert_eq!((thread(r#""7""#, "0").thread_id.as_str(), thread("7", "false").unread), ("7", false));
        let started = |word: &str| {
            let text = format!(r#"{{"stream":1,"width":2,"height":3,"codec":"h264"{word}}}"#);
            serde_json::from_str::<ScreenStarted>(&text).unwrap().protection
        };
        assert_eq!(started(""), None);
        assert_eq!(started(r#","protection":"later""#), Some(Protection::Unknown));
        assert_eq!(started(r#","protection":"on""#), Some(Protection::On));
    }

    #[test]
    fn what_cannot_be_read_costs_only_itself() {
        let notif = serde_json::from_value::<Notif>(json!({
            "key": "k", "pkg": "p", "title": 5, "text": "Hi", "time": "now", "color": 7, "lines": "one", "progress": { "value": 1 },
            "actions": [{ "id": "a", "title": "Later", "semantic": "snooze" }, { "title": "No id" }, { "id": "b", "title": "Reply", "semantic": "reply" }],
            "messages": [{ "sender": null, "text": "Hi", "time": 3 }, 4],
        }))
        .unwrap();
        assert_eq!((notif.title.as_str(), notif.text.as_str(), notif.time, notif.color, notif.lines), ("", "Hi", 0, None, None));
        assert_eq!(
            notif.actions.iter().map(|action| (&*action.id, action.semantic)).collect::<Vec<_>>(),
            [("a", None), ("b", Some(Semantic::Reply))]
        );
        assert_eq!(notif.messages.unwrap().iter().map(|message| &*message.text).collect::<Vec<_>>(), ["Hi"]);
        assert!(serde_json::from_value::<Notif>(json!({ "key": 7, "pkg": "p" })).is_err());

        let call = |id: &str, kind: &str| json!({ "callId": id, "number": "1", "type": kind, "time": 1, "duration": 0 });
        let calls =
            serde_json::from_value::<Calls>(json!({ "calls": [call("1", "in"), call("2", "forwarded"), call("3", "out")] })).unwrap();
        assert_eq!(calls.calls.iter().map(|call| &*call.call_id).collect::<Vec<_>>(), ["1", "3"]);
        assert!(serde_json::from_value::<Calls>(json!({})).is_err());
    }
}
