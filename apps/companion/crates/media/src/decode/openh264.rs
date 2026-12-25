//! OpenH264, built into the app from source: slower than the system's decoder, and always there.

use openh264::OpenH264API;
use openh264::decoder::{Decoder as Engine, DecoderConfig};
use openh264::formats::YUVSource;

use super::Decoder;
use crate::picture::{Chroma, Color, View};
use crate::sps::Sps;

pub(crate) struct BuiltIn {
    engine: Engine,
    color: Color,
    shown: Option<Shown>,
}

/// Where the engine keeps its last picture, until the next decode.
struct Shown {
    width: usize,
    height: usize,
    strides: (usize, usize),
    planes: [(*const u8, usize); 3],
}

impl BuiltIn {
    pub fn open(sps: Sps) -> Result<Self, String> {
        let engine = Engine::with_api_config(OpenH264API::from_source(), DecoderConfig::new()).map_err(|e| e.to_string())?;
        Ok(Self { engine, color: sps.color, shown: None })
    }
}

impl Decoder for BuiltIn {
    fn name(&self) -> &'static str {
        "OpenH264"
    }

    fn decode(&mut self, unit: &[u8]) -> Result<bool, String> {
        // The engine may write over the last picture from here on.
        self.shown = None;
        let Some(yuv) = self.engine.decode(unit).map_err(|e| e.to_string())? else { return Ok(false) };
        let (width, height) = yuv.dimensions();
        let (y_stride, stride, _) = yuv.strides();
        self.shown = Some(Shown {
            width: width & !1,
            height: height & !1,
            strides: (y_stride, stride),
            planes: [yuv.y(), yuv.u(), yuv.v()].map(|plane| (plane.as_ptr(), plane.len())),
        });
        Ok(true)
    }

    fn look(&self, look: &mut dyn FnMut(&View)) {
        let Some(shown) = &self.shown else { return };
        // SAFETY: the planes are the engine's own memory, which it leaves alone until the next
        // decode or its end. Both need `&mut self`, and decode forgets them first.
        let [y, u, v] = shown.planes.map(|(data, len)| unsafe { std::slice::from_raw_parts(data, len) });
        let (y_stride, stride) = shown.strides;
        let chroma = Chroma::Planar { u, v, stride };
        look(&View { width: shown.width, height: shown.height, y, y_stride, chroma, color: self.color });
    }
}
