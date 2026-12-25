use std::borrow::Cow;
use std::rc::Rc;

use calm_logic_host::accelerator::shortcut_keys;
use calm_types::bridge::OsName;
use rune::{El, Icon, IntoTextStr, Tx, el, icon, row, text};

use super::Parts;
use crate::theme::drop;
use crate::{Look, Ui, motion};

/// One option of [`Look::segmented`].
pub struct Choice<T> {
    pub value: T,
    pub label: Cow<'static, str>,
    pub icon: Option<&'static Icon>,
}

impl<T> Choice<T> {
    pub fn new(value: T, label: impl Into<Cow<'static, str>>) -> Self {
        Self { value, label: label.into(), icon: None }
    }

    #[must_use]
    pub fn icon(mut self, icon: &'static Icon) -> Self {
        self.icon = Some(icon);
        self
    }
}

#[derive(Clone, Copy, PartialEq)]
enum Fit {
    /// Each choice is at least as wide as its words.
    Words,
    Even,
    Tall,
    /// Icons alone.
    Icons,
}

impl Look {
    /// A line icon in ink. `.color(..)` and `.icon_stroke_scale(..)` change it.
    pub fn icon(self, glyph: &'static Icon, size: f32) -> El {
        icon(glyph, size).color(self.ink)
    }

    fn capsule(self, h: f32, px: f32) -> El {
        motion::pressable(row().h(h).px(px).radius(h / 2.0).center().gap(8.0)).role("button")
    }

    /// The small button in rows and headers.
    pub fn pill(self, label: impl IntoTextStr) -> El {
        self.control(self.capsule(36.0, 14.0)).child(text(label).font(self.style(13.5)).color(self.ink))
    }

    /// A pill that shows a choice: solid ink while `on`.
    pub fn pill_on(self, label: impl IntoTextStr, on: bool) -> El {
        if !on {
            return self.pill(label).checked(false);
        }
        self.capsule(36.0, 14.0).fill(self.ink).checked(true).child(text(label).font(self.style(13.5)).color(self.bg))
    }

    pub fn icon_pill(self, glyph: &'static Icon, label: impl IntoTextStr) -> El {
        self.control(self.capsule(36.0, 14.0)).child(self.icon(glyph, 15.0)).child(text(label).font(self.style(13.5)).color(self.ink))
    }

    /// The one main thing to do on a page or sheet.
    pub fn solid_button(self, label: impl IntoTextStr) -> El {
        self.capsule(44.0, 24.0).fill(self.ink).hover_brightness(0.92).child(text(label).font(self.weight(15.0, 500.0)).color(self.bg))
    }

    pub fn small_solid_button(self, label: impl IntoTextStr) -> El {
        self.capsule(36.0, 20.0).fill(self.ink).hover_brightness(0.92).child(text(label).font(self.weight(14.0, 500.0)).color(self.bg))
    }

    /// The quiet one next to a solid button.
    pub fn ghost_button(self, label: impl IntoTextStr) -> El {
        self.control(self.capsule(44.0, 24.0)).child(text(label).font(self.style(15.0)).color(self.ink))
    }

    /// A round button with only an icon. `label` is its tooltip and its name for a screen reader.
    pub fn round_button(self, glyph: &'static Icon, label: &str, size: f32) -> El {
        self.control(self.circle(label, size)).child(self.icon(glyph, (size * 0.48).round()))
    }

    /// [`Look::round_button`] in solid ink.
    pub fn round_button_on(self, glyph: &'static Icon, label: &str, size: f32) -> El {
        self.circle(label, size).fill(self.ink).child(self.icon(glyph, (size * 0.48).round()).color(self.bg))
    }

    fn circle(self, label: &str, size: f32) -> El {
        motion::pressable(el().size(size, size).radius(size / 2.0).center()).role("button").label(label).help(label)
    }

    /// An on/off switch. Add `.on_press(..)` that turns it over.
    pub fn switch(self, on: bool, label: &str) -> El {
        let (side, x) = if on { (18.0, 21.0) } else { (14.0, 5.0) };
        let knob = el()
            .absolute(0.0, 0.0)
            .animated_width(side, motion::quick())
            .animated_height(side, motion::quick())
            .radius(9.0)
            .offset(x, (26.0 - side) / 2.0)
            .offset_motion(motion::quick())
            .fill(if on { self.bg } else { self.ink_at(0.5) });
        let track = el().size(44.0, 26.0).radius(13.0).role("switch").checked(on).label(label);
        if on { track.fill(self.ink) } else { track.fill(self.ink_at(0.1)).border(1.0, self.ink_at(0.5)) }.child(knob)
    }

    /// One of a few choices, side by side. `key` names it apart from the others in the window, `label` says to a
    /// screen reader what is chosen. Nothing is marked while `value` is none of them.
    pub fn segmented<T: Copy + PartialEq + 'static>(
        self,
        key: &str,
        label: &str,
        value: impl Into<Option<T>>,
        options: impl IntoIterator<Item = Choice<T>>,
        change: impl Fn(&mut Ui, &mut Tx, T) + 'static,
    ) -> El {
        self.segments(key, label, value, options, change, Fit::Words)
    }

    /// For a place of a set width, which the choices share evenly however long their words are.
    pub fn segmented_even<T: Copy + PartialEq + 'static>(
        self,
        key: &str,
        label: &str,
        value: impl Into<Option<T>>,
        options: impl IntoIterator<Item = Choice<T>>,
        change: impl Fn(&mut Ui, &mut Tx, T) + 'static,
    ) -> El {
        self.segments(key, label, value, options, change, Fit::Even)
    }

    /// The taller [`Look::segmented_even`] for labelled choices that sit in a card.
    pub fn segmented_tall<T: Copy + PartialEq + 'static>(
        self,
        key: &str,
        label: &str,
        value: impl Into<Option<T>>,
        options: impl IntoIterator<Item = Choice<T>>,
        change: impl Fn(&mut Ui, &mut Tx, T) + 'static,
    ) -> El {
        self.segments(key, label, value, options, change, Fit::Tall)
    }

    /// Icons alone, named by their tooltips.
    pub fn segmented_icons<T: Copy + PartialEq + 'static>(
        self,
        key: &str,
        label: &str,
        value: impl Into<Option<T>>,
        options: impl IntoIterator<Item = Choice<T>>,
        change: impl Fn(&mut Ui, &mut Tx, T) + 'static,
    ) -> El {
        self.segments(key, label, value, options, change, Fit::Icons)
    }

    fn segments<T: Copy + PartialEq + 'static>(
        self,
        key: &str,
        label: &str,
        value: impl Into<Option<T>>,
        options: impl IntoIterator<Item = Choice<T>>,
        change: impl Fn(&mut Ui, &mut Tx, T) + 'static,
        fit: Fit,
    ) -> El {
        let (change, value) = (Rc::new(change), value.into());
        let icons = fit == Fit::Icons;
        let (height, px) = match fit {
            Fit::Tall => (40.0, 12.0),
            Fit::Icons => (32.0, 10.0),
            Fit::Words | Fit::Even => (34.25, 12.0),
        };
        // Capsules, one inside the other.
        let (outer, inner) = (height / 2.0 + 4.0, height / 2.0);
        let options: Vec<_> = options.into_iter().collect();
        let labels: Vec<_> = options.iter().map(|option| option.label.clone()).collect();
        let track = row().fill(self.surface);
        track.key(key).padding(4.0).gap(4.0).radius(outer).role("group").label(label).children(options.into_iter().enumerate().map(
            |(i, option)| {
                let on = value == Some(option.value);
                let ink = if on { self.ink } else { self.ink_at(0.6) };
                let change = change.clone();
                let words = row()
                    .center()
                    .gap(6.0)
                    .maybe(option.icon.map(|glyph| self.icon(glyph, 16.0).color(ink).group_color(self.ink)))
                    .maybe((!icons).then(|| text(&*option.label).font(self.style(13.5)).color(ink).group_color(self.ink)));
                // Two profiles may have one name.
                let twin = labels[..i].contains(&option.label);
                el().key(if twin { format!("{} {i}", option.label) } else { option.label.to_string() })
                    .grow(1.0)
                    .h(height)
                    .when(fit != Fit::Words, |segment| segment.min_w(0.0))
                    .when(icons, |segment| segment.help(option.label.to_string()))
                    .px(px)
                    .radius(inner)
                    .center()
                    .hover_group()
                    .role("button")
                    .label(&*option.label)
                    .checked(on)
                    .maybe(on.then(|| {
                        el().pin(Some(0.0), Some(0.0), Some(0.0), Some(0.0))
                            .radius(inner)
                            .when(true, |thumb| self.thumb(thumb))
                            .matched(format!("{key}-thumb"))
                            .matched_in_place()
                            .matched_motion(motion::quick())
                    }))
                    .child(words)
                    .on_press(move |ui: &mut Ui, tx: &mut Tx| change(ui, tx, option.value))
            },
        ))
    }

    /// The gliding mark behind what is chosen.
    pub fn thumb(self, el: El) -> El {
        match self.glass {
            Some(glass) if self.dark => el.fill(glass.thumb).border_gradient(1.0, glass.rim, glass.edge),
            Some(glass) => {
                el.fill(glass.thumb).box_shadow(drop(1.0, 3.0, 0.0, glass.shadow)).box_shadow(drop(4.0, 12.0, -4.0, glass.shadow))
            }
            None => el.fill(self.strong),
        }
    }

    /// A value on a line from `from` to `to`, by drag, arrows or a screen reader. `change` runs while it moves.
    pub fn slider(
        self,
        key: &str,
        label: &str,
        value: f32,
        (from, to): (f32, f32),
        step: f32,
        change: impl Fn(&mut Ui, &mut Tx, f32) + 'static,
    ) -> El {
        let change = Rc::new(change);
        let span = (to - from).max(f32::EPSILON);
        let at = ((value - from) / span).clamp(0.0, 1.0);
        let snapped = move |raw: f32| (from + ((raw - from) / step).round() * step).clamp(from, to);
        let (dragged, set, stepped) = (change.clone(), change.clone(), change);
        el().key(key)
            .h(24.0)
            .w_full()
            .center_y()
            .role("slider")
            .label(label)
            .range_value(f64::from(value), f64::from(from), f64::from(to))
            .range_step(f64::from(step))
            .child(
                row()
                    .w_full()
                    .center_y()
                    .child(el().h(4.0).grow(at.max(0.0001)).radius(2.0).fill(self.ink))
                    .child(el().size(14.0, 14.0).radius(7.0).fill(self.ink))
                    .child(el().h(4.0).grow((1.0 - at).max(0.0001)).radius(2.0).fill(self.ink_at(0.15))),
            )
            .on_drag(move |ui: &mut Ui, drag, tx| {
                let x = ((drag.x - 7.0) / (drag.w - 14.0).max(1.0)).clamp(0.0, 1.0);
                dragged(ui, tx, snapped(from + x * span));
            })
            .on_set_value(move |ui: &mut Ui, raw, tx| set(ui, tx, snapped(raw as f32)))
            .on_step(move |ui: &mut Ui, by, tx| stepped(ui, tx, snapped(value + step * by as f32)))
    }

    /// A shortcut as keycaps, one per key.
    pub fn keys(self, accelerator: &str, os: OsName) -> El {
        self.caps(accelerator, os, false)
    }

    /// The smaller, fainter keycaps for a hint inside something else.
    pub fn quiet_keys(self, accelerator: &str, os: OsName) -> El {
        self.caps(accelerator, os, true)
    }

    fn caps(self, accelerator: &str, os: OsName, quiet: bool) -> El {
        let keys = shortcut_keys(accelerator, os);
        let (gap, side, px, size) = if quiet { (3.0, 20.0, 5.0, 11.0) } else { (4.0, 24.0, 6.0, 12.5) };
        row().gap(gap).center_y().role("img").label(keys.join(" ")).children(keys.into_iter().map(|key| {
            let cap = el().h(side).min_w(side).px(px).radius(6.0).center().fill(self.ink_at(if quiet { 0.07 } else { 0.09 }));
            let ink = if quiet { self.muted } else { self.ink_at(0.8) };
            cap.when(!quiet, |cap| {
                cap.box_shadow(rune::Shadow { x: 0.0, y: -1.0, blur: 0.0, spread: 0.0, color: self.ink_at(0.12), inset: true })
            })
            .child(text(key).font(self.style(size).lh(size)).color(ink).a11y_hidden())
        }))
    }
}
