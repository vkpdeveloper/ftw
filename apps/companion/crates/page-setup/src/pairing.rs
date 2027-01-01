//! Pairing a phone, in two places with the same parts: a full page on Home while no phone is paired, and the Add a
//! phone sheet in Settings for another one. After either, "You're set" offers the useful defaults.

use std::time::Duration;

use calm_logic::format::routes_label;
use calm_logic::pairing::{PAIR_HELP_AFTER_MS, PAIRING_REFRESH_MS, pair_checklist, pair_help_due};
use calm_logic::qr::{QrEcc, qr_matrix, qr_path};
use calm_logic_host::appmenu::CALMOS_SITE;
use calm_logic_host::shortcuts::shortcut_label;
use calm_types::action::SettingsPatch;
use calm_types::bridge::{Candidate, PairStage, Pairing, ShortcutId};
use calm_types::{Action, Millis, Snapshot, View, WindowKind};
use calm_ui::icons::{CHECKMARK_CIRCLE_02, REFRESH_01};
use calm_ui::kit::Parts;
use calm_ui::{Look, Page, TimerId, Ui, motion, now};
use rune::{Align, Color, Cx, El, Family, Link, ScrollSpec, Shape, Span, TextEdit, Tx, canvas, col, el, rich, row};

use crate::parts::{detail, flat_group, prose, row_of, told};

/// Where Pair a computer is in the phone app, as the phone names it.
const ON_THE_PHONE: &str = "On your phone, in CalmOS: tap the round button in the dock, pick Settings, then Computers > Pair a computer.";
/// A window this wide has the title and the code at their full size.
const ROOM_FOR_BIG: f32 = 900.0;
const NO_KEYS: &str = "There is no safe place to keep the pairing key.";
/// Before the host lets a code lapse (2 minutes).
const FRESH_CODE: Duration = Duration::from_secs(100);
/// How long the refresh icon takes to turn and come back.
const TURN: Duration = Duration::from_millis(600);

#[derive(Default)]
pub struct Pair {
    live: Option<Live>,
    /// The Add a phone sheet is open.
    adding: bool,
    /// The window is hidden, so no code is up and nothing looks for phones.
    away: bool,
    set: Option<YoureSet>,
}

/// Found phones kept fresh, and a pairing QR code while nothing is pairing, for as long as one of the two shows.
struct Live {
    place: Place,
    since: Millis,
    typed: Option<TextEdit>,
    qr: Option<Qr>,
    refreshing: bool,
    look: Option<TimerId>,
    turn: Option<TimerId>,
    code: Option<TimerId>,
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Place {
    Page,
    Sheet,
}

struct Qr {
    size: usize,
    path: String,
}

/// What the switches of "You're set" show; kept when the card closes.
struct YoureSet {
    phone: String,
    login: bool,
    clipboard: bool,
    history: bool,
}

/// The pairing these places show: one the phone asked for is asked about over every page instead ([`pair_asked`]).
fn here(pairing: Option<&Pairing>) -> Option<&PairStage> {
    pairing.filter(|pairing| pairing.asked != Some(true)).map(|pairing| &pairing.stage)
}

/// One that has not come to its end.
fn working(pairing: Option<&Pairing>) -> Option<&PairStage> {
    here(pairing).filter(|stage| !matches!(stage, PairStage::Done { .. }))
}

fn paired(snap: &Snapshot) -> Option<&str> {
    match &snap.pairing.as_ref()?.stage {
        PairStage::Done { name } => Some(name),
        _ => None,
    }
}

impl Page for Pair {
    fn on_state(ui: &mut Ui, before: &Snapshot, tx: &mut Tx) {
        let snap = ui.snap.clone();
        match (before.pairing.is_some(), snap.pairing.is_some()) {
            (false, true) => stop_code(ui),
            (true, false) => start_code(ui, tx),
            _ => {}
        }
        // The list comes back afresh, with its own 20 seconds before it offers help.
        if working(before.pairing.as_ref()).is_some() && working(snap.pairing.as_ref()).is_none() {
            let since = tx.unix_ms();
            if let Some(live) = &mut ui.page_mut::<Self>().live {
                (live.since, live.typed) = (since, None);
            }
        }
        if before.candidates != snap.candidates && ui.page::<Self>().live.is_some() {
            tx.animated();
        }
        if before.pairing != snap.pairing {
            // The code, a phone that asks and "You're set" come up by themselves.
            tx.animated();
            if ui.view == View::Settings && working(snap.pairing.as_ref()).is_some() {
                ui.page_mut::<Self>().adding = true;
            }
        }
        if paired(before) != paired(&snap) {
            offer_defaults(ui);
        }
    }
}

/// Opens "You're set" for a phone that has just paired.
pub fn offer_defaults(ui: &mut Ui) {
    let Some(phone) = paired(&ui.snap).map(str::to_owned) else { return };
    let (clipboard, history) = (ui.snap.settings.clipboard_sync, ui.snap.settings.notif_history);
    let pair = ui.page_mut::<Pair>();
    // The sheet makes way for it, as it offers opening at login.
    pair.adding = false;
    if pair.set.as_ref().is_none_or(|set| set.phone != phone) {
        pair.set = Some(YoureSet { phone, login: true, clipboard, history });
    }
}

/// Settings opened: a pairing that started elsewhere (tray, phone) shows its sheet.
pub fn settings_opened(ui: &mut Ui, _: &mut Tx) {
    let adding = working(ui.snap.pairing.as_ref()).is_some();
    ui.page_mut::<Pair>().adding = adding;
}

pub fn add(ui: &mut Ui, _: &mut Tx) {
    ui.page_mut::<Pair>().adding = true;
}

/// For [`rune::App::on_visibility`]: behind a hidden window no code stays up and nothing looks for phones, as its
/// timers would still run. Both start afresh when it shows.
pub fn window_shown(ui: &mut Ui, shown: bool, tx: &mut Tx) {
    ui.page_mut::<Pair>().away = !shown;
    if shown {
        refresh(ui, tx);
        start_code(ui, tx);
    } else {
        stop_looking(ui);
        stop_code(ui);
    }
}

fn open(ui: &mut Ui, tx: &mut Tx, place: Place) {
    close(ui, None);
    let live = Live { place, since: tx.unix_ms(), typed: None, qr: None, refreshing: false, look: None, turn: None, code: None };
    let pair = ui.page_mut::<Pair>();
    // A window made again while the one before it was hidden is not told that it shows.
    (pair.live, pair.away) = (Some(live), !tx.window_visible());
    refresh(ui, tx);
    start_code(ui, tx);
}

/// `of`: only if that place is the one showing, as the one after it may be up already.
fn close(ui: &mut Ui, of: Option<Place>) {
    let pair = ui.page_mut::<Pair>();
    if !pair.live.as_ref().is_some_and(|live| of.is_none_or(|place| live.place == place)) {
        return;
    }
    stop_code(ui);
    stop_looking(ui);
    ui.page_mut::<Pair>().live = None;
}

/// Each look may sweep the Wi-Fi (hundreds of addresses) and read the tailnet: no more often than this.
fn refresh(ui: &mut Ui, tx: &mut Tx) {
    let pair = ui.page::<Pair>();
    if pair.live.is_none() || pair.away {
        return;
    }
    stop_looking(ui);
    ui.act(WindowKind::Main, Action::RefreshCandidates);
    let look = ui.after(tx, Duration::from_millis(PAIRING_REFRESH_MS as u64), refresh);
    let turn = ui.after(tx, TURN, |ui, _| {
        if let Some(live) = &mut ui.page_mut::<Pair>().live {
            live.refreshing = false;
        }
    });
    if let Some(live) = &mut ui.page_mut::<Pair>().live {
        (live.refreshing, live.look, live.turn) = (true, Some(look), Some(turn));
    }
}

fn stop_looking(ui: &mut Ui) {
    let Some(live) = &mut ui.page_mut::<Pair>().live else { return };
    live.refreshing = false;
    for timer in [live.look.take(), live.turn.take()].into_iter().flatten() {
        ui.cancel(timer);
    }
}

fn wants_code(ui: &Ui) -> bool {
    let pair = ui.page::<Pair>();
    pair.live.is_some() && !pair.away && ui.snap.pairing.is_none()
}

/// A fresh code on open, after a pairing ends, when the window shows again and before the one up lapses.
fn start_code(ui: &mut Ui, tx: &mut Tx) {
    if !wants_code(ui) {
        return;
    }
    ui.ask(
        WindowKind::Main,
        |reply| Action::QrStart { reply },
        |ui, tx, link: Option<String>| {
            if !wants_code(ui) {
                return;
            }
            let qr = link.and_then(|link| qr_matrix(&link, QrEcc::M)).map(|matrix| {
                let (size, path) = qr_path(&matrix, 4);
                Qr { size, path }
            });
            if let Some(live) = &mut ui.page_mut::<Pair>().live {
                live.qr = qr;
            }
            tx.animated();
        },
    );
    let next = ui.after(tx, FRESH_CODE, start_code);
    let before = ui.page_mut::<Pair>().live.as_mut().and_then(|live| live.code.replace(next));
    if let Some(before) = before {
        ui.cancel(before);
    }
}

fn stop_code(ui: &mut Ui) {
    let Some(live) = &mut ui.page_mut::<Pair>().live else { return };
    live.qr = None;
    if let Some(timer) = live.code.take() {
        ui.cancel(timer);
        ui.act(WindowKind::Main, Action::QrStop);
    }
}

fn cancel(ui: &mut Ui) {
    ui.act(WindowKind::Main, Action::PairCancel);
}

/// Starts both while `el` shows.
fn keeps_live(el: El, place: Place) -> El {
    el.on_mount(move |ui: &mut Ui, tx| open(ui, tx, place)).on_unmount(move |ui: &mut Ui, _: &mut Tx| close(ui, Some(place)))
}

/// Home with no phone paired: the three steps on the page itself, with the code to scan beside them. The mark on the
/// step to do now moves down as the pairing goes, and the digits to compare take the place of the code.
pub fn pairing(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    let look = ui.look(cx);
    if !ui.snap.keys_available {
        let why = ui.snap.notes.keys.clone().unwrap_or_else(|| NO_KEYS.into());
        return look.page("Pair your phone", None, [look.group("", [told(look, "Pairing is off", why, None)])]);
    }
    let stage = working(ui.snap.pairing.as_ref());
    let wide = cx.window_size().0 >= ROOM_FOR_BIG;
    let quiet = |words: &str| prose(look, 14.0, words.to_owned()).color(look.ink_at(0.6));
    let about = "Your phone, calmly, on this computer: notifications, codes, files and deep mode on both screens.";
    let pick = match stage {
        Some(stage) => motion::fade(quiet(&format!("Pairing with {}", name_of(stage))).key("pairing-with")),
        None => motion::fade(col().key("found").w_full().children(found_phones(ui, look, cx, Place::Page))),
    };
    let found = ui.snap.candidates.iter().any(|candidate| !candidate.paired);
    let now = match stage {
        Some(_) => 3,
        None if found => 2,
        None => 1,
    };
    let title = look.display(if wide { 44.0 } else { 34.0 }, "Pair your phone").role("heading").level(1);
    let steps = [
        ("Open CalmOS on your phone", quiet(ON_THE_PHONE)),
        ("Pick your phone here, or scan the code", pick),
        ("Check the code", quiet("Both screens show the same six digits. Pair only if they match.")),
    ];
    let steps = steps.into_iter().enumerate().map(|(i, (title, body))| {
        let n = i as u8 + 1;
        motion::section(step(look, n, title, n == now, body).key(format!("step-{n}")), n.into())
    });
    let words = col()
        .grow(1.0)
        .min_w(0.0)
        .child(motion::section(title.min_w(0.0), 0))
        .child(motion::section(prose(look, 15.0, about).max_w(480.0).color(look.ink_at(0.6)), 0).pt(8.0).pb(if wide { 36.0 } else { 28.0 }))
        .children(steps)
        .child(motion::section(get_the_app(look), 4).pl(44.0));
    let side = match (stage, wide) {
        (None, false) => 204.0,
        _ => 320.0,
    };
    let beside = match stage {
        Some(stage) => Some(stage_card(look, cx, stage)),
        None => code(ui, look, side),
    };
    // It stays in view while a short window scrolls through the steps.
    let beside = col().w(side).self_start().sticky_top(8.0).pt(if wide { 12.0 } else { 6.0 }).maybe(beside);
    let page = row().w_full().max_w(984.0).gap(if wide { 64.0 } else { 28.0 }).child(words).child(beside);
    let page = col()
        .key("pairing")
        .w_full()
        .h_full()
        .min_h(0.0)
        .scroll(ScrollSpec::default())
        .scroll_edge_fade(20.0)
        .px(24.0)
        .pt(8.0)
        .pb(128.0)
        .items_center()
        .child(page);
    keeps_live(page, Place::Page)
}

/// Where the pairing stands, in the place of the code: the phone's name over what to do, as the sheets show it.
fn stage_card(look: Look, cx: &Cx<Ui>, stage: &PairStage) -> El {
    let title = look.display(24.0, title_of(stage)).role("heading").level(2);
    let card = look.card(col().key(format!("stage-{}", stage_key(stage))).w_full().radius(28.0).px(20.0).py(20.0));
    motion::pop(card.child(title).child(stage_el(look, cx, stage, false, cancel)))
}

fn step(look: Look, n: u8, title: &str, now: bool, body: El) -> El {
    let mark = now.then(|| {
        el().pin(Some(0.0), Some(0.0), Some(0.0), Some(0.0))
            .radius(14.0)
            .fill(look.ink)
            .matched("pairing-step")
            .matched_in_place()
            .matched_motion(motion::soft())
    });
    let n_ink = if now { look.bg } else { look.ink_at(0.7) };
    let number = el()
        .size(28.0, 28.0)
        .radius(14.0)
        .center()
        .fill(look.surface)
        .maybe(mark)
        .child(look.text(13.5, n.to_string()).font(look.weight(13.5, 500.0)).color(n_ink));
    // The line that leads to the next step.
    let line = (n < 3).then(|| el().w(1.0).grow(1.0).my(8.0).fill(look.ink_at(0.12)));
    let title = look.words(17.0, title.to_owned()).font(look.weight(17.0, 500.0)).color(if now { look.ink } else { look.ink_at(0.6) });
    row()
        .w_full()
        .gap(16.0)
        .child(col().w(28.0).items_center().child(number).maybe(line))
        .child(col().grow(1.0).min_w(0.0).pt(1.0).pb(28.0).gap(6.0).child(title).child(body))
}

fn name_of(stage: &PairStage) -> &str {
    match stage {
        PairStage::Connecting { name }
        | PairStage::Code { name, .. }
        | PairStage::Confirm { name, .. }
        | PairStage::Done { name }
        | PairStage::Failed { name, .. } => name,
    }
}

fn title_of(stage: &PairStage) -> String {
    match stage {
        PairStage::Confirm { name, .. } => format!("Pair with {name}?"),
        _ => name_of(stage).to_owned(),
    }
}

fn stage_key(stage: &PairStage) -> &'static str {
    match stage {
        PairStage::Connecting { .. } => "connecting",
        PairStage::Code { .. } => "code",
        PairStage::Confirm { .. } => "confirm",
        PairStage::Done { .. } => "done",
        PairStage::Failed { .. } => "failed",
    }
}

/// Where a pairing stands: connecting, the code, the QR confirm, done or failed.
fn stage_el(look: Look, cx: &Cx<Ui>, stage: &PairStage, asked: bool, cancel: fn(&mut Ui)) -> El {
    let quiet = |words: &str| prose(look, 14.5, words.to_owned()).color(look.ink_at(0.6));
    let cancels = || look.ghost_button("Cancel").key("pair-cancel").on_press(move |ui: &mut Ui| cancel(ui));
    let body = col().w_full().gap(16.0).py(8.0);
    match stage {
        PairStage::Connecting { .. } => el().py(24.0).child(look.text(15.0, "Connecting").color(look.muted)),
        PairStage::Done { .. } => el().py(24.0).child(look.text(17.0, "Paired")),
        PairStage::Code { code, until, .. } => body
            .child(code_el(look, cx, code, *until))
            .child(quiet("Tap Pair on the phone if it shows the same code."))
            .child(row().child(cancels())),
        PairStage::Confirm { code, until, .. } => {
            let whose = if asked {
                "Pair only if you asked on your phone and it shows the same code."
            } else {
                "This phone scanned the code. Pair only if it's yours and it shows the same code."
            };
            let pair = look.solid_button("Pair").key("pair-confirm").on_press(|ui: &mut Ui| ui.act(WindowKind::Main, Action::QrConfirm));
            body.child(code_el(look, cx, code, *until)).child(quiet(whose)).child(row().gap(8.0).child(pair).child(cancels()))
        }
        PairStage::Failed { message, retry, waiting, .. } => {
            let waits = (*waiting == Some(true)).then(|| {
                let words = "CalmOS tries again by itself as soon as it opens…";
                col().w_full().pt(4.0).child(prose(look, 13.5, words).color(look.muted))
            });
            let again = retry
                .clone()
                .map(|key| look.solid_button("Try again").key("pair-retry").on_press(move |ui: &mut Ui| pair(ui, key.clone(), false)));
            let back = look.ghost_button(if asked { "Close" } else { "Back to the list" });
            let back = back.key("pair-back").on_press(|ui: &mut Ui| ui.act(WindowKind::Main, Action::PairCancel));
            body.child(col().w_full().child(prose(look, 15.0, message.clone())).maybe(waits)).child(row().gap(8.0).maybe(again).child(back))
        }
    }
}

/// The six digits, and "Open for 1:42": the phone's pairing window, counting down under them.
fn code_el(look: Look, cx: &Cx<Ui>, code: &str, until: Millis) -> El {
    let left = ((until - now(cx, Some(Duration::from_secs(1)))).max(0) + 999) / 1000;
    let (first, last) = code.split_at_checked(3).unwrap_or((code, ""));
    let digits =
        look.text(48.0, format!("{first} {last}")).font(look.weight(48.0, 300.0).family(Family::Mono).tracking(5.0)).selectable(true);
    let open = look.text(13.5, format!("Open for {}:{:02}", left / 60, left % 60)).font_features([(*b"tnum", 1)]);
    col().w_full().child(digits).child(el().pt(4.0).child(open.color(look.muted)))
}

fn pair(ui: &mut Ui, candidate: String, typed: bool) {
    ui.ask(
        WindowKind::Main,
        |reply| Action::Pair { candidate, reply },
        move |ui, tx, started: bool| {
            if typed && !started {
                ui.toast(tx, "That is not an address");
            }
        },
    );
}

/// Phones found nearby, a way to type an address, and after a while with nothing found, what to check.
fn found_phones(ui: &Ui, look: Look, cx: &Cx<Ui>, place: Place) -> Vec<El> {
    let Some(live) = &ui.page::<Pair>().live else { return vec![grouped(look, place, "", found_rows(ui, look, false, None))] };
    let found = ui.snap.candidates.iter().filter(|candidate| !candidate.paired).count();
    let help = pair_help_due(live.since, now(cx, None), found);
    if found == 0 && !help {
        cx.wake_at_unix(live.since + PAIR_HELP_AFTER_MS);
    }
    let mut parts = vec![grouped(look, place, "", found_rows(ui, look, live.refreshing, live.typed.as_ref()))];
    if help {
        parts.push(motion::rise(not_finding(ui, look, place).key("not-finding"), 6.0));
    }
    parts
}

/// Rows on a card on the page, and straight on the sheet.
fn grouped(look: Look, place: Place, label: &str, rows: Vec<El>) -> El {
    match place {
        Place::Page => look.group(label, rows),
        Place::Sheet => flat_group(look, label, rows),
    }
}

fn found_rows(ui: &Ui, look: Look, refreshing: bool, typed: Option<&TextEdit>) -> Vec<El> {
    let mut rows: Vec<El> = ui
        .snap
        .candidates
        .iter()
        .filter(|candidate| !candidate.paired)
        .enumerate()
        .map(|(i, candidate)| motion::row(candidate_row(look, candidate).key(format!("candidate-{}", candidate.key)), i))
        .collect();
    let looking = if rows.is_empty() { "Looking for phones" } else { "Looking for more" };
    let turn = look
        .icon(&REFRESH_01, 16.0)
        .color(look.muted)
        .icon_rotation(if refreshing { std::f32::consts::PI } else { 0.0 })
        .motion(motion::soft());
    let looking = look.text(15.0, looking).color(look.muted);
    rows.push(row_of(None, [looking], Some(turn)).key("looking"));
    rows.push(match typed {
        None => look.row("Not here? Type its address").on_press(type_address).el().key("type-address"),
        Some(edit) => motion::fade(typed_address(look, edit)),
    });
    rows
}

fn candidate_row(look: Look, candidate: &Candidate) -> El {
    let key = candidate.key.clone();
    look.row(candidate.name.clone())
        .detail(routes_label(candidate.path, candidate.routes.as_deref().unwrap_or_default()))
        .trailing(el().h(32.0).px(16.0).radius(16.0).center().fill(look.surface).group_fill(look.strong).child(look.text(13.5, "Pair")))
        .on_press(move |ui: &mut Ui| pair(ui, key.clone(), false))
        .el()
        .hover_group()
}

fn type_address(ui: &mut Ui, _: &mut Tx) {
    if let Some(live) = &mut ui.page_mut::<Pair>().live {
        live.typed = Some(TextEdit::default());
    }
}

/// For a phone discovery does not see: its Wi-Fi or Tailscale address, typed in.
fn typed_address(look: Look, edit: &TextEdit) -> El {
    let ready = !edit.text.trim().is_empty();
    let field = look
        .pill_field("address", "192.168.1.20 or pixel.tailnet.ts.net", edit, address)
        .autofocus()
        .on_submit(pair_typed)
        .trailing(look.small_solid_button("Pair").key("address-pair").press_if(ready, pair_typed));
    el().key("typed-address").w_full().padding(10.0).child(field.el())
}

fn address(ui: &mut Ui) -> &mut TextEdit {
    let live = ui.page_mut::<Pair>().live.as_mut().expect("its field shows only while pairing does");
    live.typed.get_or_insert_default()
}

fn pair_typed(ui: &mut Ui, _: &mut Tx) {
    let typed = ui.page::<Pair>().live.as_ref().and_then(|live| live.typed.as_ref());
    let address = typed.map(|edit| edit.text.trim()).filter(|address| !address.is_empty());
    if let Some(address) = address.map(|address| format!("{}{address}", calm_logic_host::address::ADDRESS_KEY)) {
        pair(ui, address, true);
    }
}

/// After 20 seconds with no phone found: what usually stops it, and on a Mac the page that allows it.
fn not_finding(ui: &Ui, look: Look, place: Place) -> El {
    let checks = pair_checklist(ui.snap.os, ui.snap.notes.usb.as_deref());
    let rows = checks.into_iter().map(|check| {
        let words = [Some(look.words(15.0, check.title)), check.sub.map(|sub| detail(look, sub))];
        let open = check.local_network.then(|| {
            look.pill("Open").key("local-network").on_press(|ui: &mut Ui| ui.act(WindowKind::Main, Action::OpenLocalNetworkSettings))
        });
        let mark = look.icon(&CHECKMARK_CIRCLE_02, 18.0).color(look.muted);
        row_of(Some(mark), words.into_iter().flatten(), open)
    });
    grouped(look, place, "Not finding your phone? Check these", rows.collect())
}

/// The pairing link as a QR code `side` wide, dark on white so a phone reads it in dark mode too.
fn code(ui: &Ui, look: Look, side: f32) -> Option<El> {
    let qr = ui.page::<Pair>().live.as_ref()?.qr.as_ref()?;
    let size = qr.size as f32;
    let squares = canvas(Shape::new().view_box(size, size).fill_svg_crisp(&qr.path, Color::BLACK)).size(side, side).a11y_hidden();
    let radius = (side * 0.1).round();
    let picture = look.card(el().size(side, side).radius(radius).clip_rounded(radius)).fill(Color::WHITE);
    let picture = picture.role("img").label("Pairing QR code").child(squares);
    let words = prose(look, 13.5, "Or in the same place, tap Scan QR code and point it here.").color(look.ink_at(0.6)).align(Align::Center);
    Some(motion::pop(col().key("pair-code").w(side).items_center().gap(16.0).child(picture).child(col().w(side.min(220.0)).child(words))))
}

/// For someone who has not put CalmOS on the phone yet.
fn get_the_app(look: Look) -> El {
    let words = "Don't have CalmOS on your phone yet? Get it at calmos.app";
    let site = words.len() - "calmos.app".len()..words.len();
    let words = rich(words, vec![Span::new(site.start, site.end).color(look.ink).underline(look.ink_at(0.6))]);
    let line = words
        .font(look.style(13.5).lh(13.5 * 1.625))
        .wrap()
        .color(look.ink_at(0.6))
        .link(Link::new(site, "site"))
        .on_link(|ui: &mut Ui, _, _| ui.act(WindowKind::Main, Action::OpenExternal { url: CALMOS_SITE.to_owned() }));
    el().key("get-the-app").w_full().child(line)
}

/// The Add a phone sheet in Settings, for a second phone.
pub fn add_phone(ui: &Ui, look: Look, cx: &Cx<Ui>) -> Option<El> {
    if !ui.page::<Pair>().adding {
        return None;
    }
    let stage = here(ui.snap.pairing.as_ref());
    let title = stage.map_or_else(|| "Add a phone".to_owned(), title_of);
    let body = match stage {
        Some(stage) => {
            let body = el().w_full().px(4.0).child(stage_el(look, cx, stage, false, close_adding));
            motion::rise(body.key(format!("stage-{}", stage_key(stage))), 8.0)
        }
        None => {
            let where_ = col().w_full().px(4.0).pb(12.0).child(prose(look, 14.0, ON_THE_PHONE).color(look.ink_at(0.6)));
            let code = code(ui, look, 200.0).map(|code| row().key("code").w_full().justify_center().pt(20.0).child(code));
            motion::fade(
                col()
                    .key("list")
                    .w_full()
                    .child(where_)
                    .children(found_phones(ui, look, cx, Place::Sheet))
                    .maybe(code)
                    .child(get_the_app(look).px(4.0).pt(24.0)),
            )
        }
    };
    let sheet = look.sheet("add-phone-sheet", |ui, _| close_adding(ui)).title(title).el([body]);
    Some(keeps_live(sheet, Place::Sheet))
}

fn close_adding(ui: &mut Ui) {
    if working(ui.snap.pairing.as_ref()).is_some() {
        cancel(ui);
    }
    ui.page_mut::<Pair>().adding = false;
}

/// A phone asked to pair, over the relay: asked here over whatever page is open, with the code both screens show.
/// Paired, it makes way for "You're set".
pub fn pair_asked(ui: &Ui, cx: &mut Cx<Ui>) -> Option<El> {
    let pairing = ui.snap.pairing.as_ref().filter(|pairing| pairing.asked == Some(true))?;
    if matches!(pairing.stage, PairStage::Done { .. }) {
        return None;
    }
    let look = ui.look(cx);
    let body = el().w_full().px(4.0).child(stage_el(look, cx, &pairing.stage, true, cancel));
    Some(look.sheet("pair-asked", |ui, _| cancel(ui)).top().title(title_of(&pairing.stage)).el([body]))
}

/// "You're set": once a phone pairs, the defaults worth choosing now, and the two shortcuts worth knowing. Open at
/// login is offered on; what the switches show is kept when the card closes.
pub fn youre_set(ui: &Ui, cx: &mut Cx<Ui>) -> Option<El> {
    let set = ui.page::<Pair>().set.as_ref()?;
    let look = ui.look(cx);
    let phone = &set.phone;
    let switch = |label: &str, on: bool, of: fn(&mut YoureSet) -> &mut bool| {
        look.switch(on, label).key(format!("set-up-{label}")).on_press(move |ui: &mut Ui| {
            if let Some(set) = &mut ui.page_mut::<Pair>().set {
                *of(set) = !on;
            }
        })
    };
    let (login, history) = ("Open CalmOS when you log in", "Keep notification history on this computer");
    let defaults = flat_group(
        look,
        "",
        [
            look.row(login).detail("So your phone is here after a restart").trailing(switch(login, set.login, |set| &mut set.login)),
            look.row(format!("Share clipboard with {phone}")).detail("Copy on one, paste on the other").trailing(switch(
                "Share clipboard",
                set.clipboard,
                |set| &mut set.clipboard,
            )),
            look.row(history)
                .detail("To search later, kept on this computer only")
                .trailing(switch(history, set.history, |set| &mut set.history)),
        ],
    );
    let keys = [ShortcutId::Ask, ShortcutId::ShowScreen].into_iter().filter_map(|id| {
        let accelerator = &ui.snap.shortcuts.get(&id)?.key.accelerator;
        (!accelerator.is_empty()).then(|| look.row(shortcut_label(id)).trailing(look.keys(accelerator, ui.snap.os)))
    });
    let keys: Vec<_> = keys.collect();
    let about = prose(look, 14.0, format!("{phone} is paired with this computer.")).color(look.ink_at(0.6));
    let mut body = vec![col().w_full().px(4.0).pb(8.0).child(about), motion::section(defaults, 2)];
    if !keys.is_empty() {
        body.push(motion::section(flat_group(look, "Shortcuts", keys), 4));
    }
    let done = look.solid_button("Done").key("youre-set-done").on_press(keep_defaults);
    body.push(row().w_full().justify_end().px(4.0).pt(20.0).child(done));
    Some(look.sheet("youre-set", keep_defaults).title("You're set").el(body))
}

fn keep_defaults(ui: &mut Ui, _: &mut Tx) {
    let Some(set) = ui.page_mut::<Pair>().set.take() else { return };
    let settings = &ui.snap.settings;
    let changed = [
        ("startAtLogin", set.login, settings.start_at_login),
        ("clipboardSync", set.clipboard, settings.clipboard_sync),
        ("notifHistory", set.history, settings.notif_history),
    ];
    let patch: SettingsPatch =
        changed.into_iter().filter(|(_, chosen, now)| chosen != now).map(|(name, chosen, _)| (name.to_owned(), chosen.into())).collect();
    if !patch.is_empty() {
        ui.act(WindowKind::Main, Action::SetSettings { patch });
    }
}
