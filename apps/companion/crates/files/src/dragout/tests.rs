use calm_core::testing::FakePhone;
use calm_types::bridge::WorkState;
use tempfile::TempDir;
use tokio::time::Instant;

use super::*;
use crate::testing::{connected, entry, has_files, holds_files, names_in, saves_in, settle, text_in, unheard, until};

struct Here {
    home: TempDir,
    desk: PathBuf,
    phone: FakePhone,
    peer: Peer,
    work: WorkList,
}

async fn here() -> Here {
    let home = tempfile::tempdir().unwrap();
    let desk = home.path().join("Desk");
    std::fs::create_dir(&desk).unwrap();
    let (phone, peer) = connected(&["files"]).await;
    Here { home, desk, phone, peer, work: WorkList::new(unheard(), unheard(), |_| {}) }
}

impl Here {
    fn drop_of(&self, entries: Vec<PhoneEntry>) -> DropWork {
        DropWork::new(entries, self.peer.clone(), saves_in(self.home.path()), self.work.clone(), || "why".into())
    }
}

#[tokio::test]
async fn a_drop_writes_a_folder_and_a_file_where_it_was_told_as_one_piece_of_work() {
    let here = here().await;
    has_files(&here.phone, &[("/s/Trips", &["Goa", "a.txt", "Empty"]), ("/s/Trips/Goa", &["b.txt"]), ("/s/Trips/Empty", &[])], &[]);
    let drop = here.drop_of(vec![entry("/s/Trips", true), entry("/s/big.mp4", false)]);
    let (file, folder) = (here.desk.join("big 2.mp4"), here.desk.join("Trips"));
    let looking = async {
        let rows = here.work.list();
        assert_eq!((rows.len(), rows[0].state, rows[0].count, rows[0].to.as_deref()), (1, WorkState::Running, 2, Some("Desk")));
    };
    assert_eq!(tokio::join!(drop.write(1, &file), drop.write(0, &folder), looking), (true, true, ()));
    assert_eq!((text_in(&file), text_in(folder.join("Goa/b.txt"))), ("/s/big.mp4".into(), "/s/Trips/Goa/b.txt".into()));
    assert_eq!(names_in(&folder), ["Empty", "Goa", "a.txt"]);
    assert_eq!((here.work.list()[0].state, here.work.list()[0].failed), (WorkState::Done, Some(0)));
}

#[tokio::test]
async fn stop_ends_it_all_and_leaves_no_half_file_where_it_was_going() {
    let here = here().await;
    let coming = holds_files(&here.phone);
    let drop = here.drop_of(vec![entry("/s/a", false), entry("/s/b", false)]);
    let stopping = async {
        until("both on their way", || lock(&coming).len() == 2).await;
        let mut held = std::mem::take(&mut *lock(&coming));
        for file in &mut held {
            file.give("12").await;
        }
        settle().await;
        // No .part beside it: macOS lets CalmOS write only the path it gave.
        assert_eq!(names_in(&here.desk), ["a", "b"]);
        here.work.stop(&here.work.list()[0].id);
    };
    let (a, b) = (here.desk.join("a"), here.desk.join("b"));
    assert_eq!(tokio::join!(drop.write(0, &a), drop.write(1, &b), stopping), (false, false, ()));
    assert_eq!(names_in(&here.desk), [""; 0]);
}

#[tokio::test(start_paused = true)]
async fn one_that_asks_for_only_some_of_the_files_still_ends() {
    let here = here().await;
    has_files(&here.phone, &[], &[]);
    let drop = here.drop_of(vec![entry("/s/a", false), entry("/s/b", false)]);
    assert!(drop.write(0, &here.desk.join("a")).await);
    let landed = Instant::now();
    assert_eq!(here.work.list()[0].state, WorkState::Running);
    while here.work.list()[0].state == WorkState::Running {
        sleep(Duration::from_millis(100)).await;
    }
    assert_eq!(here.work.list()[0].state, WorkState::Done);
    assert!(landed.elapsed() >= QUIET);
}

#[tokio::test]
async fn a_place_that_can_not_be_written_is_a_failure_with_its_reason() {
    let here = here().await;
    has_files(&here.phone, &[], &[]);
    let drop = here.drop_of(vec![entry("/s/a", false)]);
    assert!(!drop.write(0, &here.desk.join("no such folder/a")).await);
    let row = &here.work.list()[0];
    assert_eq!((row.state, row.reason.as_deref()), (WorkState::Failed, Some("why")));
    assert!(!drop.write(7, &here.desk.join("x")).await, "nothing was promised under 7");
}

#[test]
fn knows_a_drop_on_calmos_itself_from_one_nothing_took() {
    let ends = [(true, false), (false, false), (true, true), (false, true)].map(|(dropped, inside)| drag_end(dropped, inside));
    assert_eq!(ends, [DragOutEnd::Dropped, DragOutEnd::Nowhere, DragOutEnd::Inside, DragOutEnd::Inside]);
}
