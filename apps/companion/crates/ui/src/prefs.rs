//! Small things a window remembers between runs (`localStorage` in the web app): the last page, the
//! notifications already seen, which texts were read here. The app loads them once and keeps each change.

use std::collections::HashMap;
use std::sync::Arc;

/// Keeps one change on disk, off the UI thread. `None` forgets the key.
pub type Keep = Arc<dyn Fn(&str, Option<&str>) + Send + Sync>;

#[derive(Default)]
pub struct Prefs {
    values: HashMap<String, String>,
    keep: Option<Keep>,
}

impl Prefs {
    pub fn new(values: HashMap<String, String>, keep: Keep) -> Self {
        Self { values, keep: Some(keep) }
    }

    pub fn get(&self, key: &str) -> Option<&str> {
        self.values.get(key).map(String::as_str)
    }

    pub fn set(&mut self, key: &str, value: Option<String>) {
        if self.values.get(key) == value.as_ref() {
            return;
        }
        if let Some(keep) = &self.keep {
            keep(key, value.as_deref());
        }
        match value {
            Some(value) => self.values.insert(key.to_owned(), value),
            None => self.values.remove(key),
        };
    }
}
