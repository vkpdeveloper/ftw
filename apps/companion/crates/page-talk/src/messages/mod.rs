//! Messages: the phone's conversations at the left, the open one at the right.

mod bubbles;
mod loaded;
mod send;
mod thread;

use std::cell::RefCell;
use std::collections::{HashMap, HashSet};
use std::path::PathBuf;
use std::rc::Rc;

use calm_logic::reads::THREADS;
use calm_logic::readstate::{newest_time, shows_newest};
use calm_logic::texts::{same_number, thread_people, thread_title};
use calm_logic::time::clock;
use calm_types::bridge::HeldSend;
use calm_types::protocol::{Feature, SmsThread};
use calm_types::requests::{SmsMessages, Threads};
use calm_types::{PushEvent, Snapshot, View, WindowKind};
use calm_ui::icons::{PENCIL_EDIT_02, SEARCH_01};
use calm_ui::kit::{FIND, Skeleton};
use calm_ui::shell::PageSpec;
use calm_ui::{ContactSearch, Look, Page, Parts, Ui, motion, now};
use rune::{Cx, El, TextEdit, Tx, col, memo, row};

use self::bubbles::Cached;
use self::loaded::{Loaded, PAGE as TEXTS};
use self::send::Outgoing;
use crate::parts::{ABOVE_DOCK, DOCK, WIDE, list_column, middle, once, picked, quiet, scroller, told};

pub const PAGE: PageSpec = PageSpec::new(View::Messages, view).find(|_, tx| tx.focus(FIND, false));

const TEXT_FIELD: &str = "text-message";
const ADDRESS_FIELD: &str = "text-address";

/// The open conversation. One not on the phone yet has no thread id.
#[derive(Clone, Debug, PartialEq)]
struct Open {
    /// The phone it was opened on; with another phone in view it does not show.
    phone: Option<String>,
    thread: SmsThread,
    /// Opened to write: the number is set and the text field takes the focus.
    compose: bool,
}

impl Open {
    fn thread_id(&self) -> Option<&str> {
        Some(self.thread.thread_id.as_str()).filter(|id| !id.is_empty())
    }

    /// Everyone in a group.
    fn group(&self) -> Option<&[String]> {
        self.thread.addresses.as_deref().filter(|people| people.len() > 1)
    }

    /// Who it goes to is still being typed.
    fn choosing(&self) -> bool {
        self.thread_id().is_none() && self.thread.name.is_none() && !self.compose
    }

    fn key(&self) -> String {
        let phone = self.phone.as_deref().unwrap_or_default();
        match self.thread_id() {
            Some(id) => format!("{phone}/{id}"),
            None => format!("{phone}/new:{}", self.thread.address),
        }
    }

    /// A text waiting for the phone goes to this conversation.
    fn takes(&self, send: &HeldSend) -> bool {
        let address = &self.thread.address;
        matches!(send, HeldSend::SmsSend { address: to, .. } if self.group().is_none() && !address.is_empty() && same_number(to, address))
    }
}

fn new_thread(address: String, name: Option<String>) -> SmsThread {
    SmsThread {
        thread_id: String::new(),
        address,
        name,
        snippet: String::new(),
        time: 0,
        unread: false,
        addresses: None,
        names: None,
        group: None,
    }
}

/// What a conversation remembers. Leaving one with something unsent keeps it for when it opens again.
#[derive(Default)]
struct Talk {
    key: String,
    /// Finds it again when an answer comes, also after a new conversation became a thread.
    made: u32,
    thread_id: Option<String>,
    address: TextEdit,
    text: TextEdit,
    /// Pictures from this computer for the next text.
    attached: Vec<PathBuf>,
    sending: bool,
    search: ContactSearch,
    outbox: Vec<Outgoing>,
    loaded: RefCell<Loaded>,
    rows: RefCell<Option<Cached>>,
    /// The first text shown is near, so older ones are wanted.
    near_top: bool,
}

impl Talk {
    fn unsent(&self) -> bool {
        self.sending || !self.outbox.is_empty() || !self.attached.is_empty() || !self.text.text.trim().is_empty()
    }

    /// The part of the address field being typed: after the last comma or semicolon.
    fn typed(&self) -> &str {
        let text = &self.address.text;
        text.rsplit([',', ';']).next().unwrap_or(text)
    }
}

/// A conversation asked for from elsewhere, opened once the threads are here.
struct Wanted {
    address: String,
    name: Option<String>,
    thread_id: Option<String>,
}

#[derive(Default)]
pub struct Messages {
    query: TextEdit,
    open: Option<Open>,
    talk: Talk,
    left: HashMap<String, Talk>,
    made: u32,
    wanted: Option<Wanted>,
    /// The first text to a new number makes its thread on the phone: which conversation sent it, and to whom.
    sent_to: Option<(u32, Vec<String>)>,
    /// Pictures the phone has no thumbnail of, so they show by name.
    no_picture: HashSet<String>,
}

impl Page for Messages {
    fn on_push(ui: &mut Ui, window: WindowKind, event: &PushEvent, tx: &mut Tx) {
        if window != WindowKind::Main {
            return;
        }
        match event {
            PushEvent::Compose { address, name, thread_id } => {
                let wanted = Wanted { address: address.clone(), name: name.clone(), thread_id: thread_id.clone() };
                ui.page_mut::<Messages>().wanted = Some(wanted);
            }
            // The new text is seen to arrive.
            PushEvent::Sms { .. } if ui.view == View::Messages => tx.animated(),
            PushEvent::HeldSent { held, .. } => send::held_went(ui, tx, held),
            _ => {}
        }
    }

    fn on_state(ui: &mut Ui, before: &Snapshot, tx: &mut Tx) {
        let ids = |snap: &Snapshot| snap.held.iter().map(|held| held.id.clone()).collect::<Vec<_>>();
        if ui.view == View::Messages && ids(before) != ids(&ui.snap) {
            tx.animated();
        }
    }
}

fn page(ui: &mut Ui) -> &mut Messages {
    ui.page_mut::<Messages>()
}

fn talk(ui: &mut Ui) -> &mut Talk {
    &mut page(ui).talk
}

/// The conversation an answer is for: the open one, or one that was left.
fn talk_made(ui: &mut Ui, made: u32) -> Option<&mut Talk> {
    let page = page(ui);
    if page.talk.made == made { Some(&mut page.talk) } else { page.left.values_mut().find(|talk| talk.made == made) }
}

/// The open conversation, unless another phone is in view.
fn opened(ui: &Ui) -> Option<&Open> {
    let phone = ui.phone().map(|phone| phone.id.as_str());
    ui.page::<Messages>().open.as_ref().filter(|open| open.phone.as_deref() == phone)
}

/// Opens a conversation, or none, and puts the focus where writing starts.
fn show(ui: &mut Ui, tx: &mut Tx, thread: Option<SmsThread>, compose: bool) {
    let phone = ui.phone().map(|phone| phone.id.clone());
    let open = thread.map(|thread| Open { phone, thread, compose });
    let page = page(ui);
    let key = open.as_ref().map(Open::key).unwrap_or_default();
    if key != page.talk.key || page.talk.made == 0 {
        page.made += 1;
        let next = page.left.remove(&key).unwrap_or_else(|| Talk {
            thread_id: open.as_ref().and_then(Open::thread_id).map(str::to_owned),
            made: page.made,
            key,
            ..Talk::default()
        });
        leave(page, next);
    }
    if let Some(open) = &open {
        if open.choosing() {
            tx.focus_when_shown(ADDRESS_FIELD, false);
        } else if open.compose {
            tx.focus_when_shown(TEXT_FIELD, false);
        }
    }
    page.open = open;
}

/// Puts `next` in place of the open conversation, and keeps what that one has unsent.
fn leave(page: &mut Messages, next: Talk) {
    let was = std::mem::replace(&mut page.talk, next);
    if was.unsent() && !was.key.is_empty() {
        // Its texts are asked for again, so they need not stay.
        let kept = Talk { loaded: RefCell::default(), rows: RefCell::default(), near_top: false, ..was };
        page.left.insert(kept.key.clone(), kept);
    }
}

/// The page was left: it opens again on the list, as a fresh one.
fn left_page(ui: &mut Ui, tx: &mut Tx) {
    let page = page(ui);
    leave(page, Talk::default());
    page.open = None;
    page.query = TextEdit::default();
    tx.live_only();
}

/// Opens what was asked for from elsewhere. A thread the list does not have leaves the list as it is.
fn open_wanted(ui: &mut Ui, tx: &mut Tx) {
    let Some(threads) = ui.threads().ready().cloned() else { return };
    let Some(Wanted { address, name, thread_id }) = page(ui).wanted.take() else { return };
    let known = |thread: &&SmsThread| match &thread_id {
        Some(id) => thread.thread_id == *id,
        None => same_number(&thread.address, &address),
    };
    let found = threads.threads.iter().find(known).cloned();
    let thread = match thread_id {
        Some(_) => found,
        None => Some(found.unwrap_or_else(|| new_thread(address, name))),
    };
    if let Some(thread) = thread {
        show(ui, tx, Some(thread), true);
    }
}

/// The thread made by the first text of the open conversation, once the list has it.
fn made_thread<'a>(page: &Messages, threads: &'a [SmsThread]) -> Option<&'a SmsThread> {
    let (_, to) = page.sent_to.as_ref().filter(|(made, _)| *made == page.talk.made)?;
    threads.iter().find(|thread| {
        let one = std::slice::from_ref(&thread.address);
        let people = thread.addresses.as_deref().filter(|people| !people.is_empty()).unwrap_or(one);
        people.len() == to.len() && to.iter().all(|to| people.iter().any(|person| same_number(person, to)))
    })
}

/// A new conversation is a thread now. It keeps its place on screen, what was typed since and what is still going out.
fn become_thread(ui: &mut Ui, tx: &mut Tx) {
    let Some(threads) = ui.threads().ready().cloned() else { return };
    let phone = ui.phone().map(|phone| phone.id.clone());
    let page = page(ui);
    let Some(thread) = made_thread(page, &threads.threads).cloned() else { return };
    page.sent_to = None;
    let open = Open { phone, thread, compose: false };
    page.talk.key = open.key();
    page.talk.thread_id = open.thread_id().map(str::to_owned);
    page.open = Some(open);
    tx.focus_when_shown(TEXT_FIELD, false);
}

fn view(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    page_view(ui, cx).on_unmount(left_page)
}

fn page_view(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    let look = ui.look(cx);
    let threads = ui.threads();
    let away = !ui.connected();
    // Away, the last copy of the texts still shows, read only.
    if away && threads.ready().is_none() {
        return told(look, "Messages", look.away_note(ui, cx));
    }
    if let Some(why) = threads.failed() {
        let words = if why.code == "unsupported" {
            let body = "This version of CalmOS on the phone leaves texts out. The full version shares them once you turn on Settings > Computers > Text messages.";
            look.empty("This phone does not share texts", body, None)
        } else {
            look.empty("Could not load texts", &why.msg, None)
        };
        return told(look, "Messages", Some(words));
    }
    let state = ui.page::<Messages>();
    let open = opened(ui);
    let wide = cx.window_width() >= WIDE;
    let list = (wide || open.is_none()).then(|| list(ui, cx, look, threads.ready(), wide));
    let section = match open {
        Some(open) => Some(thread::view(ui, cx, look, open, wide)),
        None => wide.then(|| middle(Some(quiet(look, 14.0, "Pick a conversation")))),
    };
    let ready = threads.ready();
    row()
        .key("messages")
        .w_full()
        .h_full()
        .px(16.0)
        .maybe(list)
        .maybe(section.map(|section| {
            col()
                .key("section")
                .h_full()
                .min_h(0.0)
                .grow(1.0)
                .min_w(0.0)
                .pb(ABOVE_DOCK)
                .when(wide, |section| section.pl(20.0))
                .child(section)
        }))
        .maybe((ready.is_some() && state.wanted.is_some()).then(|| once("wanted", open_wanted)))
        .maybe(
            ready
                .and_then(|ready| made_thread(state, &ready.threads))
                .map(|thread| once(format!("made-{}", thread.thread_id), become_thread)),
        )
        .maybe(read_mark(ui, cx, open, ready))
}

/// An open conversation whose newest text shows is read: here, and on the phone when it takes that. Texts loaded
/// before a newer one came do not count for it. A phone that has not taken it as read yet is asked again.
fn read_mark(ui: &Ui, cx: &Cx<Ui>, open: Option<&Open>, threads: Option<&Rc<Threads>>) -> Option<El> {
    let id = open?.thread_id().filter(|_| cx.window_focused())?;
    let thread = threads?.threads.iter().find(|thread| thread.thread_id == id)?;
    let texts = ui.query(&first_page(id));
    let newest = newest_time(&texts.ready()?.messages);
    if !shows_newest(thread, id, newest) {
        return None;
    }
    // A new answer from the phone is a new address, also when it says the same.
    let answer = ui.query(&THREADS).ready().map_or(0, |answer| Rc::as_ptr(answer) as usize);
    let key = format!("read-{id}-{}-{}-{answer}", thread.time, ui.has(Feature::ReadSync));
    let thread = thread.clone();
    Some(once(key, move |ui, tx| ui.mark_thread_read(tx, &thread)))
}

fn first_page(thread_id: &str) -> SmsMessages {
    SmsMessages { thread_id: thread_id.to_owned(), before: None, limit: Some(TEXTS) }
}

fn matching<'a>(threads: &'a [SmsThread], query: &str) -> Vec<&'a SmsThread> {
    let query = query.trim().to_lowercase();
    let holds = |thread: &&SmsThread| {
        let numbers = thread.addresses.as_ref().map_or_else(|| thread.address.clone(), |people| people.join(" "));
        format!("{} {numbers} {}", thread_people(thread).join(" "), thread.snippet).to_lowercase().contains(&query)
    };
    threads.iter().filter(|thread| query.is_empty() || holds(thread)).collect()
}

fn list(ui: &Ui, cx: &mut Cx<Ui>, look: Look, threads: Option<&Rc<Threads>>, wide: bool) -> El {
    let state = ui.page::<Messages>();
    let searching = !state.query.text.trim().is_empty();
    let new = look
        .round_button(&PENCIL_EDIT_02, "New text", 36.0)
        .key("new-text")
        .on_press(|ui: &mut Ui, tx: &mut Tx| show(ui, tx, Some(new_thread(String::new(), None)), false));
    let body = scroller("threads").px(4.0).pb(DOCK).gap(2.0);
    let body = match threads.map(|threads| matching(&threads.threads, &state.query.text)) {
        None => body.child(look.skeleton(Skeleton::Rows, 8)),
        Some(shown) if shown.is_empty() => body.child(look.empty(if searching { "No matches" } else { "No texts yet" }, "", None)),
        Some(shown) => {
            let open = opened(ui).and_then(Open::thread_id);
            let now = now(cx, None);
            let tint = format!("{look:?}");
            body.children(shown.into_iter().enumerate().map(|(i, thread)| {
                let (active, when) = (open == Some(thread.thread_id.as_str()), clock(thread.time, now));
                memo(format!("thread-{}", thread.thread_id), (thread, active, wide, &when, i, &tint), || {
                    motion::row(thread_row(look, thread, active, wide, &when), i)
                })
            }))
        }
    };
    list_column(wide, 300.0)
        .child(row().w_full().px(8.0).child(look.page_title("Messages", Some(new))))
        .maybe(look.away_note(ui, cx).map(|note| row().key("away").w_full().px(4.0).child(note)))
        .child(
            row()
                .key("find-row")
                .w_full()
                .px(4.0)
                .pb(8.0)
                .child(look.pill_field("find-text", "Search", &state.query, |ui| &mut page(ui).query).icon(&SEARCH_01).find().el()),
        )
        .child(body)
}

/// The name of who a conversation is with. It glides from the list to the top of the conversation, and back.
fn name_of(name: El, thread_id: &str) -> El {
    name.matched(format!("name-{thread_id}")).matched_motion(motion::soft())
}

fn thread_row(look: Look, thread: &SmsThread, active: bool, wide: bool, when: &str) -> El {
    let title = look.text(14.5, thread_title(thread)).key("title");
    let title = if thread.unread { title.font(look.weight(14.5, 600.0)) } else { title };
    // Side by side both names show; in a small window the one goes to the other's place.
    let title = if wide { title } else { name_of(title, &thread.thread_id) };
    let snippet = quiet(look, 13.0, thread.snippet.replace('\n', " ")).key("snippet");
    let opens = thread.clone();
    let row = motion::pressable(col().w_full().radius(18.0))
        .px(12.0)
        .py(10.0)
        .role("button")
        .checked(active)
        .maybe(active.then(|| picked(look, "threads", 18.0)))
        .child(
            row()
                .key("head")
                .w_full()
                .items_baseline()
                .gap(8.0)
                .child(title.min_w(0.0).shrink())
                .child(rune::el().grow(1.0))
                .child(quiet(look, 12.0, when)),
        )
        .child(if thread.unread { snippet.color(look.ink_at(0.8)) } else { snippet }.w_full())
        .on_press(move |ui: &mut Ui, tx: &mut Tx| show(ui, tx, Some(opens.clone()), false));
    if active { row } else { row.hover_fill(look.ink_at(0.05)) }
}
