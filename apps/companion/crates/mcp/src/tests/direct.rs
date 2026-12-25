//! Tools that go straight to an app: alarms, searches, routes, links, settings and values.

use calm_types::protocol::Feature;
use serde_json::{Value, json};

use super::{Setup, assert_asked, assert_has, chat, landed, old_phone, setup};

const CHROME: &str = "com.android.chrome";
const YOUTUBE: &str = "com.google.android.youtube";
const MAPS: &str = "com.google.android.apps.maps";

/// A page of results: the query in its box and enough words to count as loaded.
pub(super) fn results(query: &str) -> Vec<Value> {
    let mut nodes =
        vec![chat()[0].clone(), json!({"i": 1, "cls": "EditText", "text": query, "b": [0, 100, 1080, 220], "edit": true, "parent": 0})];
    nodes.extend((0..14).map(|k| {
        let text = if k == 0 { "Tokyo Skytree, 634 m".to_owned() } else { format!("Result {k}") };
        json!({"i": k + 2, "cls": "TextView", "text": text, "b": [40, 300 + k * 120, 1040, 400 + k * 120], "parent": 0})
    }));
    nodes
}

async fn intent(s: &Setup, tool: &str, args: Value) -> Value {
    s.call(tool, args).await;
    s.phone().last("agent.act")
}

#[tokio::test]
async fn an_older_phone_says_to_update_and_what_to_do_until_then() {
    let s = old_phone();
    for (tool, args, until) in [
        ("set_timer", json!({"minutes": 5}), " Until then, open the Clock app and set it on screen."),
        ("set_alarm", json!({"hour": 7, "minute": 0}), " Until then, open the Clock app and set it on screen."),
        ("web_search", json!({"query": "x"}), " Until then, open_link with https://www.google.com/search?q=… works."),
        ("search_in_app", json!({"app": "YouTube", "query": "x"}), " Until then, open the app and use its search box."),
        ("directions", json!({"to": "Mumbai"}), " Until then, open_link with a https://www.google.com/maps/dir/?api=1&… link works."),
        ("create_note", json!({"text": "x"}), " Until then, open_app the notes app and type the note."),
        ("open_settings", json!({"page": "about"}), " Until then, open_app Settings."),
    ] {
        let said = s.call(tool, args).await;
        assert!(said.is_error);
        assert_eq!(said.text, format!("{tool} needs a newer CalmOS on the phone: ask the person to update it.{until}"));
    }
    assert_eq!(
        s.call("open_link", json!({"url": "https://example.com", "new_tab": true})).await.text,
        "Opening a link in a chosen app or a new tab needs a newer CalmOS on the phone: ask the person to update it. Until then, call open_link with url alone."
    );
    let step = s.call("do_steps", json!({"steps": [{"tool": "set_timer", "minutes": 5}]})).await;
    step.starts("Step 1 (set_timer): set_timer needs a newer CalmOS");
    assert_eq!(s.phone().types(), [""; 0]);
}

#[tokio::test]
async fn an_alarm_is_one_intent() {
    let s = setup();
    s.phone().intents_go_to("com.google.android.deskclock", "Clock");
    let said = s.call("set_alarm", json!({"hour": 7, "minute": 5, "label": "Gym"})).await;
    said.first("Set an alarm for 07:05 \"Gym\" with Clock (com.google.android.deskclock).");
    let asked = json!({"action": "intent", "kind": "alarm", "hour": 7, "minutes": 5, "message": "Gym", "show": true, "settle": true});
    assert_asked(&s.phone().last("agent.act"), asked);
    assert!(s.call("set_alarm", json!({"hour": 24, "minute": 0})).await.is_error);
}

#[tokio::test]
async fn a_web_search_returns_once_the_results_load_or_says_they_did_not() {
    let s = setup();
    s.phone().installed(&[(CHROME, "Chrome"), ("org.mozilla.firefox", "Firefox")]);
    s.phone().intents_go_to(CHROME, "Chrome");
    let query = "tallest building in Japan";
    s.call("web_search", json!({"query": query})).await.first(
        "Searched Google for \"tallest building in Japan\" in Chrome (com.android.chrome), but the results hadn't finished loading after 5 s.",
    );
    s.phone().show(CHROME, "Chrome", results(query));
    s.phone().forget();
    s.call("web_search", json!({"query": query}))
        .await
        .first("Searched Google for \"tallest building in Japan\" in Chrome (com.android.chrome); the results have loaded.");
    let url = "https://www.google.com/search?q=tallest%20building%20in%20Japan";
    assert_asked(&s.phone().last("agent.act"), json!({"action": "intent", "kind": "view", "url": url, "settle": true}));
    for app in ["Google Chrome", "browser"] {
        assert_has(&intent(&s, "web_search", json!({"query": "x", "app": app})).await, json!({"pkg": CHROME}));
    }
}

#[tokio::test]
async fn a_search_in_an_app_uses_its_own_link_else_a_search_intent() {
    let s = setup();
    s.phone().installed(&[(YOUTUBE, "YouTube"), ("com.android.vending", "Play Store"), (MAPS, "Maps"), ("com.spotify.music", "Spotify")]);
    s.phone().intents_go_to(YOUTUBE, "YouTube");
    s.phone().show(YOUTUBE, "YouTube", results("jazz cats"));
    let said = s.call("search_in_app", json!({"app": "YouTube", "query": "jazz cats"})).await;
    said.first("Searched for \"jazz cats\" in YouTube (com.google.android.youtube); checked: the query shows.");
    let view = |url: &str, pkg: &str| json!({"action": "intent", "kind": "view", "url": url, "pkg": pkg, "settle": true});
    let search = json!({"action": "intent", "kind": "search", "query": "jazz cats", "pkg": "com.spotify.music", "settle": true});
    for (app, asked) in [
        ("YouTube", view("https://www.youtube.com/results?search_query=jazz%20cats", YOUTUBE)),
        ("Google Play Store", view("https://play.google.com/store/search?q=jazz%20cats", "com.android.vending")),
        ("google maps", view("https://www.google.com/maps/search/?api=1&query=jazz%20cats", MAPS)),
        ("Spotify", search),
    ] {
        assert_asked(&intent(&s, "search_in_app", json!({"app": app, "query": "jazz cats"})).await, asked);
    }
}

#[tokio::test]
async fn a_search_that_landed_elsewhere_uses_the_apps_own_search_field_and_no_other() {
    let s = setup();
    s.phone().installed(&[(YOUTUBE, "YouTube")]);
    let home = vec![
        chat()[0].clone(),
        json!({"i": 1, "cls": "ImageView", "desc": "YouTube", "b": [0, 100, 300, 220], "parent": 0}),
        json!({"i": 2, "cls": "ImageButton", "desc": "Search", "b": [900, 100, 1040, 220], "click": true, "parent": 0}),
        json!({"i": 3, "cls": "TextView", "text": "Home", "b": [0, 2200, 200, 2300], "parent": 0}),
    ];
    s.phone().show(YOUTUBE, "YouTube", home.clone());
    s.phone().on("agent.act", |params, p| {
        match params["action"].as_str().unwrap() {
            "intent" => return Ok(landed(YOUTUBE, "YouTube", p)),
            "tap" => p.nodes = vec![chat()[0].clone(), json!({"i": 1, "cls": "EditText", "hint": "Search YouTube", "b": [0, 100, 1040, 220], "edit": true, "focus": true, "parent": 0})],
            _ => p.nodes = results(params["text"].as_str().unwrap()),
        }
        Ok(json!({"done": true, "screen": p.screen()}))
    });
    s.call("search_in_app", json!({"app": "YouTube", "query": "cats"})).await.first(
        "Searched for \"cats\" in YouTube (com.google.android.youtube), using its own search after it opened on another page; checked: the query shows.",
    );
    assert_eq!(s.phone().each("agent.act", "action"), ["intent", "tap", "type"]);
    assert_has(&s.phone().last("agent.act"), json!({"text": "cats", "submit": true}));

    // Nothing to search with, then a chat's composer, where Enter could send the query.
    let composer =
        json!({"i": 1, "cls": "EditText", "hint": "Message", "b": [0, 2150, 900, 2300], "edit": true, "click": true, "parent": 0});
    for nodes in [vec![home[0].clone(), home[1].clone(), home[3].clone()], vec![home[0].clone(), composer]] {
        s.phone().nodes = nodes;
        s.phone().forget();
        s.call("search_in_app", json!({"app": "YouTube", "query": "dogs"})).await.first(
            "Asked YouTube (com.google.android.youtube) to search for \"dogs\", but the query doesn't show on screen (YouTube shows another page), so the search isn't confirmed. Read the screen before saying it searched.",
        );
        assert_eq!(s.phone().each("agent.act", "action"), ["intent"]);
    }
}

#[tokio::test]
async fn directions_open_in_maps_or_the_browser_without_it() {
    let s = setup();
    s.phone().installed(&[(MAPS, "Maps")]);
    s.phone().intents_go_to(MAPS, "Maps");
    let said = s.call("directions", json!({"from": "Bengaluru", "to": "Mumbai"})).await;
    said.starts("Opened driving directions from \"Bengaluru\" to \"Mumbai\" in Maps (com.google.android.apps.maps).");
    let url = "https://www.google.com/maps/dir/?api=1&origin=Bengaluru&destination=Mumbai&travelmode=driving";
    assert_asked(&s.phone().last("agent.act"), json!({"action": "intent", "kind": "view", "url": url, "pkg": MAPS, "settle": true}));

    let s = setup();
    s.phone().installed(&[(CHROME, "Chrome")]);
    let url = "https://www.google.com/maps/dir/?api=1&destination=Pune%20station&travelmode=transit";
    assert_has(&intent(&s, "directions", json!({"to": "Pune station", "mode": "transit"})).await, json!({"url": url, "pkg": null}));
}

#[tokio::test]
async fn a_route_is_read_again_until_its_distance_shows() {
    let s = setup();
    let mut reads = 0;
    s.phone().on("agent.screen", move |_, p| {
        reads += 1;
        let mut nodes = chat();
        nodes.truncate(2);
        if reads >= 2 {
            nodes.push(json!({"i": 2, "cls": "TextView", "text": "992 km", "b": [0, 300, 500, 400], "parent": 0}));
        }
        p.show(MAPS, "Maps", nodes);
        Ok(p.screen())
    });
    let said = s.call("directions", json!({"to": "Mumbai", "from": "Bengaluru"})).await;
    said.starts("Opened driving directions from \"Bengaluru\" to \"Mumbai\" in the phone.");
    said.has("\"992 km\"");
}

#[tokio::test]
async fn links_open_in_an_app_in_a_new_tab_and_on_a_map() {
    let s = setup();
    s.phone().installed(&[(CHROME, "Chrome")]);
    s.phone().intents_go_to(CHROME, "Chrome");
    let tab = s.call("open_link", json!({"url": "https://example.com/a", "app": "Chrome", "new_tab": true})).await;
    tab.first("Opened https://example.com/a in a new tab in Chrome (com.android.chrome).");
    tab.has("App: WhatsApp");
    let asked = json!({"action": "intent", "kind": "view", "url": "https://example.com/a", "pkg": CHROME, "new_tab": true, "settle": true});
    assert_asked(&s.phone().last("agent.act"), asked);
    let map = json!({"kind": "view", "url": "geo:12.97,77.59", "new_tab": false});
    assert_has(&intent(&s, "open_link", json!({"url": "geo:12.97,77.59"})).await, map);
    let script = s.call("open_link", json!({"url": "javascript:alert(1)"})).await;
    assert_eq!(script.text, "Only http, https and geo links can be opened.");
    assert_eq!(s.phone().sent, []);
}

#[tokio::test]
async fn an_older_phone_opens_plain_links_and_answers_with_the_page() {
    let s = setup();
    s.phone().features.remove(&Feature::AgentDo);
    s.read().await;
    s.phone().show(CHROME, "Chrome", chat());
    let said = s.call("open_link", json!({"url": "https://example.com/a"})).await;
    said.starts("Opened https://example.com/a.\n\nApp: Chrome (com.android.chrome)");
    assert_eq!(s.phone().sent, [("link.open", json!({"url": "https://example.com/a"}))]);
    for (url, why) in [("javascript:alert(1)", "Only http and https links can be opened."), ("not a link", "not a link")] {
        s.call("open_link", json!({"url": url})).await.has(why);
    }
}

#[tokio::test]
async fn settings_pages_open_and_about_says_what_the_phone_is() {
    let s = setup();
    s.phone().on("agent.start", |_, p| {
        p.session_up = true;
        Ok(json!({"w": 1272, "h": 2772, "sdk": 36, "release": "16", "patch": "2026-11-01", "maker": "OnePlus", "model": "CPH2793", "build": "CPH2793_16.0.5.1300(EX01C20P01)"}))
    });
    s.phone().intents_go_to("com.android.settings", "Settings");
    s.call("open_settings", json!({"page": "about"})).await.first(
        "Opened the About phone page of Settings. The phone says: Android 16 (API 36), security patch 2026-11-01, OnePlus CPH2793, build CPH2793_16.0.5.1300(EX01C20P01).",
    );
    assert_asked(&s.phone().last("agent.act"), json!({"action": "intent", "kind": "settings", "page": "about", "settle": true}));
    s.call("open_settings", json!({"page": "wifi"})).await.first("Opened the Wi-Fi page of Settings.");
    s.call("open_settings", json!({})).await.starts("Say which page: about, wifi");
    assert!(s.call("open_settings", json!({"page": "security"})).await.is_error);
}

#[tokio::test]
async fn a_control_is_set_by_its_number_or_words() {
    let s = setup();
    s.phone().on("agent.act", |_, p| Ok(json!({"done": true, "how": "set", "value": "5", "screen": p.screen()})));
    let which = "Say which control to set: element (its number on the latest screen) or text (its words).";
    assert_eq!(s.call("set_value", json!({"value": "5"})).await.text, which);
    s.read().await;
    s.call("set_value", json!({"element": 3, "value": 5})).await.first("Set [3] TextView \"See you at 3\" to \"5\".");
    assert_asked(&s.phone().last("agent.act"), json!({"action": "set", "i": 3, "snap": 1, "value": "5", "settle": true}));
    let by_words = json!({"action": "set", "text": "Minutes", "value": "30"});
    assert_has(&intent(&s, "set_value", json!({"text": "Minutes", "value": "30"})).await, by_words);
}

#[tokio::test]
async fn names_agents_reach_for_are_taken_for_the_tools_own() {
    let s = setup();
    for (tool, args, t, asked) in [
        ("open_settings", json!({"section": "About phone"}), "agent.act", json!({"kind": "settings", "page": "about"})),
        ("navigate", json!({"key": "back"}), "agent.act", json!({"action": "nav", "nav": "back"})),
        ("open_app", json!({"name": "WhatsApp"}), "agent.open", json!({"pkg": "com.whatsapp"})),
        ("scroll", json!({"dir": "Down"}), "agent.act", json!({"action": "scroll", "direction": "down"})),
        ("swipe", json!({"direction": "left", "durationMs": 200}), "agent.act", json!({"action": "swipe", "ms": 200})),
        // A name the tool takes wins over one it doesn't.
        ("open_app", json!({"app": "Settings", "name": "WhatsApp"}), "agent.open", json!({"pkg": "com.android.settings"})),
    ] {
        s.call(tool, args).await;
        assert_has(&s.phone().last(t), asked);
    }
    s.phone().forget();
    for (tool, args, said) in [
        ("tap", json!({"element": 1, "colour": "red"}), "Unknown argument \"colour\"."),
        ("scroll", json!({"direction": "sideways"}), "\"direction\" should be one of \"down\", \"up\", \"left\", \"right\"."),
    ] {
        let refused = s.call(tool, args).await;
        assert!(refused.is_error);
        refused.starts(said);
    }
    assert!(s.phone().asked.is_empty());
}
