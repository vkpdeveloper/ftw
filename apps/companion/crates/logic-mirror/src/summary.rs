//! What the main window shows of the phone screen window: whether it is open, and its control,
//! sound, recording and delay. The host keeps it from what it already sees; only the delay comes from
//! the window, which times clicks.

use calm_types::Millis;
use calm_types::bridge::MirrorSummary;

use crate::util::round;

pub const CLOSED_MIRROR: MirrorSummary = MirrorSummary {
    open: false,
    phone_id: None,
    live: false,
    control: false,
    sound: false,
    sound_choice: false,
    recording_since: None,
    delay_ms: None,
};

#[derive(Clone, Debug, PartialEq)]
pub enum MirrorChange {
    /// The window opened to show this phone's screen.
    Open {
        phone_id: Option<String>,
        sound_choice: bool,
    },
    Closed,
    /// This phone's share started or was taken back, `control` as its reply said.
    Live {
        phone_id: String,
        control: bool,
    },
    /// The picture stopped: the share ended or its connection dropped.
    Stopped,
    Control(bool),
    Sound(bool),
    SoundChoice(bool),
    Recording(Option<Millis>),
    /// The median click to picture time.
    Delay(Option<f64>),
}

/// Applies `change`. True when something changed, so the windows are told.
pub fn apply(summary: &mut MirrorSummary, change: MirrorChange) -> bool {
    let next = after(summary, change);
    let changed = next != *summary;
    *summary = next;
    changed
}

fn after(s: &MirrorSummary, change: MirrorChange) -> MirrorSummary {
    if let MirrorChange::Open { phone_id, sound_choice } = change {
        return MirrorSummary { open: true, phone_id, sound_choice, ..CLOSED_MIRROR };
    }
    if !s.open {
        return CLOSED_MIRROR;
    }
    let s = s.clone();
    match change {
        MirrorChange::Open { .. } | MirrorChange::Closed => CLOSED_MIRROR,
        MirrorChange::Live { phone_id, control } => MirrorSummary { live: true, control, phone_id: Some(phone_id), ..s },
        MirrorChange::Stopped => MirrorSummary { live: false, control: false, sound: false, delay_ms: None, ..s },
        MirrorChange::Control(control) if s.live => MirrorSummary { control, ..s },
        MirrorChange::Sound(sound) => MirrorSummary { sound, ..s },
        MirrorChange::SoundChoice(sound_choice) => MirrorSummary { sound_choice, ..s },
        MirrorChange::Recording(recording_since) => MirrorSummary { recording_since, ..s },
        MirrorChange::Delay(ms) if s.live => MirrorSummary { delay_ms: ms.and_then(clean_delay), ..s },
        MirrorChange::Control(_) | MirrorChange::Delay(_) => s,
    }
}

/// A delay worth showing: a whole number of ms, up to 10 s.
fn clean_delay(ms: f64) -> Option<f64> {
    (0.0..=10_000.0).contains(&ms).then(|| round(ms))
}

/// Whether the phone screen window is this phone's: only its card shows the share and its controls.
pub fn sharing_for(summary: &MirrorSummary, phone_id: Option<&str>) -> bool {
    summary.open && phone_id.is_some() && summary.phone_id.as_deref() == phone_id
}

/// "Delay 46 ms, smooth": a click shows on the phone screen this fast.
pub fn delay_words(ms: f64) -> String {
    let feel = if ms <= 80.0 {
        "smooth"
    } else if ms <= 160.0 {
        "fine"
    } else {
        "slow"
    };
    format!("Delay {ms} ms, {feel}")
}

/// "0:42", "12:05", "1:02:05": how long a recording has run.
pub fn elapsed_words(ms: Millis) -> String {
    let total = ms.max(0) / 1000;
    let (h, m, s) = (total / 3600, total % 3600 / 60, total % 60);
    if h > 0 { format!("{h}:{m:02}:{s:02}") } else { format!("{m}:{s:02}") }
}

/// Lets the newest of many values through at most once a second: the first at once, then the newest
/// one held back at the end of each wait. The window's delay goes through it.
#[derive(Clone, Debug)]
pub struct Latest<T> {
    last: Option<Millis>,
    held: Option<T>,
}

impl<T> Default for Latest<T> {
    fn default() -> Self {
        Self { last: None, held: None }
    }
}

impl<T> Latest<T> {
    /// A new value; it comes back when it may go now.
    pub fn offer(&mut self, value: T, now: Millis) -> Option<T> {
        self.held = Some(value);
        self.take(now)
    }

    /// When to call [`Self::take`]; `None` while nothing is held.
    pub fn due(&self) -> Option<Millis> {
        self.held.as_ref()?;
        self.last.map(|last| last + 1000)
    }

    /// The held value, once its wait is over.
    pub fn take(&mut self, now: Millis) -> Option<T> {
        if self.last.is_some_and(|last| now < last + 1000) {
            return None;
        }
        let value = self.held.take()?;
        self.last = Some(now);
        Some(value)
    }

    /// Drops what is held, as when the window closes.
    pub fn clear(&mut self) {
        self.held = None;
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use MirrorChange::{Closed, Control, Delay, Recording, Sound, SoundChoice, Stopped};

    fn open() -> MirrorChange {
        MirrorChange::Open { phone_id: Some("a".into()), sound_choice: true }
    }

    fn live(phone_id: &str) -> MirrorChange {
        MirrorChange::Live { phone_id: phone_id.into(), control: true }
    }

    fn run(changes: impl IntoIterator<Item = MirrorChange>) -> MirrorSummary {
        changes.into_iter().fold(CLOSED_MIRROR, |mut s, change| {
            apply(&mut s, change);
            s
        })
    }

    #[test]
    fn opens_goes_live_stops_and_closes_clean() {
        let all = [open(), live("a"), Sound(true), Recording(Some(10)), Delay(Some(46.4))];
        let mut s = run(all);
        let full = MirrorSummary {
            open: true,
            phone_id: Some("a".into()),
            live: true,
            control: true,
            sound: true,
            sound_choice: true,
            recording_since: Some(10),
            delay_ms: Some(46.0),
        };
        assert_eq!(s, full);
        // A stopped picture keeps the recording going.
        apply(&mut s, Stopped);
        assert_eq!(s, MirrorSummary { live: false, control: false, sound: false, delay_ms: None, ..full });
        apply(&mut s, Closed);
        assert_eq!(s, CLOSED_MIRROR);
    }

    #[test]
    fn nothing_changes_while_closed_or_when_it_is_the_same() {
        for change in [live("a"), SoundChoice(true), Control(true), Delay(Some(30.0)), Recording(Some(3)), Closed] {
            assert!(!apply(&mut CLOSED_MIRROR.clone(), change));
        }
        let mut s = run([open(), live("a")]);
        for change in [Control(true), live("a"), SoundChoice(true)] {
            assert!(!apply(&mut s, change));
        }
        assert!(apply(&mut s, Control(false)));
    }

    #[test]
    fn the_saved_sound_choice_is_kept_apart_from_what_plays() {
        let s = run([open(), live("a"), Sound(false)]);
        assert!(!s.sound && s.sound_choice);
    }

    #[test]
    fn the_share_belongs_to_the_phone_it_shows() {
        let s = run([open(), live("a")]);
        assert!(sharing_for(&s, Some("a")));
        assert!(!sharing_for(&s, Some("b")) && !sharing_for(&s, None));
        // While it starts it is the phone's it was opened for, then the phone's it went live on.
        assert!(sharing_for(&run([open()]), Some("a")));
        assert!(sharing_for(&run([open(), live("b")]), Some("b")));
        let nobody = MirrorChange::Open { phone_id: None, sound_choice: false };
        assert!(!sharing_for(&run([nobody]), None));
        assert!(!sharing_for(&CLOSED_MIRROR, Some("a")));
    }

    #[test]
    fn only_a_sane_delay_is_kept() {
        assert_eq!([46.6, -1.0, f64::NAN, 20_000.0].map(clean_delay), [Some(47.0), None, None, None]);
    }

    #[test]
    fn words_for_the_chips() {
        assert_eq!(delay_words(46.0), "Delay 46 ms, smooth");
        assert_eq!(delay_words(120.0), "Delay 120 ms, fine");
        assert_eq!(delay_words(300.0), "Delay 300 ms, slow");
        for (ms, words) in
            [(-500, "0:00"), (42_900, "0:42"), (59_999, "0:59"), (60_000, "1:00"), (725_000, "12:05"), (3_725_000, "1:02:05")]
        {
            assert_eq!(elapsed_words(ms), words);
        }
    }

    #[test]
    fn the_first_goes_at_once_then_the_newest_each_second() {
        let mut gate = Latest::default();
        assert_eq!(gate.offer(10, 0), Some(10));
        assert_eq!(gate.due(), None);
        assert_eq!(gate.offer(20, 5), None);
        assert_eq!(gate.offer(30, 10), None);
        assert_eq!(gate.due(), Some(1000));
        assert_eq!((gate.take(999), gate.take(1000), gate.take(2000)), (None, Some(30), None));
        assert_eq!(gate.offer(40, 6000), Some(40));
        gate.offer(50, 6001);
        gate.clear();
        assert_eq!((gate.due(), gate.take(9000)), (None, None));
    }
}
