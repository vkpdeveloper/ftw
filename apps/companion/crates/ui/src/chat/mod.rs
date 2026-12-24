//! The parts of a conversation with the assistant: its rows, the thinking steps, attachments and the composer.

mod composer;
mod files;
mod work;

use std::collections::HashMap;
use std::path::PathBuf;

use calm_types::Millis;
use calm_types::protocol::{ChatMessage, ChatStep};

pub use composer::{Compose, Composer};
pub use files::{Draft, draft_attachment, file_size};

/// What the chat's parts remember between draws.
#[derive(Default)]
pub(crate) struct ChatParts {
    /// Which blocks of steps are open, by key.
    folds: HashMap<String, work::Fold>,
    /// Photos this computer sent, by attachment id, so they show before the phone has a thumbnail.
    sent: HashMap<String, PathBuf>,
}

/// One row of the conversation, as the phone groups it: a message, or the steps before an answer.
#[derive(Clone, Debug, PartialEq)]
pub enum ChatRow<'a> {
    Message { key: String, message: &'a ChatMessage, streaming: bool },
    Work { key: String, steps: Vec<&'a ChatStep>, started_at: Millis, ended_at: Millis, live: bool },
}

impl ChatRow<'_> {
    pub fn key(&self) -> &str {
        match self {
            Self::Message { key, .. } | Self::Work { key, .. } => key,
        }
    }
}

fn time_of(message: &ChatMessage) -> Millis {
    match message {
        ChatMessage::User { time, .. } | ChatMessage::Assistant { time, .. } | ChatMessage::Step { time, .. } => *time,
    }
}

/// Groups steps into blocks and keys rows by turn, so a live turn and the saved one that replaces it keep the same
/// keys and do not animate twice. `live_from` is where the messages of the running turn start.
pub fn chat_rows(messages: &[ChatMessage], live_from: Option<usize>, busy: bool) -> Vec<ChatRow<'_>> {
    let mut rows = Vec::new();
    let mut turn = "start".to_owned();
    let (mut works, mut answers) = (0, 0);
    let mut before: Option<&ChatMessage> = None;
    let mut at = 0;
    while at < messages.len() {
        let run = messages[at..].iter().map_while(|message| match message {
            ChatMessage::Step { step, .. } => Some(step),
            _ => None,
        });
        let steps: Vec<_> = run.collect();
        if !steps.is_empty() {
            let end = at + steps.len();
            let next = messages.get(end);
            let asked = before.filter(|message| matches!(message, ChatMessage::User { .. }));
            rows.push(ChatRow::Work {
                key: format!("{turn}:w{works}"),
                steps,
                started_at: time_of(asked.unwrap_or(&messages[at])),
                ended_at: time_of(next.unwrap_or(&messages[end - 1])),
                live: next.is_none() && busy,
            });
            works += 1;
            at = end;
            continue;
        }
        let message = &messages[at];
        let key = if matches!(message, ChatMessage::User { .. }) {
            turn = format!("u{at}");
            (works, answers) = (0, 0);
            turn.clone()
        } else {
            answers += 1;
            format!("{turn}:a{}", answers - 1)
        };
        let answer = matches!(message, ChatMessage::Assistant { .. });
        let streaming = answer && busy && at + 1 == messages.len() && live_from.is_some_and(|from| at >= from);
        rows.push(ChatRow::Message { key, message, streaming });
        before = Some(message);
        at += 1;
    }
    // Sent, and nothing came back yet.
    if let Some(ChatMessage::User { time, .. }) = messages.last().filter(|_| busy) {
        rows.push(ChatRow::Work { key: format!("{turn}:w0"), steps: Vec::new(), started_at: *time, ended_at: 0, live: true });
    }
    rows
}

#[cfg(test)]
mod tests {
    use calm_types::protocol::{StepKind, StepState};

    use super::*;

    fn user(time: Millis) -> ChatMessage {
        ChatMessage::User { text: "hi".into(), time, attachments: None }
    }
    fn answer(time: Millis) -> ChatMessage {
        ChatMessage::Assistant { text: "yes".into(), time, sources: None }
    }
    fn step(time: Millis) -> ChatMessage {
        ChatMessage::Step { time, step: ChatStep { kind: StepKind::Tool, label: "Look".into(), detail: None, state: StepState::Done } }
    }

    /// `key`, then for steps how many, from when to when and `live`; for a message whether it is `streaming`.
    fn told(messages: &[ChatMessage], live_from: Option<usize>, busy: bool) -> Vec<String> {
        chat_rows(messages, live_from, busy)
            .into_iter()
            .map(|row| match row {
                ChatRow::Message { key, streaming, .. } => format!("{key}{}", if streaming { " streaming" } else { "" }),
                ChatRow::Work { key, steps, started_at, ended_at, live } => {
                    format!("{key} {}@{started_at}-{ended_at}{}", steps.len(), if live { " live" } else { "" })
                }
            })
            .collect()
    }

    #[test]
    fn steps_group_between_messages_and_a_live_turn_keeps_its_keys() {
        assert_eq!(told(&[user(10)], Some(0), true), ["u0", "u0:w0 0@10-0 live"]);
        assert_eq!(told(&[user(10), step(12), step(14)], Some(0), true), ["u0", "u0:w0 2@10-14 live"]);
        assert_eq!(told(&[user(10), step(12), answer(20)], Some(0), true), ["u0", "u0:w0 1@10-20", "u0:a0 streaming"]);
        assert_eq!(told(&[user(10), step(12), answer(20)], None, false), ["u0", "u0:w0 1@10-20", "u0:a0"]);
        assert_eq!(
            told(&[step(1), answer(2), user(3), answer(4), step(5), answer(6), user(7)], None, false),
            ["start:w0 1@1-2", "start:a0", "u2", "u2:a0", "u2:w0 1@5-6", "u2:a1", "u6"]
        );
    }
}
