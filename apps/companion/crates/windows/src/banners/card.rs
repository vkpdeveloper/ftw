//! One banner: a phone notification with its answers in place, or a short line of CalmOS's own.

use std::sync::{Arc, LazyLock};

use calm_logic::richnotif::quick_replies;
use calm_types::Action;
use calm_types::Millis;
use calm_types::WindowKind;
use calm_types::bridge::{BannerDo, BannerPhone};
use calm_ui::icons::{ARROW_UP_02, CANCEL_01, SMART_PHONE_01};
use calm_ui::notif::{Messages, NotifDo, lead_picture};
use calm_ui::theme::{drop, rgb};
use calm_ui::{Look, Parts, Ui, decode, motion};
use rune::{Color, El, Key, Pixels, PointerPress, Span, SurfaceFit, Tx, col, el, rich, row, text};

use super::view::{DARK, floating, ring};
use super::{BannerWindow, REPLY, Shown, answer, finish, open_at, send, send_typed};

const FRESH: Millis = 60_000;

/// The app icon has a margin and a black face, so it is cropped and outlined to show on the black card.
fn calm_icon(look: Look, size: f32, radius: f32) -> El {
    static ICON: LazyLock<Option<Pixels>> = LazyLock::new(|| {
        let (w, h, bytes) = decode(Arc::from(&include_bytes!("../../assets/calm.png")[..]), 128)?;
        Some(Pixels::from_rgba(w, h, bytes))
    });
    let big = size * 1.25;
    let picture =
        ICON.as_ref().map(|icon| el().absolute((size - big) / 2.0, (size - big) / 2.0).size(big, big).pixels_fit(icon, SurfaceFit::Fill));
    el().size(size, size)
        .radius(radius)
        .box_shadow(ring(look))
        .a11y_hidden()
        .child(el().size(size, size).radius(radius).clip_rounded(radius).maybe(picture))
}

pub(super) fn card(ui: &Ui, look: Look, page: &BannerWindow, shown: &Shown, now: Millis) -> El {
    let banner = &shown.banner;
    let pointed = page.card.as_deref() == Some(&banner.id);
    let replying = page.replying.as_deref() == Some(&banner.id);
    let radius = if banner.notice == Some(true) { 22.0 } else { 24.0 };
    let box_ = floating(look, col().key("card").w_full().hit(), radius);
    let hovered = banner.id.clone();
    let box_ = box_.on_hover_change(move |ui: &mut Ui, on, _: &mut Tx| {
        let page = ui.page_mut::<BannerWindow>();
        if on {
            page.card = Some(hovered.clone());
        } else if page.card.as_deref() == Some(&hovered) {
            page.card = None;
        }
    });
    let box_ = if banner.notice == Some(true) {
        box_.child(notice(look, shown))
    } else {
        let (body, actions) = message(ui, look, page, shown, now, pointed || replying);
        let menu = banner.phone.is_some().then(|| banner.id.clone());
        box_.child(body).maybe(actions).when(menu.is_some(), |box_| {
            box_.on_secondary_press(move |ui: &mut Ui, _: PointerPress, _: &mut Tx| {
                if let Some(id) = &menu {
                    ui.act(WindowKind::Banner, Action::BannerMenu { id: id.clone() });
                }
            })
        })
    };
    box_.maybe((pointed || replying).then(|| close_button(look, &banner.id)))
}

/// The round close button on a card's corner, shown while it is pointed at.
fn close_button(look: Look, id: &str) -> El {
    let id = id.to_owned();
    let button = el().key("close").absolute(-8.0, -8.0).size(24.0, 24.0).radius(12.0).center().hit().hover_group();
    let button = match look.glass {
        Some(_) => look.rim(button.fill(rgb(0x2c2c30, 1.0))),
        None => button.fill(look.bg).box_shadow(ring(look)),
    };
    motion::pop(motion::pressable(button.box_shadow(drop(2.0, 6.0, 0.0, Color::BLACK.alpha(0.25)))))
        .role("button")
        .label("Close")
        .help("Close")
        .child(look.icon(&CANCEL_01, 12.0).icon_stroke_scale(2.0 / 1.5).color(look.ink_at(0.7)).group_color(look.ink))
        .on_press(move |ui: &mut Ui, tx: &mut Tx| finish(ui, tx, &id, BannerDo::Close))
}

/// One of CalmOS's own notices ("Screenshot saved"): one short line that wraps to a second rather than cut off a longer
/// one. A click does what it offers.
fn notice(look: Look, shown: &Shown) -> El {
    let banner = &shown.banner;
    let mut words = banner.title.clone();
    let mut spans = vec![Span::new(0, words.len()).weight(600.0)];
    if !banner.body.is_empty() {
        let from = words.len();
        words.push_str(" · ");
        words.push_str(&banner.body);
        spans.push(Span::new(from, words.len()).color(look.ink_at(0.6)));
    }
    let offer = banner
        .open_label
        .as_ref()
        .filter(|label| !label.is_empty())
        .map(|label| el().radius(14.0).px(10.0).py(4.0).fill(look.strong).child(look.text(12.5, label.clone())));
    opens(row().w_full().min_h(44.0).pl(10.0).pr(16.0).py(8.0).gap(10.0).center_y(), &banner.id)
        .child(calm_icon(look, 24.0, 7.0))
        .child(rich(words, spans).font(look.style(13.5)).color(look.ink).wrap().max_lines(2).grow(1.0).min_w(0.0))
        .maybe(offer)
}

/// A press anywhere on it opens what the banner is about.
fn opens(el: El, id: &str) -> El {
    let id = id.to_owned();
    el.key("open").role("button").on_press(move |ui: &mut Ui, tx: &mut Tx| finish(ui, tx, &id, BannerDo::Open))
}

/// The message, and below it the ways to answer, which open under the pointer.
fn message(ui: &Ui, look: Look, page: &BannerWindow, shown: &Shown, now: Millis, open: bool) -> (El, Option<El>) {
    let banner = &shown.banner;
    let phone = banner.phone.as_ref();
    let rich = banner.rich.as_ref();
    let notif = rich.map(|rich| &rich.notif);
    let phone_id = rich.map(|rich| rich.phone_id.as_str());
    let pictures = rich.is_some_and(|rich| rich.pictures);
    let lead = notif.filter(|_| pictures).and_then(lead_picture);
    let group = notif.and_then(|notif| notif.conversation.as_ref()).filter(|chat| chat.group);
    let title = group.and_then(|chat| chat.title.clone()).filter(|title| !title.is_empty()).unwrap_or_else(|| banner.title.clone());

    let app_icon = |size: f32| {
        let picture = banner.icon.as_ref().and_then(|icon| ui.data_image(icon));
        picture.map(|picture| {
            let radius = size * 10.0 / 38.0;
            el().size(size, size).radius(radius).clip_rounded(radius).pixels_fit(&picture.pixels, SurfaceFit::Fill)
        })
    };
    let icon = || {
        let badge = phone.map(|_| {
            el().pin(None, None, Some(-4.0), Some(-4.0))
                .size(18.0, 18.0)
                .radius(9.0)
                .center()
                .fill(look.ink)
                .box_shadow(drop(0.0, 0.0, 2.0, if look.glass.is_some() { rgb(DARK, 1.0) } else { look.bg }))
                .child(look.icon(&SMART_PHONE_01, 11.0).icon_stroke_scale(2.0 / 1.5).color(look.bg))
        });
        el().a11y_hidden().child(app_icon(38.0).unwrap_or_else(|| calm_icon(look, 38.0, 10.0))).maybe(badge)
    };
    let photo = notif.filter(|_| pictures).and_then(|notif| {
        let has = ui.notif_image(phone_id, &notif.key, notif.avatar.as_deref()).is_some();
        has.then(|| {
            look.notif_avatar(ui, phone_id, notif, 38.0, |size| app_icon(size).unwrap_or_else(|| calm_icon(look, size, size * 0.26)))
        })
    });

    let from = phone.map_or_else(|| "CalmOS".to_owned(), |phone| format!("{} · {}", phone.app_name, phone.name));
    let when = if now - banner.time < FRESH { "now".to_owned() } else { calm_logic::time::clock(banner.time, now) };
    let quiet = look.ink_at(0.6);
    let snug = look.style(13.5).lh(13.5 * 1.375);
    let body = match notif {
        Some(notif) if notif.conversation.is_some() && notif.messages.as_ref().is_some_and(|messages| !messages.is_empty()) => {
            let (count, lines) = if open { (3, 2) } else { (2, 1) };
            Some(look.conversation(ui, phone_id, notif, Messages { count, lines, pictures, font: snug, color: look.ink_at(0.75) }))
        }
        _ => (!banner.body.is_empty()).then(|| text(banner.body.as_str()).font(snug).color(look.ink_at(0.75)).wrap().max_lines(2).w_full()),
    };
    let words = col()
        .grow(1.0)
        .min_w(0.0)
        .child(
            row()
                .w_full()
                .gap(8.0)
                .child(look.text(12.0, from).color(quiet).grow(1.0).min_w(0.0))
                .child(look.text(12.0, when).color(quiet)),
        )
        .child(text(title.as_str()).font(look.weight(14.5, 600.0)).color(look.ink).truncate())
        .maybe(body)
        .maybe(notif.and_then(|notif| look.notif_progress(notif)));
    let small = lead.filter(|_| !open).and_then(|lead| {
        let picture = ui.notif_image(phone_id, &notif?.key, Some(lead))?;
        Some(el().size(44.0, 44.0).mt(2.0).radius(10.0).clip_rounded(10.0).child(calm_ui::kit::media::shown(&picture, SurfaceFit::Fill)))
    });
    let top = opens(row().w_full().px(16.0).py(14.0).gap(12.0).items_start(), &banner.id)
        .child(el().mt(2.0).child(photo.unwrap_or_else(icon)))
        .child(words)
        .maybe(small);

    let below = phone.and_then(|phone| ways(ui, look, page, shown, phone, lead, &title));
    let actions = below.map(|below| {
        el().key("actions")
            .w_full()
            .animated_height_auto(open, motion::soft())
            .dim(if open { 1.0 } else { 0.0 })
            .opacity_motion(motion::fade_in())
            .when(!open, |el| el.a11y_hidden().inert())
            .child(el().w_full().pl(66.0).pr(16.0).pb(14.0).child(below))
    });
    (top, actions)
}

/// The reply field, or the notification's big picture and buttons. `None` with nothing to do about it.
fn ways(ui: &Ui, look: Look, page: &BannerWindow, shown: &Shown, phone: &BannerPhone, lead: Option<&str>, title: &str) -> Option<El> {
    let banner = &shown.banner;
    let id = banner.id.as_str();
    if page.replying.as_deref() == Some(id) {
        return Some(reply_field(look, page, title, shown.sending));
    }
    let start = {
        let id = id.to_owned();
        move |ui: &mut Ui, tx: &mut Tx| answer(ui, tx, Some(id.clone()))
    };
    let Some(rich) = &banner.rich else {
        if !phone.can_reply && phone.actions.is_empty() {
            return None;
        }
        let reply = phone.can_reply.then(|| look.pill("Reply").key("reply").on_press(start));
        return Some(row().w_full().flex_wrap().gap(8.0).maybe(reply).children(phone.actions.iter().map(|action| {
            let (id, action_id) = (id.to_owned(), action.id.clone());
            look.pill(action.title.clone())
                .key(format!("a-{action_id}"))
                .on_press(move |ui: &mut Ui, tx: &mut Tx| finish(ui, tx, &id, BannerDo::Action(action_id.to_string())))
        })));
    };
    let picture = look.notif_picture(ui, Some(&rich.phone_id), &rich.notif.key, lead, 12.0, 200.0);
    let does = id.to_owned();
    let buttons = look
        .notif_buttons(&rich.notif)
        .counterpart(rich.counterpart.as_deref())
        .link(rich.link.as_deref())
        .replies(quick_replies(&rich.notif))
        .disabled(shown.sending)
        .on_reply(start)
        .on_do(move |ui, tx, what| match what {
            NotifDo::QuickReply(words) => send(ui, &does, words),
            NotifDo::Action(action) => finish(ui, tx, &does, BannerDo::Action(action.id.to_string())),
            NotifDo::Open(target) => open_at(ui, tx, &does, *target),
        })
        .el();
    (picture.is_some() || buttons.is_some()).then(|| col().w_full().gap(12.0).maybe(picture).maybe(buttons))
}

/// The reply field takes the keyboard only once it is on screen; Escape gives it back.
fn reply_field(look: Look, page: &BannerWindow, title: &str, sending: bool) -> El {
    let ready = !page.reply.text.trim().is_empty();
    let button = if ready { look.round_button_on(&ARROW_UP_02, "Send", 36.0) } else { look.round_button(&ARROW_UP_02, "Send", 36.0) };
    let field = look
        .pill_field(REPLY, &format!("Reply to {title}"), &page.reply, |ui| &mut ui.page_mut::<BannerWindow>().reply)
        .disabled(sending)
        .autofocus()
        .on_submit(send_typed)
        .trailing(button.press_if(!sending, send_typed))
        .el();
    el().w_full()
        .on_key_preview(|ui: &mut Ui, event, tx| {
            let esc = event.key == Key::Escape;
            if esc {
                answer(ui, tx, None);
            }
            esc
        })
        .child(field)
}
