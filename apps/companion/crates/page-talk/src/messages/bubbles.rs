//! The texts of a conversation, only the ones in view built.

use std::borrow::Cow;
use std::collections::HashSet;
use std::rc::Rc;
use std::time::Duration;

use calm_logic::format::{ThreadMark, thread_marks};
use calm_logic::outbox::held_text;
use calm_logic::texts::sender_of;
use calm_logic::time::local;
use calm_types::bridge::ImageId;
use calm_types::protocol::{MmsPart, SmsMessage};
use calm_types::{Action, Millis, WindowKind};
use calm_ui::icons::{FILE_01, IMAGE_01};
use calm_ui::kit::{media, settles};
use calm_ui::{Look, Parts, Ui, motion};
use rune::{El, GrowthSpec, SpringPair, SurfaceFit, Transition, Tx, Vec2, col, el, row};

use super::send::Outgoing;
use super::{Messages, Open, Talk, page};
use crate::parts::{phone_name, quiet, quiet_button};

/// A thumbnail that is not here by then shows as the picture's name instead.
const PICTURE_WAIT: Duration = Duration::from_secs(12);

/// One text as it shows.
pub struct Bubble {
    key: String,
    body: String,
    out: bool,
    /// Sent, and the phone has not stored it yet.
    pending: bool,
    /// Its media waits on the phone.
    waiting: bool,
    parts: Vec<MmsPart>,
    /// How many files went with one that is still going out.
    pictures: usize,
    /// It waits for the phone under this id, and can be let go.
    held: Option<String>,
    mark: ThreadMark,
    /// Who wrote it, over the first of theirs in a group.
    sender: Option<String>,
}

/// What the rows were made from, to know when to make them again.
#[derive(PartialEq)]
struct Made {
    loaded: u32,
    outbox: Vec<Outgoing>,
    held: Vec<(String, String, Millis)>,
    /// Day labels say Today and Yesterday.
    today: String,
}

pub struct Cached {
    made: Made,
    rows: Rc<Vec<Bubble>>,
    version: u32,
}

/// Which sent texts the phone has stored by now, as pairs of a stored text's place and the sent one. Each sent text
/// is matched with one stored text, so the same words sent twice show twice.
fn stored(texts: &[SmsMessage], outbox: &[Outgoing]) -> Vec<(usize, usize)> {
    let mut taken = HashSet::new();
    let mut pairs = Vec::new();
    for (o, sent) in outbox.iter().enumerate() {
        let found = texts
            .iter()
            .enumerate()
            .find(|(i, text)| text.out && text.body == sent.body && text.time >= sent.time - 60_000 && !taken.contains(i));
        if let Some((i, _)) = found {
            taken.insert(i);
            pairs.push((i, o));
        }
    }
    pairs
}

/// Stored texts, then sent ones the phone has not stored yet, then ones that wait for the phone.
fn bubbles(texts: &[SmsMessage], outbox: &[Outgoing], held: &[(String, String, Millis)], group: bool, now: Millis) -> Vec<Bubble> {
    let pairs = stored(texts, outbox);
    let going = |(id, body, _): &(String, String, Millis)| Bubble {
        key: format!("sent-{id}"),
        body: body.clone(),
        out: true,
        pending: true,
        waiting: false,
        parts: Vec::new(),
        pictures: 0,
        held: Some(id.clone()),
        mark: ThreadMark::default(),
        sender: None,
    };
    let mut rows: Vec<Bubble> = texts
        .iter()
        .enumerate()
        .map(|(i, text)| Bubble {
            // The text it was sent as, so it settles in place instead of coming in again.
            key: match pairs.iter().find(|(at, _)| *at == i) {
                Some((_, o)) => format!("sent-{}", outbox[*o].id),
                None => format!("text-{}", text.id),
            },
            body: text.body.clone(),
            out: text.out,
            pending: false,
            waiting: text.waiting == Some(true),
            parts: text.parts.clone().unwrap_or_default(),
            pictures: 0,
            held: None,
            mark: ThreadMark::default(),
            sender: None,
        })
        .collect();
    let unsaved = outbox.iter().enumerate().filter(|(o, _)| !pairs.iter().any(|(_, sent)| sent == o)).map(|(_, sent)| sent);
    let mut times: Vec<_> = texts.iter().map(|text| (text.time, text.out)).collect();
    for sent in unsaved {
        times.push((sent.time, true));
        rows.push(Bubble { held: None, pictures: sent.pictures, ..going(&(sent.id.clone(), sent.body.clone(), sent.time)) });
    }
    times.extend(held.iter().map(|(.., at)| (*at, true)));
    rows.extend(held.iter().map(going));
    for (row, mark) in rows.iter_mut().zip(thread_marks(&times, now)) {
        row.mark = mark;
    }
    if group {
        for (i, text) in texts.iter().enumerate().filter(|(_, text)| !text.out) {
            let follows = i > 0 && !texts[i - 1].out && texts[i - 1].address == text.address;
            if rows[i].mark.day.is_some() || !follows {
                rows[i].sender = Some(sender_of(text).to_owned());
            }
        }
    }
    rows
}

impl Talk {
    /// The rows to show, made again only when something in them changed, so typing below costs nothing.
    fn rows(&self, ui: &Ui, open: &Open, now: Millis) -> (Rc<Vec<Bubble>>, u32) {
        let held = ui.held(|send| open.takes(send));
        let made = Made {
            loaded: self.loaded.borrow().version,
            outbox: self.outbox.clone(),
            held: held.map(|held| (held.id.clone(), held_text(&held.send).to_owned(), held.at)).collect(),
            today: format!("{:?}", local().date(now)),
        };
        let mut cached = self.rows.borrow_mut();
        if let Some(cached) = cached.as_ref().filter(|cached| cached.made == made) {
            return (cached.rows.clone(), cached.version);
        }
        let rows = Rc::new(bubbles(&self.loaded.borrow().texts, &made.outbox, &made.held, open.group().is_some(), now));
        let version = cached.as_ref().map_or(0, |cached| cached.version) + 1;
        *cached = Some(Cached { made, rows: rows.clone(), version });
        (rows, version)
    }
}

/// `None` with nothing to show.
pub fn list(ui: &Ui, look: Look, open: &Open, now: Millis) -> Option<El> {
    let talk = &ui.page::<Messages>().talk;
    let (rows, version) = talk.rows(ui, open, now);
    if rows.is_empty() {
        return None;
    }
    let keys = rows.clone();
    Some(
        col()
            .key("texts")
            .w_full()
            .selection_group(true)
            .growth(GrowthSpec::default())
            .virtual_rows(rows.len(), 44.0, move |_: &Ui, i| Cow::Owned(keys[i].key.clone()), move |ui: &Ui, i| bubble(ui, look, &rows[i]))
            .virtual_rows_version((talk.made, version)),
    )
}

/// A bubble grows out of the corner nearest who wrote it.
fn grows(bubble: El, out: bool) -> El {
    let corner = Vec2 { x: if out { 1.0 } else { 0.0 }, y: 1.0 };
    bubble.transition(Transition::scale_anchor(0.82, corner).springs(SpringPair::new(motion::soft(), motion::soft())))
}

fn bubble(ui: &Ui, look: Look, text: &Bubble) -> El {
    let out = text.out;
    let side = |el: El| if out { el.items_end() } else { el.items_start() };
    let note = |words: El| side(col().w_full().px(8.0).pb(8.0)).child(words);
    let words = (!text.body.is_empty() || text.waiting).then(|| {
        let font = look.style(14.0).lh(14.0 * 1.375);
        let body = if text.body.is_empty() {
            look.words(14.0, "Picture message. Open it in the phone's texting app to download it.").font(font.italic()).dim(0.7)
        } else {
            look.words(14.0, text.body.as_str()).font(font).wrap_anywhere().selectable(true)
        };
        let shape = grows(row(), out)
            .max_w_frac(0.78)
            .radius(18.0)
            .px(14.0)
            .py(8.0)
            .dim(if text.pending { 0.5 } else { 1.0 })
            .opacity_motion(motion::fade_in());
        // In a row, words that only just do not fit wrap; alone in a column they are laid out over the padding.
        let body = body.min_w(0.0).shrink();
        let shape = if out {
            shape.fill(look.ink).child(body.color(look.bg).selection_color(look.bg.alpha(0.3)))
        } else {
            shape.fill(look.strong).child(body.selection_color(look.ink_at(0.25)))
        };
        side(col().w_full().py(3.0)).child(shape)
    });
    let under = match (&text.held, text.pending, &text.mark.time) {
        (Some(id), ..) => Some(held_note(ui, look, id)),
        (None, true, _) => Some(note(quiet(look, 12.0, "Sending"))),
        (None, false, Some(time)) => Some(note(quiet(look, 12.0, time.as_str()))),
        _ => None,
    };
    let row = col()
        .w_full()
        .maybe(text.mark.day.as_ref().map(|day| el().w_full().center().pt(12.0).pb(8.0).child(quiet(look, 12.5, day.as_str()))))
        .maybe(text.sender.as_ref().map(|sender| el().w_full().px(12.0).pt(4.0).child(quiet(look, 12.0, sender.as_str()))))
        .maybe(
            (!text.parts.is_empty())
                .then(|| side(col().w_full().gap(4.0).py(3.0)).children(text.parts.iter().map(|part| attachment(ui, look, part)))),
        )
        .maybe((text.pictures > 0).then(|| {
            let words = if text.pictures == 1 { "1 picture".into() } else { format!("{} pictures", text.pictures) };
            side(col().w_full().py(3.0)).child(quiet(look, 13.0, words))
        }))
        .maybe(words)
        .maybe(under);
    if text.pending { motion::sent(row).arrives_whole() } else { motion::rise(row, 8.0).arrives_whole() }
}

fn held_note(ui: &Ui, look: Look, id: &str) -> El {
    let dropped = id.to_owned();
    row().w_full().justify_end().gap(12.0).px(8.0).pb(8.0).child(quiet(look, 12.0, format!("Waits for {}", phone_name(ui)))).child(
        quiet_button(look, 12.0, "Don't send").key(format!("drop-{id}")).on_press(move |ui: &mut Ui| {
            ui.ask(WindowKind::Main, |reply| Action::HeldDrop { id: dropped.clone(), reply }, |_, _, _| {});
        }),
    )
}

/// A picture in a text shows as a small preview; anything else as its name. Either opens on this computer.
fn attachment(ui: &Ui, look: Look, part: &MmsPart) -> El {
    let picture = part.mime.starts_with("image/");
    let name = part.name.clone().filter(|name| !name.is_empty()).unwrap_or_else(|| {
        let ending = part.mime.split('/').nth(1).filter(|ending| !ending.is_empty()).unwrap_or("jpg");
        if picture { format!("picture.{ending}") } else { "attachment".into() }
    });
    let id = part.part_id.clone();
    let opens = {
        let (id, name) = (id.clone(), name.clone());
        move |ui: &mut Ui| {
            let ask = |reply| Action::SmsOpenPart { part_id: id.clone(), name: name.clone(), reply };
            ui.ask(WindowKind::Main, ask, |ui, tx, opened| {
                if !opened {
                    ui.toast(tx, "Could not open it from the phone");
                }
            });
        }
    };
    let button = |el: El| el.key(format!("part-{id}")).role("button").label(name.clone()).on_press(opens);
    let thumb = if picture { ui.image(&ImageId::SmsThumb(id.clone())) } else { None };
    if let Some(thumb) = thumb {
        let (w, h) = thumb.pixels.size();
        let wide = (w as f32).clamp(1.0, 240.0);
        let tile = el().size(wide, wide * h as f32 / w.max(1) as f32).radius(16.0).clip_rounded(16.0).help("Open");
        return button(tile.child(media::shown(&thumb, SurfaceFit::Fill)));
    }
    if picture && !ui.page::<Messages>().no_picture.contains(&id) {
        let waits = id.clone();
        let tile = el().size(200.0, 160.0).radius(16.0).fill(look.ink_at(0.07)).help("Open");
        let timer = crate::parts::once(format!("wait-{id}"), move |ui: &mut Ui, tx: &mut Tx| {
            let id = waits.clone();
            ui.after(tx, PICTURE_WAIT, move |ui, _| {
                page(ui).no_picture.insert(id);
            });
        });
        return button(settles(tile).child(timer));
    }
    let glyph = if picture { &IMAGE_01 } else { &FILE_01 };
    let chip = motion::pressable(look.control(row().max_w(260.0).gap(8.0).center_y().radius(18.5).px(14.0).py(8.0)));
    button(chip).child(look.icon(glyph, 18.0).color(look.ink_at(0.6))).child(look.text(13.5, name.clone()).min_w(0.0).shrink())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn text(id: &str, address: &str, body: &str, time: Millis, out: bool) -> SmsMessage {
        SmsMessage {
            id: id.into(),
            thread_id: "t".into(),
            address: address.into(),
            body: body.into(),
            time,
            out,
            mms: None,
            parts: None,
            recipients: None,
            name: None,
            waiting: None,
        }
    }

    fn sent(id: &str, body: &str, time: Millis) -> Outgoing {
        Outgoing { id: id.into(), body: body.into(), time, pictures: 0 }
    }

    const NOW: Millis = 1_750_000_000_000;

    #[test]
    fn a_sent_text_keeps_its_place_once_the_phone_stores_it() {
        let outbox = [sent("a", "ok", NOW), sent("b", "ok", NOW + 1000)];
        let keys = |texts: &[SmsMessage]| {
            let rows = bubbles(texts, &outbox, &[], false, NOW);
            rows.iter().map(|row| format!("{}{}", row.key, if row.pending { "?" } else { "" })).collect::<Vec<_>>()
        };
        assert_eq!(keys(&[text("1", "x", "hi", NOW - 9000, false)]), ["text-1", "sent-a?", "sent-b?"]);
        // The phone's clock may run a little behind.
        assert_eq!(keys(&[text("1", "x", "ok", NOW - 50_000, true)]), ["sent-a", "sent-b?"]);
        assert_eq!(keys(&[text("1", "x", "ok", NOW, true), text("2", "x", "ok", NOW + 1000, true)]), ["sent-a", "sent-b"]);
        // The same words from before, or from the other side, are other texts.
        assert_eq!(
            keys(&[text("1", "x", "ok", NOW - 70_000, true), text("2", "x", "ok", NOW, false)]),
            ["text-1", "text-2", "sent-a?", "sent-b?"]
        );
    }

    #[test]
    fn a_group_names_who_writes_when_that_changes() {
        let texts = [
            text("1", "a", "x", NOW, false),
            text("2", "a", "x", NOW + 1, false),
            text("3", "b", "x", NOW + 2, false),
            text("4", "me", "x", NOW + 3, true),
            text("5", "b", "x", NOW + 4, false),
        ];
        let names = |group| bubbles(&texts, &[], &[], group, NOW).into_iter().map(|row| row.sender.unwrap_or_default()).collect::<Vec<_>>();
        assert_eq!(names(true), ["a", "", "b", "", "b"]);
        assert_eq!(names(false), ["", "", "", "", ""]);
    }
}
