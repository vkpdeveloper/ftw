//! Screen time: this week on the phone and on this computer.

use std::collections::HashMap;
use std::time::Duration;

use calm_logic::format::{bar_label, minutes_label};
use calm_logic::time::local;
use calm_types::bridge::DesktopDay;
use calm_types::protocol::Feature;
use calm_types::requests::ScreentimeDays;
use calm_types::{Action, View, WindowKind};
use calm_ui::kit::Parts;
use calm_ui::shell::PageSpec;
use calm_ui::{Look, Page, TimerId, Ui, motion, now};
use jiff::ToSpan;
use rune::{Align, Cx, El, Tx, col, el, row};

pub const PAGE: PageSpec = PageSpec::new(View::Time, view);

const DAYS: u32 = 7;
const TOP: usize = 6;
/// The room of one day's column over its name.
const COLUMN: f32 = 122.0;

#[derive(Default)]
pub struct Time {
    desk: Vec<DesktopDay>,
    /// The bars grow from nothing once the page shows.
    grown: bool,
    timer: Option<TimerId>,
}

impl Page for Time {}

/// Asks for this computer's time now and each minute while the page shows.
fn follow(ui: &mut Ui, tx: &mut Tx) {
    ui.ask(
        WindowKind::Main,
        |reply| Action::DesktopTime { days: DAYS, reply },
        |ui, tx, desk| {
            tx.animated();
            ui.page_mut::<Time>().desk = desk;
        },
    );
    let timer = ui.after(tx, Duration::from_secs(60), follow);
    ui.page_mut::<Time>().timer = Some(timer);
}

/// For [`rune::App::on_visibility`]: nothing is read behind a hidden window, and it is read at once when it shows.
pub fn window_shown(ui: &mut Ui, shown: bool, tx: &mut Tx) {
    let page = ui.page_mut::<Time>();
    let (timer, open) = (page.timer.take(), page.grown);
    if let Some(timer) = timer {
        ui.cancel(timer);
    }
    if shown && open {
        follow(ui, tx);
    }
}

struct Day {
    date: String,
    name: String,
    phone: f64,
    computer: f64,
}

fn view(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    let look = ui.look(cx);
    let page = ui.page::<Time>();
    let shows_phone = !ui.snap.phones.is_empty();
    let has_phone = ui.has(Feature::Screentime);
    let answer = has_phone.then(|| ui.query(&ScreentimeDays { days: DAYS }));
    let phone = answer.as_ref().and_then(|load| load.ready()).map(|answer| answer.days.as_slice()).unwrap_or_default();

    let here = local();
    let today = here.date(now(cx, Some(Duration::from_secs(60))));
    let days: Vec<Day> = (0..i64::from(DAYS))
        .rev()
        .map(|ago| {
            let day = today.checked_sub(ago.days()).unwrap_or(today);
            let date = day.to_string();
            let on_phone = phone.iter().find(|day| day.date == date).map_or(0.0, |day| day.apps.iter().map(|app| app.minutes).sum());
            let computer = page.desk.iter().find(|day| day.date == date).map_or(0.0, |day| day.apps.iter().map(|app| app.minutes).sum());
            let name = if ago == 0 { "Today".to_owned() } else { here.weekday_short(here.start_of(day)).to_owned() };
            Day { date, name, phone: on_phone, computer }
        })
        .collect();
    let label = |minutes: f64| minutes_label(minutes.round() as i64);
    let sum = |of: fn(&Day) -> f64| days.iter().map(of).sum::<f64>();
    let mut week = vec![format!("{} on the computer", label(sum(|day| day.computer)))];
    if shows_phone {
        week.push(format!("{} on the phone", label(sum(|day| day.phone))));
    }
    let last = days.last().map_or((0.0, 0.0), |day| (day.computer, day.phone));
    let totals = row()
        .w_full()
        .flex_wrap()
        .items_end()
        .gaps(8.0, 32.0)
        .pt(8.0)
        .child(total(look, "Computer", last.0, look.ink_at(0.4)))
        .maybe(shows_phone.then(|| total(look, "Phone", last.1, look.ink)))
        .child(look.words(13.5, format!("This week: {}", week.join(", "))).color(look.muted).pb(8.0));

    let note = |words: &str| el().w_full().px(6.0).pt(12.0).child(look.words(13.0, words.to_owned()).color(look.muted));
    let missing = (shows_phone && !has_phone)
        .then(|| note(if ui.connected() { "The phone does not share screen time." } else { "Phone time shows when the phone is back." }));
    let on_desk = top(page.desk.iter().flat_map(|day| &day.apps).map(|app| (app.name.as_str(), app.minutes)));
    let on_phone = top(phone.iter().flat_map(|day| &day.apps).map(|app| (app.label.as_str(), app.minutes)));
    let mut lists = vec![top_list(look, "On this computer", on_desk, "Counting starts now")];
    if shows_phone {
        lists.push(top_list(look, "On the phone", on_phone, "Nothing yet"));
    }
    let body = [
        Some(totals.key("totals")),
        Some(chart(look, &days, page.grown).key("week")),
        ui.snap.notes.activity.as_deref().map(note),
        missing,
        Some(el().w_full().equal_columns(2).gaps(0.0, 24.0).children(lists).key("tops")),
    ];
    look.page("Screen time", None, body.into_iter().flatten().enumerate().map(|(i, block)| motion::section(block, i)))
        .on_mount(|ui: &mut Ui, tx| {
            tx.animated();
            ui.page_mut::<Time>().grown = true;
            follow(ui, tx);
        })
        .on_unmount(|ui: &mut Ui, tx| {
            let page = std::mem::take(ui.page_mut::<Time>());
            if let Some(timer) = page.timer {
                ui.cancel(timer);
            }
            tx.live_only();
        })
}

fn total(look: Look, label: &str, minutes: f64, dot: rune::Color) -> El {
    col()
        .child(
            row()
                .gap(8.0)
                .center_y()
                .child(el().size(8.0, 8.0).radius(4.0).fill(dot))
                .child(look.text(13.0, format!("{label}, today")).color(look.muted)),
        )
        .child(
            look.display(28.0, minutes_label(minutes.round() as i64))
                .font(look.display_style(28.0).lh(42.0))
                .font_features([(*b"tnum", 1)]),
        )
}

fn chart(look: Look, days: &[Day], grown: bool) -> El {
    // Headroom over the tallest day for the value above its bar.
    let most = days.iter().map(|day| day.phone + day.computer).fold(60.0, f64::max) * 1.25;
    let bar = |minutes: f64, least: f32| if grown { ((minutes / most) as f32 * COLUMN).max(least) } else { 0.0 };
    let columns = days.iter().enumerate().map(|(i, day)| {
        let last = i + 1 == days.len();
        let value = look.text(11.5, bar_label(day.phone + day.computer)).align(Align::Center).font_features([(*b"tnum", 1)]);
        // A few minutes on the computer still shows as a sliver.
        let least = if day.computer > 0.0 { 4.0 } else { 0.0 };
        let block =
            |height: f32, ink| el().w_full().h(height).animated_height(height, motion::soft()).radius(6.0_f32.min(height / 2.0)).fill(ink);
        let (on_phone, computer) = (minutes_label(day.phone.round() as i64), minutes_label(day.computer.round() as i64));
        let says = format!("{}: phone {on_phone}, computer {computer}", day.date);
        col()
            .key(format!("day-{}", day.date))
            .grow(1.0)
            .min_w(0.0)
            .h_full()
            .items_center()
            .gap(8.0)
            .role("img")
            .label(says.clone())
            .help(says)
            .child(
                col()
                    .w_full()
                    .max_w(38.0)
                    .grow(1.0)
                    .min_h(0.0)
                    .justify_end()
                    .gap(3.0)
                    .child(value.color(if last { look.ink } else { look.muted }).w_full().pb(4.0))
                    .child(block(bar(day.phone, 0.0), look.ink))
                    .child(block(bar(day.computer, least), look.ink_at(0.4))),
            )
            .child(look.text(11.5, day.name.clone()).color(if last { look.ink } else { look.muted }))
    });
    look.card(row().w_full().mt(20.0).h(180.0).gap(10.0).radius(22.0).px(16.0).pt(20.0).pb(12.0)).items_end().children(columns)
}

/// The most used first, each app's days together.
fn top<'a>(entries: impl Iterator<Item = (&'a str, f64)>) -> Vec<(String, f64)> {
    let mut places: HashMap<&str, usize> = HashMap::new();
    let mut sums: Vec<(String, f64)> = Vec::new();
    for (name, minutes) in entries {
        let place = *places.entry(name).or_insert_with(|| {
            sums.push((name.to_owned(), 0.0));
            sums.len() - 1
        });
        sums[place].1 += minutes;
    }
    sums.sort_by(|a, b| b.1.total_cmp(&a.1));
    sums.truncate(TOP);
    sums
}

fn top_list(look: Look, label: &str, items: Vec<(String, f64)>, empty: &str) -> El {
    if items.is_empty() {
        let row = row().w_full().min_h(54.0).px(18.0).py(10.0).center_y().child(look.text(15.0, empty.to_owned()).color(look.muted));
        return look.group(label, [row]);
    }
    let rows = items.into_iter().enumerate().map(|(i, (name, minutes))| {
        let time = look.text(15.0, minutes_label(minutes.round() as i64)).color(look.muted).font_features([(*b"tnum", 1)]);
        motion::row(look.row(name.clone()).trailing(time).el().key(format!("{label}-{name}")), i)
    });
    look.group(label, rows)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn an_app_counts_once_over_all_days() {
        let days = [("Maps", 5.0), ("Chrome", 30.0), ("Maps", 40.0), ("a", 1.0), ("b", 1.0), ("c", 1.0), ("d", 1.0), ("e", 1.0)];
        let top = top(days.into_iter());
        assert_eq!(top.len(), TOP);
        assert_eq!(top[..2], [("Maps".to_owned(), 45.0), ("Chrome".to_owned(), 30.0)]);
        assert_eq!(top[2].0, "a", "equal ones keep their order");
    }
}
