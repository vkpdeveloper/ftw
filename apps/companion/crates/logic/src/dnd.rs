//! What the phone's Do not disturb means for this computer.

use calm_types::protocol::DeviceStatus;

/// The phone's Do not disturb has put this computer on Do not disturb too: Sync Do not disturb is
/// on, as it always was for older phones. Nothing from the phone gets a banner then; the
/// Notifications page still lists it all.
pub fn quiet_with_phone(device: Option<&DeviceStatus>) -> bool {
    device.is_some_and(|d| d.dnd && d.dnd_sync != Some(false))
}

/// Whether the phone's Do not disturb keeps a notification's banner back; `silenced` is what the
/// phone said of it. With sync off, Show during Do not disturb lets every one through; without it,
/// only what the phone's Do not disturb let through gets a banner here too.
pub fn held_by_phone_dnd(device: Option<&DeviceStatus>, silenced: Option<bool>) -> bool {
    let Some(on) = device.filter(|d| d.dnd) else { return false };
    quiet_with_phone(device) || (on.dnd_show != Some(true) && silenced != Some(false))
}

#[cfg(test)]
mod tests {
    use calm_types::protocol::Ringer;

    use super::*;

    fn device(dnd: bool, dnd_sync: Option<bool>, dnd_show: Option<bool>) -> DeviceStatus {
        DeviceStatus { battery: Some(50), charging: false, ringer: Ringer::Normal, dnd, dnd_sync, dnd_show }
    }

    #[test]
    fn quiets_this_computer_when_synced_and_for_older_phones_that_do_not_say() {
        let quiet = |dnd, sync| quiet_with_phone(Some(&device(dnd, sync, None)));
        assert!(quiet(true, Some(true)) && quiet(true, None));
        assert!(!quiet(true, Some(false)) && !quiet(false, Some(true)));
        assert!(!quiet_with_phone(None));
    }

    #[test]
    fn holds_every_banner_while_synced_else_what_the_phone_silenced_unless_all_may_show() {
        let held = |sync, show, silenced| held_by_phone_dnd(Some(&device(true, sync, show)), silenced);
        assert!(held(Some(true), None, Some(false)));
        assert!(held(None, None, None));
        assert!(!held(Some(false), Some(true), Some(true)));
        assert!(held(Some(false), Some(false), Some(true)));
        assert!(held(Some(false), Some(false), None));
        assert!(!held(Some(false), Some(false), Some(false)));
        assert!(!held_by_phone_dnd(Some(&device(false, Some(true), None)), Some(true)));
        assert!(!held_by_phone_dnd(None, None));
    }
}
