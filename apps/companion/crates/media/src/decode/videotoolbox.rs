//! VideoToolbox: the Mac's own decoder, in hardware, straight into buffers the screen can show.

use std::ffi::{c_int, c_void};
use std::ptr::{null, null_mut};

use rune::native_surface::macos::PixelBuffer;

use super::{Decoder, Kept, KeptPicture};
use crate::picture::{Chroma, Color, View};
use crate::sps::Sps;
use crate::unit::{NAL_PPS, NAL_SPS, nal_kind, nal_units};

type CfRef = *const c_void;

/// An owned Core Foundation object.
struct Cf(CfRef);

impl Drop for Cf {
    fn drop(&mut self) {
        // SAFETY: made by a Create or Copy function, or retained, and released only here.
        unsafe { CFRelease(self.0) }
    }
}

#[repr(C)]
struct OutputCallback {
    call: extern "C" fn(*mut c_void, *mut c_void, i32, u32, CfRef, CmTime, CmTime),
    context: *mut c_void,
}

#[repr(C)]
#[derive(Clone, Copy)]
struct CmTime {
    value: i64,
    timescale: i32,
    flags: u32,
    epoch: i64,
}

const VIDEO_RANGE: i32 = i32::from_be_bytes(*b"420v");
const FULL_RANGE: i32 = i32::from_be_bytes(*b"420f");
const CF_NUMBER_SINT32: isize = 3;
const LOCK_READ_ONLY: u64 = 1;

#[link(name = "CoreFoundation", kind = "framework")]
unsafe extern "C" {
    static kCFBooleanTrue: CfRef;
    static kCFTypeDictionaryKeyCallBacks: c_void;
    static kCFTypeDictionaryValueCallBacks: c_void;
    static kCFAllocatorNull: CfRef;
    fn CFRelease(object: CfRef);
    fn CFRetain(object: CfRef) -> CfRef;
    fn CFNumberCreate(allocator: CfRef, kind: isize, value: *const c_void) -> CfRef;
    fn CFDictionaryCreate(
        allocator: CfRef,
        keys: *const CfRef,
        values: *const CfRef,
        count: isize,
        on_key: *const c_void,
        on_value: *const c_void,
    ) -> CfRef;
}

#[link(name = "CoreMedia", kind = "framework")]
unsafe extern "C" {
    fn CMVideoFormatDescriptionCreateFromH264ParameterSets(
        allocator: CfRef,
        count: usize,
        sets: *const *const u8,
        sizes: *const usize,
        length_size: c_int,
        out: *mut CfRef,
    ) -> i32;
    fn CMBlockBufferCreateWithMemoryBlock(
        allocator: CfRef,
        memory: *const c_void,
        len: usize,
        block_allocator: CfRef,
        source: *const c_void,
        offset: usize,
        data_len: usize,
        flags: u32,
        out: *mut CfRef,
    ) -> i32;
    fn CMSampleBufferCreateReady(
        allocator: CfRef,
        data: CfRef,
        format: CfRef,
        samples: isize,
        timings: isize,
        timing: *const c_void,
        sizes: isize,
        size: *const usize,
        out: *mut CfRef,
    ) -> i32;
}

#[link(name = "CoreVideo", kind = "framework")]
unsafe extern "C" {
    static kCVPixelBufferPixelFormatTypeKey: CfRef;
    static kCVPixelBufferIOSurfacePropertiesKey: CfRef;
    static kCVPixelBufferMetalCompatibilityKey: CfRef;
    fn CVPixelBufferLockBaseAddress(buffer: CfRef, flags: u64) -> i32;
    fn CVPixelBufferUnlockBaseAddress(buffer: CfRef, flags: u64) -> i32;
    fn CVPixelBufferGetBaseAddressOfPlane(buffer: CfRef, plane: usize) -> *const u8;
    fn CVPixelBufferGetBytesPerRowOfPlane(buffer: CfRef, plane: usize) -> usize;
    fn CVPixelBufferGetWidth(buffer: CfRef) -> usize;
    fn CVPixelBufferGetHeight(buffer: CfRef) -> usize;
}

#[link(name = "VideoToolbox", kind = "framework")]
unsafe extern "C" {
    static kVTDecompressionPropertyKey_RealTime: CfRef;
    fn VTDecompressionSessionCreate(
        allocator: CfRef,
        format: CfRef,
        decoder: CfRef,
        buffers: CfRef,
        callback: *const OutputCallback,
        out: *mut CfRef,
    ) -> i32;
    fn VTDecompressionSessionDecodeFrame(session: CfRef, sample: CfRef, flags: u32, frame: *mut c_void, info: *mut u32) -> i32;
    fn VTDecompressionSessionInvalidate(session: CfRef);
    fn VTSessionSetProperty(session: CfRef, key: CfRef, value: CfRef) -> i32;
}

fn check(status: i32, what: &str) -> Result<(), String> {
    if status == 0 { Ok(()) } else { Err(format!("{what}: {status}")) }
}

/// Runs a function that makes an object and hands it back through a pointer.
fn made(what: &str, make: impl FnOnce(*mut CfRef) -> i32) -> Result<Cf, String> {
    let mut out = null();
    check(make(&mut out), what)?;
    if out.is_null() { Err(format!("{what}: nothing")) } else { Ok(Cf(out)) }
}

/// What the callback of one decode call found. Without the asynchronous flag it runs before that call returns.
struct Output {
    status: i32,
    image: Option<Cf>,
}

extern "C" fn on_output(_: *mut c_void, frame: *mut c_void, status: i32, _: u32, image: CfRef, _: CmTime, _: CmTime) {
    // SAFETY: `frame` is the `Output` on the stack of the decode call still waiting for this.
    let output = unsafe { &mut *frame.cast::<Output>() };
    output.status = status;
    if status == 0 && !image.is_null() {
        // SAFETY: a live pixel buffer, kept past this call by its own count.
        output.image = Some(Cf(unsafe { CFRetain(image) }));
    }
}

pub(crate) struct VideoToolbox {
    session: Cf,
    format: Cf,
    shown: Option<Cf>,
    color: Color,
    /// The unit with a length before each NAL, reused.
    data: Vec<u8>,
}

/// A picture's buffer, held past the next decode. The decoder makes its next pictures in others.
pub(crate) struct KeptBuffer {
    buffer: Cf,
    color: Color,
}

// SAFETY: Core Foundation counts and read-only locks work from any thread, and nobody writes to a decoded picture.
unsafe impl Send for KeptBuffer {}

impl KeptBuffer {
    pub fn look(&self, look: &mut dyn FnMut(&View)) {
        look_at(&self.buffer, self.color, look);
    }
}

/// A pixel buffer's width and height, even as a [`View`] has them. Needs no lock.
fn even_size(Cf(buffer): &Cf) -> (usize, usize) {
    // SAFETY: a live pixel buffer.
    unsafe { (CVPixelBufferGetWidth(*buffer) & !1, CVPixelBufferGetHeight(*buffer) & !1) }
}

fn look_at(shown: &Cf, color: Color, look: &mut dyn FnMut(&View)) {
    let (width, height) = even_size(shown);
    let Cf(buffer) = *shown;
    // SAFETY: a live two-plane 4:2:0 buffer (asked for at open), locked for reading while its
    // memory is looked at, with `stride` bytes for each row.
    unsafe {
        if CVPixelBufferLockBaseAddress(buffer, LOCK_READ_ONLY) != 0 {
            return;
        }
        let plane = |i: usize, rows: usize| {
            let stride = CVPixelBufferGetBytesPerRowOfPlane(buffer, i);
            (std::slice::from_raw_parts(CVPixelBufferGetBaseAddressOfPlane(buffer, i), stride * (rows - 1) + width), stride)
        };
        let ((y, y_stride), (uv, stride)) = (plane(0, height), plane(1, height / 2));
        look(&View { width, height, y, y_stride, chroma: Chroma::Interleaved { uv, stride }, color });
        CVPixelBufferUnlockBaseAddress(buffer, LOCK_READ_ONLY);
    }
}

impl VideoToolbox {
    pub fn open(sets: &[u8], sps: Sps) -> Result<Self, String> {
        let nals: Vec<&[u8]> = nal_units(sets).collect();
        let pointers: Vec<*const u8> = nals.iter().map(|nal| nal.as_ptr()).collect();
        let sizes: Vec<usize> = nals.iter().map(|nal| nal.len()).collect();
        let format = made("format", |out| {
            // SAFETY: `count` pointers with their sizes, all alive through the call, which copies them.
            unsafe { CMVideoFormatDescriptionCreateFromH264ParameterSets(null(), nals.len(), pointers.as_ptr(), sizes.as_ptr(), 4, out) }
        })?;
        let pixels = if sps.color.full_range { FULL_RANGE } else { VIDEO_RANGE };
        // SAFETY: plain Core Foundation constructors over constants and live locals; the dictionaries
        // retain what they hold, and `Cf` releases our own counts.
        let buffers = unsafe {
            let dictionary = |keys: &[CfRef], values: &[CfRef]| {
                Cf(CFDictionaryCreate(
                    null(),
                    keys.as_ptr(),
                    values.as_ptr(),
                    keys.len() as isize,
                    &raw const kCFTypeDictionaryKeyCallBacks,
                    &raw const kCFTypeDictionaryValueCallBacks,
                ))
            };
            let pixels = Cf(CFNumberCreate(null(), CF_NUMBER_SINT32, (&raw const pixels).cast()));
            let shared = dictionary(&[], &[]);
            dictionary(
                &[kCVPixelBufferPixelFormatTypeKey, kCVPixelBufferIOSurfacePropertiesKey, kCVPixelBufferMetalCompatibilityKey],
                &[pixels.0, shared.0, kCFBooleanTrue],
            )
        };
        let callback = OutputCallback { call: on_output, context: null_mut() };
        let session = made("session", |out| {
            // SAFETY: live objects, and a callback that needs no context.
            unsafe { VTDecompressionSessionCreate(null(), format.0, null(), buffers.0, &callback, out) }
        })?;
        // SAFETY: a live session. A hint: decoding works without it, so its result does not matter.
        unsafe { VTSessionSetProperty(session.0, kVTDecompressionPropertyKey_RealTime, kCFBooleanTrue) };
        Ok(Self { session, format, shown: None, color: sps.color, data: Vec::new() })
    }
}

impl Decoder for VideoToolbox {
    fn name(&self) -> &'static str {
        "VideoToolbox"
    }

    fn decode(&mut self, unit: &[u8]) -> Result<bool, String> {
        self.data.clear();
        // The sets are in the format already.
        for nal in nal_units(unit).filter(|nal| !matches!(nal_kind(nal), NAL_SPS | NAL_PPS)) {
            self.data.extend_from_slice(&(nal.len() as u32).to_be_bytes());
            self.data.extend_from_slice(nal);
        }
        if self.data.is_empty() {
            return Ok(false);
        }
        let len = self.data.len();
        let block = made("block", |out| {
            // SAFETY: the memory is ours and is not freed by the block (kCFAllocatorNull). It outlives
            // the block: both are done with when this function returns.
            unsafe { CMBlockBufferCreateWithMemoryBlock(null(), self.data.as_ptr().cast(), len, kCFAllocatorNull, null(), 0, len, 0, out) }
        })?;
        let sample = made("sample", |out| {
            // SAFETY: live objects, one sample of one size and no timing.
            unsafe { CMSampleBufferCreateReady(null(), block.0, self.format.0, 1, 0, null(), 1, &len, out) }
        })?;
        let mut output = Output { status: 0, image: None };
        // SAFETY: no asynchronous flag, so the callback writes to `output` before this returns.
        let status = unsafe { VTDecompressionSessionDecodeFrame(self.session.0, sample.0, 0, (&raw mut output).cast(), null_mut()) };
        check(status, "decode")?;
        check(output.status, "picture")?;
        let new = output.image.is_some();
        if new {
            self.shown = output.image;
        }
        Ok(new)
    }

    fn look(&self, look: &mut dyn FnMut(&View)) {
        if let Some(shown) = &self.shown {
            look_at(shown, self.color, look);
        }
    }

    fn size(&self) -> Option<(u32, u32)> {
        let (width, height) = even_size(self.shown.as_ref()?);
        Some((width as u32, height as u32))
    }

    fn kept(&self) -> Option<KeptPicture> {
        let Cf(buffer) = self.shown.as_ref()?;
        // SAFETY: a live pixel buffer, kept past the next decode by its own count.
        let buffer = Cf(unsafe { CFRetain(*buffer) });
        Some(KeptPicture(Kept::Buffer(KeptBuffer { buffer, color: self.color })))
    }

    fn pixel_buffer(&self) -> Option<PixelBuffer> {
        let Cf(buffer) = self.shown.as_ref()?;
        // SAFETY: a live CVPixelBuffer; Rune keeps its own count.
        let buffer = unsafe { PixelBuffer::from_raw(buffer.cast_mut()) }.ok()?;
        Some(buffer.with_color(self.color.info()))
    }
}

impl Drop for VideoToolbox {
    fn drop(&mut self) {
        // SAFETY: a live session, not used again.
        unsafe { VTDecompressionSessionInvalidate(self.session.0) }
    }
}
