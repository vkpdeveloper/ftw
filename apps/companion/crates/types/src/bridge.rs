//! What the windows see of the host (`src/shared/bridge.ts` and the types it pulls in).

use std::collections::BTreeMap;
use std::sync::Arc;

use serde::{Deserialize, Serialize};

use crate::Millis;
use crate::action::Secret;
use crate::bar::BarData;
use crate::protocol::*;

names! {
    pub enum PathKind { Lan = "lan", Tailscale = "tailscale", Usb = "usb", Relay = "relay" }
    pub enum OsName { Darwin = "darwin", Linux = "linux", Win32 = "win32" }
    /// Paper is the flat black or white look; Liquid glass is macOS only.
    pub enum Look { Paper = "paper", Liquid = "liquid" }
    pub enum View {
        Home = "home", Notifications = "notifications", Messages = "messages", Calls = "calls", Photos = "photos", Files = "files",
        Apps = "apps", Lists = "lists", Chats = "chats", Time = "time", Settings = "settings",
    }
    pub enum WindowKind { Main = "main", Bar = "bar", Call = "call", Mirror = "mirror", Banner = "banner", Camera = "camera" }
    pub enum NearbyRange { Close = "close", Room = "room", Any = "any" }
    pub enum NearbyKind { Unsupported = "unsupported", PhoneOff = "phone_off", Blocked = "blocked", Listening = "listening" }
    pub enum BannerCorner { Top = "top", Bottom = "bottom" }
    pub enum BannerDisplay { Pointer = "pointer", Main = "main" }
    pub enum Unshared { Texts = "texts", Calllog = "calllog", Phonefiles = "phonefiles" }
    pub enum AgentAppId {
        Claude = "claude", Codex = "codex", Opencode = "opencode", Antigravity = "antigravity", Cursor = "cursor", Copilot = "copilot",
        Windsurf = "windsurf", Zed = "zed", Cline = "cline", Goose = "goose", Amp = "amp", Kiro = "kiro", Droid = "droid", Pi = "pi",
        Crush = "crush", Other = "other",
    }
    pub enum InstallVia { Cli = "cli", File = "file" }
    pub enum ShortcutId {
        Ask = "ask", ShowScreen = "showScreen", FindPhone = "findPhone", SendClipboard = "sendClipboard", Dnd = "dnd", CopyCode = "copyCode",
        Open = "open", Photo = "photo", Pause = "pause", Deep = "deep", Reply = "reply", Record = "record",
    }
    pub enum TransferState { Running = "running", Done = "done", Failed = "failed" }
    pub enum Direction { In = "in", Out = "out" }
    pub enum WorkKind { Copy = "copy", Open = "open", Drag = "drag", Save = "save", Download = "download", Upload = "upload", Send = "send" }
    pub enum WorkState { Running = "running", Done = "done", Failed = "failed", Stopped = "stopped" }
    pub enum TailnetVia { Lan = "lan", Private = "private", Internet = "internet", Relay = "relay", Unknown = "unknown" }
    pub enum PhoneWifi { Here = "here", Elsewhere = "elsewhere", None = "none" }
    pub enum DragOutEnd { Dropped = "dropped", Nowhere = "nowhere", Inside = "inside" }
    pub enum OpenWhere { Phone = "phone", App = "app", Link = "link" }
    pub enum MirrorSize { Small = "small", Medium = "medium", Large = "large", Custom = "custom" }
    pub enum RecordingExt { Mp4 = "mp4", Webm = "webm" }
    pub enum DropAppState { Installed = "installed", Person = "person", Failed = "failed", Stopped = "stopped" }
    /// What Home's phone card does to the phone screen window.
    pub enum MirrorHomeDo { Front = "front", Stop = "stop", Sound = "sound", Record = "record", Control = "control" }
    pub enum UsageFeature {
        Home = "home", Notifications = "notifications", Messages = "messages", Calls = "calls", Photos = "photos", Files = "files", Apps = "apps",
        Lists = "lists", Chats = "chats", Time = "time", Settings = "settings",
        AskBar = "ask_bar", AssistantAsk = "assistant_ask", ChatSend = "chat_send", ScreenMirror = "screen_mirror", CameraPhoto = "camera_photo",
        CameraScan = "camera_scan", CameraLive = "camera_live", BannerOpen = "banner_open", BannerReply = "banner_reply", BannerAction = "banner_action",
        NotifReply = "notif_reply", NotifAction = "notif_action", NotifOpenPhone = "notif_open_phone", NotifOpenHere = "notif_open_here",
        SmsSend = "sms_send", CallDial = "call_dial", CallAnswer = "call_answer", CallDecline = "call_decline", PhotoGet = "photo_get",
        FileGet = "file_get", FilePut = "file_put", AppOpen = "app_open", FindPhone = "find_phone", ClipboardSync = "clipboard_sync",
        ReceiveFile = "receive_file", ReceiveLink = "receive_link", SendFiles = "send_files", SendText = "send_text", OtpCopy = "otp_copy",
        CacheClear = "cache_clear", ShortcutChanged = "shortcut_changed", DeepStart = "deep_start", BannersPause = "banners_pause", TextBack = "text_back",
    }
}

model! {
    pub struct Settings {
        pub clipboard_sync: bool, pub start_at_login: bool, pub notif_pictures: bool,
        /// Ask's global shortcut; "" when off.
        pub shortcut: String,
        /// The other global shortcuts: "" when off, missing for the default.
        pub shortcuts: BTreeMap<ShortcutId, String>,
        pub blocked_apps: Vec<String>, pub blocked_sites: Vec<String>, pub extension_token: String,
        pub phone_remote: bool, pub nearby_lock: bool, pub nearby_grace_s: u32, pub nearby_range: NearbyRange,
        pub hide_dock_in_background: bool, pub share_usage: bool, pub look: Look, pub send_to_menus: bool,
        pub notif_history: bool, pub notif_history_days: u32, pub phone_choice: Option<String>,
        /// Seconds a banner stays: 4, 6 or 10, or 0 until dismissed.
        pub banner_show: bool, pub banner_keep_s: u32, pub banner_corner: BannerCorner, pub banner_display: BannerDisplay,
        /// Package to app name.
        pub banner_muted: BTreeMap<String, String>,
        pub bar_contacts: bool, pub battery_low_banner: bool, pub battery_full_banner: bool,
        /// "" for Downloads/CalmOS.
        pub save_folder: String,
        pub agents_on: bool, pub agents: Vec<AgentToken>,
        pub unlock_with_phone: bool, pub unlock_ask_first: bool, pub sudo_with_phone: bool, pub admin_prompts_with_phone: bool, pub headset_auto: bool,
    }
    /// One agent's access. Only the token's SHA-256 is kept.
    pub struct AgentToken {
        pub id: String, pub name: String, pub hash: String, pub created_at: Millis, pub last_used: Option<Millis>, pub app: Option<AgentAppId>, pub installed: Option<bool>,
    }
    pub struct AgentAppState { pub id: AgentAppId, pub found: bool, pub connected: bool, pub via: Option<InstallVia> }
    /// What an install, removal or setup did, in words for Settings.
    pub struct Outcome { pub ok: bool, pub message: String }
    pub struct NewAgent { pub id: String, pub name: String, pub token: Secret }
    pub struct AgentServerStatus { pub on: bool, pub error: Option<String>, pub url: String }
    pub struct SaveTo { pub label: String, pub path: String, pub chosen: bool, pub missing: bool }
    pub struct UnlockStatus {
        pub unlock_supported: bool, pub sudo_supported: bool, pub unlock_on: bool, pub sudo_on: bool, pub auth_supported: bool, pub auth_on: bool,
        pub auth_stale: bool, pub auth_problem: Option<String>, pub auth_fix: Option<bool>, pub auth_last: Option<String>, pub phone_name: Option<String>,
        pub phone_offers_unlock: bool, pub phone_offers_sudo: bool, pub note: Option<String>,
    }
    pub struct NearbyStatus { pub state: NearbyKind, pub reason: Option<String>, pub near: bool, pub phone_name: Option<String> }
    pub struct PhoneSummary {
        pub id: String, pub name: String, pub path: Option<PathKind>, pub last_seen: Option<Millis>, pub connected: bool, pub next_try: Option<Millis>,
        pub unshared: Option<Vec<Unshared>>,
    }
    pub struct Candidate {
        pub key: String, pub name: String, pub host: String, pub port: u16, pub path: PathKind, pub routes: Option<Vec<PathKind>>,
        pub fingerprint: Option<String>, pub tailscale_name: Option<String>, pub tailscale_host: Option<String>, pub usb_host: Option<String>,
        pub relay_key: Option<String>, pub paired: bool,
    }
    /// `asked`: the phone asked to pair, over the relay, so the computer asks wherever the person is.
    pub struct Pairing { pub asked: Option<bool>, #[serde(flatten)] pub stage: PairStage }
    pub struct Transfer {
        pub id: String, pub name: String, pub size: u64, pub done: u64, pub direction: Direction, pub state: TransferState, pub path: Option<String>, pub reason: Option<String>,
    }
    pub struct DeepDone { pub minutes: u32, pub at: Millis }
    pub struct SyncedList { pub items: Vec<SyncItem>, pub at: Millis, /** What the phone last had of each note, to merge edits against. */ pub known: Option<BTreeMap<String, String>> }
    pub struct RecentCall { pub number: String, pub name: Option<String>, pub time: Millis }
    pub struct LivePhone {
        pub id: String, pub name: String, pub connected: bool, pub path: Option<PathKind>, pub relayed: Option<bool>, pub tailnet_on_lan: Option<bool>,
        pub tailnet_via: Option<TailnetVia>, pub phone_wifi: Option<PhoneWifi>, pub lan_refused: Option<bool>, pub route_held: Option<bool>,
        pub back_from: Option<Millis>, pub deep_done: Option<DeepDone>, pub features: Vec<Feature>, pub appearance: Option<Appearance>,
        pub device: Option<DeviceStatus>, pub media: Option<MediaState>, pub live_updates: Vec<LiveUpdate>, pub deep: Option<DeepState>,
        pub profile: Option<ProfileState>, pub call: Option<CallState>, pub otp: Option<Otp>,
        pub notifications: Vec<Arc<Notif>>, pub sync: BTreeMap<SyncKind, Arc<SyncedList>>, pub recent_calls: Vec<RecentCall>,
    }
    pub struct FileWork {
        pub id: String, pub kind: WorkKind, pub name: String, pub count: usize, pub progress: f64, pub state: WorkState, pub failed: Option<usize>,
        pub reason: Option<String>, pub note: Option<String>, pub path: Option<String>, pub to: Option<String>,
    }
    pub struct DropProgress {
        pub name: String, pub index: usize, pub count: usize, pub done: u64, pub size: u64, pub install: Option<bool>, pub installing: Option<bool>,
    }
    pub struct DropApp { pub name: String, pub state: DropAppState, pub label: Option<String>, pub version: Option<String>, pub why: Option<String> }
    pub struct DropResult {
        pub sent: usize, pub failed: usize, pub skipped: usize, pub reason: Option<String>, pub cancelled: Option<bool>, pub lost: Option<bool>,
        pub apps: Option<Vec<DropApp>>, pub hint: Option<String>,
    }
    /// `on`: registered with the system now. `note`: why it is set but not working.
    pub struct KeyState { pub accelerator: String, pub on: bool, pub note: Option<String> }
    pub struct ShortcutState { #[serde(flatten)] pub key: KeyState, pub default: String, pub at_default: bool }
    pub struct BarShortcutState { pub id: String, pub title: String, pub state: KeyState }
    pub struct MirrorSummary {
        pub open: bool, pub phone_id: Option<String>, pub live: bool, pub control: bool, pub sound: bool, pub sound_choice: bool,
        pub recording_since: Option<Millis>, pub delay_ms: Option<f64>,
    }
    pub struct RouteStatus { pub path: PathKind, pub result: String }
    pub struct RelayStatus { pub email: Option<String>, pub signing_in: bool, pub error: Option<String>, pub other_account: Option<bool> }
    pub struct Held { #[serde(flatten)] pub send: HeldSend, pub id: String, pub phone_id: String, pub at: Millis }
    pub struct Named { pub name: String, pub dir: bool, pub size: u64, pub modified: Millis }
    pub struct NamedAt { #[serde(flatten)] pub named: Named, pub path: String }

    pub struct Snapshot {
        pub os: OsName, pub desktop_name: String, pub keys_available: bool, pub phones: Vec<PhoneSummary>, pub candidates: Vec<Candidate>,
        pub pairing: Option<Pairing>, pub phone: Option<LivePhone>, pub settings: Settings, pub nearby: NearbyStatus, pub unlock: UnlockStatus,
        pub transfers: Vec<Transfer>, pub work: Vec<FileWork>, pub drop: Option<DropProgress>, pub shortcuts: BTreeMap<ShortcutId, ShortcutState>,
        pub bar_shortcuts: Vec<BarShortcutState>, pub notes: Notes, pub version: String, pub fingerprint: String, pub extension_connected: bool,
        pub usage_phone_off: bool, pub mirror: MirrorSummary, pub routes: Vec<RouteStatus>, pub route_hint: Option<String>, pub held: Vec<Held>,
        pub update: UpdateStatus, pub save_to: SaveTo, pub agent_server: AgentServerStatus, pub plain_glass: bool, pub relay: RelayStatus,
    }
    pub struct Notes { pub tray: Option<String>, pub shortcut: Option<String>, pub activity: Option<String>, pub keys: Option<String>, pub usb: Option<String> }

    pub struct DesktopDay { pub date: String, pub apps: Vec<DesktopAppTime> }
    pub struct DesktopAppTime { pub name: String, pub minutes: f64 }
    pub struct Check { pub label: String, pub ok: bool, pub detail: Option<String> }
    pub struct CallAudioStatus { pub supported: bool, pub reason: Option<String>, pub checks: Vec<Check>, pub configured: bool }
    pub struct PhoneMicStatus {
        pub supported: bool, pub ready: bool, pub installed: bool, pub can_install: bool, pub reason: Option<String>, pub device: String,
        pub active: bool, pub phone: Option<String>, pub hold: bool, pub checks: Vec<Check>,
    }
    pub struct PhoneHeadsetStatus {
        pub supported: bool, pub ready: bool, pub installed: bool, pub can_install: bool, pub reason: Option<String>, pub device: String,
        pub active: bool, pub phone: Option<String>, pub calling: bool, pub auto: bool, pub checks: Vec<Check>,
    }
    pub struct VirtualCameraStatus {
        pub supported: bool, pub ready: bool, pub reason: Option<String>, pub device: Option<String>, pub setup: Option<String>, pub checks: Vec<Check>,
    }
    /// `pending`: the phone still has to say yes.
    pub struct Toggled { pub on: bool, pub pending: Option<bool>, pub error: Option<String> }
    pub struct ShotSaved { pub name: String, pub path: String, /** "image", "file", or not copied. */ pub copied: Option<String> }
    pub struct OpenWithApp { pub id: String, pub name: String, pub is_default: bool, pub icon: Option<String> }
    pub struct ItemText { pub text: String, pub cut: bool }

    pub struct MirrorPrefs {
        pub on_top: bool, pub all_desktops: bool, pub size: MirrorSize, pub share: f64, pub framed: bool, pub awake: bool, pub sound: bool,
        pub sound_level: f64, pub mute_phone: bool, pub delay: bool, pub low_latency: bool, pub frame_rate60: bool, pub thread_boost: bool,
        pub thermal: bool, pub protection_hint: bool,
    }
    pub struct LauncherDnd { pub on: bool, pub allowed: bool }
    pub struct LauncherProfile { pub id: String, pub name: String, pub active: bool }
    pub struct LauncherMenuState { pub screens: Vec<LauncherScreen>, pub dnd: Option<LauncherDnd>, pub profiles: Option<Vec<LauncherProfile>> }
    pub struct MirrorMenuState {
        pub live: bool, pub control: bool, pub turned: bool, pub sound: Option<bool>, pub mute: Option<bool>, pub mute_unsupported: Option<bool>,
        pub recording: Option<bool>, pub tests: Option<bool>, pub take_control: Option<bool>, pub advanced: Option<bool>, pub phone: Option<LauncherMenuState>,
    }

    pub struct RichBanner { pub phone_id: String, pub notif: Notif, pub counterpart: Option<String>, pub link: Option<String>, pub pictures: bool }
    pub struct BannerPhone { pub name: String, pub app_name: String, pub can_reply: bool, pub actions: Vec<NotifAction> }
    /// A banner in the corner. `icon` is the app icon's PNG bytes, base64. `life` is in ms; `None` stays.
    pub struct Banner {
        pub id: String, pub title: String, pub body: String, pub time: Millis, pub icon: Option<String>, pub phone: Option<BannerPhone>,
        pub rich: Option<RichBanner>, pub life: Option<f64>, pub notice: Option<bool>, pub open_label: Option<String>, pub bottom: bool,
    }

    /// Marks are `[start, end)` in characters of the field they mark.
    pub struct HistoryMarks {
        pub title: Option<Vec<(usize, usize)>>, pub sender: Option<Vec<(usize, usize)>>, pub text: Option<Vec<(usize, usize)>>,
        pub app_name: Option<Vec<(usize, usize)>>, pub sub_text: Option<Vec<(usize, usize)>>,
    }
    pub struct HistoryItem {
        pub id: String, pub phone_id: String, pub phone_name: String, pub pkg: String, pub app_name: String, pub title: String, pub sender: Option<String>,
        pub text: String, pub time: Millis, pub first_seen: Millis, pub code_hidden: Option<bool>, /** "deleted" or "removed". */ pub gone: Option<String>,
        pub sub_text: Option<String>, pub cut: Option<bool>, pub close: Option<bool>, pub marks: Option<HistoryMarks>,
    }
    pub struct HistoryQuery { pub text: String, pub pkg: Option<String>, pub phone_id: Option<String>, pub offset: Option<usize>, pub limit: Option<usize> }
    pub struct HistoryPage { pub items: Vec<HistoryItem>, pub total: usize, pub ms: f64 }
    pub struct HistoryApp { pub pkg: String, pub app_name: String, pub count: usize }
    pub struct HistoryPhone { pub id: String, pub name: String }
    pub struct HistoryStats { pub count: usize, pub bytes: u64, pub apps: Vec<HistoryApp>, pub phones: Vec<HistoryPhone>, pub loading: bool }

    /// Why the phone, or the way to it, refused a request.
    pub struct Refused { pub code: String, pub msg: String }
}

#[serde_with::skip_serializing_none]
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(tag = "stage", rename_all = "camelCase")]
pub enum PairStage {
    Connecting {
        name: String,
    },
    Code {
        name: String,
        code: String,
        until: Millis,
    },
    /// The person clicks Pair here.
    Confirm {
        name: String,
        code: String,
        until: Millis,
    },
    Done {
        name: String,
    },
    /// `retry` is what Try again dials. `waiting`: CalmOS tries again by itself until the phone's page opens.
    Failed {
        name: String,
        message: String,
        retry: Option<String>,
        waiting: Option<bool>,
    },
}

#[serde_with::skip_serializing_none]
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "camelCase")]
pub enum UpdateStatus {
    Off {
        reason: String,
    },
    /// `checked`: how the last check went, `None` before the first.
    Idle {
        checked: Option<bool>,
    },
    Checking,
    Downloading {
        version: String,
    },
    Ready {
        version: String,
    },
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(tag = "t", content = "params")]
pub enum HeldSend {
    #[serde(rename = "notif.reply")]
    NotifReply { key: String, text: String },
    #[serde(rename = "sms.send")]
    SmsSend { address: String, body: String },
}

/// Something on the phone the viewer can show, save, copy, drag or open.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "camelCase")]
pub enum PhoneItem {
    Photo { id: String, name: String },
    Video { id: String, name: String },
    File(PhoneEntry),
}

/// Small phone images the host keeps on disk (`src/shared/items.ts` calmimg://).
#[derive(Clone, Debug, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub enum ImageId {
    PhotoThumb(String),
    ChatThumb(String),
    /// Keyed by path, size and modified time, so a changed file is asked for again.
    FileThumb {
        path: String,
        size: u64,
        modified: Millis,
    },
    AppIcon(String),
    SmsThumb(String),
    /// A notification's picture or sender photo.
    Notif {
        key: String,
        image: String,
    },
    /// Album art, by the address in [`MediaState::art`].
    Art(String),
}

#[derive(Clone, Debug, PartialEq)]
pub enum BannerDo {
    Open,
    Close,
    Action(String),
    Reply(String),
}

/// Menu picks the phone screen page carries out. `Leave`: the window is about to close, so it fades out.
#[derive(Clone, Debug, PartialEq)]
pub enum MirrorDo {
    Rotate,
    Unrotate,
    Save,
    Copy,
    Record,
    Stats,
    Stop,
    Take,
    Keys,
    Menu,
    Leave,
    Dnd,
    Open(LauncherScreen),
    Profile(String),
}

/// Sent by the host to one window.
#[derive(Clone, Debug)]
pub enum PushEvent {
    Delta { tag: String, text: String, bubble: bool },
    Step { tag: String, step_id: String, step: ChatStep },
    Navigate(View),
    NotifFocus { key: String, reply: bool },
    Compose { address: String, name: Option<String>, thread_id: Option<String> },
    VideoStop,
    MirrorReconnecting,
    MirrorResumed(ScreenStarted),
    ControlState(bool),
    ScreenState { shown: bool, reason: Option<String>, paused: bool },
    StatusBar(ScreenStatusBar),
    ScreenStats(ScreenStats),
    AudioState { on: bool, reason: Option<String>, rate: Option<u32>, channels: Option<u32> },
    AudioMute(PhoneMuteState),
    MirrorPrefs(MirrorPrefs),
    MirrorShown(bool),
    MirrorDo(MirrorDo),
    CameraState(CameraState),
    VirtualCamera { on: bool, error: Option<String> },
    PhoneMic,
    PhoneHeadset,
    Otp { code: String, app_name: String },
    Sms { phone_id: Option<String>, message: Option<SmsMessage> },
    SmsRead { phone_id: String, thread_ids: Vec<String> },
    Calllog,
    Banner(Box<Banner>),
    BannerGone(String),
    BannerReply(String),
    History,
    BarData(Arc<BarData>),
    BarShown(Millis),
    BarFill(String),
    HistoryShow(String),
    ListShow(SyncKind),
    ChatOpen(Option<String>),
    HeldSent { held: Held, phone_name: String },
}
