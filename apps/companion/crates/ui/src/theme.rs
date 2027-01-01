//! The look: one ink for text on glass, over a still field of light. Theme, ink and font follow the phone once
//! paired. [`Look`] is small and `Copy`; views take it by value.
//!
//! Three depths, and no more: the canvas ([`Look::canvas`]), cards that lie on it ([`Look::card`]) and what floats
//! over both ([`Look::panel`], [`Look::dock_surface`]), which alone blurs. Controls inside a card are quiet fills.

use std::sync::{LazyLock, OnceLock};

use calm_types::Snapshot;
use calm_types::bridge::{Look as AppLook, OsName};
use calm_types::protocol::{Appearance, Theme as ThemeName};
use rune::{Color, Cx, El, Family, HelpLook, IntoTextStr, Pixels, Shadow, TextStyle, Tx, text};

use crate::{Ui, lens};

/// How rounded the main window is on Liquid glass.
pub const WINDOW_RADIUS: f32 = 16.0;

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Look {
    pub dark: bool,
    /// The opposite of ink. Solid, also on glass.
    pub bg: Color,
    pub ink: Color,
    /// What the window itself is filled with: `bg`, or a tint over the native glass.
    pub page: Color,
    pub surface: Color,
    pub strong: Color,
    /// Secondary text: enough ink for 4.5:1 on the page.
    pub muted: Color,
    pub display_weight: f32,
    pub glass: Option<Glass>,
}

/// The colours of glass. A Mac may turn it off (the Look setting), and then lies flat on black or white.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Glass {
    pub fill: Color,
    pub card: Color,
    /// Light that falls on a surface from above, gone halfway down.
    pub sheen: Color,
    pub panel: Color,
    pub dock: Color,
    /// The lit hairline around a surface: bright at its top, faint at its bottom.
    pub rim: Color,
    pub edge: Color,
    pub thumb: Color,
    pub shadow: Color,
    /// Off in Low Power Mode and with Reduce transparency.
    pub blurs: bool,
    /// The window itself is the system's glass (a Mac), so its page is a tint and a small window is its own card.
    pub native: bool,
    /// The window draws its floating surfaces with [`crate::lens::Lens`].
    pub(crate) lens: bool,
}

struct Face {
    id: &'static str,
    /// CSS family list for the sans slot; the bundled file's own name comes first.
    families: &'static str,
    display: f32,
    file: Option<&'static [u8]>,
}

macro_rules! font {
    ($file:literal) => {
        Some(include_bytes!(concat!(env!("CARGO_MANIFEST_DIR"), "/../../../../app/src/main/res/font/", $file)))
    };
}

const SYSTEM: &str = "system-ui, Segoe UI, Noto Sans, Ubuntu, Inter";
static JETBRAINS_MONO: Option<&'static [u8]> = font!("jetbrains_mono.ttf");

/// The phone's font ids (`FtwFont`), with each face's weight for big titles.
static FACES: [Face; 12] = [
    Face { id: "system", families: SYSTEM, display: 300.0, file: None },
    Face { id: "geist", families: "Geist, system-ui, Inter", display: 300.0, file: font!("geist.ttf") },
    Face { id: "geist_serif", families: "Geist Serif VF, serif", display: 400.0, file: font!("geist_serif.ttf") },
    Face { id: "geist_mono", families: "Geist Mono, ui-monospace, monospace", display: 300.0, file: font!("geist_mono.ttf") },
    Face { id: "geist_pixel", families: "Geist Pixel, ui-monospace, monospace", display: 400.0, file: font!("geist_pixel.ttf") },
    Face { id: "inter", families: "Inter, system-ui", display: 300.0, file: font!("inter.ttf") },
    Face { id: "figtree", families: "Figtree, system-ui, Inter", display: 300.0, file: font!("figtree.ttf") },
    Face { id: "google_sans_flex", families: "Google Sans Flex, system-ui, Inter", display: 400.0, file: font!("google_sans_flex.ttf") },
    Face { id: "outfit", families: "Outfit, system-ui, Inter", display: 300.0, file: font!("outfit.ttf") },
    Face { id: "nunito", families: "Nunito, system-ui, Inter", display: 400.0, file: font!("nunito.ttf") },
    Face { id: "fraunces", families: "Fraunces, serif", display: 300.0, file: font!("fraunces.ttf") },
    Face { id: "jetbrains_mono", families: "JetBrains Mono, ui-monospace, monospace", display: 300.0, file: font!("jetbrains_mono.ttf") },
];

const MONO: &str = "JetBrains Mono, ui-monospace, monospace";

fn face(id: &str) -> &'static Face {
    FACES.iter().find(|face| face.id == id).unwrap_or(&FACES[0])
}

fn grey(level: u8, alpha: f32) -> Color {
    Color::srgb_u8(level, level, level).alpha(alpha)
}

/// `rgb(r g b / a)`.
pub fn rgb(rgb: u32, alpha: f32) -> Color {
    Color::srgb(rgb).alpha(alpha)
}

/// `top` laid over the solid `under`, mixed as the screen mixes them.
pub fn over(top: Color, under: Color) -> Color {
    let channel =
        |t: f32, u: f32| rune::color::srgb_decode(rune::color::srgb_encode(t) * top.a + rune::color::srgb_encode(u) * (1.0 - top.a));
    Color { r: channel(top.r, under.r), g: channel(top.g, under.g), b: channel(top.b, under.b), a: 1.0 }
}

/// `#rrggbb` and nothing else, as the phone sends it.
fn phone_ink(ink: &str) -> Option<Color> {
    let digits = ink.strip_prefix('#').filter(|digits| digits.len() == 6)?;
    u32::from_str_radix(digits, 16).ok().filter(|_| !digits.starts_with('+')).map(Color::srgb)
}

impl Look {
    /// The look of one theme and ink, without glass.
    pub fn plain(dark: bool, ink: Option<Color>, display_weight: f32) -> Self {
        let bg = if dark { Color::BLACK } else { Color::WHITE };
        let opposite = if dark { 255 } else { 0 };
        let ink = ink.unwrap_or(grey(opposite, 1.0));
        Self {
            dark,
            bg,
            ink,
            page: bg,
            surface: grey(opposite, if dark { 0.11 } else { 0.07 }),
            strong: grey(opposite, if dark { 0.16 } else { 0.10 }),
            muted: ink.alpha(if dark { 0.55 } else { 0.60 }),
            display_weight,
            glass: None,
        }
    }

    fn with_glass(self, native: bool, plain: bool) -> Self {
        let glass = if self.dark {
            Glass {
                fill: grey(255, 0.075),
                card: grey(255, 0.045),
                sheen: grey(255, 0.035),
                panel: rgb(0x1b1b1f, if plain { 1.0 } else { 0.66 }),
                dock: rgb(0x1f1f23, if plain { 0.97 } else { 0.56 }),
                rim: grey(255, 0.17),
                edge: grey(255, 0.045),
                thumb: grey(255, 0.16),
                shadow: grey(0, 0.5),
                blurs: !plain,
                native,
                lens: false,
            }
        } else {
            Glass {
                fill: rgb(0x10141c, 0.055),
                card: grey(255, 0.62),
                sheen: grey(255, 0.5),
                panel: rgb(0xfbfcfe, if plain { 1.0 } else { 0.74 }),
                dock: rgb(0xfbfcfe, if plain { 0.97 } else { 0.62 }),
                rim: grey(255, 1.0),
                edge: rgb(0x10141c, 0.09),
                thumb: grey(255, 0.95),
                shadow: rgb(0x10182a, 0.2),
                blurs: !plain,
                native,
                lens: false,
            }
        };
        let base = if self.dark { rgb(0x08080a, 1.0) } else { rgb(0xeceef2, 1.0) };
        Self {
            page: if native { self.bg.alpha(if self.dark { 0.7 } else { 0.6 }) } else { base },
            surface: glass.fill,
            strong: if self.dark { grey(255, 0.13) } else { rgb(0x10141c, 0.1) },
            glass: Some(glass),
            ..self
        }
    }

    pub(crate) fn of(snap: &Snapshot, system_dark: bool, reduced_transparency: bool) -> Self {
        let phone = snap.phone.as_ref().and_then(|phone| phone.appearance.as_ref());
        let look = match phone {
            Some(Appearance { theme, ink, font }) => Self::plain(*theme == ThemeName::Dark, phone_ink(ink), face(font).display),
            None => Self::plain(system_dark, None, FACES[0].display),
        };
        let mac = snap.os == OsName::Darwin;
        // Only a Mac offers the choice.
        if mac && snap.settings.look != AppLook::Liquid { look } else { look.with_glass(mac, snap.plain_glass || reduced_transparency) }
    }

    /// The window has a [`crate::lens::Lens`].
    pub(crate) fn with_lens(mut self, on: bool) -> Self {
        if let Some(glass) = &mut self.glass {
            glass.lens = on;
        }
        self
    }

    /// The same glass as with Reduce transparency: what floats is solid enough to read without a blur behind it.
    pub(crate) fn without_blur(self) -> Self {
        match self.glass {
            Some(glass) => self.with_glass(glass.native, true),
            None => self,
        }
    }

    /// The incoming banner and call card are dark with white ink whatever the theme.
    #[must_use]
    pub fn always_dark(self) -> Self {
        let look = Self::plain(true, None, self.display_weight);
        match self.glass {
            Some(glass) => look.with_glass(glass.native, !glass.blurs).with_lens(glass.lens),
            None => look,
        }
    }

    /// `text-ink/60`, `bg-ink/[0.07]`.
    pub fn ink_at(self, alpha: f32) -> Color {
        self.ink.alpha(alpha)
    }

    /// Body text of a size. Lines are 1.5 as tall as the type, as in the web app; add `.lh(..)` for tighter ones.
    pub fn style(self, size: f32) -> TextStyle {
        TextStyle::new(size, 400.0).lh(size * 1.5)
    }

    pub fn weight(self, size: f32, weight: f32) -> TextStyle {
        TextStyle::new(size, weight).lh(size * 1.5)
    }

    /// Code and logs.
    pub fn mono(self, size: f32) -> TextStyle {
        self.style(size).family(Family::Mono)
    }

    /// Big light titles: the face's display weight, tracked in a little.
    pub fn display_style(self, size: f32) -> TextStyle {
        TextStyle::new(size, self.display_weight).lh(size * 1.25).tracking(size * -0.02)
    }

    /// One line that ends in … when it runs out of room.
    pub fn text(self, size: f32, words: impl IntoTextStr) -> El {
        text(words).font(self.style(size)).color(self.ink).truncate()
    }

    /// Text that wraps.
    pub fn words(self, size: f32, words: impl IntoTextStr) -> El {
        text(words).font(self.style(size)).color(self.ink).wrap()
    }

    pub fn display(self, size: f32, words: impl IntoTextStr) -> El {
        text(words).font(self.display_style(size)).color(self.ink).truncate()
    }

    /// The window's page is the system's own glass, and a small window is its own card.
    pub fn native(self) -> bool {
        self.glass.is_some_and(|glass| glass.native)
    }

    /// The main window's ground: two wide, faint pools of the ink's light, which give the glass above something to
    /// bend. It never moves, so it costs one fill.
    pub fn canvas(self, el: El) -> El {
        let el = el.fill(self.page);
        if self.glass.is_none() {
            return el;
        }
        let light = if self.dark { self.ink } else { Color::WHITE };
        let shade = if self.dark { self.ink } else { over(self.ink_at(0.25), rgb(0x9fb0cc, 1.0)) };
        let pool = |x, y, (rx, ry): (f32, f32), color: Color| {
            let lit = rune::el().left_frac(x).top_frac(y).ml(-rx).mt(-ry).size(2.0 * rx, 2.0 * ry);
            lit.pixels(&POOL).pixels_tint(color).a11y_hidden()
        };
        let (above, below) = if self.dark { (0.105, 0.06) } else { (0.95, 0.2) };
        el.child(pool(0.12, -0.12, (900.0, 620.0), light.alpha(above))).child(pool(0.95, 1.1, (820.0, 560.0), shade.alpha(below)))
    }

    /// The lit hairline of glass. Nothing off glass.
    pub fn rim(self, el: El) -> El {
        match self.glass {
            Some(glass) => el.border_gradient(1.0, glass.rim, glass.edge),
            None => el,
        }
    }

    /// The fill of a control: buttons, pills, fields. It answers the pointer with [`Look::strong`].
    pub fn control(self, el: El) -> El {
        el.fill(self.surface).hover_fill(self.strong)
    }

    /// The box around a text field, stronger while it has the focus.
    pub fn field_box(self, el: El, focused: bool) -> El {
        let el = el.fill(self.surface).hover_fill(self.surface);
        if focused { el.border(1.0, self.ink_at(0.32)) } else { el.border(1.0, self.ink_at(0.0)) }
    }

    /// A card on the canvas: a group of rows, a note, a section of a page.
    pub fn card(self, el: El) -> El {
        match self.glass {
            Some(glass) => {
                let el = self.rim(el.fill(glass.card).gradient(glass.sheen, glass.sheen.alpha(0.0))).shadow_outside();
                if self.dark { el } else { el.box_shadow(drop(10.0, 30.0, -14.0, glass.shadow)) }
            }
            None => el.fill(self.ink_at(0.07)),
        }
    }

    /// What floats over the page: menus, popovers, the phone's panel. Opaque off glass, so it reads over anything.
    pub fn panel(self, el: El) -> El {
        match self.glass {
            Some(glass) => self.floats(el, glass.panel, glass, false),
            None => el.fill(over(self.ink_at(0.09), self.bg)).box_shadow(drop(0.0, 0.0, 1.0, self.ink_at(0.08))).box_shadow(drop(
                14.0,
                40.0,
                0.0,
                Color::BLACK.alpha(0.4),
            )),
        }
        .occludes(true)
    }

    fn floats(self, el: El, fill: Color, glass: Glass, thin: bool) -> El {
        // The lens draws its own lit rim.
        let el = if glass.blurs && glass.lens { el } else { self.rim(el) };
        let el =
            el.box_shadow(drop(2.0, 6.0, 0.0, glass.shadow.alpha(glass.shadow.a * 0.4))).box_shadow(drop(20.0, 50.0, -12.0, glass.shadow));
        match (glass.blurs, glass.lens) {
            (true, true) => lens::surface(el, fill, thin),
            (true, false) => el.fill(fill).backdrop_blur(rune::BackdropBlur::new(28.0).saturate(1.8)),
            (false, _) => el.fill(fill),
        }
    }

    /// The card of a small window of its own (the bar, a banner, a call). On a Mac the window is the glass; elsewhere
    /// nothing blurs what is behind a window, so the card is solid and the shadow falls inside the window's room.
    pub fn window_card(self, el: El) -> El {
        match self.glass {
            Some(glass) if glass.native => self.rim(el.fill(self.page)),
            Some(glass) => self
                .rim(el.fill(over(glass.panel.alpha(1.0), self.bg)).gradient(glass.sheen, glass.sheen.alpha(0.0)))
                .box_shadow(drop(0.0, 0.0, 1.0, Color::BLACK.alpha(if self.dark { 0.5 } else { 0.08 })))
                .box_shadow(drop(12.0, 36.0, -4.0, Color::BLACK.alpha(if self.dark { 0.5 } else { 0.24 }))),
            None => {
                el.fill(self.bg).box_shadow(drop(0.0, 0.0, 1.0, self.strong)).box_shadow(drop(12.0, 40.0, 0.0, Color::BLACK.alpha(0.35)))
            }
        }
    }

    /// The dark strip toasts and file work show in, whatever the theme; a glass panel on glass.
    pub fn pill_strip(self, el: El) -> El {
        match self.glass {
            Some(glass) => self.floats(el, glass.panel, glass, false),
            None => el.fill(Color::srgb(0x1c1c1e)).box_shadow(drop(10.0, 15.0, -3.0, Color::BLACK.alpha(0.1))).box_shadow(drop(
                4.0,
                6.0,
                -4.0,
                Color::BLACK.alpha(0.1),
            )),
        }
        .occludes(true)
    }

    /// Text on [`Look::pill_strip`].
    pub fn strip_ink(self) -> Color {
        if self.glass.is_some() { self.ink } else { Color::WHITE }
    }

    /// The dock floats over scrolling content.
    pub fn dock_surface(self, el: El) -> El {
        match self.glass {
            Some(glass) => self.floats(el, glass.dock, glass, true),
            None => el.fill(over(self.surface, self.bg)),
        }
        .occludes(true)
    }

    pub(crate) fn apply(self, cx: &mut Cx<Ui>) {
        cx.foreground(self.ink);
        cx.focus_ring(2.0, 2.0, self.ink_at(0.55));
        // Tab reaches every control and Return presses it, as in the Electron app.
        cx.web_focus();
        let mut help = HelpLook::system(self.dark)
            .fill(self.ink)
            .ink(self.bg)
            .ring(0.0, Color::TRANSPARENT)
            .radius(10.0)
            .padding(10.0, 6.0)
            .font(TextStyle::new(12.5, 400.0).lh(12.5 * 1.375))
            .max_width(Some(320.0))
            .gap(6.0)
            .margin(8.0)
            .delay(0.3)
            .on_focus(true)
            .fade(0.12, 0.0, 0.96)
            .arrow(5.0)
            .side(rune::Side::Top);
        help = help.shadows(self.glass.map(|glass| drop(4.0, 12.0, -4.0, glass.shadow)));
        cx.help_look(help);
    }
}

/// A pool of light as a mask, eased out to nothing. So wide and faint a gradient has only some twenty steps of colour,
/// and their edges show as rings. Grain of about one step hides them.
static POOL: LazyLock<Pixels> = LazyLock::new(|| {
    const SIDE: u32 = 512;
    const STEP: f32 = 1.0 / 16.0;
    let mut seed = 0x9e37_79b9_u32;
    let mut random = move || {
        seed ^= seed << 13;
        seed ^= seed >> 17;
        seed ^= seed << 5;
        (seed >> 8) as f32 / (1 << 24) as f32
    };
    let from_middle = |at: u32| (at as f32 + 0.5) / (SIDE as f32 / 2.0) - 1.0;
    let mut rgba = Vec::with_capacity((SIDE * SIDE * 4) as usize);
    for y in 0..SIDE {
        for x in 0..SIDE {
            let (x, y) = (from_middle(x), from_middle(y));
            let far = (x * x + y * y).sqrt().min(1.0);
            let light = (1.0 - far) * (1.0 - far) * (1.0 + 2.0 * far);
            let light = light * light.sqrt().sqrt();
            let grain = (random() + random() - 1.0) * light.min(STEP);
            rgba.extend([255, 255, 255, ((light + grain) * 255.0).round() as u8]);
        }
    }
    Pixels::from_rgba(SIDE, SIDE, rgba)
});

/// `0 y blur spread`.
pub fn drop(y: f32, blur: f32, spread: f32, color: Color) -> Shadow {
    Shadow { x: 0.0, y, blur, spread, color, inset: false }
}

/// Puts the phone's font behind every window's text. The files are in the binary; only the one in use is read.
pub(crate) fn sync_font(ui: &mut Ui, tx: &mut Tx) -> bool {
    let id = ui.snap.phone.as_ref().and_then(|phone| phone.appearance.as_ref()).map_or("system", |look| look.font.as_str());
    let face = face(id);
    if ui.font == Some(face.id) {
        return false;
    }
    if ui.font.is_none()
        && let Some(bytes) = JETBRAINS_MONO
    {
        tx.add_static_font(bytes);
    }
    ui.font = Some(face.id);
    if let Some(bytes) = face.file {
        tx.add_static_font(bytes);
    }
    if face.id == "system" {
        tx.set_font_families(system_font(), MONO);
    } else {
        tx.set_font_families(face.families, MONO);
    }
    true
}

/// The computer's own font. Linux has no font called `system-ui`: the desktop names one, and fontconfig says which
/// installed font stands in for it. Asked once; the app calls it early, on a thread, as it runs two small programs.
pub fn system_font() -> &'static str {
    static FONT: OnceLock<String> = OnceLock::new();
    FONT.get_or_init(|| desktop_font().map_or_else(|| SYSTEM.to_owned(), |font| format!("{font}, {SYSTEM}")))
}

#[cfg(target_os = "linux")]
fn desktop_font() -> Option<String> {
    let says = |program: &str, args: &[&str]| {
        let said = std::process::Command::new(program).args(args).output().ok().filter(|said| said.status.success())?;
        Some(String::from_utf8(said.stdout).ok()?.trim().to_owned()).filter(|said| !said.is_empty())
    };
    let set = says("gsettings", &["get", "org.gnome.desktop.interface", "font-name"]);
    let family = set.as_deref().map_or("system-ui", family_of);
    says("fc-match", &["-f", "%{family[0]}", family])
}

#[cfg(not(target_os = "linux"))]
fn desktop_font() -> Option<String> {
    None
}

/// `'Ubuntu Sans 11'` is the font Ubuntu Sans.
#[cfg(any(target_os = "linux", test))]
fn family_of(setting: &str) -> &str {
    let name = setting.trim_matches('\'');
    let family = name.rsplit_once(' ').filter(|(_, size)| size.parse::<f32>().is_ok()).map_or(name, |(family, _)| family);
    if family.is_empty() || family.starts_with('-') { "system-ui" } else { family }
}

#[cfg(test)]
mod tests {
    use super::family_of;

    #[test]
    fn a_desktop_font_setting_loses_its_size() {
        assert_eq!(family_of("'Ubuntu Sans 11'"), "Ubuntu Sans");
        assert_eq!(family_of("'Cantarell'"), "Cantarell");
        assert_eq!(family_of("''"), "system-ui");
    }
}
