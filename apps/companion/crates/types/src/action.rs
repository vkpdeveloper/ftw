//! What a window asks of the host. The host runs off the UI thread: an [`Action`] goes over with a
//! [`Reply`], and the reply runs back on the UI thread. Nothing here blocks a frame.

use std::collections::BTreeMap;
use std::path::PathBuf;
use std::sync::Arc;

use serde_json::Value;
use serde_json::value::RawValue;

use crate::Millis;
use crate::bar::{BarAction, BarData, BarOutcome, BarTime, MemoryChange};
use crate::bridge::*;
use crate::protocol::*;

/// The way back for one answer. Dropped without an answer, the asker is simply never told.
pub struct Reply<T>(Option<Box<dyn FnOnce(T) + Send>>);

impl<T> Reply<T> {
    pub fn new(done: impl FnOnce(T) + Send + 'static) -> Self {
        Self(Some(Box::new(done)))
    }
    /// For an action whose answer nobody needs.
    pub const fn none() -> Self {
        Self(None)
    }
    pub fn send(self, value: T) {
        if let Some(done) = self.0 {
            done(value);
        }
    }
}

impl<T> std::fmt::Debug for Reply<T> {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(if self.0.is_some() { "Reply" } else { "Reply(none)" })
    }
}

pub type Answer<T> = Result<T, Refused>;

/// A settings change: only the fields named, in the saved file's camelCase. The host checks it
/// (`src/main/settingspatch.ts`) before it is kept.
pub type SettingsPatch = BTreeMap<String, Value>;

/// A live stream's bytes, handed straight to the decoder without going through the UI state.
pub type ByteSink = Arc<dyn Fn(&[u8]) + Send + Sync>;

/// Encoded picture and sound for the window that asked, set with [`Action::MediaSinks`].
#[derive(Clone, Default)]
pub struct MediaSinks {
    pub video: Option<ByteSink>,
    pub audio: Option<ByteSink>,
}

impl std::fmt::Debug for MediaSinks {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "MediaSinks {{ video: {}, audio: {} }}", self.video.is_some(), self.audio.is_some())
    }
}

/// See `Actions` in `src/shared/bridge.ts` for what each one does; the names match.
#[derive(Debug)]
pub enum Action {
    /// Any phone request by name; use `Ui::request`, which types it.
    Request {
        t: &'static str,
        params: Value,
        tag: Option<String>,
        reply: Reply<Answer<Value>>,
    },
    Dial {
        number: String,
        name: Option<String>,
        reply: Reply<Answer<()>>,
    },
    NotifDismiss {
        key: String,
    },
    ClipSet {
        text: String,
    },
    LinkOpen {
        url: String,
    },

    // Pairing and routes
    Pair {
        candidate: String,
        reply: Reply<bool>,
    },
    PairCancel,
    QrStart {
        reply: Reply<Option<String>>,
    },
    QrStop,
    QrConfirm,
    Unpair {
        phone_id: String,
    },
    TryNow,
    RelaySignIn,
    RelayCancel,
    RelaySignOut,
    RefreshCandidates,

    // Settings and shortcuts
    SetSettings {
        patch: SettingsPatch,
    },
    SetShortcut {
        id: ShortcutId,
        accelerator: String,
        reply: Reply<Result<(), String>>,
    },
    ResetShortcut {
        id: ShortcutId,
        reply: Reply<Result<(), String>>,
    },
    ShortcutRecording {
        on: bool,
    },
    SetBarShortcut {
        id: String,
        accelerator: String,
        row: Option<BarKeyRow>,
        reply: Reply<Result<(), String>>,
    },
    ChooseSaveFolder {
        reply: Reply<bool>,
    },
    ResetSaveFolder,
    ShowSaveFolder,

    // Messages, chats and files
    ReplySend {
        send: HeldSend,
        reply: Reply<Answer<Sent>>,
    },
    HeldDrop {
        id: String,
        reply: Reply<bool>,
    },
    SendFiles {
        paths: Vec<PathBuf>,
    },
    SendText {
        text: String,
        reply: Reply<SentAs>,
    },
    OpenDownload {
        path: PathBuf,
    },
    RetryTransfer {
        id: String,
    },
    ChatSend {
        chat_id: Option<String>,
        text: String,
        paths: Vec<PathBuf>,
        tag: String,
        reply: Reply<Answer<crate::requests::ChatSent>>,
    },
    ChatOpenFile {
        attachment_id: String,
        name: String,
        reply: Reply<bool>,
    },
    MmsSend {
        addresses: Vec<String>,
        body: String,
        paths: Vec<PathBuf>,
        reply: Reply<Answer<()>>,
    },
    SmsOpenPart {
        part_id: String,
        name: String,
        reply: Reply<bool>,
    },
    /// Fetched before anyone asked for it: where it is, and its size.
    ItemPrefetch {
        item: PhoneItem,
        reply: Reply<Option<(PathBuf, u64)>>,
    },
    /// A drag takes prefetched items: they stay until the quit.
    ItemsKeep {
        items: Vec<PhoneItem>,
    },
    /// Prefetched files no drag will take any more. Those that were used all the same stay.
    ItemsForget {
        paths: Vec<PathBuf>,
    },
    /// Local copies of the items, for a drag out or a preview at full size.
    ItemsLocal {
        items: Vec<PhoneItem>,
        reply: Reply<Option<Vec<PathBuf>>>,
    },
    ItemSave {
        item: PhoneItem,
        replace: bool,
        reply: Reply<bool>,
    },
    ItemCopyImage {
        item: PhoneItem,
        reply: Reply<bool>,
    },
    ItemOpen {
        item: PhoneItem,
        reply: Reply<bool>,
    },
    ItemApps {
        item: PhoneItem,
        reply: Reply<Vec<OpenWithApp>>,
    },
    ItemOpenWith {
        item: PhoneItem,
        app_id: Option<String>,
        reply: Reply<bool>,
    },
    ItemCopyFiles {
        items: Vec<PhoneItem>,
        reply: Reply<bool>,
    },
    ItemsReady {
        items: Vec<PhoneItem>,
        reply: Reply<bool>,
    },
    ItemsAt {
        paths: Vec<PathBuf>,
        reply: Reply<Vec<Option<PhoneItem>>>,
    },
    /// A video's address on this computer, served in parts straight from the phone so it plays while it comes.
    ItemStream {
        item: PhoneItem,
        reply: Reply<Option<String>>,
    },
    ItemText {
        item: PhoneItem,
        reply: Reply<Option<ItemText>>,
    },
    StopWork {
        id: String,
    },
    ShowWork {
        id: String,
    },
    ClipboardFiles {
        reply: Reply<Vec<PathBuf>>,
    },
    SavedNames {
        names: Vec<String>,
        reply: Reply<Vec<Named>>,
    },
    LocalFiles {
        paths: Vec<PathBuf>,
        reply: Reply<Vec<NamedAt>>,
    },
    FilesDownload {
        entries: Vec<PhoneEntry>,
        replace: Vec<String>,
        reply: Reply<usize>,
    },
    FilesUpload {
        folder: String,
        paths: Vec<PathBuf>,
        label: String,
        replace: Vec<String>,
        reply: Reply<usize>,
    },
    /// PNG or JPEG bytes of a small phone image, from the disk cache or the phone.
    Image {
        phone_id: String,
        image: ImageId,
        reply: Reply<Option<Arc<[u8]>>>,
    },

    // Phone screen and camera
    MediaSinks(MediaSinks),
    OpenMirror,
    MirrorHome(MirrorHomeDo),
    MirrorDelay {
        ms: Option<f64>,
    },
    MirrorSendFiles {
        paths: Vec<PathBuf>,
        reply: Reply<DropResult>,
    },
    MirrorCancelDrop,
    MirrorSound {
        on: bool,
    },
    MirrorOnTop,
    MirrorHideProtectionHint,
    MirrorPrefs {
        reply: Reply<MirrorPrefs>,
    },
    MirrorSetPrefs {
        patch: SettingsPatch,
        reply: Reply<MirrorPrefs>,
    },
    MirrorLayout {
        frame: Option<(u32, u32)>,
        turn: u16,
    },
    MirrorMenu {
        state: MirrorMenuState,
        at: Option<(f32, f32)>,
    },
    /// A PNG of the phone screen: saved, or copied.
    MirrorShot {
        png: Vec<u8>,
        copy: bool,
        reply: Reply<bool>,
    },
    /// Starts dragging a PNG of the phone screen out. The answer says whether it began.
    MirrorDragShot {
        png: Vec<u8>,
        reply: Reply<bool>,
    },
    MirrorRecord {
        ext: RecordingExt,
        reply: Reply<bool>,
    },
    MirrorRecordChunk {
        bytes: Vec<u8>,
        reply: Reply<bool>,
    },
    MirrorRecordEnd {
        keep: bool,
        tell: bool,
        reply: Reply<Option<String>>,
    },
    MirrorRecordShow,
    /// A move or release of a touch or pinch, sent as is with no answer.
    ControlTouch {
        phase: TouchPhase,
        path: Vec<f64>,
    },
    ControlPinch {
        phase: TouchPhase,
        path: Vec<f64>,
    },
    OpenCamera,
    CameraShot {
        mode: ShotMode,
        reply: Reply<Answer<ShotSaved>>,
    },
    CameraLive {
        facing: Option<Facing>,
        max_size: Option<u32>,
        reply: Reply<Answer<CameraStarted>>,
    },
    VirtualCameraStatus {
        reply: Reply<VirtualCameraStatus>,
    },
    VirtualCamera {
        on: bool,
        reply: Reply<Toggled>,
    },

    // Search or ask
    OpenBar,
    HideBar,
    ResizeBar {
        height: f32,
    },
    BarData {
        reply: Reply<Arc<BarData>>,
    },
    BarRun {
        action: BarAction,
        reply: Reply<BarOutcome>,
    },
    BarRemember(MemoryChange),
    BarTimes(Vec<BarTime>),
    /// The Search, Phone agents and Link blocks for Copy stats, each "" when unused this run.
    Stats {
        reply: Reply<[String; 3]>,
    },

    // Windows and notices
    OpenMain {
        view: Option<View>,
    },
    CloseWindow,
    TestNotice,
    NotifOpen {
        phone_id: String,
        key: String,
        target: OpenWhere,
        reply: Reply<bool>,
    },
    TextBack {
        address: String,
        name: Option<String>,
    },
    OpenExternal {
        url: String,
    },
    OpenExtensionFolder,
    OpenLocalNetworkSettings,
    MuteBanners {
        pkg: String,
        app_name: String,
        on: bool,
    },
    BannerMenu {
        id: String,
    },
    Banner {
        id: String,
        what: BannerDo,
        reply: Reply<bool>,
    },
    BannerHeight {
        height: f32,
    },
    BannerFocus {
        on: bool,
    },
    BannerMouse {
        on: bool,
    },

    // This computer
    DesktopTime {
        days: u32,
        reply: Reply<Vec<DesktopDay>>,
    },
    DesktopApps {
        reply: Reply<Vec<String>>,
    },
    CallAudioStatus {
        reply: Reply<CallAudioStatus>,
    },
    CallAudioSetup {
        reply: Reply<CallAudioStatus>,
    },
    PhoneMicStatus {
        reply: Reply<PhoneMicStatus>,
    },
    PhoneMicInstall {
        install: bool,
        reply: Reply<Outcome>,
    },
    PhoneMicToggle {
        on: bool,
        reply: Reply<Toggled>,
    },
    PhoneHeadsetStatus {
        reply: Reply<PhoneHeadsetStatus>,
    },
    PhoneHeadsetInstall {
        install: bool,
        reply: Reply<Outcome>,
    },
    PhoneHeadsetToggle {
        on: bool,
        reply: Reply<Toggled>,
    },
    CacheSize {
        reply: Reply<u64>,
    },
    CacheClear {
        reply: Reply<()>,
    },
    CachedAnswers {
        reply: Reply<Vec<Arc<CachedAnswer>>>,
    },
    /// What the Electron app kept in local storage: last page, seen notifications, page preferences. `None` drops it.
    KeepPref {
        key: String,
        value: Option<String>,
    },
    UpdateCheck,
    WhatsNew,
    CopyDiagnostics,
    Track(UsageFeature),

    // Notification history
    HistorySearch {
        query: HistoryQuery,
        reply: Reply<HistoryPage>,
    },
    HistoryEntry {
        id: String,
        text: Option<String>,
        reply: Reply<Option<HistoryItem>>,
    },
    HistoryStats {
        reply: Reply<HistoryStats>,
    },
    HistoryClear {
        reply: Reply<()>,
    },
    HistoryForget {
        pkg: String,
        reply: Reply<()>,
    },

    // AI agents, Unlock with phone, sudo with phone
    AgentAdd {
        name: String,
        app: Option<AgentAppId>,
        reply: Reply<Option<NewAgent>>,
    },
    AgentRemove {
        id: String,
        from_app: bool,
        reply: Reply<()>,
    },
    AgentApps {
        reply: Reply<Vec<AgentAppState>>,
    },
    AgentInstall {
        app: AgentAppId,
        token: Secret,
        reply: Reply<Outcome>,
    },
    AgentUninstall {
        app: AgentAppId,
        reply: Reply<Outcome>,
    },
    UnlockSetup {
        password: Secret,
        reply: Reply<Outcome>,
    },
    UnlockForget {
        reply: Reply<()>,
    },
    SudoInstall {
        reply: Reply<Outcome>,
    },
    SudoUninstall {
        reply: Reply<Outcome>,
    },
    AuthInstall {
        reply: Reply<Outcome>,
    },
    AuthUninstall {
        reply: Reply<Outcome>,
    },
}

/// A password or an agent's key. Never printed.
#[derive(Clone, PartialEq, serde::Serialize, serde::Deserialize)]
pub struct Secret(pub String);

impl std::fmt::Debug for Secret {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str("Secret")
    }
}

/// What a bar row is and runs, sent when a key is first given to it.
#[derive(Clone, Debug, PartialEq)]
pub struct BarKeyRow {
    pub title: String,
    pub action: Option<BarAction>,
    pub fill: Option<String>,
}

/// `Held`: it waits for the phone to come back.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Sent {
    Now,
    Held,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SentAs {
    Link,
    Clip,
}

/// A phone answer kept on disk from an earlier run, for the window to open with.
#[derive(Clone, Debug, serde::Serialize, serde::Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CachedAnswer {
    pub phone_id: String,
    pub t: String,
    pub params: Value,
    pub at: Millis,
    /// Left as text: smaller than its tree, and most are never looked at.
    pub data: Box<RawValue>,
}

/// What the host tells the windows. [`HostEvent::State`] is the whole picture each time.
#[derive(Clone, Debug)]
pub enum HostEvent {
    State(Arc<Snapshot>),
    Push(WindowKind, PushEvent),
    Window(WindowKind, WindowDo),
    Quit,
}

/// What the host asks of a window; the app shell carries it out on the UI thread.
#[derive(Clone, Debug, PartialEq)]
pub enum WindowDo {
    Show,
    /// Shown without taking the keyboard.
    ShowInactive,
    Hide,
    Close,
    Size {
        width: f32,
        height: f32,
    },
}

pub type Sink = Arc<dyn Fn(HostEvent) + Send + Sync>;

/// The host as the windows hold it. `from` is the window that asked, which some actions depend on.
pub trait Host: Send + Sync {
    fn act(&self, from: WindowKind, action: Action);
}
