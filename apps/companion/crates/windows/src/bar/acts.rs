//! What the bar asks of the host and the phone.

use std::sync::Arc;
use std::time::{Duration, Instant};

use calm_logic_bar::bar::{FILES_ROWS, FILES_WAIT_MS, HISTORY_ROWS, HISTORY_WAIT_MS, shortcut_rows};
use calm_logic_bar::memory::{prefix_key, remembered};
use calm_logic_bar::row::Enter;
use calm_logic_bar::timing::timed_as;
use calm_logic_bar::{PaletteRow, Press, Pressed, RowEdit, Tab, TabPress};
use calm_logic_host::accelerator::shortcut_keys;
use calm_types::action::BarKeyRow;
use calm_types::bar::{BarAction, BarTimeKind, MemoryChange};
use calm_types::bridge::HistoryQuery;
use calm_types::requests::{AppShortcutsGet, AssistantAsk, FilesSearch};
use calm_types::{Action, WindowKind};
use calm_ui::Ui;
use rune::Tx;

use super::{BarWindow, Level, changed, hide, reset, say, since, typed};

const NOT_DONE: &str = "That did not work";

/// A key as the bar writes it: "⌥ ⌘ R", "Ctrl Alt R".
pub(super) fn keys_text(ui: &Ui, accelerator: &str) -> String {
    shortcut_keys(accelerator, ui.snap.os).join(" ")
}

// Searches after a pause

pub(super) fn search_history(ui: &mut Ui, tx: &mut Tx) {
    if let Some(was) = ui.page_mut::<BarWindow>().history_wait.take() {
        ui.cancel(was);
    }
    let page = ui.page_mut::<BarWindow>();
    if !page.at_top() {
        page.history.cancel();
        return;
    }
    let Some(ask) = page.history.typed(&page.edit.text) else {
        page.found.history.clear();
        return;
    };
    let timer = ui.after(tx, Duration::from_millis(HISTORY_WAIT_MS), move |ui, tx| {
        tx.live_only();
        if !ui.page::<BarWindow>().history.is_current(&ask) {
            return;
        }
        let query = HistoryQuery { text: ask.query.clone(), pkg: None, phone_id: None, offset: None, limit: Some(HISTORY_ROWS) };
        ui.ask(
            WindowKind::Bar,
            |reply| Action::HistorySearch { query, reply },
            move |ui, tx, found| {
                let page = ui.page_mut::<BarWindow>();
                if page.history.is_current(&ask) {
                    let now = tx.unix_ms();
                    page.found.history = found.items.iter().map(|item| Arc::new(page.bar.history_row(item, &ask.query, now))).collect();
                    page.fill(now);
                }
            },
        );
    });
    ui.page_mut::<BarWindow>().history_wait = Some(timer);
}

pub(super) fn search_files(ui: &mut Ui, tx: &mut Tx) {
    if let Some(was) = ui.page_mut::<BarWindow>().files_wait.take() {
        ui.cancel(was);
    }
    let page = ui.page_mut::<BarWindow>();
    let Some(ask) = page.files.typed(&page.edit.text) else { return };
    let timer = ui.after(tx, Duration::from_millis(FILES_WAIT_MS), move |ui, tx| {
        tx.live_only();
        if !ui.page::<BarWindow>().files.is_current(&ask) {
            return;
        }
        ui.request_from(
            WindowKind::Bar,
            FilesSearch { q: ask.query.clone(), limit: Some(FILES_ROWS as u32) },
            None,
            move |ui, tx, found| {
                let page = ui.page_mut::<BarWindow>();
                if let Ok(found) = found
                    && page.files.is_current(&ask)
                {
                    let rows = found.entries.iter().take(FILES_ROWS).map(|entry| Arc::new(page.bar.file_row(entry))).collect();
                    page.found.files = (ask.text, rows);
                    page.fill(tx.unix_ms());
                }
            },
        );
    });
    ui.page_mut::<BarWindow>().files_wait = Some(timer);
}

// Ponshi

fn ask_ponshi(ui: &mut Ui, tx: &mut Tx, params: AssistantAsk, asked: String) {
    let page = ui.page::<BarWindow>();
    if let Some(why) = page.bar.ponshi_away() {
        let away = page.data().phone.as_ref().is_some_and(|phone| !phone.connected);
        return say(ui, tx, if away { format!("{why}. Try again once it is back.") } else { why });
    }
    if page.stream.busy() {
        return say(ui, tx, "Ponshi is still answering");
    }
    let page = ui.page_mut::<BarWindow>();
    page.asked = Some(asked);
    page.answer = None;
    page.copied = false;
    page.asked_at = Some(Instant::now());
    let tag = page.stream.start();
    page.put("");
    changed(ui, tx);
    ui.request_from(WindowKind::Bar, params, Some(tag.clone()), move |ui, tx, answer| {
        let page = ui.page_mut::<BarWindow>();
        if !page.stream.finish(&tag, answer.as_ref().err()) {
            return;
        }
        page.stream.flush();
        if let Ok(answer) = answer {
            if answer.chat_id.is_some() {
                page.chat_id.clone_from(&answer.chat_id);
            }
            if answer.choices.as_ref().is_some_and(|choices| !choices.is_empty()) {
                page.selected = None;
            }
            page.answer = Some(answer);
        }
        page.first_words();
        page.fill(tx.unix_ms());
        tx.animated();
    });
}

/// Opens Chats in the main window on this talk, as the phone keeps it. Older phones don't say which chat, so a new one opens.
pub(super) fn continue_chat(ui: &mut Ui, tx: &mut Tx) {
    let page = ui.page::<BarWindow>();
    let chat_id = page.answer.as_ref().and_then(|answer| answer.chat_id.clone()).or_else(|| page.chat_id.clone());
    act(ui, tx, None, BarAction::Chat { chat_id });
}

// Running a row

/// `of` is the row it came from, to rank it higher next time.
fn act(ui: &mut Ui, _: &mut Tx, of: Option<&PaletteRow>, action: BarAction) {
    let page = ui.page::<BarWindow>();
    if let Some(row) = of
        && page.bar.find(&row.id).is_some()
        && remembered(&row.id)
    {
        let pick = MemoryChange::Pick { id: row.id.clone(), prefix: prefix_key(&page.edit.text), at: calm_logic::time::now() };
        ui.act(WindowKind::Bar, Action::BarRemember(pick));
    }
    let what = timed_as(&action);
    let started = Instant::now();
    ui.ask(
        WindowKind::Bar,
        |reply| Action::BarRun { action, reply },
        move |ui, tx, outcome| {
            // A photo the person takes or a file fetched is not the bar's speed: only the rest count.
            if what.is_some() {
                ui.page_mut::<BarWindow>().time(BarTimeKind::Reply, since(started), what);
            }
            if !outcome.ok {
                return say(ui, tx, outcome.msg.unwrap_or_else(|| NOT_DONE.to_owned()));
            }
            if outcome.stay == Some(true) {
                // Done, with a word to say (a screenshot on its way): one Esc then hides the bar.
                put(ui, tx, "");
                return say(ui, tx, outcome.msg.unwrap_or_default());
            }
            reset(ui, tx);
            hide(ui);
        },
    );
}

/// Puts words in the field as if typed.
pub(super) fn put(ui: &mut Ui, tx: &mut Tx, text: &str) {
    ui.page_mut::<BarWindow>().put(text);
    typed(ui, tx);
}

pub(super) fn run(ui: &mut Ui, tx: &mut Tx, row: Option<Arc<PaletteRow>>, press: Press) {
    let Some(row) = row else { return };
    match row.press(press) {
        Pressed::Run(action) => act(ui, tx, Some(&row), action.clone()),
        Pressed::Type(text) => {
            // From a contact's Text, the words go into the bar's own field.
            ui.page_mut::<BarWindow>().enter_level(Level::Top, "");
            put(ui, tx, text);
        }
        Pressed::AskPonshi => {
            let text = ui.page::<BarWindow>().edit.text.trim().to_owned();
            ask_ponshi(ui, tx, AssistantAsk { text: Some(text.clone()), chat_id: None, choice: None }, text);
        }
        Pressed::Choose(id) => {
            ask_ponshi(ui, tx, AssistantAsk { text: None, chat_id: None, choice: Some(id.to_owned()) }, row.title.clone());
        }
        Pressed::ContinueChat => continue_chat(ui, tx),
        Pressed::Edit(edit) => {
            if let Level::Actions { of, .. } = &ui.page::<BarWindow>().level {
                let of = of.clone();
                change_row(ui, tx, edit, of);
            }
        }
        Pressed::Say(words) => say(ui, tx, words),
        Pressed::Nothing => {}
    }
}

/// Leaves a level for the text typed before it. False at the top.
pub(super) fn back(ui: &mut Ui, tx: &mut Tx) -> bool {
    let text = match &ui.page::<BarWindow>().level {
        Level::Top => return false,
        Level::Sub { back, .. } | Level::Actions { back, .. } | Level::Record { back, .. } => back.clone(),
    };
    stop_recording(ui);
    ui.page_mut::<BarWindow>().enter_level(Level::Top, text);
    changed(ui, tx);
    true
}

// A row's own actions

/// Cmd or Ctrl+K: the picked row's actions.
pub(super) fn open_actions(ui: &mut Ui, tx: &mut Tx) {
    let page = ui.page::<BarWindow>();
    let Some(of) = page.picked().filter(|row| row.has_actions()).cloned() else { return };
    let key = page.data().keys.get(&of.id).map(|key| keys_text(ui, key));
    let rows = page.bar.actions(&of, key.as_deref());
    let back = page.edit.text.clone();
    ui.page_mut::<BarWindow>().enter_level(Level::Actions { of, rows, back }, "");
    changed(ui, tx);
}

fn change_row(ui: &mut Ui, tx: &mut Tx, edit: RowEdit, of: Arc<PaletteRow>) {
    back(ui, tx);
    let id = of.id.clone();
    let remember = |ui: &Ui, change| ui.act(WindowKind::Bar, Action::BarRemember(change));
    match edit {
        RowEdit::Pin | RowEdit::Unpin => {
            let on = edit == RowEdit::Pin;
            remember(ui, MemoryChange::Pin { id, on });
            say(ui, tx, format!("{} {}", of.title, if on { "pinned" } else { "unpinned" }));
        }
        RowEdit::Hide => {
            remember(ui, MemoryChange::Hide { id });
            say(ui, tx, format!("{} hidden from results", of.title));
        }
        RowEdit::Copy => {
            let action = BarAction::Copy { text: of.copied().to_owned() };
            ui.ask(WindowKind::Bar, |reply| Action::BarRun { action, reply }, |ui, tx, _| say(ui, tx, "Copied"));
        }
        RowEdit::SetKey => {
            let page = ui.page_mut::<BarWindow>();
            let back = page.edit.text.clone();
            page.enter_level(Level::Record { of, back }, "");
            changed(ui, tx);
            say(ui, tx, "");
            // CalmOS's own shortcuts step aside so their keys reach the bar.
            ui.act(WindowKind::Bar, Action::ShortcutRecording { on: true });
        }
        RowEdit::RemoveKey => {
            let action = |reply| Action::SetBarShortcut { id, accelerator: String::new(), row: None, reply };
            ui.ask(WindowKind::Bar, action, move |ui, tx, outcome| {
                say(ui, tx, outcome.err().unwrap_or_else(|| format!("{} has no shortcut now", of.title)));
            });
        }
    }
}

// Set shortcut

pub(super) fn stop_recording(ui: &mut Ui) {
    let page = ui.page_mut::<BarWindow>();
    if page.recording() {
        page.level = Level::Top;
        page.visit += 1;
        ui.act(WindowKind::Bar, Action::ShortcutRecording { on: false });
    }
}

/// Leaves Set shortcut without a key, back on the text typed before.
pub(super) fn cancel_record(ui: &mut Ui, tx: &mut Tx) {
    if ui.page::<BarWindow>().recording() {
        back(ui, tx);
    }
}

pub(super) fn save_key(ui: &mut Ui, accelerator: String) {
    let page = ui.page::<BarWindow>();
    let Level::Record { of, .. } = &page.level else { return };
    let (of, visit) = (of.clone(), page.visit);
    let row = BarKeyRow {
        title: of.title.clone(),
        action: of.run().map(|run| run.action.clone()),
        fill: (of.enter == Enter::Fill).then(|| of.typed().to_owned()),
    };
    let action = |reply| Action::SetBarShortcut { id: of.id.clone(), accelerator: accelerator.clone(), row: Some(row), reply };
    ui.ask(WindowKind::Bar, action, {
        let (of, accelerator) = (of.clone(), accelerator.clone());
        move |ui, tx, outcome| {
            if ui.page::<BarWindow>().visit != visit {
                return;
            }
            match outcome {
                Ok(()) => {
                    back(ui, tx);
                    let keys = keys_text(ui, &accelerator);
                    say(ui, tx, format!("{keys} runs {} now", of.title));
                }
                // Another key may work: still listening.
                Err(why) => say(ui, tx, if why.is_empty() { "This shortcut was not saved".to_owned() } else { why }),
            }
        }
    });
}

// Tab

/// Tab on a row: a contact's numbers, an app's shortcuts, or its words in the field.
pub(super) fn open_sub(ui: &mut Ui, tx: &mut Tx) {
    let page = ui.page::<BarWindow>();
    let Some(row) = page.picked().cloned() else { return };
    let back = page.edit.text.clone();
    match row.tab() {
        TabPress::Nothing => {}
        TabPress::Type(text) => put(ui, tx, text),
        TabPress::Open(Tab::Contact(contact)) => {
            let rows = page.bar.contact_rows(contact);
            let placeholder = format!("Numbers of {}", contact.name);
            ui.page_mut::<BarWindow>().enter_level(Level::Sub { rows, back, placeholder }, "");
            changed(ui, tx);
        }
        TabPress::Open(Tab::App { pkg, label }) => {
            if !page.here() {
                let why = page.data().phone.as_ref().map_or("No phone paired".to_owned(), |phone| format!("{} is away", phone.name));
                return say(ui, tx, why);
            }
            let mirror = matches!(row.run().map(|run| &run.action), Some(BarAction::App { mirror: true, .. }));
            let (pkg, label, visit) = (pkg.clone(), label.clone(), page.visit);
            ui.request_from(WindowKind::Bar, AppShortcutsGet { pkg: pkg.clone() }, None, move |ui, tx, answer| {
                let shortcuts = match answer {
                    Ok(answer) => answer.shortcuts,
                    Err(why) => {
                        return say(ui, tx, if why.msg.is_empty() { "The phone did not answer".to_owned() } else { why.msg });
                    }
                };
                if shortcuts.is_empty() {
                    return say(ui, tx, format!("{label} has no shortcuts"));
                }
                // The person went on to something else while the phone answered.
                if ui.page::<BarWindow>().visit != visit {
                    return;
                }
                let rows = shortcut_rows(&pkg, &label, &shortcuts, mirror);
                ui.page_mut::<BarWindow>().enter_level(Level::Sub { rows, back, placeholder: format!("Shortcuts of {label}") }, "");
                changed(ui, tx);
            });
        }
    }
}
