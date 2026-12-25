//! Banners in the corner: how long they stay, which apps are muted, and what a screen reader hears.

use std::collections::BTreeMap;

use calm_types::Millis;
use calm_types::bridge::Banner;
use serde_json::Value;

use crate::textmatch::by_name;

/// Keep on screen: 4, 6 or 10 seconds, or 0 for until dismissed.
pub const BANNER_KEEP_S: [u32; 4] = [4, 6, 10, 0];

/// CalmOS's own notices ("Screenshot saved") are one short line and leave sooner.
pub const NOTICE_MS: Millis = 3000;

/// How long a phone banner stays, in ms; `None` stays until it is closed.
pub fn banner_life(keep_s: u32) -> Option<Millis> {
    (keep_s > 0).then_some(Millis::from(keep_s) * 1000)
}

/// A banner in the window: when its time started, and how long it has (`None`: until closed).
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Timed {
    pub id: String,
    pub at: Millis,
    pub life: Option<Millis>,
}

/// Which banners have had their time at `now`, and when the next one runs out (`None`: none will).
pub fn banners_due(list: &[Timed], now: Millis) -> (Vec<&str>, Option<Millis>) {
    let ends = || list.iter().filter_map(|banner| Some((banner, banner.at + banner.life?)));
    let gone = ends().filter(|&(_, end)| end <= now).map(|(banner, _)| banner.id.as_str()).collect();
    (gone, ends().map(|(_, end)| end).filter(|&end| end > now).min())
}

/// CalmOS's own notices come in two kinds.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum NoticeKind {
    /// To something just done here (a screenshot saved, a reply that failed). Always shows, since
    /// leaving it out would look like nothing happened.
    Answer,
    /// Arrives by itself (the phone is back, an update is ready). Waits out a pause or Do not
    /// disturb here, like the phone's own.
    News,
}

pub fn notice_shows(kind: NoticeKind, quiet: bool) -> bool {
    kind == NoticeKind::Answer || !quiet
}

/// Apps whose banners are stopped on this computer: package name to the app's name, for Settings.
pub type MutedApps = BTreeMap<String, String>;

/// Stops an app's banners (with its name) or shows them again.
pub fn set_muted(muted: &mut MutedApps, pkg: &str, name: &str, on: bool) {
    if on {
        muted.insert(pkg.into(), if name.is_empty() { pkg } else { name }.into());
    } else {
        muted.remove(pkg);
    }
}

/// A stored or sent list of muted apps, kept only where both sides are strings.
pub fn clean_muted(value: &Value) -> MutedApps {
    let mut clean = MutedApps::new();
    for (pkg, name) in value.as_object().into_iter().flatten() {
        if let (false, Some(name)) = (pkg.is_empty(), name.as_str()) {
            set_muted(&mut clean, pkg, name, true);
        }
    }
    clean
}

/// The muted apps for Settings as (package, name), by name.
pub fn muted_list(muted: &MutedApps) -> Vec<(&str, &str)> {
    let mut list: Vec<_> = muted.iter().map(|(pkg, name)| (pkg.as_str(), if name.is_empty() { pkg.as_str() } else { name })).collect();
    list.sort_by(|a, b| by_name(a.1, b.1));
    list
}

/// What the banner stack says to a screen reader as a banner arrives: "Messages: Sam. See you at 3".
pub fn spoken_banner(banner: &Banner) -> String {
    let text = if banner.body.is_empty() { banner.title.clone() } else { format!("{}. {}", banner.title, banner.body) };
    match &banner.phone {
        Some(phone) => format!("{}: {text}", phone.app_name),
        None => text,
    }
}

#[cfg(test)]
mod tests {
    use calm_types::bridge::BannerPhone;
    use serde_json::json;

    use super::*;

    #[test]
    fn due_banners_go_and_the_next_end_is_the_soonest_of_the_rest() {
        assert_eq!((banner_life(4), banner_life(0)), (Some(4000), None));
        let timed = |id: &str, at, life| Timed { id: id.into(), at, life };
        let list = [timed("a", 0, Some(3000)), timed("b", 1000, Some(6000)), timed("c", 0, None), timed("d", 2000, Some(4000))];
        assert_eq!(banners_due(&list, 3000), (vec!["a"], Some(6000)));
        assert_eq!(banners_due(&list, 7000), (vec!["a", "b", "d"], None));
        // Kept until dismissed: never due.
        assert_eq!(banners_due(&list[2..3], 1_000_000_000_000), (vec![], None));
    }

    #[test]
    fn answers_always_show_and_news_waits_out_a_pause() {
        assert!(notice_shows(NoticeKind::Answer, true));
        assert!(!notice_shows(NoticeKind::News, true));
        assert!(notice_shows(NoticeKind::News, false));
    }

    #[test]
    fn muting_keeps_the_others_and_names_an_unnamed_app_by_its_package() {
        let mut muted = MutedApps::new();
        set_muted(&mut muted, "com.z", "Zomato", true);
        set_muted(&mut muted, "com.a", "Amazon", true);
        set_muted(&mut muted, "com.example", "", true);
        assert_eq!(muted_list(&muted), [("com.a", "Amazon"), ("com.example", "com.example"), ("com.z", "Zomato")]);
        set_muted(&mut muted, "com.a", "", false);
        assert_eq!(muted.len(), 2);
    }

    #[test]
    fn only_string_pairs_are_kept_from_a_stored_list() {
        let clean = clean_muted(&json!({ "com.a": "A", "com.b": 3, "com.c": "" }));
        assert_eq!(muted_list(&clean), [("com.a", "A"), ("com.c", "com.c")]);
        assert!(clean_muted(&json!(["com.a"])).is_empty());
        assert!(clean_muted(&Value::Null).is_empty());
    }

    #[test]
    fn a_screen_reader_hears_the_app_first() {
        let phone = BannerPhone { name: "Nord".into(), app_name: "Messages".into(), can_reply: true, actions: vec![] };
        let mut banner = Banner {
            id: "1".into(),
            title: "Sam".into(),
            body: "See you at 3".into(),
            time: 0,
            icon: None,
            phone: Some(phone),
            rich: None,
            life: None,
            notice: None,
            open_label: None,
            bottom: false,
        };
        assert_eq!(spoken_banner(&banner), "Messages: Sam. See you at 3");
        banner.phone = None;
        banner.body.clear();
        assert_eq!(spoken_banner(&banner), "Sam");
    }
}
