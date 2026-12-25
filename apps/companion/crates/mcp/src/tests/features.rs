//! What the phone must offer, and what its refusals mean to an agent.

use calm_types::bridge::Refused;
use calm_types::protocol::Feature;
use serde_json::json;

use super::setup;
use crate::draw::MOTIONS;
use crate::needs::missing_feature;
use crate::phone::{explain, has_card_number, timeout_for};

#[tokio::test]
async fn a_missing_feature_says_which_switch_to_turn_on() {
    let s = setup();
    s.phone().features = [Feature::Agent].into();
    assert_eq!(
        s.call("send_text", json!({"to": "1", "body": "x"})).await.text,
        "Text messages are off for this computer. On the phone, turn on Settings > Computers > Studio Mac > Text messages. If it isn't listed there, it needs the full build of CalmOS on the phone."
    );
    assert!(s.phone().asked.is_empty());
    assert!(missing_feature(Feature::Calllog, "Mac").contains("and Settings > Computers > Call history"));
}

/// A file of the phone's side of the link.
fn phone_source(file: &str) -> String {
    let link = concat!(env!("CARGO_MANIFEST_DIR"), "/../../../../app/src/main/java/com/vkpdeveloper/ftw/link");
    std::fs::read_to_string(format!("{link}/{file}")).unwrap()
}

#[test]
fn the_pointers_motions_are_the_phones() {
    let source = phone_source("AgentPointerTestRules.kt");
    let (_, list) = source.split_once("val MOTIONS = listOf(").unwrap();
    let list = list.split_once(')').unwrap().0;
    let named = regex::Regex::new("\"([a-z_]+)\"").unwrap();
    assert_eq!(named.captures_iter(list).map(|found| found[1].to_owned()).collect::<Vec<_>>(), MOTIONS);
}

#[test]
fn every_feature_the_phones_agent_side_lists_is_kept_by_the_link() {
    // The link drops a feature it doesn't know from the phone's hello, and a tool that needs it would always say to
    // update the phone.
    let feature = regex::Regex::new("const val [A-Z_]*FEATURE = \"([A-Za-z]+)\"").unwrap();
    let mut listed = Vec::new();
    for file in ["LinkAgent.kt", "AgentDo.kt", "AgentInstall.kt", "AgentWait.kt"] {
        let source = phone_source(file);
        listed.extend(feature.captures_iter(&source).map(|found| found[1].to_owned()));
    }
    for name in ["agent", "agentDo", "agentInstall", "agentWait", "agentHandoff"] {
        assert!(listed.iter().any(|listed| listed == name), "{name}");
    }
    for name in listed {
        assert!(serde_json::from_value::<Feature>(name.clone().into()).is_ok(), "{name}");
    }
}

#[test]
fn each_request_waits_as_long_as_it_may_need() {
    for (t, seconds) in [
        ("agent.act", 75),
        ("agent.ask", 75),
        ("agent.open", 75),
        ("agent.start", 75),
        ("agent.screen", 15),
        ("agent.screenshot", 15),
        ("agent.batch", 240),
        ("sms.send", 20),
    ] {
        assert_eq!(timeout_for(t).as_secs(), seconds, "{t}");
    }
}

#[test]
fn a_refusal_is_the_phones_words_then_what_to_do() {
    for (code, msg, said) in [
        ("failed", "Unlock the phone first", "Unlock the phone first. Ask the person to unlock their phone, then try again."),
        ("failed", "Something odd.", "Something odd."),
        (
            "denied",
            "Payment and banking apps are off-limits to agents",
            "Payment and banking apps are off-limits to agents. These apps stay off-limits to agents. Tell the person if the task needs one; they can do that part themselves.",
        ),
        ("not_found", "No such thread", "No such thread. It may have gone or changed. Read it again and use what is there now."),
    ] {
        assert_eq!(explain(&Refused { code: code.into(), msg: msg.into() }), said);
    }
    for (msg, part) in [
        ("Not allowed on the phone", "The person said no"),
        ("Turn on Control from computers on the phone first", "Settings > Computers on the phone"),
        (
            "This step is for the person to do on the phone. App installs and removals stay with them.",
            "call wait_for with until \"person\"",
        ),
    ] {
        assert!(explain(&Refused { code: "denied".into(), msg: msg.into() }).contains(part), "{msg}");
    }
}

#[test]
fn card_numbers_are_told_from_other_numbers() {
    for (text, card) in [
        ("It is 4111-1111-1111-1111, exp 12/29", true),
        ("5555555555554444", true),
        ("4111 1111 1111 1112", false),
        ("Call me on +91 98765 43210", false),
        ("0000 0000 0000 0000", false),
    ] {
        assert_eq!(has_card_number(text), card, "{text}");
    }
}
