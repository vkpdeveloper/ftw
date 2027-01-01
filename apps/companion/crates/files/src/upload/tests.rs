use calm_core::testing::FakePhone;
use calm_types::bridge::{TransferState, WorkKind};
use tempfile::TempDir;

use super::*;
use crate::lock;
use crate::testing::{Took, all_of, connected, saves_in, settle, stops_when, takes_files, unheard, until};
use crate::work::WorkList;

struct Here {
    home: TempDir,
    transfers: Transfers,
    phone: FakePhone,
    peer: Peer,
}

async fn here() -> Here {
    let home = tempfile::tempdir().unwrap();
    let (phone, peer) = connected(&["files"]).await;
    Here { transfers: saves_in(home.path()), home, phone, peer }
}

impl Here {
    fn write(&self, path: &str, text: &str) -> PathBuf {
        let at = self.home.path().join(path);
        std::fs::create_dir_all(at.parent().unwrap()).unwrap();
        std::fs::write(&at, text).unwrap();
        at
    }

    /// A folder with a file in it, and a file.
    fn picked(&self) -> [PathBuf; 2] {
        self.write("Pics/1", "x");
        let file = self.write("a", "x");
        [self.home.path().join("Pics"), file]
    }

    async fn upload(&self, paths: &[PathBuf], run: Option<&WorkRun>, replacing: Option<&Replacing>) -> usize {
        upload_paths(&self.peer, "/s", paths, &self.transfers, run, replacing).await
    }

    async fn replaced(&self) -> Vec<String> {
        let asked = all_of(&self.phone, "files.replace").await;
        let mut all: Vec<_> = asked.iter().map(|ask| format!("{} {}", ask.str("path").unwrap(), ask.str("name").unwrap())).collect();
        all.sort();
        all
    }
}

fn paths_on(took: &Took) -> Vec<String> {
    lock(took).keys().cloned().collect()
}

#[tokio::test]
async fn a_computer_folder_goes_up_with_its_folders_made_first() {
    let here = here().await;
    let took = takes_files(&here.phone, &[]);
    for i in 0..9 {
        here.write(&format!("Pics/p{i}.jpg"), &format!("photo {i}"));
    }
    here.write("Pics/inner/deep.jpg", "deep");
    here.write("Pics/.DS_Store", "");
    assert_eq!(here.upload(&[here.home.path().join("Pics")], None, None).await, 1);
    let made: Vec<_> = all_of(&here.phone, "files.mkdir").await.iter().map(|ask| ask.str("name").unwrap().to_owned()).collect();
    assert_eq!(made, ["Pics", "inner"]);
    assert_eq!(lock(&took).len(), 2 + 10);
    assert_eq!(lock(&took)["/s/Pics/inner/deep.jpg"], b"deep");
    assert_eq!(lock(&took)["/s/Pics/p3.jpg"], b"photo 3");
    let rows = here.transfers.list();
    assert_eq!((rows.len(), rows[0].state, rows[0].done), (1, TransferState::Done, rows[0].size));
}

#[tokio::test]
async fn an_upload_waits_for_the_phones_answer_a_few_files_at_once_and_stops() {
    let here = here().await;
    // It takes everything and never answers.
    here.phone.on_call("files.put", |call| {
        tokio::spawn(call.collect());
    });
    let paths: Vec<_> = (0..6).map(|i| here.write(&format!("f{i}"), "x")).collect();
    let work = WorkList::new(unheard(), unheard(), |_| {});
    let run = work.start(WorkKind::Upload, &["f0".into()], None);
    let stopping = async {
        until("four files", || here.phone.waiting("files.put") == 4).await;
        settle().await;
        work.stop(run.id());
    };
    let (sent, ()) = tokio::join!(here.upload(&paths, Some(&run), None), stopping);
    assert_eq!((sent, here.phone.waiting("files.put")), (0, 4));
    let rows = here.transfers.list();
    assert_eq!(rows.len(), 4);
    assert!(rows.iter().all(|row| row.state == TransferState::Failed && row.reason.as_deref() == Some(STOPPED)));
}

#[tokio::test]
async fn stop_while_a_file_goes_cancels_its_stream() {
    let here = here().await;
    // More than may be on its way unacknowledged.
    let big = here.write("big", &"x".repeat(6 << 20));
    let work = WorkList::new(unheard(), unheard(), |_| {});
    let run = work.start(WorkKind::Upload, &["big".into()], None);
    let took = stops_when(&here.phone, "files.put", run.stop());
    assert_eq!(here.upload(&[big], Some(&run), None).await, 0);
    assert_eq!(took.await.unwrap(), None);
}

#[tokio::test]
async fn a_file_and_a_folder_land_under_free_names_then_take_the_old_ones_place() {
    let here = here().await;
    takes_files(&here.phone, &["/s/a", "/s/Pics"]);
    let paths = here.picked();
    let replacing = Replacing::new(paths.iter().map(|path| text_of(path)));
    assert_eq!(here.upload(&paths, None, Some(&replacing)).await, 2);
    assert_eq!(here.replaced().await, ["/s/Pics (1) Pics", "/s/a (1) a"]);
    assert_eq!(replacing.note(), None);
}

#[tokio::test]
async fn keep_both_makes_a_second_folder_and_never_mixes_the_two() {
    let here = here().await;
    let took = takes_files(&here.phone, &["/s/Pics", "/s/Pics/1"]);
    here.upload(&here.picked(), None, None).await;
    assert_eq!(paths_on(&took), ["/s/Pics", "/s/Pics (1)", "/s/Pics (1)/1", "/s/Pics/1", "/s/a"]);
    assert_eq!(here.replaced().await, [""; 0]);
}

#[tokio::test]
async fn one_the_phone_did_not_take_whole_replaces_nothing() {
    let here = here().await;
    takes_files(&here.phone, &["/s/a", "/s/Pics"]);
    here.phone.on_call("files.put", |call| {
        let took = call.collect();
        tokio::spawn(async move {
            took.await;
            call.refuse("failed", "no");
        });
    });
    let paths = here.picked();
    let replacing = Replacing::new(paths.iter().map(|path| text_of(path)));
    assert_eq!(here.upload(&paths, None, Some(&replacing)).await, 0);
    assert_eq!(here.replaced().await, [""; 0]);
}

#[tokio::test]
async fn one_that_can_not_take_the_old_ones_place_is_said() {
    let here = here().await;
    takes_files(&here.phone, &["/s/a"]);
    here.phone.on("files.replace", |_| Err(Refused { code: "failed".into(), msg: "no".into() }));
    let paths = [here.write("a", "x")];
    let replacing = Replacing::new([text_of(&paths[0])]);
    assert_eq!(here.upload(&paths, None, Some(&replacing)).await, 1);
    assert_eq!(replacing.note().as_deref(), Some("next to the old one, which could not be replaced"));
}
