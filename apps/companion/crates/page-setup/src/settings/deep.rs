//! Settings > Deep mode on this computer: the apps it closes and the sites it blocks, with Chrome's site blocker.

use calm_types::{Action, WindowKind};
use calm_ui::icons::{ADD_01, CANCEL_01, COPY_01};
use calm_ui::kit::Parts;
use calm_ui::{Look, Ui, motion};
use rune::{El, Span, TextEdit, Tx, col, el, rich, row};

use super::{here, here_mut};
use crate::parts::{chevron, flat_group, set, snug};

#[derive(Default)]
pub struct Deep {
    known: Vec<String>,
    app: TextEdit,
    site: TextEdit,
    open: Option<List>,
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum List {
    Apps,
    Sites,
}

pub fn read(ui: &mut Ui) {
    ui.ask(WindowKind::Main, |reply| Action::DesktopApps { reply }, |ui, _, apps| here_mut(ui).deep.known = apps);
}

pub fn section(ui: &Ui, look: Look) -> El {
    let settings = &ui.snap.settings;
    let listed = |items: &[String]| if items.is_empty() { "None yet".to_owned() } else { items.join(", ") };
    let sites = if settings.blocked_sites.is_empty() && !ui.snap.extension_connected {
        "None yet, needs the Chrome extension".to_owned()
    } else {
        listed(&settings.blocked_sites)
    };
    let open = |list: List| move |ui: &mut Ui| here_mut(ui).deep.open = Some(list);
    look.group(
        "Deep mode on this computer",
        [
            look.row("Apps to close")
                .detail(listed(&settings.blocked_apps))
                .trailing(chevron(look))
                .on_press(open(List::Apps))
                .el()
                .key("deep-apps"),
            look.row("Sites to block").detail(sites).trailing(chevron(look)).on_press(open(List::Sites)).el().key("deep-sites"),
        ],
    )
}

fn blocked(ui: &Ui, app: &str) -> bool {
    ui.snap.settings.blocked_apps.iter().any(|other| other.to_lowercase() == app.to_lowercase())
}

fn add_app(ui: &mut Ui, name: &str) {
    let name = name.trim();
    if name.is_empty() || blocked(ui, name) {
        return;
    }
    let mut apps = ui.snap.settings.blocked_apps.clone();
    apps.push(name.to_owned());
    set(ui, "blockedApps", apps);
    here_mut(ui).deep.app = TextEdit::default();
}

fn add_typed_app(ui: &mut Ui, _: &mut Tx) {
    let name = here(ui).deep.app.text.clone();
    add_app(ui, &name);
}

/// `https://www.Example.com/news` is example.com.
fn site_of(typed: &str) -> Option<String> {
    let site = typed.trim().to_lowercase();
    let site = site.strip_prefix("https://").or_else(|| site.strip_prefix("http://")).unwrap_or(&site);
    let site = site.split('/').next().unwrap_or_default();
    let site = site.strip_prefix("www.").unwrap_or(site);
    site.contains('.').then(|| site.to_owned())
}

fn add_site(ui: &mut Ui, _: &mut Tx) {
    let mut sites = ui.snap.settings.blocked_sites.clone();
    let Some(site) = site_of(&here(ui).deep.site.text).filter(|site| !sites.contains(site)) else { return };
    sites.push(site);
    set(ui, "blockedSites", sites);
    here_mut(ui).deep.site = TextEdit::default();
}

fn close(ui: &mut Ui, _: &mut Tx) {
    here_mut(ui).deep.open = None;
}

pub fn sheets(ui: &Ui, look: Look) -> Option<El> {
    Some(match here(ui).deep.open? {
        List::Apps => apps(ui, look),
        List::Sites => sites(ui, look),
    })
}

fn apps(ui: &Ui, look: Look) -> El {
    let deep = &here(ui).deep;
    let typed = !deep.app.text.trim().is_empty();
    let field = look
        .pill_field("deep-app", "App name", &deep.app, |ui| &mut here_mut(ui).deep.app)
        .on_submit(add_typed_app)
        .trailing(add_button(look, "Add app", typed).on_press(add_typed_app));
    let suggestions: Vec<El> = deep
        .known
        .iter()
        .filter(|app| !blocked(ui, app))
        .take(8)
        .map(|app| {
            let name = app.clone();
            let chip = el().key(format!("suggest-{app}")).h(32.0).px(12.0).radius(16.0).center().hover_group().role("button");
            motion::pop(motion::pressable(look.control(chip)))
                .motion(motion::soft())
                .child(look.text(13.5, app.clone()).color(look.ink_at(0.6)).group_color(look.ink))
                .on_press(move |ui: &mut Ui| add_app(ui, &name))
        })
        .collect();
    let body = col()
        .w_full()
        .px(4.0)
        .pb(8.0)
        .child(chips(look, "blockedApps", &ui.snap.settings.blocked_apps))
        .child(el().w_full().pt(12.0).child(field.el()))
        .maybe((!suggestions.is_empty()).then(|| row().w_full().flex_wrap().gap(6.0).pt(10.0).children(suggestions)));
    look.sheet("deep-apps-sheet", close).title("Apps to close").el([body])
}

fn sites(ui: &Ui, look: Look) -> El {
    let deep = &here(ui).deep;
    let typed = !deep.site.text.trim().is_empty();
    let field = look
        .pill_field("deep-site", "example.com", &deep.site, |ui| &mut here_mut(ui).deep.site)
        .on_submit(add_site)
        .trailing(add_button(look, "Add site", typed).on_press(add_site));
    let body = col()
        .w_full()
        .px(4.0)
        .pb(12.0)
        .child(chips(look, "blockedSites", &ui.snap.settings.blocked_sites))
        .child(el().w_full().pt(12.0).child(field.el()));
    look.sheet("deep-sites-sheet", close).title("Sites to block").el([body, extension(ui, look)])
}

fn extension(ui: &Ui, look: Look) -> El {
    let connected = ui.snap.extension_connected;
    let state = if connected {
        look.row("Connected").detail("Sites on the list are blocked in Chrome during deep mode")
    } else {
        look.row("Not connected").detail("Set it up once in three steps")
    };
    let key: String = ui.snap.settings.extension_token.chars().take(8).collect();
    let folder =
        look.pill("Show folder").key("extension-folder").on_press(|ui: &mut Ui| ui.act(WindowKind::Main, Action::OpenExtensionFolder));
    let words = "Click the CalmOS site blocker icon in Chrome's toolbar and paste this key: ";
    let shown = format!("{words}{key}…");
    let mono = Span::new(words.len(), shown.len()).mono();
    let paste = rich(shown, vec![mono]).font(look.style(14.0).lh(14.0 * 1.375)).color(look.ink).wrap();
    let plain = |words: &str| snug(look, 14.0, words.to_owned());
    flat_group(
        look,
        "Site blocker for Chrome",
        [
            state.trailing(look.pill("New key").key("extension-new-key").on_press(new_key)).el(),
            step(look, 1, plain("In Chrome, open chrome://extensions and turn on Developer mode, top right."), None),
            step(look, 2, plain("Choose Load unpacked, then pick the CalmOS extension folder."), Some(folder)),
            step(look, 3, paste, Some(look.icon_pill(&COPY_01, "Copy key").key("extension-copy-key").on_press(copy_key))),
        ],
    )
}

fn new_key(ui: &mut Ui, tx: &mut Tx) {
    let mut bytes = [0u8; 16];
    if getrandom::fill(&mut bytes).is_err() {
        ui.toast(tx, "No new key was made");
        return;
    }
    let key: String = bytes.iter().map(|byte| format!("{byte:02x}")).collect();
    set(ui, "extensionToken", key);
    ui.toast(tx, "New key made, paste it in the extension again");
}

fn copy_key(ui: &mut Ui, tx: &mut Tx) {
    tx.copy(ui.snap.settings.extension_token.clone());
    ui.toast(tx, "Key copied");
}

/// One numbered step of the site blocker's setup, with its button beside it.
fn step(look: Look, n: u8, words: El, action: Option<El>) -> El {
    let number = el()
        .size(24.0, 24.0)
        .radius(12.0)
        .center()
        .fill(look.ink_at(0.08))
        .label(format!("Step {n}."))
        .child(look.text(12.5, n.to_string()).font(look.weight(12.5, 600.0)));
    row().w_full().min_h(54.0).px(18.0).py(10.0).gap(12.0).center_y().child(number).child(words.grow(1.0).min_w(0.0)).maybe(action)
}

fn add_button(look: Look, label: &str, on: bool) -> El {
    if on { look.round_button_on(&ADD_01, label, 38.0) } else { look.round_button(&ADD_01, label, 38.0) }
}

/// What is on a list, each with a cross that takes it off. `setting` is the list it is.
fn chips(look: Look, setting: &'static str, items: &[String]) -> El {
    if items.is_empty() {
        return look.text(13.0, "None yet").color(look.muted);
    }
    row().w_full().flex_wrap().gap(6.0).children(items.iter().map(|item| {
        let rest: Vec<String> = items.iter().filter(|other| *other != item).cloned().collect();
        let cross = motion::pressable(el())
            .key(format!("remove-{item}"))
            .size(24.0, 24.0)
            .radius(12.0)
            .center()
            .hover_group()
            .hover_fill(look.ink_at(0.1))
            .role("button")
            .label(format!("Remove {item}"))
            .child(look.icon(&CANCEL_01, 13.0).color(look.ink_at(0.6)).group_color(look.ink))
            .on_press(move |ui: &mut Ui| set(ui, setting, rest.clone()));
        let chip = row().key(format!("chip-{item}")).h(32.0).pl(12.0).pr(4.0).gap(4.0).radius(16.0).center_y().fill(look.strong);
        motion::pop(chip.child(look.text(13.5, item.clone())).child(cross)).motion(motion::soft())
    }))
}

#[cfg(test)]
mod tests {
    use super::site_of;

    #[test]
    fn an_address_typed_any_way_is_its_site() {
        for (typed, site) in [
            (" https://www.Example.com/news?x=1 ", Some("example.com")),
            ("http://news.example.org", Some("news.example.org")),
            ("example.com", Some("example.com")),
            ("example", None),
            ("https://", None),
            ("", None),
        ] {
            assert_eq!(site_of(typed).as_deref(), site, "{typed}");
        }
    }
}
