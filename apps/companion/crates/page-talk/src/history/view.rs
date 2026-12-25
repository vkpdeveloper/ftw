//! The search field, the filters, and the list below them.

use calm_logic::history::history_kept_note;
use calm_logic::time::local;
use calm_logic_host::settingstree::SettingsSection;
use calm_page_setup::open_at;
use calm_types::action::SettingsPatch;
use calm_types::bridge::HistoryStats;
use calm_types::{Action, WindowKind};
use calm_ui::icons::SEARCH_01;
use calm_ui::{Look, Parts, Ui, motion};
use rune::{Cx, El, Span, Tx, col, el, rich, row};

use super::{History, PAGE, entry, forget, left, load_more, opened, page, run, typed};
use crate::parts::{clear_button, once, quiet, quiet_button, word_button};

/// The next page is asked for when the end is this near.
const NEAR_END: f32 = 600.0;

pub fn view(ui: &Ui, _: &mut Cx<Ui>, look: Look, tabs: El) -> El {
    look.page("Notifications", Some(tabs), body(ui, look))
        .key("history")
        .on_scroll_tail_gap_if(NEAR_END, |ui: &mut Ui, far| {
            let page = page(ui);
            page.near_end = !far;
            if !far && page.placing.is_none() {
                load_more(ui);
            }
            false
        })
        .child(once("history", opened).on_unmount(left))
}

fn body(ui: &Ui, look: Look) -> Vec<El> {
    let state = ui.page::<History>();
    let on = ui.snap.settings.notif_history;
    let note = state.note.then(|| kept_note(ui, look));
    let empty = state.stats.as_ref().is_some_and(|stats| !stats.loading && stats.count == 0);
    if empty && !on {
        let turn_on = look.pill("Turn on").key("history-on").on_press(|ui: &mut Ui| {
            let patch = SettingsPatch::from([("notifHistory".to_owned(), true.into())]);
            ui.act(WindowKind::Main, Action::SetSettings { patch });
        });
        let why = "Turn it on to keep every notification from your phone on this computer, to search later.";
        return vec![look.empty("Notification history is off", why, Some(turn_on))];
    }
    if empty {
        let why = "Notifications from your phone are kept here as they come in, on this computer only.";
        return note.into_iter().chain([look.empty("Nothing saved yet", why, None)]).collect();
    }
    let searching = !state.text.text.is_empty();
    let count = state.stats.as_ref().map_or(0, |stats| stats.count);
    let label = if count > 0 { format!("Search {} notifications", number(count)) } else { "Search notifications".into() };
    let mut field = look.pill_field("find-history", &label, &state.text, |ui| &mut page(ui).text).icon(&SEARCH_01).find().on_change(typed);
    if searching {
        field = field.trailing(clear_button(look, |ui, _| {
            page(ui).text.replace_text("");
            run(ui, PAGE, false);
        }));
    }
    let nothing = state.page.as_ref().filter(|page| page.items.is_empty()).map(|_| {
        if searching {
            look.empty(format!("Nothing matches \"{}\"", state.text.text.trim()), "Try fewer words, or another spelling.", None)
        } else {
            look.empty("Nothing here", "", None)
        }
    });
    let more = state.page.as_ref().filter(|page| page.items.len() < page.total).map(|_| {
        let pill = look.pill("Load more").key("load-more").press_if(!state.more, |ui: &mut Ui| load_more(ui));
        el().w_full().center().pt(16.0).child(pill)
    });
    let parts = [
        Some(el().w_full().pt(4.0).child(field.el())),
        note,
        state.stats.as_ref().and_then(|stats| filters(ui, look, state, stats)),
        Some(counts(look, state, on)),
        nothing,
        (!state.lines.is_empty()).then(|| entry::list(state, look)),
        more,
    ];
    parts.into_iter().flatten().collect()
}

fn number(n: usize) -> String {
    local().number(n as i64)
}

/// "Kept on this computer for 90 days. Change in Settings.", on the first visit only.
fn kept_note(ui: &Ui, look: Look) -> El {
    let words = history_kept_note(ui.snap.settings.notif_history_days);
    let (kept, change) = words.split_once(". ").unwrap_or((&words, ""));
    let color = look.ink_at(0.6);
    let link = rich(change.to_owned(), vec![Span::new(0, change.len()).underline(look.ink_at(0.3))])
        .font(look.style(12.5))
        .color(color)
        .group_color(look.ink);
    row()
        .key("kept-note")
        .w_full()
        .flex_wrap()
        .gap(3.5)
        .px(6.0)
        .pt(10.0)
        .child(look.text(12.5, format!("{kept}.")).color(color))
        .child(word_button().key("change-kept").child(link).on_press(|ui: &mut Ui| open_at(ui, SettingsSection::History)))
}

fn count_line(total: usize, searching: bool, app: Option<&str>) -> String {
    match (total, searching, app) {
        (1, true, _) => "1 match".into(),
        (_, true, _) => format!("{} matches", number(total)),
        (1, false, None) => "1 notification".into(),
        (1, false, Some(app)) => format!("1 notification from {app}"),
        (_, false, None) => format!("{} notifications", number(total)),
        (_, false, Some(app)) => format!("{} notifications from {app}", number(total)),
    }
}

/// How many there are, and deleting an app's history.
fn counts(look: Look, state: &History, on: bool) -> El {
    let app = state.app_name();
    let words = match (&state.page, &state.stats) {
        (Some(page), _) => count_line(page.total, !state.text.text.is_empty(), app),
        (None, Some(stats)) if stats.loading => "Reading history".into(),
        _ => String::new(),
    };
    let delete = (!state.pkg.is_empty()).then(|| {
        if state.forgetting {
            let keep = look.pill("Keep").key("keep-history").on_press(|ui: &mut Ui| page(ui).forgetting = false);
            let delete = look.pill_on("Delete", true).key("delete-history").on_press(forget);
            motion::fade(row().key("sure").gap(8.0).center_y()).child(keep).child(delete)
        } else {
            quiet_button(look, 12.5, format!("Delete {}'s history", app.unwrap_or("this app")))
                .key("forget-history")
                .on_press(|ui: &mut Ui| page(ui).forgetting = true)
        }
    });
    row()
        .key("counts")
        .w_full()
        .min_h(32.0)
        .center_y()
        .justify_between()
        .gap(12.0)
        .px(6.0)
        .pt(4.0)
        .child(quiet(look, 12.5, words))
        .maybe((!on).then(|| quiet(look, 12.5, "Saving is off")))
        .maybe(delete)
}

/// All apps, then each app in the history, most notifications first; phones too when there are two or more.
fn filters(ui: &Ui, look: Look, state: &History, stats: &HistoryStats) -> Option<El> {
    if stats.apps.len() < 2 {
        return None;
    }
    let apps = stats.apps.iter().map(|app| {
        let icon = look.app_icon(ui, &app.pkg, &app.app_name, 18.0);
        let pkg = app.pkg.clone();
        chip(look, &app.app_name, Some(icon), state.pkg == app.pkg).key(format!("app-{pkg}")).on_press(move |ui: &mut Ui, tx: &mut Tx| {
            tx.animated();
            pick(ui, |page| &mut page.pkg, &pkg);
        })
    });
    let all = chip(look, "All apps", None, state.pkg.is_empty()).key("all-apps").on_press(|ui: &mut Ui| pick(ui, |page| &mut page.pkg, ""));
    let apps = row().key("apps").w_full().gap(6.0).pb(2.0).scroll_x().child(all).children(apps);
    let phones = (stats.phones.len() > 1).then(|| {
        let all = chip(look, "All phones", None, state.phone.is_empty())
            .key("all-phones")
            .on_press(|ui: &mut Ui| pick(ui, |page| &mut page.phone, ""));
        row().key("phones").w_full().flex_wrap().gap(6.0).child(all).children(stats.phones.iter().map(|phone| {
            let id = phone.id.clone();
            chip(look, &phone.name, None, state.phone == phone.id)
                .key(format!("phone-{id}"))
                .on_press(move |ui: &mut Ui| pick(ui, |page| &mut page.phone, &id))
        }))
    });
    Some(col().w_full().gap(8.0).pt(12.0).child(apps).maybe(phones))
}

/// Picks a filter; the picked one again lets go of it.
fn pick(ui: &mut Ui, of: fn(&mut History) -> &mut String, value: &str) {
    let page = page(ui);
    let now = of(page);
    *now = if now == value { String::new() } else { value.to_owned() };
    page.forgetting = false;
    run(ui, PAGE, false);
}

fn chip(look: Look, words: &str, icon: Option<El>, on: bool) -> El {
    let shape =
        motion::pressable(row().h(32.0).px(12.0).gap(6.0).center_y().radius(16.0).role("button").label(words).checked(on).hover_group());
    let label = look.text(13.0, words);
    let (shape, label) = if on {
        (shape.fill(look.ink), label.color(look.bg))
    } else {
        (look.control(shape), label.color(look.ink_at(0.7)).group_color(look.ink))
    };
    shape.maybe(icon).child(label)
}
