//! Opening Settings at one section, from a note elsewhere ("Change in Settings").

/// The section Settings scrolls to as it opens, once. `S` is the settings tree's section id.
#[derive(Clone, Copy, Debug)]
pub struct SettingsJump<S>(Option<S>);

impl<S> Default for SettingsJump<S> {
    fn default() -> Self {
        Self(None)
    }
}

impl<S> SettingsJump<S> {
    /// Set before opening Settings.
    pub fn to(&mut self, section: S) {
        self.0 = Some(section);
    }

    /// Read as Settings opens.
    pub fn take(&mut self) -> Option<S> {
        self.0.take()
    }
}
