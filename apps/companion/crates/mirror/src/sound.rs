//! The phone's sound: asked for when it is wanted, played at the level chosen.

use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};

use calm_logic_mirror::audio::{AudioState, MUTE_UNSUPPORTED, next_sound_ask};
use calm_media::AudioPlayer;
use calm_types::WindowKind;
use calm_types::action::ByteSink;
use calm_types::protocol::{Feature, PhoneMuteState};
use calm_types::requests::ScreenAudioSet;
use calm_ui::Ui;
use rune::Tx;

use crate::acts;
use crate::state::Mirror;

const CANT_PLAY: &str = "This computer can't play the phone's audio.";

#[derive(Default)]
pub struct Sound {
    pub player: Option<Arc<AudioPlayer>>,
    /// Chunks are let through only while the sound is wanted here.
    wanted: Arc<AtomicBool>,
    /// This computer can't play it at all.
    broken: bool,
    asked: Option<ScreenAudioSet>,
    /// What the phone said about going quiet, while its sound plays.
    pub mute: Option<PhoneMuteState>,
}

/// The window's player, and where the phone's sound goes to reach it.
pub fn sink(ui: &mut Ui) -> ByteSink {
    let (later, visit) = (ui.later(), ui.page::<Mirror>().visit);
    let player = Arc::new(AudioPlayer::new(move || {
        later(Box::new(move |ui, tx| {
            let page = ui.page_mut::<Mirror>();
            if page.visit == visit {
                page.sound.broken = true;
                sync(ui);
                acts::say_once(ui, tx, CANT_PLAY);
            }
        }));
    }));
    let sound = &mut ui.page_mut::<Mirror>().sound;
    let (play, wanted) = (player.sink(), sound.wanted.clone());
    sound.player = Some(player);
    Arc::new(move |chunk| {
        if wanted.load(Ordering::Relaxed) {
            play(chunk);
        }
    })
}

/// Asks for the sound once the saved choices are read, so a sound turned off never starts.
pub fn sync(ui: &mut Ui) {
    let (offered, can_mute) = (ui.has(Feature::MirrorAudio), ui.has(Feature::MirrorAudioMute));
    let page = ui.page_mut::<Mirror>();
    let (live, prefs, sound) = (page.live(), &page.prefs, &mut page.sound);
    let on = prefs.sound && !sound.broken;
    sound.wanted.store(on, Ordering::Relaxed);
    if let Some(player) = &sound.player {
        player.set_level(prefs.sound_level as f32);
    }
    if !live {
        sound.asked = None;
        return;
    }
    if !offered || !page.prefs_read {
        return;
    }
    let Some(ask) = next_sound_ask(sound.asked.as_ref(), on, can_mute.then_some(prefs.mute_phone)) else { return };
    sound.asked = Some(ask.clone());
    // What comes of it is told by the phone's own event.
    ui.request_from(WindowKind::Mirror, ask, None, |_, _, _| {});
}

/// The phone starts or ends its sound.
pub fn state(ui: &mut Ui, tx: &mut Tx, on: bool, reason: Option<&str>, rate: Option<u32>, channels: Option<u32>) {
    let page = ui.page_mut::<Mirror>();
    if on {
        if let Some(player) = &page.sound.player {
            player.start(rate.unwrap_or(48_000), channels.unwrap_or(2) as u16);
        }
        return;
    }
    ended(ui);
    let said = AudioState { on, reason: reason.map(str::to_owned), ..AudioState::default() };
    if let Some(note) = said.note().filter(|_| ui.page::<Mirror>().prefs.sound) {
        acts::say_once(ui, tx, note);
    }
}

/// What is queued plays out; nothing more comes.
pub fn ended(ui: &mut Ui) {
    let sound = &mut ui.page_mut::<Mirror>().sound;
    if let Some(player) = &sound.player {
        player.reset();
    }
    sound.mute = None;
}

pub fn mute(ui: &mut Ui, tx: &mut Tx, mute: PhoneMuteState) {
    let page = ui.page_mut::<Mirror>();
    page.sound.mute = Some(mute);
    if mute == PhoneMuteState::Unsupported && page.prefs.sound && page.prefs.mute_phone {
        acts::say_once(ui, tx, MUTE_UNSUPPORTED);
    }
}
