use rune::{El, Side, Tx, col, el, text};

use super::Parts;
use crate::toast::Toast;
use crate::{Look, Ui, motion};

/// The strip of toasts above the dock. `above` sits over it: what stays up longer than a toast. `lift` makes room
/// for a page's own strip above the dock.
pub(crate) fn toast_host(ui: &Ui, look: Look, above: Option<El>, lift: f32) -> El {
    let now = ui.toasts.now.as_ref();
    col()
        .key("toasts")
        .pin(Some(0.0), None, Some(0.0), Some(86.0))
        .offset(0.0, -lift)
        .offset_motion(motion::soft())
        .paint_order(50)
        .px(20.0)
        .gap(8.0)
        .items_center()
        .maybe(above)
        .maybe(now.map(|(id, toast)| strip(look, toast).key(format!("toast-{id}"))))
}

fn strip(look: Look, toast: &Toast) -> El {
    let ink = look.strip_ink();
    let word = |words: &str, weight: f32, size: f32| text(words).font(look.weight(size, weight)).color(ink);
    let strip = look.pill_strip(rune::row()).max_w(448.0).h(49.0).px(22.0).gap(20.0).radius(24.5).center_y();
    motion::toast(strip)
        .child(word(&toast.text, 400.0, 14.0).truncate().help_when_truncated(toast.text.clone()).min_w(0.0).shrink())
        .maybe(toast.detail.as_ref().map(|detail| {
            el().key("details")
                .role("button")
                .label("Details")
                .description(detail.clone())
                .focusable(true)
                .help(detail.clone())
                .help_delay(0.0)
                .help_side(Side::Top)
                .dim(0.6)
                .on_hover_change(|ui: &mut Ui, on, tx| ui.hold_toast(tx, on))
                .on_focus_change(|ui: &mut Ui, on, tx| ui.hold_toast(tx, on))
                .child(word("Details", 400.0, 13.0))
        }))
        .maybe(toast.action.as_ref().map(|(label, run)| {
            let run = run.clone();
            el().key("action").role("button").label(&**label).child(word(label, 600.0, 14.0)).hover_group().on_press(
                move |ui: &mut Ui, tx: &mut Tx| {
                    // First, so a toast the action shows is not the one that closes.
                    ui.close_toast(tx);
                    run(ui, tx);
                },
            )
        }))
}
