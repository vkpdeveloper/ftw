use std::time::Duration;

use calm_types::Millis;
use calm_types::protocol::{ChatStep, StepKind, StepState};
use rune::{Curve, Cx, Easing, El, Icon, Tx, col, el, memo, row};

use super::ChatRow;
use crate::icons::{AI_BRAIN_01, ARROW_DOWN_01, CANCEL_CIRCLE, CHECKMARK_CIRCLE_02, WRENCH_01};
use crate::kit::Parts;
use crate::{Look, Ui, motion, now};

/// Steps stay on show this long after the answer starts, then fold away.
const LINGER: Duration = Duration::from_secs(1);

pub(super) enum Fold {
    /// Running, or ended a moment ago.
    Showing,
    /// The person opened or closed it, which nothing undoes.
    Set(bool),
}

/// "Thinking", "Thinking · 4s" after 3 s, then "Thought for 6s".
fn label(started_at: Millis, ended_at: Millis, live: bool, now: Millis) -> String {
    let seconds = |ms: Millis| ((ms + 500).div_euclid(1000)).max(1);
    let timed = started_at > 0;
    match live {
        true if timed && now - started_at >= 3000 => format!("Thinking · {}s", seconds(now - started_at)),
        true => "Thinking".into(),
        false if timed && ended_at > started_at => format!("Thought for {}s", seconds(ended_at - started_at)),
        false => "Thought".into(),
    }
}

impl Look {
    /// The steps before an answer. They show while the assistant works and fold away a second after the answer starts.
    /// `scope` keeps the blocks of one chat apart from another's, and `tint` is this look's [`Look::tint`]. Gives
    /// nothing for a row that is a message.
    pub fn work_block(self, ui: &Ui, cx: &Cx<Ui>, scope: &str, tint: u64, block: &ChatRow<'_>) -> Option<El> {
        let ChatRow::Work { key, steps, started_at, ended_at, live } = block else { return None };
        let live = *live;
        let key = format!("{scope}/{key}");
        let open = match ui.chat.folds.get(&key) {
            Some(Fold::Set(open)) => *open,
            Some(Fold::Showing) => true,
            None => live,
        };
        // The label stands for the times, which move at every draw while the answer after the steps is written.
        let words = label(*started_at, *ended_at, live, now(cx, live.then_some(Duration::from_secs(1))));
        Some(memo(format!("work-{key}"), (steps, &words, open, live, tint), || self.work(key, steps, &words, open, live)))
    }

    /// What [`Self::work_block`] shows, built only when one of these changes.
    fn work(self, key: String, steps: &[&ChatStep], words: &str, open: bool, live: bool) -> El {
        let quiet = self.ink_at(0.55);
        let head = row()
            .key("head")
            .ml(-4.0)
            .px(4.0)
            .h(29.0)
            .gap(8.0)
            .center_y()
            .radius(14.5)
            .hover_group()
            .child(self.icon(&AI_BRAIN_01, 17.0).color(quiet))
            .child(self.text(14.0, words).color(quiet));
        let head = if steps.is_empty() {
            head
        } else {
            let fold = key.clone();
            let turn = self
                .icon(&ARROW_DOWN_01, 15.0)
                .color(quiet)
                .rotate(if open { std::f32::consts::PI } else { 0.0 })
                .rotate_motion(motion::quick());
            head.role("button").expanded(open).child(turn).on_press(move |ui: &mut Ui| {
                ui.chat.folds.insert(fold.clone(), Fold::Set(!open));
            })
        };
        let last = steps.len().saturating_sub(1);
        let list = col().w_full().pb(4.0).pt(6.0).children(steps.iter().enumerate().map(|(i, step)| self.step(step, i, i == last)));
        let folded = el()
            .key("steps")
            .w_full()
            .animated_height_auto(open, Curve::tween(0.24, Easing::EASE_IN_OUT))
            .dim(if open { 1.0 } else { 0.0 })
            .opacity_motion(motion::fade_in())
            .when(!open, |steps| steps.a11y_hidden())
            .child(list);
        col().w_full().items_start().py(4.0).child(head).maybe((!steps.is_empty()).then_some(folded)).maybe(live.then(|| while_live(key)))
    }

    fn step(self, step: &ChatStep, i: usize, last: bool) -> El {
        let tone = self.ink_at(match step.state {
            StepState::Active => 0.9,
            StepState::Failed => 0.55,
            StepState::Done => 0.7,
        });
        let rail = col()
            .w(17.0)
            .items_center()
            .child(self.icon(glyph(step), 16.0).color(tone).mt(3.0))
            .maybe((!last).then(|| el().w(1.0).grow(1.0).my(4.0).fill(self.ink_at(0.15))));
        let words = col()
            .grow(1.0)
            .min_w(0.0)
            .pb(if last { 0.0 } else { 12.0 })
            .child(self.words(14.0, &*step.label).font(self.style(14.0).lh(20.3)).color(tone))
            .maybe(
                step.detail
                    .as_deref()
                    .filter(|detail| !detail.is_empty())
                    .map(|detail| self.words(13.0, detail).font(self.style(13.0).lh(18.85)).color(self.muted).pt(2.0).selectable(true)),
            );
        motion::rise(row().key(format!("step-{i}")).w_full().gap(10.0), 12.0).child(rail).child(words)
    }
}

/// Lives as long as the work does: its end starts the second after which the steps fold.
fn while_live(key: String) -> El {
    let ended = key.clone();
    el().key("live")
        .absolute(0.0, 0.0)
        .size(0.0, 0.0)
        .on_mount(move |ui: &mut Ui, _: &mut Tx| {
            ui.chat.folds.entry(key.clone()).or_insert(Fold::Showing);
        })
        .on_unmount(move |ui: &mut Ui, tx: &mut Tx| {
            let key = ended.clone();
            ui.after(tx, LINGER, move |ui, tx| {
                if matches!(ui.chat.folds.get(&key), Some(Fold::Showing)) {
                    ui.chat.folds.remove(&key);
                    tx.animated();
                }
            });
        })
}

fn glyph(step: &ChatStep) -> &'static Icon {
    match (step.kind, step.state) {
        (StepKind::Thought, _) => &AI_BRAIN_01,
        (_, StepState::Failed) => &CANCEL_CIRCLE,
        (_, StepState::Active) => &WRENCH_01,
        (_, StepState::Done) => &CHECKMARK_CIRCLE_02,
    }
}

#[cfg(test)]
mod tests {
    #[test]
    fn the_label_counts_seconds() {
        for (started, ended, live, now, words) in [
            (1000, 0, true, 2000, "Thinking"),
            (1000, 0, true, 5400, "Thinking · 4s"),
            (0, 0, true, 90_000, "Thinking"),
            (1000, 1200, false, 0, "Thought for 1s"),
            (1000, 7000, false, 0, "Thought for 6s"),
            (1000, 1000, false, 0, "Thought"),
            (0, 7000, false, 0, "Thought"),
        ] {
            assert_eq!(super::label(started, ended, live, now), words);
        }
    }
}
