//! A short note in the mirror that points to the phone's Developer options switch that stops
//! notifications blacking out the share.
//!
//! From Android 15 a phone blacks out the whole capture while a notification shows, unless Disable
//! screen share protections is on. Newer phones say in their share reply whether it is on
//! (`mirror.protection`); for the rest the note waits until the picture first goes fully black
//! while a good one is kept.

use calm_types::protocol::Protection;

/// What is known of the phone's protection.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum PhoneProtection {
    On,
    Off,
    /// It could not read the setting.
    Unknown,
    /// It lists the feature and says nothing: below Android 15, where there is no such protection.
    None,
    /// It doesn't list the feature.
    Old,
}

pub const PROTECTION_TITLE: &str = "Notifications black out the mirror";
pub const PROTECTION_LINE: &str = "Turn on Disable screen share protections in the phone's Developer options to see them here.";

/// What a share reply says, from its field and whether the phone `listed` the feature. A taken-back
/// share that says nothing keeps what was known before (`was`), as the phone is the same.
pub fn phone_protection(field: Option<Protection>, listed: bool, was: Option<PhoneProtection>) -> PhoneProtection {
    match field {
        Some(Protection::On) => PhoneProtection::On,
        Some(Protection::Off) => PhoneProtection::Off,
        Some(Protection::Unknown) => PhoneProtection::Unknown,
        None => was.unwrap_or(if listed { PhoneProtection::None } else { PhoneProtection::Old }),
    }
}

#[derive(Clone, Copy, Debug)]
pub struct HintInput {
    pub phone: PhoneProtection,
    /// The kept picture has stood in for a black one at least once in this share.
    pub held_once: bool,
    /// Closed with Got it in this share.
    pub closed: bool,
    /// Don't show again, kept on this computer.
    pub never_again: bool,
}

/// Whether the note is wanted: at once for a phone that says the protection is on, and for one that
/// can't tell or doesn't say only once the picture has gone black while a good one was kept. Never
/// for a phone with the protection off or without it, and never once closed or turned off.
pub fn wants_hint(input: &HintInput) -> bool {
    if input.closed || input.never_again {
        return false;
    }
    match input.phone {
        PhoneProtection::On => true,
        PhoneProtection::Unknown | PhoneProtection::Old => input.held_once,
        PhoneProtection::Off | PhoneProtection::None => false,
    }
}

/// The note over one share: it shows at most once. Make a new one for each share.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum ProtectionHint {
    #[default]
    Waiting,
    Shown,
    Over,
}

impl ProtectionHint {
    /// Whether the note shows now. The same answer for the same input, so it may run on each frame.
    ///
    /// While `visible` is false (no live picture, or a note covers the screen) it waits; once it has
    /// shown and is no longer wanted, it is gone for the rest of the share.
    pub fn next(&mut self, input: &HintInput, visible: bool) -> bool {
        let want = wants_hint(input);
        *self = match *self {
            Self::Waiting if want && visible => Self::Shown,
            Self::Shown if !want => Self::Over,
            same => same,
        };
        *self == Self::Shown && visible
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use PhoneProtection as P;

    fn input(phone: P, held_once: bool) -> HintInput {
        HintInput { phone, held_once, closed: false, never_again: false }
    }

    #[test]
    fn what_the_phone_says() {
        let cases = [
            (Some(Protection::On), true, None, P::On),
            (Some(Protection::Unknown), true, None, P::Unknown),
            (None, true, None, P::None),
            (None, false, None, P::Old),
            // A taken-back share that says nothing keeps what was known, and one that says something wins.
            (None, false, Some(P::On), P::On),
            (Some(Protection::Off), true, Some(P::On), P::Off),
        ];
        for (field, listed, was, want) in cases {
            assert_eq!(phone_protection(field, listed, was), want);
        }
    }

    #[test]
    fn whether_the_note_is_wanted() {
        // Without and with a black picture held.
        for (phone, want) in
            [(P::On, [true, true]), (P::Unknown, [false, true]), (P::Old, [false, true]), (P::Off, [false; 2]), (P::None, [false; 2])]
        {
            assert_eq!([false, true].map(|held| wants_hint(&input(phone, held))), want, "{phone:?}");
            for held in [false, true] {
                assert!(!wants_hint(&HintInput { closed: true, ..input(phone, held) }));
                assert!(!wants_hint(&HintInput { never_again: true, ..input(phone, held) }));
            }
        }
    }

    #[test]
    fn it_waits_for_the_picture_and_hides_under_a_note_without_ending() {
        let on = input(P::On, false);
        let mut hint = ProtectionHint::default();
        let shows = [false, true, true, false, true].map(|visible| hint.next(&on, visible));
        assert_eq!(shows, [false, true, true, false, true]);
    }

    #[test]
    fn once_closed_or_no_longer_wanted_it_is_gone_for_the_share() {
        let on = input(P::On, false);
        for end in [HintInput { closed: true, ..on }, input(P::Off, false)] {
            let mut hint = ProtectionHint::default();
            assert!(hint.next(&on, true));
            assert!(!hint.next(&end, true));
            assert!(!hint.next(&on, true));
        }
    }
}
