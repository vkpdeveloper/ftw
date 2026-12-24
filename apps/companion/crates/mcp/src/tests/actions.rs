//! What installed apps offer to run directly.

use serde_json::json;

use super::{Setup, assert_asked, assert_has, landed, setup};

const MAPS: &str = "com.google.android.apps.maps";

fn with_apps(acts: Vec<&'static str>) -> Setup {
    let s = setup();
    s.phone().acts = acts;
    s.phone().installed(&[(MAPS, "Maps"), ("com.whatsapp", "WhatsApp"), ("com.phonepe.app", "PhonePe")]);
    s
}

#[tokio::test]
async fn app_actions_lists_each_apps_actions_in_one_request() {
    let s = with_apps(vec!["appActions"]);
    s.phone().answer(
        "agent.actions",
        json!({"apps": [
            {"pkg": MAPS, "app": "Maps", "shortcuts": "home", "actions": [
                {"id": "r.navigate", "label": "Start navigation", "kind": "recipe", "params": [
                    {"name": "to", "about": "Place or address", "required": true},
                    {"name": "mode", "about": "drive, walk, bike or two_wheeler"},
                ]},
                {"id": "c.actions.intent.GET_THING", "label": "Search in the app", "kind": "capability", "params": [{"name": "thing.name", "required": true}], "unverified": true},
            ]},
            {"pkg": "com.phonepe.app", "app": "PhonePe", "allowed": false, "why": "payment apps stay with the person"},
        ]}),
    );
    let listed = s.call("app_actions", json!({"apps": ["maps", "phonepe"], "query": "nav"})).await;
    assert_asked(&s.phone().last("agent.actions"), json!({"pkgs": [MAPS, "com.phonepe.app"], "query": "nav"}));
    let expected = [
        "Maps (com.google.android.apps.maps):",
        "- r.navigate(to [Place or address], mode? [drive, walk, bike or two_wheeler]): Start navigation",
        "- c.actions.intent.GET_THING(thing.name): Search in the app (unverified)",
        "PhonePe (com.phonepe.app): payment apps stay with the person.",
        "Run one with run_app_action {app, id, params}.",
        "App shortcuts need CalmOS as the phone's home app; ask the person if you need them.",
    ];
    assert_eq!(listed.lines(), expected);
    assert!(!listed.is_error);
    for (apps, said) in [(" , ", "Say which apps, such as \"maps, whatsapp\"."), ("a, b, c, d, e, f", "Ask about at most 5 apps at once.")]
    {
        assert_eq!(s.call("app_actions", json!({"apps": apps})).await.text, said);
    }
}

#[tokio::test]
async fn run_app_action_starts_one_alone_or_as_a_step() {
    let s = with_apps(vec!["appActions"]);
    s.phone().on("agent.act", |_, p| Ok(landed(MAPS, "Maps", p)));
    let params = "{\"to\": \"Home\", \"mode\": \"walk\"}";
    let started = s.call("run_app_action", json!({"app": "maps", "id": "r.navigate", "params": params})).await;
    started.starts("Started r.navigate in Maps (com.google.android.apps.maps)");
    let asked = json!({"action": "app_action", "pkg": MAPS, "action_id": "r.navigate", "params": {"to": "Home", "mode": "walk"}});
    assert_has(&s.phone().last("agent.act"), asked);

    let params = json!({"phone": "+91 98765 43210", "text": "Hi"});
    let steps = json!([{"tool": "run_app_action", "app": "whatsapp", "id": "r.chat", "params": params}]);
    assert!(!s.call("do_steps", json!({"steps": steps})).await.is_error);
    let step = json!({"action": "app_action", "pkg": "com.whatsapp", "action_id": "r.chat", "id": "r.chat", "params": params});
    assert_eq!(s.phone().last("agent.batch")["steps"], json!([step]));
}

#[tokio::test]
async fn a_phone_without_app_actions_says_to_update_and_open_app_points_to_them() {
    let s = with_apps(vec![]);
    s.call("app_actions", json!({"apps": "maps"})).await.starts(
        "app_actions needs a newer CalmOS on the phone: ask the person to update it. Until then, open_app the app and use its screens.",
    );
    s.call("run_app_action", json!({"app": "maps", "id": "r.navigate"})).await.starts("run_app_action needs a newer CalmOS on the phone");
    assert_eq!(s.phone().count("agent.actions"), 0);
    s.phone().on("agent.open", |_, p| Ok(json!({"done": true, "actions": 3, "screen": p.screen()})));
    s.call("open_app", json!({"app": "maps"}))
        .await
        .first("Opened Maps (com.google.android.apps.maps). Maps has 3 app actions: app_actions lists them.");
}
