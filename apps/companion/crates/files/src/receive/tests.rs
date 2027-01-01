use calm_core::testing::FakePhone;
use calm_types::bridge::{Direction, TransferState};
use tempfile::TempDir;

use super::*;
use crate::lock;
use crate::testing::{Coming, connected, names_in, saves_in, settle, stops_when, text_in, until};
use crate::transfers::{STOPPED, Transfers};

struct Here {
    home: TempDir,
    transfers: Transfers,
    phone: FakePhone,
    peer: Peer,
}

async fn here() -> Here {
    let home = tempfile::tempdir().unwrap();
    std::fs::create_dir(home.path().join("Downloads")).unwrap();
    let (phone, peer) = connected(&["files"]).await;
    Here { transfers: saves_in(home.path()), home, phone, peer }
}

impl Here {
    fn coming(&self) -> (u32, Coming) {
        Coming::start(&self.phone.peer().unwrap())
    }
}

fn offer(stream: u32, size: u64) -> FileOffer {
    FileOffer { stream, name: "a.bin".into(), size, mime: "application/octet-stream".into(), clip: None }
}

#[tokio::test]
async fn offer_sizes_outside_what_a_phone_could_send_are_refused() {
    let here = here().await;
    let cases = [
        (json!(0), true),
        (json!(1234), true),
        (json!(12.0), true),
        (json!(MAX_OFFER_BYTES), true),
        (json!(MAX_OFFER_BYTES + 1), false),
        (json!(-1), false),
        (json!(1.5), false),
        (json!(null), false),
        (json!("10"), false),
    ];
    for (size, fine) in cases {
        let (stream, file) = here.coming();
        let message = Wire::new("file.offer", json!({ "stream": stream, "name": "a", "size": size, "mime": "" }));
        assert_eq!(offer_in(&here.peer, &message).is_some(), fine, "{size}");
        assert!(fine || file.cancelled().await);
    }
    let dir = here.home.path();
    let (stream, file) = here.coming();
    assert!(!receive_to(&here.peer, &offer(stream, MAX_OFFER_BYTES + 1), &dir.join("a"), None, |_| {}).await);
    assert!(file.cancelled().await);
    assert_eq!(names_in(dir), ["Downloads"]);
}

#[tokio::test]
async fn a_stream_is_saved_within_its_size_and_cancelled_past_it() {
    let here = here().await;
    let dir = here.home.path().join("Downloads");
    let (target, progress) = (dir.join("a.bin"), |_| {});
    let (stream, file) = here.coming();
    let offered = offer(stream, 4);
    let (ok, ()) = tokio::join!(receive_to(&here.peer, &offered, &target, None, progress), file.end_with("1234"));
    assert!(ok);
    assert_eq!((names_in(&dir), text_in(&target)), (vec!["a.bin".into()], "1234".into()));
    std::fs::remove_file(&target).unwrap();

    let (stream, mut file) = here.coming();
    let offered = offer(stream, 4);
    let (ok, ()) = tokio::join!(receive_to(&here.peer, &offered, &target, None, progress), file.give("12345"));
    assert!(!ok);
    assert!(file.cancelled().await);
    assert_eq!(names_in(&dir), [""; 0]);
}

#[tokio::test]
async fn a_place_that_can_not_be_written_cancels_the_stream() {
    let here = here().await;
    let (stream, mut file) = here.coming();
    let (target, offered) = (here.home.path().join("no such folder/a.bin"), offer(stream, 1 << 20));
    let giving = async {
        settle().await;
        file.give("1").await;
    };
    let (ok, ()) = tokio::join!(receive_to(&here.peer, &offered, &target, None, |_| {}), giving);
    assert!(!ok);
    assert!(file.cancelled().await);
}

#[tokio::test]
async fn a_file_with_a_wrong_checksum_or_none_never_takes_its_place() {
    let here = here().await;
    let dir = here.home.path().join("Downloads");
    let (target, phone) = (dir.join("a.bin"), here.phone.peer().unwrap());
    std::fs::write(&target, "old").unwrap();
    let (right, wrong) = (hex::encode(&Sha256::digest("1234")), hex::encode(&Sha256::digest("1235")));
    for (sha256, text) in [(Some(wrong), "old"), (None, "old"), (Some(right), "1234")] {
        let stream = phone.alloc_stream();
        phone.send_raw_chunk(stream, b"1234");
        phone.send("stream.end", json!({ "stream": stream, "sha256": sha256 }));
        let ok = receive_to(&here.peer, &offer(stream, 4), &target, None, |_| {}).await;
        assert_eq!((ok, names_in(&dir), text_in(&target)), (text == "1234", vec!["a.bin".into()], text.into()));
    }
}

#[tokio::test]
async fn a_file_stopped_in_the_middle_leaves_nothing() {
    let here = here().await;
    let dir = here.home.path().join("Downloads");
    let (stream, mut file) = here.coming();
    let (stop, offered, target) = (Stop::new(), offer(stream, 1 << 20), dir.join("a.bin"));
    let stopping = async {
        file.give("12").await;
        until("the start of it", || std::fs::read(dir.join("a.bin.part")).is_ok_and(|bytes| bytes == b"12")).await;
        stop.stop();
    };
    let (ok, ()) = tokio::join!(receive_to(&here.peer, &offered, &target, Some(&stop), |_| {}), stopping);
    assert!(!ok);
    assert!(file.cancelled().await);
    assert_eq!(names_in(&dir), [""; 0]);
}

/// A pipe nobody reads stands in for a disk that is stuck.
#[cfg(unix)]
#[tokio::test]
async fn a_stuck_disk_makes_the_phone_wait_until_it_goes_on_or_fails() {
    use std::sync::atomic::{AtomicU64, Ordering::Relaxed};
    use tokio::io::AsyncReadExt;

    const SIZE: u64 = 32 << 20;
    let here = here().await;
    let phone = here.phone.peer().unwrap();
    for fails in [true, false] {
        let disk = here.home.path().join("disk");
        assert!(std::process::Command::new("mkfifo").arg(&disk).status().unwrap().success());
        let (stream, sent) = (phone.alloc_stream(), Arc::new(AtomicU64::new(0)));
        let count = sent.clone();
        let sending = tokio::spawn(phone.send_stream(stream, tokio::io::repeat(1).take(SIZE), move |bytes| count.store(bytes, Relaxed)));
        let opening = spawn_blocking({
            let disk = disk.clone();
            move || File::open(disk).unwrap()
        });
        let reading = async {
            let mut pipe = opening.await.unwrap();
            // 8 MB may wait for the disk, and 4 MB more for an ack.
            until("the phone is held back", || sent.load(Relaxed) > 10 << 20).await;
            settle().await;
            assert!(sent.load(Relaxed) < 13 << 20);
            if !fails {
                let read = spawn_blocking(move || io::copy(&mut pipe, &mut io::sink()).unwrap());
                assert_eq!(read.await.unwrap(), SIZE);
            }
        };
        let offered = offer(stream, SIZE);
        let (ok, ()) = tokio::join!(receive_exactly(&here.peer, &offered, &disk, None, |_| {}), reading);
        assert_eq!((ok, sending.await.unwrap().unwrap()), (!fails, !fails));
        assert_eq!(disk.exists(), !fails);
    }
}

#[tokio::test]
async fn a_file_lands_in_the_save_folder_under_a_free_name() {
    let here = here().await;
    let dir = here.home.path().join("Downloads/CalmOS");
    std::fs::create_dir(&dir).unwrap();
    std::fs::write(dir.join("a.bin"), "mine").unwrap();
    let stream = here.phone.send_file("file.offer", json!({}), b"theirs".into());
    let landed = here.transfers.receive(&here.peer, &offer(stream, 6), None).await;
    assert_eq!(landed, Some(dir.join("a (1).bin")));
    assert_eq!((text_in(dir.join("a.bin")), text_in(dir.join("a (1).bin"))), ("mine".into(), "theirs".into()));
    let row = &here.transfers.list()[0];
    assert_eq!((row.name.as_str(), row.direction, row.state, row.done), ("a (1).bin", Direction::In, TransferState::Done, 6));

    let copy = here.transfers.save_copy(&dir.join("a (1).bin"), "a.bin", None).await.unwrap();
    assert_eq!(copy, dir.join("a (2).bin"));
}

#[tokio::test]
async fn a_send_is_offered_then_streamed_and_a_lost_one_can_be_sent_again() {
    let here = here().await;
    let path = here.home.path().join("notes.txt");
    std::fs::write(&path, "x".repeat(6 << 20)).unwrap();
    // The phone goes away in the middle.
    let lost = async {
        let offer = here.phone.next("file.offer").await;
        assert_eq!((offer.str("name"), offer.str("mime"), offer.int("size")), (Some("notes.txt"), Some("text/plain"), Some(6 << 20)));
        settle().await;
        here.phone.hang_up();
    };
    let (sent, ()) = tokio::join!(here.transfers.send(&here.peer, &path, None, |_, _| {}), lost);
    assert!(!sent.unwrap());
    let row = here.transfers.list().remove(0);
    assert_eq!((row.state, row.reason.as_deref()), (TransferState::Failed, Some("the phone went away")));

    let (phone, peer) = connected(&["files"]).await;
    let came = Arc::new(std::sync::Mutex::new(None));
    let into = came.clone();
    phone.on_call("file.offer", move |call| {
        let (bytes, into) = (call.collect(), into.clone());
        tokio::spawn(async move { *lock(&into) = bytes.await });
    });
    assert!(here.transfers.retry(&peer, &row.id).await.unwrap());
    until("all of it", || lock(&came).as_ref().is_some_and(|bytes: &Vec<u8>| bytes.len() == 6 << 20)).await;
    let rows = here.transfers.list();
    assert_eq!((rows.len(), rows[0].state), (1, TransferState::Done), "a new row takes the place of the old one");
    assert!(!here.transfers.retry(&peer, &rows[0].id).await.unwrap(), "only a stopped one is sent again");
}

#[tokio::test]
async fn a_send_stopped_by_hand_says_so_and_a_missing_file_is_an_error() {
    let here = here().await;
    let path = here.home.path().join("big");
    std::fs::write(&path, vec![0; 6 << 20]).unwrap();
    let stop = Stop::new();
    let took = stops_when(&here.phone, "file.offer", &stop);
    assert!(!here.transfers.send(&here.peer, &path, Some(&stop), |_, _| {}).await.unwrap());
    assert_eq!(took.await.unwrap(), None);
    assert_eq!(here.transfers.list()[0].reason.as_deref(), Some(STOPPED));
    assert!(here.transfers.send(&here.peer, &here.home.path().join("none"), None, |_, _| {}).await.is_err());
    assert_eq!(here.transfers.list().len(), 1);
}
