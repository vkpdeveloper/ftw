//! Settings > Notifications, Notification history, and Privacy and storage: what is shown, kept and shared.

use calm_logic::banners::muted_list;
use calm_logic::format::bytes_label;
use calm_logic::time::local;
use calm_types::bar::MemoryChange;
use calm_types::bridge::{BannerCorner, BannerDisplay, HistoryStats};
use calm_types::{Action, WindowKind};
use calm_ui::kit::{Choice, Parts};
use calm_ui::{Look, Ui, motion};
use rune::{El, Tx, row};

use super::{here, here_mut, hold};
use crate::parts::{set, setting_switch, swaps, toggle, told};

#[derive(Default)]
pub struct Notices {
    stats: Option<HistoryStats>,
    asking: bool,
    clearing: bool,
    cache: Option<u64>,
    clearing_cache: bool,
}

pub fn read_stats(ui: &mut Ui) {
    ui.ask(
        WindowKind::Main,
        |reply| Action::HistoryStats { reply },
        |ui, tx, stats| {
            hold(ui, tx);
            here_mut(ui).notices.stats = Some(stats);
        },
    );
}

pub fn read_cache(ui: &mut Ui) {
    ui.ask(
        WindowKind::Main,
        |reply| Action::CacheSize { reply },
        |ui, _, size| {
            let notices = &mut here_mut(ui).notices;
            (notices.cache, notices.clearing_cache) = (Some(size), false);
        },
    );
}

/// Everything about notifications on this computer in one place: banners (on or off, how long, which corner and
/// display), pictures, the battery moments, the apps whose banners are stopped, and a test.
pub fn section(ui: &Ui, look: Look) -> El {
    let settings = &ui.snap.settings;
    let phone = ui.phone().map(|phone| phone.name.as_str()).filter(|name| !name.is_empty()).unwrap_or("your phone");
    let keep = [Choice::new(4, "4 s"), Choice::new(6, "6 s"), Choice::new(10, "10 s"), Choice::new(0, "Until dismissed")];
    let corners = [Choice::new(BannerCorner::Top, "Top right"), Choice::new(BannerCorner::Bottom, "Bottom right")];
    let displays = [Choice::new(BannerDisplay::Pointer, "Display with the pointer"), Choice::new(BannerDisplay::Main, "Main display")];
    let mut rows = vec![
        toggle(look, "Show banners", "bannerShow", settings.banner_show)
            .detail("Notifications from your phone in the corner of the screen")
            .el(),
        look.row("Keep on screen")
            .trailing(look.segmented("banner-keep", "Keep on screen", settings.banner_keep_s, keep, |ui, _, seconds| {
                set(ui, "bannerKeepS", seconds);
            }))
            .el(),
        look.row("Corner")
            .trailing(look.segmented("banner-corner", "Corner", settings.banner_corner, corners, |ui, _, corner| {
                set(ui, "bannerCorner", corner.as_str());
            }))
            .el(),
        look.row("Show banners on")
            .trailing(look.segmented("banner-display", "Show banners on", settings.banner_display, displays, |ui, _, display| {
                set(ui, "bannerDisplay", display.as_str());
            }))
            .el(),
        toggle(look, "Pictures from notifications", "notifPictures", settings.notif_pictures)
            .detail("Photos, pictures and senders' faces from your phone")
            .el(),
        toggle(look, "Low battery", "batteryLowBanner", settings.battery_low_banner)
            .detail(format!("A banner when {phone} is at 15%"))
            .el(),
        toggle(look, "Fully charged", "batteryFullBanner", settings.battery_full_banner)
            .detail(format!("A banner when {phone} is charged"))
            .el(),
    ];
    let muted = muted_list(&settings.banner_muted);
    if muted.is_empty() {
        rows.push(look.row("Muted apps").detail("None. Right-click a notification to stop its banners here.").el());
    }
    rows.extend(muted.into_iter().map(|(pkg, name)| {
        let (pkg, app_name) = (pkg.to_owned(), name.to_owned());
        let key = format!("muted-{pkg}");
        let unmute = look.pill("Unmute").key(format!("unmute-{pkg}")).on_press(move |ui: &mut Ui| {
            ui.act(WindowKind::Main, Action::MuteBanners { pkg: pkg.clone(), app_name: app_name.clone(), on: false });
        });
        motion::row(look.row(name).detail("Banners stopped on this computer").trailing(unmute).el().key(key), 0)
    }));
    let test = |ui: &mut Ui| ui.act(WindowKind::Main, Action::TestNotice);
    rows.push(look.row("Send a test notification").on_press(test).el().key("test-notice"));
    look.group("Notifications", rows)
}

/// The notification history: on or off, how long, how much, and Clear.
pub fn history(ui: &Ui, look: Look) -> El {
    let settings = &ui.snap.settings;
    let notices = &here(ui).notices;
    let count = notices.stats.as_ref().map_or(0, |stats| stats.count);
    let many = || local().number(count as i64);
    let keep = [Choice::new(30, "30 days"), Choice::new(90, "90 days"), Choice::new(365, "1 year"), Choice::new(0, "Forever")];
    let ask = |on: bool| move |ui: &mut Ui| here_mut(ui).notices.asking = on;
    let buttons = if notices.asking {
        row()
            .gap(8.0)
            .child(look.pill("Keep").key("history-keep").on_press(ask(false)))
            .child(look.pill_on("Clear all", true).key("history-clear-all").on_press(clear_history))
    } else {
        look.pill("Clear history").key("history-clear").press_if(!notices.clearing && count > 0, ask(true))
    };
    let kept = match &notices.stats {
        None => look.row("History on this computer"),
        Some(stats) => {
            let title = if count == 1 { "1 notification".to_owned() } else { format!("{} notifications", many()) };
            look.row(title).detail(format!("{} on disk", bytes_label(stats.bytes)))
        }
    };
    let save = "Save notification history";
    let mut rows = vec![
        told(
            look,
            save,
            "Every notification's whole text, kept on this computer. Your phone holds what it misses until it is back.",
            Some(setting_switch(look, save, "notifHistory", settings.notif_history)),
        ),
        look.row("Keep for")
            .trailing(look.segmented("history-days", "Keep for", settings.notif_history_days, keep, |ui, _, days| {
                set(ui, "notifHistoryDays", days);
            }))
            .el(),
        kept.trailing(swaps(buttons, "history", notices.asking)).el(),
    ];
    if notices.asking {
        let what = if count == 1 { "this notification".to_owned() } else { format!("all {} notifications", many()) };
        let question = look.row(format!("Delete {what} from this computer?")).detail("This can't be undone.").el();
        rows.push(motion::row(question.key("history-asks"), 0));
    }
    look.group("Notification history", rows)
}

fn clear_history(ui: &mut Ui) {
    let notices = &mut here_mut(ui).notices;
    (notices.asking, notices.clearing) = (false, true);
    ui.ask(
        WindowKind::Main,
        |reply| Action::HistoryClear { reply },
        |ui, tx, ()| {
            here_mut(ui).notices.clearing = false;
            read_stats(ui);
            ui.toast(tx, "Notification history cleared");
        },
    );
}

/// Usage stats, and what is kept on disk from the phone with a way to drop it.
pub fn privacy(ui: &Ui, look: Look) -> El {
    let settings = &ui.snap.settings;
    let notices = &here(ui).notices;
    let usage = "Which features are used, never content or names.";
    let usage = if ui.snap.usage_phone_off { format!("{usage} Off on your phone.") } else { usage.to_owned() };
    let (share, contacts) = ("Share anonymous usage", "Search contacts from the bar");
    let size = notices.cache.map(|size| look.text(13.5, bytes_label(size)).color(look.ink_at(0.6)));
    let full = notices.cache.is_some_and(|size| size > 0);
    let clear = look.pill("Clear").key("cache-clear").label("Clear photos, files and lists from the phone");
    look.group(
        "Privacy and storage",
        [
            told(look, share, usage, Some(setting_switch(look, share, "shareUsage", settings.share_usage))),
            look.row("Photos, files and lists from the phone")
                .detail("Kept so screens open right away")
                .trailing(row().gap(12.0).center_y().maybe(size).child(clear.press_if(full && !notices.clearing_cache, clear_cache)))
                .el(),
            look.row("Search or ask history")
                .detail("Recent picks and pins, so the bar puts them first")
                .trailing(look.pill("Clear").key("bar-clear").label("Clear Search or ask history").on_press(clear_bar))
                .el(),
            told(
                look,
                contacts,
                "Names and numbers from the phone, kept on this computer. Off removes them.",
                Some(setting_switch(look, contacts, "barContacts", settings.bar_contacts)),
            ),
        ],
    )
}

fn clear_cache(ui: &mut Ui) {
    here_mut(ui).notices.clearing_cache = true;
    ui.ask(
        WindowKind::Main,
        |reply| Action::CacheClear { reply },
        |ui, tx, ()| {
            read_cache(ui);
            ui.toast(tx, "Cache cleared");
        },
    );
}

fn clear_bar(ui: &mut Ui, tx: &mut Tx) {
    ui.act(WindowKind::Main, Action::BarRemember(MemoryChange::Clear));
    ui.toast(tx, "Bar history cleared");
}
