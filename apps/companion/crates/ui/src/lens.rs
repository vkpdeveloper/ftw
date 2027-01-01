//! Liquid glass for what floats over the page: the dock, menus, sheets, toasts. It bends and frosts what the window
//! drew below, as the glass of macOS 26 and 27 does. The system's own glass can only show what is behind a window,
//! so a Mac's window lies on that one, and this is the one inside, the same on every system.
//!
//! [`Look::panel`](crate::Look::panel) and its kin mark an element with [`surface`]; [`Lens`] draws the marked
//! elements of a window. A window without a `Lens` keeps Rune's plain backdrop blur.

use rune::compose::{Compositor, DeviceKey, Frame};
use rune::render::{EffectPhase, EffectSite};
use rune::{Color, El};
use rune_fx::{Fx, FxFrame, FxLayer, FxOptions, FxRenderer, FxSlot, LensParams, Shape, rgb};

use crate::Ui;

const MARK: u32 = 0x6c65;
const DOCK_FROST: f32 = 14.0;
/// How far past its edge the dock reads the window: the 28 pt the lens adds around a shape, three times its frost,
/// and room for the rounding of the blur's half-size steps.
const DOCK_REACH: f32 = 28.0 + 3.0 * DOCK_FROST + 24.0;

/// Makes `el` a surface of glass. `veil` is its own colour and how much of it covers what is behind; `thin` is for
/// the dock, which shows more of the page than a menu does.
pub(crate) fn surface(el: El, veil: Color, thin: bool) -> El {
    let grey = rune::color::srgb_encode(veil.g);
    let el = el
        .effect(MARK)
        .effect_data([grey, veil.a, if thin { 1.0 } else { 0.0 }, 0.0])
        .effect_backdrop(true)
        // It arrives by bending light more and more, and leaves the same way.
        .effect_applies_opacity(true)
        // The first frame may be drawn before the GPU is ready.
        .effect_fallback(veil.alpha(0.97));
    // Only the dock. A clip cuts a bounded copy short of what the blur reads, and sheets and glass in a page have one.
    if thin { el.effect_backdrop_bounded(true).effect_bleed(DOCK_REACH) } else { el }
}

fn glass([grey, veil, thin, _]: [f32; 4], presence: f32) -> LensParams {
    let level = (grey * 255.0).round() as u32;
    let dark = grey < 0.5;
    LensParams {
        presence,
        bevel: if thin > 0.5 { 15.0 } else { 11.0 },
        depth: if thin > 0.5 { 22.0 } else { 14.0 },
        dispersion: 0.1,
        magnification: 1.0,
        frost: 1.0,
        frost_sigma: if thin > 0.5 { DOCK_FROST } else { 26.0 },
        shadow: 0.0,
        rim: if dark { 0.42 } else { 0.9 },
        tint: rgb(level << 16 | level << 8 | (level + u32::from(dark) * 3).min(255)),
        veil,
        ..LensParams::default()
    }
}

struct Made {
    device: DeviceKey,
    format: rune::gpu::TextureFormat,
    fx: FxRenderer,
    pipelines: usize,
}

/// Draws a window's glass. Give each window its own.
#[derive(Default)]
pub struct Lens {
    made: Option<Made>,
    drew: bool,
}

impl Compositor<Ui> for Lens {
    fn render(&mut self, f: &mut Frame<'_, Ui>) {
        let mut at = Vec::new();
        let mut layers: Vec<FxLayer> = Vec::new();
        let mut slots = Vec::new();
        for slot in f.rt.effect_slots().filter(|slot| slot.mark == MARK) {
            let scale = slot.scale;
            let [x, y, w, h] = slot.instance.rect.map(|edge| edge / scale);
            let radius = slot.instance.radii.iter().fold(0.0_f32, |most, radius| most.max(radius.abs())) / scale;
            at.push(slot.index);
            layers.push(Fx::lens(glass(slot.data, slot.opacity)).on(Shape::rounded(x, y, w, h, radius)));
            slots.push(FxSlot::default().scale(scale).clip(slot.instance.clip, slot.instance.fade));
        }
        self.drew = !layers.is_empty();
        if layers.is_empty() {
            return f.draw_ui();
        }
        let (device, queue, key) = (f.device, f.queue, f.device_key());
        if self.made.as_ref().is_none_or(|made| made.device != key || made.format != f.format) {
            let cache = f.pipeline_cache();
            let fx = FxRenderer::with_pipeline_cache(device, f.format, FxOptions { dither: true }, cache.as_ref());
            self.made = Some(Made { device: key, format: f.format, fx, pipelines: 0 });
        }
        let Some(made) = &mut self.made else { return };
        let fx = &mut made.fx;
        fx.add_format(device, f.ui.layer_format());
        fx.set_srgb_blend(f.srgb_blend());
        let viewport = [f.size.0, f.size.1];
        let frame = FxFrame { viewport, scale: 1.0, layers: &layers, backdrop: None, sources: &[] };
        fx.prepare_with_encoder(device, queue, f.encoder, &frame, &slots);
        let clear = f.rt.clear_color();
        f.prepare_ui();
        f.ui.draw_with_backdrop(f.encoder, f.target, clear, &mut |phase, site: &EffectSite<'_>| {
            let Ok(which) = at.binary_search(&site.index) else { return };
            match phase {
                EffectPhase::Backdrop(encoder) => {
                    if let Some(behind) = site.backdrop {
                        fx.blur_backdrop(device, queue, encoder, behind, which);
                    }
                }
                EffectPhase::Draw(pass) => fx.draw_layer_in(pass, site.format, site.origin, which),
            }
        });
        let pipelines = fx.compiled_pipeline_count();
        if pipelines != made.pipelines {
            made.pipelines = pipelines;
            f.note_pipeline_compiled();
        }
    }

    fn release_gpu(&mut self) {
        self.made = None;
    }

    fn draws_own(&self) -> bool {
        self.drew
    }
}
