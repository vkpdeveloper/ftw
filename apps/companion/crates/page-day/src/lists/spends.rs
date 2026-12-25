//! The phone's Spending page: a period and its total against the one before, where it went by category or merchant,
//! and the latest payments.

use calm_logic::locale::system_locale;
use calm_logic::time::local;
use calm_logic_bar::here::Locale;
use calm_types::Millis;
use calm_types::protocol::{SyncItem, SyncKind};
use calm_ui::icons::*;
use calm_ui::kit::{Choice, Parts};
use calm_ui::{Look, Ui, motion};
use jiff::ToSpan;
use jiff::civil::Date;
use rune::{Align, Cx, Edge, El, Icon, Key, TextEdit, Transition, Tx, col, el, row};
use serde_json::json;

use super::common::{fail, fields, num, str, upsert};
use super::{Tab, page};
use crate::parts::press_when;

const SPENDS: SyncKind = SyncKind::Spends;
/// The phone's Spending page shows this many categories or merchants before "N more".
const BREAKDOWN_LIMIT: usize = 5;
/// The phone shares this many days of spends.
const SHARED_DAYS: i64 = 30;
const RECENT: usize = 8;

#[derive(Clone, Copy, Default, PartialEq, Eq, Debug)]
enum Period {
    Day,
    #[default]
    Week,
    Month,
}

impl Period {
    fn before(self) -> &'static str {
        match self {
            Self::Day => "yesterday",
            Self::Week => "last week",
            Self::Month => "last month",
        }
    }

    /// The first and last day of the period `day` is in. Weeks run Monday to Sunday, as the phone's do.
    fn around(self, day: Date) -> (Date, Date) {
        match self {
            Self::Day => (day, day),
            Self::Week => {
                let start = day.saturating_sub(i64::from(day.weekday().to_monday_zero_offset()).days());
                (start, start.saturating_add(6.days()))
            }
            Self::Month => (day.first_of_month(), day.last_of_month()),
        }
    }

    /// The period `steps` after the one that starts on `start`.
    fn step(self, start: Date, steps: i64) -> (Date, Date) {
        self.around(start.saturating_add(match self {
            Self::Day => steps.days(),
            Self::Week => (steps * 7).days(),
            Self::Month => steps.months(),
        }))
    }

    fn label(self, (start, end): (Date, Date)) -> String {
        let here = local();
        // Noon, so the day is the same whatever a clock change does to midnight.
        let at = |day: Date| here.start_of(day) + 12 * 3_600_000;
        match self {
            Self::Day => here.weekday_day_month(at(start)),
            Self::Week => format!("{} - {}", here.day_month(at(start)), here.day_month(at(end))),
            Self::Month => here.month_year(at(start)),
        }
    }
}

#[derive(Default)]
pub(super) struct Spends {
    period: Period,
    /// The first day of the period on show; none is the one today is in.
    start: Option<Date>,
    by_merchant: bool,
    show_all: bool,
    adding: bool,
    amount: TextEdit,
    note: TextEdit,
}

impl Spends {
    /// More than zero, when that is what is typed.
    fn typed(&self) -> Option<f64> {
        self.amount.text.parse::<f64>().ok().filter(|amount| amount.is_finite() && *amount > 0.0)
    }
}

fn mine(ui: &mut Ui) -> &mut Spends {
    &mut page(ui).open.spends
}

struct Spend<'a> {
    id: &'a str,
    amount: f64,
    currency: Option<&'a str>,
    category: &'a str,
    merchant: &'a str,
    day: Date,
    time: f64,
}

impl<'a> Spend<'a> {
    fn read(item: &'a SyncItem) -> Option<Self> {
        Some(Self {
            id: &item.id,
            // A day-end check with nothing spent is saved as 0; it isn't a spend.
            amount: num(item, "amount").filter(|amount| *amount > 0.0)?,
            currency: str(item, "currency").filter(|code| !code.is_empty()),
            category: str(item, "category").unwrap_or_default().trim(),
            merchant: str(item, "merchant").unwrap_or_default().trim(),
            day: str(item, "day")?.parse().ok()?,
            time: num(item, "time").unwrap_or(0.0),
        })
    }
}

/// Whole amounts with the currency's sign, like the phone's formatAmount.
fn money(locale: Locale, amount: f64, currency: Option<&str>) -> String {
    let whole = amount.round();
    let plain = locale.integer(whole as i64);
    let Some(code) = currency.filter(|code| code.len() == 3 && code.bytes().all(|letter| letter.is_ascii_uppercase())) else {
        return plain;
    };
    let priced = locale.money(whole, code);
    // The region's money has decimals; what follows the whole part up to its sign is only them.
    match priced.split_once(&plain) {
        Some((sign, rest)) => format!("{sign}{plain}{}", rest.trim_start_matches(|c: char| c.is_ascii_digit() || matches!(c, '.' | ','))),
        None => priced,
    }
}

/// Where it went, the most first.
fn breakdown<'a>(spends: &[&Spend<'a>], by_merchant: bool) -> Vec<(&'a str, f64)> {
    let mut sums: Vec<(&str, f64)> = Vec::new();
    for spend in spends {
        let (name, none) = if by_merchant { (spend.merchant, "Unknown") } else { (spend.category, "Other") };
        let name = if name.is_empty() { none } else { name };
        match sums.iter_mut().find(|(known, _)| *known == name) {
            Some((_, sum)) => *sum += spend.amount,
            None => sums.push((name, spend.amount)),
        }
    }
    sums.sort_by(|a, b| b.1.total_cmp(&a.1));
    sums
}

/// How the total compares with the period before, when that one is all here: only the last 30 days come from the phone.
fn versus(total: f64, before: f64, period: Period) -> Option<String> {
    let change = (before > 0.0).then(|| (total - before) / before)?;
    let percent = (change.abs() * 100.0).round();
    (percent > 0.0).then(|| format!("{} {percent}% vs {}", if change > 0.0 { "↑" } else { "↓" }, period.before()))
}

pub(super) fn view(tab: Tab, cx: &mut Cx<Ui>, items: &[SyncItem]) -> Vec<El> {
    let look = tab.look;
    let state = &tab.lists.open.spends;
    let locale = Locale::parse(&system_locale().unwrap_or_default());
    let today = local().date(cx.unix_ms());
    let spends: Vec<Spend> = items.iter().filter_map(Spend::read).collect();
    let currency = spends.iter().find_map(|spend| spend.currency);
    let money = |amount| money(locale, amount, currency);
    let (period, by_merchant) = (state.period, state.by_merchant);
    let current = period.around(today);
    let range = state.start.map_or(current, |start| period.around(start));
    let within = |(start, end): (Date, Date)| spends.iter().filter(move |spend| start <= spend.day && spend.day <= end);
    let sum = |range| within(range).map(|spend| spend.amount).sum::<f64>();
    let total = sum(range);
    let previous = period.step(range.0, -1);
    let covered = previous.0 >= today.saturating_sub(SHARED_DAYS.days());
    let change = versus(total, if covered { sum(previous) } else { 0.0 }, period);

    let periods = [(Period::Day, "Day"), (Period::Week, "Week"), (Period::Month, "Month")];
    let periods =
        look.segmented("spend-period", "Period", period, periods.map(|(value, label)| Choice::new(value, label)), |ui, _, period| {
            let state = mine(ui);
            (state.period, state.start, state.show_all) = (period, None, false);
        });
    let arrow = |glyph: &'static Icon, label: &str, on: bool, steps: i64| {
        let ink = look.ink_at(if on { 1.0 } else { 0.2 });
        let button = el().key(format!("spend-{}", label.to_lowercase())).size(48.0, 32.0).radius(16.0).center().role("button").label(label);
        let button = if on { motion::pressable(button.hover_fill(look.surface)) } else { button };
        press_when(button.child(look.icon(glyph, 18.0).color(ink)), on, move |ui: &mut Ui, _: &mut Tx| {
            let state = mine(ui);
            (state.start, state.show_all) = (Some(period.step(range.0, steps).0), false);
        })
    };
    let words = look.text(13.5, period.label(range)).color(look.muted).align(Align::Center).truncate();
    let can_go_back = spends.iter().any(|spend| spend.day < range.0);
    let days = row()
        .w_full()
        .center_y()
        .pt(18.0)
        .child(arrow(&ARROW_LEFT_01, "Earlier", can_go_back, -1))
        .child(el().grow(1.0).min_w(0.0).center().child(words))
        .child(arrow(&ARROW_RIGHT_01, "Later", range.0 < current.0, 1));
    let amount = look.display(44.0, money(total)).font(look.display_style(44.0).lh(55.0)).font_features([(*b"tnum", 1)]);
    let amount = motion::rise(el().key(format!("total-{}-{total}", range.0)).max_w_full().child(amount), 8.0);
    let totals =
        col().w_full().items_center().pt(4.0).pb(20.0).child(amount).maybe(change.map(|words| look.text(13.5, words).color(look.muted)));
    let grouping = [Choice::new(false, "Category"), Choice::new(true, "Merchant")];
    let grouping = look.segmented("spend-by", "Group by", by_merchant, grouping, |ui, _, by_merchant| {
        let state = mine(ui);
        (state.by_merchant, state.show_all) = (by_merchant, false);
    });
    let head = [el().w_full().pt(12.0).child(periods.w_full()).key("periods"), days.key("days"), totals.key("totals"), grouping.w_full()];
    let mut body: Vec<El> = head.into_iter().enumerate().map(|(i, block)| motion::section(block, i)).collect();

    let mut shown: Vec<&Spend> = within(range).collect();
    let sums = breakdown(&shown, by_merchant);
    if sums.is_empty() {
        body.push(el().w_full().px(6.0).pt(16.0).child(look.words(13.0, "No payments in this period.").color(look.muted)));
    } else {
        let most = sums[0].1;
        let limit = if state.show_all { sums.len() } else { BREAKDOWN_LIMIT };
        let bars = sums.iter().take(limit).enumerate().map(|(i, (name, amount))| {
            let row = bar_row(look, name, money(*amount), (amount / most) as f32);
            motion::row(row.key(format!("spend-by-{by_merchant}-{name}")), i)
        });
        let hidden = sums.len().saturating_sub(BREAKDOWN_LIMIT);
        let more = (hidden > 0).then(|| {
            let words = if state.show_all { "Show less".to_owned() } else { format!("{hidden} more") };
            more_row(look, words)
        });
        body.push(look.group("", bars.chain(more)));
    }
    shown.sort_by(|a, b| b.day.cmp(&a.day).then(b.time.total_cmp(&a.time)));
    if !shown.is_empty() {
        let here = local();
        let rows = shown.iter().take(RECENT).enumerate().map(|(i, spend)| {
            let day = here.weekday_day_month(here.start_of(spend.day) + 12 * 3_600_000 as Millis);
            let detail = if spend.category.is_empty() { day } else { format!("{} · {day}", spend.category) };
            let title = if spend.merchant.is_empty() { "Unknown" } else { spend.merchant };
            let value = look.text(15.0, money(spend.amount)).font_features([(*b"tnum", 1)]);
            motion::row(look.row(title.to_owned()).detail(detail).trailing(value).el().key(format!("spend-{}", spend.id)), i)
        });
        body.push(look.group("Recent", rows));
    }
    if tab.editable {
        body.push(look.group("", [if state.adding { add_form(look, state) } else { add_row(look) }]));
    }
    body
}

/// A category or merchant with a thin bar for its share of the biggest.
fn bar_row(look: Look, name: &str, value: String, share: f32) -> El {
    let value = look.text(15.0, value).font(look.weight(15.0, 600.0)).font_features([(*b"tnum", 1)]);
    let fill = el()
        .h_full()
        .w_frac(share.clamp(0.0, 1.0))
        .radius(1.5)
        .fill(look.ink_at(0.75))
        .transition(Transition::reveal(Edge::Leading))
        .transition_motion(motion::soft(), motion::fade_out())
        .motion(motion::soft());
    col()
        .w_full()
        .px(18.0)
        .py(12.0)
        .gap(8.0)
        .child(row().w_full().gap(12.0).center_y().child(look.text(15.0, name.to_owned()).grow(1.0).min_w(0.0).truncate()).child(value))
        .child(el().w_full().h(3.0).radius(1.5).clip_rounded(1.5).fill(look.ink_at(0.1)).child(fill.key("share")))
}

fn more_row(look: Look, words: String) -> El {
    let row = row().w_full().min_h(54.0).px(18.0).py(10.0).center_y().role("button");
    row.key("spend-more")
        .hover_fill(look.ink_at(0.04))
        .press_fill(look.ink_at(0.07))
        .on_press(|ui: &mut Ui| mine(ui).show_all = !mine(ui).show_all)
        .child(look.text(15.0, words).color(look.muted))
}

fn add_row(look: Look) -> El {
    look.row("+  Add spend").on_press(open_form).el().key("spend-new")
}

fn open_form(ui: &mut Ui, tx: &mut Tx) {
    mine(ui).adding = true;
    tx.focus_when_shown("spend-amount", false);
}

/// Typing a spend in, like "spent 250 food" on the phone; saved straight away.
fn add_form(look: Look, state: &Spends) -> El {
    let amount = look
        .field_input(&state.amount, look.style(14.5), "spend-amount", "Amount", |ui| &mut mine(ui).amount)
        .font_features([(*b"tnum", 1)])
        .on_input_change(|ui: &mut Ui, _: &mut Tx| {
            let typed = &mut mine(ui).amount;
            let kept: String = typed.text.chars().filter(|c| c.is_ascii_digit() || *c == '.').collect();
            if kept.len() != typed.text.len() {
                typed.amend_text(kept);
            }
        })
        .on_submit(save)
        .single_line()
        .h_full()
        .grow(1.0)
        .min_w(0.0);
    let amount = look.field_box(row().w(112.0).h(48.0).radius(24.0).px(20.0).center_y(), state.amount.focused).child(amount);
    let button = if state.typed().is_some() { Look::round_button_on } else { Look::round_button };
    let note = look
        .pill_field("spend-note", "What was it for?", &state.note, |ui| &mut mine(ui).note)
        .prose()
        .on_submit(save)
        .trailing(button(look, &TICK_02, "Save", 36.0).key("spend-save").on_press(save));
    let form = row().key("spend-form").w_full().padding(6.0).gap(8.0).child(amount).child(el().grow(1.0).min_w(0.0).child(note.el()));
    motion::fade(form.on_key_preview(|ui: &mut Ui, event, tx| {
        let escaped = event.key == Key::Escape;
        if escaped {
            mine(ui).adding = false;
            tx.focus_when_shown("spend-new", false);
        }
        escaped
    }))
}

fn save(ui: &mut Ui, tx: &mut Tx) {
    let state = mine(ui);
    let Some(amount) = state.typed() else { return };
    let note = state.note.text.to_string();
    state.adding = false;
    state.amount.clear();
    state.note.clear();
    tx.focus_when_shown("spend-new", false);
    // A whole amount goes as a whole number, as it was typed.
    let value = if amount.fract() == 0.0 { json!(amount as i64) } else { json!(amount) };
    let words = Some(note.trim()).filter(|words| !words.is_empty());
    upsert(ui, SPENDS, fields(json!({ "amount": value, "note": words })), move |ui, tx, answer| match answer {
        Ok(_) => ui.toast(tx, "Spend saved"),
        Err(why) => {
            let state = mine(ui);
            state.amount.replace_text(amount.to_string());
            state.note.replace_text(note);
            open_form(ui, tx);
            fail(ui, tx, SPENDS, &why);
        }
    });
}

#[cfg(test)]
mod tests {
    use jiff::civil::date;

    use super::*;

    #[test]
    fn periods_start_and_end_as_the_phones_do() {
        let tuesday = date(2026, 11, 10);
        for (period, steps, start, end) in [
            (Period::Day, -1, date(2026, 11, 9), date(2026, 11, 9)),
            (Period::Week, 0, date(2026, 11, 9), date(2026, 11, 15)),
            (Period::Week, -1, date(2026, 11, 2), date(2026, 11, 8)),
            (Period::Month, -1, date(2026, 10, 1), date(2026, 10, 31)),
            (Period::Month, 3, date(2027, 2, 1), date(2027, 2, 28)),
        ] {
            assert_eq!(period.step(period.around(tuesday).0, steps), (start, end), "{period:?} {steps}");
        }
    }

    #[test]
    fn money_is_whole() {
        for (tag, amount, code, shown) in [
            ("en-IN", 125_000.4, Some("INR"), "₹1,25,000"),
            ("en-US", 1299.5, Some("USD"), "$1,300"),
            ("de-DE", 1299.0, Some("EUR"), "1.299\u{a0}€"),
            ("en-US", 800.0, Some("JPY"), "¥800"),
            ("en-US", 1299.0, Some("rupees"), "1,299"),
            ("en-US", 0.0, None, "0"),
        ] {
            assert_eq!(money(Locale::parse(tag), amount, code), shown, "{tag}");
        }
    }

    #[test]
    fn a_total_against_the_one_before() {
        for (total, before, words) in [
            (150.0, 100.0, Some("↑ 50% vs last week")),
            (50.0, 100.0, Some("↓ 50% vs last week")),
            (100.2, 100.0, None),
            (100.0, 0.0, None),
        ] {
            assert_eq!(versus(total, before, Period::Week).as_deref(), words);
        }
    }
}
