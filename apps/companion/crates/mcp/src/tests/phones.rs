//! Which phone a call goes to.

use calm_types::bridge::PathKind;
use calm_types::protocol::Feature;
use serde_json::json;

use super::{Setup, setup};

fn two() -> Setup {
    let s = Setup::with(2);
    let named = |k: usize, id: &str, name: &str, path| {
        let mut phone = s.nth(k);
        (phone.id, phone.name, phone.path) = (id.into(), name.into(), Some(path));
    };
    named(0, "nord", "Nord 6", PathKind::Lan);
    named(1, "pixel", "Pixel 9", PathKind::Tailscale);
    s
}

#[tokio::test]
async fn with_two_connected_a_tool_asks_which_and_touches_neither() {
    let s = two();
    let asked = s.read().await;
    assert!(asked.is_error);
    assert_eq!(
        asked.text,
        "2 phones are connected to CalmOS on this computer. Ask the person which one to use, then call again with device set to its name:\n- Nord 6 (connected over Wi-Fi)\n- Pixel 9 (connected over Tailscale)"
    );
    assert!(s.nth(0).asked.is_empty() && s.nth(1).asked.is_empty());
}

#[tokio::test]
async fn a_phone_picked_by_name_is_kept() {
    let s = two();
    assert!(!s.call("read_screen", json!({"device": "pixel 9"})).await.is_error);
    assert!(!s.read().await.is_error);
    assert!(s.nth(0).asked.is_empty());
    assert_eq!(s.nth(1).types(), ["agent.screen", "agent.screen"]);
    assert_eq!(
        s.call("list_phones", json!({})).await.text,
        "2 phones, 2 connected:\n- Nord 6 (connected over Wi-Fi)\n- Pixel 9 (connected over Tailscale), in use"
    );
    s.call("read_screen", json!({"device": "iPhone"})).await.starts("No phone called \"iPhone\". Phones on this computer:\n- Nord 6");
}

#[tokio::test]
async fn switching_phones_forgets_the_old_screen_and_ends_its_session() {
    let s = two();
    s.call("read_screen", json!({"device": "nord"})).await;
    assert!(s.state().screen.is_some());
    s.call("phone_status", json!({"device": "Pixel 9"})).await;
    assert_eq!(s.state().phone_id.as_deref(), Some("pixel"));
    assert!(s.state().screen.is_none());
    assert_eq!(s.nth(0).types(), ["agent.screen", "agent.end"]);
}

#[tokio::test]
async fn the_only_one_connected_is_used_without_asking() {
    let s = two();
    s.nth(1).connected = false;
    assert!(!s.read().await.is_error);
    assert_eq!(s.nth(0).types(), ["agent.screen"]);
}

#[tokio::test]
async fn no_phone_a_phone_away_and_agents_turned_off() {
    let s = Setup::with(0);
    s.read().await.starts("Your phone isn't connected to CalmOS on this computer");
    s.call("list_phones", json!({})).await.starts("No phone is paired with CalmOS on this computer.");
    let s = setup();
    s.phone().connected = false;
    s.read().await.starts("Pixel 9 isn't connected to CalmOS on this computer.");
    s.phone().connected = true;
    s.phone().features = [Feature::Notifications].into();
    assert_eq!(
        s.read().await.text,
        "Agents can't use Pixel 9 yet. On the phone, turn on Settings > Computers > Studio Mac > AI agents. If that switch isn't there, this phone's CalmOS build can't be controlled by agents: install the full build from the releases page."
    );
    assert!(s.phone().asked.is_empty());
}
