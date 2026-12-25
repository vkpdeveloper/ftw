//! What covers the phone's picture and why: connecting, hidden by the phone, reconnecting, over.

use calm_types::Millis;
use serde_json::Value;

use crate::picture::PictureState;
use crate::util::{flag, text};

/// The phone's `screen.state`.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct ScreenState<'a> {
    pub shown: bool,
    /// `off`, `app_lock`, `one_app`, or one this computer does not know.
    pub reason: Option<&'a str>,
    /// The phone paused the picture itself, as its screen is off.
    pub paused: bool,
}

impl<'a> ScreenState<'a> {
    /// Reads the message. Only a clear `shown: false` counts as hidden.
    pub fn parse(message: &'a Value) -> Self {
        let shown = flag(message, "shown") != Some(false);
        Self { shown, reason: text(message, "reason"), paused: !shown && flag(message, "paused") == Some(true) }
    }
}

/// The picture over a veil: what kind of stop it is.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum VeilIcon {
    Off,
    Lock,
    Hidden,
    Stopped,
    Reconnecting,
}

/// What the window says over the screen while the phone can't show it.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct VeilNote {
    pub title: &'static str,
    pub line: Option<&'static str>,
    pub icon: VeilIcon,
    /// Covers the picture only while it is black and nothing stands in for it.
    only_black: bool,
}

const fn note(title: &'static str, line: Option<&'static str>, icon: VeilIcon) -> VeilNote {
    VeilNote { title, line, icon, only_black: false }
}

/// What the window says while the share waits for the connection to come back.
pub const RECONNECTING: VeilNote = note("Reconnecting…", Some("The phone's screen will be back in a moment."), VeilIcon::Reconnecting);

/// The phone's own reason to hide its screen, given what the `picture` shows, or `None` while it
/// shows. A reason this computer does not know still gets the plain title.
///
/// `one_app` is meant for a share of one app whose app left the screen, but some phones send it
/// during a share of the entire screen too, as a notification drops down. So it covers the picture
/// only once that is black and no kept picture stands in for it.
pub fn hidden_note(state: ScreenState<'_>, picture: PictureState) -> Option<VeilNote> {
    if state.shown {
        return None;
    }
    const CANT: &str = "This screen can't be shown";
    let found = match state.reason {
        Some("off") => note("The phone's screen is off", Some("Wake it on the phone to see it here."), VeilIcon::Off),
        Some("app_lock") => note(CANT, Some("App lock is open on the phone. Unlock the app there."), VeilIcon::Lock),
        Some("one_app") => {
            let line = "Only one app is being shared. Share the entire screen to see everything.";
            VeilNote { only_black: true, ..note(CANT, Some(line), VeilIcon::Hidden) }
        }
        _ => note(CANT, None, VeilIcon::Hidden),
    };
    (!found.only_black || (picture.black && !picture.held)).then_some(found)
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum EndReason {
    Denied,
    Failed,
    Stopped,
}

/// Where the share is.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum MirrorStage {
    /// Waiting for the phone to say yes.
    Asking,
    Live,
    /// Its connection dropped, and it waits to be taken back ([`crate::resume`]).
    Reconnecting,
    Ended(EndReason),
}

impl MirrorStage {
    /// The button over an ended share, which asks the phone again; the phone asks the person each
    /// time. `None` while the share is not over.
    pub const fn try_again(self) -> Option<&'static str> {
        match self {
            Self::Ended(EndReason::Stopped) => Some("Share again"),
            Self::Ended(_) => Some("Try again"),
            _ => None,
        }
    }
}

/// The button over a screen that is off: it turns the phone's screen on and brings up its own unlock
/// step. The note then says [`UNLOCK_LINE`].
pub const UNLOCK_LABEL: &str = "Unlock";
pub const UNLOCK_LINE: &str = "Unlock turns it on so face unlock can open it, or unlock it on the phone.";

/// Whether the note over the screen offers Unlock. `can_wake`: the phone lists `screenWake`.
pub fn offers_unlock(note: Option<VeilNote>, stage: MirrorStage, can_wake: bool) -> bool {
    can_wake && stage == MirrorStage::Live && note.is_some_and(|n| n.icon == VeilIcon::Off)
}

/// The connecting screen: this over the phone's name (or [`ANY_PHONE`]), and after
/// [`CONNECT_HINT_MS`] of asking, [`CONNECT_HINT`].
pub const CONNECTING_TO: &str = "Connecting to";
pub const ANY_PHONE: &str = "your phone";
pub const CONNECT_HINT: &str = "Allow screen sharing on the phone if it asks.";
pub const CONNECT_HINT_MS: Millis = 3000;

/// What covers the screen.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum MirrorCover {
    /// Until the first picture is drawn. `asking`: the phone has not said yes yet, so the page can
    /// say to allow sharing there.
    Connecting { asking: bool },
    /// The last picture, blurred, under one centred note.
    Note(VeilNote),
}

/// What covers the screen, or `None` while the picture shows. `hidden`: [`hidden_note`]. `pictured`:
/// a picture was drawn.
pub fn mirror_cover(stage: MirrorStage, hidden: Option<VeilNote>, pictured: bool) -> Option<MirrorCover> {
    let ended = |title, line| Some(MirrorCover::Note(note(title, line, VeilIcon::Stopped)));
    match stage {
        MirrorStage::Asking => Some(MirrorCover::Connecting { asking: true }),
        MirrorStage::Live => hidden.map(MirrorCover::Note).or((!pictured).then_some(MirrorCover::Connecting { asking: false })),
        MirrorStage::Reconnecting => Some(MirrorCover::Note(RECONNECTING)),
        MirrorStage::Ended(EndReason::Denied) => {
            ended("Sharing was turned down on the phone", Some("Allow screen sharing on the phone to watch it here."))
        }
        MirrorStage::Ended(EndReason::Failed) => {
            ended("The phone could not share its screen", Some("Make sure CalmOS on the phone is up to date, then try again."))
        }
        MirrorStage::Ended(EndReason::Stopped) => ended("Sharing stopped on the phone", None),
    }
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;

    const CLEAR: PictureState = PictureState { black: false, held: false };
    const BLACK: PictureState = PictureState { black: true, held: false };
    const HELD: PictureState = PictureState { black: true, held: true };

    fn said(message: Value, picture: PictureState) -> Option<VeilNote> {
        hidden_note(ScreenState::parse(&message), picture)
    }

    #[test]
    fn only_a_clear_hidden_state_hides_the_screen() {
        for message in [json!({ "shown": true, "reason": "off" }), json!({}), json!({ "shown": "no" }), json!(null), json!("off")] {
            assert_eq!(said(message, BLACK), None);
        }
        assert!(ScreenState::parse(&json!({ "shown": false, "reason": "off", "paused": true })).paused);
        assert!(!ScreenState::parse(&json!({ "shown": true, "paused": true })).paused);
    }

    #[test]
    fn each_reason_has_its_own_words() {
        for (reason, line, icon) in [
            ("off", Some("Wake it on the phone to see it here."), VeilIcon::Off),
            ("app_lock", Some("App lock is open on the phone. Unlock the app there."), VeilIcon::Lock),
            ("one_app", Some("Only one app is being shared. Share the entire screen to see everything."), VeilIcon::Hidden),
            ("something_new", None, VeilIcon::Hidden),
        ] {
            let note = said(json!({ "shown": false, "reason": reason }), BLACK).unwrap();
            assert_eq!((note.line, note.icon), (line, icon), "{reason}");
        }
        assert_eq!(said(json!({ "shown": false }), CLEAR).unwrap().title, "This screen can't be shown");
    }

    #[test]
    fn one_app_covers_only_a_black_picture_nothing_stands_in_for() {
        let one_app = json!({ "shown": false, "reason": "one_app" });
        assert!(said(one_app.clone(), BLACK).is_some());
        assert_eq!(said(one_app.clone(), CLEAR), None);
        assert_eq!(said(one_app, HELD), None);
        for reason in ["off", "app_lock", "something_new"] {
            for picture in [CLEAR, BLACK, HELD] {
                assert!(said(json!({ "shown": false, "reason": reason }), picture).is_some());
            }
        }
    }

    #[test]
    fn what_covers_the_screen() {
        let off = said(json!({ "shown": false, "reason": "off" }), CLEAR);
        let connecting = |asking| Some(MirrorCover::Connecting { asking });
        assert_eq!(mirror_cover(MirrorStage::Asking, None, false), connecting(true));
        assert_eq!(mirror_cover(MirrorStage::Live, None, false), connecting(false));
        assert_eq!(mirror_cover(MirrorStage::Live, None, true), None);
        // Hidden from the start: the phone's reason, not an endless connecting screen.
        assert_eq!(mirror_cover(MirrorStage::Live, off, false), off.map(MirrorCover::Note));
        // What the phone said before no longer counts while it reconnects, or once it is over.
        assert_eq!(mirror_cover(MirrorStage::Reconnecting, off, true), Some(MirrorCover::Note(RECONNECTING)));
        for (reason, title) in [
            (EndReason::Denied, "Sharing was turned down on the phone"),
            (EndReason::Failed, "The phone could not share its screen"),
            (EndReason::Stopped, "Sharing stopped on the phone"),
        ] {
            let Some(MirrorCover::Note(note)) = mirror_cover(MirrorStage::Ended(reason), off, true) else { panic!("{reason:?}") };
            assert_eq!((note.title, note.icon), (title, VeilIcon::Stopped));
        }
    }

    #[test]
    fn an_ended_share_can_be_asked_for_again() {
        assert_eq!(MirrorStage::Ended(EndReason::Stopped).try_again(), Some("Share again"));
        assert_eq!(MirrorStage::Ended(EndReason::Denied).try_again(), Some("Try again"));
        for stage in [MirrorStage::Asking, MirrorStage::Live, MirrorStage::Reconnecting] {
            assert_eq!(stage.try_again(), None);
        }
    }

    #[test]
    fn unlock_shows_over_a_live_screen_that_is_off() {
        let note = |reason| said(json!({ "shown": false, "reason": reason }), CLEAR);
        assert!(offers_unlock(note("off"), MirrorStage::Live, true));
        assert!(!offers_unlock(note("off"), MirrorStage::Live, false));
        assert!(!offers_unlock(note("app_lock"), MirrorStage::Live, true));
        assert!(!offers_unlock(None, MirrorStage::Live, true));
        assert!(!offers_unlock(note("off"), MirrorStage::Ended(EndReason::Stopped), true));
    }
}
