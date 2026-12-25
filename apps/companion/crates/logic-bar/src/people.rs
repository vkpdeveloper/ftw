//! Rows about people: contacts, recent calls, text threads, and "text sam ..." and "reply sam ..."
//! as they are typed.

use std::sync::Arc;

use calm_types::Millis;
use calm_types::bar::{BarAction, BarContact, BarData, BarReplyable};
use calm_types::protocol::{CallLogType, Feature};

use crate::here::Here;
use crate::row::{Enter, Glyph, PaletteRow, RowIcon, RowKind, Tab};
use crate::rows::{act, copy, lists};
use crate::textmatch::{Typos, clip, distinct_words, fold, words};
use crate::typed::PARSED_SCORE;
use crate::words::{join, number_key, past_when, some_text};

const DAY_MS: f64 = 86_400_000.0;
/// At most this many people fit one reading; more means the name needs more letters.
const MAX_FIT: usize = 5;
/// The words of a text or a reply, as the action carries them.
const MAX_WORDS: usize = 5000;

type Letters = Vec<char>;
/// One name's words, folded.
type Name = Vec<Letters>;

fn name_of(text: &str) -> Name {
    words(text).iter().map(|w| w.chars().collect()).collect()
}

/// The contacts' names folded once per list the bar gets, so a keystroke only compares.
pub(crate) fn contact_names(data: &BarData) -> Vec<Name> {
    data.contacts.iter().map(|c| name_of(&c.name)).collect()
}

/// How much a contact rises above others that match as well: starred, called or texted often, and
/// lately. At most 1.3, so a better match still wins.
fn contact_boost(contact: &BarContact, now: Millis) -> f64 {
    let mut boost = 1.0;
    if contact.starred {
        boost += 0.12;
    }
    if let Some(times) = contact.times.filter(|t| *t > 0) {
        boost += (0.03 * (1.0 + times as f64).log2()).min(0.12);
    }
    if let Some(last) = contact.last.filter(|last| *last != 0 && *last <= now) {
        let days = (now - last) as f64 / DAY_MS;
        boost += 0.06 * (1.0 - days / 30.0).max(0.0);
    }
    boost
}

/// "98450 12345", or "98450 12345 and 1 more".
fn numbers_text(contact: &BarContact) -> String {
    match contact.numbers.as_slice() {
        [] => String::new(),
        [only] => only.clone(),
        [first, more @ ..] => format!("{first} and {} more", more.len()),
    }
}

fn dial(number: &str, name: Option<&str>) -> BarAction {
    BarAction::Dial { number: number.to_owned(), name: name.map(str::to_owned) }
}

/// The phone's contacts: Enter calls the first number, Alt+Enter copies it, Tab shows every number.
pub(crate) fn contact_rows(data: &BarData, now: Millis) -> Vec<PaletteRow> {
    if !lists(data, Feature::Contacts) {
        return Vec::new();
    }
    let calls = lists(data, Feature::Calls);
    let row = |contact: &BarContact| {
        let number = contact.numbers.first().filter(|n| !n.is_empty())?;
        Some(PaletteRow {
            detail: some_text(numbers_text(contact)),
            on_phone: calls,
            boost: contact_boost(contact, now),
            enter: Enter::Run(if calls { act("Call", dial(number, Some(&contact.name))) } else { copy("Copy", number) }),
            alt: calls.then(|| copy("Copy number", number)),
            value: Some(number.clone()),
            tab: Some(Tab::Contact(Arc::new(contact.clone()))),
            ..PaletteRow::new(format!("contact:{}", contact.id), RowKind::Contact, &contact.name, Glyph::Contact)
        })
    };
    data.contacts.iter().filter_map(row).collect()
}

/// What a contact's Tab shows for each number: Call, Text (once, under the first number) and Copy.
pub(crate) fn contact_sub_rows(contact: &BarContact, data: &BarData) -> Vec<PaletteRow> {
    let mut out = Vec::new();
    for (i, number) in contact.numbers.iter().enumerate() {
        let row = |id: String, title: String, glyph| PaletteRow {
            detail: Some(contact.name.clone()),
            value: Some(number.clone()),
            ..PaletteRow::new(id, RowKind::Contact, title, glyph)
        };
        if lists(data, Feature::Calls) {
            out.push(PaletteRow {
                on_phone: true,
                enter: Enter::Run(act("Call", dial(number, Some(&contact.name)))),
                ..row(format!("ca:call:{}:{number}", contact.id), format!("Call {number}"), Glyph::Call)
            });
        }
        if i == 0 && lists(data, Feature::Sms) {
            out.push(PaletteRow {
                detail: Some("Type the words, then Enter sends".to_owned()),
                on_phone: true,
                fill: Some(format!("text {} ", contact.name)),
                enter: Enter::Fill,
                ..row(format!("ca:text:{}", contact.id), format!("Text {}", contact.name), Glyph::Text)
            });
        }
        out.push(PaletteRow {
            enter: Enter::Run(copy("Copy", number)),
            ..row(format!("ca:copy:{}:{number}", contact.id), format!("Copy {number}"), Glyph::Copy)
        });
    }
    out
}

/// A number as typed words find it: its digits and any plus.
fn searchable_number(number: &str) -> String {
    number.chars().filter(|c| c.is_ascii_digit() || *c == '+').collect()
}

fn filled(name: &Option<String>) -> Option<&str> {
    name.as_deref().filter(|n| !n.is_empty())
}

/// Recent calls: Enter calls back, Alt+Enter copies the number. "calls" lists them, newest first.
pub(crate) fn call_rows(data: &BarData, here: &Here, now: Millis) -> Vec<PaletteRow> {
    if !lists(data, Feature::Calllog) {
        return Vec::new();
    }
    let calls = lists(data, Feature::Calls);
    let row = |call: &calm_types::bar::BarCall| {
        let (number, name) = (&call.number, filled(&call.name));
        let kind = match call.kind {
            CallLogType::In => "Incoming",
            CallLogType::Out => "Outgoing",
            CallLogType::Missed => "Missed",
            CallLogType::Rejected => "Declined",
            CallLogType::Blocked => "Blocked",
            CallLogType::Voicemail => "Voicemail",
        };
        let missed = call.kind == CallLogType::Missed;
        let key = number_key(number);
        PaletteRow {
            detail: some_text(join([Some(kind.to_owned()), Some(past_when(call.time, now, here)), name.map(|_| number.clone())])),
            keywords: Some(format!("calls recent {} {}", if missed { "missed" } else { "" }, searchable_number(number))),
            on_phone: calls,
            enter: Enter::Run(if calls { act("Call back", dial(number, name)) } else { copy("Copy", number) }),
            alt: calls.then(|| copy("Copy number", number)),
            value: Some(number.clone()),
            ..PaletteRow::new(
                format!("call:{}", if key.is_empty() { number } else { &key }),
                RowKind::Call,
                name.unwrap_or(number),
                if missed { Glyph::Missed } else { Glyph::Call },
            )
        }
    };
    data.calls.iter().map(row).collect()
}

/// Text threads, found by who and by their last words: Enter opens the conversation in Messages.
pub(crate) fn thread_rows(data: &BarData, here: &Here, now: Millis) -> Vec<PaletteRow> {
    if !lists(data, Feature::Sms) {
        return Vec::new();
    }
    let row = |thread: &calm_types::bar::BarThread| {
        let who = filled(&thread.name).unwrap_or(&thread.address);
        let snippet = thread.snippet.split_whitespace().collect::<Vec<_>>().join(" ");
        let open = BarAction::Thread {
            thread_id: thread.thread_id.clone(),
            address: thread.address.clone(),
            name: filled(&thread.name).map(str::to_owned),
        };
        PaletteRow {
            detail: some_text(join([
                thread.unread.then(|| "Unread".to_owned()),
                Some(past_when(thread.time, now, here)),
                Some(clip(&snippet, 120).to_owned()),
            ])),
            keywords: Some(format!("texts messages sms {} {}", searchable_number(&thread.address), clip(&snippet, 200))),
            // Tab starts a text to them.
            fill: Some(if thread.group == Some(true) { who.to_owned() } else { format!("text {who} ") }),
            enter: Enter::Run(act("Open", open)),
            value: Some(snippet),
            ..PaletteRow::new(format!("thread:{}", thread.thread_id), RowKind::Text, who, Glyph::Text)
        }
    };
    data.threads.iter().map(row).collect()
}

/// How well typed words name someone.
#[derive(Clone, Copy)]
struct Fit {
    score: f64,
    /// Every typed word is a whole word of the name.
    exact: bool,
}

/// Each term has to be a word of the name, a word's start, or, with `typos`, one letter off.
fn name_fit(name: &Name, terms: &[Letters], typos: Option<&mut Typos>) -> Option<Fit> {
    let mut worst = 1.0f64;
    let mut typos = typos;
    for term in terms {
        let mut best = 0.0f64;
        for word in name {
            let score = if word.starts_with(term) {
                if word.len() == term.len() { 1.0 } else { 0.75 }
            } else if term.len() >= 4 && word.len().abs_diff(term.len()) <= 1 {
                let near = typos.as_mut().and_then(|t| t.distance(term, word, 1)).is_some_and(|d| d.whole <= 1);
                if near { 0.5 } else { 0.0 }
            } else {
                0.0
            };
            best = best.max(score);
        }
        if best == 0.0 {
            return None;
        }
        worst = worst.min(best);
    }
    Some(Fit { score: worst, exact: worst == 1.0 })
}

fn best_first<T>(mut fits: Vec<(T, Fit)>, max: usize) -> Vec<(T, Fit)> {
    // Sorting keeps equal scores in the phone's order.
    fits.sort_by(|a, b| b.1.score.total_cmp(&a.1.score));
    fits.truncate(max);
    fits
}

/// The contacts with a number whose names hold every typed word, best first, starred and
/// often-called ones above others that match as well.
fn fitting_contacts<'a>(
    data: &'a BarData,
    names: &[Name],
    terms: &[Letters],
    mut typos: Option<Typos>,
    now: Millis,
    max: usize,
) -> Vec<(&'a BarContact, Fit)> {
    let fits = data.contacts.iter().zip(names).filter(|(c, _)| !c.numbers.is_empty()).filter_map(|(contact, name)| {
        let fit = name_fit(name, terms, typos.as_mut())?;
        Some((contact, Fit { score: fit.score * contact_boost(contact, now), ..fit }))
    });
    best_first(fits.collect(), max)
}

/// "call sam": two people who fit show as two rows, the best first.
pub(crate) fn call_someone(data: &BarData, names: &[Name], who: &str, now: Millis) -> Vec<PaletteRow> {
    let mut terms = name_of(&distinct_words(who).join(" "));
    terms.truncate(6);
    if terms.is_empty() {
        return Vec::new();
    }
    let found = fitting_contacts(data, names, &terms, Some(Typos::default()), now, 3);
    let row = |(i, (contact, _)): (usize, (&BarContact, Fit))| {
        let number = &contact.numbers[0];
        PaletteRow {
            detail: some_text(numbers_text(contact)),
            on_phone: true,
            score: Some(PARSED_SCORE - i as f64 * 0.01),
            enter: Enter::Run(act("Call", dial(number, Some(&contact.name)))),
            alt: Some(copy("Copy number", number)),
            value: Some(number.clone()),
            tab: Some(Tab::Contact(Arc::new(contact.clone()))),
            ..PaletteRow::new(format!("q:call:{}", contact.id), RowKind::Contact, format!("Call {}", contact.name), Glyph::Contact)
        }
    };
    found.into_iter().enumerate().map(row).collect()
}

/// One way of reading "sam running late": who it names, the words after, and everyone who fits.
struct Reading<'a, T> {
    who: String,
    body: &'a str,
    found: Vec<T>,
}

/// The ways typed text splits into who and the words: each start of up to four words that names
/// someone, longest first, with the rest as the words. A start of two words or more that names
/// someone whole settles it, so "sam lee hi" doesn't also read as "sam" with "lee hi". Typos count
/// only in a one-word name.
fn read_who<'a, T>(text: &'a str, mut find: impl FnMut(&[Letters], bool) -> Vec<(T, Fit)>) -> Vec<Reading<'a, T>> {
    // Each word, and where it ends in the text.
    let tokens: Vec<(&str, usize)> =
        text.split_whitespace().take(4).map(|t| (t, t.as_ptr() as usize - text.as_ptr() as usize + t.len())).collect();
    let mut out = Vec::new();
    for count in (1..=tokens.len()).rev() {
        let who = tokens[..count].iter().map(|t| t.0).collect::<Vec<_>>().join(" ");
        let terms = name_of(&distinct_words(&who).join(" "));
        if terms.is_empty() {
            continue;
        }
        let found = find(&terms, count == 1);
        if found.is_empty() {
            continue;
        }
        let settled = count >= 2 && found.iter().any(|(_, fit)| fit.exact);
        out.push(Reading { who, body: text[tokens[count - 1].1..].trim(), found: found.into_iter().map(|f| f.0).collect() });
        if settled {
            break;
        }
    }
    out
}

/// A row that only says something: Enter keeps the bar as it is.
fn quiet(id: &str, title: impl Into<String>, detail: &str, glyph: Glyph) -> PaletteRow {
    PaletteRow {
        detail: Some(detail.to_owned()),
        score: Some(PARSED_SCORE),
        enter: Enter::Say,
        ..PaletteRow::new(id, RowKind::Command, title, glyph)
    }
}

/// Comes first and holds the selection when more than one person fits, so Enter alone never picks
/// one of them.
fn pick_one(id: &str, glyph: Glyph) -> PaletteRow {
    PaletteRow {
        on_phone: true,
        score: Some(PARSED_SCORE + 1.0),
        ..quiet(id, "More than one person fits", "Pick one with the arrow keys, or type more of the name", glyph)
    }
}

/// Whether the text could go to more than one person, or say more than one thing.
fn unsettled<'a>(mut targets: impl Iterator<Item = (&'a str, &'a str)>) -> bool {
    let first = targets.next();
    targets.any(|t| Some(t) != first)
}

struct TextTo<'a> {
    key: &'a str,
    name: &'a str,
    number: &'a str,
    body: &'a str,
}

/// "text aabha running late": one row per person and number it could go to, each showing the name,
/// the number and the words, so Enter sends what is on screen.
pub(crate) fn text_rows(data: &BarData, names: &[Name], rest: &str, now: Millis) -> Vec<PaletteRow> {
    let text = rest.trim();
    let Some(first) = text.split_whitespace().next() else { return Vec::new() };
    let digits = first.chars().filter(char::is_ascii_digit).count();
    let unsigned = first.strip_prefix('+').unwrap_or(first);
    let is_number = digits >= 3
        && unsigned.starts_with(|c: char| c.is_ascii_digit())
        && unsigned.chars().all(|c| c.is_ascii_digit() || "().-".contains(c));
    let mut targets: Vec<TextTo> = Vec::new();
    if is_number {
        targets.push(TextTo { key: "number", name: first, number: first, body: text[first.len()..].trim() });
    } else if lists(data, Feature::Contacts) {
        let find = |terms: &[Letters], typos: bool| fitting_contacts(data, names, terms, typos.then(Typos::default), now, MAX_FIT);
        for reading in read_who(text, find) {
            for contact in reading.found {
                let to = |number| TextTo { key: &contact.id, name: &contact.name, number, body: reading.body };
                targets.extend(distinct_numbers(contact).into_iter().map(to));
            }
        }
    }
    if targets.is_empty() {
        let why = if data.contacts.is_empty() {
            "Contacts aren’t on this computer. Type a number instead."
        } else {
            "Type a name from the phone’s contacts, or a number"
        };
        return vec![quiet("q:text:none", format!("No contact called {first}"), why, Glyph::Text)];
    }
    let mut out = Vec::new();
    if unsettled(targets.iter().map(|t| (t.key, t.body))) {
        out.push(pick_one("q:text:pick", Glyph::Text));
    }
    out.extend(targets.into_iter().take(8).enumerate().map(|(i, to)| {
        let TextTo { key, name, number, body } = to;
        let body = clip(body, MAX_WORDS);
        let known = number_key(number);
        let row = PaletteRow {
            on_phone: true,
            score: Some(PARSED_SCORE - i as f64 * 0.01),
            fill: Some(format!("text {name} {body}")),
            ..PaletteRow::new(
                format!("q:text:{key}:{}:{i}", if known.is_empty() { number } else { &known }),
                RowKind::Contact,
                format!("Text {name}"),
                Glyph::Text,
            )
        };
        if body.is_empty() {
            let detail = Some(format!("{number}. Type the words, then Enter sends."));
            return PaletteRow { detail, enter: Enter::Fill, value: Some(number.to_owned()), ..row };
        }
        let send = BarAction::Sms { address: number.to_owned(), body: body.to_owned(), name: Some(name.to_owned()) };
        PaletteRow {
            title: format!("Text {name}: {body}"),
            detail: Some(number.to_owned()),
            enter: Enter::Run(act("Send", send)),
            value: Some(body.to_owned()),
            ..row
        }
    }));
    out
}

/// A contact's numbers, each once however the phone wrote it.
fn distinct_numbers(contact: &BarContact) -> Vec<&str> {
    let mut seen = Vec::new();
    let mut out = Vec::new();
    for number in &contact.numbers {
        let key = number_key(number);
        let key = if key.is_empty() { number.clone() } else { key };
        if !seen.contains(&key) {
            seen.push(key);
            out.push(number.as_str());
        }
    }
    out
}

/// "reply aabha on my way": a row for the newest notification from each person who fits, among
/// those in the shade that take a reply.
pub(crate) fn reply_rows(data: &BarData, rest: &str, here: &Here, now: Millis) -> Vec<PaletteRow> {
    const WHERE: &str = "Replies go to notifications that offer Reply on the phone";
    let text = rest.trim();
    let Some(first) = text.split_whitespace().next() else { return Vec::new() };
    if data.replies.is_empty() {
        return vec![quiet("q:reply:none", "No notifications to reply to right now", WHERE, Glyph::Reply)];
    }
    // The newest notification per title: one person, or one group.
    let mut seen = Vec::new();
    let mut people: Vec<(&BarReplyable, Vec<Name>)> = Vec::new();
    for notif in &data.replies {
        let title = fold(&notif.title).trim().to_owned();
        if !seen.contains(&title) {
            seen.push(title);
            people.push((notif, std::iter::once(&notif.title).chain(&notif.senders).map(|n| name_of(n)).collect()));
        }
    }
    let readings = read_who(text, |terms, allow_typos| {
        let mut typos = Typos::default();
        let fits = people.iter().filter_map(|(notif, names)| {
            let mut best: Option<Fit> = None;
            for name in names {
                if let Some(fit) = name_fit(name, terms, allow_typos.then_some(&mut typos))
                    && best.is_none_or(|b| fit.score > b.score)
                {
                    best = Some(fit);
                }
            }
            Some((*notif, best?))
        });
        best_first(fits.collect(), MAX_FIT)
    });
    if readings.is_empty() {
        return vec![quiet("q:reply:none", format!("Nothing from {first} to reply to"), WHERE, Glyph::Reply)];
    }
    let targets: Vec<(&BarReplyable, &str, &str)> =
        readings.iter().flat_map(|r| r.found.iter().map(|n| (*n, r.who.as_str(), clip(r.body, MAX_WORDS)))).collect();
    let mut out = Vec::new();
    if unsettled(targets.iter().map(|(n, _, body)| (n.key.as_str(), *body))) {
        out.push(pick_one("q:reply:pick", Glyph::Reply));
    }
    out.extend(targets.into_iter().take(8).enumerate().map(|(i, (notif, who, body))| {
        let from = format!("{}, {}", notif.app_name, past_when(notif.time, now, here));
        let row = PaletteRow {
            on_phone: true,
            score: Some(PARSED_SCORE - i as f64 * 0.01),
            fill: Some(format!("reply {who} {body}")),
            icon: RowIcon::App { pkg: notif.pkg.clone(), label: notif.app_name.clone() },
            ..PaletteRow::new(format!("q:reply:{i}"), RowKind::Contact, format!("Reply to {}", notif.title), Glyph::Reply)
        };
        if body.is_empty() {
            return PaletteRow { detail: Some(format!("{from}. Type the words, then Enter sends.")), enter: Enter::Fill, ..row };
        }
        let reply = BarAction::Reply { key: notif.key.clone(), text: body.to_owned(), to: notif.title.clone() };
        PaletteRow {
            title: format!("Reply to {}: {body}", notif.title),
            detail: Some(from),
            enter: Enter::Run(act("Reply", reply)),
            value: Some(body.to_owned()),
            ..row
        }
    }));
    out
}

#[cfg(test)]
mod tests;
