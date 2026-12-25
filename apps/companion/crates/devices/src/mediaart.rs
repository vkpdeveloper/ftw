//! Album art arrives from the phone as base64 in `media.state`. The windows get a short
//! `calmimg://art/<hash>` address in its place, so the picture is not copied into every state the
//! host sends, and load it by that.

use std::collections::VecDeque;
use std::sync::Arc;

use base64::Engine;
use base64::prelude::BASE64_STANDARD;
use sha1::{Digest, Sha1};

const ADDRESS: &str = "calmimg://art/";
/// A window still showing an older snapshot can load the art it names.
const KEEP: usize = 8;

#[derive(Default)]
pub struct MediaArt {
    /// Oldest first.
    kept: VecDeque<(String, Arc<[u8]>)>,
    last: Option<(String, Option<String>)>,
}

impl MediaArt {
    /// The address for the art in a `media.state`.
    pub fn url(&mut self, base64: Option<&str>) -> Option<String> {
        let base64 = base64.filter(|art| !art.is_empty())?;
        if let Some((_, url)) = self.last.as_ref().filter(|(art, _)| art == base64) {
            return url.clone();
        }
        let bytes = BASE64_STANDARD.decode(base64).unwrap_or_default();
        let url = (!bytes.is_empty()).then(|| {
            let id = calm_core::hex::encode(&Sha1::digest(&bytes)[..12]);
            self.kept.retain(|(kept, _)| *kept != id);
            self.kept.push_back((id.clone(), bytes.into()));
            if self.kept.len() > KEEP {
                self.kept.pop_front();
            }
            format!("{ADDRESS}{id}")
        });
        self.last = Some((base64.to_owned(), url.clone()));
        url
    }

    /// The picture an address from [`Self::url`] names.
    pub fn bytes(&self, url: &str) -> Option<Arc<[u8]>> {
        let id = url.strip_prefix(ADDRESS)?;
        self.kept.iter().find(|(kept, _)| kept == id).map(|(_, bytes)| bytes.clone())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn jpeg(fill: u8) -> String {
        BASE64_STANDARD.encode([0xff, 0xd8, 0xff, fill, 1, 2, 3])
    }

    #[test]
    fn art_gets_a_short_address_that_serves_the_same_bytes() {
        let mut art = MediaArt::default();
        let url = art.url(Some(&jpeg(1))).unwrap();
        assert_eq!(url.len(), ADDRESS.len() + 24);
        assert_eq!(art.url(Some(&jpeg(1))).as_ref(), Some(&url));
        assert_eq!(art.bytes(&url).as_deref(), Some(&[0xff, 0xd8, 0xff, 1, 1, 2, 3][..]));
        for other in ["calmimg://photo/p1/42", "calmimg://art/unknown", "not a url"] {
            assert_eq!(art.bytes(other), None);
        }
        assert_eq!(art.url(None), None);
    }

    #[test]
    fn a_new_track_gets_a_new_address_and_the_last_few_stay_served() {
        let mut art = MediaArt::default();
        let first = art.url(Some(&jpeg(1))).unwrap();
        assert_ne!(art.url(Some(&jpeg(2))).unwrap(), first);
        assert!(art.bytes(&first).is_some());
        for fill in 3..20 {
            art.url(Some(&jpeg(fill)));
        }
        assert!(art.bytes(&first).is_none());
        assert_eq!(art.url(Some(&jpeg(1))), Some(first));
    }
}
