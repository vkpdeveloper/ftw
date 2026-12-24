//! The system's libavcodec (FFmpeg), found when the app runs. Nothing is needed to build or to
//! start: a computer without it, or with one built without H.264, uses the built-in decoder.
//!
//! Only the parts of its interface that stay the same between versions are used: functions,
//! options by name, and the first fields of a packet and a frame.

use std::ffi::{CStr, c_char, c_int, c_void};
use std::ptr::{null, null_mut};
use std::sync::OnceLock;

use libloading::{Library, Symbol};

use super::Decoder;
use crate::picture::{Chroma, Color, View};
use crate::sps::Sps;

/// FFmpeg 5 to 8, newest first, each with the libavutil it comes with.
const VERSIONS: [(u32, u32); 4] = [(62, 60), (61, 59), (60, 58), (59, 57)];

const AV_LOG_QUIET: c_int = -8;
const EAGAIN: c_int = -11;
const YUV420P: c_int = 0;
/// The same with full range numbers.
const YUVJ420P: c_int = 12;

/// The start of `AVPacket`.
#[repr(C)]
struct Packet {
    buf: *mut c_void,
    pts: i64,
    dts: i64,
    data: *const u8,
    size: c_int,
}

/// The start of `AVFrame`.
#[repr(C)]
struct Frame {
    data: [*const u8; 8],
    linesize: [c_int; 8],
    extended_data: *mut *mut u8,
    width: c_int,
    height: c_int,
    nb_samples: c_int,
    format: c_int,
}

macro_rules! functions {
    ($($library:ident { $($name:ident($($arg:ty),*) $(-> $out:ty)?;)* })*) => {
        #[allow(non_snake_case)]
        struct Api {
            $($($name: unsafe extern "C" fn($($arg),*) $(-> $out)?,)*)*
            // The functions above are inside these.
            _libraries: [Library; 2],
        }

        impl Api {
            fn load($($library: Library),*) -> Result<Self, libloading::Error> {
                $($(
                    // SAFETY: the signature is the one in FFmpeg's headers, the same in all of `VERSIONS`.
                    let $name = unsafe {
                        let symbol: Symbol<unsafe extern "C" fn($($arg),*) $(-> $out)?> = $library.get(concat!(stringify!($name), "\0").as_bytes())?;
                        *symbol
                    };
                )*)*
                Ok(Self { $($($name,)*)* _libraries: [$($library),*] })
            }
        }
    };
}

functions! {
    avcodec {
        avcodec_find_decoder_by_name(*const c_char) -> *const c_void;
        avcodec_alloc_context3(*const c_void) -> *mut c_void;
        avcodec_open2(*mut c_void, *const c_void, *mut *mut c_void) -> c_int;
        avcodec_free_context(*mut *mut c_void);
        avcodec_send_packet(*mut c_void, *const Packet) -> c_int;
        avcodec_receive_frame(*mut c_void, *mut Frame) -> c_int;
        av_packet_alloc() -> *mut Packet;
        av_packet_free(*mut *mut Packet);
    }
    avutil {
        av_opt_set(*mut c_void, *const c_char, *const c_char, c_int) -> c_int;
        av_frame_alloc() -> *mut Frame;
        av_frame_free(*mut *mut Frame);
        av_log_set_level(c_int);
    }
}

fn api() -> Result<&'static Api, String> {
    static API: OnceLock<Result<Api, String>> = OnceLock::new();
    API.get_or_init(|| {
        let mut why = String::new();
        for (codec, util) in VERSIONS {
            // SAFETY: loading a system library runs its initialisers; FFmpeg's do nothing of note.
            let libraries = unsafe {
                Library::new(format!("libavutil.so.{util}")).and_then(|util| Ok((Library::new(format!("libavcodec.so.{codec}"))?, util)))
            };
            match libraries.and_then(|(avcodec, avutil)| Api::load(avcodec, avutil)) {
                Ok(api) => {
                    // SAFETY: takes a level and nothing else. A broken picture is not news for the log.
                    unsafe { (api.av_log_set_level)(AV_LOG_QUIET) };
                    return Ok(api);
                }
                Err(error) => why = error.to_string(),
            }
        }
        Err(why)
    })
    .as_ref()
    .map_err(Clone::clone)
}

pub(crate) struct Libavcodec {
    api: &'static Api,
    context: *mut c_void,
    packet: *mut Packet,
    /// The last picture, and the one the next is decoded into: a decode that makes none leaves the last one be.
    shown: *mut Frame,
    next: *mut Frame,
    has_picture: bool,
    color: Color,
}

impl Libavcodec {
    pub fn open(sps: Sps) -> Result<Self, String> {
        let api = api()?;
        // SAFETY: the calls follow FFmpeg's documented order. Whatever was made is freed by Drop,
        // which takes null for what was not.
        unsafe {
            // By name: the native decoder, never a wrapper that queues pictures for a device.
            let codec = (api.avcodec_find_decoder_by_name)(c"h264".as_ptr());
            if codec.is_null() {
                return Err("this libavcodec has no H.264".into());
            }
            let decoder = Self {
                api,
                context: (api.avcodec_alloc_context3)(codec),
                packet: (api.av_packet_alloc)(),
                shown: (api.av_frame_alloc)(),
                next: (api.av_frame_alloc)(),
                has_picture: false,
                color: sps.color,
            };
            if decoder.context.is_null() || decoder.packet.is_null() || decoder.shown.is_null() || decoder.next.is_null() {
                return Err("out of memory".into());
            }
            // One thread: more would each hold a picture back, and one keeps up several times over.
            // A picture with a broken part is an error, so a new key frame replaces it.
            for (name, value) in [(c"flags", c"+low_delay"), (c"threads", c"1"), (c"err_detect", c"+explode")] {
                decoder.option(name, value)?;
            }
            match (api.avcodec_open2)(decoder.context, codec, null_mut()) {
                0.. => Ok(decoder),
                error => Err(format!("libavcodec error {error}")),
            }
        }
    }

    fn option(&self, name: &CStr, value: &CStr) -> Result<(), String> {
        // SAFETY: a codec context starts with its class, which is what av_opt_set needs.
        match unsafe { (self.api.av_opt_set)(self.context, name.as_ptr(), value.as_ptr(), 0) } {
            0.. => Ok(()),
            error => Err(format!("libavcodec has no option {name:?} ({error})")),
        }
    }
}

impl Decoder for Libavcodec {
    fn name(&self) -> &'static str {
        "libavcodec"
    }

    fn decode(&mut self, unit: &[u8]) -> Result<bool, String> {
        // SAFETY: context, packet and frames are ours and live. The packet points at `unit` only for
        // the call that copies it. The frame has the fields named in `Frame` first in every version.
        unsafe {
            (*self.packet).data = unit.as_ptr();
            (*self.packet).size = c_int::try_from(unit.len()).map_err(|e| e.to_string())?;
            let sent = (self.api.avcodec_send_packet)(self.context, self.packet);
            (*self.packet).data = null();
            (*self.packet).size = 0;
            if sent < 0 {
                return Err(format!("libavcodec error {sent}"));
            }
            let mut new = false;
            loop {
                match (self.api.avcodec_receive_frame)(self.context, self.next) {
                    0.. => {
                        let format = (*self.next).format;
                        if format != YUV420P && format != YUVJ420P {
                            return Err(format!("pixel format {format}"));
                        }
                        std::mem::swap(&mut self.next, &mut self.shown);
                        new = true;
                        self.has_picture = true;
                    }
                    EAGAIN => return Ok(new),
                    error => return Err(format!("libavcodec error {error}")),
                }
            }
        }
    }

    fn look(&self, look: &mut dyn FnMut(&View)) {
        if !self.has_picture {
            return;
        }
        // SAFETY: `shown` holds a decoded 4:2:0 picture (decode checked), whose planes have
        // `linesize` bytes for each of their rows and stay until the frame is used again, which needs `&mut self`.
        let view = unsafe {
            let frame = &*self.shown;
            let (width, height) = (frame.width as usize & !1, frame.height as usize & !1);
            let plane = |i: usize, width: usize, height: usize| {
                let stride = frame.linesize[i] as usize;
                std::slice::from_raw_parts(frame.data[i], stride * (height - 1) + width)
            };
            View {
                width,
                height,
                y: plane(0, width, height),
                y_stride: frame.linesize[0] as usize,
                chroma: Chroma::Planar {
                    u: plane(1, width / 2, height / 2),
                    v: plane(2, width / 2, height / 2),
                    stride: frame.linesize[1] as usize,
                },
                color: self.color,
            }
        };
        look(&view);
    }
}

impl Drop for Libavcodec {
    fn drop(&mut self) {
        // SAFETY: each is ours, freed once, and the free functions take null.
        unsafe {
            (self.api.av_frame_free)(&mut self.shown);
            (self.api.av_frame_free)(&mut self.next);
            (self.api.av_packet_free)(&mut self.packet);
            (self.api.avcodec_free_context)(&mut self.context);
        }
    }
}
