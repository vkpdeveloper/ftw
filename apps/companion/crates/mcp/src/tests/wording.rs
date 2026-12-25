//! The words agents read: short, plain, and pointing to the fast way.

use serde_json::Value;

use crate::rpc::INSTRUCTIONS;
use crate::tools::list_tools;

fn tools(dev: bool) -> Vec<Value> {
    list_tools(dev).as_array().unwrap().clone()
}

fn description(tools: &[Value], name: &str) -> String {
    tools.iter().find(|tool| tool["name"] == name).unwrap()["description"].as_str().unwrap().to_owned()
}

#[test]
fn every_tool_text_uses_the_apps_words() {
    let mut texts: Vec<(String, String)> = tools(true).iter().map(|tool| (tool["name"].to_string(), tool.to_string())).collect();
    texts.push(("instructions".into(), INSTRUCTIONS.into()));
    for (name, text) in texts {
        // Dashes, Wi-Fi's odd hyphen, and the app's old name.
        for odd in [" \u{2014} ", " \u{2013} ", "\u{2011}", "FTW", "ftw"] {
            assert!(!text.contains(odd), "{name} holds {odd:?}");
        }
    }
}

#[test]
fn every_schema_is_closed_and_requires_only_what_it_has() {
    for tool in tools(true) {
        let (name, schema) = (&tool["name"], &tool["inputSchema"]);
        assert_eq!((&schema["type"], &schema["additionalProperties"]), (&"object".into(), &false.into()), "{name}");
        for key in schema["required"].as_array().into_iter().flatten() {
            assert!(schema["properties"].get(key.as_str().unwrap()).is_some(), "{name} requires {key}");
        }
    }
}

#[test]
fn descriptions_and_instructions_steer_to_the_fast_way() {
    let tools = tools(false);
    for (name, part) in [
        ("set_timer", "instead of the Clock app's number wheels"),
        ("web_search", "Fastest way to look something up"),
        ("phone_status", "instead of opening Settings"),
        ("set_clipboard", "no need to long-press Copy"),
        ("screenshot", "never to read text, numbers or pickers"),
        ("swipe", "wheels, pickers and sliders: set_value"),
        ("open_app", "fresh: true"),
        ("directions", "not Maps' own screens"),
        ("do_steps", "Put a whole flow in one call"),
    ] {
        assert!(description(&tools, name).contains(part), "{name}");
    }
    for part in [
        "Put a whole flow in it",
        "pass fresh: true. Typing replaces old text unless replace: false.",
        "Payment and banking apps are off-limits",
        "Auto mode",
        "don't read_screen after one; go on from its answer",
        "the Clock screen is fine",
    ] {
        assert!(INSTRUCTIONS.contains(part), "{part}");
    }
}

#[test]
fn the_list_and_the_instructions_stay_small() {
    // They are in every agent's context from its first message on.
    let list = format!("{{\"tools\":{}}}", list_tools(false)).encode_utf16().count();
    assert!(list < 39_100, "{list}");
    assert!(list + INSTRUCTIONS.encode_utf16().count() <= 45_100);
}
