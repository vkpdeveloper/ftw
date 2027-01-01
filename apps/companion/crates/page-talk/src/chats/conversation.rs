//! The open chat: its messages, the answer as it is written, and the composer.

use calm_types::protocol::{AttachmentKind, ChatMessage};
use calm_types::requests::ChatsGet;
use calm_types::{Action, WindowKind};
use calm_ui::chat::{ChatRow, Compose, Draft, chat_rows, draft_attachment};
use calm_ui::icons::ARROW_LEFT_01;
use calm_ui::kit::Skeleton;
use calm_ui::{Load, Look, Parts, Ui, motion, now};
use rune::{ClipboardContent, Cx, El, GrowthSpec, Key, KeyEvent, ScrollSpec, Tx, col, el, memo, row};

use super::turn::{retry, send};
use super::{Talk, page};
use crate::parts::{SINKS, floating, once, opens, pasted_files, quiet_button};

/// The widest a chat's text gets.
const COLUMN: f32 = 768.0;
const FIELD: &str = "composer-field";
/// How tall the composer is with one line in it.
const COMPOSER: f32 = 52.0;

/// The composer of the open chat. Files that were still being read when it closed go nowhere.
fn compose(ui: &mut Ui) -> &mut Compose {
    &mut page(ui).open.get_or_insert_default().compose
}

pub fn view(ui: &Ui, cx: &mut Cx<Ui>, look: Look, talk: &Talk, bot: &str, wide: bool) -> El {
    let load = talk.chat_id.as_ref().map(|id| ui.query(&ChatsGet { chat_id: id.clone() }));
    let saved = load.as_ref().and_then(Load::ready);
    let live = talk.live(now(cx, None));
    let messages: Vec<_> = talk.settled(saved.map(|saved| &**saved)).iter().chain(&live).collect();
    let empty = messages.is_empty() && load.as_ref().is_none_or(|load| load.ready().is_some());
    // The first question sends the composer from the middle down to its place, and it glides there.
    let first = talk.pending.as_ref().is_some_and(|turn| turn.before.is_empty());
    let back = (!wide).then(|| {
        let words = motion::pressable(row().key("back").gap(4.0).center_y().px(8.0).py(4.0).radius(14.5))
            .role("button")
            .hover_group()
            .child(look.icon(&ARROW_LEFT_01, 16.0).color(look.ink_at(0.6)).group_color(look.ink))
            .child(look.text(13.5, "Assistant").color(look.ink_at(0.6)).group_color(look.ink))
            .on_press(|ui: &mut Ui| page(ui).open = None);
        row().w_full().px(12.0).py(4.0).child(words)
    });
    let spacer = |key: &str| el().key(key).w_full().grow(1.0).min_h(0.0);
    let body = if empty {
        spacer("above")
    } else {
        turns(
            ui,
            cx,
            look,
            talk,
            load.as_ref().map(|load| (load.failed().map(|why| why.msg.clone()), matches!(load, Load::Loading))),
            &messages,
        )
    };
    let title = empty.then(|| {
        let words = look.display(30.0, "What's on your mind?").role("heading").level(2);
        motion::rise(el().key("hello").w_full().center().px(24.0).pb(24.0), 8.0).child(words)
    });
    // The chat comes in as one; only what arrives in it later moves by itself.
    let conversation = col()
        .w_full()
        .h_full()
        .min_h(0.0)
        .mount_whole()
        .maybe(back)
        .child(body)
        .maybe(title)
        .child(composer(ui, look, talk, bot, empty).when(first, |composer| composer.motion(motion::soft())))
        .maybe(empty.then(|| spacer("below")));
    opens(col().key(format!("chat-{}", talk.made)).w_full().h_full().min_h(0.0), wide)
        .child(conversation)
        .maybe(talk.dropping.then(|| drop_overlay(look)))
        .child(once(format!("write-{}", talk.made), |_, tx| tx.focus_when_shown(FIELD, false)))
        .child(el().key("chat-keys").absolute(0.0, 0.0).size(0.0, 0.0).key_layer(on_key))
        .on_drop_hover_within(|ui: &mut Ui, over, tx: &mut Tx| {
            if let Some(talk) = &mut page(ui).open {
                talk.dropping = over;
            }
            tx.animated();
        })
        .on_drop_files(|ui: &mut Ui, paths, _: &mut Tx| {
            if let Some(talk) = &mut page(ui).open {
                talk.dropping = false;
            }
            ui.attach(paths.to_vec(), compose);
        })
}

/// A paste of files or a picture goes to the message as files. The composer itself takes only words.
fn on_key(ui: &mut Ui, event: &KeyEvent, tx: &mut Tx) -> bool {
    let pastes = matches!(event.key, Key::Command('v')) && !event.mods.shift && !event.mods.alt;
    if !pastes || !tx.text_focused() || ui.menu_open() {
        return false;
    }
    tx.read_clipboard(|ui: &mut Ui, content: &ClipboardContent, _: &mut Tx| {
        let files = pasted_files(content);
        if files.is_empty() {
            compose(ui).edit.paste(content.text());
        } else {
            ui.attach(files, compose);
        }
    });
    true
}

fn composer(ui: &Ui, look: Look, talk: &Talk, bot: &str, empty: bool) -> El {
    let problem = talk
        .compose
        .problem
        .as_ref()
        .map(|words| el().key("problem").w_full().px(8.0).pb(8.0).child(look.words(13.5, words.as_str()).color(look.ink_at(0.55))));
    let bar = look.composer("composer", &talk.compose, compose).placeholder(format!("Message {bot}")).busy(talk.stream.busy());
    let content = col().key("content").w_full().max_w(COLUMN).maybe(problem).child(floating(
        look,
        COMPOSER / 2.0,
        bar.el(ui, |ui, tx| {
            send(ui, tx);
            tx.focus_when_shown(FIELD, false);
        }),
    ));
    let place = col().key("composer-place").w_full().items_center().px(24.0);
    // The composer floats over the end of the chat, pulled up by its own height. A problem said above it needs the room.
    let over = !empty && talk.compose.problem.is_none();
    place.paint_order(1).when(over, |place| place.mt(-COMPOSER)).child(content)
}

/// `load` is why the saved chat could not be read, and whether it is still on its way.
fn turns(ui: &Ui, cx: &mut Cx<Ui>, look: Look, talk: &Talk, load: Option<(Option<String>, bool)>, messages: &[&ChatMessage]) -> El {
    let (failed, loading) = load.unwrap_or_default();
    let busy = talk.stream.busy();
    let live_from = talk.pending.as_ref().map(|turn| turn.before.len() + 1);
    let asked = talk.pending.as_ref().map(|turn| format!("u{}", turn.before.len()));
    let scope = format!("chat-{}", talk.made);
    let tint = look.tint();
    let rows: Vec<El> = chat_rows(messages, live_from, busy)
        .iter()
        .enumerate()
        .map(|(i, turn)| match turn {
            ChatRow::Work { key, .. } => {
                motion::rise(el().key(key.clone()).w_full().pt(14.0), 10.0).maybe(look.work_block(ui, cx, &scope, tint, turn))
            }
            ChatRow::Message { key, message: ChatMessage::User { text, attachments, .. }, .. } => {
                let sending = talk.pending.as_ref().filter(|_| asked.as_ref() == Some(key));
                let drafts = sending.map(|turn| turn.drafts.as_slice()).unwrap_or_default();
                let files =
                    attachments.iter().flatten().cloned().chain(drafts.iter().map(Draft::clone).map(|draft| draft_attachment(&draft)));
                let files: Vec<_> = files.collect();
                let first = i == 0;
                let question = || {
                    let bubble = (!text.is_empty()).then(|| {
                        let words = look
                            .words(15.5, text.as_str())
                            .font(look.style(15.5))
                            .wrap_anywhere()
                            .selectable(true)
                            .selection_color(look.ink_at(0.25));
                        row().max_w_frac(0.8).radius(21.5).px(16.0).py(10.0).fill(look.strong).child(words.min_w(0.0).shrink())
                    });
                    let row = col().key(key).w_full().items_end().gap(6.0).pt(if first { 0.0 } else { 28.0 });
                    motion::sent(row).arrives_whole().maybe((!files.is_empty()).then(|| look.attachments(ui, &files))).maybe(bubble)
                };
                // A picture loads after the question is there, and nothing in the question tells when.
                if files.iter().any(|file| file.kind == AttachmentKind::Image) {
                    question()
                } else {
                    memo(key, (&scope, text, &files, first, tint), question)
                }
            }
            ChatRow::Message { key, message, live, streaming } => {
                let ChatMessage::Assistant { text, time, sources } = message else { return el().key(key.clone()) };
                let name = format!("{scope}-{key}");
                // A saved answer is known by its time and length, so a long chat is not read through at every draw.
                // One still being written has no time of its own yet.
                let saved = (!live).then_some((time, text.len()));
                let written = live.then_some(text);
                let answer = memo(name.clone(), (saved, written, sources, *streaming, tint), || {
                    let words = look.markdown(name, text, look.style(15.5).lh(15.5 * 1.6), *streaming);
                    col()
                        .w_full()
                        .child(words)
                        .maybe(sources.as_ref().filter(|sources| !sources.is_empty()).map(|sources| links(look, sources)))
                });
                motion::rise(el().key(key.clone()).w_full().px(4.0).pt(14.0).streaming(*streaming).adaptive_stream(24.0), 10.0)
                    .child(answer)
            }
        })
        .collect();
    let error = talk.stream.error().filter(|_| talk.pending.is_some()).map(|why| {
        motion::rise(row().key("turn-failed").w_full().center_y().gap(10.0).pl(4.0).pt(12.0), 10.0)
            .child(look.words(15.0, why).color(look.ink_at(0.8)).grow(1.0).min_w(0.0))
            .child(look.pill("Retry").key("retry").on_press(retry))
    });
    let column = col()
        .key("turns")
        .w_full()
        .max_w(COLUMN)
        .pt(48.0)
        .pb(COMPOSER + 24.0)
        .selection_group(true)
        .growth(GrowthSpec::default())
        .maybe(failed.map(|why| look.empty("Could not load this chat", &why, None)))
        .maybe((loading && talk.pending.is_none()).then(|| look.skeleton(Skeleton::Rows, 4)))
        .children(rows)
        .maybe(error);
    let scroll = col().key("chat-scroll").w_full().grow(1.0).min_h(0.0).items_center().px(24.0).scroll(ScrollSpec::stick_bottom());
    scroll.clip_fade(0.0, 40.0, 0.0, SINKS).child(column)
}

/// Where an answer comes from, each site as a link.
fn links(look: Look, sources: &[String]) -> El {
    row().w_full().flex_wrap().gap(12.0).pt(8.0).children(sources.iter().map(|url| {
        let to = url.clone();
        quiet_button(look, 12.5, site(url)).key(format!("source-{url}")).max_w(260.0).on_press(move |ui: &mut Ui| {
            ui.act(WindowKind::Main, Action::OpenExternal { url: to.clone() });
        })
    }))
}

fn site(url: &str) -> String {
    let rest = url.strip_prefix("https://").or_else(|| url.strip_prefix("http://"));
    let rest = rest.map_or(url, |rest| rest.strip_prefix("www.").unwrap_or(rest));
    rest.split('/').next().unwrap_or(rest).to_owned()
}

fn drop_overlay(look: Look) -> El {
    // Down to the end of the field it covers, which would peep out below it.
    let card = el().key("drop-here").pin(Some(12.0), Some(12.0), Some(12.0), Some(0.0)).paint_order(2).radius(26.0).center();
    motion::fade(look.panel(card).border(1.0, look.ink_at(0.25)).border_dash(4.0, 3.0).hover_passes_below())
        .child(look.text(15.0, "Drop photos or files to send").color(look.ink_at(0.7)))
}
