//! The history of phone notifications.

use std::sync::Arc;

use calm_logic::richnotif::{Opening, opening};
use calm_types::bridge::{HistoryPhone, OpenWhere};
use calm_types::protocol::Notif;
use serde_json::json;

use crate::engine::{Engine, Here};
use crate::phones::Paired;

fn history_phone(phone: &Paired) -> HistoryPhone {
    HistoryPhone { id: phone.id.clone(), name: phone.name() }
}

impl Engine {
    pub fn keep_in_history(&self, phone: &Paired, notif: &Notif) {
        self.parts().history.record(&history_phone(phone), notif.clone());
    }

    /// Takes over what the phone's own log has since the last time.
    pub fn take_notif_log(&self, phone: &Arc<Paired>) {
        let Some(peer) = phone.peer() else { return };
        let (history, of) = (self.parts().history.clone(), history_phone(phone));
        self.spawn(async move { history.take_log(&of, &peer).await });
    }

    /// Opens what a notification is about: on the phone, in its app or site here, or on a page of CalmOS.
    pub async fn open_notif(self: &Here, phone_id: &str, key: &str, target: OpenWhere) -> bool {
        let Some(phone) = self.phone(phone_id) else { return false };
        let live = phone.live();
        let Some(notif) = live.notifications.iter().find(|notif| notif.key == key) else { return false };
        match opening(notif, target, &live.features, |scheme| self.shell.opens_scheme(scheme)) {
            None => false,
            Some(Opening::Phone) => {
                let Some(peer) = phone.peer() else { return false };
                self.ask_phone(&peer, "notif.open", json!({ "key": key })).await.is_ok()
            }
            Some(Opening::Address(url)) => {
                self.shell.open_url(&url);
                true
            }
            Some(Opening::Page(view)) => {
                self.shell.come_forward();
                self.show_main(Some(view), None);
                true
            }
        }
    }
}
