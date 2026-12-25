//! The status bar drawn over a blank top: a phone that shares its screen leaves its own bar out of the picture.
//! Taps go through it to the phone.

use calm_logic::time;
use calm_logic_mirror::LocalTime;
use calm_logic_mirror::bar_look::{BarLook, SCRIM_TOP};
use calm_logic_mirror::frame::{Rect, Size};
use calm_logic_mirror::glyphs::{self, Glyph, LOW_COLOR, Paint};
use calm_logic_mirror::statusbar::{
    APP_ICON, APP_RADIUS, BATTERY_GAP, BATTERY_HEIGHT, BATTERY_LEAD, BarIcon, CELL_GAP, CLOCK_GAP, GLYPH, LEFT_GAP, MORE_DOT, NETWORK_FONT,
    RIGHT_GAP, Span, app_icon_room, bar_apps, bar_battery, bar_clock, bar_icons, status_bar_layout, until_next_minute,
};
use calm_types::Millis;
use calm_types::bridge::ImageId;
use calm_types::protocol::Feature;
use calm_ui::kit::media::shown;
use calm_ui::{Parts, Ui, motion};
use rune::{Color, Cx, El, LineCap, Shape, SurfaceFit, TextStyle, canvas, el, row, text};

use crate::window::Scene;

fn color([r, g, b]: [u8; 3], alpha: f64) -> Color {
    Color::srgb_u8(r, g, b).alpha(alpha as f32)
}

fn local(ms: Millis) -> LocalTime {
    let at = time::local().at(ms);
    LocalTime {
        year: at.year().into(),
        month: at.month() as u32,
        day: at.day() as u32,
        hour: at.hour() as u32,
        minute: at.minute() as u32,
        second: at.second() as u32,
    }
}

pub fn bar(scene: &Scene, cx: &Cx<Ui>, size: Size, hole: Option<Rect>, look: &BarLook) -> El {
    let ui = scene.ui;
    let layout = status_bar_layout(size, hole, look.share);
    let (ink, alpha) = look.ink.rgba();
    let paint = Pen { ink: color(ink, alpha), back: color(look.background, 1.0), icon: layout.icon as f32, scrim: look.scrim };
    let font = TextStyle { features: "'tnum' 1", ..scene.look.weight(layout.font as f32, 500.0) }
        .lh(layout.font as f32)
        .tracking(layout.font as f32 * 0.01);

    let phone = scene.page.share.bar.as_ref();
    let live = ui.phone();
    let device = live.filter(|_| ui.has(Feature::Device)).and_then(|live| live.device.as_ref());
    let now = cx.unix_ms();
    let next = now + until_next_minute(now) + 50;
    cx.wake_at_unix(next);
    let clock = bar_clock(now, local(now), phone, time::local().uses_24_hours());
    let notifs = live.filter(|_| ui.has(Feature::Notifications)).map(|live| live.notifications.as_slice()).unwrap_or_default();
    let apps = bar_apps(phone, notifs.iter().map(|notif| &**notif), app_icon_room(&layout, &clock));

    let app = |pkg: &&str| {
        if !apps.small {
            let side = paint.icon * APP_ICON as f32;
            let radius = side * APP_RADIUS as f32;
            let icon = ui.image(&ImageId::AppIcon((*pkg).to_owned()))?;
            return Some(el().size(side, side).clip_rounded(radius).child(shown(&icon, SurfaceFit::Fill)));
        }
        // As the phone sends it: a base64 PNG, drawn in the bar's ink as a phone does.
        let icon = phone?.icons.as_ref()?.get(*pkg)?;
        let picture = ui.data_image(&format!("data:image/png;base64,{icon}"))?;
        let side = paint.icon * GLYPH as f32;
        Some(el().size(side, side).pixels_fit(&picture.pixels, SurfaceFit::Fit).pixels_tint(paint.ink))
    };
    let left = side(&layout.left, layout.mid)
        .child(paint.words(&clock, font).mr(CLOCK_GAP as f32 * paint.icon))
        .gap(LEFT_GAP as f32 * paint.icon)
        .children(apps.pkgs.iter().filter_map(app))
        .maybe(apps.more.then(|| {
            let dot = paint.icon * MORE_DOT as f32;
            el().size(dot, dot).radius(dot / 2.0).fill(paint.ink)
        }));
    let icons = bar_icons(phone, device, live.and_then(|live| live.path));
    let right = side(&layout.right, layout.mid)
        .justify_end()
        .gap(RIGHT_GAP as f32 * paint.icon)
        .children(icons.iter().map(|icon| paint.system(icon, font)))
        .maybe(bar_battery(phone, device).map(|battery| {
            let height = paint.icon * BATTERY_HEIGHT as f32;
            row()
                .items_center()
                .ml(BATTERY_LEAD as f32 * paint.icon)
                .gap(BATTERY_GAP as f32 * paint.icon)
                .child(paint.words(&format!("{}%", battery.level), font))
                .child(paint.glyph(&glyphs::battery(battery), height))
        }));
    let bar = el()
        .key("status-bar")
        .absolute(0.0, 0.0)
        .size(size.width as f32, layout.height as f32)
        .fill(paint.back)
        .motion(motion::soft())
        .inert()
        .a11y_hidden();
    let bar = if look.scrim { bar.gradient(Color::BLACK.alpha(SCRIM_TOP as f32), Color::BLACK.alpha(0.0)) } else { bar };
    bar.child(left).child(right)
}

/// One side of the bar: what is in it lies around the middle line.
fn side(span: &Span, mid: f64) -> El {
    row().absolute(span.x as f32, 0.0).size(span.width as f32, mid as f32 * 2.0).items_center()
}

struct Pen {
    ink: Color,
    back: Color,
    icon: f32,
    scrim: bool,
}

impl Pen {
    fn words(&self, words: &str, font: TextStyle) -> El {
        let words = text(words).font(font).color(self.ink);
        if self.scrim { words.text_shadow(0.0, 0.5, 1.0, Color::BLACK.alpha(0.45)) } else { words }
    }

    fn system(&self, icon: &BarIcon, font: TextStyle) -> El {
        let glyph = self.glyph(&glyphs::icon(icon), self.icon * GLYPH as f32);
        let BarIcon::Cell { label: Some(label), .. } = icon else { return glyph };
        // The network's name before the bars, while mobile data is in use.
        let size = font.size * NETWORK_FONT as f32;
        let name = TextStyle { size, weight: 600.0, ..font }.lh(size);
        row().items_center().gap(CELL_GAP as f32 * self.icon).child(self.words(label, name)).child(glyph)
    }

    fn glyph(&self, glyph: &Glyph, height: f32) -> El {
        let shape = glyph.parts.iter().fold(Shape::new(), |shape, part| match part.paint {
            Paint::Fill { alpha } => shape.fill_svg(&part.d, self.at(alpha)),
            Paint::Stroke { width, alpha } => shape.stroke_svg(&part.d, width as f32, LineCap::Round, self.at(alpha)),
            Paint::Low => shape.fill_svg(&part.d, color(LOW_COLOR, 1.0)),
            Paint::Cut => shape.fill_svg(&part.d, self.back),
        });
        let width = height * (glyph.width / glyph.height) as f32;
        let drawn = canvas(shape.view_box(glyph.width as f32, glyph.height as f32)).size(width, height);
        if self.scrim { drawn.drop_shadow(0.0, 0.5, 1.0, Color::BLACK.alpha(0.45)) } else { drawn }
    }

    fn at(&self, alpha: f64) -> Color {
        self.ink.alpha(self.ink.a * alpha as f32)
    }
}
