//! Photos: the phone's latest photos and videos, to look at, save, and drag into any app.

use std::cell::RefCell;
use std::rc::Rc;
use std::time::Duration;

use calm_logic::format::{bytes_label, duration_label};
use calm_logic::items::Preview;
use calm_logic::phoneerrors::phone_error_words;
use calm_logic::time::clock;
use calm_types::bridge::{ImageId, PhoneItem, Refused};
use calm_types::protocol::{Feature, Photo};
use calm_types::requests::{Photos as PhotoList, PhotosRecent, Request};
use calm_types::{Millis, Snapshot, View, WindowKind};
use calm_ui::icons::DOWNLOAD_04;
use calm_ui::item_menu::ItemMenu;
use calm_ui::kit::{Parts, Skeleton};
use calm_ui::shell::PageSpec;
use calm_ui::{Load, Look, Page, Ui, motion, now};
use rune::{Color, Cursor, Cx, El, GrowthSpec, PointerPress, Tx, el, row};

use crate::ready::{HOVER_WAIT, drag_or_fetch, hovered, prefetch};
use crate::viewer::{self, EntriesOf, ViewerEntry, Viewing};

pub const PAGE: PageSpec = PageSpec::new(View::Photos, view);

const STEP: u32 = 60;
const TILE: f32 = 150.0;
const GAP: f32 = 8.0;
/// The widest the page grows, and the room beside it.
const WIDEST: f32 = 1024.0;
const SIDES: f32 = 48.0;

pub struct Photos {
    limit: u32,
    /// "Show more" asks again with a bigger limit; the shorter list stays up until that answers.
    kept: RefCell<Option<Rc<PhotoList>>>,
    /// Try again was pressed: a second press would ask twice, and a late failure could replace a good answer.
    trying: bool,
    /// How the last try went wrong, newer than the kept answer.
    failed: Option<Refused>,
    /// The list as the viewer takes it, with the answer it was made from.
    entries: EntriesOf<PhotoList>,
}

impl Default for Photos {
    fn default() -> Self {
        Self { limit: STEP, kept: RefCell::default(), trying: false, failed: None, entries: RefCell::default() }
    }
}

impl Page for Photos {
    fn on_state(ui: &mut Ui, before: &Snapshot, _: &mut Tx) {
        if before.phone.as_ref().map(|phone| &phone.id) != ui.phone().map(|phone| &phone.id) {
            *ui.page_mut::<Self>() = Self::default();
        }
    }
}

fn is_video(photo: &Photo) -> bool {
    photo.kind.as_deref() == Some("video")
}

fn item_of(photo: &Photo) -> PhoneItem {
    let (id, name) = (photo.id.clone(), photo.name.clone());
    if is_video(photo) { PhoneItem::Video { id, name } } else { PhoneItem::Photo { id, name } }
}

fn entry_of(photo: &Photo, now: Millis) -> ViewerEntry {
    let length = is_video(photo).then(|| duration_label(photo.duration.unwrap_or(0)));
    let detail: Vec<_> = [Some(clock(photo.time, now)), length, Some(bytes_label(photo.size))].into_iter().flatten().collect();
    ViewerEntry {
        key: photo.id.clone(),
        item: item_of(photo),
        preview: if is_video(photo) { Preview::Video } else { Preview::Image },
        detail: detail.join(", "),
        thumb: Some(ImageId::PhotoThumb(photo.id.clone())),
        size: Some((photo.width, photo.height)),
    }
}

/// What the page shows of the phone's answer: the last one stays while a longer one comes.
fn photos(ui: &Ui) -> Load<PhotoList> {
    let page = ui.page::<Photos>();
    let load = ui.query(&PhotosRecent { limit: Some(page.limit), before: None });
    match load {
        Load::Ready(list) => {
            *page.kept.borrow_mut() = Some(list.clone());
            Load::Ready(list)
        }
        Load::Loading => page.kept.borrow().clone().map_or(Load::Loading, Load::Ready),
        Load::Failed(why) => Load::Failed(why),
    }
}

fn viewer_entries(ui: &Ui) -> Rc<[ViewerEntry]> {
    let page = ui.page::<Photos>();
    let Some(list) = page.kept.borrow().clone() else { return Rc::new([]) };
    let mut made = page.entries.borrow_mut();
    if let Some((_, entries)) = made.as_ref().filter(|(of, _)| Rc::ptr_eq(of, &list)) {
        return entries.clone();
    }
    let now = calm_logic::time::now();
    let entries: Rc<[ViewerEntry]> = list.photos.iter().map(|photo| entry_of(photo, now)).collect();
    *made = Some((list, entries.clone()));
    entries
}

fn try_again(ui: &mut Ui) {
    let page = ui.page_mut::<Photos>();
    page.trying = true;
    let ask = PhotosRecent { limit: Some(page.limit), before: None };
    ui.request(ask.clone(), move |ui, _, answer| {
        let page = ui.page_mut::<Photos>();
        page.trying = false;
        match answer {
            Ok(list) => {
                page.failed = None;
                ui.write_query(&ask, |_| list);
            }
            Err(why) => page.failed = Some(why),
        }
    });
}

fn view(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    let look = ui.look(cx);
    page(ui, cx, look).on_unmount(|ui: &mut Ui, tx| {
        *ui.page_mut::<Photos>() = Photos::default();
        tx.live_only();
    })
}

fn page(ui: &Ui, cx: &mut Cx<Ui>, look: Look) -> El {
    let away = !ui.connected();
    if !ui.has(Feature::Photos) && !away {
        let how = "To see photos here, turn on Photos in CalmOS on the phone, under Settings > Computers. Then tap this computer there and check that Photos and videos is on.";
        return look.wide_page("Photos", None, [look.empty("Photos are off on the phone", how, None)]);
    }
    let load = photos(ui);
    let mut body: Vec<El> = look.away_note(ui, cx).into_iter().collect();
    let list = match load {
        Load::Ready(list) => list,
        _ if away => return look.wide_page("Photos", None, body),
        Load::Failed(why) => return look.wide_page("Photos", None, [problem(ui, look, &why)]),
        Load::Loading => {
            body.push(look.skeleton(Skeleton::Tiles, 12));
            return look.wide_page("Photos", Some(hint(look)), body);
        }
    };
    if list.photos.is_empty() {
        body.push(look.empty("No recent photos", "", None));
    } else {
        body.push(grid(look, &list, cx));
    }
    if list.photos.len() >= ui.page::<Photos>().limit as usize && !away {
        let more = look.pill("Show more").key("photos-more").on_press(|ui: &mut Ui| ui.page_mut::<Photos>().limit += STEP);
        body.push(row().w_full().center().pt(20.0).child(more));
    }
    look.wide_page("Photos", Some(hint(look)), body)
}

fn hint(look: Look) -> El {
    look.text(13.0, "Drag a photo into any app").color(look.muted).pb(6.0)
}

fn problem(ui: &Ui, look: Look, why: &Refused) -> El {
    let page = ui.page::<Photos>();
    let (waiting, why) = (page.trying, page.failed.as_ref().unwrap_or(why));
    let again = look.pill(if waiting { "Trying again…" } else { "Try again" }).key("photos-again").press_if(!waiting, try_again);
    let (title, words) = if why.code == "denied" {
        ("Photos are not shared", "Allow photos for CalmOS on the phone.".to_owned())
    } else {
        ("Could not load photos", phone_error_words(&why.code, &why.msg, Some(PhotosRecent::T), ui.phone_name()).text)
    };
    look.empty(title, &words, Some(again))
}

fn grid(look: Look, list: &Rc<PhotoList>, cx: &Cx<Ui>) -> El {
    let width = (cx.window_size().0 - SIDES).clamp(TILE, WIDEST);
    let across = ((width + GAP) / (TILE + GAP)).floor().max(1.0);
    let side = (width - GAP * (across - 1.0)) / across;
    let (names, photos) = (list.clone(), list.clone());
    let now = now(cx, None);
    let grid = el()
        .key("photos")
        .w_full()
        .growth(GrowthSpec::default())
        .gaps(GAP, GAP)
        .virtual_rows_version(Rc::as_ptr(list) as usize as u64)
        .virtual_grid(
            list.photos.len(),
            (side, side),
            move |_: &Ui, i| names.photos[i].id.clone().into(),
            move |ui: &Ui, i| tile(ui, look, &photos.photos[i], side, now),
        );
    motion::section(el().key("photo-grid"), 1).w_full().pt(8.0).child(grid)
}

fn open_menu(ui: &mut Ui, tx: &mut Tx, at: PointerPress, item: PhoneItem) {
    ui.open_menu(WindowKind::Main, tx, at, move |ui| ItemMenu::new(&item).items(ui));
}

fn tile(ui: &Ui, look: Look, photo: &Photo, side: f32, now: Millis) -> El {
    let (id, item, video) = (photo.id.clone(), item_of(photo), is_video(photo));
    let place = el().size(side, side).radius(14.0).fill(look.surface);
    let thumb = ImageId::PhotoThumb(photo.id.clone());
    let place = viewer::flight(ui, &photo.id, place, || look.phone_image(ui, &thumb, 14.0).size(side, side));
    let length = video.then(|| {
        let words = look.text(11.5, duration_label(photo.duration.unwrap_or(0)));
        el().pin(Some(6.0), None, None, Some(6.0))
            .px(8.0)
            .py(3.0)
            .radius(10.0)
            .fill(Color::BLACK.alpha(0.55))
            .child(words.font(look.weight(11.5, 500.0).lh(11.5)).font_features([(*b"tnum", 1)]).color(Color::WHITE))
    });
    let label = format!("Save to {}", ui.snap.save_to.label);
    let early = (!video).then(|| item.clone());
    let (rested, held) = (early.clone(), early);
    let (saved, menu, dragged) = (item.clone(), item.clone(), item);
    let key = format!("save-{}", photo.id);
    let save = motion::pressable(el().size(32.0, 32.0).radius(16.0).center())
        .fill(Color::BLACK.alpha(0.55))
        .hover_fill(Color::BLACK.alpha(0.75))
        .role("button")
        .label(&*label)
        .help(&*label)
        .child(look.icon(&DOWNLOAD_04, 16.0).color(Color::WHITE))
        .key(key.clone())
        .pin(None, None, Some(6.0), Some(6.0))
        .group_opacity(0.0, 1.0)
        .group_focus_within(key)
        .on_press(move |ui: &mut Ui| ui.save_item(WindowKind::Main, saved.clone()));
    el().key(photo.id.clone())
        .size(side, side)
        .radius(14.0)
        .hover_group()
        .cursor(Cursor::ZoomIn)
        .role("button")
        .label(if video { format!("{}, {}", photo.name, duration_label(photo.duration.unwrap_or(0))) } else { photo.name.clone() })
        .help(format!("{}, {}, {}", photo.name, bytes_label(photo.size), clock(photo.time, now)))
        // The full photo has to be on disk before a drag starts, so fetch it once the pointer rests here or presses.
        // Videos can be big, so they come over only once someone drags one.
        .hover_delays(HOVER_WAIT, Duration::ZERO)
        .on_hover_change(move |ui: &mut Ui, inside, tx| {
            tx.live_only();
            hovered(ui, rested.clone().filter(|_| inside));
        })
        .on_pressing_change(move |ui: &mut Ui, down, tx| {
            tx.live_only();
            if let Some(item) = held.clone().filter(|_| down) {
                prefetch(ui, item);
            }
        })
        .on_press(move |ui: &mut Ui, tx: &mut Tx| viewer::open(ui, tx, Viewing::new(id.clone(), viewer_entries)))
        .on_secondary_press(move |ui: &mut Ui, at, tx: &mut Tx| open_menu(ui, tx, at, menu.clone()))
        .drag_out(move |ui: &Ui| drag_or_fetch(ui, &dragged))
        .child(place)
        .maybe(length)
        .child(save)
}
