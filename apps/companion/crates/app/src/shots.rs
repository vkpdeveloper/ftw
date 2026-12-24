//! `calmos --shot <what> <file.png> [light] [liquid] [narrow] [away] [none] [click=<key>] [menu=<key>]`: one page or
//! window with sample data, drawn without a screen. `click` and `menu` press things first, in order.
//!
//! `calmos --live <what> [light]`: the same data in the app's real windows, for what only a screen shows, such as the
//! system's own glass on a Mac. It stays open until it is stopped.

use std::path::Path;
use std::sync::{Arc, OnceLock};
use std::time::Duration;

use calm_types::action::WindowDo;
use calm_types::bridge::{Banner, BannerPhone, RichBanner};
use calm_types::protocol::Notif;
use calm_types::{PushEvent, View, WindowKind};
use calm_ui::testing::Stage;
use calm_ui::{Change, Ui};
use rune::{App, AppHandle, AppSpec};

use crate::link::Link;
use crate::screens::Screens;
use crate::windows::{self, Windows};
use crate::{joined, keys};

pub fn draw(args: &[String]) {
    let [what, file, how @ ..] = args else {
        eprintln!("calmos --shot <page or window> <file.png> [light] [liquid] [narrow] [away] [none]");
        std::process::exit(2);
    };
    let with = |word: &str| how.iter().any(|arg| arg == word);
    let liquid = with("liquid");
    let small = |spec: calm_windows::WindowSpec, view| Stage::window(view).size(spec.size.0, spec.size.1);
    let stage = match (View::parse(what), WindowKind::parse(what)) {
        (Some(view), _) => Stage::window(calm_ui::shell::main_view).with(move |ui| ui.view = view),
        (_, Some(WindowKind::Bar)) => small(calm_windows::bar::spec(liquid), calm_windows::bar::view),
        (_, Some(WindowKind::Call)) => small(calm_windows::call::spec(liquid), calm_windows::call::view),
        (_, Some(WindowKind::Camera)) => small(calm_windows::camera::spec(liquid), calm_windows::camera::view),
        (_, Some(WindowKind::Mirror)) => Stage::window(calm_mirror::view).size(360.0, 720.0),
        _ => {
            eprintln!("no page or window is called {what}");
            std::process::exit(2);
        }
    };
    // The state goes in first, then the page to open.
    let mut stage = stage.with(joined::install);
    if with("light") {
        stage = stage.light();
    }
    if liquid {
        stage = stage.liquid();
    }
    if with("narrow") {
        stage = stage.narrow();
    }
    if with("away") {
        stage = stage.away();
    }
    if with("none") {
        stage = stage.no_phone();
    }
    let steps: Vec<_> = how
        .iter()
        .filter_map(|arg| arg.split_once('='))
        .map(|(what, key)| serde_json::json!({ "type": if what == "menu" { "secondary-click" } else { "click" }, "key": key }))
        .collect();
    let drawn = stage.png_after("calmos-shot", &steps);
    if let Err(why) = std::fs::copy(&drawn, Path::new(file)) {
        eprintln!("{file}: {why}");
        std::process::exit(1);
    }
    println!("{file}");
}

/// The sample phone's notifications as banners that stay.
fn banners(ui: &Ui) -> Vec<Banner> {
    let Some(phone) = &ui.snap.phone else { return Vec::new() };
    let banner = |notif: &Notif| Banner {
        id: notif.key.clone(),
        title: notif.title.clone(),
        body: notif.text.clone(),
        time: notif.time,
        icon: None,
        phone: Some(BannerPhone {
            name: phone.name.clone(),
            app_name: notif.app_name.clone(),
            can_reply: notif.can_reply,
            actions: notif.actions.clone(),
        }),
        rich: Some(RichBanner { phone_id: phone.id.clone(), notif: notif.clone(), counterpart: None, link: None, pictures: true }),
        life: None,
        notice: None,
        open_label: None,
        bottom: false,
    };
    phone.notifications.iter().map(|notif| banner(notif)).collect()
}

pub fn live(args: &[String]) {
    let what = args.first().map_or("home", String::as_str);
    let (kind, view) = match (View::parse(what), WindowKind::parse(what)) {
        (Some(view), _) => (WindowKind::Main, view),
        (_, Some(kind)) => (kind, View::Home),
        _ => {
            eprintln!("no page or window is called {what}");
            std::process::exit(2);
        }
    };
    let light = args.iter().any(|arg| arg == "light");
    let handle: Arc<OnceLock<AppHandle<Ui>>> = Arc::default();
    let known = handle.clone();
    let blank: fn() -> Ui = || unreachable!("made by `new_with`");
    let app = App::new_with(AppSpec::new("CalmOS", (1.0, 1.0), blank, |_, _| rune::el()), move || {
        let app = known.get().expect("set before the app runs").clone();
        let later = app.clone();
        let stage = Stage::window(|_, _| rune::el()).with(move |ui| {
            ui.install(Windows::new(app, Link::new(calm_host::line().0), Arc::new(Screens::new())));
            joined::install(ui);
            ui.view = view;
        });
        let stage = if keys::MAC { stage.liquid() } else { stage };
        let stage = if light { stage.light() } else { stage };
        stage.state(Arc::new(move |change: Change| later.update(change)))
    });
    let _ = handle.set(app.handle());
    let handle = app.handle();
    std::thread::spawn(move || {
        std::thread::sleep(Duration::from_millis(300));
        handle.update(move |ui, tx| {
            windows::carry_out(ui, kind, WindowDo::Show);
            if kind == WindowKind::Banner {
                for banner in banners(ui) {
                    ui.take_push(kind, &PushEvent::Banner(Box::new(banner)), tx);
                }
            }
        });
    });
    app.windowless().max_native_materials(windows::GLASS).args(Vec::new()).run();
}
