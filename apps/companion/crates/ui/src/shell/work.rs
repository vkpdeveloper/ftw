//! What is happening with phone files, on every page: a copy, a download or files going up, with how far it is,
//! Stop, and how it ended.

use calm_logic::filework::{percent, show_label, shown_work, work_words};
use calm_types::bridge::{FileWork, WorkState};
use calm_types::{Action, WindowKind};
use rune::{El, LiveRegion, el, row, text};

use crate::icons::{ALERT_CIRCLE, CANCEL_01, CHECKMARK_CIRCLE_02};
use crate::kit::Parts;
use crate::{Look, Ui, motion};

pub(super) fn view(ui: &Ui, look: Look) -> Option<El> {
    let list = &ui.snap.work;
    let work = shown_work(list)?;
    let ink = look.strip_ink();
    let word = |words: &str| text(words).font(look.style(14.0)).color(ink);
    let words = work_words(work);
    let whole = [&words.before, &words.name, &words.after]
        .into_iter()
        .filter(|part| !part.is_empty())
        .map(String::as_str)
        .collect::<Vec<_>>()
        .join(" ");
    let line = row()
        .gap(4.2)
        .center_y()
        .min_w(0.0)
        .shrink()
        .pr(6.0)
        .maybe((!words.before.is_empty()).then(|| word(&words.before)))
        .child(word(&words.name).truncate().min_w(0.0).shrink().help_when_truncated(whole))
        .maybe((!words.after.is_empty()).then(|| {
            let after = word(&words.after).truncate().color(ink.alpha(0.6));
            // Only long words need a limit, to leave the name some room; short ones would be cut by it.
            if words.after.chars().count() > 24 { after.max_w(280.0) } else { after }
        }));
    let strip = look
        .pill_strip(row())
        .key("work")
        .role("status")
        .live_region(LiveRegion::Polite)
        .h(48.0)
        .max_w(560.0)
        .pl(14.0)
        .pr(10.0)
        .gap(12.0)
        .radius(24.0)
        .center_y();
    Some(motion::toast(strip).child(mark(look, work)).child(line).children(end(ui, look, work, list)))
}

/// The part that is done, as a ring; a check or a warning in its place at the end.
fn mark(look: Look, work: &FileWork) -> El {
    let ink = look.strip_ink();
    match work.state {
        WorkState::Done => motion::pop(look.icon(&CHECKMARK_CIRCLE_02, 22.0).color(ink).key("done")),
        WorkState::Failed => motion::pop(look.icon(&ALERT_CIRCLE, 22.0).color(ink).key("failed")),
        WorkState::Running => look.ring(22.0, Some(work.progress as f32), ink).key("ring"),
        WorkState::Stopped => look.ring(22.0, None, ink).key("ring"),
    }
}

fn end(ui: &Ui, look: Look, work: &FileWork, list: &[FileWork]) -> Vec<El> {
    let ink = look.strip_ink();
    let (rest, hover) = (ink.alpha(0.1), ink.alpha(0.2));
    let id = work.id.clone();
    if work.state == WorkState::Running {
        let more = list.iter().filter(|other| other.state == WorkState::Running && other.id != work.id).count();
        let far = if more > 0 { format!("{}%, {more} more", percent(work)) } else { format!("{}%", percent(work)) };
        let stop =
            el().key("stop").size(32.0, 32.0).radius(16.0).center().role("button").label("Stop").help("Stop").fill(rest).hover_fill(hover);
        return vec![
            text(far).font(look.style(14.0).features("'tnum' 1")).color(ink.alpha(0.6)),
            motion::pressable(stop)
                .child(look.icon(&CANCEL_01, 14.0).color(ink).icon_stroke_scale(1.33))
                .on_press(move |ui: &mut Ui| ui.act(WindowKind::Main, Action::StopWork { id: id.clone() })),
        ];
    }
    if work.path.is_none() {
        return Vec::new();
    }
    let label = show_label(ui.snap.os);
    let show = el().key("show").px(12.0).h(27.5).radius(13.75).center().role("button").label(label).fill(rest).hover_fill(hover);
    vec![
        motion::pressable(show)
            .child(text(label).font(look.weight(13.0, 500.0)).color(ink))
            .on_press(move |ui: &mut Ui| ui.act(WindowKind::Main, Action::ShowWork { id: id.clone() })),
    ]
}
