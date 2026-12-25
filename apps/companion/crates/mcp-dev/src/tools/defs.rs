//! The dev tools as `tools/list` shows them.

use serde_json::{Value, json};

use super::switches::SWITCH_SETTINGS;
use crate::tool::ToolDef;

#[derive(Clone, Copy, PartialEq)]
enum Kind {
    Read,
    Act,
}

fn def(name: &'static str, title: &str, kind: Kind, description: &str, properties: Value, required: &[&str]) -> ToolDef {
    let mut schema = json!({ "type": "object", "properties": properties });
    // Every phone tool takes it; it only matters with more than one phone.
    schema["properties"]["device"] =
        json!({ "type": "string", "maxLength": 100, "description": "Phone name, when several are connected." });
    if !required.is_empty() {
        schema["required"] = json!(required);
    }
    schema["additionalProperties"] = json!(false);
    let read = kind == Kind::Read;
    ToolDef {
        name,
        title: Some(title.into()),
        description: description.into(),
        input_schema: schema,
        annotations: json!({ "title": title, "readOnlyHint": read, "destructiveHint": false, "idempotentHint": read, "openWorldHint": false }),
    }
}

fn package(description: &str) -> Value {
    json!({ "type": "string", "minLength": 3, "maxLength": 200, "description": description })
}

pub(super) fn defs() -> Vec<ToolDef> {
    let pkg = || package(r#"Package name, such as "com.example.app"."#);
    vec![
        def(
            "dev_status",
            "Dev Mode status",
            Kind::Read,
            "How Dev Mode reaches the phone: installs, logs and shell, test apps, the run under way.",
            json!({}),
            &[],
        ),
        def(
            "dev_install",
            "Install a test build",
            Kind::Act,
            "Installs or updates an APK you built over any connection, needing no cable or lane, so just call it. It becomes a test app; then dev_start it.",
            json!({
                "path": { "type": "string", "minLength": 1, "maxLength": 1000, "description": "Absolute path to the .apk on this computer." },
                "grant_permissions": { "type": "boolean", "default": false, "description": "Grant every runtime permission it asks for (cable or debugging lane only)." },
            }),
            &["path"],
        ),
        def(
            "dev_start",
            "Start a test run",
            Kind::Act,
            "Starts a test run: the phone watches the app for crashes and freezes, and every tool call (with screenshots) is recorded until dev_finish. Opens the app fresh unless launch is false. Test with the usual tools; record what you verify with dev_check.",
            json!({
                "package": pkg(),
                "goal": { "type": "string", "maxLength": 1000, "description": "What this run tests." },
                "clear_data": { "type": "boolean", "default": false, "description": "Clear its data first (cable or debugging lane)." },
                "launch": { "type": "boolean", "default": true },
                "display": { "type": "string", "enum": ["auto", "test", "phone"], "description": "test: its own hidden screen, so the person keeps the phone; auto (default) when it can." },
                "record": { "type": "string", "enum": ["off", "steps", "video"], "default": "off", "description": "steps: a film of the step screenshots at dev_finish (video: the same for now)." },
            }),
            &["package"],
        ),
        def(
            "dev_check",
            "Record a check",
            Kind::Act,
            "Records one thing you verified in the run, passed or failed, for the report.",
            json!({
                "what": { "type": "string", "minLength": 1, "maxLength": 300 },
                "passed": { "type": "boolean" },
                "details": { "type": "string", "maxLength": 2000 },
            }),
            &["what", "passed"],
        ),
        def(
            "dev_finish",
            "Finish the test run",
            Kind::Act,
            "Ends the run and saves its report (report.md, report.json, screenshots, crashes, logs) on this computer; returns the verdict, crashes and the report's path.",
            json!({
                "verdict": { "type": "string", "enum": ["pass", "fail", "blocked"] },
                "summary": { "type": "string", "minLength": 1, "maxLength": 4000, "description": "What you found, for the person." },
                "keep_switches": { "type": "boolean", "default": false, "description": "Leave dev_switch changes on." },
            }),
            &["verdict", "summary"],
        ),
        def(
            "dev_logs",
            "Read logs",
            Kind::Read,
            "Reads logcat: a test app's own lines, or its crashes (crash_only, the run's app by default). Needs the USB cable or debugging lane; without them, test on and say so in dev_finish.",
            json!({
                "package": package("Its lines only (it must be running)."),
                "crash_only": { "type": "boolean", "default": false },
                "lines": { "type": "integer", "minimum": 10, "maximum": 5000, "default": 300 },
            }),
            &[],
        ),
        def(
            "dev_shell",
            "Run a shell command",
            Kind::Act,
            "Runs one adb shell command, as a list of words: pm, am, cmd package/activity/appops/uimode, dumpsys, settings get (put: animation scales, font_scale), wm, logcat -d, getprop, pidof, run-as, monkey. Acting on an app needs a test app. Needs the cable or debugging lane.",
            json!({ "command": { "type": "array", "items": { "type": "string", "maxLength": 2000 }, "minItems": 1, "maxItems": 60 } }),
            &["command"],
        ),
        def(
            "dev_switch",
            "Flip a test switch",
            Kind::Act,
            "Sets a phone-wide test setting through the debugging lane; dev_finish puts back the run's, restore true puts back now. Values: dark dark|light|system; font_scale 0.85-2; density smaller|default|larger|largest|dpi; app_locale a tag such as hi, or system (package: test app); animations off|0.5|1|2|5; others on|off.",
            json!({
                "setting": { "type": "string", "enum": SWITCH_SETTINGS },
                "value": { "type": "string", "maxLength": 100 },
                "package": pkg(),
                "restore": { "type": "boolean", "default": false },
            }),
            &[],
        ),
        def(
            "check_accessibility",
            "Check accessibility",
            Kind::Read,
            "Lists the screen's accessibility problems (unlabelled buttons, tap targets under 48 dp, images or fields without labels, duplicate labels, focus off screen), numbered as read_screen. Runs' reports list them.",
            json!({}),
            &[],
        ),
        def(
            "dev_reset",
            "Reset a test app",
            Kind::Act,
            "Clears a test app's data, force-stops it, or uninstalls it. Needs the USB cable or the debugging lane.",
            json!({ "package": pkg(), "what": { "type": "string", "enum": ["data", "stop", "uninstall"], "default": "data" } }),
            &["package"],
        ),
    ]
}
