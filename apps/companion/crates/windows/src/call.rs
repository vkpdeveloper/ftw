//! The small card for a ringing phone, over everything. The host closes its window when the call stops ringing.

use calm_logic::buildshares::can_text_back;
use calm_logic::home::incoming_call_label;
use calm_logic::phoneerrors::call_error_words;
use calm_types::bridge::OsName;
use calm_types::protocol::CallState;
use calm_types::requests::{CallAnswer, CallDecline, Request};
use calm_types::{Action, Snapshot, WindowKind};
use calm_ui::{Look, Page, Parts, Ui, motion};
use rune::{Color, Cx, El, SpringPair, Transition, Tx, col, el, row, text};

use crate::{Focus, Layer, Place, WindowSpec, room};

const RADIUS: f32 = 24.0;

pub fn spec(liquid: bool) -> WindowSpec {
    WindowSpec {
        kind: WindowKind::Call,
        title: "Incoming call",
        size: if liquid { (364.0, 128.0) } else { (412.0, 176.0) },
        min_size: None,
        glass_radius: liquid.then_some(RADIUS),
        system_shadow: liquid,
        bare: true,
        layer: Layer::OnTop,
        focus: Focus::OnClick,
        // Off a Mac the room for the shadow already keeps the card from the edges.
        place: Place::Corner(if liquid { 24.0 } else { 0.0 }),
        overlay: true,
        click_through: false,
        kept: false,
    }
}

pub fn install(ui: &mut Ui) {
    ui.install(CallWindow::default());
}

#[derive(Default)]
pub(crate) struct CallWindow {
    busy: bool,
    error: Option<String>,
}

/// Who rings. Another caller is a new ring, which starts clean.
fn ring(snap: &Snapshot) -> Option<(&Option<String>, &Option<String>)> {
    let call = snap.phone.as_ref()?.call.as_ref()?;
    Some((&call.number, &call.name))
}

impl Page for CallWindow {
    fn on_state(ui: &mut Ui, before: &Snapshot, _: &mut Tx) {
        if ring(before) != ring(&ui.snap) {
            ui.page_mut::<CallWindow>().error = None;
        }
    }
}

fn act<R: Request>(ui: &mut Ui, params: R) {
    let page = ui.page_mut::<CallWindow>();
    page.busy = true;
    page.error = None;
    ui.request_from(WindowKind::Call, params, None, |ui, tx, answer| {
        let phone = ui.phone_name().to_owned();
        let page = ui.page_mut::<CallWindow>();
        page.busy = false;
        tx.animated();
        page.error = answer.err().map(|why| call_error_words(R::T, &why.code, &why.msg, &phone));
    });
}

pub fn view(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    ui.frame(cx, WindowKind::Call, |look, _| {
        let call = ui.phone().and_then(|phone| phone.call.as_ref());
        let page = ui.page::<CallWindow>();
        // Mac and Windows can't take the call's sound: it is answered on the phone. Linux may, once call audio is set up.
        let on_phone = ui.snap.os != OsName::Linux;
        let tall = on_phone || page.error.is_some();
        let name = call.and_then(|call| call.name.as_deref()).filter(|name| !name.is_empty());
        let number = call.and_then(|call| call.number.as_deref()).filter(|number| !number.is_empty());
        let card = col()
            .key("call-card")
            .w_full()
            .justify_center()
            .gap(6.0)
            .px(20.0)
            .radius(RADIUS)
            // Read out as it opens: "Incoming call from Sam", with Decline and Answer inside.
            .role("alertdialog")
            .label(incoming_call_label(name, number))
            .window_drag()
            .child(row().w_full().gap(12.0).center_y().child(comes(who(ui, look, call, name, number), 0)).child(buttons(look, page.busy)))
            .maybe(match &page.error {
                Some(error) => Some(motion::rise(
                    text(error.as_str())
                        .key("call-error")
                        .font(look.style(12.5).lh(12.5 * 1.375))
                        .color(look.ink_at(0.8))
                        .wrap()
                        .max_lines(2)
                        .w_full()
                        .role("alert")
                        .no_window_drag(),
                    6.0,
                )),
                None => on_phone.then(|| comes(look.text(12.5, "Answers on the phone").color(look.muted), 3)),
            });
        // A ring is pushed, and a push alone would land without its entrance.
        let root = el().w_full().h_full().on_mount(|_: &mut Ui, tx| tx.animated());
        if look.native() {
            // The window is the card on native glass, which cannot move with it: its words and buttons do.
            return root.child(look.window_card(card.h_full()));
        }
        let from = Transition::offset(0.0, -18.0).combined(Transition::scale(0.94)).combined(Transition::opacity());
        root.child(room(
            look.window_card(card.animated_height(if tall { 128.0 } else { 108.0 }, motion::soft()))
                .transition(from.springs(SpringPair::new(motion::sheet(), motion::soft())))
                .transition_opacity_motion(motion::fade_in(), motion::fade_out()),
        ))
    })
}

/// Who rings, then what to do about it, one just after the other.
fn comes(el: El, index: usize) -> El {
    motion::rise(el, 10.0).enter_delay(0.05 + index as f32 * 0.035)
}

fn who(ui: &Ui, look: Look, call: Option<&CallState>, name: Option<&str>, number: Option<&str>) -> El {
    let quiet = look.muted;
    // A phone whose build can't share texts gets no Text back.
    let text_back = number.filter(|_| call.is_some() && can_text_back(ui.unshared())).map(|number| {
        let (address, name) = (number.to_owned(), name.map(str::to_owned));
        motion::pressable(el().key("text-back"))
            .hover_group()
            .role("button")
            .child(look.text(12.5, "Text back").color(look.ink_at(0.85)).group_color(look.ink))
            .on_press(move |ui: &mut Ui, _: &mut Tx| {
                ui.act(WindowKind::Call, Action::TextBack { address: address.clone(), name: name.clone() });
            })
    });
    let ringing = if text_back.is_some() { "Ringing · " } else { "Ringing" };
    col()
        .grow(1.0)
        .min_w(0.0)
        .child(row().no_window_drag().child(look.text(12.5, ringing).color(quiet)).maybe(text_back))
        // A number on its own is longer than most names, and has to be read whole.
        .child(
            text(name.or(number).unwrap_or("Unknown number").to_owned())
                .font(look.weight(if name.is_some() { 19.0 } else { 16.0 }, 500.0).lh(26.0))
                .color(look.ink)
                .truncate(),
        )
        .maybe(name.and(number).map(|number| look.text(12.5, number.to_owned()).color(look.muted)))
}

fn buttons(look: Look, busy: bool) -> El {
    let button = |words: &'static str, style: rune::TextStyle, ink: Color| {
        motion::pressable(row().key(words).h(40.0).px(15.0).radius(20.0).center()).role("button").child(text(words).font(style).color(ink))
    };
    let decline = look.control(button("Decline", look.style(14.0), look.ink));
    let answer = button("Answer", look.weight(14.0, 500.0), look.bg).fill(look.ink).hover_brightness(0.92);
    row()
        .gap(8.0)
        .no_window_drag()
        .child(comes(decline.press_if(!busy, |ui: &mut Ui, _: &mut Tx| act(ui, CallDecline {})), 1))
        .child(comes(answer.press_if(!busy, |ui: &mut Ui, _: &mut Tx| act(ui, CallAnswer {})), 2))
}
