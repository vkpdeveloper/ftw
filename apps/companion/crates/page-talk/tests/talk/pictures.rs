//! Pictures to look at: `CALMOS_SHOTS=/tmp/shots cargo test -p calm-page-talk --test talk -- --ignored`.

use std::time::Duration;

use calm_types::bridge::{Held, HeldSend, Look};
use calm_types::requests::{Messages, SmsMessages, SmsThreads};
use calm_types::{Action, Millis};
use calm_ui::Ui;
use calm_ui::testing::Stage;
use serde_json::json;

use crate::common::*;

type Dress = fn(Stage) -> Stage;

const DRESSES: [(&str, Dress); 8] = [
    ("dark-normal", |stage| stage),
    ("light-normal", Stage::light),
    ("dark-small", Stage::narrow),
    ("light-small", |stage| stage.light().narrow()),
    ("liquid-dark", Stage::liquid),
    ("liquid-light", |stage| stage.light().liquid()),
    ("paper-dark", paper),
    ("paper-light", |stage| paper(stage.light())),
];

/// A Mac set to the plain look, which has no glass.
fn paper(stage: Stage) -> Stage {
    stage.liquid().snap(|snap| snap.settings.look = Look::Paper)
}

/// Two more from an app that has one already.
fn stacked(stage: Stage) -> Stage {
    stage.snap(|snap| {
        let notifs = &mut snap.phone.as_mut().unwrap().notifications;
        for (key, title) in [("n1b", "Rahul"), ("n1c", "Family")] {
            let mut more = (*notifs[0]).clone();
            (more.key, more.title, more.messages, more.text) = (key.into(), title.into(), None, "See you there".into());
            notifs.insert(1, more.into());
        }
    })
}

fn with_history(stage: Stage) -> Stage {
    let at = |minutes: i64| stage.now - minutes * 60_000;
    let mut code = kept("h1", ("org.telegram.messenger", "Telegram"), "Riya", "•••••• is your OTP to sign in. Do not share it.", at(1));
    code.code_hidden = Some(true);
    let mut group = kept("h5", ("com.Slack", "Slack"), "#launch", "build is green, shipping at 5", at(70));
    (group.sender, group.gone, group.sub_text) = (Some("Rahul".into()), Some("deleted".into()), Some("Work".into()));
    let long = "The trek starts at six in the morning from the lower car park. ".repeat(9);
    let items = vec![
        code,
        kept("h2", WHATSAPP, "Ananya", "Are we still on for dinner?", at(3)),
        kept("h3", WHATSAPP, "Ananya", "Hey!", at(5)),
        kept("h4", GMAIL, "Your order has shipped", "Arriving Thursday. Track your package.", at(22)),
        group,
        kept(
            "h6",
            GMAIL,
            "Plans for the weekend and everything that has to be packed before we leave on Friday evening, please read",
            &long,
            at(60 * 26),
        ),
        kept("h7", ("com.google.android.calendar", "Calendar"), "Design review", "In 30 min, Room 4", at(60 * 27)),
    ];
    keep(&stage.host, items);
    stage
}

/// What the phone said before it went away.
fn said_before(ui: &mut Ui, now: Millis) {
    let thread =
        json!({ "threadId": "t1", "address": "+919800000001", "name": "Mom", "snippet": "Did you eat?", "time": now, "unread": false });
    ui.write_query(&SmsThreads { limit: Some(60) }, |_| serde_json::from_value(json!({ "threads": [thread] })).unwrap());
    let ask = SmsMessages { thread_id: "t1".into(), before: None, limit: Some(80) };
    ui.write_query(&ask, |_| Messages { messages: vec![text("m1", "Did you eat?", now, false)] });
}

/// Pictures run on a clock of their own, while a pause after typing needs real time. A picture waits for its images,
/// so slow ones give it that.
fn unhurried(stage: Stage) -> Stage {
    stage.host.on(|_, action| match action {
        Action::Image { reply, .. } => {
            std::thread::spawn(move || {
                std::thread::sleep(Duration::from_millis(900));
                reply.send(None);
            });
            None
        }
        other => Some(other),
    });
    stage
}

fn click(key: &str) -> serde_json::Value {
    json!({ "type": "click", "key": key })
}

#[test]
#[ignore = "writes pictures to look at"]
fn pictures_of_the_pages() {
    for (name, dress) in DRESSES {
        dress(messages()).png_after(&format!("messages-{name}"), &[click("thread-t1")]);
        dress(notifications()).png(&format!("notifications-{name}"));
        dress(with_history(notifications())).png_after(&format!("history-{name}"), &[click("History")]);
        let search = [click("History"), json!({ "type": "type", "text": "dinr" }), json!({ "type": "move", "x": 5, "y": 5 })];
        unhurried(dress(with_history(notifications()))).png_after(&format!("history-search-{name}"), &search);
        dress(chats()).png_after(&format!("chats-{name}"), &[click("chat-c1")]);
    }
}

#[test]
#[ignore = "writes pictures to look at"]
fn pictures_of_what_can_happen() {
    let menu = json!({ "type": "secondary-click", "key": "notif-n2" });
    notifications().png_after("menu-dark", std::slice::from_ref(&menu));
    notifications().light().png_after("menu-light", &[menu]);
    notifications().png_after("reply-dark", &[click("notif-n1/reply")]);
    stacked(notifications()).png_after("stack-dark", &[json!({ "type": "move", "x": 400, "y": 160 })]);
    stacked(notifications()).light().png("stack-light");
    let still = json!({ "type": "move", "x": 5, "y": 5 });
    let words = "A few words that take more than one line of the composer, so that it grows with them, over the end of the chat. And then some more.";
    let mut writing = vec![click("chat-c1"), click("composer-field"), json!({ "type": "type", "text": words })];
    writing.extend(std::iter::repeat_n(still, 6));
    chats().light().png_after("chats-writing", &writing);
    chats().png_after("chats-writing-dark", &writing);
    chats().light().narrow().png_after("chats-new-writing", &[click("new-chat"), json!({ "type": "type", "text": "Hi" })]);
    notifications().away().png("notifications-away");
    notifications().snap(|snap| snap.phone.as_mut().unwrap().notifications.clear()).png("notifications-empty");
    with_history(notifications())
        .png_after("history-open-dark", &[click("History"), json!({ "type": "scroll", "x": 540, "y": 500, "dy": 500 })]);
    notifications().png_after("history-empty", &[click("History")]);
    notifications().snap(|snap| snap.settings.notif_history = false).png_after("history-off", &[click("History")]);
    messages().png("messages-none-open");
    messages().narrow().png("messages-list-small");
    let new = messages();
    new.host.on(|_, action| match action {
        Action::OpenMirror => {
            std::thread::sleep(Duration::from_millis(300));
            None
        }
        other => Some(other),
    });
    new.png_after("messages-new", &[click("new-text"), json!({ "type": "type", "text": "an" }), click("screen")]);
    let long = messages();
    let now = long.now;
    long_thread(&long, 400);
    long.png_after("messages-long", &[click("thread-t1")]);
    let send = HeldSend::SmsSend { address: "+919800000001".into(), body: "On my way".into() };
    let held = Held { send, id: "x1".into(), phone_id: "fake-pixel".into(), at: now };
    messages()
        .away()
        .snap(move |snap| snap.held.push(held))
        .with(move |ui| said_before(ui, now))
        .png_after("messages-away", &[click("thread-t1")]);
    chats().png("chats-new");
    chats().liquid().png("chats-new-liquid");
    chats().narrow().png("chats-new-small");
    chats().away().png("chats-away");
}
