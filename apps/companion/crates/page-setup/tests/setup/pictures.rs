//! Pictures to look at beside the Electron app's: `CALMOS_SHOTS=folder cargo test -p calm-page-setup -- --ignored`.

use calm_logic_host::settingstree::SettingsSection;
use calm_types::View;
use calm_types::bridge::{AgentAppId, AgentToken, OsName, PairStage, Pairing, UpdateStatus};
use calm_types::protocol::Feature;
use calm_ui::testing::Stage;
use serde_json::json;

use crate::common::{mac, settings, stage};

/// In dark, light, liquid and in the smallest window.
fn each(name: &str, make: impl Fn() -> Stage) {
    make().png(&format!("{name}-dark-normal"));
    make().light().png(&format!("{name}-light-normal"));
    make().narrow().png(&format!("{name}-dark-small"));
    make().liquid().png(&format!("{name}-liquid"));
}

fn at(section: SettingsSection, make: fn() -> Stage) -> impl Fn() -> Stage {
    move || make().with(move |ui| calm_page_setup::open_at(ui, section))
}

fn pairing(stage: PairStage) -> Option<Pairing> {
    Some(Pairing { asked: None, stage })
}

#[test]
#[ignore = "pictures to look at"]
fn settings_pictures() {
    each("settings", settings);
    each("settings-history", at(SettingsSection::History, settings));
    for section in SettingsSection::ALL {
        at(section, settings)().size(1080.0, 1100.0).png(&format!("section-{section:?}"));
    }
    settings().narrow().light().png("settings-light-small");
}

#[test]
#[ignore = "pictures to look at"]
fn mac_pictures() {
    let on = || {
        mac().snap(|snap| {
            snap.settings.nearby_lock = true;
            snap.unlock.unlock_on = true;
            snap.unlock.auth_on = true;
            snap.unlock.auth_fix = Some(true);
            snap.unlock.auth_problem = Some("macOS replaced the file that asks the phone. Press Update to put it back.".into());
            snap.update = UpdateStatus::Ready { version: "1.1.0".into() };
        })
    };
    for section in [SettingsSection::Remote, SettingsSection::Mic, SettingsSection::Computer, SettingsSection::About] {
        on().with(move |ui| calm_page_setup::open_at(ui, section)).size(1080.0, 1100.0).png(&format!("mac-{section:?}"));
    }
    settings()
        .snap(|snap| snap.os = OsName::Win32)
        .with(|ui| calm_page_setup::open_at(ui, SettingsSection::Computer))
        .png("windows-computer");
    let asking = [json!({ "type": "click", "key": "unlock-switch" })];
    mac().with(|ui| calm_page_setup::open_at(ui, SettingsSection::Remote)).png_after("unlock-sheet", &asking);
}

#[test]
#[ignore = "pictures to look at"]
fn sheet_pictures() {
    let at_agents = || {
        settings()
            .snap(|snap| {
                snap.settings.agents_on = true;
                if let Some(phone) = &mut snap.phone {
                    phone.features.push(Feature::Agent);
                }
                let agent = |id: &str, name: &str, app, last_used| AgentToken {
                    id: id.into(),
                    name: name.into(),
                    hash: String::new(),
                    created_at: 0,
                    last_used,
                    app,
                    installed: Some(true),
                };
                snap.settings.agents =
                    vec![agent("a1", "Claude Code", Some(AgentAppId::Claude), None), agent("a2", "My agent", None, Some(1))];
            })
            .with(|ui| calm_page_setup::open_at(ui, SettingsSection::Agents))
    };
    let click = |key: &str| json!({ "type": "click", "key": key });
    let scroll = json!({ "type": "scroll", "x": 540, "y": 500, "dx": 0, "dy": -600 });
    at_agents().png_after("agents", &[click("remove-a1")]);
    at_agents().png_after("agents-pick", &[click("connect-agent")]);
    at_agents().light().narrow().png_after("agents-pick-small", &[click("connect-agent")]);
    at_agents().png_after("agents-codex", &[click("connect-agent"), click("pick-codex"), click("agent-install")]);
    at_agents().liquid().png_after("agents-other", &[click("connect-agent"), scroll, click("pick-other")]);
    let at_deep = || {
        settings()
            .snap(|snap| {
                snap.settings.blocked_apps = vec!["Slack".into(), "Steam".into()];
                snap.settings.blocked_sites = vec!["news.example.org".into()];
            })
            .with(|ui| calm_page_setup::open_at(ui, SettingsSection::Deep))
    };
    at_deep().png_after("deep-apps", &[click("deep-apps")]);
    at_deep().light().png_after("deep-sites", &[click("deep-sites")]);
    let at_keys = || settings().with(|ui| calm_page_setup::open_at(ui, SettingsSection::Shortcuts));
    at_keys().png_after("shortcuts-recording", &[click("shortcut-ask-change")]);
    settings().png_after("add-phone", &[click("add-phone")]);
    settings().png_after("search", &[click("find"), json!({ "type": "type", "text": "banner" })]);
    settings().png_after("search-nothing", &[click("find"), json!({ "type": "type", "text": "zebra" })]);
}

#[test]
#[ignore = "pictures to look at"]
fn pairing_pictures() {
    let home = || stage(View::Home).no_phone();
    each("unpaired-home", home);
    let (name, code) = (|| "Fake Pixel".to_owned(), || "123456".to_owned());
    let until = home().now + 102_000;
    let show = |name: &str, stage: PairStage| home().snap(|snap| snap.pairing = pairing(stage)).png(name);
    show("pair-code-dark", PairStage::Code { name: name(), code: code(), until });
    show("pair-confirm-dark", PairStage::Confirm { name: name(), code: code(), until });
    let message = "The phone did not answer. Open Settings > Computers > Pair a computer on it.".to_owned();
    show("pair-failed-dark", PairStage::Failed { name: name(), message, retry: Some("lan:pixel".into()), waiting: Some(true) });
    let asked = move || {
        settings().snap(move |snap| {
            snap.pairing = Some(Pairing { asked: Some(true), stage: PairStage::Confirm { name: name(), code: code(), until } })
        })
    };
    asked().png("pair-asked");
    asked().light().narrow().png("pair-asked-small");
    let connecting = PairStage::Connecting { name: "Fake Pixel".into() };
    show("pair-connecting-dark", connecting);
    let code =
        || home().snap(move |snap| snap.pairing = pairing(PairStage::Code { name: "Fake Pixel".into(), code: "123456".into(), until }));
    code().light().narrow().png("pair-code-small");
    code().liquid().png("pair-code-liquid");
    stage(View::Settings).no_phone().png("unpaired-settings-dark");
    let set = || settings().snap(|snap| snap.pairing = pairing(PairStage::Done { name: "Fake Pixel".into() }));
    set().png("youre-set-dark");
    set().light().narrow().png("youre-set-small");
    home()
        .snap(|snap| (snap.keys_available, snap.notes.keys) = (false, Some("There is no keyring on this computer.".into())))
        .png("pairing-off");
}
