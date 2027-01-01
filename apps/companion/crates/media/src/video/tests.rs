use std::sync::mpsc::{Receiver, channel};

use super::*;
use crate::testing::Folder;
use crate::unit::tests::pack;

fn unit(key: bool, config: bool, data: &[u8]) -> AccessUnit {
    AccessUnit { key, config, pts_us: 0, data: data.to_vec() }
}

const SETS: [u8; 10] = [0, 0, 0, 1, 0x67, 1, 0, 0, 1, 0x68];
const OTHER_SETS: [u8; 10] = [0, 0, 0, 1, 0x67, 2, 0, 0, 1, 0x68];
const PICTURE: [u8; 5] = [0, 0, 1, 0x41, 1];

#[test]
fn nothing_decodes_after_a_gap_until_a_key_frame() {
    let mut intake = Intake::default();
    let (now, mut dropped) = (Instant::now(), 0);
    let mut admit = |unit: AccessUnit| {
        let ask = intake.admit(unit, now, &mut dropped);
        (ask, intake.jobs.len(), dropped)
    };
    // Before the sets there is nothing to ask for.
    assert_eq!(admit(unit(false, false, &PICTURE)), (false, 0, 0));
    assert_eq!(admit(unit(false, true, &SETS)), (false, 0, 0));
    assert_eq!(admit(unit(false, false, &PICTURE)), (true, 0, 1));
    assert_eq!(admit(unit(true, false, &PICTURE)), (false, 1, 1));
    assert_eq!(admit(unit(false, false, &PICTURE)), (false, 2, 1));
    // The same sets again change nothing; others need a key frame of their own.
    assert_eq!(admit(unit(false, true, &SETS)), (false, 2, 1));
    assert_eq!(admit(unit(false, false, &PICTURE)), (false, 3, 1));
    assert_eq!(admit(unit(false, true, &OTHER_SETS)), (false, 3, 1));
    // Asked for less than a second ago.
    assert_eq!(admit(unit(false, false, &PICTURE)), (false, 3, 2));
    assert_eq!(admit(unit(true, false, &PICTURE)), (false, 4, 2));
    assert!(!Arc::ptr_eq(&intake.jobs[0].sets, &intake.jobs[3].sets));
}

#[test]
fn a_decoder_that_falls_behind_starts_over_from_a_new_key_frame() {
    let mut intake = Intake::default();
    let (now, mut dropped) = (Instant::now(), 0);
    intake.admit(unit(true, true, &SETS), now, &mut dropped);
    let asked: Vec<bool> = (0..8).map(|_| intake.admit(unit(false, false, &PICTURE), now, &mut dropped)).collect();
    assert_eq!(asked, [false, false, false, false, false, false, true, false]);
    assert_eq!((intake.jobs.len(), dropped), (MAX_WAITING + 1, 2));
    intake.admit(unit(true, false, &PICTURE), now, &mut dropped);
    assert_eq!((intake.jobs.len(), dropped), (1, 9));
}

#[test]
fn after_an_error_the_next_key_frame_goes_on_or_is_asked_for() {
    let mut intake = Intake::default();
    let (now, mut dropped) = (Instant::now(), 0);
    intake.admit(unit(true, true, &SETS), now, &mut dropped);
    intake.jobs.clear();
    for key in [false, true, false] {
        intake.admit(unit(key, false, &PICTURE), now, &mut dropped);
    }
    assert!(!intake.failed(now, &mut dropped));
    assert_eq!((intake.jobs.len(), dropped), (2, 1));
    intake.jobs.remove(0);
    assert!(intake.failed(now, &mut dropped));
    assert!(intake.jobs.is_empty() && intake.waiting_for_key);
}

#[test]
fn out_of_sight_nothing_decodes_until_a_key_frame_back_in_sight() {
    let mut intake = Intake::default();
    let (start, mut dropped) = (Instant::now(), 0);
    let at = |ms| start + Duration::from_millis(ms);
    intake.admit(unit(true, true, &SETS), at(0), &mut dropped);
    // A short look away changes nothing.
    assert!(!intake.set_seen(false, at(0)));
    intake.admit(unit(false, false, &PICTURE), at(500), &mut dropped);
    assert!(!intake.set_seen(true, at(550)));
    assert_eq!(intake.jobs.len(), 2);
    // Told twice, it counts from the first time.
    intake.set_seen(false, at(1000));
    intake.set_seen(false, at(1500));
    for (key, ms) in [(false, 1600), (true, 1700), (false, 1800)] {
        assert!(!intake.admit(unit(key, false, &PICTURE), at(ms), &mut dropped), "nobody waits for a picture");
    }
    assert!(!intake.admit(unit(false, true, &OTHER_SETS), at(1900), &mut dropped));
    assert_eq!((intake.jobs.len(), dropped), (2, 0));
    assert!(intake.set_seen(true, at(2000)));
    assert!(!intake.set_seen(true, at(2010)));
    intake.admit(unit(false, false, &PICTURE), at(2020), &mut dropped);
    assert_eq!((intake.jobs.len(), dropped), (2, 1));
    intake.admit(unit(true, false, &PICTURE), at(2050), &mut dropped);
    assert_eq!(intake.jobs.len(), 3);
    assert!(!Arc::ptr_eq(&intake.jobs[0].sets, &intake.jobs[2].sets), "the sets that came meanwhile count");
}

#[test]
fn out_of_sight_it_goes_on_for_as_long_as_someone_watches() {
    let mut intake = Intake::default();
    let (start, mut dropped) = (Instant::now(), 0);
    let at = |ms| start + Duration::from_millis(ms);
    let to: PictureSink = Arc::new(|_: &Picture| {});
    intake.watcher = Some(Arc::downgrade(&to));
    intake.admit(unit(true, true, &SETS), at(0), &mut dropped);
    intake.set_seen(false, at(0));
    intake.admit(unit(false, false, &PICTURE), at(700), &mut dropped);
    assert_eq!((intake.jobs.len(), dropped), (2, 0));
    drop(to);
    intake.admit(unit(false, false, &PICTURE), at(800), &mut dropped);
    assert_eq!((intake.jobs.len(), dropped), (2, 0));
}

#[test]
fn a_new_stream_out_of_sight_rests_too() {
    let decoder = VideoDecoder::new(|_| {});
    decoder.set_seen(false);
    decoder.restart();
    assert!(decoder.shared.lock().intake.unseen.is_some());
}

struct Live {
    decoder: VideoDecoder,
    events: Receiver<VideoEvent>,
}

impl Live {
    fn new(kind: Kind) -> Self {
        let (sender, events) = channel();
        let decoder = VideoDecoder::with_first(kind, move |event| {
            let _ = sender.send(event);
        });
        Self { decoder, events }
    }

    /// Feeds units as the phone would, waiting for each to be dealt with. What happened, without the pictures.
    fn feed(&self, units: &[AccessUnit]) -> Vec<VideoEvent> {
        for unit in units {
            let flags = u8::from(unit.key) | u8::from(unit.config) << 1;
            pack(&unit.data, flags, unit.pts_us).iter().for_each(|chunk| self.decoder.chunk(chunk));
            // A read is done after the units before it only once none wait.
            while !self.decoder.shared.lock().intake.jobs.is_empty() {
                thread::sleep(Duration::from_millis(1));
            }
            self.picture(Some(2));
        }
        self.events.try_iter().filter(|event| !matches!(event, VideoEvent::Picture { .. })).collect()
    }

    fn picture(&self, max_long: Option<u32>) -> Option<Picture> {
        let (sender, picture) = channel();
        self.decoder.picture(max_long, move |picture| {
            let _ = sender.send(picture);
        });
        picture.recv().unwrap()
    }

    fn keep(&self, old: Option<KeptPicture>) -> Option<KeptPicture> {
        let (sender, kept) = channel();
        self.decoder.keep(old, move |picture| {
            let _ = sender.send(picture);
        });
        kept.recv().unwrap()
    }
}

#[test]
fn a_stream_shows_through_errors_and_changes_of_size() {
    let Some(folder) = Folder::new() else { return };
    let (tall, _) = folder.video("360x640", 20, 10, "baseline");
    let (wide, raw) = folder.video("640x360", 5, 10, "baseline");
    for kind in [Kind::System, Kind::BuiltIn] {
        let live = Live::new(kind);
        assert_eq!(live.picture(None), None);
        assert!(live.keep(None).is_none());
        assert_eq!(live.feed(&tall[..5]), [VideoEvent::Size { width: 360, height: 640 }]);
        // One picture broken on the way: the rest of its run is lost, the last good one stays up.
        let before = live.picture(None);
        let mut broken = tall[5].clone();
        broken.data[5..].fill(0xa5);
        assert_eq!(live.feed(&[broken]), [VideoEvent::NeedKeyFrame]);
        assert_eq!(live.feed(&tall[6..10]), []);
        if kind == Kind::System {
            assert!(live.picture(None) == before);
        }
        assert_eq!(live.feed(&tall[10..]), []);
        assert_eq!(live.decoder.stats().decoded, 15);
        // The phone turned.
        assert_eq!(live.feed(&wide), [VideoEvent::Size { width: 640, height: 360 }]);
        let stats = live.decoder.stats();
        assert_eq!((stats.decoded, stats.dropped, stats.skipped), (20, 5, 0));
        assert_eq!(live.decoder.shared.surface.last_error(), None);
        // The last picture's light at a few places, against what ffmpeg decoded.
        let picture = live.picture(None).unwrap();
        let last = &raw[4 * 640 * 360 * 3 / 2..];
        for (x, y) in [(5, 5), (320, 180), (600, 300), (100, 340)] {
            let [r, g, b] = [0, 1, 2].map(|i| f64::from(picture.rgba[(y * 640 + x) * 4 + i]));
            let luma = 16.0 + (0.299 * r + 0.587 * g + 0.114 * b) * 219.0 / 255.0;
            assert!((luma - f64::from(last[y * 640 + x])).abs() < 12.0, "{x},{y}: {luma} is not {}", last[y * 640 + x]);
        }
        let small = live.picture(Some(64)).unwrap();
        assert_eq!((small.width, small.height), (64, 36));
        let kept = live.keep(None).unwrap();
        // A new stream starts from nothing, with the old picture still up.
        live.decoder.restart();
        assert!(live.picture(None).as_ref() == Some(&picture));
        assert!(live.keep(None).unwrap().to_rgba().as_ref() == Some(&picture));
        assert_eq!(live.feed(&wide[1..3]), []);
        assert_eq!(live.feed(&tall[..2]), [VideoEvent::Size { width: 360, height: 640 }]);
        // What was kept is untouched by the pictures since, and its memory takes one of another size.
        assert!(!kept.is_dark());
        assert!(kept.to_rgba().as_ref() == Some(&picture));
        assert!(live.keep(Some(kept)).unwrap().to_rgba() == live.picture(None));
    }
}

#[test]
fn a_watcher_gets_what_is_on_screen_until_it_goes() {
    let Some(folder) = Folder::new() else { return };
    let (units, _) = folder.video("640x360", 3, 10, "baseline");
    let live = Live::new(Kind::BuiltIn);
    let (sender, given) = channel();
    let to: PictureSink = Arc::new(move |picture: &Picture| _ = sender.send(picture.clone()));
    live.decoder.watch(&to);
    // A new stream keeps its watcher.
    live.decoder.restart();
    live.feed(&units[..2]);
    let pictures: Vec<Picture> = given.try_iter().collect();
    assert_eq!(pictures.len(), 2);
    assert!(pictures.last() == live.picture(None).as_ref());
    drop(to);
    live.feed(&units[2..]);
    assert_eq!((given.try_iter().count(), live.decoder.stats().decoded), (0, 3));
}
