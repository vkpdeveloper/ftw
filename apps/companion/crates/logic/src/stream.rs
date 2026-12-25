//! One streaming assistant answer at a time, and the words for one that failed.

use std::sync::atomic::{AtomicU64, Ordering};

use calm_types::bridge::{PushEvent, Refused};

use crate::stream_items::{LiveItem, StreamEvent, apply_stream_event};
use crate::time;

/// Collects a running answer's deltas and steps. They come far more often than frames, so they wait
/// for [`AssistantStream::flush`] and the answer redraws once per frame.
#[derive(Debug, Default)]
pub struct AssistantStream {
    tag: Option<String>,
    items: Vec<LiveItem>,
    waiting: Vec<StreamEvent>,
    busy: bool,
    error: Option<String>,
}

impl AssistantStream {
    /// Forgets the last answer and starts another. The tag goes with the request, and comes back on what the phone sends.
    pub fn start(&mut self) -> String {
        static NEXT: AtomicU64 = AtomicU64::new(0);
        let tag = format!("{}-{}", time::now(), NEXT.fetch_add(1, Ordering::Relaxed));
        *self = Self { tag: Some(tag.clone()), busy: true, ..Self::default() };
        tag
    }

    /// True when a frame should be asked for, to flush in.
    pub fn push(&mut self, event: &PushEvent) -> bool {
        let (tag, event) = match event {
            PushEvent::Delta { tag, text, bubble } => (tag, StreamEvent::Delta { text: text.clone(), bubble: *bubble }),
            PushEvent::Step { tag, step_id, step } => (tag, StreamEvent::Step { step_id: step_id.clone(), step: step.clone() }),
            _ => return false,
        };
        if self.tag.as_ref() != Some(tag) {
            return false;
        }
        self.waiting.push(event);
        self.waiting.len() == 1
    }

    pub fn flush(&mut self) {
        for event in std::mem::take(&mut self.waiting) {
            apply_stream_event(&mut self.items, event);
        }
    }

    /// The request tagged `tag` was answered or refused. False when another one runs by now.
    pub fn finish(&mut self, tag: &str, refused: Option<&Refused>) -> bool {
        if self.tag.as_deref() != Some(tag) {
            return false;
        }
        self.busy = false;
        self.error = refused.map(readable_error);
        true
    }

    pub fn reset(&mut self) {
        *self = Self::default();
    }

    pub fn items(&self) -> &[LiveItem] {
        &self.items
    }

    pub fn busy(&self) -> bool {
        self.busy
    }

    pub fn error(&self) -> Option<&str> {
        self.error.as_deref()
    }

    /// The answer's words, without its steps.
    pub fn text(&self) -> String {
        let texts = self.items.iter().filter_map(|item| match item {
            LiveItem::Text(text) => Some(text.as_str()),
            LiveItem::Step { .. } => None,
        });
        texts.collect::<Vec<_>>().join("\n\n")
    }
}

fn readable_error(refused: &Refused) -> String {
    match refused.code.as_str() {
        "denied" => "Sign in to the assistant on the phone first",
        "busy" => "The phone is still answering, try again in a moment",
        _ if refused.msg.is_empty() => "The phone did not respond",
        _ => &refused.msg,
    }
    .to_owned()
}

#[cfg(test)]
mod tests {
    use calm_types::protocol::{ChatStep, StepKind, StepState};

    use super::*;

    fn delta(tag: &str, text: &str, bubble: bool) -> PushEvent {
        PushEvent::Delta { tag: tag.into(), text: text.into(), bubble }
    }

    fn step(label: &str) -> ChatStep {
        ChatStep { kind: StepKind::Tool, label: label.into(), detail: None, state: StepState::Active }
    }

    fn stepped(tag: &str, label: &str) -> PushEvent {
        PushEvent::Step { tag: tag.into(), step_id: "s1".into(), step: step(label) }
    }

    #[test]
    fn deltas_join_their_bubble_and_a_step_changes_in_place() {
        let mut stream = AssistantStream::default();
        let t = &stream.start();
        for event in [
            delta(t, "Hel", false),
            delta(t, "lo", false),
            stepped(t, "Searching"),
            delta(t, "Found", true),
            stepped(t, "Searched"),
            delta(t, " it", false),
            delta(t, "Next", true),
        ] {
            stream.push(&event);
        }
        stream.flush();
        let shown = [
            LiveItem::Text("Hello".into()),
            LiveItem::Step { step_id: "s1".into(), step: step("Searched") },
            LiveItem::Text("Found it".into()),
            LiveItem::Text("Next".into()),
        ];
        assert_eq!(stream.items(), shown);
        assert_eq!(stream.text(), "Hello\n\nFound it\n\nNext");
    }

    #[test]
    fn deltas_wait_for_the_frame_and_ask_for_it_once() {
        let mut stream = AssistantStream::default();
        let tag = stream.start();
        assert!(stream.push(&delta(&tag, "a", false)));
        assert!(!stream.push(&delta(&tag, "b", false)));
        assert!(stream.items().is_empty());
        stream.flush();
        assert_eq!(stream.text(), "ab");
        assert!(stream.push(&delta(&tag, "c", false)));
        stream.reset();
        stream.flush();
        assert_eq!(stream.text(), "");
    }

    #[test]
    fn what_an_earlier_answer_still_sends_changes_nothing() {
        let mut stream = AssistantStream::default();
        let old = stream.start();
        let new = stream.start();
        assert_ne!(old, new);
        assert!(!stream.push(&delta(&old, "late", false)));
        assert!(!stream.finish(&old, None));
        assert!(stream.busy());
        assert!(stream.finish(&new, Some(&Refused { code: "denied".into(), msg: "x".into() })));
        assert_eq!((stream.busy(), stream.error()), (false, Some("Sign in to the assistant on the phone first")));
    }
}
