//! What a running answer has shown so far: persona bubbles and the steps between them.

use calm_types::protocol::ChatStep;

#[derive(Clone, Debug, PartialEq)]
pub enum LiveItem {
    Text(String),
    Step { step_id: String, step: ChatStep },
}

#[derive(Clone, Debug, PartialEq)]
pub enum StreamEvent {
    /// More of the answer; `bubble` starts a new one.
    Delta {
        text: String,
        bubble: bool,
    },
    Step {
        step_id: String,
        step: ChatStep,
    },
}

pub fn apply_stream_event(items: &mut Vec<LiveItem>, event: StreamEvent) {
    match event {
        StreamEvent::Delta { text, bubble } => match items.last_mut() {
            Some(LiveItem::Text(last)) if !bubble => last.push_str(&text),
            _ => items.push(LiveItem::Text(text)),
        },
        StreamEvent::Step { step_id, step } => {
            let old = items.iter_mut().find(|item| matches!(item, LiveItem::Step { step_id: id, .. } if *id == step_id));
            let item = LiveItem::Step { step_id, step };
            match old {
                Some(old) => *old = item,
                None => items.push(item),
            }
        }
    }
}
