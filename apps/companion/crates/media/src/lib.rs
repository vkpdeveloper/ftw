//! The phone's screen, camera and sound, live, and recording them.
//!
//! [`VideoDecoder`] shows the phone's H.264 on a Rune surface, [`AudioPlayer`] plays its AAC, and a
//! [`Recorder`] given to both writes an MP4. Each works on a thread of its own and takes the
//! phone's stream chunks as they come, from any thread.

mod audio;
mod decode;
mod picture;
mod record;
mod sps;
#[cfg(test)]
mod testing;
mod unit;
mod video;

pub use audio::AudioPlayer;
pub use decode::KeptPicture;
pub use picture::{Picture, Turn};
pub use record::{Recorder, SoundFormat};
pub use unit::{AccessUnit, ByteSink};
pub use video::{PictureSink, VideoDecoder, VideoEvent, VideoStats};
