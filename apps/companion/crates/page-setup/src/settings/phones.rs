//! Settings > Phones: the paired ones, the relay, and adding another.

use std::time::Duration;

use calm_logic::buildshares::unshared_note;
use calm_logic::format::path_label;
use calm_logic::routes::RELAY_OTHER_ACCOUNT;
use calm_logic::time::time_ago;
use calm_types::bridge::PhoneSummary;
use calm_types::{Action, Millis, WindowKind};
use calm_ui::icons::ADD_01;
use calm_ui::kit::Parts;
use calm_ui::{Look, Ui, motion, now};
use rune::{Cx, El, Tx, col, el, row};

use super::{here, here_mut};
use crate::pairing;
use crate::parts::{note, swaps, told};

const NO_KEYS: &str = "There is no safe place to keep the pairing key.";

pub fn section(ui: &Ui, look: Look, cx: &Cx<Ui>) -> El {
    let snap = &ui.snap;
    let now = now(cx, snap.phones.iter().any(|phone| !phone.connected).then(|| Duration::from_secs(30)));
    let mut rows: Vec<El> = snap.phones.iter().map(|phone| phone_row(ui, look, phone, now)).collect();
    rows.extend(snap.notes.usb.as_deref().map(|usb| told(look, "USB cable", usb, None)));
    if snap.keys_available {
        rows.push(relay(ui, look));
        rows.push(look.row("Add a phone").leading(look.icon(&ADD_01, 18.0)).on_press(pairing::add).el().key("add-phone"));
    } else {
        rows.push(told(look, "Pairing is off", snap.notes.keys.as_deref().unwrap_or(NO_KEYS), None));
    }
    look.group("Phones", rows)
}

fn phone_row(ui: &Ui, look: Look, phone: &PhoneSummary, now: Millis) -> El {
    let id = &phone.id;
    let asking = here(ui).unpair.as_ref() == Some(id);
    let detail = if asking {
        format!("{} will need to pair again. History on this computer stays.", phone.name)
    } else if phone.connected {
        format!("{}, connected", path_label(phone.path))
    } else {
        let way = phone.path.map_or("Away", |path| path_label(Some(path)));
        format!("{way}, last seen {}", time_ago(phone.last_seen, now).to_lowercase())
    };
    let ask = |asks: Option<String>| move |ui: &mut Ui| here_mut(ui).unpair = asks.clone();
    let trailing = if asking {
        let phone_id = id.clone();
        row().gap(8.0).child(look.pill("Keep").key(format!("keep-{id}")).on_press(ask(None))).child(
            look.pill_on("Unpair", true).key(format!("unpair-now-{id}")).on_press(move |ui: &mut Ui| {
                here_mut(ui).unpair = None;
                ui.act(WindowKind::Main, Action::Unpair { phone_id: phone_id.clone() });
            }),
        )
    } else {
        look.pill("Unpair").key(format!("unpair-{id}")).on_press(ask(Some(id.clone())))
    };
    let dot = el().size(8.0, 8.0).radius(4.0).fill(if phone.connected { look.ink } else { look.ink_at(0.25) });
    // Said once, under the phone: what its build leaves out, so the missing pages make sense.
    let without = unshared_note(phone.unshared.as_deref().unwrap_or_default());
    motion::row(col().key(format!("phone-{id}")).w_full(), 0)
        .child(
            look.row(phone.name.as_str())
                .detail(detail)
                .leading(dot)
                .trailing(swaps(trailing, &format!("phone-buttons-{id}"), asking))
                .el(),
        )
        .maybe(without.map(|without| note(look, 38.0, without)))
}

fn relay(ui: &Ui, look: Look) -> El {
    let relay = &ui.snap.relay;
    let act = |label: &str, action: fn() -> Action| {
        look.pill(label).key("relay").on_press(move |ui: &mut Ui, _: &mut Tx| ui.act(WindowKind::Main, action()))
    };
    let line = look.row("Relay");
    let line = if relay.signing_in {
        line.detail("Continue in your browser").trailing(act("Cancel", || Action::RelayCancel))
    } else if let Some(email) = relay.email.as_deref().filter(|email| !email.is_empty()) {
        line.detail(email).trailing(act("Sign out", || Action::RelaySignOut))
    } else {
        line.trailing(act("Sign in with Google", || Action::RelaySignIn))
    };
    let problem = if relay.other_account == Some(true) { Some(format!("{RELAY_OTHER_ACCOUNT}.")) } else { relay.error.clone() };
    col().w_full().child(line.el()).maybe(problem.filter(|_| !relay.signing_in).map(|problem| note(look, 18.0, problem)))
}
