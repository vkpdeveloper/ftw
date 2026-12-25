//! Apps on this computer that can open a kind of file, for the Open with menu: the order they are
//! listed in, and reading a Linux desktop's own lists.

use std::cmp::Reverse;
use std::collections::HashSet;

/// `id` is the app's path: an .app bundle on macOS, a .desktop file on Linux.
#[derive(Clone, Debug, PartialEq, Eq, serde::Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ComputerApp {
    pub id: String,
    pub name: String,
    pub is_default: bool,
}

/// The default app first, then the rest by name, each name once.
pub fn order_apps(mut apps: Vec<ComputerApp>) -> Vec<ComputerApp> {
    apps.sort_by_cached_key(|app| (Reverse(app.is_default), app.name.to_lowercase()));
    let mut seen = HashSet::new();
    apps.retain(|app| seen.insert(app.name.clone()));
    apps
}

/// Desktop ids listed for `mime` in one mimeinfo.cache.
pub fn ids_for_mime<'a>(cache: &'a str, mime: &str) -> Vec<&'a str> {
    let listed = cache.lines().find_map(|line| line.strip_prefix(mime)?.strip_prefix('='));
    listed.into_iter().flat_map(|ids| ids.split(';')).map(str::trim).filter(|id| !id.is_empty()).collect()
}

/// The `Name=` of a desktop entry, or `None` when it is hidden.
pub fn desktop_entry_name(entry: &str) -> Option<&str> {
    let main = entry.lines().map(str::trim).skip_while(|line| *line != "[Desktop Entry]").skip(1).take_while(|line| !line.starts_with('['));
    let mut name = None;
    for line in main {
        if line == "Hidden=true" {
            return None;
        }
        name = name.or(line.strip_prefix("Name="));
    }
    name
}

/// The type to ask for when no app lists `mime`: any text opens in a text editor.
pub fn wider_mime(mime: &str) -> Option<&'static str> {
    (mime.starts_with("text/") && mime != "text/plain").then_some("text/plain")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_default_app_leads_and_copies_of_one_app_show_once() {
        let app = |id: &str, name: &str, is_default| ComputerApp { id: id.into(), name: name.into(), is_default };
        let apps = order_apps(vec![
            app("/Applications/Zed.app", "Zed", false),
            app("/System/Cryptexes/Safari.app", "Safari", false),
            app("/Applications/iTerm.app", "iTerm", false),
            app("/System/Applications/Preview.app", "Preview", true),
            app("/Applications/Safari.app", "Safari", false),
        ]);
        assert_eq!(apps.iter().map(|a| a.name.as_str()).collect::<Vec<_>>(), ["Preview", "iTerm", "Safari", "Zed"]);
        assert_eq!(apps[2].id, "/System/Cryptexes/Safari.app");
    }

    #[test]
    fn mime_caches_give_the_ids_for_that_type_only() {
        let cache = "[MIME Cache]\nimage/jpeg=org.gnome.eog.desktop;gimp.desktop;\nimage/jpeg2000=other.desktop;\n";
        assert_eq!(ids_for_mime(cache, "image/jpeg"), ["org.gnome.eog.desktop", "gimp.desktop"]);
        assert!(ids_for_mime(cache, "image/png").is_empty());
    }

    #[test]
    fn a_desktop_entry_gives_its_main_name_and_none_when_hidden() {
        let entry = "[Desktop Entry]\nName=Image Viewer\nName[de]=Bildbetrachter\n[Desktop Action new]\nName=New Window\n";
        assert_eq!(desktop_entry_name(entry), Some("Image Viewer"));
        assert_eq!(desktop_entry_name("[Desktop Entry]\nName=Gone\nHidden=true\n"), None);
    }
}
