//! A page with every part of the kit on it, and a small one that reads the phone. They double as examples.
#![allow(dead_code)]

use calm_types::bridge::ImageId;
use calm_types::requests::*;
use calm_types::{View, WindowKind};
use calm_ui::chat::{ChatRow, Compose, chat_rows};
use calm_ui::icons::{ADD_01, COPY_01, DELETE_02, SEARCH_01, SMART_PHONE_01};
use calm_ui::kit::{Choice, Skeleton, focus_find};
use calm_ui::shell::PageSpec;
use calm_ui::{Load, MenuItem, Page, Parts, Ui, motion};
use rune::{Cx, El, TextEdit, col, el, row};

#[derive(Default)]
pub struct Board {
    pub words: TextEdit,
    pub name: TextEdit,
    pub on: bool,
    pub level: f32,
    pub kind: usize,
    pub sheet: bool,
    pub breaks: bool,
    pub compose: Compose,
    /// What the composer sent.
    pub sent: Vec<String>,
    pub busy: bool,
}

impl Page for Board {}

pub fn board(ui: &mut Ui) -> &mut Board {
    ui.page_mut()
}

pub const PARTS: PageSpec = PageSpec::new(View::Settings, parts).find(focus_find);
pub const TEXTS: PageSpec = PageSpec::new(View::Messages, texts).find(focus_find);
pub const PICTURES: PageSpec = PageSpec::new(View::Photos, pictures);
pub const TALK: PageSpec = PageSpec::new(View::Chats, talk);
pub const NOTICES: PageSpec = PageSpec::new(View::Notifications, notices);
pub const EMPTY: PageSpec = PageSpec::new(View::Calls, |ui, cx| {
    let look = ui.look(cx);
    look.page(
        "Calls",
        None,
        [look.empty("No calls yet", "Calls on your phone show up here.", Some(look.pill("Try again").key("again").on_press(nothing)))],
    )
});
pub const LOADING: PageSpec = PageSpec::new(View::Lists, |ui, cx| {
    let look = ui.look(cx);
    look.page("Lists", None, [look.skeleton(Skeleton::Rows, 6), look.skeleton(Skeleton::Tiles, 4)])
});

fn nothing(_: &mut Ui) {}

fn parts(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    let look = ui.look(cx);
    let page = ui.page::<Board>();
    assert!(!page.breaks, "this page breaks on purpose");
    let gap = |el: El| el.w_full().gap(8.0).pb(20.0).center_y().flex_wrap();
    look.page(
        "Settings",
        Some(look.pill("Clear").key("clear").on_press(|ui: &mut Ui, tx: &mut rune::Tx| ui.toast(tx, "Cleared"))),
        [
            gap(row())
                .child(look.pill("Quiet").key("quiet").on_press(nothing))
                .child(look.pill_on("Chosen", true).key("chosen").on_press(nothing))
                .child(look.icon_pill(&COPY_01, "Copy").key("copy").on_press(nothing))
                .child(look.small_solid_button("Save").key("small").on_press(nothing))
                .child(look.round_button(&ADD_01, "Add", 36.0).key("add").on_press(nothing))
                .child(look.round_button_on(&ADD_01, "Add more", 36.0).key("more").on_press(nothing))
                .child(look.pill("Not now").key("off").press_if(false, |_: &mut Ui| {})),
            gap(row())
                .child(look.solid_button("Pair phone").key("solid").on_press(nothing))
                .child(look.ghost_button("Not now").key("ghost").on_press(nothing))
                .child(look.keys("CommandOrControl+Shift+Space", ui.snap.os)),
            el().w_full().pb(20.0).child(
                look.pill_field("find-words", "Search settings", &page.words, |ui| &mut board(ui).words).icon(&SEARCH_01).find().el(),
            ),
            look.group(
                "Phone",
                [
                    look.row("Show notifications")
                        .detail("Those that come while the phone is locked too")
                        .trailing(look.switch(page.on, "Show notifications").key("switch").on_press(|ui: &mut Ui| board(ui).on ^= true))
                        .el(),
                    look.row("Quiet at night").trailing(look.switch(!page.on, "Quiet at night").key("switch-2").on_press(nothing)).el(),
                    look.row("Fake Pixel")
                        .leading(look.icon(&SMART_PHONE_01, 20.0))
                        .trailing(look.pill("Unpair").key("unpair").on_press(|ui: &mut Ui| board(ui).sheet = true))
                        .el(),
                    look.row("Look")
                        .trailing(look.segmented(
                            "look",
                            "Look",
                            page.kind,
                            [Choice::new(0, "Paper"), Choice::new(1, "Glass"), Choice::new(2, "Phone")],
                            |ui, _, kind| board(ui).kind = kind,
                        ))
                        .el(),
                    look.row("Sound")
                        .trailing(
                            el().w(180.0)
                                .child(look.slider("level", "Sound", page.level, (0.0, 1.0), 0.05, |ui, _, v| board(ui).level = v)),
                        )
                        .el(),
                ],
            ),
            el().w_full().py(20.0).child(look.progress("Download", Some(0.4))),
        ],
    )
    .maybe(page.sheet.then(|| {
        look.sheet("unpair-sheet", |ui, _| board(ui).sheet = false).title("Unpair Fake Pixel?").el([
            look.words(14.0, "This computer forgets the phone. Pair again to use them together.").color(look.muted),
            look.solid_button("Unpair").key("yes").mt(20.0).w_full().on_press(|ui: &mut Ui| board(ui).sheet = false),
        ])
    }))
}

fn texts(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    let look = ui.look(cx);
    let body = match ui.threads() {
        Load::Loading => look.skeleton(Skeleton::Rows, 3),
        Load::Failed(why) => look.empty("Could not load texts", &why.msg, None),
        Load::Ready(data) => col().w_full().children(data.threads.iter().enumerate().map(|(i, thread)| {
            let name = thread.name.as_deref().unwrap_or(&thread.address);
            let words = name.to_owned();
            let row = look
                .row(name.to_owned())
                .detail(thread.snippet.clone())
                .leading(look.avatar(ui, name, None, 38.0))
                .on_press(|_: &mut Ui| {})
                .el()
                .on_secondary_press(move |ui: &mut Ui, at, tx| {
                    let words = words.clone();
                    ui.open_menu(WindowKind::Main, tx, at, move |_| {
                        let words = words.clone();
                        vec![
                            MenuItem::new("Copy name").icon(&COPY_01).note("Ctrl C").on_press(move |_, tx| tx.copy(words.clone())),
                            MenuItem::sub("Open with", vec![MenuItem::new("Files"), MenuItem::words("Finding apps")]),
                            MenuItem::separator(),
                            MenuItem::new("Delete").icon(&DELETE_02).disabled(true),
                        ]
                    });
                });
            motion::row(row.key(format!("thread-{}", thread.thread_id)), i)
        })),
    };
    look.page("Messages", None, [body])
}

fn pictures(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    let look = ui.look(cx);
    let photos = ui.query(&PhotosRecent { limit: Some(60), before: None });
    let tiles = photos
        .ready()
        .into_iter()
        .flat_map(|data| &data.photos)
        .map(|photo| look.phone_image(ui, &ImageId::PhotoThumb(photo.id.clone()), 14.0).key(photo.id.clone()).aspect_ratio(1.0));
    look.wide_page("Photos", None, [el().w_full().auto_fill_columns(150.0).gap(8.0).children(tiles)])
}

fn talk(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    let look = ui.look(cx);
    let chat = ui.query(&ChatsGet { chat_id: "c1".into() });
    let messages: Vec<_> = chat.ready().into_iter().flat_map(|data| &data.messages).collect();
    let rows: Vec<El> = chat_rows(&messages, None, false)
        .iter()
        .filter_map(|row| match row {
            ChatRow::Message { key, message: calm_types::protocol::ChatMessage::User { text, attachments, .. }, .. } => Some(
                col()
                    .key(key.clone())
                    .w_full()
                    .items_end()
                    .gap(8.0)
                    .pb(16.0)
                    .maybe(attachments.as_ref().map(|files| look.attachments(ui, files)))
                    .child(look.words(15.5, text.clone())),
            ),
            ChatRow::Message { key, message: calm_types::protocol::ChatMessage::Assistant { text, .. }, streaming, .. } => {
                Some(el().w_full().pb(12.0).child(look.markdown(key, text, look.style(15.5).lh(15.5 * 1.6), *streaming)))
            }
            work => look.work_block(ui, cx, "c1", look.tint(), work),
        })
        .collect();
    let page = ui.page::<Board>();
    let composer = look.composer("talk", &page.compose, |ui| &mut board(ui).compose).placeholder("Message").busy(page.busy);
    let composer = composer.el(ui, |ui, _| {
        let (words, _) = board(ui).compose.take();
        board(ui).sent.push(words);
    });
    let rows = if page.kind == 1 { Vec::new() } else { rows };
    look.page("Assistant", None, rows.into_iter().chain([composer]))
}

fn notices(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    let look = ui.look(cx);
    let phone = ui.phone().map(|phone| (phone.id.clone(), phone.notifications.clone()));
    let cards = phone.into_iter().flat_map(|(id, notifs)| {
        notifs
            .into_iter()
            .map(|notif| {
                look.card(col())
                    .key(notif.key.clone())
                    .w_full()
                    .radius(18.0)
                    .padding(16.0)
                    .mb(8.0)
                    .gap(8.0)
                    .child(
                        row()
                            .gap(12.0)
                            .center_y()
                            .child(
                                look.notif_avatar(ui, Some(&id), &notif, 32.0, |size| look.app_icon(ui, &notif.pkg, &notif.app_name, size)),
                            )
                            .child(
                                col()
                                    .child(look.text(14.5, notif.title.clone()))
                                    .child(look.text(13.5, notif.text.clone()).color(look.muted)),
                            ),
                    )
                    .maybe(look.notif_buttons(&notif).on_reply(|_, _| {}).el())
            })
            .collect::<Vec<_>>()
    });
    let held = ui.held(|_| true).map(|held| look.held_reply(ui, held));
    look.page("Notifications", None, held.chain(cards))
}
