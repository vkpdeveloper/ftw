//! Words for a request that failed.

use calm_types::bridge::Refused;

use crate::phoneerrors::{ErrorWords, phone_error_words};

/// Plain words for a failed `request` to `phone`; the phone's own words go in `detail`. `None` for
/// a failure with nothing said.
pub fn fail_words(refused: Option<&Refused>, request: Option<&str>, phone: &str) -> ErrorWords {
    match refused {
        Some(why) => phone_error_words(&why.code, &why.msg, request, phone),
        None => ErrorWords { text: "The phone did not respond".into(), detail: None },
    }
}
