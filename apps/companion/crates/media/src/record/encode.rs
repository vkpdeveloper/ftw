//! Encodes the pictures of a recording that can't be copied as the phone sent them.

use openh264::encoder::{
    BitRate, Complexity, Encoder, EncoderConfig, FrameRate, FrameType, MatrixCoefficients, RateControlMode, TransferCharacteristics,
    VuiConfig,
};
use openh264::formats::YUVSource;
use openh264::{OpenH264API, Timestamp};
use rune::native_surface::Matrix;

use crate::picture::{Color, Nv12, Planar, Turn};

/// Enough for a sharp phone screen, text and all, at a size that stays easy to share.
const BITRATE: u32 = 8_000_000;
/// The most frames a second a recording takes; the phone sends fewer when little moves.
const FPS: f32 = 60.0;

pub(crate) struct PictureEncoder {
    encoder: Encoder,
    width: usize,
    height: usize,
}

impl YUVSource for Planar {
    fn dimensions(&self) -> (usize, usize) {
        (self.width, self.height)
    }

    fn strides(&self) -> (usize, usize, usize) {
        (self.width, self.width / 2, self.width / 2)
    }

    fn y(&self) -> &[u8] {
        &self.planes[0]
    }

    fn u(&self) -> &[u8] {
        &self.planes[1]
    }

    fn v(&self) -> &[u8] {
        &self.planes[2]
    }
}

impl PictureEncoder {
    /// Every picture it makes is `width` by `height`.
    pub fn open(width: usize, height: usize, color: Color) -> Result<Self, String> {
        let vui = match color.matrix {
            Matrix::Bt601 => VuiConfig::bt601(),
            Matrix::Bt709 => VuiConfig::bt709(),
            Matrix::Bt2020 => VuiConfig::bt2020()
                .transfer_characteristics(TransferCharacteristics::Bt2020_10)
                .matrix_coefficients(MatrixCoefficients::Bt2020Ncl),
        };
        let config = EncoderConfig::new()
            .bitrate(BitRate::from_bps(BITRATE))
            .max_frame_rate(FrameRate::from_hz(FPS))
            .rate_control_mode(RateControlMode::Bitrate)
            .skip_frames(false)
            .complexity(Complexity::Low)
            .vui(vui.full_range(color.full_range));
        let encoder = Encoder::with_api_config(OpenH264API::from_source(), config).map_err(|e| e.to_string())?;
        Ok(Self { encoder, width, height })
    }

    /// The picture turned and fitted inside the frame, as Annex B, and whether it is a key frame.
    pub fn encode(&mut self, picture: &Nv12, turn: Turn, key: bool, at_us: u64) -> Result<(Vec<u8>, bool), String> {
        let fitted = Planar::fitted(&picture.view(), turn, self.width, self.height);
        if key {
            self.encoder.force_intra_frame();
        }
        let encoded = self.encoder.encode_at(&fitted, Timestamp::from_millis(at_us / 1000)).map_err(|e| e.to_string())?;
        Ok((encoded.to_vec(), encoded.frame_type() == FrameType::IDR))
    }
}
