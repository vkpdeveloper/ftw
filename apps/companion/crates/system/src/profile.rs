//! The app's data folder, with the files the Electron app keeps there.

use std::fs;
use std::io;
use std::path::{Path, PathBuf};

use serde::Serialize;
use serde::de::DeserializeOwned;
use serde_json::ser::{PrettyFormatter, Serializer};

#[derive(Clone, Debug)]
pub struct Profile {
    dir: PathBuf,
}

impl Profile {
    pub fn new(dir: impl Into<PathBuf>) -> Self {
        Self { dir: dir.into() }
    }

    pub fn dir(&self) -> &Path {
        &self.dir
    }

    pub fn path(&self, name: &str) -> PathBuf {
        self.dir.join(name)
    }

    /// The file, or the default when it is missing or not what it should be.
    pub fn read_json<T: DeserializeOwned + Default>(&self, name: &str) -> T {
        fs::read(self.path(name)).ok().and_then(|text| serde_json::from_slice(&text).ok()).unwrap_or_default()
    }

    /// Writes through a temp file, so a crash never leaves half a file behind.
    pub fn write_json(&self, name: &str, value: &impl Serialize) -> io::Result<()> {
        let mut text = Vec::new();
        value.serialize(&mut Serializer::with_formatter(&mut text, PrettyFormatter::with_indent(b" ")))?;
        fs::create_dir_all(&self.dir)?;
        let temp = self.path(&format!("{name}.tmp"));
        fs::write(&temp, text)?;
        fs::rename(temp, self.path(name))
    }
}
