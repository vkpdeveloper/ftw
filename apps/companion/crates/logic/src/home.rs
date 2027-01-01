//! Home's words, lists and layout: the phone card's status line and battery chip, the Needs you
//! groups for notifications, and how Home fits its window without scrolling.

use calm_types::Millis;
use calm_types::bridge::{DeepDone, PathKind, Unshared};
use calm_types::protocol::{DeepState, DeviceStatus, Feature, Notif};

use crate::textmatch::is_letter;
use crate::time::round_div;

/// At or under this, a phone that is not charging shows its battery in amber.
pub const LOW_BATTERY: i32 = 20;

pub fn battery_low(battery: i32, charging: bool) -> bool {
    !charging && battery <= LOW_BATTERY
}

/// "Battery 82%, charging", "Battery 14%, not charging" when low, else "Battery 64%".
pub fn battery_line(battery: i32, charging: bool) -> String {
    let more = match (charging, battery_low(battery, charging)) {
        (true, _) => ", charging",
        (_, true) => ", not charging",
        _ => "",
    };
    format!("Battery {battery}%{more}")
}

/// The one spelling of Wi-Fi in what people read, with a plain hyphen so it copies and searches
/// like the "Wi-Fi" people type and phones send.
pub const WIFI: &str = "Wi-Fi";

/// Why a relayed Tailscale route is the slower one: the tooltip on its status line.
pub const SLOWER_ROUTE_TIP: &str = "Tailscale can't reach the phone directly, so it goes through a relay server and the phone screen may lag. On the same Wi-Fi it's faster.";

/// How the session runs, short.
pub fn route_short(path: Option<PathKind>, relayed: bool) -> &'static str {
    match path {
        Some(PathKind::Usb) => "USB cable",
        Some(PathKind::Tailscale) if relayed => "Tailscale (slower route)",
        Some(PathKind::Tailscale) => "Tailscale",
        Some(PathKind::Lan) => "Same Wi-Fi",
        Some(PathKind::Relay) => "Relay",
        None => "Connected",
    }
}

/// How the session runs, as a sentence start.
pub fn route_long(path: Option<PathKind>, relayed: bool) -> &'static str {
    match path {
        Some(PathKind::Usb) => "Connected by USB cable",
        Some(PathKind::Tailscale) if relayed => "Connected over Tailscale (slower route)",
        Some(PathKind::Tailscale) => "Connected over Tailscale",
        Some(PathKind::Lan) => "Connected on the same Wi-Fi",
        Some(PathKind::Relay) => "Connected over the relay",
        None => "Connected",
    }
}

/// The phone in the title bar: "Nord 6 · Wi-Fi · 82%", "Nord 6 · away". `profile` only when it has more than the one.
pub fn phone_pill_text(
    name: &str,
    connected: bool,
    path: Option<PathKind>,
    device: Option<&DeviceStatus>,
    profile: Option<&str>,
) -> String {
    let mut parts = vec![name.to_owned()];
    if connected {
        let route = path.map(|path| match path {
            PathKind::Usb => "USB",
            PathKind::Tailscale => "Tailscale",
            PathKind::Lan => WIFI,
            PathKind::Relay => "Relay",
        });
        parts.extend(route.map(str::to_owned));
        parts.extend(device.and_then(|d| Some(format!("{}%{}", d.battery?, if d.charging { " charging" } else { "" }))));
    } else {
        parts.push("away".into());
    }
    parts.extend(profile.filter(|p| !p.is_empty()).map(str::to_owned));
    parts.join(" · ")
}

/// What a screen reader says as the call card opens: "Incoming call from Sam".
pub fn incoming_call_label(name: Option<&str>, number: Option<&str>) -> String {
    let who = [name, number].into_iter().flatten().find(|who| !who.is_empty()).unwrap_or("an unknown number");
    format!("Incoming call from {who}")
}

#[derive(Clone, Debug, Default)]
pub struct StatusInput {
    pub connected: bool,
    pub path: Option<PathKind>,
    pub relayed: bool,
    /// The phone screen window shows the phone now.
    pub sharing: bool,
    /// Rows in Needs you.
    pub needs: usize,
    /// Deep mode runs until then.
    pub deep_until: Option<Millis>,
    pub last_seen: Option<Millis>,
    /// While away: when the next dial is due; `None` while one is under way.
    pub next_try: Option<Millis>,
    pub now: Millis,
}

/// How long until the next dial: "8 s", or "3 min" from 90 s on, as waits run to 15 minutes.
pub fn retry_wait(ms: Millis) -> String {
    let seconds = (ms + 999).div_euclid(1000).max(1);
    if seconds < 90 { format!("{seconds} s") } else { format!("{} min", (seconds + 59) / 60) }
}

/// In how many ms a line about the phone has to be redrawn. While it counts down to the next try that is a
/// second, or from 90 s up when [`retry_wait`] says a minute less. Else it is a minute while away ("since"
/// times move by the minute), and `when_connected` otherwise.
pub fn away_tick(away: bool, next_try: Option<Millis>, now: Millis, when_connected: Option<Millis>) -> Option<Millis> {
    if !away {
        return when_connected;
    }
    let Some(left) = next_try.map(|at| at - now).filter(|&left| left > 0) else { return Some(60_000) };
    let minutes = (left + 59_999) / 60_000;
    Some(if left <= 89_000 { 1000 } else { left - ((minutes - 1) * 60_000).max(89_000) })
}

/// The phone card's top line. `clock` writes a time as the person reads it, "4:12 PM".
pub fn phone_status_line(s: &StatusInput, clock: impl Fn(Millis) -> String) -> String {
    if !s.connected {
        let since = match s.last_seen.filter(|&at| at != 0) {
            Some(at) => format!("Away since {}", clock(at)),
            None => "Away".into(),
        };
        return match s.next_try.filter(|&at| at > s.now) {
            Some(at) => format!("{since} · trying again in {}", retry_wait(at - s.now)),
            None => format!("{since} · trying now"),
        };
    }
    if s.sharing {
        return format!("Showing the phone screen · {}", route_short(s.path, s.relayed));
    }
    let head = route_long(s.path, s.relayed);
    match (s.needs, s.deep_until.filter(|&at| at != 0)) {
        (0, Some(until)) => format!("{head} · deep mode until {}", clock(until)),
        (0, None) => head.into(),
        (1, _) => format!("{head} · 1 thing needs you"),
        (needs, _) => format!("{head} · {needs} things need you"),
    }
}

/// Apps that show texts as notifications. Texts stay off Home (mostly carriers and banks); the Messages page has them.
pub const TEXT_APPS: &[&str] =
    &["com.google.android.apps.messaging", "com.android.mms", "com.android.messaging", "com.samsung.android.messaging", "com.oneplus.mms"];

/// One app's notifications, as Home shows them: the newest on top, how many in all.
#[derive(Clone, Debug, PartialEq)]
pub struct NotifGroup<'a> {
    pub pkg: &'a str,
    pub app_name: &'a str,
    pub count: usize,
    pub newest: &'a Notif,
    /// The newest one that takes a reply, if any.
    pub reply_to: Option<&'a Notif>,
    pub time: Millis,
}

/// Silent ones (ongoing, low priority) and the ones the phone's Do not disturb held stay on the Notifications page only.
fn on_home(n: &Notif, hide: &[&str]) -> bool {
    !n.silent && n.dnd_silenced != Some(true) && !hide.contains(&n.pkg.as_str())
}

/// Notifications grouped by app, newest group first. `hide` leaves out apps shown some other way.
pub fn notif_groups<'a>(items: impl IntoIterator<Item = &'a Notif>, hide: &[&str]) -> Vec<NotifGroup<'a>> {
    let mut items: Vec<&Notif> = items.into_iter().filter(|n| on_home(n, hide)).collect();
    // Stable, so notifications of the same moment keep the phone's order.
    items.sort_by_key(|n| std::cmp::Reverse(n.time));
    let mut groups: Vec<NotifGroup<'a>> = Vec::new();
    for n in items {
        match groups.iter_mut().find(|group| group.pkg == n.pkg) {
            Some(group) => {
                group.count += 1;
                group.reply_to = group.reply_to.or(n.can_reply.then_some(n));
            }
            None => groups.push(NotifGroup {
                pkg: &n.pkg,
                app_name: if n.app_name.is_empty() { &n.pkg } else { &n.app_name },
                count: 1,
                newest: n,
                reply_to: n.can_reply.then_some(n),
                time: n.time,
            }),
        }
    }
    groups
}

/// One line under a notification group: its newest title and text, or the last message of a conversation.
pub fn notif_preview(n: &Notif) -> (&str, &str) {
    match n.messages.as_ref().and_then(|messages| messages.last()) {
        Some(last) => (if n.title.is_empty() { &last.sender } else { &n.title }, &last.text),
        None => (&n.title, &n.text),
    }
}

/// "7 new notifications", "1 new notification".
pub fn new_notifs_line(count: usize) -> String {
    if count == 1 { "1 new notification".into() } else { format!("{count} new notifications") }
}

/// A code is worth showing for this long after it came.
pub const CODE_FRESH_MS: Millis = 10 * 60_000;

/// Rows in Needs you: a call, a code, each failed send, the notifications. Texts are not among them.
pub fn needs_rows(call: bool, code: bool, failed_sends: usize, notif_groups: usize) -> usize {
    usize::from(call) + usize::from(code) + failed_sends + usize::from(notif_groups > 0)
}

/// How tightly Home packs its cards: roomy as designed, short with slimmer rows, tiny with the least.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum HomeDensity {
    Roomy,
    Short,
    Tiny,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct HomeLayout {
    /// One stack, Needs you beside Focus, or Needs you, Focus and Send and do side by side.
    pub columns: u8,
    pub density: HomeDensity,
}

/// Widths of Home's content (inside its side padding) from which it splits into more columns.
pub const HOME_TWO_COLUMNS: f32 = 640.0;
pub const HOME_THREE_COLUMNS: f32 = 1180.0;
/// Heights of Home's own box (the window under the title bar) under which it packs tighter.
pub const HOME_SHORT: f32 = 780.0;
pub const HOME_TINY: f32 = 600.0;

/// How Home lays itself out in its box so it fits without scrolling: wide windows put each part
/// in its own column, narrow ones stack two, short ones slim the cards down.
pub fn home_layout(width: f32, height: f32) -> HomeLayout {
    let columns = match width {
        w if w >= HOME_THREE_COLUMNS => 3,
        w if w >= HOME_TWO_COLUMNS => 2,
        _ => 1,
    };
    let density = match height {
        h if h < HOME_TINY => HomeDensity::Tiny,
        h if h < HOME_SHORT => HomeDensity::Short,
        _ => HomeDensity::Roomy,
    };
    HomeLayout { columns, density }
}

/// The first letter of a name for a round badge, or # for a number.
pub fn initial_of(name: &str) -> String {
    name.chars().find(|&c| is_letter(c)).map_or_else(|| "#".into(), |c| c.to_uppercase().collect())
}

/// The lengths deep mode starts with, in minutes.
pub const DEEP_LENGTHS: [u32; 3] = [25, 50, 90];

fn deep_lengths_ms() -> impl Iterator<Item = Millis> {
    DEEP_LENGTHS.iter().map(|&minutes| Millis::from(minutes) * 60_000)
}

/// How long a deep session runs in all, for its progress bar: the phone sends only its end, so the
/// shortest usual length that still holds what is left stands in; a longer one is taken as it is.
pub fn deep_span_ms(left_ms: Millis) -> Millis {
    let left = left_ms.max(0);
    deep_lengths_ms().find(|&length| length >= left).unwrap_or(left)
}

/// What stays readable here while the phone is away; texts only from a phone that shares them: its
/// last hello listed them, or none came yet this run and its build isn't known to leave them out.
pub fn away_keeps_line(features: &[Feature], unshared: &[Unshared]) -> &'static str {
    if !unshared.contains(&Unshared::Texts) && (features.is_empty() || features.contains(&Feature::Sms)) {
        "Your last texts, calls, photos and lists stay readable."
    } else {
        "Your last calls, photos and lists stay readable."
    }
}

/// How many notifications came in since `since`, counted as Home counts them. Only ones posted after the phone went away count.
pub fn arrived_since<'a>(items: impl IntoIterator<Item = &'a Notif>, since: Millis, hide: &[&str]) -> usize {
    items.into_iter().filter(|n| n.time >= since && on_home(n, hide)).count()
}

/// "Welcome back. 3 things came in while Pixel 9 was away."; `None` when nothing did.
pub fn welcome_line(count: usize, name: &str) -> Option<String> {
    let things = match count {
        0 => return None,
        1 => "1 thing".into(),
        _ => format!("{count} things"),
    };
    Some(format!("Welcome back. {things} came in while {name} was away."))
}

/// A deep mode session seen running, on this computer's clock.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct DeepSeen {
    /// `None` when it can't be known.
    pub started_at: Option<Millis>,
    pub ends_at: Option<Millis>,
    /// What the phone said, on its own clock, which tells one session from the next.
    pub sent_start: Option<Millis>,
    pub sent_end: Option<Millis>,
}

/// A session that ended longer ago than this (the phone was away) is not marked.
pub const DEEP_DONE_FRESH_MS: Millis = 2 * 60_000;

/// Follows the phone's deep mode from one state to the next and notices the moment a session ends,
/// on either device.
///
/// The phone's clock may differ from this one's, so only spans are taken from it (its planned
/// length, end minus start) and every moment is on this computer's clock. A session seen starting
/// here (`watched`, the state before was known) began now; one found running on connect began as
/// far back as the phone's `started_at` says, held within its planned length. An older phone sends
/// no `started_at`, so a session of its found running has no known start and gets no line. It ends
/// at the earlier of now and its planned end.
pub fn follow_deep(seen: Option<DeepSeen>, state: Option<&DeepState>, now: Millis, watched: bool) -> (Option<DeepSeen>, Option<DeepDone>) {
    let Some(state) = state.filter(|state| state.active) else {
        return (None, seen.and_then(|seen| finished(seen, now)));
    };
    let sent_end = state.ends_at;
    let sent_start = state.started_at.filter(|&start| sent_end.is_none_or(|end| start <= end));
    let planned = sent_start.zip(sent_end).map(|(start, end)| end - start);
    let same = seen.filter(|seen| match (sent_start, seen.sent_start) {
        (Some(start), Some(before)) => start == before,
        _ => sent_end == seen.sent_end,
    });
    if let Some(seen) = same {
        // Same session; a newer phone's end may have moved.
        let ends_at = seen.started_at.zip(planned).map(|(start, planned)| start + planned).or(seen.ends_at);
        return (Some(DeepSeen { started_at: seen.started_at, ends_at, sent_start, sent_end }), None);
    }
    let started_at =
        if watched { Some(now) } else { sent_start.map(|start| now - (now - start).max(0).min(planned.unwrap_or(Millis::MAX))) };
    let ends_at = started_at.and_then(|start| planned.or_else(|| sent_end.map(|end| usual_length(end - now))).map(|length| start + length));
    (Some(DeepSeen { started_at, ends_at, sent_start, sent_end }), None)
}

fn finished(seen: DeepSeen, now: Millis) -> Option<DeepDone> {
    let end = seen.ends_at.map_or(now, |end| end.min(now));
    let minutes = round_div(end - seen.started_at?, 60_000);
    (minutes >= 1 && now - end <= DEEP_DONE_FRESH_MS).then_some(DeepDone { minutes: minutes as u32, at: now })
}

/// An older phone's session seen starting here: how long it runs, from what its end says is left. A
/// usual length within a couple of minutes of that is taken (the two clocks may differ a little).
fn usual_length(left_ms: Millis) -> Millis {
    let left = left_ms.max(0);
    deep_lengths_ms().find(|length| (length - left).abs() <= DEEP_DONE_FRESH_MS).unwrap_or(left)
}

/// "50 min of deep work.", as the phone says it when a session is saved.
pub fn deep_done_line(minutes: u32) -> String {
    format!("{minutes} min of deep work.")
}

#[cfg(test)]
mod tests {
    use calm_types::protocol::NotifMessage;

    use super::*;
    use crate::testing::notif;

    const MIN: Millis = 60_000;

    #[test]
    fn the_battery_says_charging_or_not_charging_only_when_low() {
        assert_eq!(battery_line(82, true), "Battery 82%, charging");
        assert_eq!(battery_line(5, true), "Battery 5%, charging");
        assert_eq!(battery_line(20, false), "Battery 20%, not charging");
        assert_eq!(battery_line(21, false), "Battery 21%");
    }

    #[test]
    fn the_status_line() {
        let clock = |at: Millis| format!("@{at}");
        let on = StatusInput { connected: true, path: Some(PathKind::Lan), now: 1_000_000, ..Default::default() };
        let away = StatusInput { connected: false, last_seen: Some(500), ..on.clone() };
        let tailscale = StatusInput { path: Some(PathKind::Tailscale), ..on.clone() };
        let cases = [
            (on.clone(), "Connected on the same Wi-Fi"),
            (StatusInput { relayed: true, ..tailscale.clone() }, "Connected over Tailscale (slower route)"),
            (tailscale, "Connected over Tailscale"),
            (StatusInput { path: Some(PathKind::Usb), ..on.clone() }, "Connected by USB cable"),
            (StatusInput { path: None, ..on.clone() }, "Connected"),
            // What needs you comes before deep mode, and the phone screen before both.
            (StatusInput { needs: 5, deep_until: Some(9), ..on.clone() }, "Connected on the same Wi-Fi · 5 things need you"),
            (StatusInput { needs: 1, ..on.clone() }, "Connected on the same Wi-Fi · 1 thing needs you"),
            (StatusInput { deep_until: Some(9), ..on.clone() }, "Connected on the same Wi-Fi · deep mode until @9"),
            (StatusInput { sharing: true, needs: 3, ..on }, "Showing the phone screen · Same Wi-Fi"),
            (StatusInput { next_try: Some(1_007_200), ..away.clone() }, "Away since @500 · trying again in 8 s"),
            (StatusInput { next_try: Some(1_150_000), ..away.clone() }, "Away since @500 · trying again in 3 min"),
            (away.clone(), "Away since @500 · trying now"),
            (StatusInput { last_seen: None, next_try: Some(999_999), ..away }, "Away · trying now"),
        ];
        for (input, want) in cases {
            assert_eq!(phone_status_line(&input, clock), want);
        }
    }

    #[test]
    fn the_title_bar_pill() {
        let device = DeviceStatus {
            battery: Some(82),
            charging: true,
            ringer: calm_types::protocol::Ringer::Normal,
            dnd: false,
            dnd_sync: None,
            dnd_show: None,
        };
        assert_eq!(
            phone_pill_text("Nord 6", true, Some(PathKind::Lan), Some(&device), Some("Work")),
            "Nord 6 · Wi-Fi · 82% charging · Work"
        );
        assert_eq!(phone_pill_text("Nord 6", false, None, Some(&device), None), "Nord 6 · away");
    }

    #[test]
    fn one_group_per_app_newest_first() {
        let mail = |title: &str, time| Notif { pkg: "mail".into(), title: title.into(), time, ..notif() };
        let items = [
            mail("Old", 1),
            Notif { pkg: "cal".into(), app_name: String::new(), title: "Standup".into(), time: 5, ..notif() },
            mail("Invoice", 3),
        ];
        let groups = notif_groups(&items, &[]);
        let seen: Vec<_> = groups.iter().map(|g| (g.pkg, g.app_name, g.count, g.newest.title.as_str())).collect();
        assert_eq!(seen, [("cal", "cal", 1, "Standup"), ("mail", "App", 2, "Invoice")]);
    }

    #[test]
    fn silent_ones_ones_dnd_held_and_texts_stay_off_home() {
        let of = |pkg: &str| Notif { pkg: pkg.into(), ..notif() };
        let items = [
            Notif { silent: true, ..of("a") },
            Notif { dnd_silenced: Some(true), ..of("b") },
            of("com.google.android.apps.messaging"),
            of("c"),
        ];
        assert_eq!(notif_groups(&items, TEXT_APPS).iter().map(|g| g.pkg).collect::<Vec<_>>(), ["c"]);
    }

    #[test]
    fn a_reply_goes_to_the_newest_one_that_takes_it() {
        let of = |key: &str, can_reply, time| Notif { key: key.into(), can_reply, time, ..notif() };
        let items = [of("old", true, 1), of("new", true, 2), of("top", false, 3)];
        let groups = notif_groups(&items, &[]);
        assert_eq!((groups[0].newest.key.as_str(), groups[0].reply_to.map(|n| n.key.as_str())), ("top", Some("new")));
    }

    #[test]
    fn a_conversation_previews_its_last_message() {
        let message = |text: &str| NotifMessage { sender: "Dev".into(), text: text.into(), time: 1, me: None, avatar: None, picture: None };
        let talk = Notif { title: String::new(), messages: Some(vec![message("hi"), message("Still on for 6?")]), ..notif() };
        assert_eq!(notif_preview(&talk), ("Dev", "Still on for 6?"));
        assert_eq!(notif_preview(&notif()), ("Title", "Text"));
    }

    #[test]
    fn a_badge_letter_or_a_hash_for_a_number() {
        for (name, want) in [("riya", "R"), ("+91 98000", "#"), ("  émile", "É"), ("आशा", "आ")] {
            assert_eq!(initial_of(name), want);
        }
    }

    #[test]
    fn needs_you_counts_rows() {
        assert_eq!(needs_rows(true, true, 1, 3), 4);
        assert_eq!(needs_rows(false, false, 0, 0), 0);
        assert_eq!(needs_rows(false, false, 2, 0), 2);
    }

    #[test]
    fn home_fits_its_window() {
        use HomeDensity::*;
        // Home's box is the window under the 52 px title bar, less 2 x 24 px of side padding.
        let windows = [
            (1866, 1000, 3, Roomy),
            (1440, 900, 3, Roomy),
            (1280, 720, 3, Short),
            (1024, 640, 2, Tiny),
            (800, 600, 2, Tiny),
            (600, 1000, 1, Roomy),
        ];
        for (width, height, columns, density) in windows {
            assert_eq!(home_layout((width - 48) as f32, (height - 52) as f32), HomeLayout { columns, density }, "{width}x{height}");
        }
        // The edges belong to the bigger layout.
        assert_eq!(home_layout(HOME_THREE_COLUMNS, HOME_SHORT), HomeLayout { columns: 3, density: Roomy });
        assert_eq!(home_layout(HOME_TWO_COLUMNS, HOME_TINY), HomeLayout { columns: 2, density: Short });
    }

    #[test]
    fn deep_mode_takes_the_shortest_usual_length_that_holds_what_is_left() {
        for (left, span) in [(18, 25), (40, 50), (80, 90), (120, 120), (-5, 25)] {
            assert_eq!(deep_span_ms(left * MIN), span * MIN);
        }
    }

    const T0: Millis = 1_800_000_000_000;

    fn deep(started_at: Option<Millis>, ends_at: Millis) -> DeepState {
        DeepState { active: true, goal: None, ends_at: Some(ends_at), started_at }
    }
    fn start(state: &DeepState, now: Millis, watched: bool) -> Option<DeepSeen> {
        follow_deep(None, Some(state), now, watched).0
    }
    fn done(seen: Option<DeepSeen>, now: Millis) -> Option<u32> {
        let over = DeepState { active: false, goal: None, ends_at: None, started_at: None };
        let (after, done) = follow_deep(seen, Some(&over), now, true);
        assert_eq!(after, None);
        done.map(|done| done.minutes)
    }

    #[test]
    fn a_finished_session_counts_its_minutes_to_its_planned_end() {
        let seen = start(&deep(Some(T0), T0 + 50 * MIN), T0, true);
        assert_eq!(done(seen, T0 + 32 * MIN), Some(32));
        assert_eq!(done(seen, T0 + 50 * MIN + 20_000), Some(50));
        // Ended long ago, under a minute, or never seen.
        assert_eq!(done(seen, T0 + 60 * MIN), None);
        assert_eq!(done(seen, T0 + 20_000), None);
        assert_eq!(follow_deep(None, None, T0, true), (None, None));
    }

    #[test]
    fn an_older_phone_without_a_start() {
        // Seen starting here: it began then.
        let state = deep(None, T0 + 50 * MIN);
        let (later, _) = follow_deep(start(&state, T0, true), Some(&state), T0 + 40 * MIN, true);
        assert_eq!(done(later, T0 + 45 * MIN), Some(45));
        // Found running on connect: its start can't be known, so no line.
        for at in [1, 25, 30] {
            let seen = start(&state, T0 + at * MIN, false);
            assert_eq!(seen.unwrap().started_at, None);
            assert_eq!(done(seen, T0 + 40 * MIN), None);
        }
        // Its clock runs 1.5 min ahead: the usual length stands.
        let seen = start(&deep(None, T0 + 51 * MIN + 30_000), T0, true);
        assert_eq!(seen.unwrap().ends_at, Some(T0 + 50 * MIN));
    }

    #[test]
    fn minutes_run_on_this_computers_clock() {
        let ahead = T0 + 7 * MIN;
        let state = deep(Some(ahead), ahead + 50 * MIN);
        let seen = start(&state, T0, true);
        assert_eq!((seen.unwrap().started_at, seen.unwrap().ends_at), (Some(T0), Some(T0 + 50 * MIN)));
        let (again, _) = follow_deep(seen, Some(&state), T0 + 10 * MIN, true);
        assert_eq!(done(again, T0 + 32 * MIN), Some(32));
        // Found running on connect: the phone's own start, held within its planned length.
        assert_eq!(done(start(&deep(Some(T0), T0 + 50 * MIN), T0 + 30 * MIN, false), T0 + 40 * MIN), Some(40));
        let behind = T0 - 180 * MIN;
        let seen = start(&deep(Some(behind), behind + 25 * MIN), T0 + 10 * MIN, false);
        assert_eq!(seen.unwrap().started_at, Some(T0 - 15 * MIN));
        assert_eq!(done(seen, T0 + 10 * MIN), Some(25));
    }

    #[test]
    fn a_newer_phone_moves_the_end_of_the_same_session() {
        let seen = start(&deep(Some(T0), T0 + 25 * MIN), T0, true);
        let (longer, _) = follow_deep(seen, Some(&deep(Some(T0), T0 + 50 * MIN)), T0 + 20 * MIN, true);
        assert_eq!(done(longer, T0 + 50 * MIN), Some(50));
    }

    #[test]
    fn the_line_redraws_each_second_only_while_it_counts_seconds() {
        let now = T0;
        assert_eq!(away_tick(true, Some(now + 5000), now, None), Some(1000));
        assert_eq!(away_tick(true, Some(now), now, None), Some(60_000));
        assert_eq!(away_tick(true, None, now, None), Some(60_000));
        assert_eq!(away_tick(false, Some(now + 5000), now, None), None);
        assert_eq!(away_tick(false, Some(now + 5000), now, Some(60_000)), Some(60_000));
        // From 90 s up it sleeps for as long as the words stand, and no longer.
        for left in (89_001..=900_000).step_by(499).chain([120_000, 120_001, 900_000]) {
            let tick = away_tick(true, Some(now + left), now, None).unwrap();
            assert!((1..=60_000).contains(&tick), "{left}: {tick}");
            assert_eq!(retry_wait(left - tick + 1), retry_wait(left), "{left}");
            assert_ne!(retry_wait(left - tick), retry_wait(left), "{left}");
        }
    }

    #[test]
    fn texts_stay_readable_only_from_a_phone_that_shares_them() {
        let with = "Your last texts, calls, photos and lists stay readable.";
        let without = "Your last calls, photos and lists stay readable.";
        let cases: [(&[Feature], &[Unshared], &str); 5] = [
            (&[Feature::Sms, Feature::Calls], &[], with),
            (&[Feature::Calls], &[], without),
            // No hello yet this run: the build decides.
            (&[], &[], with),
            (&[], &[Unshared::Texts, Unshared::Calllog], without),
            (&[Feature::Sms], &[Unshared::Texts], without),
        ];
        for (features, unshared, want) in cases {
            assert_eq!(away_keeps_line(features, unshared), want);
        }
    }

    #[test]
    fn welcome_back_counts_what_came_in_as_home_shows_it() {
        let at = |time| Notif { time, ..notif() };
        let items = [
            at(50),
            at(150),
            Notif { silent: true, ..at(160) },
            Notif { dnd_silenced: Some(true), ..at(170) },
            Notif { pkg: "com.google.android.apps.messaging".into(), ..at(180) },
            at(190),
        ];
        assert_eq!(arrived_since(&items, 100, TEXT_APPS), 2);
        assert_eq!(welcome_line(0, "Nord"), None);
        assert_eq!(welcome_line(1, "Nord").unwrap(), "Welcome back. 1 thing came in while Nord was away.");
        assert_eq!(welcome_line(3, "Nord").unwrap(), "Welcome back. 3 things came in while Nord was away.");
    }
}
