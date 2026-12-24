//! Full-size look at phone photos and files over the whole window: arrows step, Escape closes. A picture opens out of
//! the tile it was on and goes back to it.
//!
//! Any page can open it: [`open`] with a [`Viewing`]. The shell draws it once, as an overlay with [`layer`].

mod image;
mod video;
mod zoom;

use std::cell::RefCell;
use std::path::PathBuf;
use std::rc::Rc;
use std::time::Duration;

use calm_logic::items::Preview;
use calm_types::bridge::{ImageId, ItemText, OsName, PhoneItem};
use calm_types::{Action, View, WindowKind};
use calm_ui::icons::*;
use calm_ui::item_menu::ItemMenu;
use calm_ui::kit::Parts;
use calm_ui::{Look, Page, Ui, motion};
use rune::{
    Align, Anim, Color, Curve, Cx, Easing, El, Icon, Key, KeyEvent, Live, Pixels, PointerPress, ScrollSpec, Transition, Tx, col, el, row,
};

use zoom::Zoom;

#[derive(Clone, Debug, PartialEq)]
pub struct ViewerEntry {
    /// Names it apart from the others, and joins it to its tile ([`flight`]).
    pub key: String,
    pub item: PhoneItem,
    pub preview: Preview,
    /// One line under the name: when, how big.
    pub detail: String,
    /// The small picture shown while the full one comes.
    pub thumb: Option<ImageId>,
    /// Width and height, when the phone said them.
    pub size: Option<(u32, u32)>,
}

impl ViewerEntry {
    fn name(&self) -> &str {
        match &self.item {
            PhoneItem::Photo { name, .. } | PhoneItem::Video { name, .. } => name,
            PhoneItem::File(file) => &file.name,
        }
    }
}

/// A page keeps the entries it made of its list for as long as that is the same list.
pub(crate) type EntriesOf<T> = RefCell<Option<(Rc<T>, Rc<[ViewerEntry]>)>>;
type Entries = Rc<dyn Fn(&Ui) -> Rc<[ViewerEntry]>>;
type OnEntry = Rc<dyn Fn(&mut Ui, &mut Tx, &ViewerEntry)>;

/// What to look at: the list as it stands at any moment, and which of it.
pub struct Viewing {
    entries: Entries,
    key: String,
    save: Option<OnEntry>,
    delete: Option<OnEntry>,
}

impl Viewing {
    /// `entries` runs on every frame, so keep the list and hand out the same `Rc`. One that leaves the list makes way
    /// for the next; the viewer closes when there is none.
    pub fn new(key: impl Into<String>, entries: impl Fn(&Ui) -> Rc<[ViewerEntry]> + 'static) -> Self {
        Self { entries: Rc::new(entries), key: key.into(), save: None, delete: None }
    }

    /// Saves to the computer the page's own way.
    #[must_use]
    pub fn on_save(mut self, run: impl Fn(&mut Ui, &mut Tx, &ViewerEntry) + 'static) -> Self {
        self.save = Some(Rc::new(run));
        self
    }

    /// Offered in the right-click menu when the page can delete.
    #[must_use]
    pub fn on_delete(mut self, run: impl Fn(&mut Ui, &mut Tx, &ViewerEntry) + 'static) -> Self {
        self.delete = Some(Rc::new(run));
        self
    }
}

#[derive(Default)]
pub struct Viewer {
    open: Option<Open>,
    /// Counts what was put on the stage, so an answer that comes late is known to be.
    made: u32,
}

impl Page for Viewer {}

struct Open {
    of: Viewing,
    index: usize,
    /// Where it was opened: on another page or phone it is not there.
    on: (View, u32, Option<String>),
    /// The picture and its tile are one thing that moves between them. Off for a moment while stepping, or the
    /// pictures would fly across each other.
    joined: bool,
    /// On its way from the tile, cut to round corners. Not after that, or a zoomed picture would be cut too.
    flying: bool,
    /// Which way the last step went: 1 to the next, -1 to the one before, 0 when it opened.
    turn: f32,
    /// Only the video, over the whole screen.
    full: bool,
    stage: Stage,
}

/// What is known of the entry on show.
struct Stage {
    key: String,
    made: u32,
    body: Body,
    zoom: Zoom,
    scale: Live<f32>,
    pan: Live<[f32; 2]>,
    /// Where the picture was when a hand took hold of it.
    panned_from: Option<(f32, f32)>,
    /// Open on computer was pressed, and the file is coming.
    opening: bool,
}

enum Body {
    Waiting,
    Picture { pixels: Pixels, path: PathBuf },
    Text(ItemText),
    Video(video::Playing),
    Failed(&'static str),
}

impl Stage {
    fn new(key: String, made: u32) -> Self {
        let (scale, pan) = (Live::new(1.0), Live::new([0.0, 0.0]));
        Self { key, made, body: Body::Waiting, zoom: Zoom::FIT, scale, pan, panned_from: None, opening: false }
    }
}

/// A picture has the whole window but for this; what floats is as far from the picture's own edge.
const EDGE: f32 = 12.0;
const FLOAT: f32 = 2.0 * EDGE;
const ROUND: f32 = 14.0;
/// The glass over the picture, and the buttons in it.
const BAR: f32 = 44.0;
const BUTTON: f32 = 36.0;
/// Where a document lies: clear of the bar and the arrows.
const HEADER: f32 = FLOAT + BAR + EDGE;
const SIDE: f32 = FLOAT + BAR + 16.0;
const BELOW: f32 = 24.0;

fn inside((w, h): (f32, f32)) -> (f32, f32) {
    ((w - 2.0 * EDGE).max(1.0), (h - 2.0 * EDGE).max(1.0))
}

fn place(ui: &Ui) -> (View, u32, Option<String>) {
    (ui.view, ui.visit, ui.phone().map(|phone| phone.id.clone()))
}

/// The list and which of it shows, while the viewer is up.
fn shown(ui: &Ui) -> Option<(&Open, Rc<[ViewerEntry]>, usize)> {
    let open = ui.page::<Viewer>().open.as_ref().filter(|open| open.on == place(ui))?;
    let entries = (open.of.entries)(ui);
    let index = entries.iter().position(|entry| entry.key == open.of.key).unwrap_or(open.index);
    (index < entries.len()).then_some((open, entries, index))
}

pub fn open(ui: &mut Ui, tx: &mut Tx, of: Viewing) {
    let index = (of.entries)(ui).iter().position(|entry| entry.key == of.key).unwrap_or(0);
    let on = place(ui);
    let viewer = ui.page_mut::<Viewer>();
    let stage = Stage::new(String::new(), viewer.made);
    viewer.open = Some(Open { of, index, on, joined: true, flying: true, turn: 0.0, full: false, stage });
    ui.after(tx, Duration::from_millis(600), |ui, _| landed(ui));
    tx.blur();
    tx.animated();
}

pub fn close(ui: &mut Ui, tx: &mut Tx) {
    if let Some(open) = ui.page_mut::<Viewer>().open.take()
        && open.full
    {
        tx.set_full_screen(false);
    }
    tx.animated();
}

pub fn is_open(ui: &Ui) -> bool {
    shown(ui).is_some()
}

/// Joins a tile's picture to the viewer's, so one moves into the other. `picture` draws it; it is left out while the
/// viewer has it.
pub fn flight(ui: &Ui, key: &str, place: El, picture: impl FnOnce() -> El) -> El {
    match shown(ui) {
        None => place.child(joined(key, picture())),
        Some((open, entries, index)) if open.joined && entries[index].key == key => place,
        Some(_) => place.child(picture()),
    }
}

fn landed(ui: &mut Ui) {
    if let Some(open) = &mut ui.page_mut::<Viewer>().open {
        open.flying = false;
    }
}

/// The viewer's end of it: under what floats, as the picture is once it is there.
fn taken(key: &str, el: El) -> El {
    joined(key, el).matched_in_place()
}

fn joined(key: &str, el: El) -> El {
    el.matched(format!("viewer-{key}")).matched_motion(motion::sheet())
}

fn step(ui: &mut Ui, tx: &mut Tx, by: isize) {
    let Some((_, entries, index)) = shown(ui) else { return };
    let Some((index, entry)) = index.checked_add_signed(by).and_then(|index| Some((index, entries.get(index)?))) else { return };
    let key = entry.key.clone();
    let Some(open) = &mut ui.page_mut::<Viewer>().open else { return };
    (open.of.key, open.index, open.joined, open.turn) = (key.clone(), index, false, by as f32);
    // Past the step's own motion.
    ui.after(tx, Duration::from_millis(300), move |ui, _| {
        if let Some(open) = ui.page_mut::<Viewer>().open.as_mut().filter(|open| open.of.key == key) {
            open.joined = true;
        }
    });
}

/// The stage of an entry came on: get what it shows.
fn load(ui: &mut Ui, tx: &mut Tx, index: usize, entry: &ViewerEntry) {
    let viewer = ui.page_mut::<Viewer>();
    viewer.made += 1;
    let made = viewer.made;
    let Some(open) = &mut viewer.open else { return };
    (open.of.key, open.index) = (entry.key.clone(), index);
    open.stage = Stage::new(entry.key.clone(), made);
    match entry.preview {
        Preview::Image => image::load(ui, made, entry),
        Preview::Video => video::load(ui, tx, made, entry),
        Preview::Text => ui.ask(
            WindowKind::Main,
            |reply| Action::ItemText { item: entry.item.clone(), reply },
            move |ui, _, text| put(ui, made, text.map_or(Body::Failed("Could not load this file"), Body::Text)),
        ),
        // Rune has no reader for PDFs.
        Preview::Pdf | Preview::None => put(ui, made, Body::Failed("No preview")),
    }
}

/// The stage it was asked for, unless another took its place.
fn stage_mut(ui: &mut Ui, made: u32) -> Option<&mut Stage> {
    ui.page_mut::<Viewer>().open.as_mut().map(|open| &mut open.stage).filter(|stage| stage.made == made)
}

fn put(ui: &mut Ui, made: u32, body: Body) {
    if let Some(stage) = stage_mut(ui, made) {
        stage.body = body;
    }
}

fn save(ui: &mut Ui, tx: &mut Tx, entry: &ViewerEntry) {
    match ui.page::<Viewer>().open.as_ref().and_then(|open| open.of.save.clone()) {
        Some(save) => save(ui, tx, entry),
        None => ui.save_item(WindowKind::Main, entry.item.clone()),
    }
}

fn open_outside(ui: &mut Ui, entry: &ViewerEntry) {
    let item = entry.item.clone();
    ui.ask(WindowKind::Main, |reply| Action::ItemOpen { item, reply }, |_, _, _| {});
}

fn keys(ui: &mut Ui, event: &KeyEvent, tx: &mut Tx) -> bool {
    let Some((open, ..)) = shown(ui) else { return false };
    let full = open.full;
    let playing = matches!(open.stage.body, Body::Video(_));
    // A focused player seeks with the arrows and plays with Space itself.
    if playing && event.key != Key::Escape && tx.focused().is_some_and(|key| key.starts_with(video::KEYS)) {
        return false;
    }
    match &event.key {
        Key::Text(space) if space == " " && playing => video::toggle(ui, tx),
        Key::Escape if full => video::set_full(ui, tx, false),
        Key::Text(space) if space == " " => close(ui, tx),
        Key::Escape => close(ui, tx),
        Key::Left => step(ui, tx, -1),
        Key::Right => step(ui, tx, 1),
        _ => return false,
    }
    true
}

fn open_menu(ui: &mut Ui, at: PointerPress, tx: &mut Tx) {
    let Some((open, entries, index)) = shown(ui) else { return };
    let entry = entries[index].clone();
    let (save, delete) = (open.of.save.clone(), open.of.delete.clone());
    ui.open_menu(WindowKind::Main, tx, at, move |ui| {
        let mut menu = ItemMenu::new(&entry.item);
        if let Some(save) = save.clone() {
            let entry = entry.clone();
            menu = menu.on_save(move |ui, tx| save(ui, tx, &entry));
        }
        if let Some(delete) = delete.clone() {
            let entry = entry.clone();
            menu = menu.on_delete(move |ui, tx| delete(ui, tx, &entry));
        }
        menu.items(ui)
    });
}

/// For [`calm_ui::shell::Shell::overlay`].
pub fn layer(ui: &Ui, cx: &mut Cx<Ui>) -> Option<El> {
    let (open, entries, index) = shown(ui)?;
    let look = ui.look(cx);
    let entry = &entries[index];
    let (w, h) = cx.window_size();
    let full = open.full;
    // The stage of the entry before is still there until this one has mounted.
    let waiting = Stage::new(String::new(), 0);
    let stage = if open.stage.key == entry.key { &open.stage } else { &waiting };
    let seen = matches!(entry.preview, Preview::Image | Preview::Video) && !matches!(stage.body, Body::Failed(_));
    let area = if seen { (w, h) } else { ((w - 2.0 * SIDE).max(1.0), (h - HEADER - BELOW).max(1.0)) };
    let body = match (&stage.body, entry.preview) {
        (Body::Failed(why), _) => no_preview(look, entry, stage, why),
        (_, Preview::Image) => image::view(ui, look, entry, stage, area, open.joined, open.flying),
        (_, Preview::Video) => video::view(ui, look, entry, stage, area, open.joined, full),
        (Body::Text(text), _) => text_card(look, text, area),
        _ => el().w_full().h_full().maybe(Some(loading(look, "Loading"))),
    };
    let loads = entry.clone();
    let turn = open.turn;
    let comes = match turn {
        // It comes out of its tile, and would be faint on the way if this faded in.
        0.0 if seen => Transition::none(),
        0.0 => Transition::scale(0.98).combined(Transition::opacity()),
        _ => Transition::offset(44.0 * turn, 0.0).combined(Transition::opacity()),
    };
    let content = el()
        .key(format!("stage-{}", entry.key))
        .pin(Some(0.0), Some(0.0), Some(0.0), Some(0.0))
        .when(!seen, |el| el.px(SIDE).pt(HEADER).pb(BELOW))
        .center()
        .transition(comes)
        .transition_motion(motion::sheet(), Curve::tween(0.1, Easing::EASE_IN))
        .transition_opacity_motion(motion::fade_in(), Curve::tween(0.1, Easing::EASE_IN))
        .on_mount(move |ui: &mut Ui, tx| load(ui, tx, index, &loads))
        .child(body);
    let arrow = |glyph, label: &'static str, by: isize, left: Option<f32>, right: Option<f32>| {
        let button = round(look, glyph, label).key(format!("viewer-{}", label.to_lowercase()));
        let button = button.on_press(move |ui: &mut Ui, tx: &mut Tx| step(ui, tx, by));
        motion::fade(floating(look).key(format!("arrow-{by}")).pin(left, Some(((h - BAR) / 2.0).max(0.0)), right, None).child(button))
    };
    let room = el()
        .key("viewer-room")
        .transition(Transition::none())
        .pin(Some(0.0), Some(0.0), Some(0.0), Some(0.0))
        .on_secondary_press(open_menu)
        .child(
            el().pin(Some(0.0), Some(0.0), Some(0.0), Some(0.0))
                .transition(Transition::none())
                .child_exit(Transition::offset(-28.0 * turn, 0.0).combined(Transition::opacity()))
                .child(content),
        )
        .maybe((index > 0 && !full).then(|| arrow(&ARROW_LEFT_01, "Previous", -1, Some(FLOAT), None)))
        .maybe((index + 1 < entries.len() && !full).then(|| arrow(&ARROW_RIGHT_01, "Next", 1, None, Some(FLOAT))));
    // Solid, so nothing of the page is drawn under a picture.
    let ground = match full {
        true => Color::BLACK,
        false if look.native() => look.bg,
        false => look.page,
    };
    let window = el()
        .key("viewer")
        .pin(Some(0.0), Some(0.0), Some(0.0), Some(0.0))
        .paint_order(40)
        .occludes(true)
        .role("group")
        .label(entry.name())
        .key_layer(keys)
        // Its parts come in by themselves and go together.
        .transition(Transition::opacity())
        .transition_motion(Anim::INSTANT, motion::fade_out())
        .transition_opacity_motion(Anim::INSTANT, motion::fade_out());
    let ground = el()
        .key("viewer-ground")
        .pin(Some(0.0), Some(0.0), Some(0.0), Some(0.0))
        .fill(ground)
        .when(look.native() && !full, |ground| ground.radius(calm_ui::theme::WINDOW_RADIUS));
    let header = (!full).then(|| motion::fade(header(ui, look, entry, index, entries.len())));
    Some(window.child(motion::fade(ground)).maybe(header).child(room))
}

/// Glass over the picture, for a row of round buttons or words.
fn floating(look: Look) -> El {
    look.pill_strip(row().h(BAR).radius(BAR / 2.0).px((BAR - BUTTON) / 2.0).gap(2.0).center_y())
}

fn round(look: Look, glyph: &'static Icon, label: &str) -> El {
    let ink = look.strip_ink();
    motion::pressable(el().size(BUTTON, BUTTON).radius(BUTTON / 2.0).center())
        .hover_fill(ink.alpha(0.1))
        .role("button")
        .label(label)
        .help(label)
        .child(look.icon(glyph, 18.0).color(ink))
}

fn header(ui: &Ui, look: Look, entry: &ViewerEntry, index: usize, count: usize) -> El {
    let of = if count > 1 { format!("{} of {count} · ", index + 1) } else { String::new() };
    let button = |glyph, label: &str, run: fn(&mut Ui, &mut Tx, &ViewerEntry)| {
        let entry = entry.clone();
        round(look, glyph, label)
            .key(format!("viewer-{}", label.to_lowercase().replace(' ', "-")))
            .on_press(move |ui: &mut Ui, tx: &mut Tx| run(ui, tx, &entry))
    };
    let copy = match entry.preview {
        Preview::Image => Some(button(&COPY_01, "Copy image", |ui, _, entry| {
            let item = entry.item.clone();
            ui.ask(WindowKind::Main, |reply| Action::ItemCopyImage { item, reply }, |_, _, _| {});
        })),
        Preview::Video if ui.can_copy_files() => {
            Some(button(&COPY_01, "Copy video", |ui, _, entry| ui.copy_items(WindowKind::Main, vec![entry.item.clone()])))
        }
        _ => None,
    };
    let ink = look.strip_ink();
    let line = |size: f32, words: String| look.text(size, words).font(look.style(size).lh(size * 1.3));
    let words = col()
        .min_w(0.0)
        .shrink()
        .px(14.0)
        .child(line(13.5, entry.name().to_owned()).font(look.weight(13.5, 500.0).lh(17.5)).color(ink))
        .child(line(12.0, format!("{of}{}", entry.detail)).color(ink.alpha(0.65)));
    let buttons = floating(look)
        .maybe(copy)
        .child(button(&DOWNLOAD_04, "Save to computer", save))
        .maybe(
            (entry.preview != Preview::Image).then(|| button(&LINK_SQUARE_02, "Open on computer", |ui, _, entry| open_outside(ui, entry))),
        )
        .child(button(&CANCEL_01, "Close", |ui, tx, _| close(ui, tx)));
    let lights = ui.snap.os == OsName::Darwin;
    row()
        .key("viewer-bar")
        // On one line with a Mac's window buttons, and clear of them.
        .pin(Some(0.0), Some(0.0), Some(0.0), None)
        .paint_order(1)
        .pt(if lights { EDGE } else { FLOAT })
        .gap(12.0)
        .center_y()
        .justify_between()
        .pl(if lights { 88.0 } else { FLOAT })
        .pr(FLOAT)
        .window_drag()
        .child(floating(look).min_w(0.0).shrink().child(words))
        .child(buttons)
}

fn loading(look: Look, words: &'static str) -> El {
    let words = look.text(13.0, words).color(look.strip_ink());
    let strip = look.pill_strip(row().h(32.0).radius(16.0).px(14.0).center_y()).child(words);
    // A photo that is here already comes at once, and this never shows.
    motion::fade(row().key("viewer-loading").pin(Some(0.0), None, Some(0.0), Some(24.0)).justify_center())
        .enter_delay(0.25)
        .role("status")
        .child(strip)
}

fn text_card(look: Look, text: &ItemText, (w, h): (f32, f32)) -> El {
    let style = look.mono(12.5).lh(12.5 * 1.625);
    let words = |words: String| rune::text(words).font(style).color(look.ink).wrap().selectable(true);
    let card = col()
        .key("viewer-text")
        .w(w.min(896.0))
        .max_h(h)
        .min_h(0.0)
        .scroll(ScrollSpec::default())
        .padding(24.0)
        .radius(20.0)
        .child(words(text.text.clone()).w_full())
        .maybe(text.cut.then(|| words("Showing the start of this file.".into()).color(look.muted).pt(16.0)));
    col().w_full().h_full().items_center().child(look.card(card))
}

fn no_preview(look: Look, entry: &ViewerEntry, stage: &Stage, label: &'static str) -> El {
    let (item, made, opening) = (entry.item.clone(), stage.made, stage.opening);
    let open = look.pill(if opening { "Getting it" } else { "Open on computer" }).key("viewer-open").press_if(
        !opening,
        move |ui: &mut Ui, _: &mut Tx| {
            if let Some(stage) = stage_mut(ui, made) {
                stage.opening = true;
            }
            let item = item.clone();
            ui.ask(
                WindowKind::Main,
                |reply| Action::ItemOpen { item, reply },
                move |ui, _, _| {
                    if let Some(stage) = stage_mut(ui, made) {
                        stage.opening = false;
                    }
                },
            );
        },
    );
    col()
        .key("viewer-none")
        .w_full()
        .h_full()
        .center()
        .gap(12.0)
        .child(look.icon(&FILE_01, 56.0).color(look.muted).icon_stroke_scale(0.8))
        .child(look.words(15.0, label).align(Align::Center))
        .child(open)
}
