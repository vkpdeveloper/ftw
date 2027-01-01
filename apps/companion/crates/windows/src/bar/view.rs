//! What the bar draws.

use std::f32::consts::FRAC_PI_2;
use std::time::Duration;

use calm_logic::format::path_label;
use calm_logic_bar::bar::SLOTS;
use calm_logic_bar::row::Enter;
use calm_logic_bar::words::letter_of;
use calm_logic_bar::{PaletteRow, RowIcon};
use calm_types::bridge::{ImageId, OsName};
use calm_types::{Action, WindowKind};
use calm_ui::{Look, Parts, Ui, motion};
use rune::{Beat, Color, Cx, Easing, El, IntoTextStr, LoopSpec, ScrollSpec, Sequence, SurfaceFit, Transition, Tx, col, el, row, text};

use super::glyphs::{SPARK, icon_of};
use crate::{ABOVE, BELOW, room};

use super::{BarWindow, COPIED, FIELD, Level, acts, keys, left, opened, typed};

pub(super) const RADIUS: f32 = 26.0;
/// How long the card takes to close after its content; the window waits for it.
const SHRINK: Duration = Duration::from_millis(420);
/// The tallest the host lets the window be.
const TALLEST: f32 = 704.0;
const ROW: f32 = 44.0;
/// Room around the rows, which the picked one's corners follow.
const EDGE: f32 = 8.0;
/// A line of words that can be pressed.
const LINK: f32 = 24.0;
const HEAD: f32 = 56.0 + 24.0;

static BEATS: &[Beat] = &[Beat::new(0.0), Beat::new(0.7).rotate(FRAC_PI_2).easing(Easing::cubic(0.4, 0.0, 0.2, 1.0))];

pub fn view(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    ui.frame(cx, WindowKind::Bar, |look, _| {
        let page = ui.page::<BarWindow>();
        // Every app's icon is asked for as soon as the apps are known, so none pops in while typing.
        if let Some(phone) = &page.data().phone {
            for app in &page.data().apps {
                ui.image_of(&phone.id, &ImageId::AppIcon(app.pkg.clone()));
            }
        }
        // With nothing under it, the status line keeps clear of the card's round corners.
        let below = if page.rows.is_empty() && page.asked.is_none() { 8.0 } else { 0.0 };
        let content = col()
            .key("bar-content")
            .w_full()
            .on_layout_tx(|ui: &mut Ui, [_, _, _, h], tx| laid_out(ui, h, tx))
            .child(head(look, page))
            .child(row().w_full().h(24.0 + below).px(20.0).pb(6.0 + below).gap(8.0).center_y().children(status(look, page)))
            .maybe(rows(ui, look, page))
            .maybe(answer(ui, look, page));
        // On native glass the window is the card, so only what lies on it can move.
        let native = look.native();
        let comes = |el: El| {
            el.scale(if page.open { 1.0 } else { 0.96 })
                .scale_motion(motion::quick())
                .opacity(if page.open { 1.0 } else { 0.0 })
                .opacity_motion(motion::fade_in())
        };
        // The clip is a box of its own, so it does not cut off the card's shadow.
        let inside = col().key("bar-inside").w_full().clip_rounded(RADIUS).child(content);
        let card = look.window_card(col().key("bar-card").w_full().radius(RADIUS));
        let root = col().w_full().h_full().on_mount(opened).on_key_preview(keys::on_key);
        if native {
            root.child(card.h_full().child(comes(inside.h_full())))
        } else {
            let inside = inside.when(page.height.is_some(), |el| el.animated_height(page.height.unwrap_or_default(), motion::soft()));
            root.child(room(comes(card.child(inside))))
        }
    })
    // No other window shows what the bar keeps, so typing here redraws only the bar. What it asks of the host comes
    // back to every window.
    .local_only(true)
    // Only the window's root hears of its focus.
    .on_window_focus(|ui: &mut Ui, on, tx| {
        if on {
            ui.page_mut::<BarWindow>().open = true;
            tx.animated();
            tx.focus(FIELD, false);
        } else {
            left(ui, tx);
        }
    })
}

/// The window follows the content: at once when it grows, so nothing is cut off, and after the card when it closes.
fn laid_out(ui: &mut Ui, height: f32, tx: &mut Tx) {
    let liquid = ui.snap.os == OsName::Darwin && ui.snap.settings.look == calm_types::bridge::Look::Liquid;
    let page = ui.page_mut::<BarWindow>();
    if page.height == Some(height) {
        return tx.live_only();
    }
    page.height = Some(height);
    let window = if liquid { height } else { height + ABOVE + BELOW };
    let grows = liquid || window >= page.asked_height;
    if let Some(timer) = page.shrink.take() {
        ui.cancel(timer);
    }
    if grows {
        resize(ui, window);
    } else {
        let timer = ui.after(tx, SHRINK, move |ui, _| resize(ui, window));
        ui.page_mut::<BarWindow>().shrink = Some(timer);
    }
}

fn resize(ui: &mut Ui, height: f32) {
    let page = ui.page_mut::<BarWindow>();
    page.shrink = None;
    page.asked_height = height;
    ui.act(WindowKind::Bar, Action::ResizeBar { height });
}

fn head(look: Look, page: &BarWindow) -> El {
    let placeholder = match &page.level {
        Level::Sub { placeholder, .. } => placeholder.clone(),
        Level::Actions { of, .. } => format!("Actions for {}", of.title),
        Level::Record { of, .. } => format!("Press the keys for {}, or Esc", of.title),
        Level::Top if page.asked.is_some() => "Ask a follow-up".to_owned(),
        Level::Top => "Search or ask".to_owned(),
    };
    let thinking = page.stream.busy() && page.stream.text().is_empty();
    let spark = look.icon(&SPARK, 20.0).color(look.ink_at(0.85)).a11y_hidden();
    let spark = if thinking {
        spark.key("spark-turning").looping(LoopSpec::sequence(Sequence::new(BEATS).repeating()))
    } else {
        spark.key("spark")
    };
    let field = look
        .field_input(&page.edit, look.style(18.0), FIELD, &placeholder, |ui| &mut ui.page_mut::<BarWindow>().edit)
        .placeholder(placeholder.clone(), look.muted)
        .h_full()
        .grow(1.0)
        .min_w(0.0)
        .role("combobox")
        .controls("bar-rows")
        .active_descendant(page.pick().map(|pick| format!("slot-{}", pick - page.first())).unwrap_or_default())
        .on_input_change(typed);
    row().w_full().h(56.0).pl(20.0).pr(16.0).gap(12.0).center_y().child(spark).child(field)
}

/// Words that light up and get a line under them below the pointer. The caller adds the press.
fn link(look: Look, words: impl IntoTextStr, rest: Color) -> El {
    let line = el().pin(Some(0.0), None, Some(0.0), Some(0.0)).h(1.0).fill(look.ink).group_opacity(0.0, 1.0);
    motion::pressable(row().h(LINK).center_y())
        .hover_group()
        .role("button")
        .child(el().min_w(0.0).child(look.text(12.5, words).min_w(0.0).truncate().color(rest).group_color(look.ink)).child(line))
}

fn status(look: Look, page: &BarWindow) -> Vec<El> {
    let line = |words: &str| vec![look.text(12.5, words.to_owned()).color(look.muted).min_w(0.0).key("status")];
    if let Some(note) = &page.note {
        return line(note).into_iter().map(|line| line.role("status").live_region(rune::LiveRegion::Polite)).collect();
    }
    if page.recording() {
        return line("A key that works everywhere, so it takes over the same keys inside other apps.");
    }
    let data = page.data();
    if page.picked().is_some_and(|row| row.enter == Enter::AskPonshi)
        && let Some(why) = page.bar.ponshi_away()
    {
        let away = data.phone.as_ref().is_some_and(|phone| !phone.connected);
        return line(&if away { format!("{why}.") } else { why });
    }
    let Some(phone) = &data.phone else { return line("No phone paired. Pair one in CalmOS to reach it from here.") };
    if phone.connected {
        let battery = data.device.as_ref().and_then(|device| {
            let level = device.battery?;
            Some(format!("{level}%{}", if device.charging { " charging" } else { "" }))
        });
        let parts = [Some(phone.name.clone()), battery, Some(path_label(phone.path).to_owned())];
        return line(&parts.into_iter().flatten().filter(|part| !part.is_empty()).collect::<Vec<_>>().join(" · "));
    }
    let mut away = line(&format!("{} is away.", phone.name));
    away.push(
        link(look, "Try now", look.ink_at(0.7)).key("try-now").on_press(|ui: &mut Ui, _: &mut Tx| ui.act(WindowKind::Bar, Action::TryNow)),
    );
    away
}

fn line_above(look: Look, el: El) -> El {
    el.child(rune::el().pin(Some(0.0), Some(0.0), Some(0.0), None).h(1.0).fill(look.ink_at(0.08)))
}

fn rows(ui: &Ui, look: Look, page: &BarWindow) -> Option<El> {
    if page.rows.is_empty() {
        return None;
    }
    let first = page.first();
    let last = page.rows.len().min(first + SLOTS);
    let list = col()
        .key("bar-rows")
        .w_full()
        .px(EDGE)
        .py(EDGE)
        .role("listbox")
        .label("Results")
        .children((first..last).map(|at| slot(ui, look, page, &page.rows[at], at, at - first)))
        .maybe((page.rows.len() > SLOTS).then(|| {
            let words = format!("{} to {last} of {}", first + 1, page.rows.len());
            el().px(12.0).pt(4.0).pb(2.0).child(look.text(11.5, words).color(look.muted))
        }));
    let list = el().key(format!("bar-list-{}", page.opens)).w_full().transition(Transition::none()).child(list);
    Some(line_above(look, el().w_full().child(list)))
}

fn slot(ui: &Ui, look: Look, page: &BarWindow, entry: &PaletteRow, at: usize, slot: usize) -> El {
    let selected = page.pick() == Some(at);
    let here = page.here();
    let hint = match (entry.enter_word(), page.data().keys.get(&entry.id)) {
        (None, _) => String::new(),
        (Some(word), _) if selected => format!("↵ {word}"),
        (Some(_), Some(keys)) => acts::keys_text(ui, keys),
        (Some(_), None) => format!("{}{}", command_key(ui), slot + 1),
    };
    let glide = selected.then(|| {
        el().pin(Some(0.0), Some(0.0), Some(0.0), Some(0.0))
            .radius(RADIUS - EDGE)
            .fill(look.strong)
            .matched("bar-picked")
            .matched_in_place()
            .matched_motion(motion::quick())
    });
    let words = col()
        .grow(1.0)
        .min_w(0.0)
        .child(text(entry.title.as_str()).key("row-title").font(look.style(14.5).lh(14.5 * 1.25)).color(look.ink).truncate())
        .maybe(
            entry
                .detail
                .as_deref()
                .filter(|detail| !detail.is_empty())
                .map(|detail| text(detail).font(look.style(12.0).lh(15.0)).color(look.muted).truncate()),
        );
    let mark = entry.phone_mark(here).map(|mark| {
        let ink = if selected { look.ink_at(0.7) } else { look.muted };
        el().radius(10.25).px(8.0).py(2.0).fill(look.ink_at(0.06)).child(look.text(11.0, mark).color(ink))
    });
    let comes = Transition::offset(0.0, 8.0).combined(Transition::opacity());
    row()
        .key(format!("slot-{slot}"))
        .transition(Transition::asymmetric(comes, Transition::opacity()))
        .transition_motion(motion::quick(), motion::fade_out())
        .transition_opacity_motion(motion::fade_in(), motion::fade_out())
        .enter_delay(if page.cascade { slot as f32 * 0.018 } else { 0.0 })
        .press_scale(0.985)
        .w_full()
        .h(ROW)
        .gap(12.0)
        .px(12.0)
        .center_y()
        .role("option")
        .checked(selected)
        .position_in_set(at + 1, page.rows.len())
        .focusable(false)
        .maybe(glide)
        .child(row_icon(ui, look, page, entry))
        .child(words)
        .maybe(mark)
        .child(look.text(12.0, hint).color(if selected { look.ink_at(0.7) } else { look.muted }).a11y_hidden())
        .on_press(move |ui: &mut Ui, tx: &mut Tx| {
            let page = ui.page_mut::<BarWindow>();
            page.selected = Some(at);
            let picked = page.rows.get(at).cloned();
            tx.focus(FIELD, false);
            acts::run(ui, tx, picked, calm_logic_bar::Press::Enter);
        })
}

fn command_key(ui: &Ui) -> &'static str {
    if ui.snap.os == OsName::Darwin { "⌘" } else { "Ctrl+" }
}

fn row_icon(ui: &Ui, look: Look, page: &BarWindow, entry: &PaletteRow) -> El {
    let tile = el().size(28.0, 28.0).radius(9.0).clip_rounded(9.0).center().a11y_hidden();
    match &entry.icon {
        RowIcon::Glyph(glyph) => tile.fill(look.ink_at(0.06)).child(look.icon(icon_of(*glyph), 17.0).color(look.ink_at(0.7))),
        RowIcon::App { pkg, label } => {
            let phone = entry.phone_id.as_deref().or(page.data().phone.as_ref().map(|phone| phone.id.as_str()));
            match phone.and_then(|phone| ui.image_of(phone, &ImageId::AppIcon(pkg.clone()))) {
                Some(picture) => tile.child(el().size(28.0, 28.0).pixels_fit(&picture.pixels, SurfaceFit::Fill)),
                None => tile.fill(look.ink_at(0.08)).child(look.text(13.0, letter_of(label)).color(look.ink_at(0.6))),
            }
        }
    }
}

/// Ponshi's answer, streamed under the list, with its sources and a way on to the full chat.
fn answer(ui: &Ui, look: Look, page: &BarWindow) -> Option<El> {
    let asked = page.asked.as_deref()?;
    let words = page.words();
    let error = page.stream.error();
    if words.is_none() && error.is_none() {
        return None;
    }
    let words = words.filter(|words| !words.is_empty());
    let answer = page.answer.as_ref();
    let body = match (error, &words) {
        (Some(error), _) => look.words(15.0, error.to_owned()).color(look.ink_at(0.7)).role("alert"),
        (None, Some(words)) => {
            let faded = answer.is_some_and(|answer| answer.failed == Some(true));
            let look = if faded { Look { ink: look.ink_at(0.6), ..look } } else { look };
            look.markdown("bar-answer", words, look.style(15.0).lh(15.0 * 1.55), page.stream.busy())
        }
        (None, None) => look.text(15.0, "Thinking…").color(look.muted),
    };
    let sources = answer.and_then(|answer| answer.sources.as_deref()).filter(|sources| !sources.is_empty()).map(|sources| {
        row().key("answer-sources").w_full().flex_wrap().gaps(0.0, 12.0).pt(9.0).children(sources.iter().enumerate().map(|(i, url)| {
            let open = url.clone();
            link(look, host_of(url).to_owned(), look.ink_at(0.6))
                .key(format!("source-{i}"))
                .max_w(260.0)
                .on_press(move |ui: &mut Ui, _: &mut Tx| ui.act(WindowKind::Bar, Action::OpenExternal { url: open.clone() }))
        }))
    });
    let quiet = |words: &'static str| look.text(12.5, words).color(look.muted).group_color(look.ink);
    let copy = words.map(|words| {
        let label = if page.copied { "Copied" } else { "Copy" };
        motion::pressable(row().h(LINK).center_y().key("copy-answer")).hover_group().role("button").child(quiet(label)).on_press(
            move |ui: &mut Ui, tx: &mut Tx| {
                tx.copy(words.clone());
                ui.page_mut::<BarWindow>().copied = true;
                ui.after(tx, COPIED, |ui, _| ui.page_mut::<BarWindow>().copied = false);
            },
        )
    });
    let go_on = motion::pressable(row().key("continue-answer").h(LINK).center_y().gap(4.0))
        .hover_group()
        .role("button")
        .child(quiet("Continue in Assistant"))
        .child(look.text(12.5, format!("{}↵", command_key(ui))).color(look.muted).a11y_hidden())
        .on_press(acts::continue_chat);
    let listed = page.rows.len().min(SLOTS);
    let above = if listed == 0 { 0.0 } else { 2.0 * EDGE + ROW * listed as f32 + if page.rows.len() > SLOTS { 24.0 } else { 0.0 } };
    let room = (TALLEST - ABOVE - BELOW - HEAD - above).clamp(120.0, 360.0);
    let panel = col()
        .w_full()
        .max_h(room)
        .scroll(ScrollSpec::default())
        .key("bar-answer-scroll")
        .px(20.0)
        .pt(13.0)
        .pb(16.0)
        .child(look.words(13.0, asked.to_owned()).color(look.muted).pb(6.0).selectable(true))
        .child(body)
        .maybe(sources)
        .child(row().key("answer-buttons").w_full().pt(5.0).mb(-3.0).gap(16.0).justify_end().maybe(copy).child(go_on));
    Some(motion::rise(line_above(look, el().key("bar-answer-panel").w_full()), 8.0).child(panel))
}

fn host_of(url: &str) -> &str {
    let rest = url.strip_prefix("https://").or_else(|| url.strip_prefix("http://")).unwrap_or(url);
    rest.strip_prefix("www.").unwrap_or(rest).split('/').next().unwrap_or(rest)
}
