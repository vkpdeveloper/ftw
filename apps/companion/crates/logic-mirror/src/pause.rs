//! Pausing the phone's screen video while nobody can see it. The phone then stops feeding its
//! encoder, which saves its battery, its heat and the link, and starts again with a key frame when
//! the window shows (`screen.set` `paused`, newer phones).
//!
//! Only the picture pauses. The phone's sound and the cameras run on streams of their own and keep
//! going, and neither keeps the picture going.

use std::collections::HashSet;
use std::hash::Hash;

use calm_types::Millis;

/// Hidden for this long before the phone is asked to pause, so a quick minimize and restore asks
/// nothing. Going on again is asked at once.
pub const PAUSE_AFTER_MS: Millis = 600;

/// Whether the phone should stop sending the picture. `hidden`: the window is minimized, hidden, or
/// fully covered where the system tells. A `recording` needs every frame, out of sight too.
pub const fn should_pause(live: bool, hidden: bool, recording: bool) -> bool {
    live && hidden && !recording
}

/// Whether to ask the phone to keep its screen on while it is controlled (`screen.set` `awake`):
/// when chosen, and not while the picture is paused, since nobody sees the phone from here then.
pub const fn keep_awake(chosen: bool, paused: bool) -> bool {
    chosen && !paused
}

/// Whether the link carrying the share is watched as live (pings every 2 s, dead after 6 s of
/// silence). A live picture sends frames all the time, so silence means the link is gone. A paused
/// one sends none, so it goes back to the usual pings: a still, quiet, paused share never looks
/// dropped, and the phone's radio is not woken for nothing.
///
/// Older phones never say they paused, so their shares stay live. `L` names a session with a phone.
#[derive(Debug)]
pub struct MirrorLiveWatch<L> {
    /// The phone echoed the pause this window asked for.
    window_paused: bool,
    /// The phones that paused for their own reasons, as their screen is off.
    phone_paused: HashSet<L>,
}

impl<L> Default for MirrorLiveWatch<L> {
    fn default() -> Self {
        Self { window_paused: false, phone_paused: HashSet::new() }
    }
}

impl<L: Eq + Hash> MirrorLiveWatch<L> {
    /// A share is asked for on `link` (`screen.start` or `screen.resume`), or the link closed: what an
    /// earlier share said no longer counts.
    pub fn forget(&mut self, link: &L) {
        self.phone_paused.remove(link);
    }

    /// A share's stream was taken: it sends until a pause is asked again.
    pub fn started(&mut self) {
        self.window_paused = false;
    }

    /// The `paused` echo in the phone's reply to `screen.set`, when it has one.
    pub fn echoed(&mut self, paused: Option<bool>) {
        self.window_paused = paused.unwrap_or(self.window_paused);
    }

    /// A `screen.state` from the phone on `link` ([`crate::screenstate::ScreenState::paused`]).
    pub fn screen_state(&mut self, link: L, paused: bool) {
        if paused {
            self.phone_paused.insert(link);
        } else {
            self.phone_paused.remove(&link);
        }
    }

    pub fn is_live(&self, link: &L) -> bool {
        !self.window_paused && !self.phone_paused.contains(link)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_live_share_out_of_sight_pauses_unless_it_is_recorded() {
        assert!(should_pause(true, true, false));
        assert!(!should_pause(true, false, false));
        assert!(!should_pause(false, true, false));
        assert!(!should_pause(true, true, true));
    }

    #[test]
    fn the_phone_may_sleep_while_the_picture_is_paused() {
        assert!(keep_awake(true, false));
        assert!(!keep_awake(true, true) && !keep_awake(false, false));
    }

    #[test]
    fn a_pause_the_phone_echoes_ends_live_watching_until_it_goes_on() {
        let mut watch = MirrorLiveWatch::default();
        watch.started();
        assert!(watch.is_live(&1));
        // An older phone does not echo it.
        watch.echoed(None);
        assert!(watch.is_live(&1));
        watch.echoed(Some(true));
        assert!(!watch.is_live(&1));
        watch.echoed(Some(false));
        assert!(watch.is_live(&1));
    }

    #[test]
    fn a_phone_that_paused_itself_counts_even_before_its_stream_is_taken() {
        let mut watch = MirrorLiveWatch::default();
        watch.forget(&1);
        watch.screen_state(1, true);
        watch.started();
        assert!(!watch.is_live(&1));
        watch.screen_state(1, false);
        assert!(watch.is_live(&1));
    }

    #[test]
    fn a_new_share_forgets_what_the_last_one_said() {
        let mut watch = MirrorLiveWatch::default();
        watch.screen_state(1, true);
        watch.echoed(Some(true));
        watch.started();
        assert!(watch.is_live(&2) && !watch.is_live(&1));
        watch.forget(&1);
        assert!(watch.is_live(&1));
    }
}
