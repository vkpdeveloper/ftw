//! The pieces phone notifications share between the banners and the Notifications page: sender photos, pictures, the
//! conversation, and the row of buttons. Everything falls back to the plain notification when an older phone sends
//! none of it. `phone` is the id of the phone the notification came from, `None` to show no pictures.

use std::collections::HashSet;
use std::rc::Rc;

use calm_logic::richnotif::site_of;
use calm_types::bridge::{ImageId, OpenWhere};
use calm_types::protocol::{Notif, NotifAction, NotifMessage, Semantic};
use rune::{El, Icon, Span, SurfaceFit, TextStyle, Tx, col, el, rich, row};

use crate::icons::{BUBBLE_CHAT, CALL_02, DELETE_02, INBOX, LINK_SQUARE_02, NOTIFICATION_03, NOTIFICATION_OFF_03, SMART_PHONE_01, TICK_02};
use crate::kit::{Parts, media};
use crate::theme::rgb;
use crate::{Look, Picture, Ui};

impl Ui {
    /// A notification's picture or sender photo, once it is there. They are kept in memory only.
    pub fn notif_image(&self, phone: Option<&str>, key: &str, image: Option<&str>) -> Option<Picture> {
        self.image_of(phone?, &ImageId::Notif { key: key.to_owned(), image: image?.to_owned() })
    }
}

/// The picture a notification leads with: its own, else the newest message's.
pub fn lead_picture(notif: &Notif) -> Option<&str> {
    let newest = notif.messages.as_ref().and_then(|messages| messages.last());
    notif.picture.as_deref().or_else(|| newest.and_then(|message| message.picture.as_deref()))
}

/// How [`Look::conversation`] shows: the newest `count` messages, each at most `lines` tall.
#[derive(Clone, Copy)]
pub struct Messages {
    pub count: usize,
    pub lines: usize,
    pub pictures: bool,
    pub font: TextStyle,
    pub color: rune::Color,
}

impl Look {
    /// The sender's photo with the app's icon tucked in its corner, or the app's icon when there is no photo.
    /// `icon` draws the app's icon in a size.
    pub fn notif_avatar(self, ui: &Ui, phone: Option<&str>, notif: &Notif, size: f32, icon: impl FnOnce(f32) -> El) -> El {
        let Some(photo) = ui.notif_image(phone, &notif.key, notif.avatar.as_deref()) else { return icon(size) };
        let badge = (size * 0.46).round();
        let ring = if self.glass.is_some() { rgb(0x1e1e21, 1.0) } else { self.bg };
        el().size(size, size)
            .child(el().size(size, size).radius(size / 2.0).clip_rounded(size / 2.0).child(media::shown(&photo, SurfaceFit::Fill)))
            .child(
                el().pin(None, None, Some(-6.0), Some(-6.0))
                    .size(badge + 4.0, badge + 4.0)
                    .radius(8.0)
                    .center()
                    .fill(ring)
                    .child(el().size(badge, badge).radius(6.0).clip_rounded(6.0).child(icon(badge))),
            )
            .a11y_hidden()
    }

    /// A notification's big picture, or a message's, as wide as its place and at most `max_h` tall. Nothing until it is there.
    pub fn notif_picture(self, ui: &Ui, phone: Option<&str>, key: &str, image: Option<&str>, radius: f32, max_h: f32) -> Option<El> {
        let picture = ui.notif_image(phone, key, image)?;
        let (w, h) = picture.pixels.size();
        let shape = w as f32 / (h as f32).max(1.0);
        Some(
            el().w_full()
                .aspect_ratio(shape)
                .max_h(max_h)
                .radius(radius)
                .clip_rounded(radius)
                .child(media::shown(&picture, SurfaceFit::Fill)),
        )
    }

    /// The newest messages of a conversation. Names show in group chats and on the owner's own lines; a one-to-one
    /// chat already has the name as its title. Older phones send no conversation, so every line keeps its name.
    pub fn conversation(self, ui: &Ui, phone: Option<&str>, notif: &Notif, show: Messages) -> El {
        let messages = notif.messages.as_deref().unwrap_or_default();
        let rows = &messages[messages.len().saturating_sub(show.count)..];
        let group = is_group(notif, rows);
        let lead = lead_picture(notif);
        col().w_full().gap(4.0).children(rows.iter().enumerate().map(|(i, message)| {
            let mine = message.me == Some(true);
            let named = notif.conversation.is_none() || group || mine;
            let name = if mine || message.sender.is_empty() { "You" } else { &message.sender };
            let words = if named { format!("{name}: {}", message.text) } else { message.text.clone() };
            let spans = if named { vec![Span::new(0, name.len() + 1).color(self.muted)] } else { Vec::new() };
            let photo = message.avatar.as_deref().filter(|_| show.pictures);
            let picture = message.picture.as_deref().filter(|picture| show.pictures && i + 1 == rows.len() && Some(*picture) != lead);
            row()
                .w_full()
                .gap(8.0)
                .maybe((group && !mine).then(|| {
                    let face = el().size(16.0, 16.0).mt(3.0).radius(8.0).clip_rounded(8.0).fill(self.surface);
                    face.maybe(ui.notif_image(phone, &notif.key, photo).map(|photo| media::shown(&photo, SurfaceFit::Fill)))
                }))
                .child(
                    rich(words, spans)
                        .font(show.font)
                        .color(show.color)
                        .selectable(true)
                        .selection_color(self.ink_at(0.25))
                        .wrap()
                        .max_lines(show.lines)
                        .grow(1.0)
                        .min_w(0.0),
                )
                .maybe(
                    ui.notif_image(phone, &notif.key, picture)
                        .map(|picture| el().size(36.0, 36.0).radius(6.0).clip_rounded(6.0).child(media::shown(&picture, SurfaceFit::Fill))),
                )
        }))
    }

    /// A thin bar for a notification that reports progress with an end.
    pub fn notif_progress(self, notif: &Notif) -> Option<El> {
        let progress = notif.progress.as_ref().filter(|progress| !progress.indeterminate && progress.max > 0.0)?;
        Some(self.progress("Progress", Some((progress.value / progress.max) as f32)).mt(8.0))
    }

    /// The buttons under a notification. Give it the handlers it needs, then `.el()`.
    pub fn notif_buttons(self, notif: &Notif) -> NotifButtons<'_> {
        NotifButtons { look: self, notif, counterpart: None, link: None, replies: Vec::new(), disabled: false, reply: None, run: None }
    }
}

/// Some apps leave a group unflagged, so more than one sender counts as a group too.
fn is_group(notif: &Notif, rows: &[NotifMessage]) -> bool {
    let senders: HashSet<_> = rows.iter().filter(|message| message.me != Some(true)).map(|message| &message.sender).collect();
    notif.conversation.as_ref().is_some_and(|chat| chat.group) || senders.len() > 1
}

/// What a press on one of the buttons asks for.
#[derive(Clone, Debug, PartialEq)]
pub enum NotifDo {
    QuickReply(String),
    Action(NotifAction),
    Open(OpenWhere),
}

type Reply = Box<dyn Fn(&mut Ui, &mut Tx)>;
type Run = Rc<dyn Fn(&mut Ui, &mut Tx, &NotifDo)>;

/// Reply, the phone's ready-made answers, the app's own buttons with an icon for what each does, then ways to open it
/// on the phone, in its app here, or the link written in it.
pub struct NotifButtons<'a> {
    look: Look,
    notif: &'a Notif,
    counterpart: Option<&'a str>,
    link: Option<&'a str>,
    replies: Vec<&'a str>,
    disabled: bool,
    reply: Option<Reply>,
    run: Option<Run>,
}

impl<'a> NotifButtons<'a> {
    /// The app here that shows the same thing (`calm_logic::richnotif::counterpart_of`).
    #[must_use]
    pub fn counterpart(mut self, label: Option<&'a str>) -> Self {
        self.counterpart = label;
        self
    }

    #[must_use]
    pub fn link(mut self, link: Option<&'a str>) -> Self {
        self.link = link;
        self
    }

    /// `calm_logic::richnotif::quick_replies`.
    #[must_use]
    pub fn replies(mut self, replies: Vec<&'a str>) -> Self {
        self.replies = replies;
        self
    }

    /// While an answer goes out. Opening something still works.
    #[must_use]
    pub fn disabled(mut self, disabled: bool) -> Self {
        self.disabled = disabled;
        self
    }

    #[must_use]
    pub fn on_reply(mut self, run: impl Fn(&mut Ui, &mut Tx) + 'static) -> Self {
        self.reply = Some(Box::new(run));
        self
    }

    #[must_use]
    pub fn on_do(mut self, run: impl Fn(&mut Ui, &mut Tx, &NotifDo) + 'static) -> Self {
        self.run = Some(Rc::new(run));
        self
    }

    /// `None` with nothing to press, so the card leaves no room for it.
    pub fn el(self) -> Option<El> {
        let Self { look, notif, counterpart, link, replies, disabled, reply, run } = self;
        let live = !disabled;
        let button = |glyph: Option<&'static Icon>, words: &str| match glyph {
            Some(glyph) => look.icon_pill(glyph, words),
            None => look.pill(words),
        };
        let does = |what: NotifDo| {
            let run = run.clone();
            move |ui: &mut Ui, tx: &mut Tx| {
                if let Some(run) = &run {
                    run(ui, tx, &what);
                }
            }
        };
        let reply = reply
            .filter(|_| notif.can_reply)
            .map(|reply| button(Some(&BUBBLE_CHAT), "Reply").key("reply").press_if(live, move |ui: &mut Ui, tx: &mut Tx| reply(ui, tx)));
        let quick = replies.into_iter().map(|words| {
            button(None, words)
                .key(format!("q-{words}"))
                .help(format!("Send \"{words}\""))
                .press_if(live, does(NotifDo::QuickReply(words.to_owned())))
        });
        let own = notif.actions.iter().map(|action| {
            button(action.semantic.and_then(icon_of), &action.title)
                .key(format!("a-{}", action.id))
                .press_if(live, does(NotifDo::Action(action.clone())))
        });
        let on_phone = (notif.can_open == Some(true)).then(|| {
            button(Some(&SMART_PHONE_01), "Open on phone")
                .key("open-phone")
                .help("Opens it on your phone, as a tap there would")
                .press_if(live, does(NotifDo::Open(OpenWhere::Phone)))
        });
        let here = counterpart.map(|label| {
            button(Some(&LINK_SQUARE_02), &format!("Open in {label}")).key("open-app").on_press(does(NotifDo::Open(OpenWhere::App)))
        });
        let web = link.map(|link| {
            button(Some(&LINK_SQUARE_02), &site_of(link))
                .key("open-link")
                .help(link.to_owned())
                .on_press(does(NotifDo::Open(OpenWhere::Link)))
        });
        let all: Vec<_> = reply.into_iter().chain(quick).chain(own).chain(on_phone).chain(here).chain(web).collect();
        (!all.is_empty()).then(|| row().w_full().flex_wrap().gap(8.0).children(all))
    }
}

fn icon_of(does: Semantic) -> Option<&'static Icon> {
    Some(match does {
        Semantic::Reply => &BUBBLE_CHAT,
        Semantic::MarkRead => &TICK_02,
        Semantic::Delete => &DELETE_02,
        Semantic::Archive => &INBOX,
        Semantic::Mute => &NOTIFICATION_OFF_03,
        Semantic::Unmute => &NOTIFICATION_03,
        Semantic::Call => &CALL_02,
        _ => return None,
    })
}
