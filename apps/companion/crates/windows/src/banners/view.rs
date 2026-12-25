//! The stack: the cards that show, the edges of the ones behind them, and Clear all.

use calm_logic::banners::spoken_banner;
use calm_types::WindowKind;
use calm_ui::theme::{drop, over, rgb};
use calm_ui::{Look, Parts, Ui, motion};
use rune::{Color, Cx, El, LiveRegion, PointerEvent, Shadow, SpringPair, SystemMaterial, Transition, Tx, col, el, row, text};

use super::{BannerWindow, Goes, REPLY, card, clear_all, laid_out, point, pointed};

const PEEK_STEP: f32 = 8.0;
const PEEK_HEIGHT: f32 = 48.0;
/// Room for a peek's shadow around the sliver that shows.
const PEEK_ROOM: f32 = 24.0;
/// A banner's own colour: dark whatever the theme.
pub(super) const DARK: u32 = 0x1e1e21;

pub fn view(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    ui.frame(cx, WindowKind::Banner, |look, cx| {
        let look = look.always_dark();
        cx.foreground(look.ink);
        cx.focus_ring(2.0, 2.0, look.ink_at(0.55));
        let page = ui.page::<BannerWindow>();
        let visible = page.visible();
        let hidden = page.list.len() - visible;
        let peeks = if page.expanded { 0 } else { hidden.min(2) };
        let now = cx.unix_ms();
        let cards = page.list.iter().take(visible).enumerate().map(|(at, shown)| {
            let side = Transition::offset(380.0, 0.0).combined(Transition::opacity());
            let behind = Transition::offset(0.0, -36.0).combined(Transition::scale(0.94)).combined(Transition::opacity());
            // A new card slides in from the side; one shown by fanning out drops from behind the top card.
            let comes = if at == 0 { side } else { behind };
            let card = el()
                .key("slides")
                .w_full()
                .transition(comes.springs(SpringPair::new(motion::soft(), motion::soft())))
                .enter_delay(at.saturating_sub(1).min(6) as f32 * 0.025)
                .child(card::card(ui, look, page, shown, now));
            // The edges behind stay where they are while a new card slides over them.
            el().key(shown.banner.id.clone())
                .w_full()
                .when(at == 0 && peeks > 0, |el| el.mb(peeks as f32 * PEEK_STEP))
                .transition(Transition::none())
                .motion(motion::soft())
                .children((1..=if at == 0 { peeks } else { 0 }).rev().map(|depth| peek(look, depth)))
                .child(card)
        });
        // A closed card slides away; one still in the list tucks back behind the top card.
        let goes = match page.goes {
            Goes::Away => Transition::offset(380.0, 0.0),
            Goes::Tucked => Transition::offset(0.0, -36.0).combined(Transition::scale(0.94)),
            Goes::Under => Transition::offset(0.0, PEEK_STEP).combined(Transition::scale(0.94)),
        };
        let all = page.expanded.then(|| {
            motion::fade(row().key("more").w_full().justify_end().gap(8.0))
                .motion(motion::soft())
                .child(motion::pressable(stack_pill(look, "Clear all".to_owned()).key("clear-all")).role("button").on_press(clear_all))
                .maybe((hidden > 0).then(|| stack_pill(look, format!("{hidden} more"))))
        });
        let stack = col()
            .key("stack")
            .w_full()
            .gap(8.0)
            .child_exit(goes.combined(Transition::opacity()).springs(SpringPair::new(motion::soft(), motion::soft())))
            .on_hover_change(|ui: &mut Ui, on, tx| pointed(ui, tx, on))
            .children(cards)
            .maybe(all);
        col()
            .w_full()
            .h_full()
            .when(page.bottom, |root| {
                let off = |ui: &mut Ui, _: PointerEvent, tx: &mut Tx| point(ui, tx, false);
                root.on_hover_change(|ui: &mut Ui, on, tx| {
                    if !on {
                        point(ui, tx, false);
                    }
                })
                .child(el().key("above").w_full().grow(1.0).on_pointer_move_local(off))
            })
            .child(
                // The newest banner, read out politely by screen readers; the cards themselves stay quiet.
                el().absolute(0.0, 0.0)
                    .size(1.0, 1.0)
                    .role("status")
                    .live_region(LiveRegion::Polite)
                    .label(page.list.first().map(|shown| spoken_banner(&shown.banner)).unwrap_or_default()),
            )
            .child(
                el().key("stack-room")
                    .w_full()
                    .px(16.0)
                    .pt(12.0)
                    .pb(20.0)
                    .on_layout_tx(|ui: &mut Ui, [_, _, _, h], tx| laid_out(ui, h, tx))
                    .child(stack),
            )
    })
    // Only the window's root hears of its focus, a moment after the press that asks for it.
    .on_window_focus(|ui: &mut Ui, on, tx: &mut Tx| {
        if on && ui.page::<BannerWindow>().replying.is_some() {
            tx.focus(REPLY, false);
        }
    })
}

pub(super) fn ring(look: Look) -> Shadow {
    drop(0.0, 0.0, 1.0, look.strong)
}

/// A piece of the stack: a card, or a pill below it. Its shadow stays inside the window's room.
///
/// On a Mac each is Apple's own glass, which takes the place of the piece's fill; the dark that keeps white words
/// readable is a layer over it. A piece the system draws no glass for keeps the fill, so it is never see-through.
pub(super) fn floating(look: Look, piece: El, radius: f32) -> El {
    let piece = piece.radius(radius);
    let Some(glass) = look.glass else {
        return piece.fill(look.bg).box_shadow(ring(look)).box_shadow(drop(10.0, 30.0, 0.0, Color::BLACK.alpha(0.35)));
    };
    let piece = piece.fill(rgb(DARK, 1.0)).box_shadow(drop(8.0, 24.0, -8.0, Color::BLACK.alpha(0.5)));
    if glass.native && glass.blurs {
        let tint = el().pin(Some(0.0), Some(0.0), Some(0.0), Some(0.0)).radius(radius).a11y_hidden();
        return piece.system_material(SystemMaterial::Glass).child(look.window_card(tint));
    }
    look.rim(piece.gradient(glass.sheen, glass.sheen.alpha(0.0))).box_shadow(drop(0.0, 0.0, 1.0, Color::BLACK.alpha(0.5)))
}

fn stack_pill(look: Look, words: String) -> El {
    floating(look, el().hit().hover_group().h(32.0).px(14.0).center(), 16.0)
        .child(text(words).font(look.style(13.0)).color(look.ink_at(0.8)).group_color(look.ink))
}

/// An edge of a card waiting behind the top one; deeper ones sit lower, narrower and darker.
fn peek(look: Look, depth: usize) -> El {
    let step = depth as f32;
    let edge = el().h(PEEK_HEIGHT).radius(20.0);
    let edge = match look.glass {
        Some(_) => look.rim(edge.fill(over(Color::BLACK.alpha(0.14 * step), rgb(DARK, 1.0)))).box_shadow(drop(
            6.0,
            16.0,
            -6.0,
            Color::BLACK.alpha(0.5),
        )),
        None => edge.fill(look.bg).box_shadow(ring(look)).box_shadow(drop(6.0, 16.0, 0.0, Color::BLACK.alpha(0.3))),
    };
    let behind = el().key(format!("peek-{depth}")).a11y_hidden();
    let behind = if look.native() {
        // The card in front is glass, which lies below all that is drawn here: only the sliver under it may be drawn.
        // It starts where the card's corners end.
        let side = 8.0 + step * 14.0 - PEEK_ROOM;
        behind.pin(Some(side), None, Some(side), Some(-step * PEEK_STEP - PEEK_ROOM)).h(PEEK_STEP + PEEK_ROOM).clip_y().child(edge.pin(
            Some(PEEK_ROOM),
            None,
            Some(PEEK_ROOM),
            Some(PEEK_ROOM),
        ))
    } else {
        behind.pin(Some(step * 12.0), None, Some(step * 12.0), Some(-step * PEEK_STEP)).child(edge.w_full())
    };
    motion::rise(behind, -step * PEEK_STEP)
}
