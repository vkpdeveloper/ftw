//! Apps: open an app, or one of its shortcuts, on the phone.

use std::collections::HashMap;
use std::rc::Rc;

use calm_types::View;
use calm_types::bridge::ImageId;
use calm_types::protocol::{AppShortcut, Feature, PhoneApp};
use calm_types::requests::{AppOpen, AppShortcutsGet, AppsList, Request};
use calm_ui::icons::*;
use calm_ui::kit::{Parts, Skeleton, focus_find};
use calm_ui::shell::PageSpec;
use calm_ui::{Load, Look, Page, Ui, motion};
use rune::{Cx, El, GrowthSpec, TextEdit, col, el, row};

pub const PAGE: PageSpec = PageSpec::new(View::Apps, view).find(focus_find);

/// Apps opened from this computer, newest first, per phone.
const RECENT_KEY: &str = "apps.recent";
const RECENT_KEPT: usize = 10;
const RECENT_SHOWN: usize = 3;

#[derive(Default)]
pub struct Apps {
    query: TextEdit,
    /// Rows whose shortcuts were opened, by the row: an app can show under Recent and under All apps.
    folds: HashMap<String, Fold>,
}

#[derive(Default)]
struct Fold {
    open: bool,
    /// `None` while the phone is asked.
    shortcuts: Option<Vec<AppShortcut>>,
}

impl Page for Apps {}

type Recent = HashMap<String, Vec<String>>;

fn recent(ui: &Ui) -> Recent {
    ui.prefs.get(RECENT_KEY).and_then(|kept| serde_json::from_str(kept).ok()).unwrap_or_default()
}

fn keep_recent(ui: &mut Ui, phone: String, pkg: String) {
    let mut all = recent(ui);
    let mine = all.entry(phone).or_default();
    mine.retain(|other| *other != pkg);
    mine.insert(0, pkg);
    mine.truncate(RECENT_KEPT);
    let kept = serde_json::json!(all).to_string();
    ui.prefs.set(RECENT_KEY, Some(kept));
}

fn view(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    let look = ui.look(cx);
    let away = !ui.connected();
    look.page("Apps", None, body(ui, cx, look, away)).on_unmount(|ui: &mut Ui, tx| {
        *ui.page_mut::<Apps>() = Apps::default();
        tx.live_only();
    })
}

fn body(ui: &Ui, cx: &mut Cx<Ui>, look: Look, away: bool) -> Vec<El> {
    let has = ui.has(Feature::Apps);
    if !has && !away {
        let how = "To open apps from here, turn on Open apps for this computer in CalmOS on the phone: Settings > Computers, then tap this computer.";
        return vec![look.empty("Opening apps is off on the phone", how, None)];
    }
    // Away, the last copy still shows; the phone is asked again when it is back.
    let apps = ui.query(&AppsList {});
    let mut body: Vec<El> = look.away_note(ui, cx).into_iter().collect();
    if away && apps.ready().is_none() {
        return body;
    }
    let mut list = match &apps {
        Load::Failed(why) => return vec![look.empty("Could not load apps", &why.msg, None)],
        Load::Ready(answer) => answer.apps.clone(),
        Load::Loading => Vec::new(),
    };
    list.sort_by_cached_key(|app| app.label.to_lowercase());

    let page = ui.page::<Apps>();
    let field = look.pill_field("apps-find", "Open an app on the phone", &page.query, |ui| &mut ui.page_mut::<Apps>().query);
    body.push(el().w_full().py(4.0).on_mount(focus_find).child(field.icon(&SEARCH_01).find().el()));
    let words = page.query.text.trim().to_lowercase();
    let recent: Vec<PhoneApp> = if words.is_empty() {
        let kept = ui.phone().and_then(|phone| recent(ui).remove(&phone.id)).unwrap_or_default();
        kept.iter().filter_map(|pkg| list.iter().find(|app| app.pkg == *pkg).cloned()).take(RECENT_SHOWN).collect()
    } else {
        list.retain(|app| app.label.to_lowercase().contains(&words));
        Vec::new()
    };
    match apps {
        Load::Loading => body.push(look.skeleton(Skeleton::Rows, 8)),
        _ if list.is_empty() => body.push(look.empty("No matches", "", None)),
        _ => {}
    }
    let some_recent = !recent.is_empty();
    if some_recent {
        body.push(look.group_label("Recent"));
        body.extend(recent.iter().map(|app| motion::row(app_row(ui, look, app, "recent"), 0)));
        body.push(look.group_label("All apps"));
    }
    let list = Rc::new(list);
    let names = list.clone();
    let rows = col().key("apps-all").w_full().growth(GrowthSpec::default()).scroll_anchor_off_top().virtual_rows(
        list.len(),
        52.0,
        move |_: &Ui, i| names[i].pkg.as_str().to_owned().into(),
        move |ui: &Ui, i| app_row(ui, look, &list[i], "all"),
    );
    body.push(el().w_full().pt(if some_recent { 0.0 } else { 8.0 }).child(rows));
    body
}

fn launch(ui: &mut Ui, app: &PhoneApp, shortcut_id: Option<String>) {
    let Some(phone) = ui.phone().map(|phone| phone.id.clone()) else { return };
    let app = app.clone();
    ui.request(AppOpen { pkg: app.pkg.clone(), shortcut_id }, move |ui, tx, answer| match answer {
        Ok(_) => {
            tx.animated();
            ui.toast(tx, format!("Opened {} on the phone", app.label));
            keep_recent(ui, phone, app.pkg);
        }
        Err(why) => ui.fail(tx, &why, Some(AppOpen::T)),
    });
}

fn toggle(ui: &mut Ui, slot: &str, pkg: &str) {
    let fold = ui.page_mut::<Apps>().folds.entry(slot.to_owned()).or_default();
    fold.open = !fold.open;
    if fold.shortcuts.is_some() {
        return;
    }
    let slot = slot.to_owned();
    ui.request(AppShortcutsGet { pkg: pkg.to_owned() }, move |ui, tx, answer| {
        if let Some(fold) = ui.page_mut::<Apps>().folds.get_mut(&slot) {
            tx.animated();
            fold.shortcuts = Some(answer.map(|answer| answer.shortcuts).unwrap_or_default());
        }
    });
}

fn app_row(ui: &Ui, look: Look, app: &PhoneApp, list: &str) -> El {
    let slot = format!("{list}-{}", app.pkg);
    let fold = ui.page::<Apps>().folds.get(&slot);
    let open = fold.is_some_and(|fold| fold.open);
    let opens = {
        let app = app.clone();
        move |ui: &mut Ui| launch(ui, &app, None)
    };
    let main = row()
        .key(format!("open-{slot}"))
        .grow(1.0)
        .min_w(0.0)
        .min_h(52.0)
        .gap(12.0)
        .center_y()
        .role("button")
        .radius(12.0)
        .on_press(opens)
        .child(look.phone_image(ui, &ImageId::AppIcon(app.pkg.clone()), 9.0).size(32.0, 32.0))
        .child(look.text(15.5, app.label.clone()).min_w(0.0).shrink());
    let toggles = format!("fold-{slot}");
    let (of, pkg) = (slot.clone(), app.pkg.clone());
    let chevron = look.icon(&ARROW_DOWN_01, 18.0).rotate(if open { std::f32::consts::PI } else { 0.0 }).rotate_motion(motion::soft());
    let more = el()
        .key(toggles.clone())
        .size(36.0, 36.0)
        .radius(18.0)
        .center()
        .hover_fill(look.surface)
        .role("button")
        .label(format!("{} shortcuts", app.label))
        .help("Shortcuts")
        .expanded(open)
        .group_opacity(if open { 1.0 } else { 0.0 }, 1.0)
        .group_focus_within(toggles)
        .on_press(move |ui: &mut Ui| toggle(ui, &of, &pkg))
        .child(chevron.color(look.muted));
    let quiet = |words| look.text(13.0, words).color(look.muted);
    let inside: Vec<El> = match fold.and_then(|fold| fold.shortcuts.as_deref()) {
        _ if fold.is_none() => Vec::new(),
        None => vec![quiet("Loading")],
        Some([]) => vec![quiet("No shortcuts")],
        Some(shortcuts) => shortcuts
            .iter()
            .map(|shortcut| {
                let (app, id) = (app.clone(), shortcut.id.clone());
                look.control(row().h(32.0).px(12.0).radius(16.0).center())
                    .key(format!("shortcut-{slot}-{id}"))
                    .role("button")
                    .on_press(move |ui: &mut Ui| launch(ui, &app, Some(id.clone())))
                    .child(look.text(13.0, shortcut.label.clone()))
            })
            .collect(),
    };
    let shortcuts = row().w_full().flex_wrap().gap(8.0).pb(12.0).pl(52.0).pr(8.0).children(inside);
    col()
        .key(slot)
        .w_full()
        .radius(16.0)
        .hover_group()
        .hover_fill(look.ink_at(0.04))
        .child(row().w_full().gap(12.0).px(8.0).center_y().child(main).child(more))
        .maybe(fold.map(|_| {
            let folded = el().w_full().animated_height_auto(open, motion::soft()).child(shortcuts);
            if open { folded } else { folded.a11y_hidden().disabled(true) }
        }))
}
