//! The H.264 decoders: the system's own first, and one built in that every computer has.

#[cfg(target_os = "linux")]
mod avcodec;
#[cfg(windows)]
mod mediafoundation;
mod openh264;
#[cfg(target_os = "macos")]
mod videotoolbox;

use crate::picture::{Nv12, Picture, View};
use crate::sps::Sps;

/// Decodes one stream, on one thread.
pub(crate) trait Decoder {
    fn name(&self) -> &'static str;

    /// Takes one access unit (Annex B), at once. True when it made a picture, which is then the one
    /// [`Decoder::look`] shows. After an error the stream can only go on from a key frame.
    fn decode(&mut self, unit: &[u8]) -> Result<bool, String>;

    /// Shows the last picture, where the decoder keeps it.
    fn look(&self, look: &mut dyn FnMut(&View));

    /// The last picture's width and height.
    fn size(&self) -> Option<(u32, u32)> {
        let mut size = None;
        self.look(&mut |view| size = Some((view.width as u32, view.height as u32)));
        size
    }

    /// The last picture without a copy, for after the next decode.
    #[cfg(target_os = "macos")]
    fn kept(&self) -> Option<KeptPicture> {
        None
    }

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

/// A whole picture as its decoder made it, for pixels that may never be wanted: on a Mac the decoder's own buffer,
/// elsewhere a copy.
pub struct KeptPicture(Kept);

enum Kept {
    Copy(Nv12),
    #[cfg(target_os = "macos")]
    Buffer(videotoolbox::KeptBuffer),
}

impl KeptPicture {
    pub(crate) fn copy(view: &View, planes: [Vec<u8>; 2]) -> Self {
        Self(Kept::Copy(view.to_nv12_in(planes)))
    }

    /// The memory of a copy, for the next one.
    pub(crate) fn into_planes(self) -> [Vec<u8>; 2] {
        match self.0 {
            Kept::Copy(picture) => picture.planes,
            #[cfg(target_os = "macos")]
            Kept::Buffer(_) => Default::default(),
        }
    }

    fn look(&self, look: &mut dyn FnMut(&View)) {
        match &self.0 {
            Kept::Copy(picture) => look(&picture.view()),
            #[cfg(target_os = "macos")]
            Kept::Buffer(buffer) => buffer.look(look),
        }
    }

    /// Whether it looks near black wherever it is sampled. One that can't be read counts as dark.
    pub fn is_dark(&self) -> bool {
        let mut dark = true;
        self.look(&mut |view| dark = view.is_dark());
        dark
    }

    /// Its pixels, or `None` when it can't be read.
    pub fn to_rgba(&self) -> Option<Picture> {
        let mut picture = None;
        self.look(&mut |view| picture = Some(view.to_rgba(None)));
        picture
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
