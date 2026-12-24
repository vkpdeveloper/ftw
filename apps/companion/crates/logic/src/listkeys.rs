//! Keys on a list of rows.

use calm_types::bridge::OpenWhere;

/// The arrow keys on a list: the next or previous of `keys` from `current`, stopping at the ends.
/// With nothing picked yet, down picks the first and up the last.
pub fn step_key<'a, K: PartialEq>(keys: &'a [K], current: Option<&K>, down: bool) -> Option<&'a K> {
    let at = current.and_then(|current| keys.iter().position(|key| key == current));
    match at {
        None if down => keys.first(),
        None => keys.last(),
        Some(at) if down => keys.get(at + 1).or(keys.last()),
        Some(at) => keys.get(at.saturating_sub(1)),
    }
}

/// Which key to pick once `gone` leaves the list: the one after it, else the one before, else none.
pub fn key_after<'a, K: PartialEq>(keys: &'a [K], gone: &K) -> Option<&'a K> {
    let at = keys.iter().position(|key| key == gone)?;
    keys.get(at + 1).or_else(|| keys.get(at.checked_sub(1)?))
}

/// What can be done with a notification.
#[derive(Clone, Copy, Debug, Default)]
pub struct Can {
    pub app: bool,
    pub phone: bool,
    pub link: bool,
    pub reply: bool,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum EnterAction {
    Open(OpenWhere),
    Reply,
}

/// What Enter does on a notification: open it in its app on this computer, else on the phone, else
/// its link, else start a reply.
pub fn enter_action(can: Can) -> Option<EnterAction> {
    let order = [
        (can.app, EnterAction::Open(OpenWhere::App)),
        (can.phone, EnterAction::Open(OpenWhere::Phone)),
        (can.link, EnterAction::Open(OpenWhere::Link)),
        (can.reply, EnterAction::Reply),
    ];
    order.into_iter().find(|(can, _)| *can).map(|(_, action)| action)
}

#[derive(Clone, Copy, Debug, Default)]
pub struct KeyPress<'a> {
    pub key: &'a str,
    pub meta: bool,
    pub ctrl: bool,
    pub alt: bool,
    pub shift: bool,
}

/// The find shortcut: Cmd F on a Mac, Ctrl F elsewhere, with no other modifier.
pub fn is_find_key(press: KeyPress, mac: bool) -> bool {
    let (wanted, other) = if mac { (press.meta, press.ctrl) } else { (press.ctrl, press.meta) };
    press.key.eq_ignore_ascii_case("f") && wanted && !other && !press.alt && !press.shift
}

#[cfg(test)]
mod tests {
    use super::*;

    const KEYS: [&str; 3] = ["a", "b", "c"];

    #[test]
    fn arrows_step_through_and_stop_at_the_ends() {
        let step = |current: Option<&'static str>, down| step_key(&KEYS, current.as_ref(), down).copied();
        assert_eq!(step(Some("a"), true), Some("b"));
        assert_eq!(step(Some("c"), true), Some("c"));
        assert_eq!(step(Some("a"), false), Some("a"));
        assert_eq!(step(Some("b"), false), Some("a"));
        assert_eq!(step(None, true), Some("a"));
        assert_eq!(step(None, false), Some("c"));
        assert_eq!(step(Some("gone"), true), Some("a"));
        assert_eq!(step_key::<&str>(&[], None, true), None);
    }

    #[test]
    fn after_a_dismissal_the_next_one_is_picked_else_the_one_before() {
        assert_eq!(key_after(&KEYS, &"b"), Some(&"c"));
        assert_eq!(key_after(&KEYS, &"c"), Some(&"b"));
        assert_eq!(key_after(&["a"], &"a"), None);
        assert_eq!(key_after(&KEYS, &"gone"), None);
    }

    #[test]
    fn enter_opens_here_first_then_on_the_phone_then_the_link_then_a_reply() {
        let mut can = Can { app: true, phone: true, link: true, reply: true };
        assert_eq!(enter_action(can), Some(EnterAction::Open(OpenWhere::App)));
        can.app = false;
        assert_eq!(enter_action(can), Some(EnterAction::Open(OpenWhere::Phone)));
        can.phone = false;
        assert_eq!(enter_action(can), Some(EnterAction::Open(OpenWhere::Link)));
        can.link = false;
        assert_eq!(enter_action(can), Some(EnterAction::Reply));
        assert_eq!(enter_action(Can::default()), None);
    }

    #[test]
    fn find_is_cmd_f_on_a_mac_and_ctrl_f_elsewhere() {
        let f = KeyPress { key: "F", ..KeyPress::default() };
        assert!(is_find_key(KeyPress { meta: true, ..f }, true));
        assert!(!is_find_key(KeyPress { ctrl: true, ..f }, true));
        assert!(is_find_key(KeyPress { ctrl: true, ..f }, false));
        assert!(!is_find_key(KeyPress { meta: true, shift: true, ..f }, true));
        assert!(!is_find_key(KeyPress { key: "g", meta: true, ..f }, true));
    }
}
