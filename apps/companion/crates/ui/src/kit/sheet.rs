use rune::{Curve, Easing, Edge, El, ScrollSpec, SpringPair, Transition, Tx, col, el};

use super::Parts;
use crate::state::Run;
use crate::{Look, Ui, motion};

/// The bottom sheet, for a question or a small form over the page. Build it only while it is open:
///
/// `.maybe(page.asking.then(|| look.sheet("delete", close).title("Delete photo?").el([..])))`
///
/// It covers the whole window wherever in the page it is built. It traps the keyboard, and Escape or a press beside
/// it closes it.
pub struct Sheet {
    look: Look,
    key: String,
    title: Option<String>,
    top: bool,
    close: Run,
}

impl Sheet {
    #[must_use]
    pub fn title(mut self, title: impl Into<String>) -> Self {
        self.title = Some(title.into());
        self
    }

    /// Over toasts and the work pill too, for a question that can come up while one of them shows.
    #[must_use]
    pub fn top(mut self) -> Self {
        self.top = true;
        self
    }

    pub fn el(self, body: impl IntoIterator<Item = El>) -> El {
        let look = self.look;
        let glass = look.glass.is_some();
        let (close, leave) = (self.close.clone(), self.close);
        let name = self.title.clone().unwrap_or_default();
        let content = col()
            .mount_whole()
            .w_full()
            .min_h(0.0)
            .shrink()
            .scroll(ScrollSpec::default())
            .px(20.0)
            .pb(24.0)
            .pt(12.0)
            .child(el().w_full().center().pb(12.0).child(el().size(36.0, 4.0).radius(2.0).fill(look.ink_at(0.25))))
            .maybe(self.title.map(|title| el().px(4.0).pb(12.0).pt(8.0).child(look.display(24.0, title).role("heading").level(1))))
            .children(body);
        let sheet = col().key("panel").w_full().max_w(576.0).min_h(0.0).shrink().occludes(true);
        let sheet = if glass {
            look.panel(sheet.radius(26.0).clip_rounded(26.0))
        } else {
            sheet.fill(look.bg).corners([28.0, 28.0, 0.0, 0.0]).box_shadow(rune::Shadow {
                x: 0.0,
                y: -1.0,
                blur: 0.0,
                spread: 0.0,
                color: look.strong,
                inset: false,
            })
        };
        let sheet = sheet.role("dialog").label(name).modal_tx(true, move |ui: &mut Ui, tx| close(ui, tx)).child(content);
        let shade = el()
            .key("shade")
            .pin(Some(0.0), Some(0.0), Some(0.0), Some(0.0))
            .fill(rune::Color::BLACK.alpha(if glass { 0.3 } else { 0.5 }))
            .radius(if glass { crate::theme::WINDOW_RADIUS } else { 0.0 })
            .transition(Transition::opacity())
            .transition_motion(Curve::tween(0.2, Easing::EASE_OUT), Curve::tween(0.2, Easing::EASE_OUT))
            .occludes(true)
            .on_press(move |ui: &mut Ui, tx: &mut Tx| leave(ui, tx))
            .focusable(false)
            .a11y_hidden();
        // Only the outermost element that leaves plays its exit, so the shade and the sheet are portals of their own.
        let travels = col()
            .key("sheet")
            .pin(Some(0.0), None, Some(0.0), Some(0.0))
            .max_h_frac(0.85)
            .items_center()
            .when(glass, |el| el.padding(12.0))
            .transition(Transition::move_edge(Edge::Bottom).fade_last(0.01).springs(SpringPair::new(motion::sheet(), motion::sheet())))
            .transition_motion(motion::sheet(), Curve::tween(0.22, Easing::EASE_IN))
            .child(sheet);
        let target = if self.top { OVER_ALL } else { OVER_PAGE };
        let part = |name: &str, content| el().key(name).absolute(0.0, 0.0).size(0.0, 0.0).portal(target, content);
        el().key(self.key).absolute(0.0, 0.0).size(0.0, 0.0).child(part("behind", shade)).child(part("front", travels))
    }
}

const OVER_PAGE: &str = "over-page";
const OVER_ALL: &str = "over-all";

/// Where a window's sheets are drawn, whatever part of it opens them: over its page and dock, and over everything.
pub(super) fn places() -> [El; 2] {
    [(OVER_PAGE, 40), (OVER_ALL, 60)]
        .map(|(name, order)| el().key(name).pin(Some(0.0), Some(0.0), Some(0.0), Some(0.0)).paint_order(order).overlay_target(name))
}

impl Look {
    pub fn sheet(self, key: &str, close: impl Fn(&mut Ui, &mut Tx) + 'static) -> Sheet {
        Sheet { look: self, key: key.to_owned(), title: None, top: false, close: std::rc::Rc::new(close) }
    }
}
