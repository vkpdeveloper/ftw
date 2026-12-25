//! The files CalmOS keeps in its data folder: the same names, places and text as the Electron app's.

use std::fs;
use std::io;
use std::path::{Path, PathBuf};

use calm_logic_host::settings::{SavedSettings, default_settings};
use calm_types::Millis;
use calm_types::bridge::{PathKind, Unshared};
use serde::de::DeserializeOwned;
use serde::{Deserialize, Serialize};
use serde_json::Value;

const PHONES_FILE: &str = "phones.json";
const SETTINGS_FILE: &str = "settings.json";

/// A phone this computer paired with, as `phones.json` keeps it.
#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PairedPhone {
    /// The fingerprint of its key.
    pub id: String,
    /// Hex.
    pub public_key: String,
    pub name: String,
    #[serde(default)]
    pub platform: String,
    #[serde(default)]
    pub paired_at: Millis,
    #[serde(default)]
    pub last_seen: Option<Millis>,
    #[serde(default)]
    pub last_path: Option<PathKind>,
    /// Every host that completed a handshake, most recent first.
    #[serde(default)]
    pub addresses: Vec<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub tailscale_name: Option<String>,
    /// What its build of CalmOS can't share at all, learned from its answers.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub unshared: Option<Vec<Unshared>>,
}

#[derive(Serialize)]
struct PhonesFile<'a> {
    phones: &'a [PairedPhone],
}

/// The data folder.
#[derive(Clone, Debug)]
pub struct Store {
    dir: PathBuf,
}

impl Store {
    pub fn new(dir: impl Into<PathBuf>) -> Self {
        Self { dir: dir.into() }
    }

    /// Where the file called `name` lives.
    pub fn path(&self, name: &str) -> PathBuf {
        self.dir.join(name)
    }

    /// What a JSON file holds, or `None` when it is missing or something else.
    pub fn read<T: DeserializeOwned>(&self, name: &str) -> Option<T> {
        serde_json::from_slice(&fs::read(self.path(name)).ok()?).ok()
    }

    /// Writes a JSON file with one space of indent.
    pub fn write(&self, name: &str, value: &impl Serialize) -> io::Result<()> {
        let mut text = Vec::new();
        let pretty = serde_json::ser::PrettyFormatter::with_indent(b" ");
        value.serialize(&mut serde_json::Serializer::with_formatter(&mut text, pretty))?;
        write_whole(&self.path(name), &text)
    }

    pub fn load_phones(&self) -> Vec<PairedPhone> {
        let saved: Value = self.read(PHONES_FILE).unwrap_or_default();
        let phones = saved["phones"].as_array().into_iter().flatten();
        // One entry this version can't read does not cost the other phones.
        phones.filter_map(|phone| PairedPhone::deserialize(phone).ok()).collect()
    }

    pub fn save_phones(&self, phones: &[PairedPhone]) -> io::Result<()> {
        self.write(PHONES_FILE, &PhonesFile { phones })
    }

    /// The settings, saved again at once so a new extension token is kept.
    pub fn load_settings(&self) -> SavedSettings {
        let text = fs::read_to_string(self.path(SETTINGS_FILE)).ok();
        let settings = SavedSettings::read(text.as_deref(), default_settings());
        if let Err(error) = self.save_settings(&settings) {
            eprintln!("settings: {error}");
        }
        settings
    }

    pub fn save_settings(&self, settings: &SavedSettings) -> io::Result<()> {
        write_whole(&self.path(SETTINGS_FILE), settings.write().as_bytes())
    }
}

/// Writes through a temp file so a crash never leaves half a file behind.
pub(crate) fn write_whole(path: &Path, text: &[u8]) -> io::Result<()> {
    if let Some(dir) = path.parent() {
        fs::create_dir_all(dir)?;
    }
    let temp = with_suffix(path, ".tmp");
    fs::write(&temp, text)?;
    fs::rename(temp, path)
}

pub(crate) fn with_suffix(path: &Path, suffix: &str) -> PathBuf {
    let mut name = path.as_os_str().to_owned();
    name.push(suffix);
    name.into()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testing::TempDir;

    #[test]
    fn phones_read_and_write_as_the_electron_app_does() {
        let dir = TempDir::new();
        let store = Store::new(dir.path());
        assert_eq!(store.load_phones(), []);
        let text = r#"{
 "phones": [
  {
   "id": "aa11",
   "publicKey": "00ff",
   "name": "Pixel",
   "platform": "android",
   "pairedAt": 1760000000000,
   "lastSeen": null,
   "lastPath": null,
   "addresses": []
  },
  {
   "id": "bb22",
   "publicKey": "01ff",
   "name": "Nord",
   "platform": "android",
   "pairedAt": 1760000000000,
   "lastSeen": 1760000000001,
   "lastPath": "tailscale",
   "addresses": [
    "100.90.1.2"
   ],
   "tailscaleName": "nord.tail1234.ts.net",
   "unshared": [
    "texts"
   ]
  }
 ]
}"#;
        fs::write(store.path(PHONES_FILE), text).unwrap();
        let phones = store.load_phones();
        assert_eq!((phones.len(), phones[1].last_path, phones[1].last_seen), (2, Some(PathKind::Tailscale), Some(1760000000001)));
        store.save_phones(&phones).unwrap();
        assert_eq!(fs::read_to_string(store.path(PHONES_FILE)).unwrap(), text);
        assert_eq!(fs::read_dir(dir.path()).unwrap().count(), 1, "no temp file is left");

        fs::write(store.path(PHONES_FILE), r#"{"phones":[{"name":"no key"},{"id":"a","publicKey":"b","name":"Old"}]}"#).unwrap();
        assert_eq!(store.load_phones().iter().map(|phone| phone.name.as_str()).collect::<Vec<_>>(), ["Old"]);
    }

    #[test]
    fn a_new_extension_token_is_kept() {
        let dir = TempDir::new();
        let store = Store::new(dir.path().join("new"));
        let first = store.load_settings();
        assert_eq!(store.load_settings().settings.extension_token, first.settings.extension_token);
    }
}
