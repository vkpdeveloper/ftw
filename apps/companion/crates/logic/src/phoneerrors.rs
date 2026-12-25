//! A phone error as people read it: the plain sentence with the fix, and the phone's own words kept
//! for a Details tooltip. Most of the phone's messages already say what to do; the ones that don't,
//! and the ones this computer makes when the phone drops, are put in plain words here.

use crate::outbox::NOT_CONNECTED;

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ErrorWords {
    pub text: String,
    /// The raw words, when `text` says something else.
    pub detail: Option<String>,
}

/// What the phone says when a computer's own switch for this is off (LinkPermissions.DENIED).
const ACCESS_OFF: &str = "Turned off for this computer in Settings > Computers on the phone";

/// The phone's per-computer switches, by the requests they cover, named as the phone names them (LinkPermissions.all).
const ACCESS: &[(&[&str], &str)] = &[
    (&["notif.", "live.state"], "Notifications"),
    (&["otp"], "Sign-in codes"),
    (&["sms.", "mms."], "Text messages"),
    (&["call.", "contacts.", "calllog."], "Calls and contacts"),
    (&["clip."], "Clipboard"),
    (&["file.offer", "link.open"], "Send files and links"),
    (&["photos."], "Photos and videos"),
    (&["files."], "Phone files"),
    (&["device.", "ringer.", "dnd.", "find."], "Battery, ringer, volume and Find my phone"),
    (&["media."], "Music"),
    (&["apps.", "app.open", "app.shortcuts", "launcher."], "Open apps"),
    (&["deep.", "profile."], "Deep mode and profiles"),
    (&["sync."], "Tasks, notes, habits and spends"),
    (&["screentime."], "Screen time"),
    (&["assistant.", "chats."], "Assistant and chats"),
    (&["screen."], "Phone screen"),
    (&["control."], "Control the phone"),
    (&["camera."], "Phone camera"),
    (&["proximity."], "Nearby"),
];

/// The phone's switch for a request, as the phone names it.
pub fn access_name(request: &str) -> Option<&'static str> {
    ACCESS.iter().find(|(prefixes, _)| prefixes.iter().any(|prefix| request.starts_with(prefix))).map(|&(_, name)| name)
}

/// Plain words for an error from `request` to the phone called `phone`. Unknown words pass through as the phone said them.
pub fn phone_error_words(code: &str, message: &str, request: Option<&str>, phone: &str) -> ErrorWords {
    let raw = message.trim();
    let plain = |text: String| {
        let detail = (text != raw).then(|| format!("The phone said: {}", if raw.is_empty() { code } else { raw }));
        ErrorWords { text, detail }
    };
    match (code, raw) {
        (_, NOT_CONNECTED) => ErrorWords { text: format!("{phone} is away. Try again once it's back"), detail: None },
        // The session ended or timed out with the request on its way: it may have been done.
        (_, "Phone disconnected" | "The phone stopped answering" | "The phone did not answer") => {
            ErrorWords { text: format!("{phone} stopped answering. Check the phone before trying again"), detail: Some(raw.into()) }
        }
        ("denied", ACCESS_OFF) if let Some(access) = request.and_then(access_name) => {
            plain(format!("Turn on {access} for this computer in CalmOS on the phone"))
        }
        ("denied", "" | "denied" | "Android said no") => plain("Allow this for CalmOS on the phone first".into()),
        ("unsupported", "" | "Not on this phone" | "This phone can't do that") => {
            plain("This phone can't do that. Updating CalmOS on the phone may help".into())
        }
        ("not_found", "" | "Not found") => plain("That's no longer on the phone".into()),
        (_, "" | "Something went wrong") => plain("The phone couldn't do that. Try again".into()),
        _ => ErrorWords { text: raw.into(), detail: None },
    }
}

/// Why Answer ("call.answer") or Decline ("call.decline") on the call card did not work, with the fix.
pub fn call_error_words(request: &str, code: &str, message: &str, phone: &str) -> String {
    let verb = if request == "call.answer" { "answer" } else { "decline" };
    let android = message.trim().strip_prefix("Needs Android ").filter(|v| !v.is_empty() && v.bytes().all(|b| b.is_ascii_digit()));
    match (code, android) {
        ("denied", _) => format!("Couldn't {verb}. Allow calls for CalmOS on the phone."),
        ("not_found", _) => "The call already stopped ringing.".into(),
        ("unsupported", Some(version)) => format!("Couldn't {verb}. This needs Android {version} or newer on the phone."),
        _ => format!("Couldn't {verb}. {}", phone_error_words(code, message, Some(request), phone).text),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn each_error_in_plain_words() {
        let off = format!("The phone said: {ACCESS_OFF}");
        let cases = [
            // A switch off for this computer names it as the phone does.
            ("denied", ACCESS_OFF, Some("app.open"), "Turn on Open apps for this computer in CalmOS on the phone", Some(off.as_str())),
            ("denied", ACCESS_OFF, Some("app.icon"), ACCESS_OFF, None),
            // Away and cut off sends say what to do.
            ("failed", NOT_CONNECTED, Some("notif.reply"), "Nord is away. Try again once it's back", None),
            (
                "failed",
                "Phone disconnected",
                None,
                "Nord stopped answering. Check the phone before trying again",
                Some("Phone disconnected"),
            ),
            // Bare codes get a sentence, raw words go to details.
            ("not_found", "Not found", None, "That's no longer on the phone", Some("The phone said: Not found")),
            (
                "unsupported",
                "Not on this phone",
                None,
                "This phone can't do that. Updating CalmOS on the phone may help",
                Some("The phone said: Not on this phone"),
            ),
            ("denied", "denied", None, "Allow this for CalmOS on the phone first", Some("The phone said: denied")),
            ("failed", "", None, "The phone couldn't do that. Try again", Some("The phone said: failed")),
            // The phone's own sentences pass through.
            ("not_found", "That notification is gone", Some("notif.reply"), "That notification is gone", None),
            ("denied", "Turn on Do Not Disturb access for CalmOS", Some("dnd.set"), "Turn on Do Not Disturb access for CalmOS", None),
        ];
        for (code, message, request, text, detail) in cases {
            let want = ErrorWords { text: text.into(), detail: detail.map(str::to_owned) };
            assert_eq!(phone_error_words(code, message, request, "Nord"), want, "{code} {message}");
        }
    }

    #[test]
    fn switches_are_named_by_the_request() {
        assert_eq!(access_name("notif.reply"), Some("Notifications"));
        assert_eq!(access_name("assistant.ask"), Some("Assistant and chats"));
        assert_eq!(access_name("hello"), None);
    }

    #[test]
    fn the_call_card() {
        let words = |request, code, message| call_error_words(request, code, message, "Nord");
        assert_eq!(words("call.answer", "denied", "Calls are off"), "Couldn't answer. Allow calls for CalmOS on the phone.");
        assert_eq!(
            words("call.decline", "unsupported", "Needs Android 9"),
            "Couldn't decline. This needs Android 9 or newer on the phone."
        );
        assert_eq!(words("call.answer", "not_found", "Nothing is ringing"), "The call already stopped ringing.");
        assert_eq!(words("call.answer", "failed", NOT_CONNECTED), "Couldn't answer. Nord is away. Try again once it's back");
    }
}
