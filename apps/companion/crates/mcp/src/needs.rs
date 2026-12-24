//! What a tool needs of the phone, and what to tell the person to turn on or update.

use calm_types::protocol::Feature;

struct Need {
    what: &'static str,
    /// The switch under Settings > Computers > (this computer).
    setting: &'static str,
    full_only: bool,
    /// A switch elsewhere that it needs too.
    also: Option<&'static str>,
}

fn need(feature: Feature) -> Option<Need> {
    let (what, setting, full_only, also) = match feature {
        Feature::Notifications => ("Notifications", "Notifications", false, None),
        Feature::Sms => ("Text messages", "Text messages", true, None),
        Feature::Calls => ("Calls and contacts", "Calls and contacts", false, None),
        Feature::Calllog => ("Call history", "Calls and contacts", true, Some("Settings > Computers > Call history")),
        Feature::Phonefiles => ("Phone files", "Phone files", true, None),
        Feature::FilesSearch => ("Searching phone files", "Phone files", true, None),
        Feature::Photos => ("Photos and videos", "Photos and videos", false, None),
        Feature::Media => ("Music control", "Music", false, None),
        Feature::Device => ("Battery, ringer and Do not disturb", "Battery, ringer, volume and Find my phone", false, None),
        Feature::Launcher => ("Volume control", "Open apps", false, None),
        Feature::Apps => ("The app list", "Open apps", false, None),
        Feature::Clipboard => ("The clipboard", "Clipboard", false, None),
        Feature::Links => ("Opening links", "Send files and links", false, None),
        Feature::AgentInstall => ("App installs from agents", "AI agents", true, None),
        Feature::AgentWait => ("Waiting on the phone", "AI agents", true, None),
        Feature::AgentHandoff => ("Handing steps to the person", "AI agents", true, None),
        Feature::Dev => ("Dev Mode", "AI agents", true, Some("Settings > Labs > Dev Mode")),
        Feature::ScreenWake => ("The Unlock button", "Phone screen", false, None),
        _ => return None,
    };
    Some(Need { what, setting, full_only, also })
}

pub(crate) fn missing_feature(feature: Feature, computer: &str) -> String {
    let Some(Need { what, setting, full_only, also }) = need(feature) else {
        return format!("The phone doesn't offer {feature} to this computer.");
    };
    let verb = if what.ends_with('s') && !what.starts_with("The") && !what.starts_with("Searching") { "are" } else { "is" };
    let also = also.map_or_else(String::new, |also| format!(" and {also}"));
    let full = if full_only { " If it isn't listed there, it needs the full build of CalmOS on the phone." } else { "" };
    format!("{what} {verb} off for this computer. On the phone, turn on Settings > Computers > {computer} > {setting}{also}.{full}")
}

pub(crate) fn agents_off(phone: &str, computer: &str) -> String {
    format!(
        "Agents can't use {phone} yet. On the phone, turn on Settings > Computers > {computer} > AI agents. If that switch isn't there, this phone's CalmOS build can't be controlled by agents: install the full build from the releases page."
    )
}

/// What to say of a tool the phone's CalmOS is too old for, with what to do until it is updated.
pub(crate) fn needs_update(tool: &str) -> String {
    let until = match tool {
        "set_timer" | "set_alarm" => " Until then, open the Clock app and set it on screen.",
        "web_search" => " Until then, open_link with https://www.google.com/search?q=… works.",
        "search_in_app" => " Until then, open the app and use its search box.",
        "directions" => " Until then, open_link with a https://www.google.com/maps/dir/?api=1&… link works.",
        "create_note" => " Until then, open_app the notes app and type the note.",
        "open_settings" => " Until then, open_app Settings.",
        "set_value" => " Until then, tap the control or type into it.",
        "app_actions" | "run_app_action" => " Until then, open_app the app and use its screens.",
        "draw_on_screen" => " Until then, tell the person in your answer.",
        _ => "",
    };
    format!("{tool} needs a newer CalmOS on the phone: ask the person to update it.{until}")
}
