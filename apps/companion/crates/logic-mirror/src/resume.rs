//! Taking a screen share back after its connection dropped (`screen.resume`).

use calm_types::Millis;
use calm_types::protocol::Feature;

/// How long a dropped share waits: a little under the phone's 25 s hold, so an ask is never refused
/// for coming late.
const WAIT_MS: Millis = 24_000;

#[derive(Clone, Debug)]
struct Held {
    phone_id: String,
    stream: u32,
    /// `screen.resume` is on its way.
    asking: bool,
    until: Millis,
}

/// What a phone's hello asks of the held share.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Resume {
    /// Nothing waits for this phone, or it is already asked.
    Nothing,
    /// Ask `screen.resume` for this stream.
    Ask(u32),
    /// The phone no longer resumes (its Phone screen switch went off): the window says it ended.
    Over,
}

/// A share whose connection dropped, held while the link dials the phone again. The phone holds it
/// for this computer alone, with nothing captured or sent meanwhile.
#[derive(Clone, Debug, Default)]
pub struct MirrorResume {
    held: Option<Held>,
}

impl MirrorResume {
    /// The session carrying the share on `stream` closed. True when the share now waits to be taken
    /// back; false when it ends, as the phone can't resume.
    pub fn dropped(&mut self, phone_id: &str, stream: u32, features: &[Feature], now: Millis) -> bool {
        let resumes = features.contains(&Feature::ScreenResume);
        self.held = resumes.then(|| Held { phone_id: phone_id.to_owned(), stream, asking: false, until: now + WAIT_MS });
        resumes
    }

    /// `phone_id` said hello on a new session. A share is asked for once until [`Self::retry`].
    pub fn hello(&mut self, phone_id: &str, features: &[Feature]) -> Resume {
        let Some(held) = self.held.as_mut().filter(|h| h.phone_id == phone_id && !h.asking) else { return Resume::Nothing };
        if !features.contains(&Feature::ScreenResume) {
            self.held = None;
            return Resume::Over;
        }
        held.asking = true;
        Resume::Ask(held.stream)
    }

    /// The new session dropped too before the phone answered: the next hello asks again.
    pub fn retry(&mut self) {
        if let Some(held) = &mut self.held {
            held.asking = false;
        }
    }

    /// The share came back, the phone said no, or the window closed.
    pub fn cancel(&mut self) {
        self.held = None;
    }

    /// When to call [`Self::expired`]; `None` when no share waits.
    pub fn due(&self) -> Option<Millis> {
        self.held.as_ref().map(|h| h.until)
    }

    /// True, once, when the share did not come back in time: the window says it ended.
    pub fn expired(&mut self, now: Millis) -> bool {
        self.held.take_if(|h| now >= h.until).is_some()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const RESUMES: &[Feature] = &[Feature::Screen, Feature::ScreenResume];

    #[test]
    fn only_a_phone_that_resumes_has_its_share_held() {
        let mut resume = MirrorResume::default();
        assert!(!resume.dropped("abc", 2, &[Feature::Screen], 0));
        assert_eq!(resume.due(), None);
        assert!(resume.dropped("abc", 2, RESUMES, 100));
        assert_eq!(resume.due(), Some(24_100));
    }

    #[test]
    fn the_same_phone_is_asked_once_for_the_stream_it_had() {
        let mut resume = MirrorResume::default();
        resume.dropped("abc", 4, RESUMES, 0);
        assert_eq!(resume.hello("other", RESUMES), Resume::Nothing);
        assert_eq!(resume.hello("abc", RESUMES), Resume::Ask(4));
        assert_eq!(resume.hello("abc", RESUMES), Resume::Nothing);
        resume.retry();
        assert_eq!(resume.hello("abc", RESUMES), Resume::Ask(4));
        resume.cancel();
        assert_eq!(resume.hello("abc", RESUMES), Resume::Nothing);
    }

    #[test]
    fn a_phone_that_came_back_without_it_ends_the_share() {
        let mut resume = MirrorResume::default();
        resume.dropped("abc", 4, RESUMES, 0);
        assert_eq!(resume.hello("abc", &[Feature::Files]), Resume::Over);
        assert_eq!(resume.due(), None);
    }

    #[test]
    fn a_share_not_back_in_time_ends_once() {
        let mut resume = MirrorResume::default();
        resume.dropped("abc", 4, RESUMES, 0);
        assert!(!resume.expired(WAIT_MS - 1));
        assert!(resume.expired(WAIT_MS));
        assert!(!resume.expired(WAIT_MS));
        resume.dropped("abc", 6, RESUMES, 0);
        resume.cancel();
        assert!(!resume.expired(WAIT_MS * 2));
    }
}
