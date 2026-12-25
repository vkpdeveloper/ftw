//! The words for what CalmOS is doing with the phone's files right now: a copy, a download, files
//! going up. The host keeps the list; every page shows it in one pill above the dock.

use calm_types::bridge::{FileWork, OsName, WorkKind, WorkState};

fn doing(kind: WorkKind) -> &'static str {
    match kind {
        WorkKind::Copy => "Copying",
        WorkKind::Open => "Opening",
        WorkKind::Drag => "Getting",
        WorkKind::Save => "Saving",
        WorkKind::Download => "Downloading",
        WorkKind::Upload => "Adding",
        WorkKind::Send => "Sending",
    }
}

fn did(kind: WorkKind) -> &'static str {
    match kind {
        WorkKind::Copy => "Copied",
        WorkKind::Open => "Opened",
        WorkKind::Drag => "Got",
        WorkKind::Save | WorkKind::Download => "Saved",
        WorkKind::Upload => "Added",
        WorkKind::Send => "Sent",
    }
}

fn to_do(kind: WorkKind) -> &'static str {
    match kind {
        WorkKind::Copy => "copy",
        WorkKind::Open => "open",
        WorkKind::Drag => "get",
        WorkKind::Save => "save",
        WorkKind::Download => "download",
        WorkKind::Upload => "add",
        WorkKind::Send => "send",
    }
}

fn what(work: &FileWork, count: usize) -> String {
    match (work.count, count) {
        (1, _) => work.name.clone(),
        (_, 1) => "1 item".into(),
        _ => format!("{count} items"),
    }
}

fn whither(work: &FileWork) -> String {
    match &work.to {
        Some(to) if !to.is_empty() && work.kind != WorkKind::Copy => format!("to {to}"),
        _ => String::new(),
    }
}

/// The pill's words. The name can be long and is cut in the middle of the line, so it stands apart.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct WorkWords {
    pub before: String,
    pub name: String,
    pub after: String,
}

pub fn work_words(work: &FileWork) -> WorkWords {
    let all = what(work, work.count);
    let words = |before: &str, name: String, after: String| WorkWords { before: before.to_owned(), name, after };
    match work.state {
        WorkState::Running => words(doing(work.kind), all, whither(work)),
        WorkState::Done => match work.kind {
            WorkKind::Copy => words("Copied", all, "ready to paste".into()),
            WorkKind::Drag => words("", all, if work.count == 1 { "is ready to drag" } else { "are ready to drag" }.into()),
            kind => words(did(kind), all, work.note.clone().unwrap_or_else(|| whither(work))),
        },
        WorkState::Failed => match work.failed.unwrap_or(0) {
            failed if failed > 0 && failed < work.count => {
                words(did(work.kind), what(work, work.count - failed), format!("{failed} did not make it"))
            }
            _ => words(&format!("Could not {}", to_do(work.kind)), all, work.reason.clone().unwrap_or_default()),
        },
        WorkState::Stopped => words(&format!("Stopped {}", doing(work.kind).to_lowercase()), all, String::new()),
    }
}

pub fn percent(work: &FileWork) -> u32 {
    (work.progress.clamp(0.0, 1.0) * 100.0).floor() as u32
}

/// The one the pill shows: what just ended, for as long as it stays listed, else the newest still running.
pub fn shown_work(list: &[FileWork]) -> Option<&FileWork> {
    list.iter().find(|w| w.state != WorkState::Running).or(list.first())
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct WorkNotice {
    pub title: String,
    pub body: String,
}

/// A banner for work that ended while the person was in another app; `None` when nothing is worth one.
pub fn work_notice(work: &FileWork) -> Option<WorkNotice> {
    let done = match work.state {
        WorkState::Running | WorkState::Stopped => return None,
        WorkState::Done => true,
        WorkState::Failed => false,
    };
    if done && work.kind == WorkKind::Open {
        return None;
    }
    let WorkWords { before, name, after } = work_words(work);
    let body = match work.kind {
        WorkKind::Copy if done => "Ready to paste".into(),
        kind if done && kind != WorkKind::Drag => {
            let to = work.to.as_deref().filter(|to| !to.is_empty());
            work.note.clone().unwrap_or_else(|| to.map(|to| format!("In {to}")).unwrap_or_default())
        }
        _ => after,
    };
    Some(WorkNotice { title: format!("{before} {name}").trim().to_owned(), body })
}

/// What to call the button that shows a file in its folder.
pub fn show_label(os: OsName) -> &'static str {
    if os == OsName::Darwin { "Show in Finder" } else { "Show in folder" }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn work(kind: WorkKind, state: WorkState, count: usize) -> FileWork {
        FileWork {
            id: "1".into(),
            kind,
            name: "a.pdf".into(),
            count,
            progress: 0.0,
            state,
            failed: None,
            reason: None,
            note: None,
            path: None,
            to: Some("Downloads".into()),
        }
    }

    fn line(work: &FileWork) -> String {
        let WorkWords { before, name, after } = work_words(work);
        [before, name, after].into_iter().filter(|part| !part.is_empty()).collect::<Vec<_>>().join(" ")
    }

    #[test]
    fn the_pill_says_what_runs_and_how_it_ended() {
        use WorkKind::*;
        use WorkState::*;
        let cases = [
            (work(Copy, Running, 1), "Copying a.pdf"),
            (work(Download, Running, 3), "Downloading 3 items to Downloads"),
            (work(Copy, Done, 1), "Copied a.pdf ready to paste"),
            (work(Drag, Done, 1), "a.pdf is ready to drag"),
            (work(Drag, Done, 2), "2 items are ready to drag"),
            (work(Download, Done, 3), "Saved 3 items to Downloads"),
            (FileWork { note: Some("next to the old one".into()), ..work(Upload, Done, 1) }, "Added a.pdf next to the old one"),
            (FileWork { failed: Some(1), ..work(Download, Failed, 3) }, "Saved 2 items 1 did not make it"),
            (FileWork { failed: Some(2), ..work(Download, Failed, 3) }, "Saved 1 item 2 did not make it"),
            (FileWork { reason: Some("The phone is away".into()), ..work(Open, Failed, 1) }, "Could not open a.pdf The phone is away"),
            (work(Upload, Stopped, 1), "Stopped adding a.pdf"),
        ];
        for (work, words) in cases {
            assert_eq!(line(&work), words);
        }
    }

    #[test]
    fn a_banner_only_for_work_that_ended_by_itself_and_is_not_on_screen_already() {
        use WorkKind::*;
        use WorkState::*;
        let notice = |work: FileWork| work_notice(&work).map(|n| (n.title, n.body));
        let of = |title: &str, body: &str| Some((title.to_owned(), body.to_owned()));
        assert_eq!(notice(work(Copy, Done, 1)), of("Copied a.pdf", "Ready to paste"));
        assert_eq!(notice(work(Save, Done, 2)), of("Saved 2 items", "In Downloads"));
        assert_eq!(notice(work(Drag, Done, 1)), of("a.pdf", "is ready to drag"));
        assert_eq!(notice(work(Send, Failed, 1)), of("Could not send a.pdf", ""));
        for quiet in [work(Copy, Running, 1), work(Copy, Stopped, 1), work(Open, Done, 1)] {
            assert_eq!(notice(quiet), None);
        }
    }

    #[test]
    fn what_just_ended_shows_before_what_still_runs() {
        let list = [work(WorkKind::Save, WorkState::Running, 1), work(WorkKind::Copy, WorkState::Done, 1)];
        assert_eq!(shown_work(&list).unwrap().kind, WorkKind::Copy);
        assert_eq!(shown_work(&list[..1]).unwrap().kind, WorkKind::Save);
        assert_eq!(shown_work(&[]), None);
        assert_eq!(percent(&FileWork { progress: 0.459, ..list[0].clone() }), 45);
    }
}
