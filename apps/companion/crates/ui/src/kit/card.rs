use rune::el::IntoPressHandler;
use rune::{El, IntoTextStr, col, el, row};

use super::Parts;
use crate::{Look, Ui};

/// A row in a [`Look::group`]: `look.row("Theme").detail("Follows the phone").trailing(..)`. It turns into an [`El`]
/// where one is asked for, or with [`Row::el`].
pub struct Row {
    look: Look,
    title: El,
    detail: Option<El>,
    leading: Option<El>,
    trailing: Option<El>,
    dim: bool,
    press: Option<Box<dyn FnOnce(El) -> El>>,
}

impl Row {
    #[must_use]
    pub fn detail(mut self, words: impl IntoTextStr) -> Self {
        self.detail = Some(self.look.text(12.5, words).color(self.look.muted));
        self
    }

    #[must_use]
    pub fn leading(mut self, el: El) -> Self {
        self.leading = Some(el);
        self
    }

    #[must_use]
    pub fn trailing(mut self, el: El) -> Self {
        self.trailing = Some(el);
        self
    }

    #[must_use]
    pub fn dim(mut self, on: bool) -> Self {
        self.dim = on;
        self
    }

    #[must_use]
    pub fn on_press<M: 'static>(mut self, handler: impl IntoPressHandler<M> + 'static) -> Self {
        self.press = Some(Box::new(move |el| el.on_press(handler)));
        self
    }

    pub fn el(self) -> El {
        let look = self.look;
        let words = col().grow(1.0).min_w(0.0).gap(2.0).child(self.title).maybe(self.detail);
        let row = row().w_full().min_h(54.0).px(18.0).py(10.0).gap(12.0).center_y().maybe(self.leading).child(words).maybe(self.trailing);
        let row = if self.dim { row.dim(0.5) } else { row };
        match self.press {
            Some(press) => press(row.role("button").hover_fill(look.ink_at(0.04)).press_fill(look.ink_at(0.07))),
            None => row,
        }
    }
}

impl From<Row> for El {
    fn from(row: Row) -> El {
        row.el()
    }
}

impl Look {
    pub fn row(self, title: impl IntoTextStr) -> Row {
        Row { look: self, title: self.text(15.0, title), detail: None, leading: None, trailing: None, dim: false, press: None }
    }

    /// The small heading over a group.
    pub fn group_label(self, words: impl IntoTextStr) -> El {
        el().w_full()
            .px(6.0)
            .pb(8.0)
            .pt(20.0)
            .child(self.text(13.0, words).font(self.weight(13.0, 600.0)).color(self.muted).role("heading").level(2))
    }

    /// Rows on a quiet rounded surface with hairlines between them. An empty `label` leaves only a little room above.
    pub fn group(self, label: &str, rows: impl IntoIterator<Item = impl Into<El>>) -> El {
        let line = self.ink_at(0.07);
        let rows = rows.into_iter().enumerate().map(|(i, row)| {
            let row: El = row.into();
            if i == 0 { row } else { row.border_sides([1.0, 0.0, 0.0, 0.0], line) }
        });
        col()
            .w_full()
            .child(if label.is_empty() { el().h(10.0) } else { self.group_label(label) })
            .child(self.card(col().w_full().radius(22.0).clip_rounded(22.0)).children(rows))
    }

    /// The one away line every page shows over its last copy, with a Try now that skips the wait. It draws again
    /// each second only while it counts down the last seconds to the next try.
    pub fn away_note(self, ui: &Ui, cx: &rune::Cx<Ui>) -> Option<El> {
        let phone = ui.phone().filter(|phone| !phone.connected)?;
        let summary = ui.snap.phones.iter().find(|summary| summary.id == phone.id);
        let next_try = summary.and_then(|summary| summary.next_try);
        let tick = calm_logic::home::away_tick(true, next_try, cx.unix_ms(), None);
        let now = crate::now(cx, tick.map(|ms| std::time::Duration::from_millis(ms.unsigned_abs())));
        let line = calm_logic::format::away_line(&phone.name, summary.and_then(|summary| summary.last_seen), next_try, now);
        Some(
            self.card(row().key("away-note").w_full().mb(12.0).gap(16.0).center_y().radius(18.0).pl(18.0).pr(10.0).py(10.0))
                .child(self.words(13.5, line).color(self.ink_at(0.7)).grow(1.0).min_w(0.0))
                .child(self.pill("Try now").on_press(|ui: &mut Ui| ui.act(calm_types::WindowKind::Main, calm_types::Action::TryNow))),
        )
    }
}
