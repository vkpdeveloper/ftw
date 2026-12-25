/// One frame of a 60 Hz display.
pub const FRAME_MS: f64 = 1000.0 / 60.0;

/// At most one message a frame, with the first going at once. Chromium hands a page its pointer
/// moves once a frame; a native window gets every one of a 1000 Hz mouse, so the rate is kept
/// here, without that wait for the frame.
#[derive(Clone, Copy, Debug)]
pub(crate) struct Pace {
    pub every: f64,
    last: f64,
}

impl Pace {
    pub fn new(every: f64) -> Self {
        Self { every, last: f64::NEG_INFINITY }
    }
    pub fn free(&self, now: f64) -> bool {
        now >= self.next()
    }
    pub fn next(&self) -> f64 {
        self.last + self.every
    }
    pub fn went(&mut self, now: f64) {
        self.last = now;
    }
    pub fn reset(&mut self) {
        self.last = f64::NEG_INFINITY;
    }
}
