//! The results by day, each day one card, newest first: the matches first, then the close matches, found with a typo
//! forgiven, by day again. Only the rows in view are built.

use std::borrow::Cow;
use std::rc::Rc;

use calm_logic::format::day_label;
use calm_logic::time::local;
use calm_types::Millis;
use calm_types::bridge::HistoryItem;
use calm_ui::kit::settles;
use calm_ui::{Look, Parts, Ui, motion};
use rune::{El, GrowthSpec, Span, Tx, col, el, rich, row};

use super::{History, page, toggle};
use crate::parts::{quiet, quiet_button, selectable};

type Marks = Vec<(usize, usize)>;

/// One row of the list.
pub enum Line {
    /// Over the first close match.
    Close(&'static str),
    Day {
        key: String,
        label: String,
    },
    /// `items[at]`, and whether it starts and ends its day's card.
    Entry {
        at: usize,
        id: String,
        first: bool,
        last: bool,
    },
}

impl Line {
    fn key(&self) -> &str {
        match self {
            Self::Close(_) => "close",
            Self::Day { key, .. } => key,
            Self::Entry { id, .. } => id,
        }
    }
}

pub fn lines(items: &[HistoryItem], now: Millis) -> Vec<Line> {
    let mut lines: Vec<Line> = Vec::new();
    let mut day: Option<(String, bool)> = None;
    for (at, item) in items.iter().enumerate() {
        let this = (day_label(item.time, now), item.close == Some(true));
        let first = day.as_ref() != Some(&this);
        if first {
            if let Some(Line::Entry { last, .. }) = lines.last_mut() {
                *last = true;
            }
            let (label, close) = this.clone();
            if close && !day.is_some_and(|(_, close)| close) {
                lines.push(Line::Close(if at == 0 { "No exact matches. Close matches:" } else { "Close matches" }));
            }
            lines.push(Line::Day { key: format!("{}-{label}-{at}", if close { "close" } else { "match" }), label });
            day = Some(this);
        }
        lines.push(Line::Entry { at, id: item.id.clone(), first, last: false });
    }
    if let Some(Line::Entry { last, .. }) = lines.last_mut() {
        *last = true;
    }
    lines
}

pub fn list(state: &History, look: Look) -> El {
    let (lines, keys) = (state.lines.clone(), state.lines.clone());
    col()
        .key("history-rows")
        .w_full()
        .selection_group(true)
        .growth(GrowthSpec::default())
        .virtual_rows(lines.len(), 84.0, move |_: &Ui, i| Cow::Owned(keys[i].key().to_owned()), move |ui: &Ui, i| line(ui, look, &lines, i))
        .virtual_rows_version(state.version)
        // At the top, results that change stay under the search field instead of scrolling it away.
        .scroll_anchor_off_top()
}

fn line(ui: &Ui, look: Look, lines: &Rc<Vec<Line>>, i: usize) -> El {
    match &lines[i] {
        Line::Close(words) => el().w_full().px(6.0).pt(28.0).child(quiet(look, 12.5, *words)),
        Line::Day { label, .. } => look.group_label(label.as_str()),
        Line::Entry { at, first, last, .. } => {
            let items = ui.page::<History>().page.as_ref().map(|page| page.items.as_slice()).unwrap_or_default();
            items.get(*at).map_or_else(el, |item| entry(ui, look, item, *first, *last))
        }
    }
}

fn entry(ui: &Ui, look: Look, item: &HistoryItem, first: bool, last: bool) -> El {
    let state = ui.page::<History>();
    let open = state.open.contains(&item.id);
    let shown = state.whole.get(&item.id).filter(|_| open).unwrap_or(item);
    let marks = item.marks.as_ref();
    let round = |on: bool| if on { 22.0 } else { 0.0 };
    let corners = [round(first), round(first), round(last), round(last)];
    let shape = row().w_full().items_start().gap(12.0).px(18.0).py(12.0).corners(corners);
    let shape = match look.glass {
        // The kit's card in slices: its light falls on the first row, and its rim goes round the day, not each row.
        Some(glass) => {
            let sheen = if first { glass.sheen } else { glass.sheen.alpha(0.0) };
            let line = |on: bool| if on { 1.0 } else { 0.0 };
            shape.fill(glass.card).gradient(sheen, sheen.alpha(0.0)).border_sides([line(first), 1.0, line(last), 1.0], glass.edge)
        }
        None => shape.fill(look.ink_at(0.07)),
    };
    let hairline = (!first).then(|| el().pin(Some(0.0), Some(0.0), Some(0.0), None).h(1.0).fill(look.ink_at(0.07)));
    // A message in a conversation reads "Sender" with the conversation's name beside the app.
    let sender = item.sender.as_deref().filter(|sender| !sender.is_empty());
    let (head, head_marks) = match sender {
        Some(sender) => (sender, marks.and_then(|marks| marks.sender.as_ref())),
        None => (item.title.as_str(), marks.and_then(|marks| marks.title.as_ref())),
    };
    let title = (!head.is_empty()).then(|| {
        let words = selectable(look, marked(look, &[(head, head_marks)]).font(look.weight(15.0, 500.0)).color(look.ink).w_full());
        el().w_full()
            .child(if open { words.wrap_anywhere() } else { words.truncate() })
            .maybe((!open && head.len() > 24).then(|| probe(look, item, head, 15.0, 1)))
    });
    let body = (!item.text.is_empty()).then(|| {
        let words = marked(look, &[(shown.text.as_str(), shown.marks.as_ref().and_then(|marks| marks.text.as_ref()))]);
        let words = selectable(look, words.font(look.style(13.5)).color(look.ink_at(0.7)).w_full().wrap_anywhere());
        let long = item.cut != Some(true) && (item.text.len() > 100 || item.text.contains('\n'));
        el().w_full()
            .mt(2.0)
            .child(if open { words } else { words.max_lines(3) })
            .maybe((!open && long).then(|| probe(look, item, &item.text, 13.5, 3)))
    });
    let more = (open || item.cut == Some(true) || state.clipped.contains(&item.id)).then(|| {
        let id = item.id.clone();
        el().w_full().items_start().mt(4.0).child(
            quiet_button(look, 12.5, if open { "Show less" } else { "Show all" })
                .key(format!("more-{id}"))
                .expanded(open)
                .on_press(move |ui: &mut Ui, tx: &mut Tx| toggle(ui, tx, &id)),
        )
    });
    let hidden = (item.code_hidden == Some(true)).then(|| el().mt(4.0).child(quiet(look, 12.0, "Sign-in code hidden")));
    let icon = settles(el().mt(2.0).child(look.app_icon(ui, &item.pkg, &item.app_name, 28.0)));
    let text = col().grow(1.0).min_w(0.0).child(top_line(look, item, sender)).maybe(title).maybe(body).maybe(more).maybe(hidden);
    motion::fade(shape).child(icon).child(text).maybe(hairline)
}

/// The app, where in it, what became of it, and when.
fn top_line(look: Look, item: &HistoryItem, sender: Option<&str>) -> El {
    let marks = item.marks.as_ref();
    let mut parts = vec![(item.app_name.as_str(), marks.and_then(|marks| marks.app_name.as_ref()))];
    if sender.is_some_and(|sender| sender != item.title) && !item.title.is_empty() {
        parts.push((item.title.as_str(), marks.and_then(|marks| marks.title.as_ref())));
    }
    if let Some(more) = item.sub_text.as_deref().filter(|words| !words.is_empty()) {
        parts.push((more, marks.and_then(|marks| marks.sub_text.as_ref())));
    }
    let gone = match item.gone.as_deref() {
        Some("deleted") => Some("Deleted later"),
        Some("removed") => Some("Removed later"),
        _ => None,
    };
    let badge =
        gone.map(|words| el().px(8.0).py(1.0).radius(10.0).fill(look.ink_at(0.1)).child(look.text(11.5, words).color(look.ink_at(0.8))));
    row()
        .w_full()
        .items_baseline()
        .gap(8.0)
        .child(marked(look, &parts).font(look.style(12.5)).color(look.muted).truncate().min_w(0.0).shrink())
        .maybe(badge)
        .child(el().grow(1.0))
        .child(quiet(look, 12.5, local().hour_minute(item.time)).font_features([(*b"tnum", 1)]))
}

/// Lays the words out in full, unseen and in the same width, to know whether they fit in `lines`.
fn probe(look: Look, item: &HistoryItem, words: &str, size: f32, lines: usize) -> El {
    let id = item.id.clone();
    let font = look.style(size);
    let key = format!("fits-{lines}");
    let fits = (lines as f32 + 0.5) * size * 1.5;
    el().key(key)
        .pin(Some(0.0), Some(0.0), Some(0.0), None)
        .opacity(0.0)
        .a11y_hidden()
        .child(look.words(size, words).font(font).wrap_anywhere().w_full())
        .on_layout_tx(move |ui: &mut Ui, [_, _, _, height]: [f32; 4], tx: &mut Tx| {
            // Head and text are measured apart, so each only ever adds its own mark.
            let clipped = &mut page(ui).clipped;
            if height <= fits || !clipped.insert(id.clone()) {
                tx.live_only();
            }
        })
}

/// Words with their matched stretches drawn as marks, `parts` joined by a dot.
fn marked(look: Look, parts: &[(&str, Option<&Marks>)]) -> El {
    let (words, marks) = join(parts);
    let spans = marks.into_iter().map(|(start, end)| Span::new(start, end).bg(look.ink_at(0.16), 1.0).color(look.ink)).collect();
    rich(words, spans).span_radius(4.0)
}

/// Marks count characters of their own part; spans want bytes of the whole.
fn join(parts: &[(&str, Option<&Marks>)]) -> (String, Marks) {
    let mut words = String::new();
    let mut spans = Marks::new();
    for (text, marks) in parts {
        if !words.is_empty() {
            words.push_str(" · ");
        }
        let base = words.len();
        let byte = |at: usize| base + text.char_indices().nth(at).map_or(text.len(), |(byte, _)| byte);
        let mut past = 0;
        for &(start, end) in marks.iter().flat_map(|marks| marks.iter()) {
            if start >= past && end > start {
                spans.push((byte(start), byte(end)));
                past = end;
            }
        }
        words.push_str(text);
    }
    spans.retain(|(start, end)| start < end);
    (words, spans)
}

#[cfg(test)]
mod tests {
    use super::*;

    const DAY: Millis = 86_400_000;
    const NOW: Millis = 1_750_000_000_000;

    fn item(id: &str, time: Millis, close: bool) -> HistoryItem {
        let app = serde_json::json!({
            "id": id, "phoneId": "p", "phoneName": "Phone", "pkg": "a", "appName": "A", "title": "T", "text": "",
            "time": time, "firstSeen": time, "close": close,
        });
        serde_json::from_value(app).unwrap()
    }

    #[test]
    fn each_day_is_a_card_and_close_matches_come_after() {
        let read = |items: &[HistoryItem]| {
            let show = |line: &Line| match line {
                Line::Close(words) => (*words).to_owned(),
                Line::Day { label, .. } => label.clone(),
                Line::Entry { id, first, last, .. } => format!("{}{id}{}", if *first { "[" } else { "" }, if *last { "]" } else { "" }),
            };
            lines(items, NOW).iter().map(show).collect::<Vec<_>>()
        };
        let items = [item("a", NOW, false), item("b", NOW - 1, false), item("c", NOW - DAY, false), item("d", NOW, true)];
        assert_eq!(read(&items), ["Today", "[a", "b]", "Yesterday", "[c]", "Close matches", "Today", "[d]"]);
        assert_eq!(read(&items[3..]), ["No exact matches. Close matches:", "Today", "[d]"]);
        assert!(read(&[]).is_empty());
    }

    #[test]
    fn marks_count_characters_and_skip_what_overlaps() {
        let (words, spans) = join(&[("Zürich", Some(&vec![(1, 3), (2, 4), (5, 9)])), ("tea", None), ("née", Some(&vec![(0, 2)]))]);
        let found: Vec<_> = spans.iter().map(|&(start, end)| &words[start..end]).collect();
        assert_eq!((words.as_str(), found), ("Zürich · tea · née", vec!["ür", "h", "né"]));
    }
}
