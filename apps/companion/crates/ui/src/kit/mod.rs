//! The parts every page is made of, as methods on [`Look`]: `look.pill("Clear").on_press(..)`.
//! Each takes what it shows and gives back an [`El`], so a page adds its own key, handlers and layout.

mod button;
mod card;
mod field;
pub mod media;
pub mod menu;
mod page;
mod sheet;
mod toast;

use std::cell::Cell;

use calm_types::WindowKind;
use calm_types::bridge::OsName;
use rune::el::IntoPressHandler;
use rune::{Cx, El, Transition, el};

pub use button::Choice;
pub use card::Row;
pub use field::{FIND, PillField, focus_find};
pub use page::Skeleton;
pub use sheet::Sheet;
pub(crate) use toast::toast_host;

use crate::{Look, Ui};

/// Small helpers for building views.
pub trait Parts: Sized {
    fn when(self, on: bool, then: impl FnOnce(Self) -> Self) -> Self {
        if on { then(self) } else { self }
    }
    fn maybe(self, child: Option<El>) -> El;
    /// Answers presses while `on`; otherwise it is dimmed, out of the Tab order, and says so to a screen reader.
    fn press_if<M>(self, on: bool, handler: impl IntoPressHandler<M>) -> El;
}

impl Parts for El {
    fn maybe(self, child: Option<El>) -> El {
        match child {
            Some(child) => self.child(child),
            None => self,
        }
    }

    fn press_if<M>(self, on: bool, handler: impl IntoPressHandler<M>) -> El {
        if on { self.on_press(handler) } else { self.disabled(true).dim(0.4) }
    }
}

impl Ui {
    /// The root of a window: every window's view is `ui.frame(cx, WindowKind::Main, |look, cx| ..)`. It sets the
    /// text colour, focus ring and tooltips, draws an open context menu on top, and after the frame asks the host
    /// for the answers and images the frame read for the first time.
    pub fn frame(&self, cx: &mut Cx<Ui>, window: WindowKind, view: impl FnOnce(Look, &mut Cx<Ui>) -> El) -> El {
        self.queries.begin(window);
        self.images.begin(window);
        // Off the Mac a window's first frames are drawn on the CPU, unless something in them needs the GPU, as the lens
        // does. Rune draws the view again when the GPU takes over. Until then the glass is plain: for a blur, Rune would
        // build GPU pipelines that no later frame uses, and keep them.
        let look = self.look(cx);
        let look = match window {
            WindowKind::Main if self.snap.os == OsName::Darwin || cx.renderer_kind().is_gpu() => look.with_lens(true),
            WindowKind::Main => look.without_blur(),
            _ => look,
        };
        look.apply(cx);
        let content = view(look, cx).children(sheet::places());
        let root = el()
            .w_full()
            .h_full()
            .on_window_focus(|ui: &mut Ui, on, tx| {
                if on {
                    ui.window_focused();
                }
                tx.live_only();
            })
            .child(content)
            .maybe(menu::layer(self, look, window));
        if self.queries.has_wants() || self.images.has_wants() { root.child(settler()) } else { root }
    }
}

/// Mounts once per frame that read something new; mounting is what runs [`Ui::settle`] right after the frame.
fn settler() -> El {
    thread_local!(static MADE: Cell<u64> = const { Cell::new(0) });
    let made = MADE.with(|made| {
        made.set(made.get() + 1);
        made.get()
    });
    settles(el().key(format!("settle-{made}")).absolute(0.0, 0.0).size(0.0, 0.0).transition(Transition::none()))
}

/// Asks for what `el` read when it shows. Rows of a long list are built after the window's view, so what they read
/// for the first time needs this; [`Look::phone_image`] has it already.
pub fn settles(el: El) -> El {
    el.on_mount(|ui: &mut Ui, tx| {
        ui.settle();
        tx.live_only();
    })
}
