//! Small pieces these pages share.

use std::path::PathBuf;
use std::sync::atomic::{AtomicU32, Ordering};

use calm_ui::icons::ARROW_UP_02;
use calm_ui::{Look, Parts, Ui, motion};
use rune::{ClipboardContent, El, IntoTextStr, ScrollSpec, SpringPair, Transition, Tx, col, el, row};

/// From this window width a list and what is picked in it sit side by side.
pub const WIDE: f32 = 768.0;

/// Words that can be picked out and copied.
pub fn selectable(look: Look, words: El) -> El {
    words.selectable(true).selection_color(look.ink_at(0.25))
}

/// The room the dock takes at the bottom of the window. What scrolls goes on under it.
pub const DOCK: f32 = 104.0;
/// What sits above the dock keeps this far from the window's bottom.
pub const ABOVE_DOCK: f32 = 88.0;
/// How far a conversation fades as it goes under the field that floats over its end.
pub const SINKS: f32 = 44.0;

/// Runs `run` when it shows, in the same frame and before it is drawn: for what follows from an answer a view just
/// got, which no push tells. A new `key` runs it again.
pub fn once(key: impl std::fmt::Display, run: impl Fn(&mut Ui, &mut Tx) + 'static) -> El {
    el().key(format!("once-{key}")).absolute(0.0, 0.0).size(0.0, 0.0).transition(Transition::none()).on_mount(run)
}

/// The phone's name inside a sentence.
pub fn phone_name(ui: &Ui) -> &str {
    ui.phone().map(|phone| phone.name.as_str()).filter(|name| !name.is_empty()).unwrap_or("the phone")
}

/// The round pill around a text field, as the kit's `PillField` draws it. That one cannot take a paste of files.
pub fn field_pill(look: Look, key: &str, focused: bool) -> El {
    look.field_box(row().key(key).w_full().h(48.0).radius(24.0).pl(20.0).pr(5.0).gap(8.0).center_y(), focused)
}

/// Glass under a field that a conversation passes beneath. A flat window has none, so there it only covers.
pub fn floating(look: Look, radius: f32, field: El) -> El {
    let under = el().w_full().radius(radius);
    if look.glass.is_some() { look.panel(under) } else { under.fill(look.bg) }.child(field)
}

/// A conversation that opens: it comes from the side of the list its row is in.
pub fn opens(el: El, wide: bool) -> El {
    let from = if wide { -18.0 } else { 36.0 };
    let comes = Transition::offset(from, 0.0).combined(Transition::opacity());
    el.transition(Transition::asymmetric(comes.springs(SpringPair::new(motion::soft(), motion::soft())), Transition::opacity()))
        .transition_opacity_motion(motion::fade_in(), motion::fade_out())
}

/// The mark behind the picked row of a list. It glides to the next one picked.
pub fn picked(look: Look, list: &str, radius: f32) -> El {
    look.thumb(el().key("picked").pin(Some(0.0), Some(0.0), Some(0.0), Some(0.0)).radius(radius))
        .a11y_hidden()
        .matched(format!("{list}-picked"))
        .matched_in_place()
        .matched_motion(motion::quick())
}

/// The arrow that sends, solid when there is something to send.
pub fn send_button(ui: &Ui, look: Look, ready: bool) -> El {
    let label = if ui.connected() { "Send".into() } else { format!("Send when {} is back", phone_name(ui)) };
    if ready { look.round_button_on(&ARROW_UP_02, &label, 38.0) } else { look.round_button(&ARROW_UP_02, &label, 38.0) }
}

/// Words that are a button. They take presses a little above and below them, and take no more room for it.
pub fn word_button() -> El {
    el().role("button").radius(12.0).py(3.0).my(-3.0).hover_group()
}

/// Muted words that are a button, in full ink under the pointer.
pub fn quiet_button(look: Look, size: f32, words: impl IntoTextStr) -> El {
    word_button().child(look.text(size, words).color(look.muted).group_color(look.ink))
}

/// Muted words on one line, as wide as their place.
pub fn quiet(look: Look, size: f32, words: impl IntoTextStr) -> El {
    look.text(size, words).color(look.muted)
}

/// The left column of a page with a list and what is picked in it.
pub fn list_column(wide: bool, width: f32) -> El {
    let column = col().key("list").h_full().min_h(0.0);
    if wide { column.w(width) } else { column.w_full() }
}

/// The scrolling part of a column.
pub fn scroller(key: &str) -> El {
    col().key(key).w_full().grow(1.0).min_h(0.0).scroll(ScrollSpec::default())
}

/// Clears a text field's words when there are any.
pub fn clear_button(look: Look, run: impl Fn(&mut Ui, &mut Tx) + 'static) -> El {
    motion::pressable(el().key("clear-search").size(28.0, 28.0).mr(8.0).radius(14.0).center())
        .role("button")
        .label("Clear search")
        .hover_group()
        .hover_fill(look.strong)
        .child(look.icon(&calm_ui::icons::CANCEL_01, 14.0).color(look.muted).group_color(look.ink))
        .on_press(run)
}

/// The files a paste holds; a copied picture becomes a file of its own first. Empty for a paste of words.
pub fn pasted_files(content: &ClipboardContent) -> Vec<PathBuf> {
    if !content.files().is_empty() {
        return content.files().to_vec();
    }
    // A copied table or web page can carry a picture of itself beside its words. The words are what is wanted.
    if !content.text().trim().is_empty() {
        return Vec::new();
    }
    content.image().and_then(|image| keep_picture(image.png())).into_iter().collect()
}

fn keep_picture(png: &[u8]) -> Option<PathBuf> {
    static MADE: AtomicU32 = AtomicU32::new(1);
    let mut options = std::fs::OpenOptions::new();
    options.write(true).create_new(true);
    // Other people on this computer can read the temporary folder.
    #[cfg(unix)]
    std::os::unix::fs::OpenOptionsExt::mode(&mut options, 0o600);
    for _ in 0..100 {
        let name = format!("Pasted picture {}-{}.png", std::process::id(), MADE.fetch_add(1, Ordering::Relaxed));
        let path = std::env::temp_dir().join(name);
        match options.open(&path) {
            Ok(mut file) => return std::io::Write::write_all(&mut file, png).ok().map(|()| path),
            Err(why) if why.kind() == std::io::ErrorKind::AlreadyExists => {}
            Err(_) => return None,
        }
    }
    None
}

/// A page that cannot show its list: the title, and why.
pub fn told(look: Look, title: &str, why: Option<El>) -> El {
    look.page(title, None, why)
}

/// Fills the rest of a page for something in its middle.
pub fn middle(child: Option<El>) -> El {
    el().w_full().grow(1.0).min_h(0.0).center().maybe(child)
}
