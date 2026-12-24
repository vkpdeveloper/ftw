//! The open conversation: who it is with, its texts, and the field below them.

use std::path::Path;
use std::time::Duration;

use calm_logic::texts::thread_title;
use calm_types::protocol::{Contact, Feature};
use calm_types::requests::SmsMessages;
use calm_ui::icons::{CANCEL_01, IMAGE_01};
use calm_ui::kit::Skeleton;
use calm_ui::{ContactSearch, Load, Look, Parts, Ui, motion, now};
use rune::{Cx, El, FileDialogOptions, ScrollSpec, Tx, col, el, row};

use super::loaded::PAGE;
use super::{ADDRESS_FIELD, Messages, Open, TEXT_FIELD, bubbles, first_page, name_of, new_thread, send, show, talk, talk_made};
use crate::parts::{SINKS, field_pill, floating, opens, pasted_files, quiet, send_button};

/// Older texts are asked for when the first one shown is this near.
const NEAR_TOP: f32 = 900.0;
/// How tall the field for a new text is.
const FIELD: f32 = 48.0;
/// How long a page of older texts has to take its place before it is known whether the top is still near.
const PLACED: Duration = Duration::from_millis(120);

/// Pictures a text can carry, for the picker.
const PICTURES: [&str; 11] = ["png", "jpg", "jpeg", "gif", "webp", "bmp", "avif", "heic", "heif", "tif", "tiff"];

pub fn view(ui: &Ui, cx: &mut Cx<Ui>, look: Look, open: &Open, wide: bool) -> El {
    let state = ui.page::<Messages>();
    // The conversation comes in as one; only what arrives in it later moves by itself.
    let conversation = col().w_full().h_full().min_h(0.0).mount_whole();
    let conversation = conversation.child(header(ui, look, open, wide)).child(texts(ui, cx, look, open)).child(write(ui, look));
    opens(col().key(format!("talk-{}", state.talk.made)).w_full().h_full().min_h(0.0), wide).child(conversation)
}

fn header(ui: &Ui, look: Look, open: &Open, wide: bool) -> El {
    let talk = &ui.page::<Messages>().talk;
    let back = (!wide).then(|| {
        motion::pressable(el().key("back").px(8.0).py(4.0).radius(14.0))
            .role("button")
            .hover_group()
            .child(look.text(13.0, "Back").color(look.ink_at(0.6)).group_color(look.ink))
            .on_press(|ui: &mut Ui, tx: &mut Tx| show(ui, tx, None, false))
    });
    let who = if open.choosing() {
        let several = ui.has(Feature::Mms);
        let label = if several { "Names or numbers, split by commas" } else { "Name or phone number" };
        let box_ = field_pill(look, "text-address-field", talk.address.focused).h(40.0).px(16.0);
        let input = look
            .field_input(&talk.address, look.style(14.5), ADDRESS_FIELD, label, |ui: &mut Ui| &mut self::talk(ui).address)
            .h_full()
            .grow(1.0)
            .min_w(0.0)
            .on_input_change(search);
        box_.grow(1.0).min_w(0.0).child(input)
    } else {
        let under = match (open.group(), &open.thread.name) {
            (Some(people), _) => Some(format!("{} people", people.len())),
            (None, Some(_)) => Some(open.thread.address.clone()),
            _ => None,
        };
        let name = look.text(17.0, thread_title(&open.thread)).font(look.weight(17.0, 500.0)).role("heading").level(2);
        let name = if wide { name } else { name_of(name, &open.thread.thread_id) };
        col().grow(1.0).min_w(0.0).items_start().child(name).maybe(under.map(|words| quiet(look, 12.5, words)))
    };
    row().w_full().px(4.0).pb(12.0).pt(8.0).gap(8.0).center_y().maybe(back).child(who)
}

/// Several numbers, split by commas, start a group text; contacts match the one being typed.
fn search(ui: &mut Ui, tx: &mut Tx) {
    let typed = talk(ui).typed().to_owned();
    ContactSearch::look(ui, tx, &typed, |ui| &mut talk(ui).search);
}

fn texts(ui: &Ui, cx: &mut Cx<Ui>, look: Look, open: &Open) -> El {
    let talk = &ui.page::<Messages>().talk;
    let load = open.thread_id().map(|id| ui.query(&first_page(id)));
    if let Some(Load::Ready(answer)) = &load {
        talk.loaded.borrow_mut().take_newest(answer);
    }
    let list = bubbles::list(ui, look, open, now(cx, Some(Duration::from_secs(60))));
    let search = &talk.search;
    let denied = open.choosing() && search.denied;
    let contacts = search.contacts.as_deref().filter(|contacts| open.choosing() && !contacts.is_empty());
    let loading = matches!(load, Some(Load::Loading)) && list.is_none();
    // Texts open at the newest and stay there; contacts to pick from open at the first.
    // A viewport of their own each, as only a new one starts at its end.
    let newest = list.is_some() && contacts.is_none();
    let (key, scroll) = if newest { ("texts-scroll", ScrollSpec::stick_bottom()) } else { ("before-texts", ScrollSpec::default()) };
    let failed = load.as_ref().and_then(Load::failed).map(|why| look.empty("Could not load this conversation", &why.msg, None));
    // The texts lie on the window itself. They fade out under the header, and sink under the field at their end.
    let body = col().key(key).w_full().grow(1.0).min_h(0.0).scroll(scroll).px(4.0).pt(20.0).pb(FIELD + 16.0);
    body.clip_fade(0.0, 20.0, 0.0, SINKS)
        .on_near_top_if(NEAR_TOP, |ui: &mut Ui, near| {
            talk_near_top(ui, near);
            false
        })
        .maybe(failed)
        .maybe(loading.then(|| look.skeleton(Skeleton::Rows, 5)))
        .maybe(denied.then(|| look.empty("Contacts are not shared", "Allow contacts for CalmOS on the phone to search them here.", None)))
        .maybe(contacts.map(|contacts| people(look, contacts)))
        .maybe(list)
}

fn talk_near_top(ui: &mut Ui, near: bool) {
    talk(ui).near_top = near;
    if near {
        load_older(ui);
    }
}

/// Asks for the texts before the first one here. What is being read stays where it is when they come.
fn load_older(ui: &mut Ui) {
    if !ui.connected() {
        return;
    }
    let talk = talk(ui);
    let made = talk.made;
    let Some(thread_id) = talk.thread_id.clone() else { return };
    let loaded = talk.loaded.get_mut();
    let Some(before) = loaded.older_than() else { return };
    loaded.asking = true;
    ui.request(SmsMessages { thread_id, before: Some(before), limit: Some(PAGE) }, move |ui, tx, answer| {
        let Some(talk) = talk_made(ui, made) else { return };
        let Ok(answer) = answer else {
            // Asked again the next time the top comes near.
            talk.loaded.get_mut().asking = false;
            return;
        };
        if talk.loaded.get_mut().take_older(&answer.messages) {
            ui.after(tx, PLACED, move |ui, tx| {
                tx.live_only();
                if self::talk(ui).made == made && self::talk(ui).near_top {
                    load_older(ui);
                }
            });
        }
    });
}

fn people(look: Look, contacts: &[Contact]) -> El {
    let rows = contacts.iter().flat_map(|contact| {
        contact.numbers.iter().map(move |number| {
            let (name, to) = (contact.name.clone(), number.clone());
            let row = look.row(contact.name.as_str()).detail(number.as_str());
            row.on_press(move |ui: &mut Ui, tx: &mut Tx| choose(ui, tx, &name, &to)).el().key(format!("pick-{}-{number}", contact.name))
        })
    });
    look.group("", rows).key("people")
}

/// A picked contact opens their conversation when there is one. With a number typed already they join the group.
fn choose(ui: &mut Ui, tx: &mut Tx, name: &str, number: &str) {
    let address = &mut talk(ui).address;
    let before = address.text.rfind([',', ';']).map_or("", |at| &address.text[..=at]);
    if !before.trim().is_empty() {
        let next = format!("{before} {number}, ");
        address.replace_text(next);
        tx.focus(ADDRESS_FIELD, false);
        return search(ui, tx);
    }
    let threads = ui.threads();
    let known = threads.ready().and_then(|threads| {
        threads.threads.iter().find(|thread| thread.group != Some(true) && calm_logic::texts::same_number(&thread.address, number)).cloned()
    });
    show(ui, tx, Some(known.unwrap_or_else(|| new_thread(number.to_owned(), Some(name.to_owned())))), false);
    tx.focus_when_shown(TEXT_FIELD, false);
}

fn write(ui: &Ui, look: Look) -> El {
    let talk = &ui.page::<Messages>().talk;
    let free = !talk.sending;
    let ready = !talk.text.text.trim().is_empty() || !talk.attached.is_empty();
    let label = if talk.attached.is_empty() { "Text message" } else { "Add a message" };
    let pictures = ui.has(Feature::Mms);
    let input = look
        .field_input(&talk.text, look.style(14.5), TEXT_FIELD, label, |ui: &mut Ui| &mut self::talk(ui).text)
        .spellcheck(true)
        .h_full()
        .grow(1.0)
        .min_w(0.0)
        .disabled(!free)
        .on_submit(send::send)
        .on_input_paste(move |ui: &mut Ui, content, tx| {
            let files = if pictures { pasted_files(content) } else { Vec::new() };
            let took = !files.is_empty();
            if took {
                send::attach(ui, tx, files);
            }
            took
        });
    let add = pictures.then(|| look.round_button(&IMAGE_01, "Add pictures", 38.0).key("add-pictures").press_if(free, pick));
    let send = send_button(ui, look, ready).key("send-text").press_if(free, send::send);
    let field = field_pill(look, "text-message-field", talk.text.focused).child(input).maybe(add).child(send);
    let files = (!talk.attached.is_empty()).then(|| {
        let chips = talk.attached.iter().map(|path| motion::row(file(look, path), 0));
        row().key("attached").w_full().flex_wrap().gap(6.0).px(12.0).pt(8.0).children(chips)
    });
    // Pulled up by its own height, so the conversation passes under it.
    col().w_full().mt(-FIELD).paint_order(1).child(floating(look, FIELD / 2.0, field)).maybe(files)
}

fn pick(_: &mut Ui, tx: &mut Tx) {
    tx.open_files(FileDialogOptions::new().filter("Pictures", &PICTURES), |ui: &mut Ui, answer, tx| {
        if let Ok(Some(paths)) = answer {
            send::attach(ui, tx, paths);
        }
    });
}

/// A file that goes with the next text.
fn file(look: Look, path: &Path) -> El {
    let name = path.file_name().unwrap_or(path.as_os_str()).to_string_lossy().into_owned();
    let gone = path.to_path_buf();
    let remove = quiet_remove(look, &name).on_press(move |ui: &mut Ui| talk(ui).attached.retain(|path| *path != gone));
    let chip = look.control(row().key(format!("file-{}", path.display())).max_w(220.0).gap(4.0).center_y().radius(15.0).px(10.0).py(4.0));
    chip.child(look.text(12.5, name).min_w(0.0).shrink()).child(remove)
}

fn quiet_remove(look: Look, name: &str) -> El {
    motion::pressable(el().key("remove"))
        .role("button")
        .label(format!("Remove {name}"))
        .hover_group()
        .child(look.icon(&CANCEL_01, 14.0).color(look.ink_at(0.5)).group_color(look.ink))
}
