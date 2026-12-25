//! A context menu in a window of its own. Rune has no system menus on Linux, and a banner or a small phone screen
//! has no room for one inside.

use std::rc::Rc;
use std::time::Duration;

use calm_host::shell::Display;
use calm_ui::icons::{ARROW_RIGHT_01, TICK_02};
use calm_ui::kit::Parts;
use calm_ui::{Look, Page, Ui};
use rune::{AppHandle, Cx, El, Key, KeyEvent, SharedWindowSpec, Tx, WindowHandle, WindowOptions, col, el, row};

use crate::menu::{Entry, Item};

const KEY: &str = "menu";
/// Fits the longest words of the phone screen's options.
const WIDTH: f32 = 316.0;
const LINE: f32 = 32.0;
const RULE: f32 = 9.0;
const PAD: f32 = 6.0;
/// Room for the shadow.
const EDGE: f32 = 12.0;
const SUB_DELAY: Duration = Duration::from_millis(100);

#[derive(Default)]
pub struct Popup {
    window: Option<WindowHandle>,
    items: Rc<Vec<Entry>>,
    /// The submenu that is open, and the item the arrow keys are on.
    sub: Option<usize>,
    at: Option<usize>,
    /// Submenus open to the left, near the display's right edge.
    leftward: bool,
}

impl Page for Popup {}

fn height(items: &[Entry]) -> f32 {
    2.0 * PAD + items.iter().map(|item| if matches!(item, Entry::Line) { RULE } else { LINE }).sum::<f32>()
}

fn above(items: &[Entry], place: usize) -> f32 {
    height(&items[..place]) - 2.0 * PAD
}

/// The window's height: the menu, or the submenu that reaches furthest down.
fn full_height(items: &[Entry]) -> f32 {
    let subs = items.iter().enumerate().filter_map(|(place, item)| match item {
        Entry::Sub { items: inner, .. } => Some(above(items, place) + height(inner)),
        _ => None,
    });
    subs.fold(height(items), f32::max) + 2.0 * EDGE
}

/// Where the window goes for a menu opened at a point of a display, and whether submenus open to its left.
fn place(items: &[Entry], (x, y): (f64, f64), display: &Display) -> ((f64, f64), (f32, f32), bool) {
    let has_sub = items.iter().any(|item| matches!(item, Entry::Sub { .. }));
    let (width, height) = (f64::from(WIDTH), f64::from(full_height(items)));
    let edge = f64::from(EDGE);
    let area = display.area;
    let x = x.min(area.x + area.width - width).max(area.x);
    let leftward = has_sub && x + 2.0 * width > area.x + area.width;
    let y = y.min(area.y + area.height - (height - 2.0 * edge)).max(area.y);
    let left = if leftward { x - width } else { x };
    let across = if has_sub { 2.0 * WIDTH } else { WIDTH };
    ((left - edge, y - edge), (across + 2.0 * EDGE, height as f32), leftward)
}

pub fn open(ui: &mut Ui, app: &AppHandle<Ui>, items: Vec<Entry>, at: (f64, f64), display: &Display) {
    close(ui);
    if items.is_empty() {
        return;
    }
    let (position, size, leftward) = place(&items, at, display);
    let options = WindowOptions::default()
        .transparent(true)
        .borderless(true)
        .always_on_top(true)
        .resizable(false)
        .visible(false)
        .min_size((0.0, 0.0))
        .linux(|linux| linux.skip_taskbar(true));
    let spec = SharedWindowSpec::new(KEY, "CalmOS", size, view)
        .options(options)
        .logical_position(position)
        .on_key(on_key)
        .on_focus(|ui: &mut Ui, on, _| {
            if !on {
                close(ui);
            }
        })
        .on_created(|window| {
            #[cfg(target_os = "linux")]
            crate::windows::x11_id(&window, |id| crate::x11::overlay(id, true));
            window.open();
        });
    let window = app.open_shared_window(spec);
    *ui.page_mut::<Popup>() = Popup { window: Some(window), items: Rc::new(items), leftward, ..Popup::default() };
}

pub fn close(ui: &mut Ui) {
    if let Some(window) = std::mem::take(ui.page_mut::<Popup>()).window {
        window.close();
    }
}

fn view(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    let popup = ui.page::<Popup>();
    let look = ui.look(cx);
    cx.foreground(look.ink);
    let main = EDGE + if popup.leftward { WIDTH } else { 0.0 };
    let side = if popup.leftward { EDGE } else { EDGE + WIDTH };
    let sub = popup.sub.and_then(|place| match popup.items.get(place) {
        Some(Entry::Sub { items, .. }) => {
            Some(panel(look, items, None, popup).key("sub").absolute(side, EDGE + above(&popup.items, place)))
        }
        _ => None,
    });
    el().w_full()
        .h_full()
        .on_press(|ui: &mut Ui| close(ui))
        .child(panel(look, &popup.items, popup.at, popup).key("items").absolute(main, EDGE))
        .maybe(sub)
}

fn panel(look: Look, items: &[Entry], at: Option<usize>, popup: &Popup) -> El {
    let marked = items.iter().any(|item| matches!(item, Entry::Item(Item { mark: Some(_), .. })));
    let top = std::ptr::eq(items, popup.items.as_slice());
    let lines = items.iter().enumerate().map(|(place, item)| line(look, item, place, marked, top, at == Some(place), popup));
    look.panel(col()).w(WIDTH).h(height(items)).padding(PAD).radius(14.0).role("menu").children(lines)
}

fn line(look: Look, entry: &Entry, place: usize, marked: bool, top: bool, on: bool, popup: &Popup) -> El {
    let (label, enabled, mark) = match entry {
        Entry::Line => return row().w_full().h(RULE).center_y().child(el().w_full().h(1.0).mx(8.0).fill(look.ink_at(0.08))),
        Entry::Item(item) => (&item.label, item.enabled && item.does.is_some(), item.mark == Some(true)),
        Entry::Sub { label, enabled, .. } => (label, *enabled, false),
    };
    let open = top && popup.sub == Some(place);
    let line = row()
        .key(format!("line-{}{place}", if top { "" } else { "sub-" }))
        .w_full()
        .h(LINE)
        .px(10.0)
        .gap(8.0)
        .radius(8.0)
        .center_y()
        .role("menuitem")
        .label(&**label)
        .when(marked, |line| line.child(el().size(16.0, 16.0).maybe(mark.then(|| look.icon(&TICK_02, 16.0)))))
        .child(look.text(13.5, &**label).when(!enabled, |words| words.color(look.muted)).grow(1.0).min_w(0.0));
    let line = match entry {
        Entry::Sub { .. } => line.child(look.icon(&ARROW_RIGHT_01, 14.0).color(look.muted)),
        Entry::Item(Item { key: Some(key), .. }) => line.child(look.text(12.5, &**key).color(look.muted)),
        _ => line,
    };
    if !enabled {
        return line;
    }
    let is_sub = matches!(entry, Entry::Sub { .. });
    let does = match entry {
        Entry::Item(item) => item.does.clone(),
        _ => None,
    };
    line.when(on || open, |line| line.fill(look.ink_at(0.09)))
        .hover_fill(look.ink_at(0.09))
        .hover_delays(SUB_DELAY, Duration::ZERO)
        .on_hover_change(move |ui: &mut Ui, on, _| {
            if on && top {
                let popup = ui.page_mut::<Popup>();
                popup.sub = is_sub.then_some(place);
                popup.at = None;
            }
        })
        .on_press(move |ui: &mut Ui, tx: &mut Tx| match &does {
            Some(does) => {
                close(ui);
                crate::windows::run(ui, tx, does);
            }
            None => ui.page_mut::<Popup>().sub = Some(place),
        })
}

/// Escape closes it, the arrows and Return pick.
fn on_key(ui: &mut Ui, event: &KeyEvent, tx: &mut Tx) -> bool {
    let popup = ui.page_mut::<Popup>();
    let items = match popup.sub.and_then(|place| popup.items.get(place)) {
        Some(Entry::Sub { items, .. }) if popup.at.is_none() => items.clone(),
        _ => popup.items.to_vec(),
    };
    let can = |place: &usize| !matches!(items[*place], Entry::Line);
    match event.key {
        Key::Escape => close(ui),
        Key::Down => popup.at = (popup.at.map_or(0, |at| at + 1)..items.len()).find(can).or(popup.at),
        Key::Up => popup.at = (0..popup.at.unwrap_or(items.len())).rev().find(can).or(popup.at),
        Key::Right => popup.sub = popup.at.filter(|place| matches!(items[*place], Entry::Sub { .. })),
        Key::Left => popup.sub = None,
        Key::Enter => match popup.at.and_then(|place| items.get(place)) {
            Some(Entry::Sub { .. }) => popup.sub = popup.at,
            Some(Entry::Item(Item { does: Some(does), enabled: true, .. })) => {
                let does = does.clone();
                close(ui);
                crate::windows::run(ui, tx, &does);
            }
            _ => {}
        },
        _ => return false,
    }
    true
}

#[cfg(test)]
mod tests {
    use super::*;
    use calm_logic_host::placement::Rect;

    #[test]
    fn a_menu_stays_on_its_display_and_turns_its_submenus_at_the_right_edge() {
        let area = Rect::new(0.0, 0.0, 1000.0, 600.0);
        let display = Display { id: 1, bounds: area, area, scale: 1.0 };
        let item = |label: &str| {
            Entry::Item(Item { label: label.into(), mark: None, enabled: true, key: None, hint: None, takes: None, does: None })
        };
        let plain = vec![item("Open"), Entry::Line, item("Mute")];
        let edge = f64::from(EDGE);
        let (at, size, _) = place(&plain, (100.0, 50.0), &display);
        assert_eq!(at, (100.0 - edge, 50.0 - edge));
        assert_eq!(size, (WIDTH + 2.0 * EDGE, 2.0 * LINE + RULE + 2.0 * PAD + 2.0 * EDGE));
        let (at, ..) = place(&plain, (990.0, 590.0), &display);
        assert!(at.0 + edge + f64::from(WIDTH) <= 1000.0 && at.1 + f64::from(size.1) - edge <= 600.0, "{at:?}");
        let with_sub = vec![item("Open"), Entry::Sub { label: "Size".into(), enabled: true, items: plain }];
        assert!(!place(&with_sub, (100.0, 50.0), &display).2);
        let (at, _, leftward) = place(&with_sub, (600.0, 50.0), &display);
        assert!(leftward && at.0 + edge + f64::from(WIDTH) == 600.0, "{at:?}");
    }
}
