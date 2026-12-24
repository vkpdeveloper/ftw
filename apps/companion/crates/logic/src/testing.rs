//! Shared by this crate's tests.

use calm_types::protocol::{Notif, PhoneEntry, SmsThread};

pub fn notif() -> Notif {
    Notif {
        key: "k".into(),
        pkg: "com.app".into(),
        app_name: "App".into(),
        title: "Title".into(),
        text: "Text".into(),
        time: 0,
        can_reply: false,
        actions: vec![],
        messages: None,
        silent: false,
        dnd_silenced: None,
        can_open: None,
        sub_text: None,
        category: None,
        color: None,
        picture: None,
        avatar: None,
        progress: None,
        conversation: None,
        replies: None,
        lines: None,
    }
}

pub fn thread(id: &str, time: i64, unread: bool) -> SmsThread {
    SmsThread {
        thread_id: id.into(),
        address: format!("+1 555 010{id}"),
        name: None,
        snippet: format!("old {id}"),
        time,
        unread,
        addresses: None,
        names: None,
        group: None,
    }
}

/// A phone file, with its name taken from the end of `path`.
pub fn file(path: &str) -> PhoneEntry {
    let name = path.rsplit('/').next().unwrap_or(path).into();
    PhoneEntry { name, path: path.into(), dir: false, size: 1, modified: 0, mime: None, added: None }
}
