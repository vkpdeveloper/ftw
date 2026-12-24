//! What a phone's notification can do on the computer: open here, show pictures, take quick
//! answers. The host asks the phone; this decides what for.

use base64::Engine;
use base64::alphabet;
use base64::engine::{DecodePaddingMode, GeneralPurpose, GeneralPurposeConfig};
use calm_types::Millis;
use calm_types::bridge::{OpenWhere, RichBanner, View};
use calm_types::protocol::{Feature, Notif};
use url::Url;

/// The computer's side of a phone app: its web app, a desktop app's link scheme when one is
/// installed, or a CalmOS page that already does the job.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Counterpart {
    pub name: &'static str,
    pub url: Option<&'static str>,
    /// Opened instead of `url` when an app on this computer handles it.
    pub scheme: Option<&'static str>,
    pub view: Option<View>,
}

const fn web(name: &'static str, url: &'static str) -> Counterpart {
    Counterpart { name, url: Some(url), scheme: None, view: None }
}

const fn app(name: &'static str, url: &'static str, scheme: &'static str) -> Counterpart {
    Counterpart { name, url: Some(url), scheme: Some(scheme), view: None }
}

const fn page(name: &'static str, view: View) -> Counterpart {
    Counterpart { name, url: None, scheme: None, view: Some(view) }
}

/// The counterpart of an Android package here; a CalmOS page only when this phone offers it.
pub fn counterpart_of(pkg: &str, features: &[Feature]) -> Option<Counterpart> {
    let found = match pkg {
        "com.google.android.gm" => web("Gmail", "https://mail.google.com/"),
        "com.microsoft.office.outlook" => web("Outlook", "https://outlook.office.com/mail/"),
        "com.Slack" => app("Slack", "https://app.slack.com/client", "slack://open"),
        "com.whatsapp" | "com.whatsapp.w4b" => app("WhatsApp", "https://web.whatsapp.com/", "whatsapp://"),
        "org.telegram.messenger" => app("Telegram", "https://web.telegram.org/", "tg://"),
        "com.discord" => app("Discord", "https://discord.com/app", "discord://"),
        "com.microsoft.teams" => app("Teams", "https://teams.microsoft.com/", "msteams://"),
        "com.google.android.apps.dynamite" => web("Google Chat", "https://chat.google.com/"),
        "com.google.android.calendar" => web("Calendar", "https://calendar.google.com/"),
        "com.google.android.apps.docs" => web("Drive", "https://drive.google.com/"),
        "com.facebook.orca" => web("Messenger", "https://www.messenger.com/"),
        "com.instagram.android" => web("Instagram", "https://www.instagram.com/"),
        "com.linkedin.android" => web("LinkedIn", "https://www.linkedin.com/notifications/"),
        "com.twitter.android" => web("X", "https://x.com/notifications"),
        "com.github.android" => web("GitHub", "https://github.com/notifications"),
        "notion.id" => app("Notion", "https://www.notion.so/", "notion://"),
        "com.spotify.music" => app("Spotify", "https://open.spotify.com/", "spotify:"),
        "us.zoom.videomeetings" => app("Zoom", "https://zoom.us/", "zoommtg://"),
        "com.reddit.frontpage" => web("Reddit", "https://www.reddit.com/"),
        "com.google.android.youtube" => web("YouTube", "https://www.youtube.com/"),
        "com.google.android.apps.messaging" | "com.samsung.android.messaging" => page("Messages", View::Messages),
        "com.google.android.dialer" | "com.samsung.android.dialer" => page("Calls", View::Calls),
        _ => return None,
    };
    let offered = match found.view {
        Some(View::Messages) => features.contains(&Feature::Sms),
        Some(View::Calls) => features.contains(&Feature::Calls),
        _ => true,
    };
    offered.then_some(found)
}

/// The first `http(s)://` run in `text`, up to a space, quote or closing bracket.
fn written_link(text: &str) -> Option<&str> {
    for (at, _) in text.match_indices("://") {
        let scheme = ["https", "http"].into_iter().find_map(|s| {
            let start = at.checked_sub(s.len())?;
            text.get(start..at).filter(|found| found.eq_ignore_ascii_case(s)).map(|_| start)
        });
        let Some(start) = scheme else { continue };
        if text[..start].ends_with(|c: char| c.is_ascii_alphanumeric() || c == '_') {
            continue;
        }
        let rest = &text[at + 3..];
        let end = rest.find(|c: char| c.is_whitespace() || "<>\"')]".contains(c)).unwrap_or(rest.len());
        if end > 0 {
            return Some(text[start..at + 3 + end].trim_end_matches(['.', ',', ';', ':', '!', '?']));
        }
    }
    None
}

/// The first web link written in the text, the title or the newest message.
pub fn link_in(notif: &Notif) -> Option<String> {
    let messages = notif.messages.iter().flatten().rev().map(|m| m.text.as_str());
    [notif.text.as_str(), notif.title.as_str()]
        .into_iter()
        .chain(messages)
        .filter_map(written_link)
        .find_map(|link| Url::parse(link).ok())
        .map(String::from)
}

/// A link's site for a button label, without `www.`.
pub fn site_of(link: &str) -> String {
    match Url::parse(link).ok().as_ref().and_then(Url::host_str) {
        Some(host) => host.strip_prefix("www.").unwrap_or(host).to_owned(),
        None => link.to_owned(),
    }
}

/// 64 KB of bytes as base64.
const MAX_IMAGE_BASE64: usize = (64 * 1024usize).div_ceil(3) * 4;

const BASE64: GeneralPurpose = GeneralPurpose::new(
    &alphabet::STANDARD,
    GeneralPurposeConfig::new().with_decode_padding_mode(DecodePaddingMode::Indifferent).with_decode_allow_trailing_bits(true),
);

/// The phone's `data` as a picture's bytes, only when it is a PNG or JPEG within the protocol's
/// 64 KB. Anything else (another type such as SVG, an oversized blob) is no picture.
pub fn image_bytes(data: &str) -> Option<Vec<u8>> {
    let known = data.starts_with("iVBORw0KGgo") || data.starts_with("/9j/");
    if !known || data.len() > MAX_IMAGE_BASE64 {
        return None;
    }
    BASE64.decode(data).ok()
}

pub const IMAGE_TIMEOUT_MS: Millis = 8000;
/// Pictures kept in memory only: notification pictures are private and never written to disk.
pub const KEEP_IMAGES: usize = 120;
const MAX_ID: usize = 512;

/// Whether a picture's key and id can be asked of the phone at all.
pub fn may_ask_image(key: &str, image: &str) -> bool {
    [key, image].iter().all(|id| !id.is_empty() && id.len() <= MAX_ID)
}

/// The pictures to ask for ahead, so a banner shows them as it slides in. None with the pictures
/// switch off: sender photos are pictures too.
pub fn images_to_warm(notif: &Notif, pictures: bool) -> Vec<&str> {
    if !pictures {
        return vec![];
    }
    let messages = notif.messages.as_deref().unwrap_or_default();
    let recent = messages[messages.len().saturating_sub(3)..].iter().map(|m| &m.avatar);
    let all = std::iter::once(&notif.avatar).chain(recent).chain([&notif.picture]).chain(messages.last().map(|m| &m.picture));
    let mut ids: Vec<&str> = vec![];
    for id in all.flatten() {
        if !id.is_empty() && !ids.contains(&id.as_str()) {
            ids.push(id);
        }
    }
    ids
}

/// The answers a quick reply chip may send: the phone's own, never more than three.
pub fn quick_replies(notif: &Notif) -> Vec<&str> {
    let replies = notif.replies.iter().flatten().map(String::as_str);
    replies.filter(|r| notif.can_reply && !r.trim().is_empty()).take(3).collect()
}

/// What the banner window needs beyond the plain banner.
pub fn rich_banner(phone_id: &str, notif: &Notif, features: &[Feature], pictures: bool) -> RichBanner {
    RichBanner {
        phone_id: phone_id.to_owned(),
        notif: notif.clone(),
        counterpart: counterpart_of(&notif.pkg, features).map(|c| c.name.to_owned()),
        link: link_in(notif),
        pictures,
    }
}

#[derive(Clone, Debug, PartialEq)]
pub enum Opening {
    /// Ask the phone to open it (`notif.open`).
    Phone,
    /// Hand this address to the system.
    Address(String),
    /// Show a CalmOS page.
    Page(View),
}

/// How to open a notification the phone shows now, or `None` when it can't be. `handled` says
/// whether an app on this computer takes a link scheme.
pub fn opening(notif: &Notif, to: OpenWhere, features: &[Feature], handled: impl Fn(&str) -> bool) -> Option<Opening> {
    match to {
        OpenWhere::Phone => (notif.can_open == Some(true)).then_some(Opening::Phone),
        OpenWhere::Link => link_in(notif).map(Opening::Address),
        OpenWhere::App => {
            let found = counterpart_of(&notif.pkg, features)?;
            if let Some(view) = found.view {
                return Some(Opening::Page(view));
            }
            found.scheme.filter(|scheme| handled(scheme)).or(found.url).map(|address| Opening::Address(address.to_owned()))
        }
    }
}

#[derive(Clone, Debug, PartialEq)]
pub struct AppGroup<'a> {
    pub pkg: &'a str,
    pub items: Vec<&'a Notif>,
}

/// Groups for the Notifications page: one per app, the one with the newest notification first,
/// keeping the phone's order inside each.
pub fn group_by_app<'a>(items: impl IntoIterator<Item = &'a Notif>) -> Vec<AppGroup<'a>> {
    let mut groups: Vec<AppGroup<'a>> = vec![];
    for item in items {
        match groups.iter_mut().find(|g| g.pkg == item.pkg) {
            Some(group) => group.items.push(item),
            None => groups.push(AppGroup { pkg: &item.pkg, items: vec![item] }),
        }
    }
    groups.sort_by_key(|g| std::cmp::Reverse(g.items.iter().map(|i| i.time).max()));
    groups
}

#[cfg(test)]
mod tests {
    use calm_types::protocol::NotifMessage;

    use super::*;
    use crate::testing::notif;

    fn of(pkg: &str) -> Notif {
        Notif { pkg: pkg.into(), ..notif() }
    }

    fn said(text: &str, avatar: &str, picture: Option<&str>) -> NotifMessage {
        NotifMessage {
            sender: "A".into(),
            text: text.into(),
            time: 1,
            me: None,
            avatar: Some(avatar.into()),
            picture: picture.map(Into::into),
        }
    }

    #[test]
    fn a_calmos_page_is_a_counterpart_only_when_the_phone_offers_it() {
        assert_eq!(counterpart_of("com.whatsapp", &[]).unwrap().name, "WhatsApp");
        assert_eq!(counterpart_of("com.example.unknown", &[]), None);
        assert_eq!(counterpart_of("com.google.android.apps.messaging", &[]), None);
        assert_eq!(counterpart_of("com.google.android.apps.messaging", &[Feature::Sms]).unwrap().view, Some(View::Messages));
    }

    #[test]
    fn the_first_web_link_in_the_text_the_title_or_the_newest_message() {
        let link = |text: &str| link_in(&Notif { text: text.into(), ..notif() });
        assert_eq!(link("Look: https://example.com/a?b=1.").as_deref(), Some("https://example.com/a?b=1"));
        assert_eq!(link("HTTP://Example.com").as_deref(), Some("http://example.com/"));
        for none in ["nothing here", "ftp://example.com", "xhttps://example.com", "https:// example", "é://x"] {
            assert_eq!(link(none), None, "{none}");
        }
        let messages = Some(vec![said("old https://old.example", "a", None), said("new (https://new.example/x)", "a", None)]);
        assert_eq!(link_in(&Notif { messages, ..notif() }).as_deref(), Some("https://new.example/x"));
        assert_eq!(site_of("https://www.example.com/x"), "example.com");
        assert_eq!(site_of("not a link"), "not a link");
    }

    #[test]
    fn quick_replies_only_where_the_phone_takes_a_reply_three_at_most() {
        let replies = Some(["Yes", "No", " ", "Maybe", "Later"].map(String::from).to_vec());
        assert_eq!(quick_replies(&Notif { can_reply: true, replies: replies.clone(), ..notif() }), ["Yes", "No", "Maybe"]);
        assert!(quick_replies(&Notif { can_reply: false, replies, ..notif() }).is_empty());
    }

    #[test]
    fn pictures_are_png_or_jpeg_within_64_kb_nothing_else() {
        assert!(image_bytes("iVBORw0KGgoAAAA=").unwrap().starts_with(b"\x89PNG"));
        assert!(image_bytes("/9j/4AAQ").unwrap().starts_with(b"\xff\xd8\xff"));
        let big = format!("/9j/{}", "A".repeat(100_000));
        for bad in ["PHN2ZyBvbmxvYWQ9ImFsZXJ0KDEpIi8+", "/9j/\"><img src=x onerror=alert(1)>", &big, ""] {
            assert_eq!(image_bytes(bad), None);
        }
    }

    #[test]
    fn pictures_asked_for_ahead_are_the_sender_the_last_messages_and_the_newest_picture() {
        let messages = vec![said("", "a1", Some("p1")), said("", "a2", None), said("", "a3", None), said("", "a2", Some("p4"))];
        let n = Notif { avatar: Some("a0".into()), picture: Some("p0".into()), messages: Some(messages), ..notif() };
        assert_eq!(images_to_warm(&n, true), ["a0", "a2", "a3", "p0", "p4"]);
        assert!(images_to_warm(&n, false).is_empty());
        assert!(may_ask_image("k", "a0"));
        assert!(!may_ask_image("k", "") && !may_ask_image(&"k".repeat(513), "a0"));
    }

    #[test]
    fn opens_the_installed_app_else_its_site_or_the_page_calmos_has() {
        let open = |n: &Notif, to, handled: bool| opening(n, to, &[Feature::Sms], |_| handled);
        let address = |a: &str| Some(Opening::Address(a.into()));
        assert_eq!(open(&of("com.Slack"), OpenWhere::App, true), address("slack://open"));
        assert_eq!(open(&of("com.Slack"), OpenWhere::App, false), address("https://app.slack.com/client"));
        assert_eq!(open(&of("com.google.android.gm"), OpenWhere::App, true), address("https://mail.google.com/"));
        assert_eq!(open(&of("com.samsung.android.messaging"), OpenWhere::App, false), Some(Opening::Page(View::Messages)));
        assert_eq!(open(&of("com.x"), OpenWhere::App, true), None);
        assert_eq!(open(&notif(), OpenWhere::Link, true), None);
        assert_eq!(open(&notif(), OpenWhere::Phone, true), None);
        assert_eq!(open(&Notif { can_open: Some(true), ..notif() }, OpenWhere::Phone, true), Some(Opening::Phone));
    }

    #[test]
    fn the_page_groups_by_app_newest_app_first() {
        let items = [("a", 5), ("b", 9), ("a", 3)].map(|(pkg, time)| Notif { time, ..of(pkg) });
        let groups = group_by_app(&items);
        assert_eq!(groups.iter().map(|g| g.pkg).collect::<Vec<_>>(), ["b", "a"]);
        assert_eq!(groups[1].items.iter().map(|i| i.time).collect::<Vec<_>>(), [5, 3]);
    }
}
