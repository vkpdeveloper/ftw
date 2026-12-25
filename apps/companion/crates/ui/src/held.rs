//! Replies and texts that wait for the phone while it is away.

use calm_logic::outbox::held_text;
use calm_types::action::Sent;
use calm_types::bridge::{Held, HeldSend, Refused};
use calm_types::{Action, WindowKind};
use rune::{El, Tx, row};

use crate::kit::Parts;
use crate::{Look, Ui};

impl Ui {
    /// What waits for the phone in view and `matches`, oldest first.
    pub fn held<'a>(&'a self, matches: impl Fn(&HeldSend) -> bool + 'a) -> impl Iterator<Item = &'a Held> {
        self.snap.held.iter().filter(move |held| matches(&held.send))
    }

    /// Sends a reply or a text now, or holds it until the phone is back when it is away. The answer says which.
    pub fn send_or_hold(
        &self,
        from: WindowKind,
        send: HeldSend,
        then: impl FnOnce(&mut Ui, &mut Tx, Result<Sent, Refused>) + Send + 'static,
    ) {
        self.ask(from, |reply| Action::ReplySend { send, reply }, then);
    }
}

impl Look {
    /// A held reply: its words, Send as Waits for the phone, and a way to let it go.
    pub fn held_reply(self, ui: &Ui, held: &Held) -> El {
        let phone = ui.phone().map(|phone| phone.name.as_str()).filter(|name| !name.is_empty()).unwrap_or("the phone");
        let id = held.id.clone();
        row()
            .key(format!("held-{}", held.id))
            .w_full()
            .gap(8.0)
            .center_y()
            .child(self.text(13.5, held_text(&held.send)).color(self.ink_at(0.8)).selectable(true).grow(1.0).min_w(0.0))
            .child(self.pill(format!("Waits for {phone}")).help(format!("Sends when {phone} is back")).press_if(false, |_: &mut Ui| {}))
            .child(
                self.pill("Don't send").key("drop").on_press(move |ui: &mut Ui| {
                    ui.ask(WindowKind::Main, |reply| Action::HeldDrop { id: id.clone(), reply }, |_, _, _| {})
                }),
            )
    }
}
