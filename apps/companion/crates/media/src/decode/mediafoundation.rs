//! Media Foundation's H.264 decoder, which every Windows but the N editions has.

use std::mem::ManuallyDrop;

use windows::Win32::Media::MediaFoundation::*;
use windows::Win32::System::Com::{CLSCTX_INPROC_SERVER, COINIT_MULTITHREADED, CoCreateInstance, CoInitializeEx};
use windows::core::Result as Com;

use super::Decoder;
use crate::picture::{Chroma, View};
use crate::sps::Sps;

pub(crate) struct MediaFoundation {
    decoder: IMFTransform,
    sps: Sps,
    layout: Option<Layout>,
    shown: Option<Shown>,
}

/// How the decoder lays out its pictures: whole macroblocks, so often larger than what is shown.
#[derive(Clone, Copy)]
struct Layout {
    stride: usize,
    rows: usize,
}

struct Shown {
    data: Vec<u8>,
    layout: Layout,
    width: usize,
    height: usize,
}

impl MediaFoundation {
    pub fn open(sps: Sps) -> Result<Self, String> {
        Self::create(sps).map_err(|e| e.to_string())
    }

    fn create(sps: Sps) -> Com<Self> {
        // SAFETY: documented calls in their documented order, on the one thread that decodes. COM and
        // Media Foundation count their starts; the process keeps both.
        unsafe {
            // Already started some other way is fine too.
            let _ = CoInitializeEx(None, COINIT_MULTITHREADED);
            MFStartup(MF_VERSION, MFSTARTUP_LITE)?;
            let decoder: IMFTransform = CoCreateInstance(&CLSID_MSH264DecoderMFT, None, CLSCTX_INPROC_SERVER)?;
            // Each picture as soon as its unit is in, not after the next ones.
            decoder.GetAttributes()?.SetUINT32(&MF_LOW_LATENCY, 1)?;
            let input = MFCreateMediaType()?;
            input.SetGUID(&MF_MT_MAJOR_TYPE, &MFMediaType_Video)?;
            input.SetGUID(&MF_MT_SUBTYPE, &MFVideoFormat_H264)?;
            input.SetUINT64(&MF_MT_FRAME_SIZE, u64::from(sps.width) << 32 | u64::from(sps.height))?;
            decoder.SetInputType(0, &input, 0)?;
            let mut this = Self { decoder, sps, layout: None, shown: None };
            this.choose_output()?;
            this.decoder.ProcessMessage(MFT_MESSAGE_NOTIFY_BEGIN_STREAMING, 0)?;
            Ok(this)
        }
    }

    /// Takes the decoder's NV12 output, now and whenever the stream's size changes.
    fn choose_output(&mut self) -> Com<()> {
        for i in 0.. {
            // SAFETY: a live decoder; past the last type this is an error, which ends the loop.
            unsafe {
                let output = self.decoder.GetOutputAvailableType(0, i)?;
                if output.GetGUID(&MF_MT_SUBTYPE)? != MFVideoFormat_NV12 {
                    continue;
                }
                self.decoder.SetOutputType(0, &output, 0)?;
                let size = output.GetUINT64(&MF_MT_FRAME_SIZE)?;
                let stride = output.GetUINT32(&MF_MT_DEFAULT_STRIDE).unwrap_or((size >> 32) as u32);
                self.layout = Some(Layout { stride: stride as usize, rows: size as u32 as usize });
                return Ok(());
            }
        }
        Ok(())
    }

    fn feed(&mut self, unit: &[u8]) -> Com<bool> {
        // SAFETY: the buffer is as long as the unit, and unlocked before the decoder gets it.
        unsafe {
            let buffer = MFCreateMemoryBuffer(unit.len() as u32)?;
            let mut data = std::ptr::null_mut();
            buffer.Lock(&mut data, None, None)?;
            std::ptr::copy_nonoverlapping(unit.as_ptr(), data, unit.len());
            buffer.Unlock()?;
            buffer.SetCurrentLength(unit.len() as u32)?;
            let sample = MFCreateSample()?;
            sample.AddBuffer(&buffer)?;
            self.decoder.ProcessInput(0, &sample, 0)?;
        }
        let mut new = false;
        loop {
            match self.take() {
                Ok(()) => new = true,
                Err(e) if e.code() == MF_E_TRANSFORM_NEED_MORE_INPUT => return Ok(new),
                Err(e) if e.code() == MF_E_TRANSFORM_STREAM_CHANGE => self.choose_output()?,
                Err(e) => return Err(e),
            }
        }
    }

    /// Takes one picture out of the decoder.
    fn take(&mut self) -> Com<()> {
        // SAFETY: the sample is ours unless the decoder brings its own, and is taken back out of the
        // struct whatever the result. The buffer is locked while its bytes are copied.
        unsafe {
            let info = self.decoder.GetOutputStreamInfo(0)?;
            let own = if info.dwFlags & MFT_OUTPUT_STREAM_PROVIDES_SAMPLES.0 as u32 == 0 {
                let sample = MFCreateSample()?;
                sample.AddBuffer(&MFCreateMemoryBuffer(info.cbSize)?)?;
                Some(sample)
            } else {
                None
            };
            let mut output = MFT_OUTPUT_DATA_BUFFER { pSample: ManuallyDrop::new(own), ..Default::default() };
            let mut status = 0;
            let result = self.decoder.ProcessOutput(0, std::slice::from_mut(&mut output), &mut status);
            let sample = ManuallyDrop::take(&mut output.pSample);
            drop(ManuallyDrop::take(&mut output.pEvents));
            result?;
            let (Some(sample), Some(layout)) = (sample, self.layout) else { return Ok(()) };
            let buffer = sample.ConvertToContiguousBuffer()?;
            let (mut data, mut len) = (std::ptr::null_mut(), 0);
            buffer.Lock(&mut data, None, Some(&mut len))?;
            let mut copy = self.shown.take().map(|shown| shown.data).unwrap_or_default();
            copy.clear();
            copy.extend_from_slice(std::slice::from_raw_parts(data, len as usize));
            buffer.Unlock()?;
            let width = (self.sps.width as usize).min(layout.stride) & !1;
            let height = (self.sps.height as usize).min(layout.rows) & !1;
            if copy.len() >= layout.stride * layout.rows * 3 / 2 {
                self.shown = Some(Shown { data: copy, layout, width, height });
            }
            Ok(())
        }
    }
}

impl Decoder for MediaFoundation {
    fn name(&self) -> &'static str {
        "Media Foundation"
    }

    fn decode(&mut self, unit: &[u8]) -> Result<bool, String> {
        self.feed(unit).map_err(|e| e.to_string())
    }

    fn look(&self, look: &mut dyn FnMut(&View)) {
        let Some(shown) = &self.shown else { return };
        let (y, uv) = shown.data.split_at(shown.layout.stride * shown.layout.rows);
        let chroma = Chroma::Interleaved { uv, stride: shown.layout.stride };
        look(&View { width: shown.width, height: shown.height, y, y_stride: shown.layout.stride, chroma, color: self.sps.color });
    }
}
