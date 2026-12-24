//! Finding the phone app an agent means, by package, by name, or by the kind of app it is.

use calm_logic::textmatch::{bounded_distance, by_name, is_letter};
use serde_json::Value;
use unicode_normalization::UnicodeNormalization;

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PhoneApp {
    pub pkg: String,
    pub label: String,
}

/// The app a name stands for.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Found {
    pub app: PhoneApp,
    /// Says when it has another name than the one asked for (a notes app for "Notes").
    pub note: Option<String>,
}

fn is_name_char(c: char) -> bool {
    is_letter(c) || c.is_numeric()
}

/// Lower case, no accents, letters and digits only, so "Whats App" finds "WhatsApp".
fn key(text: &str) -> String {
    text.nfkd().collect::<String>().to_lowercase().chars().filter(|c| is_name_char(*c)).collect()
}

fn listed(apps: &[&PhoneApp]) -> String {
    let shown = apps.iter().take(10).map(|app| format!("{} ({})", app.label, app.pkg)).collect::<Vec<_>>().join(", ");
    if apps.len() > 10 { format!("{shown} and {} more", apps.len() - 10) } else { shown }
}

/// The apps in `apps.list`'s answer, checked, sorted by name.
pub fn parse_apps(raw: Option<&Value>) -> Vec<PhoneApp> {
    let read = |item: &Value| {
        let pkg = item.get("pkg")?.as_str().filter(|pkg| !pkg.is_empty())?;
        let label = item.get("label").and_then(Value::as_str).map(str::trim).filter(|label| !label.is_empty());
        Some(PhoneApp { pkg: pkg.into(), label: label.unwrap_or(pkg).into() })
    };
    let mut apps: Vec<_> = raw.and_then(Value::as_array).into_iter().flatten().filter_map(read).collect();
    apps.sort_by(|a, b| by_name(&a.label, &b.label).then_with(|| a.pkg.cmp(&b.pkg)));
    apps
}

const MAPS: &str = "com.google.android.apps.maps";
const CHROME: &str = "com.android.chrome";
const PLAY: &str = "com.android.vending";

/// A kind of app: the words for it, known packages best first, and parts of a package name that give one away.
struct Kind {
    words: &'static [&'static str],
    name: &'static str,
    pkgs: &'static [&'static str],
    hints: &'static [&'static str],
}

static KINDS: [Kind; 15] = [
    Kind {
        words: &["notes", "note", "notepad", "memo", "memos", "notesapp"],
        name: "notes app",
        pkgs: &[
            "com.google.android.keep",
            "com.oneplus.note",
            "com.coloros.note",
            "com.samsung.android.app.notes",
            "com.miui.notes",
            "com.socialnmobile.dr.colornote",
            "notion.id",
            "com.notion.id",
            "md.obsidian",
            "com.microsoft.office.onenote",
            "com.evernote",
            "com.automattic.simplenote",
        ],
        hints: &["note"],
    },
    Kind {
        words: &["browser", "webbrowser", "internet", "web"],
        name: "browser",
        pkgs: &[
            CHROME,
            "org.mozilla.firefox",
            "com.microsoft.emmx",
            "com.brave.browser",
            "com.opera.browser",
            "com.sec.android.app.sbrowser",
            "com.duckduckgo.mobile.android",
            "com.heytap.browser",
            "com.mi.globalbrowser",
        ],
        hints: &["browser"],
    },
    Kind {
        words: &["maps", "map", "navigation"],
        name: "maps app",
        pkgs: &[MAPS, "com.google.android.apps.mapslite", "com.waze", "net.osmand"],
        hints: &["maps"],
    },
    Kind {
        words: &["clock", "alarm", "alarms", "timer", "stopwatch"],
        name: "clock app",
        pkgs: &[
            "com.google.android.deskclock",
            "com.oneplus.deskclock",
            "com.coloros.alarmclock",
            "com.sec.android.app.clockpackage",
            "com.android.deskclock",
            "com.android.BBKClock",
        ],
        hints: &["deskclock", "alarmclock", "clock"],
    },
    Kind {
        words: &["calculator", "calc"],
        name: "calculator",
        pkgs: &[
            "com.google.android.calculator",
            "com.oneplus.calculator",
            "com.coloros.calculator",
            "com.sec.android.app.popupcalculator",
            "com.miui.calculator",
            "com.android.calculator2",
        ],
        hints: &["calculator", "calc"],
    },
    Kind {
        words: &["camera"],
        name: "camera",
        pkgs: &[
            "com.google.android.GoogleCamera",
            "com.oneplus.camera",
            "com.oplus.camera",
            "com.sec.android.app.camera",
            "com.android.camera",
            "com.android.camera2",
        ],
        hints: &["camera"],
    },
    Kind {
        words: &["gallery", "photos", "photo", "pictures"],
        name: "gallery",
        pkgs: &[
            "com.google.android.apps.photos",
            "com.oneplus.gallery",
            "com.coloros.gallery3d",
            "com.sec.android.gallery3d",
            "com.miui.gallery",
            "com.android.gallery3d",
        ],
        hints: &["gallery", "photos"],
    },
    Kind {
        words: &["messages", "messaging", "sms", "texts"],
        name: "messages app",
        pkgs: &["com.google.android.apps.messaging", "com.samsung.android.messaging", "com.oneplus.mms", "com.android.mms"],
        hints: &["messaging", "mms"],
    },
    Kind {
        words: &["phone", "dialer", "dialler", "calls"],
        name: "phone app",
        pkgs: &["com.google.android.dialer", "com.samsung.android.dialer", "com.oneplus.dialer", "com.android.dialer"],
        hints: &["dialer"],
    },
    Kind {
        words: &["contacts", "people"],
        name: "contacts app",
        pkgs: &["com.google.android.contacts", "com.samsung.android.app.contacts", "com.android.contacts"],
        hints: &["contacts"],
    },
    Kind {
        words: &["calendar"],
        name: "calendar",
        pkgs: &["com.google.android.calendar", "com.samsung.android.calendar", "com.coloros.calendar", "com.android.calendar"],
        hints: &["calendar"],
    },
    Kind {
        words: &["email", "mail", "inbox"],
        name: "email app",
        pkgs: &["com.google.android.gm", "com.microsoft.office.outlook", "com.samsung.android.email.provider", "com.android.email"],
        hints: &["email", "mail"],
    },
    Kind {
        words: &["music", "musicplayer"],
        name: "music app",
        pkgs: &[
            "com.google.android.apps.youtube.music",
            "com.spotify.music",
            "com.apple.android.music",
            "com.sec.android.app.music",
            "com.miui.player",
        ],
        hints: &["music"],
    },
    Kind {
        words: &["files", "filemanager", "myfiles", "fileexplorer"],
        name: "file manager",
        pkgs: &[
            "com.google.android.apps.nbu.files",
            "com.oneplus.filemanager",
            "com.coloros.filemanager",
            "com.sec.android.app.myfiles",
            "com.mi.android.globalFileexplorer",
            "com.google.android.documentsui",
            "com.android.documentsui",
        ],
        hints: &["filemanager", "files"],
    },
    Kind {
        words: &["store", "appstore", "apps"],
        name: "app store",
        pkgs: &[PLAY, "com.sec.android.app.samsungapps", "com.heytap.market"],
        hints: &["vending", "market"],
    },
];

/// The one app a name means, though it may be listed under another name ("Google Maps" is "Maps" on most phones).
fn alias(want: &str) -> Option<&'static str> {
    Some(match want {
        "maps" | "googlemaps" => MAPS,
        "chrome" | "googlechrome" => CHROME,
        "youtube" | "yt" => "com.google.android.youtube",
        "youtubemusic" => "com.google.android.apps.youtube.music",
        "gmail" => "com.google.android.gm",
        "playstore" | "googleplay" | "googleplaystore" | "play" => PLAY,
        "keep" | "googlekeep" | "keepnotes" => "com.google.android.keep",
        "drive" | "googledrive" => "com.google.android.apps.docs",
        "photos" | "googlephotos" => "com.google.android.apps.photos",
        "calendar" | "googlecalendar" => "com.google.android.calendar",
        "messages" | "googlemessages" => "com.google.android.apps.messaging",
        "translate" | "googletranslate" => "com.google.android.apps.translate",
        "settings" => "com.android.settings",
        "whatsapp" => "com.whatsapp",
        "spotify" => "com.spotify.music",
        _ => return None,
    })
}

impl Kind {
    fn named(name: &str) -> Option<&'static Self> {
        KINDS.iter().find(|kind| kind.name == name)
    }

    /// The installed app of this kind: a known package first, then one whose package gives it away.
    fn installed<'a>(&self, apps: &'a [PhoneApp]) -> Option<&'a PhoneApp> {
        let known = self.pkgs.iter().find_map(|pkg| apps.iter().find(|app| app.pkg == *pkg));
        let gives_away = |app: &PhoneApp, hint: &str| app.pkg.to_lowercase().split('.').any(|part| part.contains(hint));
        known.or_else(|| self.hints.iter().find_map(|hint| apps.iter().find(|app| gives_away(app, hint))))
    }
}

/// The installed app of the kind called `name` ("notes app").
pub fn app_of_kind<'a>(apps: &'a [PhoneApp], name: &str) -> Option<&'a PhoneApp> {
    Kind::named(name)?.installed(apps)
}

/// Whether `pkg` is an app of the kind called `name`: a known package, or one whose package gives it away.
pub fn is_kind(pkg: &str, name: &str) -> bool {
    let Some(kind) = Kind::named(name) else { return false };
    // The hint ends a part of the name (popupcalculator, calculator2), not just inside it: com.example.calcjournal is no
    // calculator.
    let ends = |part: &str| kind.hints.iter().any(|hint| part.trim_end_matches(|c: char| c.is_ascii_digit()).ends_with(hint));
    kind.pkgs.contains(&pkg) || pkg.to_lowercase().split('.').any(ends)
}

/// The query without "Google " before it and " app" after it.
fn stripped(query: &str) -> &str {
    let query = query.trim();
    let query = match query.split_once(char::is_whitespace) {
        Some((first, rest)) if first.eq_ignore_ascii_case("google") => rest.trim_start(),
        _ => query,
    };
    match query.rsplit_once(char::is_whitespace) {
        Some((rest, last)) if last.eq_ignore_ascii_case("app") => rest.trim_end(),
        _ => query,
    }
}

/// Up to three apps whose names come closest to `raw`, by shared words and spelling.
fn closest_apps<'a>(apps: &'a [PhoneApp], raw: &str) -> Vec<&'a PhoneApp> {
    let want: Vec<char> = key(raw).chars().collect();
    let words = raw.split(|c| !is_name_char(c)).filter(|word| word.chars().count() >= 3).map(key).collect::<Vec<_>>();
    let score = |app: &PhoneApp| {
        let label = key(&app.label);
        let pkg = key(&app.pkg);
        let shared = words.iter().any(|word| label.contains(word) || pkg.contains(word));
        let label: Vec<char> = label.chars().collect();
        let longest = want.len().max(label.len()).max(1);
        bounded_distance(&want, &label, longest).whole as f64 / longest as f64 - if shared { 0.5 } else { 0.0 }
    };
    let mut scored: Vec<_> = apps.iter().map(|app| (score(app), app)).filter(|(score, _)| *score <= 0.5).collect();
    scored.sort_by(|a, b| a.0.total_cmp(&b.0));
    scored.into_iter().take(3).map(|(_, app)| app).collect()
}

/// The app `query` names: its package exactly, else its name exactly, then a known name for it ("Google Maps", "Play
/// Store"), then the same for the name without "Google " or " app", then names that start with it, then names that hold
/// it, then the phone's app of that kind ("notes", "browser"). Several at one level is an error listing them, so the
/// agent picks by package; none lists the closest names.
pub fn resolve_app(apps: &[PhoneApp], query: &str) -> Result<Found, String> {
    let raw = query.trim();
    let mut wants = vec![key(raw)];
    if wants[0].is_empty() {
        return Err(r#"Say which app: its name, such as "Settings", or its package name."#.into());
    }
    let is = |app: &PhoneApp| Ok(Found { app: app.clone(), note: None });
    if let Some(app) = apps.iter().find(|app| app.pkg.eq_ignore_ascii_case(raw)) {
        return is(app);
    }
    let short = key(stripped(raw));
    if !short.is_empty() && short != wants[0] {
        wants.push(short);
    }
    // One app that fits is the answer; several are listed.
    let only = |fits: &dyn Fn(&PhoneApp) -> bool| match apps.iter().filter(|app| fits(app)).collect::<Vec<_>>()[..] {
        [] => None,
        [app] => Some(is(app)),
        ref found => Some(Err(format!(
            "Several apps match \"{raw}\": {}. Call open_app again with the package name of the one you mean.",
            listed(found)
        ))),
    };
    // The name as given, exactly or as a known name, before the name without "Google " or " app".
    for want in &wants {
        if let Some(found) = only(&|app| key(&app.label) == *want) {
            return found;
        }
        if let Some(app) = alias(want).and_then(|pkg| apps.iter().find(|app| app.pkg == pkg)) {
            return is(app);
        }
    }
    let starts = |app: &PhoneApp, want: &str| key(&app.label).starts_with(want);
    let holds = |app: &PhoneApp, want: &str| key(&app.label).contains(want) || key(&app.pkg).contains(want);
    for level in [&starts as &dyn Fn(&PhoneApp, &str) -> bool, &holds] {
        for want in &wants {
            if let Some(found) = only(&|app| level(app, want)) {
                return found;
            }
        }
    }
    for want in &wants {
        let kind = KINDS.iter().find(|kind| kind.words.contains(&want.as_str()));
        if let Some((kind, app)) = kind.and_then(|kind| Some((kind, kind.installed(apps)?))) {
            let note = format!("No app is called \"{raw}\"; opened {} ({}), the phone's {}", app.label, app.pkg, kind.name);
            return Ok(Found { app: app.clone(), note: Some(note) });
        }
    }
    let close = closest_apps(apps, raw);
    let close = if close.is_empty() { String::new() } else { format!(" Closest: {}.", listed(&close)) };
    Err(format!("No app on the phone matches \"{raw}\".{close} Call list_apps to see what is installed."))
}

/// A package for `query` without the app list: a package name as given, else a well-known app's.
pub fn known_package(query: &str) -> Option<String> {
    let raw = query.trim();
    let is_word = |part: &str| !part.is_empty() && part.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'_');
    if raw.starts_with(|c: char| c.is_ascii_alphabetic()) && raw.contains('.') && raw.split('.').all(is_word) {
        return Some(raw.into());
    }
    alias(&key(raw)).or_else(|| alias(&key(stripped(raw)))).map(str::to_owned)
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;

    fn apps(list: &[(&str, &str)]) -> Vec<PhoneApp> {
        parse_apps(Some(&list.iter().map(|(pkg, label)| json!({ "pkg": pkg, "label": label })).collect()))
    }

    fn phone() -> Vec<PhoneApp> {
        apps(&[
            (MAPS, "Maps"),
            ("com.notion.id", "Notion"),
            ("com.oneplus.calculator", "Calculator"),
            ("com.coloros.alarmclock", "Clock"),
            (CHROME, "Chrome"),
            (PLAY, "Google Play Store"),
            ("com.example.mycalc", "Sums"),
        ])
    }

    #[test]
    fn a_name_finds_its_app() {
        let phone = phone();
        for (query, pkg) in [
            ("Google Maps", MAPS),
            ("Maps app", MAPS),
            ("Google Chrome", CHROME),
            ("com.android.CHROME", CHROME),
            ("Play Store", PLAY),
            ("calculator", "com.oneplus.calculator"),
            ("clock", "com.coloros.alarmclock"),
            ("Nótion", "com.notion.id"),
            ("noti", "com.notion.id"),
        ] {
            let found = resolve_app(&phone, query).expect(query);
            assert_eq!((found.app.pkg.as_str(), found.note), (pkg, None), "{query}");
        }
    }

    #[test]
    fn a_known_name_as_given_comes_before_the_name_without_google() {
        let two = apps(&[("com.other.maps", "Maps"), (MAPS, "Navigation")]);
        assert_eq!(resolve_app(&two, "Google Maps").map(|found| found.app.pkg).as_deref(), Ok(MAPS));
        assert_eq!(resolve_app(&two, "Maps").map(|found| found.app.pkg).as_deref(), Ok("com.other.maps"));
    }

    #[test]
    fn a_kind_of_app_finds_the_installed_one_and_says_so() {
        let notes = resolve_app(&phone(), "Notes").expect("a notes app");
        assert_eq!(notes.app.label, "Notion");
        assert_eq!(notes.note.as_deref(), Some("No app is called \"Notes\"; opened Notion (com.notion.id), the phone's notes app"));
        assert_eq!(resolve_app(&phone(), "browser").map(|found| found.app.pkg).as_deref(), Ok(CHROME));
        let sums = apps(&[("com.example.mycalc", "Sums")]);
        assert_eq!(app_of_kind(&sums, "calculator"), sums.first());

        for (pkg, is) in [("com.example.calcjournal", false), ("com.example.calculator2", true), ("com.oneplus.calculator", true)] {
            assert_eq!(is_kind(pkg, "calculator"), is, "{pkg}");
        }
    }

    #[test]
    fn several_or_none_are_listed() {
        let error = |query: &str| resolve_app(&phone(), query).expect_err(query);
        assert_eq!(
            error("Notoin"),
            "No app on the phone matches \"Notoin\". Closest: Notion (com.notion.id). Call list_apps to see what is installed."
        );
        assert!(error("Calculater").contains("Closest: Calculator (com.oneplus.calculator)"));
        assert!(
            error("C").starts_with("Several apps match \"C\": Calculator (com.oneplus.calculator), Chrome (com.android.chrome), Clock")
        );
        assert!(error(" - ").starts_with("Say which app"));
    }

    #[test]
    fn a_package_is_known_without_the_app_list() {
        for (query, pkg) in [("org.x.y_1", Some("org.x.y_1")), ("Google Maps app", Some(MAPS)), ("a..b", None), ("Sums", None)] {
            assert_eq!(known_package(query).as_deref(), pkg, "{query}");
        }
    }
}
