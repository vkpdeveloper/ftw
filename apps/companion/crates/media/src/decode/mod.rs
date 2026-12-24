//! The H.264 decoders: the system's own first, and one built in that every computer has.

#[cfg(target_os = "linux")]
mod avcodec;
#[cfg(windows)]
mod mediafoundation;
mod openh264;
#[cfg(target_os = "macos")]
mod videotoolbox;

use crate::picture::{Nv12, View};
use crate::sps::Sps;

/// Decodes one stream, on one thread.
pub(crate) trait Decoder {
    fn name(&self) -> &'static str;

    /// Takes one access unit (Annex B), at once. True when it made a picture, which is then the one
    /// [`Decoder::look`] shows. After an error the stream can only go on from a key frame.
    fn decode(&mut self, unit: &[u8]) -> Result<bool, String>;

    /// Shows the last picture, where the decoder keeps it.
    fn look(&self, look: &mut dyn FnMut(&View));

    /// The last picture as a buffer the graphics card can read as it is.
    #[cfg(target_os = "macos")]
    fn pixel_buffer(&self) -> Option<rune::native_surface::macos::PixelBuffer> {
        None
    }

    fn copy(&self) -> Option<Nv12> {
        let mut out = None;
        self.look(&mut |view| out = Some(view.to_nv12()));
        out
    }
}

/// Which decoder a stream gets. The built-in one is slower, so it is for when the system's can't.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum Kind {
    System,
    BuiltIn,
}

pub(crate) fn open(kind: Kind, sets: &[u8], sps: Sps) -> Result<Box<dyn Decoder>, String> {
    match kind {
        Kind::System => system(sets, sps),
        Kind::BuiltIn => Ok(Box::new(openh264::BuiltIn::open(sps)?)),
    }
}

#[cfg(target_os = "linux")]
fn system(_sets: &[u8], sps: Sps) -> Result<Box<dyn Decoder>, String> {
    Ok(Box::new(avcodec::Libavcodec::open(sps)?))
}

#[cfg(target_os = "macos")]
fn system(sets: &[u8], sps: Sps) -> Result<Box<dyn Decoder>, String> {
    Ok(Box::new(videotoolbox::VideoToolbox::open(sets, sps)?))
}

#[cfg(windows)]
fn system(_sets: &[u8], sps: Sps) -> Result<Box<dyn Decoder>, String> {
    Ok(Box::new(mediafoundation::MediaFoundation::open(sps)?))
}

#[cfg(not(any(target_os = "linux", target_os = "macos", windows)))]
fn system(_sets: &[u8], _sps: Sps) -> Result<Box<dyn Decoder>, String> {
    Err("no system decoder".into())
}

#[cfg(test)]
mod tests;
