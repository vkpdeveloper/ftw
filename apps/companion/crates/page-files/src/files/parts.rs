//! A file as a row or a tile, and the small controls around the list.

use std::time::Duration;

use calm_logic::format::{bytes_label, short_date};
use calm_logic::items::{Preview, preview_of};
use calm_types::Millis;
use calm_types::protocol::PhoneEntry;
use calm_ui::icons::*;
use calm_ui::kit::{Parts, media, settles};
use calm_ui::{Look, Ui, motion};
use rune::{Align, Beat, Color, Easing, El, Icon, Sequence, Shadow, SurfaceFit, TextEdit, Tx, col, el, row};

use super::list::{Row, pictured, thumb_of};
use super::{Files, Renaming, cell_key, click, drag, fetched_early, menu, open, work};
use crate::ready::{HOVER_WAIT, hovered, prefetch};
use crate::viewer;

const AUDIO: [&str; 8] = ["mp3", "m4a", "aac", "ogg", "opus", "wav", "flac", "amr"];
const ARCHIVE: [&str; 6] = ["zip", "rar", "7z", "tar", "gz", "tgz"];

pub const ROW: f32 = 40.0;
/// Under a tile's square: its name and the line below.
pub const TILE_WORDS: f32 = 45.0;
pub const RENAME: &str = "rename";

pub fn icon_of(entry: &PhoneEntry) -> &'static Icon {
    if entry.dir {
        return &FOLDER_01;
    }
    let ext = entry.name.rsplit('.').next().unwrap_or_default().to_lowercase();
    match preview_of(&entry.name, entry.mime.as_deref()) {
        _ if AUDIO.contains(&ext.as_str()) => &MUSIC_NOTE_01,
        _ if ARCHIVE.contains(&ext.as_str()) => &ZIP_01,
        _ if ext == "apk" => &ANDROID,
        Preview::Image => &IMAGE_01,
        Preview::Video => &VIDEO_01,
        Preview::Pdf => &PDF_01,
        Preview::Text => &TXT_01,
        Preview::None => &FILE_01,
    }
}

pub fn date_label(time: Millis, now: Millis) -> String {
    if time == 0 { String::new() } else { short_date(time, now) }
}

/// A line of `width` just inside the edge.
pub fn ring(el: El, width: f32, color: Color) -> El {
    el.box_shadow(Shadow { x: 0.0, y: 0.0, blur: 0.0, spread: width, color, inset: true })
}

/// A drop would go in here. It blinks twice just before the folder opens, as Finder's do.
pub fn aim(look: Look, radius: f32) -> El {
    const BLINK: &[Beat] = &[
        Beat::new(0.0),
        Beat::new(0.065).opacity(0.0).easing(Easing::LINEAR),
        Beat::new(0.13).easing(Easing::LINEAR),
        Beat::new(0.195).opacity(0.0).easing(Easing::LINEAR),
        Beat::new(0.26).easing(Easing::LINEAR),
    ];
    let mark = el().key("aim").pin(Some(0.0), Some(0.0), Some(0.0), Some(0.0)).radius(radius).fill(look.ink_at(0.14)).a11y_hidden();
    ring(mark, 2.0, look.ink_at(0.6)).sequence(Sequence::new(BLINK).delay(0.49).release())
}

/// What a row or tile is drawn with, the same for all of them.
#[derive(Clone, Copy)]
pub struct Cells {
    pub look: Look,
    pub now: Millis,
    /// The phone draws small pictures.
    pub thumbs: bool,
    /// Folders take drops here.
    pub drops: bool,
    /// The middle column has room.
    pub wide: bool,
}

impl Cells {
    /// What both views of a file do.
    fn cell(self, ui: &Ui, el: El, of: &Row) -> El {
        let page = ui.page::<Files>();
        let key = || of.key.clone();
        let (pressed, opened, rested, held, asked) = (key(), key(), key(), key(), key());
        let renaming = page.renaming.as_ref().is_some_and(|renaming| renaming.key == of.key);
        let el = el
            .key(cell_key(&of.key))
            .role("option")
            .a11y_selected(page.selected.contains(&of.key))
            .focusable(true)
            .on_press(move |ui: &mut Ui, tx: &mut Tx| {
                let mods = tx.mods();
                click(ui, tx, &pressed, mods);
            })
            .on_double_press(move |ui: &mut Ui, tx: &mut Tx| open(ui, tx, &opened))
            .hover_delays(HOVER_WAIT, Duration::ZERO)
            .on_hover_change(move |ui: &mut Ui, inside, tx| {
                tx.live_only();
                let item = if inside { fetched_early(ui, &rested) } else { None };
                hovered(ui, item);
            })
            .on_pressing_change(move |ui: &mut Ui, down, tx| {
                tx.live_only();
                if down && let Some(item) = fetched_early(ui, &held) {
                    prefetch(ui, item);
                }
            })
            .on_secondary_press(move |ui: &mut Ui, at, tx: &mut Tx| menu::open_for(ui, tx, at, &asked));
        let el = if renaming { el } else { drag::source(ui, self.look, el, &of.key) };
        if self.drops && of.entry.dir { drag::target(el, &of.entry.path) } else { el }
    }

    /// The phone's small picture of a photo or video once it scrolls near; the file's icon until then and for the rest.
    fn thumb(self, ui: &Ui, of: &Row, side: f32, radius: f32, size: f32) -> El {
        let place = el().size(side, side).radius(radius).clip_rounded(radius).center();
        let glyph = || {
            let glyph = self.look.icon(icon_of(&of.entry), size).color(self.look.ink_at(if of.entry.dir { 0.8 } else { 0.5 }));
            if size > 24.0 { glyph.icon_stroke_scale(0.8) } else { glyph }
        };
        if !(self.thumbs && pictured(&of.entry)) {
            return place.child(glyph());
        }
        match ui.image(&thumb_of(&of.entry)) {
            Some(picture) => viewer::flight(ui, &of.key, place, || {
                el().size(side, side).radius(radius).clip_rounded(radius).child(media::shown(&picture, SurfaceFit::Fill))
            }),
            None => settles(place.child(glyph())),
        }
    }

    fn away(self, ui: &Ui, of: &Row) -> Option<String> {
        of.away.then(|| calm_logic::filenav::where_label(&super::roots(ui), &of.entry.path))
    }

    /// `beside`: the rows above and under it are picked. Picked rows next to each other are one shape.
    pub fn row(self, ui: &Ui, of: &Row, beside: [bool; 2]) -> El {
        let look = self.look;
        let page = ui.page::<Files>();
        let entry = &of.entry;
        let selected = page.selected.contains(&of.key);
        let aimed = drag::aimed(ui) == Some(&entry.path) && entry.dir;
        let name = match page.renaming.as_ref().filter(|renaming| renaming.key == of.key) {
            Some(renaming) => rename_field(look, renaming, 13.5).grow(1.0),
            None => row()
                .min_w(0.0)
                .grow(1.0)
                .gap(10.0)
                .items_baseline()
                .child(look.text(13.5, entry.name.clone()).min_w(0.0).shrink().help_when_truncated(entry.name.clone()))
                .maybe(self.away(ui, of).map(|place| look.text(12.0, place).color(look.muted).min_w(0.0).shrink())),
        };
        let middle = match of.share {
            None => look.text(13.0, date_label(of.time, self.now)).color(look.muted).w(132.0),
            Some(share) => el()
                .w(132.0)
                .h(6.0)
                .radius(3.0)
                .clip_rounded(3.0)
                .fill(look.ink_at(0.08))
                .child(el().h_full().radius(3.0).w_frac(share.max(0.01)).fill(look.ink_at(0.6)))
                .a11y_hidden(),
        };
        let size = if entry.dir && of.share.is_none() { String::new() } else { bytes_label(entry.size) };
        let line = row()
            .w_full()
            .h(ROW)
            .px(12.0)
            .gap(16.0)
            .radius(12.0)
            .center_y()
            .when(selected, |el| {
                let [top, bottom] = beside.map(|joins| if joins { 0.0 } else { 12.0 });
                el.fill(look.strong).corners([top, top, bottom, bottom])
            })
            .when(!selected && !aimed, |el| el.hover_fill(look.ink_at(0.05)))
            .maybe(aimed.then(|| aim(look, 12.0)))
            .child(row().grow(1.0).min_w(0.0).gap(12.0).center_y().child(self.thumb(ui, of, 28.0, 7.0, 20.0)).child(name))
            .maybe(self.wide.then_some(middle))
            .child(digits(look.text(13.0, size)).color(look.muted).w(76.0).align(Align::End));
        self.cell(ui, line, of)
    }

    pub fn tile(self, ui: &Ui, of: &Row, side: f32) -> El {
        let look = self.look;
        let page = ui.page::<Files>();
        let entry = &of.entry;
        let selected = page.selected.contains(&of.key);
        let aimed = drag::aimed(ui) == Some(&entry.path) && entry.dir;
        let video = self.thumbs && pictured(entry) && entry.mime.as_deref().is_some_and(|mime| mime.starts_with("video/"));
        let square = el()
            .size(side, side)
            .radius(16.0)
            .fill(look.ink_at(if selected { 0.12 } else { 0.05 }))
            .when(!selected && !aimed, |el| el.group_fill(look.ink_at(0.08)))
            .child(self.thumb(ui, of, side, 16.0, if entry.dir { 44.0 } else { 34.0 }))
            .maybe(video.then(|| {
                let glyph = look.icon(&PLAY, 12.0).color(Color::WHITE).icon_stroke_scale(1.33);
                el().pin(Some(8.0), None, None, Some(8.0))
                    .size(24.0, 24.0)
                    .radius(12.0)
                    .center()
                    .fill(Color::BLACK.alpha(0.55))
                    .child(glyph)
            }))
            .maybe(aimed.then(|| aim(look, 16.0)))
            .maybe(selected.then(|| {
                let whole = el().pin(Some(0.0), Some(0.0), Some(0.0), Some(0.0)).radius(16.0).a11y_hidden();
                // Inside the tile, over the picture: the ink outside, a line of the page's colour within it. The later
                // ring is drawn over the one before.
                ring(ring(whole, 4.0, look.bg), 2.5, look.ink)
            }));
        let name = match page.renaming.as_ref().filter(|renaming| renaming.key == of.key) {
            Some(renaming) => rename_field(look, renaming, 13.5).w_full(),
            // One line, cut in the middle: the end of a photo's name is what tells it from the next.
            None => {
                let style = look.style(12.5).lh(12.5 * 1.375);
                look.text(12.5, entry.name.clone()).font(style).truncate_middle().w_full().align(Align::Center)
            }
        };
        let under = self.away(ui, of).unwrap_or_else(|| if entry.dir { String::new() } else { bytes_label(entry.size) });
        let words = col()
            .w_full()
            .px(4.0)
            .pt(8.0)
            .child(name)
            .child(look.text(11.5, under).color(look.muted).w_full().align(Align::Center).pt(2.0));
        let tile = col().w(side).h(side + TILE_WORDS).hover_group().help(entry.name.clone()).child(square).child(words);
        self.cell(ui, tile, of)
    }
}

/// Figures of one width, so a column of them lines up.
pub fn digits(el: El) -> El {
    el.font_features([(*b"tnum", 1)])
}

/// Enter keeps the name and so does leaving it; Escape, in the page's keys, brings the old one back.
fn rename_field(look: Look, renaming: &Renaming, size: f32) -> El {
    fn edit(ui: &mut Ui) -> &mut TextEdit {
        let Files { renaming, renamed, .. } = ui.page_mut();
        renaming.as_mut().map_or(renamed, |renaming| &mut renaming.edit)
    }
    let field = look
        .field_input(&renaming.edit, look.style(size), RENAME, "Name", edit)
        .w_full()
        .px(8.0)
        .py(4.0)
        .radius(14.0)
        .fill(look.strong)
        .on_submit(|ui: &mut Ui, _| work::rename_done(ui))
        .on_focus_change(|ui: &mut Ui, on, _| {
            if !on {
                work::rename_done(ui)
            }
        })
        .on_mount(|_: &mut Ui, tx| tx.focus(RENAME, false))
        // A drag in it picks text, not the file.
        .on_press(|_: &mut Ui| {});
    el().min_w(0.0).ml(-8.0).child(field)
}

pub fn section_label(look: Look, title: &str, first: bool) -> El {
    look.text(12.0, title.to_owned()).color(look.muted).px(12.0).pb(6.0).pt(if first { 8.0 } else { 16.0 })
}

/// One action of the strip above the dock, named on a wide window.
pub fn foot_button(look: Look, glyph: &'static Icon, label: &'static str, named: bool, run: impl Fn(&mut Ui, &mut Tx) + 'static) -> El {
    let ink = look.strip_ink();
    motion::pressable(row().key(format!("foot-{label}")).h(34.0).px(12.0).gap(8.0).radius(17.0).center_y())
        .hover_fill(ink.alpha(0.1))
        .role("button")
        .label(label)
        .help(label)
        .child(look.icon(glyph, 17.0).color(ink))
        .maybe(named.then(|| look.text(13.5, label).color(ink)))
        .on_press(move |ui: &mut Ui, tx: &mut Tx| run(ui, tx))
}
