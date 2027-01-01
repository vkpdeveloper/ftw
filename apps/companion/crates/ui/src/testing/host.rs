//! A host that answers at once from sample data, and remembers what it was asked.

use std::collections::HashMap;
use std::sync::{Arc, Mutex, MutexGuard};

use calm_types::action::{Action, Host, Sent, SentAs};
use calm_types::bridge::{HistoryPage, HistoryStats, ImageId, Refused};
use calm_types::requests::Request;
use calm_types::{Millis, Reply, WindowKind};
use serde::de::DeserializeOwned;
use serde_json::Value;

use super::fixture;

type PhoneAnswer = Arc<dyn Fn(&Value) -> Result<Value, Refused> + Send + Sync>;
type PhoneReply = Reply<Result<Value, Refused>>;
type Hears = Box<dyn FnMut(WindowKind, Action) -> Option<Action> + Send>;

/// One thing a window asked.
#[derive(Clone, Debug)]
pub struct Seen {
    pub from: WindowKind,
    /// The action as `{:?}` prints it: `NotifDismiss { key: "n1" }`.
    pub action: String,
}

/// `FakeHost::default()` answers the phone's requests with the sample data, pictures with drawn ones, and says yes
/// to the rest. Change an answer with [`Self::answer`], [`Self::refuse`], [`Self::hold`] or [`Self::on`].
#[derive(Default)]
pub struct FakeHost {
    now: Millis,
    seen: Mutex<Vec<Seen>>,
    asked: Mutex<Vec<(&'static str, Value)>>,
    answers: Mutex<HashMap<&'static str, PhoneAnswer>>,
    held: Mutex<HashMap<&'static str, Vec<PhoneReply>>>,
    hears: Mutex<Vec<Hears>>,
}

fn lock<T>(of: &Mutex<T>) -> MutexGuard<'_, T> {
    of.lock().unwrap_or_else(|poisoned| poisoned.into_inner())
}

impl FakeHost {
    pub(super) fn at(now: Millis) -> Self {
        Self { now, ..Self::default() }
    }

    /// The phone's answer to one kind of request from here on.
    pub fn answer<R: Request + DeserializeOwned>(&self, with: impl Fn(R) -> Result<R::Answer, Refused> + Send + Sync + 'static)
    where
        R::Answer: serde::Serialize,
    {
        self.answer_json(R::T, move |params| {
            let params = serde_json::from_value(params.clone()).expect("the params a window sent");
            with(params).map(|answer| serde_json::to_value(answer).expect("an answer is plain data"))
        });
    }

    /// [`Self::answer`] with the answer as the phone would write it.
    pub fn answer_json(&self, t: &'static str, with: impl Fn(&Value) -> Result<Value, Refused> + Send + Sync + 'static) {
        lock(&self.answers).insert(t, Arc::new(with));
    }

    pub fn refuse<R: Request>(&self, code: &str, msg: &str) {
        let why = Refused { code: code.into(), msg: msg.into() };
        self.answer_json(R::T, move |_| Err(why.clone()));
    }

    /// Leaves these requests waiting, for loading states, until [`Self::release`].
    pub fn hold<R: Request>(&self) {
        lock(&self.held).entry(R::T).or_default();
    }

    /// Answers what waited, and what comes after it.
    pub fn release<R: Request>(&self) {
        let waiting = lock(&self.held).remove(R::T).unwrap_or_default();
        let params: Vec<_> = lock(&self.asked).iter().filter(|(t, _)| *t == R::T).map(|(_, params)| params.clone()).collect();
        let first = params.len().saturating_sub(waiting.len());
        for (reply, params) in waiting.into_iter().zip(&params[first..]) {
            reply.send(self.phone_says(R::T, params));
        }
    }

    /// Hears every action first. Give back `Some(action)` for the usual answer, `None` when it is dealt with:
    /// `host.on(|_, action| match action { Action::CacheSize { reply } => { reply.send(9); None } other => Some(other) })`.
    pub fn on(&self, hears: impl FnMut(WindowKind, Action) -> Option<Action> + Send + 'static) {
        lock(&self.hears).push(Box::new(hears));
    }

    /// Everything asked so far.
    pub fn seen(&self) -> Vec<Seen> {
        lock(&self.seen).clone()
    }

    /// The actions whose name is `name`, as printed.
    pub fn did(&self, name: &str) -> Vec<String> {
        let named = |action: &str| action.strip_prefix(name).is_some_and(|rest| !rest.starts_with(char::is_alphanumeric));
        lock(&self.seen).iter().filter(|seen| named(&seen.action)).map(|seen| seen.action.clone()).collect()
    }

    /// The phone requests of one kind, in order.
    pub fn asked<R: Request + DeserializeOwned>(&self) -> Vec<R> {
        let asked = lock(&self.asked);
        asked.iter().filter(|(t, _)| *t == R::T).filter_map(|(_, params)| serde_json::from_value(params.clone()).ok()).collect()
    }

    /// Forgets what was asked, so a test looks only at what comes next.
    pub fn forget(&self) {
        lock(&self.seen).clear();
        lock(&self.asked).clear();
    }

    fn phone_says(&self, t: &'static str, params: &Value) -> Result<Value, Refused> {
        let with = lock(&self.answers).get(t).cloned();
        match with {
            Some(with) => with(params),
            None => fixture::answer(t, params, self.now)
                .ok_or_else(|| Refused { code: "unsupported".into(), msg: format!("The fake phone does not know {t}") }),
        }
    }
}

impl Host for FakeHost {
    fn act(&self, from: WindowKind, action: Action) {
        lock(&self.seen).push(Seen { from, action: format!("{action:?}") });
        if let Action::Request { t, params, .. } = &action {
            lock(&self.asked).push((t, params.clone()));
        }
        // Out of its lock while they run, so one may ask the host something itself.
        let mut hears = std::mem::take(&mut *lock(&self.hears));
        let left = hears.iter_mut().try_fold(action, |action, hears| hears(from, action).ok_or(()));
        lock(&self.hears).splice(0..0, hears);
        if let Ok(action) = left {
            self.usual(action);
        }
    }
}

impl FakeHost {
    fn usual(&self, action: Action) {
        match action {
            Action::Request { t, params, reply, .. } => {
                if let Some(waiting) = lock(&self.held).get_mut(t) {
                    waiting.push(reply);
                    return;
                }
                reply.send(self.phone_says(t, &params));
            }
            Action::Image { image, reply, .. } => {
                let (name, app) = match &image {
                    ImageId::AppIcon(pkg) => (pkg, true),
                    ImageId::PhotoThumb(id) | ImageId::ChatThumb(id) | ImageId::SmsThumb(id) => (id, false),
                    ImageId::FileThumb { path, .. } => (path, false),
                    ImageId::Notif { image, .. } | ImageId::Art(image) => (image, false),
                };
                reply.send(Some(fixture::picture(name, app).into()));
            }
            Action::Dial { reply, .. } | Action::MmsSend { reply, .. } => reply.send(Ok(())),
            Action::ReplySend { reply, .. } => reply.send(Ok(Sent::Now)),
            Action::SendText { reply, .. } => reply.send(SentAs::Clip),
            Action::SetShortcut { reply, .. } | Action::ResetShortcut { reply, .. } | Action::SetBarShortcut { reply, .. } => {
                reply.send(Ok(()))
            }
            Action::Pair { reply, .. }
            | Action::HeldDrop { reply, .. }
            | Action::ChatOpenFile { reply, .. }
            | Action::SmsOpenPart { reply, .. }
            | Action::ItemSave { reply, .. }
            | Action::ItemCopyImage { reply, .. }
            | Action::ItemOpen { reply, .. }
            | Action::ItemOpenWith { reply, .. }
            | Action::ItemCopyFiles { reply, .. }
            | Action::ItemsReady { reply, .. }
            | Action::NotifOpen { reply, .. }
            | Action::Banner { reply, .. } => reply.send(true),
            Action::ItemPrefetch { reply, .. } => reply.send(None),
            Action::ItemsAt { paths, reply } => reply.send(vec![None; paths.len()]),
            Action::ClipboardFiles { reply } => reply.send(Vec::new()),
            Action::SavedNames { reply, .. } => reply.send(Vec::new()),
            Action::LocalFiles { reply, .. } => reply.send(Vec::new()),
            Action::FilesDownload { entries, reply, .. } => reply.send(entries.len()),
            Action::FilesUpload { paths, reply, .. } => reply.send(paths.len()),
            Action::HistorySearch { reply, .. } => reply.send(HistoryPage { items: Vec::new(), total: 0, ms: 1.0 }),
            Action::HistoryStats { reply } => {
                reply.send(HistoryStats { count: 0, bytes: 0, apps: Vec::new(), phones: Vec::new(), loading: false });
            }
            Action::DesktopTime { reply, .. } => reply.send(Vec::new()),
            Action::DesktopApps { reply } => reply.send(vec!["Firefox".into(), "Terminal".into()]),
            Action::AgentApps { reply } => reply.send(Vec::new()),
            Action::CachedAnswers { reply } => reply.send(Vec::new()),
            Action::CacheSize { reply } => reply.send(24_000_000),
            Action::CacheClear { reply } | Action::HistoryClear { reply } => reply.send(()),
            // What a page needs an answer to beyond these, its tests give with `on`.
            _ => {}
        }
    }
}
