//! What a notification says, one reading for each thing that is kept on its own.

use std::collections::HashMap;
use std::sync::LazyLock;

use calm_logic::textmatch::{is_letter, is_word_char};
use calm_types::Millis;
use calm_types::protocol::LoggedNotif;
use regex::RegexSet;

/// One thing a notification said: a message of a conversation, a line of a bundled one, or the whole of
/// a plain one.
pub struct Reading {
    pub title: String,
    pub sender: Option<String>,
    pub text: String,
    /// When it was sent, or posted.
    pub time: Millis,
    /// `time` is the message's own, so it stays the same when the app posts it again.
    pub sent: bool,
    /// Written by the phone's owner.
    pub me: bool,
    /// Only says that a message was deleted ([`is_deleted_note`]).
    pub note: bool,
    pub key: ReadingKey,
}

/// What makes it the same reading when it comes again, with the text as it is kept.
pub enum ReadingKey {
    Message { thread: String },
    Line { nth: usize },
    Whole,
}

/// Categories whose bundled lines are messages, each kept on its own.
const LINE_BY_LINE: [&str; 3] = ["msg", "email", "social"];

/// Everything `notif` says, oldest first.
pub fn readings(notif: &LoggedNotif, now: Millis) -> Vec<Reading> {
    let posted = if notif.time == 0 { now } else { notif.time };
    let filled = |text: &Option<String>| text.clone().filter(|text| !text.is_empty());
    let messages = notif.messages.iter().flatten().filter(|message| !message.text.is_empty() || !message.sender.is_empty());
    let messages: Vec<_> = messages.collect();
    if !messages.is_empty() {
        let group = notif.conversation.as_ref().filter(|chat| chat.group);
        let title = group.and_then(|chat| filled(&chat.title)).unwrap_or_else(|| notif.title.clone());
        let thread = notif.conversation.as_ref().map(|chat| &chat.id).filter(|id| !id.is_empty()).unwrap_or(&notif.key);
        let read = messages.into_iter().map(|message| Reading {
            title: title.clone(),
            sender: Some(message.sender.clone()).filter(|sender| !sender.is_empty()),
            text: message.text.clone(),
            time: if message.time == 0 { posted } else { message.time },
            sent: message.time != 0,
            me: message.me == Some(true),
            note: is_deleted_note(&message.text),
            key: ReadingKey::Message { thread: thread.clone() },
        });
        return read.collect();
    }
    let (title, text) = (&notif.title, notif.text.as_str());
    let lines: Vec<_> = notif.lines.iter().flatten().filter(|line| !line.trim().is_empty()).collect();
    let plain = |text: String, key| Reading {
        title: title.clone(),
        sender: None,
        time: posted,
        sent: false,
        me: false,
        note: is_deleted_note(&text),
        text,
        key,
    };
    if !lines.is_empty() && notif.category.as_deref().is_some_and(|category| LINE_BY_LINE.contains(&category)) {
        // The same words twice are two messages: the second one's place among them tells it apart.
        let mut seen = HashMap::new();
        let read = lines.iter().map(|line| {
            let count = seen.entry(line.as_str()).or_insert(0);
            let nth = *count;
            *count += 1;
            plain(line.to_string(), ReadingKey::Line { nth })
        });
        let mut read: Vec<_> = read.collect();
        // Its own text is the newest line, or a count of them ("3 new messages"); anything else is kept too.
        if !text.is_empty() && !text.contains(|c: char| c.is_ascii_digit()) && !lines.iter().any(|line| line.contains(text)) {
            read.push(plain(text.into(), ReadingKey::Whole));
        }
        return read;
    }
    let rest = lines.into_iter().map(String::as_str).filter(|line| !text.contains(line));
    let whole = [text].into_iter().filter(|text| !text.is_empty()).chain(rest).collect::<Vec<_>>().join("\n");
    if title.is_empty() && whole.is_empty() { Vec::new() } else { vec![plain(whole, ReadingKey::Whole)] }
}

/// What chat apps put in place of a message that was deleted, in the languages most likely here. An app
/// or language this does not know still loses nothing: the message stays as it came, and the note is
/// one more row.
static DELETED_NOTES: LazyLock<RegexSet> = LazyLock::new(|| {
    let notes = [
        "(?:this|the|a) (?:message|photo|video) (?:was|has been|is) (?:deleted|unsent|removed)(?: (?:by|for) .{1,60})?",
        "(?:message|photo|video) (?:was )?(?:deleted|unsent|removed)",
        "(?:you|.{1,60}) (?:deleted|unsent|removed) (?:this|a|the) (?:message|photo|video)",
        "(?:यह|ये|इस) (?:मैसेज|मेसेज|संदेश|सन्देश)(?: को)? (?:डिलीट|हटा) (?:कर )?(?:दिया|किया|दी)(?: गया)?(?: (?:है|था))?",
        "(?:se eliminó este mensaje|este mensaje fue eliminado|mensaje eliminado|eliminaste este mensaje)",
        "(?:esta mensagem foi apagada|mensagem apagada|você apagou esta mensagem)",
        "(?:ce message a été supprimé|message supprimé|vous avez supprimé ce message)",
        "(?:diese nachricht wurde gelöscht|nachricht gelöscht|du hast diese nachricht gelöscht)",
        "(?:questo messaggio è stato eliminato|messaggio eliminato|hai eliminato questo messaggio)",
        "(?:pesan ini telah dihapus|pesan ini dihapus|anda telah menghapus pesan ini)",
        "(?:данное сообщение удалено|это сообщение удалено|сообщение удалено|вы удалили данное сообщение)",
        "(?:bu mesaj silindi|mesaj silindi)",
        "(?:تم حذف هذه الرسالة|حُذفت هذه الرسالة)",
    ];
    RegexSet::new(notes.map(|note| format!("^{note}$"))).expect("the patterns are right")
});

/// Whether `text` only says that a message was deleted: "🚫 This message was deleted", "Priya: This
/// message was deleted".
pub fn is_deleted_note(text: &str) -> bool {
    if text.is_empty() || text.chars().map(char::len_utf16).sum::<usize>() > 160 {
        return false;
    }
    let bare = |text: &str| {
        let text = text.trim_start_matches(|c| !is_letter(c) && !c.is_numeric()).trim_end_matches(|c| !is_word_char(c));
        text.split_whitespace().collect::<Vec<_>>().join(" ").to_lowercase()
    };
    let after = text.split_once(": ").filter(|(name, _)| !name.is_empty()).map(|(_, said)| said);
    [Some(text), after].into_iter().flatten().any(|said| DELETED_NOTES.is_match(&bare(said)))
}
