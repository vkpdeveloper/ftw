//! Pictures from the phone, and progress.

use calm_types::bridge::ImageId;
use rune::{Curve, Easing, El, LineCap, Path, Shape, SurfaceFit, Transition, canvas_with, el, text};

use super::settles;
use crate::{Look, Picture, Ui, motion};

impl Look {
    /// A phone picture on a plain tile, filling the size you give it. The tile stays when the phone has none.
    /// A picture that took a moment fades in once; one that was there already is just there.
    pub fn phone_image(self, ui: &Ui, id: &ImageId, radius: f32) -> El {
        self.picture_tile(ui.image(id), radius)
    }

    /// The same for a picture you asked for yourself with [`Ui::image`] or [`Ui::image_of`].
    pub fn picture_tile(self, picture: Option<Picture>, radius: f32) -> El {
        let tile = el().radius(radius).clip_rounded(radius).fill(self.surface);
        match picture {
            Some(picture) => tile.child(shown(&picture, SurfaceFit::Fill).radius(radius)),
            None => settles(tile),
        }
    }

    /// An app's icon, or its first letter when the phone has none.
    pub fn app_icon(self, ui: &Ui, pkg: &str, name: &str, size: f32) -> El {
        let radius = size * 0.24;
        match ui.image(&ImageId::AppIcon(pkg.to_owned())) {
            Some(picture) => el().size(size, size).radius(radius).clip_rounded(radius).child(shown(&picture, SurfaceFit::Fill)),
            None => settles(self.initial(name, size, radius)),
        }
    }

    /// A person: their photo, or the first letter of their name.
    pub fn avatar(self, ui: &Ui, name: &str, photo: Option<&ImageId>, size: f32) -> El {
        let Some(photo) = photo else { return self.initial(name, size, size / 2.0) };
        match ui.image(photo) {
            Some(picture) => el().size(size, size).radius(size / 2.0).clip_rounded(size / 2.0).child(shown(&picture, SurfaceFit::Fill)),
            None => settles(self.initial(name, size, size / 2.0)),
        }
    }

    pub fn initial(self, name: &str, size: f32, radius: f32) -> El {
        let px = (size * 0.42).round();
        el().size(size, size)
            .radius(radius)
            .center()
            .fill(self.surface)
            .child(text(calm_logic::home::initial_of(name)).font(self.style(px).lh(px * 1.2)).color(self.ink_at(0.7)))
            .a11y_hidden()
    }

    /// A line that fills from the left; `done` goes from 0 to 1. `None` is work of unknown length: half the line, still.
    pub fn progress(self, label: &str, done: Option<f32>) -> El {
        let part = done.unwrap_or(0.5).clamp(0.0, 1.0);
        let line = el().w_full().h(4.0).radius(2.0).fill(self.ink_at(0.1)).role("progressbar").label(label);
        let line = match done {
            Some(_) => line.range_value(f64::from(part * 100.0), 0.0, 100.0),
            None => line,
        };
        line.child(
            el().h(4.0)
                .w_frac(part)
                .radius(2.0)
                .fill(self.ink_at(if done.is_some() { 0.6 } else { 0.35 }))
                .frame_motion(Curve::tween(0.15, Easing::Linear)),
        )
    }

    /// A ring that fills clockwise from the top, for the work pill; `None` is only its track.
    pub(crate) fn ring(self, size: f32, done: Option<f32>, color: rune::Color) -> El {
        use std::f32::consts::{FRAC_PI_2, TAU};
        let part = done.map(|done| done.clamp(0.02, 1.0));
        canvas_with(move |[w, h], _| {
            let (center, radius) = ([w / 2.0, h / 2.0], w / 2.0 - 2.0);
            let track = Shape::new().stroke_path(&Path::arc(center, radius, 0.0, TAU), 2.0, LineCap::Butt, color.alpha(color.a * 0.22));
            match part {
                Some(part) => {
                    track.stroke_path(&Path::arc(center, radius, -FRAC_PI_2, -FRAC_PI_2 + TAU * part), 2.0, LineCap::Round, color)
                }
                None => track,
            }
        })
        .size(size, size)
        .a11y_hidden()
    }
}

/// The pixels, with the fade of one that came late.
pub fn shown(picture: &Picture, fit: SurfaceFit) -> El {
    let el = el().w_full().h_full().pixels_fit(&picture.pixels, fit).a11y_hidden();
    if picture.fresh {
        el.key("fresh").transition(Transition::opacity()).transition_motion(Curve::tween(0.2, Easing::EASE_OUT), motion::fade_out())
    } else {
        el.key("fresh").transition(Transition::none())
    }
}
