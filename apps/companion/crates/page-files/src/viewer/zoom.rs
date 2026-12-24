//! Zooming a picture with the point under the pointer staying where it is.

const MAX: f32 = 6.0;
/// What a click zooms to.
pub const CLICK: f32 = 2.5;

/// How much bigger than its fitted size the picture is, and how far its middle is from the stage's.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Zoom {
    pub scale: f32,
    pub x: f32,
    pub y: f32,
}

impl Zoom {
    pub const FIT: Self = Self { scale: 1.0, x: 0.0, y: 0.0 };

    pub fn is_in(self) -> bool {
        self.scale > 1.0
    }

    /// `at` is the point to hold, from the middle of the stage.
    pub fn to(self, scale: f32, at: (f32, f32)) -> Self {
        let scale = scale.clamp(1.0, MAX);
        if scale == 1.0 {
            return Self::FIT;
        }
        let by = scale / self.scale;
        Self { scale, x: at.0 - (at.0 - self.x) * by, y: at.1 - (at.1 - self.y) * by }
    }
}

/// As big as the stage allows at its own shape. A picture never goes past its own size; the small one that stands in
/// for it fills the stage (`grows`).
pub fn fit((w, h): (f32, f32), (stage_w, stage_h): (f32, f32), grows: bool) -> (f32, f32) {
    let by = (stage_w / w.max(1.0)).min(stage_h / h.max(1.0));
    let by = if grows { by } else { by.min(1.0) };
    (w * by, h * by)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_point_under_the_pointer_stays_and_zooming_all_the_way_out_centres() {
        // The picture's point under `at`, in its own fitted points.
        let under = |zoom: Zoom, at: (f32, f32)| ((at.0 - zoom.x) / zoom.scale, (at.1 - zoom.y) / zoom.scale);
        let at = (120.0, -40.0);
        let once = Zoom::FIT.to(2.5, at);
        assert_eq!(under(once, at), at);
        let twice = once.to(4.0, (-10.0, 30.0));
        let (before, after) = (under(once, (-10.0, 30.0)), under(twice, (-10.0, 30.0)));
        assert!((before.0 - after.0).abs() < 1e-3 && (before.1 - after.1).abs() < 1e-3);
        assert_eq!(twice.to(100.0, at).scale, 6.0);
        assert_eq!(twice.to(0.2, at), Zoom::FIT);
    }

    #[test]
    fn pictures_fit_the_stage_but_never_grow_past_their_own_size() {
        let stage = (800.0, 600.0);
        for (size, grows, want) in [
            ((1600.0, 1200.0), false, (800.0, 600.0)),
            ((600.0, 1200.0), false, (300.0, 600.0)),
            ((40.0, 30.0), false, (40.0, 30.0)),
            ((40.0, 30.0), true, (800.0, 600.0)),
        ] {
            assert_eq!(fit(size, stage, grows), want, "{size:?}");
        }
    }
}
