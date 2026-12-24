use rune::{Curve, Easing, El, IntoTextStr, LiveRegion, ScrollSpec, Transition, col, el, row};

use super::Parts;
use crate::{Look, motion};

/// What a page that is still loading shows.
#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Skeleton {
    Rows,
    Tiles,
}

impl Look {
    /// A scrolling page with the big light title. `trailing` sits at the right of the title.
    pub fn page(self, title: &str, trailing: Option<El>, body: impl IntoIterator<Item = El>) -> El {
        self.scroll_page(672.0, title, trailing, body)
    }

    /// The same, for pages of pictures and wide lists.
    pub fn wide_page(self, title: &str, trailing: Option<El>, body: impl IntoIterator<Item = El>) -> El {
        self.scroll_page(1024.0, title, trailing, body)
    }

    fn scroll_page(self, width: f32, title: &str, trailing: Option<El>, body: impl IntoIterator<Item = El>) -> El {
        col()
            .key("page-scroll")
            .w_full()
            .h_full()
            .min_h(0.0)
            .scroll(ScrollSpec::default())
            .scroll_edge_fade(20.0)
            .px(24.0)
            .pb(128.0)
            .pt(8.0)
            .items_center()
            .child(col().w_full().max_w(width).child(self.page_title(title, trailing)).children(body))
    }

    /// The title row by itself, for a page that lays out its own scrolling.
    pub fn page_title(self, title: &str, trailing: Option<El>) -> El {
        row()
            .key("page-title")
            .w_full()
            .items_end()
            .justify_between()
            .gap(16.0)
            .pb(16.0)
            .pt(6.0)
            .child(motion::rise(self.display(34.0, title), 6.0).role("heading").level(1).min_w(0.0).shrink())
            .maybe(trailing)
    }

    /// Nothing here, and why, and perhaps what to do about it.
    pub fn empty(self, title: impl IntoTextStr, body: &str, action: Option<El>) -> El {
        motion::rise(col().key("empty").w_full().items_center().gap(8.0).px(24.0).py(64.0), 8.0)
            .child(self.words(17.0, title).align(rune::Align::Center))
            .maybe((!body.is_empty()).then(|| {
                self.words(13.5, body)
                    .font(self.style(13.5).lh(13.5 * 1.625))
                    .color(self.ink_at(0.5))
                    .align(rune::Align::Center)
                    .max_w(384.0)
            }))
            .maybe(action.map(|action| el().pt(12.0).child(action)))
    }

    /// Still shapes of what is loading. They fade in after a moment, so a quick answer never flashes them.
    pub fn skeleton(self, kind: Skeleton, count: usize) -> El {
        let shapes = match kind {
            Skeleton::Tiles => el()
                .w_full()
                .auto_fill_columns(150.0)
                .gap(8.0)
                .children((0..count).map(|_| el().aspect_ratio(1.0).radius(14.0).fill(self.surface))),
            Skeleton::Rows => col().w_full().gap(4.0).children((0..count).map(|i| {
                let wide = 0.45 + ((i * 17) % 35) as f32 / 100.0;
                row().w_full().h(56.0).px(8.0).gap(12.0).center_y().child(el().size(32.0, 32.0).radius(9.0).fill(self.surface)).child(
                    col()
                        .grow(1.0)
                        .gap(8.0)
                        .child(el().w_frac(wide).h(12.0).radius(6.0).fill(self.surface))
                        .child(el().w_frac(0.25).h(10.0).radius(5.0).fill(self.surface).dim(0.7)),
                )
            })),
        };
        el().key("skeleton")
            .w_full()
            .pt(8.0)
            .role("status")
            .label("Loading…")
            .busy(true)
            .live_region(LiveRegion::Polite)
            .transition(Transition::opacity())
            .transition_motion(Curve::tween(0.25, Easing::EASE_OUT), Curve::tween(0.08, Easing::EASE_IN))
            .enter_delay(0.15)
            .child(shapes.a11y_hidden())
    }

    /// What scrolls under a floating bar sinks into the page's ground. Put it in the bar's box, before the bar.
    pub fn scroll_edge(self) -> Option<El> {
        self.glass?;
        let deep = self.page.alpha(if self.native() { 0.55 } else { 0.9 });
        let stops = [(0.0, 1.0), (0.3, 0.86), (0.55, 0.5), (0.8, 0.14), (1.0, 0.0)].map(|(at, part)| (at, deep.alpha(deep.a * part)));
        Some(el().pin(Some(0.0), Some(0.0), Some(0.0), Some(0.0)).linear_gradient(0.0, stops).a11y_hidden())
    }
}
