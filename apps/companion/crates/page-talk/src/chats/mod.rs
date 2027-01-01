//! Assistant: the chats with the assistant on the phone at the left, the open one at the right.

mod conversation;
mod turn;

use std::time::Duration;

use calm_logic::stream::AssistantStream;
use calm_logic::time::clock;
use calm_types::protocol::{ChatSummary, Feature};
use calm_types::requests::ChatsList;
use calm_types::{PushEvent, Snapshot, View, WindowKind};
use calm_ui::chat::Compose;
use calm_ui::icons::PENCIL_EDIT_02;
use calm_ui::kit::Skeleton;
use calm_ui::shell::PageSpec;
use calm_ui::{Load, Look, Page, Parts, Ui, motion, now};
use rune::{Cx, El, Tx, col, memo, row};

use self::turn::Pending;
use crate::parts::{ABOVE_DOCK, DOCK, WIDE, list_column, once, picked, quiet, scroller, told};

pub const PAGE: PageSpec = PageSpec::new(View::Chats, view);

/// The open conversation, as this computer has it.
#[derive(Default)]
struct Talk {
    /// Names it on screen. It stays when a new chat gets its id, so the chat neither loads nor comes in again.
    made: u32,
    /// `None` for a chat the phone does not have yet.
    chat_id: Option<String>,
    compose: Compose,
    /// The turn being answered.
    pending: Option<Pending>,
    stream: AssistantStream,
    /// Files are held over it.
    dropping: bool,
}

#[derive(Default)]
pub struct Chats {
    open: Option<Talk>,
    made: u32,
}

impl Page for Chats {
    fn on_push(ui: &mut Ui, window: WindowKind, event: &PushEvent, tx: &mut Tx) {
        if window == WindowKind::Main && matches!(event, PushEvent::Delta { .. } | PushEvent::Step { .. }) {
            turn::on_stream(ui, event, tx);
        }
    }

    fn on_state(ui: &mut Ui, before: &Snapshot, _: &mut Tx) {
        let id = |snap: &Snapshot| snap.phone.as_ref().map(|phone| phone.id.clone());
        // A chat of the phone that was in view.
        if id(before) != id(&ui.snap) {
            page(ui).open = None;
        }
    }
}

fn page(ui: &mut Ui) -> &mut Chats {
    ui.page_mut::<Chats>()
}

/// Opens a chat, or a new one.
fn open(ui: &mut Ui, chat_id: Option<String>) {
    let page = page(ui);
    page.made += 1;
    page.open = Some(Talk { made: page.made, chat_id, ..Talk::default() });
}

/// Wide windows open on a new chat, narrow ones on the list, unless a chat was picked elsewhere.
fn start(ui: &mut Ui, wide: bool) {
    match ui.take_chat_to_open() {
        Some(chat_id) => open(ui, chat_id),
        None if wide => open(ui, None),
        None => page(ui).open = None,
    }
}

fn view(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    page_view(ui, cx).on_unmount(|ui: &mut Ui, tx| {
        page(ui).open = None;
        tx.live_only();
    })
}

fn page_view(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    let look = ui.look(cx);
    let away = !ui.connected();
    let has = ui.has(Feature::Chats);
    // Away, the last copy of the chats still shows, read only.
    let chats = if has || away { ui.query(&ChatsList {}) } else { Load::Loading };
    if away && chats.ready().is_none() {
        return told(look, "Assistant", look.away_note(ui, cx));
    }
    if !away && !has {
        let how = "To chat here, set AI to On in CalmOS on the phone, under Settings > AI. Then in Settings > Computers, tap this computer and check that Assistant and chats is on.";
        return told(look, "Assistant", Some(look.empty("Assistant is off on the phone", how, None)));
    }
    let state = ui.page::<Chats>();
    let wide = cx.window_width() >= WIDE;
    let bot = chats.ready().and_then(|chats| chats.bot.as_deref()).filter(|bot| !bot.is_empty()).unwrap_or("your phone");
    let list = (wide || state.open.is_none()).then(|| list(ui, cx, look, &chats, wide));
    let talk = state.open.as_ref().map(|talk| conversation::view(ui, cx, look, talk, bot, wide));
    let phone = ui.phone().map(|phone| phone.id.as_str()).unwrap_or_default();
    row()
        .key("chats")
        .w_full()
        .h_full()
        .maybe(list)
        .child(
            col()
                .key("section")
                .h_full()
                .min_h(0.0)
                .min_w(0.0)
                .pb(ABOVE_DOCK)
                .when(wide || state.open.is_some(), |section| section.grow(1.0))
                .maybe(talk),
        )
        .child(once(format!("start-{phone}"), move |ui, _| start(ui, wide)))
}

fn list(ui: &Ui, cx: &mut Cx<Ui>, look: Look, chats: &Load<calm_types::requests::Chats>, wide: bool) -> El {
    let new = look.round_button(&PENCIL_EDIT_02, "New chat", 36.0).key("new-chat").on_press(|ui: &mut Ui| open(ui, None));
    let body = scroller("chat-list").px(4.0).pb(DOCK).gap(2.0);
    let body = match chats {
        Load::Loading => body.child(look.skeleton(Skeleton::Rows, 7)),
        Load::Failed(why) => body.child(look.empty("Could not load chats", &why.msg, None)),
        Load::Ready(chats) if chats.chats.is_empty() => body.child(row().px(12.0).py(8.0).child(quiet(look, 14.0, "No chats yet"))),
        Load::Ready(chats) => {
            let open = ui.page::<Chats>().open.as_ref().and_then(|talk| talk.chat_id.as_deref());
            let now = now(cx, Some(Duration::from_secs(60)));
            let mut chats: Vec<_> = chats.chats.iter().collect();
            chats.sort_by_key(|chat| std::cmp::Reverse(chat.updated));
            let tint = format!("{look:?}");
            body.children(chats.into_iter().enumerate().map(|(i, chat)| {
                let (active, when) = (open == Some(chat.id.as_str()), clock(chat.updated, now));
                memo(format!("chat-{}", chat.id), (&chat.title, active, &when, i, &tint), || {
                    motion::row(chat_row(look, chat, active, &when), i)
                })
            }))
        }
    };
    list_column(wide, 276.0)
        .px(16.0)
        .child(row().w_full().px(8.0).child(look.page_title("Assistant", Some(new))))
        .maybe(look.away_note(ui, cx).map(|note| row().key("away").w_full().px(4.0).child(note)))
        .child(body)
}

fn chat_row(look: Look, chat: &ChatSummary, active: bool, when: &str) -> El {
    let title = if chat.title.is_empty() { "Untitled chat" } else { &chat.title };
    let id = chat.id.clone();
    let row = motion::pressable(row().w_full().items_baseline().gap(8.0).radius(21.0))
        .px(12.0)
        .py(10.0)
        .role("button")
        .checked(active)
        .maybe(active.then(|| picked(look, "chats", 21.0)))
        .child(look.text(14.5, title).key("title").grow(1.0).min_w(0.0))
        .child(quiet(look, 12.0, when).key("time"))
        .on_press(move |ui: &mut Ui| open(ui, Some(id.clone())));
    if active { row } else { row.hover_fill(look.ink_at(0.05)) }
}
