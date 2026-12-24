use std::sync::mpsc;

use super::*;
use crate::decode::{self, Kind};
use crate::sps;
use crate::testing::Folder;
use crate::unit::parameter_sets;

#[test]
fn the_phones_times_set_the_pace_until_they_start_over() {
    let start = Instant::now();
    let mut clock = Clock { start, offset: None };
    let mut at = |pts, ms| clock.at(pts, start + Duration::from_millis(ms));
    assert_eq!(at(Some(5_000_000), 100), 100_000);
    // Late on the way here, on time in the recording.
    assert_eq!(at(Some(5_016_000), 180), 116_000);
    assert_eq!(at(None, 200), 200_000);
    // The phone's clock started over.
    assert_eq!(at(Some(10_000), 300), 300_000);
    assert_eq!(at(Some(26_000), 310), 316_000);
}

#[test]
fn a_silent_frame_is_one() {
    for (channels, config) in [(1, [0x11, 0x88]), (2, [0x11, 0x90])] {
        let mut decoder = rune_audio::AacDecoder::from_asc(&config).unwrap();
        let mut out = Vec::new();
        assert_eq!(decoder.decode_frame(silent_frame(channels), &mut out), Ok(1024));
        assert!(out.len() == 1024 * usize::from(channels) && out.iter().all(|&s| s == 0.0));
    }
}

/// Collects a recording's parts.
struct Tape {
    recorder: Recorder,
    parts: mpsc::Receiver<Vec<u8>>,
}

impl Tape {
    fn new(sound: Option<SoundFormat>) -> Self {
        let (sender, parts) = mpsc::channel();
        Self { recorder: Recorder::start(sound, move |part| sender.send(part).is_ok(), || {}), parts }
    }

    fn stop(self) -> Vec<Vec<u8>> {
        let (sender, done) = mpsc::channel();
        self.recorder.stop(move |whole| {
            let _ = sender.send(whole);
        });
        assert_eq!(done.recv(), Ok(true));
        self.parts.try_iter().collect()
    }
}

/// Plays a stream to a recording at its own pace, with sound beside it.
fn play(recorder: &Recorder, units: &[AccessUnit], turn: Turn, from_us: &mut u64, sound: &mut std::slice::Iter<AccessUnit>) {
    let sets: Arc<[u8]> = parameter_sets(&units[0].data).into();
    let mut decoder = decode::open(Kind::BuiltIn, &sets, sps::read(&sets).unwrap()).unwrap();
    for unit in units {
        thread::sleep(Duration::from_micros(16_667));
        let mut unit = unit.clone();
        unit.pts_us = *from_us;
        *from_us += 16_667;
        assert_eq!(decoder.decode(&unit.data), Ok(true));
        recorder.picture(Some(&unit), &sets, turn, &*decoder);
        while let Some(frame) = sound.as_slice().first()
            && frame.pts_us <= *from_us
        {
            recorder.sound(frame);
            sound.next();
        }
    }
}

fn text(bytes: Vec<u8>) -> Vec<String> {
    String::from_utf8(bytes).unwrap().split_whitespace().map(String::from).collect()
}

#[test]
fn a_phone_that_turns_is_recorded_whole_in_one_size() {
    let Some(folder) = Folder::new() else { return };
    let (tall, raw) = folder.video("360x640", 60, 20, "high");
    let (wide, _) = folder.video("640x360", 30, 30, "baseline");
    let sound = folder.sound(3.0);
    let format = SoundFormat { config: sound[0].data.clone(), rate: 48000, channels: 2 };
    let tape = Tape::new(Some(format));
    // The phone skips a second of silence, half a second in.
    let sound: Vec<AccessUnit> = sound[1..].iter().filter(|unit| !(500_000..1_500_000).contains(&unit.pts_us)).cloned().collect();
    let (mut time, mut frames) = (0, sound.iter());
    play(&tape.recorder, &tall, Turn::None, &mut time, &mut frames);
    play(&tape.recorder, &wide, Turn::None, &mut time, &mut frames);
    play(&tape.recorder, &tall, Turn::None, &mut time, &mut frames);
    assert!(tape.recorder.healthy());
    let parts = tape.stop();
    folder.write("whole.mp4", &parts.concat());
    let probe = text(
        folder.run("ffprobe", "-count_frames -show_entries stream=codec_name,width,height,nb_read_frames -of default=nk=1:nw=1 whole.mp4"),
    );
    let count: u32 = probe[3].parse().unwrap();
    assert_eq!((&probe[..3], &probe[4]), (&["h264", "360", "640"].map(String::from)[..], &"aac".to_string()));
    // Encoding may leave a few out on a busy computer; copying never does.
    assert!((135..=150).contains(&count), "{count} pictures");
    let duration: f64 = text(folder.run("ffprobe", "-show_entries format=duration -of default=nk=1:nw=1 whole.mp4"))[0].parse().unwrap();
    assert!((2.4..4.0).contains(&duration), "{duration} s");

    // Every picture decodes, in the one size. Copied ones are exact.
    let len = 360 * 640 * 3 / 2;
    let out = folder.run("ffmpeg", "-i whole.mp4 -map 0:v -fps_mode passthrough -f rawvideo -pix_fmt yuv420p -");
    let pictures: Vec<&[u8]> = out.chunks(len).collect();
    assert_eq!(pictures.len(), count as usize);
    assert!(*pictures.last().unwrap() == raw.chunks(len).last().unwrap(), "the last picture is the phone's");
    let exact = pictures.iter().filter(|picture| raw.chunks(len).any(|own| own == **picture)).count();
    assert!(exact >= 100, "{exact} copied");
    // The turned phone sits in the middle, dark above and below.
    let barred = pictures.iter().filter(|picture| picture[..360 * 200].iter().all(|&y| y < 24)).count();
    assert!((15..=30).contains(&barred), "{barred} with bars");

    // The sound is as long as the picture, with the silence where it was.
    let pcm = folder.run("ffmpeg", "-i whole.mp4 -map 0:a -f s16le -ac 1 -");
    let loud = |from: f64| {
        let at = (from * 48000.0) as usize * 2;
        pcm[at..at + 9600].as_chunks::<2>().0.iter().map(|s| i16::from_le_bytes(*s).unsigned_abs()).max().unwrap() > 1000
    };
    assert_eq!([0.2, 0.8, 1.2, 1.8, 2.2].map(loud), [true, false, false, true, true]);

    // Cut short, what was written still plays.
    folder.write("cut.mp4", &parts[..parts.len() - 1].concat());
    let cut: u32 =
        text(folder.run("ffprobe", "-select_streams v -count_frames -show_entries stream=nb_read_frames -of default=nk=1:nw=1 cut.mp4"))[0]
            .parse()
            .unwrap();
    assert!(cut > 60, "{cut} pictures");
}

#[test]
fn a_turned_window_records_upright() {
    let Some(folder) = Folder::new() else { return };
    let (units, _) = folder.video("360x640", 12, 4, "baseline");
    for (turn, size, rotation) in [(Turn::Right, 640 * 360, "-90"), (Turn::Half, 360 * 640, "-180"), (Turn::Left, 640 * 360, "90")] {
        let tape = Tape::new(None);
        play(&tape.recorder, &units, turn, &mut 0, &mut [].iter());
        folder.write("turned.mp4", &tape.stop().concat());
        let side = text(folder.run("ffprobe", "-show_entries stream_side_data=rotation -of default=nk=1:nw=1 turned.mp4"));
        assert_eq!(side, [rotation]);
        let out = folder.run("ffmpeg", "-i turned.mp4 -frames:v 1 -f rawvideo -pix_fmt gray -");
        assert_eq!(out.len(), size);
    }
}

#[test]
fn a_part_that_can_not_be_written_ends_it_once() {
    let Some(folder) = Folder::new() else { return };
    let (units, _) = folder.video("360x640", 10, 4, "baseline");
    let (sender, failures) = mpsc::channel();
    let recorder = Recorder::start(
        None,
        |_| false,
        move || {
            let _ = sender.send(());
        },
    );
    play(&recorder, &units, Turn::None, &mut 0, &mut [].iter());
    assert_eq!(failures.recv(), Ok(()));
    assert!(!recorder.healthy());
    let (sender, done) = mpsc::channel();
    recorder.stop(move |whole| {
        let _ = sender.send(whole);
    });
    assert_eq!(done.recv(), Ok(false));
}
