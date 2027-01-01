//! Computer time: samples the app in front and adds up time per app per day, skipping idle and locked time. Kept
//! only on this computer.

use std::collections::{BTreeMap, HashMap};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_types::Millis;
use calm_types::bridge::{DesktopAppTime, DesktopDay, OsName};
use chrono::{DateTime, Local, TimeDelta};
use tokio::sync::watch;
use tokio::time::sleep;

use crate::around::{App, Power};
use crate::machine::Machine;
use crate::{Profile, Task, lock};

mod front;

pub use front::note;

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct FrontApp {
    pub name: String,
    pub pid: u32,
}

/// Nobody at the keys for this long does not count.
const IDLE_LIMIT: Duration = Duration::from_mins(2);
/// With no input for this long the app in front rarely changes: it is read again only every [`IDLE_SAMPLE_MS`].
const IDLE_BACKOFF: Duration = Duration::from_secs(20);
const IDLE_SAMPLE_MS: Millis = 30_000;
const KEEP_DAYS: i64 = 35;
const FILE: &str = "screentime.json";
/// How often it looks, and while deep mode closes apps.
pub const SAMPLE: Duration = Duration::from_secs(5);
pub const DEEP_SAMPLE: Duration = Duration::from_secs(2);

/// Whether a sample reads the app in front again, or counts the time to the app read last: someone at the keys gets
/// a fresh read every sample, an idle computer only every [`IDLE_SAMPLE_MS`].
fn fresh_sample_due(idle: Duration, since_fresh: Option<Millis>) -> bool {
    idle < IDLE_BACKOFF || since_fresh.is_none_or(|ms| ms >= IDLE_SAMPLE_MS)
}

/// Local date to app to seconds, as screentime.json keeps it.
type Usage = BTreeMap<String, HashMap<String, f64>>;

fn date_of(now: Millis, days_ago: i64) -> String {
    let at: DateTime<Local> = DateTime::from_timestamp_millis(now).unwrap_or_default().into();
    (at - TimeDelta::days(days_ago)).format("%Y-%m-%d").to_string()
}

#[derive(Default)]
struct State {
    usage: Usage,
    last: Millis,
    /// Samples counted since the last save.
    unsaved: u32,
    /// The app read last, and when; reused while nobody is at the keys.
    previous: Option<(FrontApp, Millis)>,
    ticker: Option<Task>,
}

/// When the ticker looks.
struct Pace {
    every: Duration,
    /// Behind a locked screen no time counts, so it rests.
    locked: bool,
}

pub struct Activity {
    app: Arc<dyn App>,
    machine: Arc<dyn Machine>,
    profile: Profile,
    front: front::Front,
    /// Told each app read in front, for deep mode's app blocking.
    on_sample: Box<dyn Fn(&FrontApp) + Send + Sync>,
    pace: watch::Sender<Pace>,
    state: Mutex<State>,
}

impl Activity {
    pub fn new(
        app: Arc<dyn App>,
        machine: Arc<dyn Machine>,
        profile: Profile,
        os: OsName,
        on_sample: impl Fn(&FrontApp) + Send + Sync + 'static,
    ) -> Arc<Self> {
        let state = State { usage: profile.read_json(FILE), last: machine.now(), ..State::default() };
        Arc::new(Self {
            app,
            front: front::Front::new(machine.clone(), os),
            machine,
            profile,
            on_sample: Box::new(on_sample),
            pace: watch::Sender::new(Pace { every: SAMPLE, locked: false }),
            state: Mutex::new(state),
        })
    }

    pub fn start(self: &Arc<Self>) {
        let (activity, mut pace) = (Arc::downgrade(self), self.pace.subscribe());
        let ticker = Task::spawn(async move {
            loop {
                let Pace { every, locked } = *pace.borrow_and_update();
                tokio::select! {
                    () = sleep(every), if !locked => {}
                    changed = pace.changed() => if changed.is_ok() { continue } else { return },
                }
                let Some(activity) = activity.upgrade() else { return };
                activity.sample().await;
            }
        });
        lock(&self.state).ticker = Some(ticker);
    }

    /// [`DEEP_SAMPLE`] while deep mode is on, [`SAMPLE`] otherwise.
    pub fn sample_every(&self, wait: Duration) {
        self.pace.send_if_modified(|pace| std::mem::replace(&mut pace.every, wait) != wait);
    }

    pub fn power(&self, event: Power) {
        let locked = match event {
            Power::ScreenLocked => true,
            Power::ScreenUnlocked => false,
            _ => return,
        };
        if self.pace.send_if_modified(|pace| std::mem::replace(&mut pace.locked, locked) != locked) {
            // The time behind the lock goes to no app.
            let mut state = lock(&self.state);
            state.last = self.machine.now();
            state.previous = None;
        }
    }

    async fn sample(&self) {
        let (now, idle) = (self.machine.now(), self.app.idle().unwrap_or_default());
        let (elapsed, kept) = {
            let mut state = lock(&self.state);
            // Longer than this and the computer slept.
            let elapsed = ((now - state.last) as f64 / 1000.0).clamp(0.0, 10.0);
            state.last = now;
            if idle >= IDLE_LIMIT {
                state.previous = None;
                return;
            }
            let due = fresh_sample_due(idle, state.previous.as_ref().map(|(_, at)| now - at));
            (elapsed, state.previous.as_ref().filter(|_| !due).map(|(app, _)| app.clone()))
        };
        let app = match kept {
            // The same app is still in front: counted without asking again, and not handed to deep mode twice.
            Some(app) => app,
            None => {
                let app = self.front.read().await;
                lock(&self.state).previous = app.clone().map(|app| (app, now));
                let Some(app) = app else { return };
                (self.on_sample)(&app);
                app
            }
        };
        let mut state = lock(&self.state);
        *state.usage.entry(date_of(now, 0)).or_default().entry(app.name).or_default() += elapsed;
        state.unsaved += 1;
        if state.unsaved >= 12 {
            self.flush(&mut state);
        }
    }

    fn flush(&self, state: &mut State) {
        state.unsaved = 0;
        let cutoff = date_of(self.machine.now(), KEEP_DAYS);
        state.usage.retain(|date, _| *date >= cutoff);
        // Not saved: the next save holds it all.
        let _ = self.profile.write_json(FILE, &state.usage);
    }

    /// The last `count` days, oldest first, each with its apps by whole minutes, longest first.
    pub fn days(&self, count: u32) -> Vec<DesktopDay> {
        let (state, now) = (lock(&self.state), self.machine.now());
        let day = |ago| {
            let date = date_of(now, ago);
            let used = state.usage.get(&date).into_iter().flatten();
            let mut apps: Vec<_> =
                used.map(|(name, seconds)| DesktopAppTime { name: name.clone(), minutes: (seconds / 60.0).round() }).collect();
            apps.retain(|app| app.minutes > 0.0);
            apps.sort_by(|a, b| b.minutes.total_cmp(&a.minutes).then_with(|| a.name.cmp(&b.name)));
            DesktopDay { date, apps }
        };
        (0..i64::from(count)).rev().map(day).collect()
    }

    /// Apps seen on this computer lately, most used first, for the block list.
    pub fn known_apps(&self) -> Vec<String> {
        let state = lock(&self.state);
        let mut totals: HashMap<&str, f64> = HashMap::new();
        for (name, seconds) in state.usage.values().flatten() {
            *totals.entry(name).or_default() += seconds;
        }
        let mut names: Vec<_> = totals.into_iter().collect();
        names.sort_by(|a, b| b.1.total_cmp(&a.1).then_with(|| a.0.cmp(b.0)));
        names.into_iter().map(|(name, _)| name.to_owned()).collect()
    }

    /// Saves, and stops looking.
    pub fn stop(&self) {
        let mut state = lock(&self.state);
        state.ticker = None;
        self.flush(&mut state);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::fakes::{FakeApp, FakeMachine, TempDir};
    use crate::machine::AppRun;

    #[test]
    fn an_idle_computer_reads_the_app_in_front_again_only_now_and_then() {
        let due = |idle, since| fresh_sample_due(Duration::from_secs(idle), since);
        assert!(due(0, Some(5000)) && due(19, Some(1)));
        assert!(!due(20, Some(5000)) && !due(90, Some(IDLE_SAMPLE_MS - 1)));
        assert!(due(90, Some(IDLE_SAMPLE_MS)));
        // With nothing read yet there is nothing to count the time to.
        assert!(due(90, None));
    }

    struct Setup {
        dir: TempDir,
        app: Arc<FakeApp>,
        machine: Arc<FakeMachine>,
        activity: Arc<Activity>,
        seen: Arc<Mutex<Vec<String>>>,
    }

    fn setup() -> Setup {
        let (dir, app, machine) = (TempDir::new(), FakeApp::new(|_| {}), Arc::new(FakeMachine::default()));
        *lock(&machine.front_run) = Some(AppRun { pid: 6131, started: 1 });
        machine.answers(&["lsappinfo", "front"], "ASN:0x0-0x1d01d:\n");
        machine.answers(&["lsappinfo", "info"], "\"Safari\" ASN:0x0-0x1d01d:\n    pid = 6131 type=\"Foreground\"\n");
        let seen = Arc::new(Mutex::new(Vec::new()));
        let told = seen.clone();
        let activity = Activity::new(app.clone(), machine.clone(), Profile::new(dir.path()), OsName::Darwin, move |front| {
            lock(&told).push(front.name.clone());
        });
        Setup { dir, app, machine, activity, seen }
    }

    #[tokio::test(start_paused = true)]
    async fn time_adds_up_while_someone_is_there() {
        let s = setup();
        s.activity.start();
        let minutes = async |n| {
            sleep(Duration::from_mins(n)).await;
            s.activity.days(1).remove(0).apps.first().map_or(0.0, |app| app.minutes)
        };
        assert_eq!(minutes(10).await, 10.0);
        // No program runs once the app has its name.
        assert_eq!(s.machine.ran().len(), 2);
        s.activity.power(Power::ScreenLocked);
        let looked = || lock(&s.activity.state).last;
        let locked_at = looked();
        assert_eq!(minutes(10).await, 10.0);
        assert_eq!(looked(), locked_at);
        s.activity.power(Power::ScreenUnlocked);
        assert_eq!(looked(), s.machine.now());
        *lock(&s.app.idle) = IDLE_LIMIT;
        assert_eq!(minutes(10).await, 10.0);

        // Reading a page: counted, but the app in front is read, and handed to deep mode, only now and then.
        *lock(&s.app.idle) = Duration::from_secs(60);
        let before = lock(&s.seen).len();
        assert_eq!(minutes(10).await, 20.0);
        assert!((19..=21).contains(&(lock(&s.seen).len() - before)));
        assert_eq!(s.activity.known_apps(), ["Safari"]);
    }

    #[tokio::test(start_paused = true)]
    async fn the_electron_apps_history_is_read_and_old_days_go() {
        let s = setup();
        let now = s.machine.now();
        let profile = Profile::new(s.dir.path());
        let usage = serde_json::json!({
            date_of(now, 36): { "Old": 600.0 },
            date_of(now, 35): { "Kept": 600.0 },
            date_of(now, 1): { "Zed": 3000.5, "Mail": 61, "Glanced": 20 },
        });
        profile.write_json(FILE, &usage).unwrap();
        let activity = Activity::new(s.app.clone(), s.machine.clone(), profile.clone(), OsName::Darwin, |_| {});
        let yesterday = activity.days(2).remove(0);
        let apps: Vec<_> = yesterday.apps.iter().map(|a| (a.name.as_str(), a.minutes)).collect();
        assert_eq!((yesterday.date, apps), (date_of(now, 1), vec![("Zed", 50.0), ("Mail", 1.0)]));
        activity.stop();
        let saved: Usage = profile.read_json(FILE);
        assert_eq!(saved.keys().cloned().collect::<Vec<_>>(), [date_of(now, 35), date_of(now, 1)]);
    }
}
