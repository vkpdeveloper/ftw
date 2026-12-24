//! The test switches beside "Low-latency encoder (test)": each off by default, kept with the
//! window's other choices, and offered only for a phone that lists `mirrorTests`. The phone echoes
//! what runs.

use calm_types::bridge::MirrorPrefs;
use calm_types::requests::{ScreenSet, ScreenStart};

use crate::prefs::PrefChange;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum MirrorTest {
    /// The encoder is told 60 frames a second, the rate it really gets, instead of 30.
    FrameRate60,
    /// The phone's link threads run at display priority during the share.
    ThreadBoost,
    /// Android 10+: the share eases off as the phone heats up.
    Thermal,
}

impl MirrorTest {
    pub const ALL: [Self; 3] = [Self::FrameRate60, Self::ThreadBoost, Self::Thermal];

    pub const fn label(self) -> &'static str {
        match self {
            Self::FrameRate60 => "Encoder at 60 frames a second (test)",
            Self::ThreadBoost => "Link threads at display priority (test)",
            Self::Thermal => "Ease off when the phone is hot (test)",
        }
    }

    pub const fn chosen(self, prefs: &MirrorPrefs) -> bool {
        match self {
            Self::FrameRate60 => prefs.frame_rate60,
            Self::ThreadBoost => prefs.thread_boost,
            Self::Thermal => prefs.thermal,
        }
    }

    pub const fn change(self, on: bool) -> PrefChange {
        match self {
            Self::FrameRate60 => PrefChange::FrameRate60(on),
            Self::ThreadBoost => PrefChange::ThreadBoost(on),
            Self::Thermal => PrefChange::Thermal(on),
        }
    }
}

/// What the phone was last asked to run.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct Asked {
    frame_rate60: bool,
    thread_boost: bool,
    thermal: bool,
}

impl Asked {
    pub const fn of(prefs: &MirrorPrefs) -> Self {
        Self { frame_rate60: prefs.frame_rate60, thread_boost: prefs.thread_boost, thermal: prefs.thermal }
    }
}

/// Puts the switches that are on into a `screen.start`; older phones ignore them.
pub fn add_to_start(start: &mut ScreenStart, prefs: &MirrorPrefs) {
    let on = |chosen: bool| chosen.then_some(true);
    start.frame_rate60 = on(prefs.frame_rate60);
    start.thread_boost = on(prefs.thread_boost);
    start.thermal = on(prefs.thermal);
}

/// Puts the switches that changed since `asked` into a `screen.set`. False when none did.
pub fn add_changed(set: &mut ScreenSet, asked: Asked, prefs: &MirrorPrefs) -> bool {
    let changed = |was: bool, now: bool| (was != now).then_some(now);
    set.frame_rate60 = changed(asked.frame_rate60, prefs.frame_rate60);
    set.thread_boost = changed(asked.thread_boost, prefs.thread_boost);
    set.thermal = changed(asked.thermal, prefs.thermal);
    asked != Asked::of(prefs)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::prefs::DEFAULT_PREFS;

    const START: ScreenStart = ScreenStart {
        max_size: None,
        rotate: None,
        bitrate: None,
        start_bitrate: None,
        low_latency: None,
        frame_rate60: None,
        thread_boost: None,
        thermal: None,
    };
    const SET: ScreenSet = ScreenSet {
        max_size: None,
        bitrate: None,
        awake: None,
        low_latency: None,
        interactive: None,
        stats: None,
        paused: None,
        frame_rate60: None,
        thread_boost: None,
        thermal: None,
    };

    #[test]
    fn a_start_carries_only_the_switches_that_are_on() {
        let mut start = START;
        add_to_start(&mut start, &DEFAULT_PREFS);
        assert_eq!(start, START);
        add_to_start(&mut start, &MirrorPrefs { frame_rate60: true, thermal: true, ..DEFAULT_PREFS });
        assert_eq!(start, ScreenStart { frame_rate60: Some(true), thermal: Some(true), ..START });
    }

    #[test]
    fn a_set_carries_only_what_changed() {
        let asked = Asked::of(&DEFAULT_PREFS);
        let mut set = SET;
        assert!(!add_changed(&mut set, asked, &DEFAULT_PREFS));
        assert_eq!(set, SET);
        let boosted = MirrorPrefs { thread_boost: true, ..DEFAULT_PREFS };
        assert!(add_changed(&mut set, asked, &boosted));
        assert_eq!(set, ScreenSet { thread_boost: Some(true), ..SET });
        assert!(add_changed(&mut set, Asked { frame_rate60: true, thread_boost: true, thermal: false }, &boosted));
        assert_eq!(set, ScreenSet { frame_rate60: Some(false), ..SET });
    }
}
