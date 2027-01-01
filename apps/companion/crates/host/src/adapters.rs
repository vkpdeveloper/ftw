//! The other crates' parts as this engine runs them, and what each of them knows of the engine: small
//! traits of theirs, answered here.

use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::Duration;

use calm_core::hex;
use calm_core::peer::{AcceptOptions, Peer, RequestOptions, sink};
use calm_core::relay::RelayRole;
use calm_core::relay::account::{AccountEvent, AccountOptions, RelayAccount};
use calm_core::wire::Wire;
use calm_devices::callaudio::CallAudio;
use calm_devices::camera::PhoneCamera;
use calm_devices::computer::{Computer as Machinery, Native};
use calm_devices::headset::PhoneHeadset;
use calm_devices::mediaart::MediaArt;
use calm_devices::mic::PhoneMic;
use calm_devices::phone::{Link, Phone, PhonePeer, StreamTo};
use calm_devices::recording::MirrorRecording;
use calm_devices::shortcuts::Shortcuts;
use calm_devices::updates::{UpdateConfig, Updates};
use calm_devices::vcam::VirtualCamera;
use calm_files::cache::DiskCache;
use calm_files::history::HistoryHost;
use calm_files::receive::{Trash, system_trash};
use calm_files::savefolder::SaveFolder;
use calm_files::saver::JsonSaver;
use calm_files::sendto::SendTo;
use calm_files::transfers::Transfers;
use calm_files::work::WorkList;
use calm_link::discovery::{LinkView, Sightings};
use calm_link::relay_auth::{AccountRelay, RelayAuthEvents};
use calm_link::tailscale::TailscalePeer;
use calm_link::usb::UsbPhone;
use calm_link::{Computer, Discovery, DiscoveryEvent, LinkHooks, NetWatch, QrEvents, QrPairing, RelayAuth, Sealer};
use calm_logic_host::usage::UsageSource;
use calm_mcp::AgentServer;
use calm_mcp_dev::port::ThisComputer;
use calm_system::activity::Activity;
use calm_system::deep::{Deep, FromBrowser};
use calm_system::lowpower::PlainGlass;
use calm_system::nearby::Nearby;
use calm_system::remote::{Remote, Tools};
use calm_system::safe::Safe;
use calm_system::unlock::{Native as AuthNative, PhoneUnlock, Place};
use calm_system::{Profile, Session};
use calm_types::bridge::{OsName, Refused, Settings, UsageFeature};
use calm_types::protocol::{Feature, Platform};
use calm_types::{Millis, PushEvent, WindowKind};
use serde_json::Value;
use tokio::sync::mpsc::UnboundedReceiver;

use crate::camera::Sound;
use crate::engine::{Engine, Here, lock};
use crate::phones::Paired;
use crate::shell::Shell;

pub(crate) type Boxed<T> = calm_devices::phone::Boxed<T>;

/// The engine, as the other crates see it.
#[derive(Clone)]
pub(crate) struct Around(pub Here);

pub(crate) struct Parts {
    /// This computer as phones meet it; `None` without a key.
    pub computer: Option<Arc<Computer>>,
    pub sightings: Arc<dyn Sightings>,
    pub discovery: Option<Arc<Discovery>>,
    pub relay_auth: Option<RelayAuth>,
    relay: Option<Arc<AccountRelay>>,
    qr: Option<QrPairing>,
    pub nearby: Arc<Nearby>,
    pub unlock: Arc<PhoneUnlock>,
    pub remote: Arc<Remote>,
    pub activity: Arc<Activity>,
    pub deep: Arc<Deep>,
    pub mic: PhoneMic,
    pub headset: PhoneHeadset,
    pub call_audio: Arc<CallAudio>,
    pub camera: PhoneCamera,
    pub recording: Mutex<MirrorRecording<Around>>,
    pub history: Arc<HistoryHost>,
    pub disk: DiskCache,
    pub sync_file: JsonSaver,
    pub bar_file: JsonSaver,
    pub seen_file: JsonSaver,
    pub transfers: Transfers,
    pub save_folder: SaveFolder,
    pub work: WorkList,
    pub trash: Trash,
    pub media_art: Mutex<MediaArt>,
    pub shortcuts: Shortcuts<Keys>,
    pub updates: Updates,
    pub update_config: UpdateConfig,
    pub glass: Arc<PlainGlass>,
    pub agents: Arc<AgentServer>,
    pub send_to: SendTo,
    pub net: OnceLock<NetWatch>,
    /// What the parts tell, until [`Engine::start_up`] listens.
    pub news: Mutex<Option<News>>,
}

/// The channels of the parts that talk over one.
#[derive(Default)]
pub(crate) struct News {
    pub discovery: Option<UnboundedReceiver<DiscoveryEvent>>,
    pub auth: Option<RelayAuthEvents>,
    pub account: Option<UnboundedReceiver<AccountEvent>>,
    pub qr: Option<QrEvents>,
}

impl Parts {
    pub fn new(engine: &Here, profile: &Path) -> Self {
        let about = &engine.about;
        let around = Around(engine.clone());
        let app: Arc<dyn calm_system::App> = Arc::new(around.clone());
        let machine = engine.machine.clone();
        let changed: calm_files::Changed = {
            let engine = engine.clone();
            Arc::new(move || engine.changed())
        };
        let progressed: calm_files::Changed = {
            let engine = engine.clone();
            Arc::new(move || engine.progressed())
        };
        let native = if about.packaged { Native::Packaged(about.native.clone()) } else { Native::Source(about.native.clone()) };
        let machinery = Machinery::new(about.os, native);
        let auth_native = if about.packaged {
            AuthNative::packaged(&about.native)
        } else {
            AuthNative::source(about.native.join("pam_calmos"), about.os)
        };
        let kept = Profile::new(profile);
        let settings = engine.settings();
        let tools = Tools::find();
        let config = std::env::var_os("XDG_CONFIG_HOME").filter(|dir| !dir.is_empty()).map(PathBuf::from);

        let remote = Arc::new(Remote::new(machine.clone(), about.os, Tools::find()));
        let nearby = Nearby::new(app.clone(), machine.clone(), remote.clone(), kept.clone(), engine.safe.clone(), about.os, &tools);
        let unlock = PhoneUnlock::new(
            app.clone(),
            machine.clone(),
            nearby.clone(),
            kept.clone(),
            engine.safe.clone(),
            Place::this(auth_native),
            engine.about.network,
        );
        let deep = Deep::new(app.clone(), machine.clone(), around.clone());
        let watched = deep.clone();
        let activity = Activity::new(app, machine.clone(), kept, about.os, move |front| watched.check(front));

        let mut news = News::default();
        let discovery = about.network.then(|| {
            let of = engine.clone();
            let (discovery, events) =
                Discovery::start(move || of.paired().iter().map(|phone| phone.link.view()).collect::<Vec<LinkView>>());
            news.discovery = Some(events);
            discovery
        });
        let sightings: Arc<dyn Sightings> = match &discovery {
            Some(discovery) => discovery.clone(),
            None => Arc::new(NoSightings),
        };
        let relay = relay(engine, about.network, profile, &mut news);
        let relay_auth = relay.as_ref().map(|relay| relay.auth.clone());
        let computer = engine.key.as_ref().map(|key| {
            let of = nearby.clone();
            Arc::new(Computer {
                key: (**key).clone(),
                name: about.name.clone(),
                platform: platform(about.os),
                version: about.version.clone(),
                features: Box::new(move || of.features()),
                relay: relay.clone().map(|relay| relay as _),
            })
        });
        let qr = computer.as_ref().map(|computer| {
            let of = engine.clone();
            let (qr, events) = QrPairing::new(computer.clone(), move || of.candidates());
            news.qr = Some(events);
            qr
        });

        let save_folder = SaveFolder::new(about.downloads.clone(), about.home.clone());
        save_folder.choose(&settings.save_folder);
        let transfers = Transfers::new(save_folder.clone(), changed.clone(), progressed.clone());
        let ended = engine.clone();
        let sync = engine.sync.clone();
        let update_config = UpdateConfig::new(about.os, &about.version, about.packaged, profile, &cache_folder(about.os, &about.home));
        let told = engine.clone();
        let glass = engine.clone();
        let (keys, bar, seen) = (engine.clone(), engine.clone(), engine.clone());
        Self {
            sightings,
            discovery,
            relay_auth,
            relay,
            qr,
            nearby,
            unlock,
            remote,
            activity,
            deep,
            mic: PhoneMic::new(machinery.clone(), Arc::new(Sound(engine.clone(), PushEvent::PhoneMic))),
            headset: PhoneHeadset::new(machinery.clone(), Arc::new(Sound(engine.clone(), PushEvent::PhoneHeadset))),
            call_audio: Arc::new(CallAudio::new(machinery.clone(), config.clone().unwrap_or_else(|| about.home.join(".config")))),
            camera: PhoneCamera::new(Arc::new(around.clone()), VirtualCamera::new(about.os)),
            recording: Mutex::new(MirrorRecording::new(around.clone())),
            history: Arc::new(HistoryHost::start(
                profile.join("notif-history"),
                &settings,
                Arc::new(move || told.push(WindowKind::Main, PushEvent::History)),
            )),
            disk: DiskCache::new(profile),
            sync_file: JsonSaver::new(engine.store.path("sync-cache.json"), move || lock(&sync).clone()),
            bar_file: JsonSaver::new(engine.store.path(crate::bar::FILE), move || lock(&bar.bar).mirror.file().clone()),
            seen_file: JsonSaver::new(engine.store.path(crate::notices::SEEN_FILE), move || lock(&seen.notices).seen_file()),
            send_to: SendTo::new(transfers.clone(), Arc::new(around.clone())),
            transfers,
            save_folder,
            work: WorkList::new(changed, progressed, move |work| ended.work_ended(work)),
            trash: system_trash(),
            media_art: Mutex::default(),
            shortcuts: Shortcuts::new(machinery, about.home.clone(), config, Keys(engine.shell.clone()), move || keys.changed()),
            updates: Updates::new(update_config.clone(), Arc::new(around.clone())),
            update_config,
            glass: Arc::new(PlainGlass::new(machine, move || glass.changed())),
            agents: Arc::new(AgentServer::new(Arc::new(around), Arc::new(ThisComputer), about.version.clone())),
            net: OnceLock::new(),
            computer,
            news: Mutex::new(Some(news)),
        }
    }

    /// The connection to the relay account, for the phones on it.
    pub fn relay_account(&self) -> Option<&RelayAccount> {
        self.relay.as_ref().map(|relay| &relay.account)
    }

    pub fn cancel_qr(&self) {
        if let Some(qr) = &self.qr {
            qr.cancel();
        }
    }

    /// True when a phone that scanned the code was waiting for this.
    pub fn confirm_qr(&self) -> bool {
        self.qr.as_ref().is_some_and(QrPairing::confirm)
    }

    pub fn start_qr(&self) -> Option<String> {
        self.qr.as_ref()?.start()
    }

    pub fn stop_qr(&self) {
        if let Some(qr) = &self.qr {
            qr.stop();
        }
    }
}

/// The CalmOS account that lets phones reach this computer over the relay.
fn relay(engine: &Here, network: bool, profile: &Path, news: &mut News) -> Option<Arc<AccountRelay>> {
    let (Some(key), true) = (&engine.key, network) else { return None };
    let (auth, events) = RelayAuth::new(profile.join("relay.bin"), KeySealer(engine.safe.clone()));
    let access = auth.clone();
    let (account, devices) = RelayAccount::new(AccountOptions {
        access: Box::new(move || access.access().map(|(access, _)| access)),
        key: hex::encode(&key.public),
        name: engine.about.name.clone(),
        platform: platform(engine.about.os).as_str().to_owned(),
        role: RelayRole::Computer,
        ping_every: PING_EVERY,
    });
    (news.auth, news.account) = (Some(events), Some(devices));
    Some(Arc::new(AccountRelay { auth, account }))
}

fn platform(os: OsName) -> Platform {
    match os {
        OsName::Darwin => Platform::Macos,
        OsName::Win32 => Platform::Windows,
        OsName::Linux => Platform::Linux,
    }
}

/// Where the system keeps what programs can make again.
fn cache_folder(os: OsName, home: &Path) -> PathBuf {
    let set = |name: &str| std::env::var_os(name).filter(|dir| !dir.is_empty()).map(PathBuf::from);
    match os {
        OsName::Darwin => home.join("Library/Caches"),
        OsName::Win32 => set("LOCALAPPDATA").unwrap_or_else(|| home.join("AppData/Local")),
        OsName::Linux => set("XDG_CACHE_HOME").unwrap_or_else(|| home.join(".cache")),
    }
}

/// The relay token, kept in the system's keychain like this computer's key.
struct KeySealer(Option<Arc<dyn Safe>>);

impl Sealer for KeySealer {
    fn seal(&self, text: &str) -> Option<Vec<u8>> {
        self.0.as_ref()?.seal(text)
    }

    fn open(&self, sealed: &[u8]) -> Option<String> {
        self.0.as_ref()?.open(sealed).map(|text| text.to_string())
    }
}

/// Looks nowhere for phones: for a run that keeps to typed addresses.
struct NoSightings;

impl Sightings for NoSightings {
    fn lan_phones(&self) -> Vec<calm_link::sweep::LanPhone> {
        Vec::new()
    }

    fn tailnet_phones(&self) -> Vec<TailscalePeer> {
        Vec::new()
    }

    fn usb_phones(&self) -> Vec<UsbPhone> {
        Vec::new()
    }

    fn mdns_saw(&self, _fingerprint: &str) -> bool {
        false
    }
}

/// The global shortcuts, registered by the app.
pub(crate) struct Keys(Arc<dyn Shell>);

impl calm_devices::shortcuts::SystemKeys for Keys {
    fn register(&mut self, accelerator: &str) -> bool {
        self.0.register_key(accelerator)
    }

    fn unregister(&mut self, accelerator: &str) {
        self.0.unregister_key(accelerator);
    }
}

// ---- links

pub(crate) struct Hooks {
    pub engine: Here,
    /// The phone this link is to.
    pub id: String,
}

impl LinkHooks for Hooks {
    fn is_busy(&self, peer: &Peer) -> bool {
        self.engine.session_busy(peer)
    }

    fn tailnet_names_of_others(&self) -> Vec<String> {
        let phones = self.engine.paired();
        phones.iter().filter(|phone| phone.id != self.id).filter_map(|phone| phone.link.phone().tailscale_name).collect()
    }
}

/// An answer's fields without the envelope.
pub(crate) fn body(answer: Wire) -> Value {
    let mut fields = answer.fields;
    fields.remove("t");
    fields.remove("re");
    Value::Object(fields)
}

/// A session, for the phone's microphone, headset and camera.
struct DevicePeer {
    peer: Peer,
    number: u64,
}

impl PhonePeer for DevicePeer {
    fn connection(&self) -> u64 {
        self.number
    }

    fn request(&self, t: &'static str, params: Value, timeout: Duration) -> Boxed<Result<Value, Refused>> {
        let answer = self.peer.request(t, params, RequestOptions::timeout(timeout));
        Box::pin(async move { answer.await.map(body) })
    }

    fn send(&self, t: &'static str) {
        self.peer.send(t, ());
    }

    fn reply(&self, id: i64, fields: Value) {
        self.peer.reply(id, fields);
    }

    fn reply_error(&self, id: i64, code: &str, msg: &str) {
        self.peer.reply_error(id, &Refused { code: code.into(), msg: msg.into() });
    }

    fn accept_stream(&self, stream: u32, StreamTo { mut data, end }: StreamTo, ack_every: Option<usize>) {
        let options = AcceptOptions { ack_every: ack_every.map(|bytes| bytes as u64), ..AcceptOptions::default() };
        self.peer.accept_stream(stream, sink(move |bytes| data(&bytes), end), options);
    }

    fn cancel_incoming(&self, stream: u32) {
        self.peer.cancel_incoming(stream);
    }

    fn cancel_outgoing(&self, stream: u32) {
        self.peer.cancel_outgoing(stream);
    }

    fn alloc_stream(&self) -> u32 {
        self.peer.alloc_stream()
    }

    fn send_raw_chunk(&self, stream: u32, bytes: &[u8]) {
        self.peer.send_raw_chunk(stream, bytes);
    }

    fn pending_bytes(&self) -> usize {
        self.peer.pending_bytes()
    }
}

/// A paired phone, for the same.
pub(crate) struct DeviceLink {
    engine: Here,
    phone: Arc<Paired>,
}

impl DeviceLink {
    pub fn of(engine: &Here, phone: &Arc<Paired>) -> Link {
        Arc::new(Self { engine: engine.clone(), phone: phone.clone() })
    }
}

impl calm_devices::phone::PhoneLink for DeviceLink {
    fn name(&self) -> String {
        self.phone.name()
    }

    fn peer(&self) -> Option<Phone> {
        self.phone.peer().map(|peer| self.engine.device_phone(&peer))
    }

    fn has(&self, feature: Feature) -> bool {
        self.phone.has(feature)
    }
}

/// A session, for what the phone does to this computer.
struct SystemPeer(Peer);

impl calm_system::Peer for SystemPeer {
    fn request(&self, t: &str, params: Value, timeout: Duration) -> Boxed<Result<Value, Refused>> {
        let answer = self.0.request(t, params, RequestOptions::timeout(timeout));
        Box::pin(async move { answer.await.map(body) })
    }

    fn send(&self, message: Value) {
        if let Value::Object(mut fields) = message
            && let Some(Value::String(t)) = fields.remove("t")
        {
            self.0.send_wire(&Wire { t, fields });
        }
    }

    fn reply(&self, id: u64, fields: Value) {
        self.0.reply(id as i64, fields);
    }

    fn reply_error(&self, id: u64, code: &str, msg: &str) {
        self.0.reply_error(id as i64, &Refused { code: code.into(), msg: msg.into() });
    }
}

impl Engine {
    pub fn device_phone(&self, peer: &Peer) -> Phone {
        Arc::new(DevicePeer { peer: peer.clone(), number: lock(&self.phones).number(peer) })
    }

    pub fn system_session(&self, peer: &Peer) -> Session {
        Session { id: lock(&self.phones).number(peer), peer: Arc::new(SystemPeer(peer.clone())) }
    }

    /// A phone as agents and app installs reach it.
    pub fn agent_phone(&self, phone: &Arc<Paired>) -> calm_mcp::PeerPhone {
        let live = phone.live();
        let cable = self.parts().discovery.as_ref().and_then(|discovery| discovery.adb_for(&phone.id));
        calm_mcp::PeerPhone {
            id: phone.id.clone(),
            name: phone.name(),
            peer: phone.peer(),
            path: live.path,
            features: live.features.into_iter().collect(),
            cable: cable.map(|(bin, serial)| calm_mcp_dev::port::Cable { bin, serial }),
        }
    }

    /// What this computer offers a phone, before what Nearby adds.
    fn offers(&self) -> Vec<Feature> {
        let shares = self.settings().clipboard_sync;
        let offered = |feature: &Feature| match feature {
            Feature::Clipboard => shares,
            Feature::Mic => mic_supported(self.about.os),
            Feature::Headset => headset_supported(self.about.os),
            _ => true,
        };
        Feature::ALL.iter().copied().filter(offered).collect()
    }
}

pub(crate) const fn mic_supported(os: OsName) -> bool {
    matches!(os, OsName::Darwin | OsName::Linux)
}

pub(crate) const fn headset_supported(os: OsName) -> bool {
    matches!(os, OsName::Darwin | OsName::Linux)
}

// ---- calm-system

impl calm_system::App for Around {
    fn settings(&self) -> Arc<Settings> {
        self.0.settings()
    }

    fn edit_settings(&self, edit: Box<dyn FnOnce(&mut Settings) + Send>) {
        self.0.edit_settings(edit);
    }

    fn offers(&self) -> Vec<Feature> {
        self.0.offers()
    }

    fn changed(&self) {
        self.0.changed();
    }

    fn phones(&self) -> Vec<calm_system::Phone> {
        let phones = self.0.paired();
        let of = |phone: &Arc<Paired>| {
            let live = phone.live();
            calm_system::Phone {
                id: phone.id.clone(),
                name: phone.name(),
                session: phone.peer().map(|peer| self.0.system_session(&peer)),
                features: live.features,
                path: live.path,
            }
        };
        phones.iter().map(of).collect()
    }

    fn say_hello(&self, phone: &str) {
        if let Some(phone) = self.0.phone(phone) {
            phone.link.say_hello();
        }
    }

    fn kick(&self, phone: &str) {
        if let Some(phone) = self.0.phone(phone) {
            phone.link.kick();
        }
    }

    fn notify(&self, title: &str, body: &str) {
        self.0.say(title, body);
    }

    fn fingerprint(&self) -> String {
        self.0.fingerprint.clone()
    }

    fn idle(&self) -> Option<Duration> {
        Some(Duration::from_secs(self.0.shell.idle_seconds()))
    }
}

impl calm_system::deep::Listener for Around {
    fn blocked(&self, app: &str, until: Option<Millis>) {
        let body = until.map_or_else(
            || "Deep mode is on.".to_owned(),
            |until| format!("Deep mode runs until {}.", calm_logic::time::local().hour_minute(until)),
        );
        self.0.say(&format!("{app} is closed"), &body);
    }

    fn send(&self, sent: FromBrowser) {
        self.0.parts().send_to.queue_sent(match sent {
            FromBrowser::Link(url) => calm_files::sendto::Outgoing::Link(url),
            FromBrowser::Text(text) => calm_files::sendto::Outgoing::Text(text),
        });
    }
}

// ---- calm-files

impl calm_files::sendto::SendToHost for Around {
    fn phone(&self, files: bool) -> Option<(String, Peer)> {
        let able = |phone: Arc<Paired>| {
            let peer = phone.peer().filter(|_| !files || phone.has(Feature::Files))?;
            Some((phone.name(), peer))
        };
        self.0.focused().into_iter().chain(self.0.paired()).find_map(able)
    }

    fn notice(&self, title: &str, body: &str) {
        self.0.say(title, body);
    }

    fn used(&self, feature: UsageFeature) {
        self.0.used(feature, UsageSource::Menu);
    }
}

// ---- calm-mcp

impl calm_mcp::AgentHost for Around {
    fn phones(&self) -> Vec<Arc<dyn calm_mcp::Phone>> {
        let focused = self.0.focused();
        let first = focused.iter().map(|phone| phone.id.clone()).next();
        let others = self.0.paired().into_iter().filter(|phone| Some(&phone.id) != first.as_ref());
        let of = |phone: Arc<Paired>| Arc::new(self.0.agent_phone(&phone)) as Arc<dyn calm_mcp::Phone>;
        focused.into_iter().chain(others).map(of).collect()
    }

    fn computer_name(&self) -> String {
        self.0.about.name.clone()
    }

    fn agents(&self) -> Vec<calm_types::bridge::AgentToken> {
        self.0.settings().agents.clone()
    }

    fn used(&self, id: &str, at: Millis) {
        self.0.edit_settings(|settings| {
            if let Some(agent) = settings.agents.iter_mut().find(|agent| agent.id == id) {
                agent.last_used = Some(at);
            }
        });
        self.0.changed();
    }

    fn changed(&self) {
        self.0.changed();
    }
}

const PING_EVERY: Duration = Duration::from_secs(30);
