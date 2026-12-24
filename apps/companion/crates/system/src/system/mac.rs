use std::io;
use std::path::Path;

use objc2_service_management::{SMAppService, SMAppServiceStatus};

use crate::machine::Machine;

/// The app itself as a login item, which is what Electron registers on macOS 13 and later.
pub async fn set_start_at_login(_machine: &dyn Machine, on: bool, _app: &Path) -> io::Result<()> {
    // SAFETY: plain calls on the shared service object, with no pointers of ours.
    let done = unsafe {
        let app = SMAppService::mainAppService();
        let is_on = app.status() == SMAppServiceStatus::Enabled;
        match (on, is_on) {
            (true, false) => app.registerAndReturnError(),
            (false, true) => app.unregisterAndReturnError(),
            _ => Ok(()),
        }
    };
    done.map_err(|error| io::Error::other(error.localizedDescription().to_string()))
}
