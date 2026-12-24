//! Settings: every section on one page, a search over them, and the list beside them that follows the scroll.

mod computer;
mod deep;
mod notices;
mod phones;
mod remote;
mod screen;
mod shortcuts;
mod sound;
mod unlock;

use calm_logic::settingsjump::SettingsJump;
use calm_logic_host::settingstree::{SettingsSection, match_sections};
use calm_types::{PushEvent, Snapshot, View, WindowKind};
use calm_ui::icons::{CANCEL_01, SEARCH_01};
use calm_ui::kit::{FIND, Parts};
use calm_ui::{Look, Page, Ui, motion};
use rune::el::Current;
use rune::{Cx, El, ScrollSource, ScrollSpec, TextEdit, Transition, Tx, col, el, row};

use crate::agents::Agents;
use crate::pairing;

/// Under this the list of sections has no room beside the page, and sits in a row under the search.
const ROOM_FOR_LIST: f32 = 920.0;
/// How far under the top of the page a heading counts as being read.
const READING: f32 = 96.0;
/// The room a jump leaves over the section it lands on.
const LANDS: f32 = 8.0;
const SCROLL: &str = "settings-scroll";
/// The list beside the page: room for its longest name at the weight of the chosen one.
const LIST: f32 = 232.0;
/// Between the list and the page, whose cards are at most as wide as every other page's.
const GAP: f32 = 32.0;
const PAGE: f32 = 672.0;

#[derive(Default)]
pub struct Setup {
    jump: SettingsJump<SettingsSection>,
    here: Here,
}

/// What Settings knows while it is open. It starts over each time.
#[derive(Default)]
pub(crate) struct Here {
    query: TextEdit,
    spy: Spy,
    unpair: Option<String>,
    notices: notices::Notices,
    screen: screen::Screen,
    shortcuts: shortcuts::Shortcuts,
    deep: deep::Deep,
    unlock: unlock::Unlock,
    sound: sound::Sound,
    pub(crate) agents: Agents,
}

/// Where the page is scrolled to, and which section that reads.
#[derive(Default)]
struct Spy {
    reading: Option<SettingsSection>,
    /// The top of the page area and of each section, in the window.
    top: f32,
    tops: [f32; SettingsSection::ALL.len()],
    offset: f32,
    at_end: bool,
    /// The section Settings opened at, until the person scrolls away from it.
    landed: Option<SettingsSection>,
}

pub(crate) fn here(ui: &Ui) -> &Here {
    &ui.page::<Setup>().here
}

pub(crate) fn here_mut(ui: &mut Ui) -> &mut Here {
    &mut ui.page_mut::<Setup>().here
}

impl Page for Setup {
    fn on_push(ui: &mut Ui, window: WindowKind, event: &PushEvent, _: &mut Tx) {
        if window != WindowKind::Main || ui.view != View::Settings {
            return;
        }
        match event {
            PushEvent::PhoneMic => sound::read_mic(ui),
            PushEvent::PhoneHeadset => sound::read_headset(ui),
            PushEvent::History => notices::read_stats(ui),
            // Changed in the phone screen's own menu meanwhile.
            PushEvent::MirrorPrefs(prefs) => here_mut(ui).screen.prefs = Some(prefs.clone()),
            _ => {}
        }
    }

    fn on_state(ui: &mut Ui, before: &Snapshot, tx: &mut Tx) {
        // Rows that come and go with a switch or a list are seen to.
        let rows =
            |snap: &Snapshot| (snap.settings.nearby_lock, snap.unlock.unlock_on, snap.settings.banner_muted.len(), snap.phones.len());
        if ui.view == View::Settings && rows(before) != rows(&ui.snap) {
            tx.animated();
        }
        let gone = |id: &String| !ui.snap.phones.iter().any(|phone| phone.id == *id);
        if here(ui).unpair.as_ref().is_some_and(gone) {
            here_mut(ui).unpair = None;
        }
    }
}

/// Opens Settings at one section, as "Change in Settings" does.
pub fn open_at(ui: &mut Ui, section: SettingsSection) {
    ui.page_mut::<Setup>().jump.to(section);
    ui.go(View::Settings, true);
}

fn opened(ui: &mut Ui, tx: &mut Tx) {
    shortcuts::stop(ui);
    *here_mut(ui) = Here::default();
    sound::read_calls(ui);
    sound::read_mic(ui);
    screen::read(ui);
    deep::read(ui);
    notices::read_stats(ui);
    notices::read_cache(ui);
    pairing::settings_opened(ui, tx);
    if let Some(section) = ui.page_mut::<Setup>().jump.take() {
        here_mut(ui).spy.landed = Some(section);
        tx.scroll_key_to(key_of(section), LANDS);
    }
}

/// An answer came that may change how tall the sections above are: the one being read stays where it is.
fn hold(ui: &Ui, tx: &mut Tx) {
    let spy = &here(ui).spy;
    if let Some(section) = spy.landed {
        tx.scroll_key_to(key_of(section), LANDS);
    } else if let Some(section) = spy.reading.filter(|_| spy.offset > 0.0) {
        tx.keep_on_screen(key_of(section));
    }
}

fn key_of(section: SettingsSection) -> String {
    format!("settings-{section:?}")
}

fn place(section: SettingsSection) -> usize {
    SettingsSection::ALL.iter().position(|other| *other == section).unwrap_or(0)
}

/// Calls is only for computers that can be the phone's hands-free headset (Linux). Phone as a mic and as a headset
/// need a device CalmOS can make: a Mac with its driver, or Linux.
fn hidden(ui: &Ui) -> Vec<SettingsSection> {
    let sound = &here(ui).sound;
    let mut hidden = Vec::new();
    if !sound.calls.status.as_ref().is_some_and(|status| status.supported) {
        hidden.push(SettingsSection::Calls);
    }
    if sound.mic.status.as_ref().is_some_and(|status| !status.supported) {
        hidden.push(SettingsSection::Mic);
    }
    if sound.headset.status.as_ref().is_some_and(|status| !status.supported) {
        hidden.push(SettingsSection::Headset);
    }
    hidden
}

fn shown(ui: &Ui) -> Vec<SettingsSection> {
    match_sections(&here(ui).query.text, &hidden(ui))
}

/// The section whose heading has passed the top of the page is the one being read. At the end it is the last, even
/// when that is too short to reach the top.
fn follow(ui: &mut Ui, tx: &mut Tx) {
    let shown = shown(ui);
    let spy = &here(ui).spy;
    let read = |section: &&SettingsSection| spy.tops[place(**section)] <= spy.top + READING;
    let reading = if spy.at_end { shown.last() } else { shown.iter().rfind(read).or(shown.first()) };
    let reading = Some(reading.copied().unwrap_or(SettingsSection::Phones));
    if spy.reading == reading {
        tx.live_only();
    } else {
        here_mut(ui).spy.reading = reading;
    }
}

fn jump(ui: &mut Ui, tx: &mut Tx, section: SettingsSection) {
    let here = here_mut(ui);
    here.spy.landed = None;
    if here.query.text.is_empty() {
        let y = here.spy.offset + here.spy.tops[place(section)] - here.spy.top - LANDS;
        tx.scroll_to(SCROLL, 0.0, y.max(0.0));
    } else {
        // Every section comes back into place first, so there is nothing to glide past.
        here.query = TextEdit::default();
        tx.scroll_key_to(key_of(section), LANDS);
    }
}

pub fn view(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    let look = ui.look(cx);
    let here = here(ui);
    let searching = !here.query.text.is_empty();
    let (shown, listed) = (shown(ui), match_sections("", &hidden(ui)));
    let room = cx.window_size().0 >= ROOM_FOR_LIST;
    let clear = look.icon(&CANCEL_01, 14.0).color(look.muted).group_color(look.ink);
    let clear = motion::pressable(el())
        .key("clear-search")
        .size(28.0, 28.0)
        .mr(4.0)
        .radius(14.0)
        .center()
        .hover_group()
        .hover_fill(look.strong)
        .role("button")
        .label("Clear search")
        .child(clear)
        .on_press(|ui: &mut Ui, tx: &mut Tx| {
            here_mut(ui).query = TextEdit::default();
            tx.focus(FIND, false);
        });
    let search = look.pill_field(FIND, "Search settings", &here.query, |ui| &mut here_mut(ui).query).icon(&SEARCH_01).find().small(true);
    let search = if searching { search.trailing(clear) } else { search };
    let content = col()
        .grow(1.0)
        .min_w(0.0)
        .max_w(PAGE)
        .child(look.page_title("Settings", None))
        .child(search.el())
        .maybe((!searching && !room).then(|| chips(look, &listed)));
    let content = if shown.is_empty() {
        let title = format!("Nothing in Settings matches \"{}\"", here.query.text.trim());
        content.child(look.empty(title, "Try another word, like banners, folder or updates.", None))
    } else {
        // What is on screen comes first, also when Settings opens further down.
        let mut opens_at = ui.page::<Setup>().jump;
        let first = opens_at.take().and_then(|section| shown.iter().position(|other| *other == section)).unwrap_or(0);
        content.children(shown.iter().enumerate().map(|(i, section)| {
            let section = section_el(ui, look, cx, *section);
            // What a search finds is there at once.
            if searching { section.transition(Transition::none()) } else { motion::section(section, i.saturating_sub(first)) }
        }))
    };
    let content = content.when(searching, |content| content.child_exit(Transition::none()));
    let page = row().w_full().max_w(LIST + GAP + PAGE).gap(GAP).maybe(room.then(|| list(ui, look, &listed, &shown))).child(content);
    col()
        .key(SCROLL)
        .w_full()
        .h_full()
        .min_h(0.0)
        .scroll(ScrollSpec::default())
        .scroll_edge_fade(20.0)
        .px(24.0)
        .pb(128.0)
        .pt(8.0)
        .items_center()
        .on_mount(opened)
        .on_unmount(|ui: &mut Ui, _: &mut Tx| {
            shortcuts::stop(ui);
            unlock::close(ui);
        })
        .on_layout_tx(|ui: &mut Ui, [_, y, _, _], tx| {
            here_mut(ui).spy.top = y;
            follow(ui, tx);
        })
        .on_scroll_offset_state(|ui: &mut Ui, at, tx| {
            let spy = &mut here_mut(ui).spy;
            (spy.offset, spy.at_end) = (at.offset[1], at.max[1] > 0.0 && at.offset[1] >= at.max[1] - 4.0);
            if at.source == ScrollSource::Direct {
                spy.landed = None;
            }
            follow(ui, tx);
        })
        .child(page)
        .child(sound::front(cx.window_focused()))
        .maybe(pairing::add_phone(ui, look, cx))
        .maybe(deep::sheets(ui, look))
        .maybe(unlock::sheet(ui, look))
        .maybe(crate::agents::sheet(ui, look))
        .maybe(shortcuts::keys(ui))
}

fn list(ui: &Ui, look: Look, listed: &[SettingsSection], shown: &[SettingsSection]) -> El {
    let here = here(ui);
    let searching = !here.query.text.is_empty();
    let list = col().key("settings-list").role("navigation").label("Settings sections").w(LIST).self_start().sticky_top(8.0).pt(8.0);
    list.children(listed.iter().map(|section| {
        let section = *section;
        let current = !searching && here.spy.reading.unwrap_or(SettingsSection::Phones) == section;
        let (ink, weight) = if current { (look.ink, 600.0) } else { (look.ink_at(0.6), 400.0) };
        let mark = current.then(|| {
            el().key(format!("reading-{section:?}"))
                .pin(Some(0.0), Some(0.0), Some(0.0), Some(0.0))
                .radius(17.0)
                .fill(look.strong)
                .matched("settings-reading")
                .matched_in_place()
                .matched_motion(motion::quick())
        });
        row()
            .key(format!("list-{section:?}"))
            .w_full()
            .h(34.0)
            .radius(17.0)
            .px(14.0)
            .center_y()
            .hover_group()
            .role("button")
            .when(!current, |item| item.hover_fill(look.ink_at(0.04)).press_fill(look.ink_at(0.07)))
            .when(current, |item| item.current(Current::True))
            .maybe(mark)
            .child(look.text(13.5, section.label()).font(look.weight(13.5, weight)).color(ink).group_color(look.ink))
            .when(searching && !shown.contains(&section), |item| item.dim(0.4))
            .on_press(move |ui: &mut Ui, tx: &mut Tx| jump(ui, tx, section))
    }))
}

fn chips(look: Look, listed: &[SettingsSection]) -> El {
    let chips = row().key("settings-chips").w_full().mt(10.0).gap(6.0).scroll_x().scroll_edge_fade(28.0);
    chips.children(listed.iter().map(|section| {
        let section = *section;
        let chip = row().key(format!("chip-{section:?}")).h(32.0).px(14.0).radius(16.0).center().hover_group();
        motion::pressable(look.control(chip))
            .role("button")
            .child(look.text(13.0, section.label()).color(look.ink_at(0.7)).group_color(look.ink))
            .on_press(move |ui: &mut Ui, tx: &mut Tx| jump(ui, tx, section))
    }))
}

fn section_el(ui: &Ui, look: Look, cx: &mut Cx<Ui>, section: SettingsSection) -> El {
    let groups = match section {
        SettingsSection::Phones => vec![phones::section(ui, look, cx)],
        SettingsSection::Notifications => vec![notices::section(ui, look)],
        SettingsSection::History => vec![notices::history(ui, look)],
        SettingsSection::PhoneScreen => vec![screen::section(ui, look)],
        SettingsSection::Shortcuts => shortcuts::section(ui, look),
        SettingsSection::Deep => vec![deep::section(ui, look)],
        SettingsSection::Remote => remote::section(ui, look),
        SettingsSection::Mic => sound::mic(ui, look).into_iter().collect(),
        SettingsSection::Headset => sound::headset(ui, look).into_iter().collect(),
        SettingsSection::Agents => crate::agents::section(ui, look, cx),
        SettingsSection::Computer => vec![computer::section(ui, look)],
        SettingsSection::Calls => sound::calls(ui, look).into_iter().collect(),
        SettingsSection::Privacy => vec![notices::privacy(ui, look)],
        SettingsSection::About => computer::about(ui, look),
    };
    col().key(key_of(section)).w_full().children(groups).on_layout_tx(move |ui: &mut Ui, [_, y, _, _], tx| {
        here_mut(ui).spy.tops[place(section)] = y;
        follow(ui, tx);
    })
}
