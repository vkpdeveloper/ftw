//! One turn: what was asked goes out, and the answer grows here until the phone has saved it.

use std::sync::Arc;
use std::time::Duration;

use calm_logic::stream_items::LiveItem;
use calm_types::bridge::Refused;
use calm_types::protocol::{AttachmentKind, ChatMessage};
use calm_types::requests::{ChatMessages, ChatSent, ChatsGet, ChatsList};
use calm_types::{Action, Millis, PushEvent, WindowKind};
use calm_ui::Ui;
use calm_ui::chat::Draft;
use rune::Tx;

use super::{Chats, Talk, page};

/// The message that went out, its files, and the chat as it was before it. That is held while the turn runs, so an
/// answer that already has part of the turn cannot show it twice.
#[derive(Clone)]
pub struct Pending {
    pub text: String,
    pub time: Millis,
    pub drafts: Vec<Draft>,
    pub before: Arc<Vec<ChatMessage>>,
}

impl Pending {
    pub fn message(&self) -> ChatMessage {
        ChatMessage::User { text: self.text.clone(), time: self.time, attachments: None }
    }
}

impl Talk {
    /// The chat as it is saved, or as it was before the running turn.
    pub fn settled<'a>(&'a self, saved: Option<&'a ChatMessages>) -> &'a [ChatMessage] {
        let messages = self.pending.as_ref().map(|turn| &*turn.before).or(saved.map(|saved| &saved.messages));
        messages.map(Vec::as_slice).unwrap_or_default()
    }

    /// The running turn: what was asked, and what has come of the answer.
    pub fn live(&self, now: Millis) -> Vec<ChatMessage> {
        let Some(pending) = &self.pending else { return Vec::new() };
        let answer = self.stream.items().iter().map(|item| match item {
            LiveItem::Text(text) => ChatMessage::Assistant { text: text.clone(), time: now, sources: None },
            LiveItem::Step { step, .. } => ChatMessage::Step { time: now, step: step.clone() },
        });
        [pending.message()].into_iter().chain(answer).collect()
    }
}

/// Deltas come far more often than frames, so they wait and the answer redraws once per frame.
pub fn on_stream(ui: &mut Ui, event: &PushEvent, tx: &mut Tx) {
    let Some(talk) = &mut page(ui).open else { return };
    let made = talk.made;
    if talk.stream.push(event) {
        ui.after(tx, Duration::ZERO, move |ui, tx| {
            let Some(talk) = page(ui).open.as_mut().filter(|talk| talk.made == made) else { return };
            let had = talk.stream.items().len();
            talk.stream.flush();
            // A new step or a new part of the answer is seen to arrive; growing text has a motion of its own.
            if talk.stream.items().len() != had {
                tx.animated();
            }
        });
    }
    tx.live_only();
}

/// Sends what the composer holds.
pub fn send(ui: &mut Ui, tx: &mut Tx) {
    let Some(talk) = &ui.page::<Chats>().open else { return };
    if talk.stream.busy() || !talk.compose.ready() {
        return;
    }
    let before = match (&talk.pending, &talk.chat_id) {
        // The turn before this one failed, and is left out.
        (Some(failed), _) => failed.before.clone(),
        (None, Some(id)) => {
            let saved = ui.query(&ChatsGet { chat_id: id.clone() });
            Arc::new(saved.ready().map(|saved| saved.messages.clone()).unwrap_or_default())
        }
        (None, None) => Arc::default(),
    };
    let time = tx.unix_ms();
    if let Some(talk) = &mut page(ui).open {
        let (text, drafts) = talk.compose.take();
        run(ui, tx, Pending { text, time, drafts, before });
    }
}

/// Sends the turn that failed once more.
pub fn retry(ui: &mut Ui, tx: &mut Tx) {
    let failed = page(ui).open.as_ref().filter(|talk| !talk.stream.busy()).and_then(|talk| talk.pending.clone());
    if let Some(turn) = failed {
        run(ui, tx, turn);
    }
}

fn run(ui: &mut Ui, tx: &mut Tx, turn: Pending) {
    let phone = ui.phone().map(|phone| phone.id.clone());
    let Some(talk) = &mut page(ui).open else { return };
    let tag = talk.stream.start();
    talk.pending = Some(turn.clone());
    talk.compose.problem = None;
    let (made, chat_id, text) = (talk.made, talk.chat_id.clone(), turn.text.clone());
    let paths = turn.drafts.iter().map(|draft| draft.path.clone()).collect();
    tx.scroll_to_bottom("chat-scroll");
    let sent = tag.clone();
    ui.ask(
        WindowKind::Main,
        |reply| Action::ChatSend { chat_id, text, paths, tag: sent, reply },
        move |ui, tx, answer: Result<ChatSent, Refused>| {
            tx.animated();
            let saved = match &answer {
                Ok(sent) if ui.phone().map(|phone| phone.id.clone()) == phone => {
                    save(ui, sent, turn);
                    Some(sent.chat_id.clone())
                }
                _ => None,
            };
            // The person may have gone on to another chat; this one is saved either way.
            let Some(talk) = page(ui).open.as_mut().filter(|talk| talk.made == made) else { return };
            talk.stream.flush();
            if talk.stream.finish(&tag, answer.as_ref().err()) && saved.is_some() {
                talk.stream.reset();
                talk.pending = None;
                talk.chat_id = saved;
            }
        },
    );
}

/// The finished turn goes straight into the chat, under its id, so a new chat keeps what it shows.
fn save(ui: &mut Ui, sent: &ChatSent, turn: Pending) {
    let messages = sent.messages.clone().unwrap_or_else(|| {
        let answer = ChatMessage::Assistant { text: sent.text.clone().unwrap_or_default(), time: calm_logic::time::now(), sources: None };
        vec![turn.message(), answer]
    });
    // The sent photos already show from this computer; those stay instead of being fetched back.
    if let Some(ChatMessage::User { attachments: Some(attachments), .. }) = messages.first() {
        let photos = attachments.iter().filter(|attachment| attachment.kind == AttachmentKind::Image);
        for (photo, draft) in photos.zip(turn.drafts.iter().filter(|draft| draft.image)) {
            ui.sent_photo(photo.id.clone(), draft.path.clone());
        }
    }
    let chat = ChatsGet { chat_id: sent.chat_id.clone() };
    let before = Arc::unwrap_or_clone(turn.before);
    ui.write_query(&chat, |_| ChatMessages { messages: before.into_iter().chain(messages).collect() });
    ui.reload(&ChatsList {});
}
