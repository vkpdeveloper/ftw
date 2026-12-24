//! Asks what to do with files whose names are taken where they go.

use calm_logic::clashes::{AsNamed, Clash, ClashPick, Going, clashes_of, settle};
use calm_logic::format::{bytes_label, short_date};
use calm_types::Millis;
use calm_types::bridge::Named;
use calm_ui::icons::{FILE_01, FOLDER_01};
use calm_ui::kit::{Choice, Parts};
use calm_ui::{Look, Ui, now};
use rune::{Cx, El, ScrollFade, ScrollSpec, Tx, col, el, row};

use super::{Files, phone_id};

/// Where a replaced one goes.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Trash {
    Phone,
    Computer,
}

/// The width of one choice.
const PICK: f32 = 88.0;
/// What the sheet has over and under its list of names; the sheet takes 85% of the window at most.
const AROUND: f32 = 262.0;

type Answer = Box<dyn FnOnce(&mut Ui, &mut Tx, Vec<ClashPick>)>;

pub struct Question {
    clashes: Vec<Clash>,
    picks: Vec<ClashPick>,
    /// The folder they go to, as people read it.
    to: String,
    /// `None` for a phone that can't replace.
    trash: Option<Trash>,
    answer: Answer,
}

/// `then` runs with what still goes, once the person said what happens to names that are taken. It never runs when
/// they called it off, all is skipped, or the phone is another one by now.
#[expect(clippy::too_many_arguments, reason = "one question, asked from three places")]
pub fn ask<T: AsNamed + 'static>(
    ui: &mut Ui,
    tx: &mut Tx,
    phone: String,
    coming: Vec<T>,
    there: &[impl AsNamed],
    to: String,
    trash: Option<Trash>,
    then: impl FnOnce(&mut Ui, &mut Tx, Vec<Going<T>>) + 'static,
) {
    if phone_id(ui) != phone {
        return;
    }
    let clashes = clashes_of(&coming, there);
    if clashes.is_empty() {
        return then(ui, tx, coming.into_iter().map(|item| Going { item, replace: false }).collect());
    }
    // The page it would ask on is closed.
    if ui.view != calm_types::View::Files {
        return;
    }
    let picks = vec![ClashPick::Keep; clashes.len()];
    let of = clashes.clone();
    let answer = Box::new(move |ui: &mut Ui, tx: &mut Tx, picks: Vec<ClashPick>| {
        let going = settle(coming, &of, &picks);
        if !going.is_empty() {
            then(ui, tx, going);
        }
    });
    ui.page_mut::<Files>().clash = Some(Question { clashes, picks, to, trash, answer });
    tx.animated();
}

fn close(ui: &mut Ui, tx: &mut Tx) {
    ui.page_mut::<Files>().clash = None;
    tx.animated();
}

/// Answers with the picks as they stand, or the same one for all.
fn answer(ui: &mut Ui, tx: &mut Tx, pick: Option<ClashPick>) {
    if let Some(Question { answer, mut picks, .. }) = ui.page_mut::<Files>().clash.take() {
        if let Some(pick) = pick {
            picks.fill(pick);
        }
        tx.animated();
        answer(ui, tx, picks);
    }
}

fn label(pick: ClashPick) -> &'static str {
    match pick {
        ClashPick::Replace => "Replace",
        ClashPick::Keep => "Keep both",
        ClashPick::Skip => "Skip",
    }
}

fn facts(of: &Named, now: Millis) -> String {
    let size = if of.dir { "Folder".into() } else { bytes_label(of.size) };
    if of.modified == 0 { size } else { format!("{size}, {}", short_date(of.modified, now)) }
}

pub fn sheet(ui: &Ui, cx: &Cx<Ui>, look: Look) -> Option<El> {
    let asked = ui.page::<Files>().clash.as_ref()?;
    let now = now(cx, None);
    let (title, body) = match asked.clashes.as_slice() {
        [one] => (format!("{} is already in {}", one.coming.name, asked.to), one_name(look, one, asked.trash, now)),
        all => (format!("{} names are already in {}", all.len(), asked.to), many_names(look, asked, now, cx.window_size().1)),
    };
    Some(look.sheet("clashes", close).title(title).top().el(body))
}

fn one_name(look: Look, clash: &Clash, trash: Option<Trash>, now: Millis) -> Vec<El> {
    let side = |label: &'static str, of: &Named| {
        let words = [look.text(12.0, label).color(look.muted), look.text(14.0, facts(of, now)).pt(2.0)];
        col().grow(1.0).flex_basis(0.0).min_w(0.0).children(words)
    };
    let button =
        |pick, el: El| el.key(format!("clash-{}", label(pick))).on_press(move |ui: &mut Ui, tx: &mut Tx| answer(ui, tx, Some(pick)));
    let note = trash.map(|trash| match trash {
        Trash::Phone => "The old one goes to the phone’s Trash if you replace it.",
        Trash::Computer => "The old one goes to this computer’s Trash if you replace it.",
    });
    let between = el().w(1.0).h(36.0).fill(look.ink_at(0.1)).a11y_hidden();
    let sides = row().w_full().gap(16.0).px(4.0).py(4.0).center_y();
    let sides = sides.child(side("There now", &clash.there)).child(between).child(side("Coming in", &clash.coming));
    let buttons = row()
        .w_full()
        .gap(8.0)
        .pt(20.0)
        .justify_end()
        .child(button(ClashPick::Skip, look.ghost_button("Skip")))
        .maybe(trash.map(|_| button(ClashPick::Replace, look.ghost_button("Replace"))))
        .child(button(ClashPick::Keep, look.solid_button("Keep both")));
    let note = note.map(|words| look.words(13.0, words).color(look.muted).px(4.0).pt(12.0));
    [Some(sides), note, Some(buttons)].into_iter().flatten().collect()
}

fn many_names(look: Look, asked: &Question, now: Millis, window: f32) -> Vec<El> {
    let picks = &asked.picks;
    let same = picks.iter().all(|pick| *pick == picks[0]).then_some(picks[0]);
    let choice = |key: String, name: &str, value: Option<ClashPick>, at: Option<usize>| {
        let picks = [ClashPick::Replace, ClashPick::Keep, ClashPick::Skip];
        let choices = picks.into_iter().filter(|pick| *pick != ClashPick::Replace || asked.trash.is_some());
        let choices: Vec<_> = choices.map(|pick| Choice::new(Some(pick), label(pick))).collect();
        // Parts of one width, each with room for the longest name.
        let width = choices.len() as f32 * (PICK + 4.0) + 4.0;
        let picks = look.segmented(&format!("pick-{key}"), name, value, choices, move |ui, _, pick| {
            let (Some(asked), Some(pick)) = (&mut ui.page_mut::<Files>().clash, pick) else { return };
            match at {
                Some(at) => asked.picks[at] = pick,
                None => asked.picks.fill(pick),
            }
        });
        picks.w(width)
    };
    let all =
        row().w_full().gap(12.0).pb(12.0).pl(4.0).center_y().justify_between().child(look.text(14.0, "For all of them")).child(choice(
            "all".into(),
            "For all of them",
            same,
            None,
        ));
    let line = |at: usize, clash: &Clash| {
        let name = &clash.coming.name;
        let fact = |label: &'static str, of: &Named| {
            let small = |words: String| look.text(12.0, words).font(look.style(12.0).lh(17.0)).color(look.muted);
            row().w_full().gap(8.0).child(small(label.into()).w(66.0)).child(small(facts(of, now)).min_w(0.0).grow(1.0))
        };
        row()
            .key(format!("clash-{at}"))
            .w_full()
            .gap(12.0)
            .py(12.0)
            .pl(4.0)
            .center_y()
            .border_sides([1.0, 0.0, 0.0, 0.0], look.ink_at(0.08))
            .child(look.icon(if clash.coming.dir { &FOLDER_01 } else { &FILE_01 }, 20.0).color(look.ink_at(0.6)))
            .child(
                col()
                    .grow(1.0)
                    .min_w(0.0)
                    .child(look.text(13.5, name.clone()).w_full().help_when_truncated(name.clone()))
                    .child(fact("There now", &clash.there).pt(2.0))
                    .child(fact("Coming in", &clash.coming)),
            )
            .child(choice(at.to_string(), name, Some(picks[at]), Some(at)))
    };
    let list = col()
        .key("clash-list")
        .w_full()
        .max_h((window * 0.85 - AROUND).clamp(96.0, 340.0))
        .min_h(0.0)
        .scroll(ScrollSpec::default())
        .scroll_fade(ScrollFade::strength(20.0))
        .children(asked.clashes.iter().enumerate().map(|(at, clash)| line(at, clash)));
    let note = match asked.trash {
        Some(Trash::Phone) => "The old ones go to the phone’s Trash.",
        _ => "The old ones go to this computer’s Trash.",
    };
    let note = if picks.contains(&ClashPick::Replace) { note } else { "" };
    let buttons = row()
        .gap(8.0)
        .child(look.ghost_button("Cancel").key("clash-cancel").on_press(close))
        .child(look.solid_button("Continue").key("clash-continue").on_press(|ui: &mut Ui, tx: &mut Tx| answer(ui, tx, None)));
    let foot = row()
        .w_full()
        .gap(12.0)
        .pt(16.0)
        .center_y()
        .child(look.words(12.5, note).color(look.muted).grow(1.0).min_w(0.0).pl(4.0))
        .child(buttons);
    vec![all, list, foot]
}
