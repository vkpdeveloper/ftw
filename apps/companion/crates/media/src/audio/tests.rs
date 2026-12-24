use super::*;
use crate::testing::Folder;

fn player(on_broken: impl FnOnce() + Send + 'static) -> Player {
    let (sender, _) = channel();
    let shared = Arc::new(Shared {
        intake: Mutex::new(Some((Assembler::default(), sender))),
        waiting: AtomicUsize::new(0),
        level: Mutex::new(Level { level: 1.0, muted: false }),
        gain: Arc::new(AtomicU32::new(1.0f32.to_bits())),
        format: Mutex::default(),
    });
    Player {
        shared,
        open: AudioOutput::open_silent,
        on_broken: Some(Box::new(on_broken)),
        speaker: None,
        failed_at: None,
        decoder: None,
        timing: SoundTiming::default(),
        heard: false,
        recorder: None,
    }
}

#[test]
fn the_config_reads_back_as_written() {
    assert_eq!(aac_config(48000, 2), Some(vec![0x11, 0x90]));
    assert_eq!(aac_config(44100, 1), Some(vec![0x12, 0x08]));
    assert_eq!(aac_config(47000, 2), None);
    assert_eq!(aac_config(48000, 0), None);
    for rate in [8000, 16000, 22050, 32000, 44100, 48000, 96000] {
        for channels in [1, 2] {
            let parsed = AudioSpecificConfig::parse(&aac_config(rate, channels).unwrap()).unwrap();
            assert_eq!((parsed.object_type, parsed.sample_rate, parsed.channels), (2, rate, channels as u8));
        }
    }
}

#[test]
fn frames_are_placed_back_to_back_and_sound_like_what_was_sent() {
    let Some(folder) = Folder::new() else { return };
    let mut player = player(|| panic!("it plays"));
    for unit in &folder.sound(0.12)[..6] {
        player.unit(unit, 0);
    }
    let speaker = player.speaker.as_ref().unwrap();
    assert_eq!((speaker.rate, speaker.channels), (48000, 2));
    let timeline = lock(&speaker.timeline);
    let starts: Vec<u64> = timeline.blocks.iter().map(|(at, _)| *at).collect();
    assert_eq!(starts.len(), 5);
    assert!(starts.windows(2).all(|pair| pair[1] - pair[0] == 1024), "{starts:?}");
    // 440 Hz crosses zero 880 times a second: about 19 times in a block.
    let (_, block) = &timeline.blocks[3];
    let left: Vec<f32> = block.iter().step_by(2).copied().collect();
    let crossings = left.windows(2).filter(|pair| (pair[0] < 0.0) != (pair[1] < 0.0)).count();
    assert!((18..=20).contains(&crossings), "{crossings}");
}

#[test]
fn sound_that_never_decodes_is_said_once() {
    let said = Arc::new(AtomicUsize::new(0));
    let ours = said.clone();
    let mut player = player(move || {
        let _ = ours.fetch_add(1, Ordering::Relaxed);
    });
    player.unit(&AccessUnit { key: false, config: true, pts_us: 0, data: vec![0x11, 0x90] }, 0);
    for pts_us in [0, 21_333, 42_666] {
        player.unit(&AccessUnit { key: false, config: false, pts_us, data: vec![0xff; 40] }, 0);
    }
    assert_eq!(said.load(Ordering::Relaxed), 1);
}

#[test]
fn a_muted_player_is_silent_and_keeps_its_level() {
    let player = AudioPlayer::with_output(AudioOutput::open_silent, || {});
    let gain = || f32::from_bits(player.shared.gain.load(Ordering::Relaxed));
    player.set_level(0.4);
    player.set_muted(true);
    assert_eq!(gain(), 0.0);
    player.set_level(7.0);
    assert_eq!(gain(), 0.0);
    player.set_muted(false);
    assert_eq!(gain(), 1.0);
}

#[test]
fn blocks_play_where_they_were_placed_whatever_the_output_asks_for() {
    let block = |at, value: f32| (at, vec![value; 8]);
    let mut timeline = Timeline { blocks: VecDeque::from([block(2, 0.5), block(6, 0.25)]), now: 0, gain: 1.0 };
    let mut render = |start, frames| {
        let mut out = vec![9.0; frames * 2];
        assert_eq!(timeline.render(&mut out, 2, start, 1.0, 1.0), frames);
        out.into_iter().step_by(2).collect::<Vec<_>>()
    };
    assert_eq!(render(0, 4), [0.0, 0.0, 0.5, 0.5]);
    // The output took only three of them and asks again from there.
    assert_eq!(render(3, 5), [0.5, 0.5, 0.5, 0.25, 0.25]);
    assert_eq!(render(8, 4), [0.25, 0.25, 0.0, 0.0]);
    assert_eq!((timeline.now, timeline.blocks.len()), (12, 1));
}

#[test]
fn the_output_sleeps_when_quiet_and_wakes_with_sound() {
    let Some(folder) = Folder::new() else { return };
    let sound = folder.sound(0.1);
    let mut player = player(|| {});
    player.unit(&sound[0], 0);
    player.unit(&sound[1], 0);
    let timeline = player.speaker.as_ref().unwrap().timeline.clone();
    let runs = || {
        let before = lock(&timeline).now;
        thread::sleep(Duration::from_millis(200));
        lock(&timeline).now > before
    };
    let shared = player.shared.clone();
    let (sender, messages) = channel();
    let thread = thread::spawn(move || player.run(&messages));
    assert!(runs());
    thread::sleep(Duration::from_millis(2500));
    assert!(!runs());
    shared.waiting.fetch_add(1, Ordering::Relaxed);
    sender.send(Message::Unit(sound[2].clone())).unwrap();
    assert!(runs());
    sender.send(Message::Close).unwrap();
    thread.join().unwrap();
}
