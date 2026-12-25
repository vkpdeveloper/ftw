//! The PostHog client behind `calm_logic_host::usage`, which holds the rules. Each event is sent on
//! its own, so turning the switch off leaves nothing queued to go out later.

use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_logic_host::usage::{POSTHOG_HOST, UsageFile, UsageSink};
use jiff::Timestamp;
use serde_json::{Map, Value, json};
use tokio::task::JoinSet;

use crate::{lock, random_hex};

/// Where events go. Development runs send nothing unless pointed at a host on purpose
/// (`CALMOS_POSTHOG_HOST`), so tests never reach the real project.
pub fn host(packaged: bool, chosen: Option<String>) -> Option<String> {
    if packaged { Some(POSTHOG_HOST.to_owned()) } else { chosen.filter(|host| !host.is_empty()) }
}

/// A random UUID (version 4).
fn uuid() -> String {
    let hex = random_hex::<16>();
    let variant = ['8', '9', 'a', 'b'][usize::from(hex.as_bytes()[16]) % 4];
    format!("{}-{}-4{}-{variant}{}-{}", &hex[..8], &hex[8..12], &hex[13..16], &hex[17..20], &hex[20..])
}

pub struct PostHog {
    agent: ureq::Agent,
    url: String,
    key: String,
    retry_after: Duration,
    sending: Mutex<JoinSet<()>>,
}

impl PostHog {
    /// `host` as [`host`] gives it. Events are sent inside the host's runtime.
    pub fn new(key: &str, host: &str) -> Arc<Self> {
        Arc::new(Self::with_retry(key, host, Duration::from_secs(3)))
    }

    fn with_retry(key: &str, host: &str, retry_after: Duration) -> Self {
        let config = ureq::Agent::config_builder().timeout_global(Some(Duration::from_secs(10))).build();
        Self {
            agent: config.into(),
            url: format!("{}/batch/", host.trim_end_matches('/')),
            key: key.to_owned(),
            retry_after,
            sending: Mutex::default(),
        }
    }

    fn send(&self, kind: &str, distinct_id: &str, event: &str, mut properties: Map<String, Value>) {
        let version = env!("CARGO_PKG_VERSION");
        properties.extend([
            ("$lib".to_owned(), json!("calmos-desktop")),
            ("$lib_version".to_owned(), json!(version)),
            ("$geoip_disable".to_owned(), json!(true)),
        ]);
        let now = Timestamp::now().to_string();
        let message = json!({
            "type": kind, "distinct_id": distinct_id, "event": event, "properties": properties,
            "library": "calmos-desktop", "library_version": version, "timestamp": now, "uuid": uuid(),
        });
        let body = json!({ "api_key": self.key, "batch": [message], "sent_at": now }).to_string();
        let (agent, url, retry_after) = (self.agent.clone(), self.url.clone(), self.retry_after);
        let mut sending = lock(&self.sending);
        while sending.try_join_next().is_some() {}
        sending.spawn(async move {
            // The first try and three more, as PostHog's own client does.
            for _ in 0..4 {
                let (agent, url, body) = (agent.clone(), url.clone(), body.clone());
                let sent = tokio::task::spawn_blocking(move || agent.post(url).content_type("application/json").send(body)).await;
                // An answer that refuses it will refuse it again.
                if !matches!(sent, Ok(Err(ref error)) if !matches!(error, ureq::Error::StatusCode(400..=499))) {
                    return;
                }
                tokio::time::sleep(retry_after).await;
            }
        });
    }

    /// Waits up to two seconds for what is on its way. Quitting does not: offline, that would hold it up.
    #[cfg(test)]
    pub async fn shutdown(&self) {
        let mut sending = std::mem::take(&mut *lock(&self.sending));
        let _ = tokio::time::timeout(Duration::from_secs(2), async { while sending.join_next().await.is_some() {} }).await;
    }
}

/// The [`UsageSink`] of the app. Without a `posthog` nothing is sent, and the usage switch belongs off.
pub struct UsageOut {
    pub posthog: Option<Arc<PostHog>>,
    /// Keeps usage.json.
    pub save: Box<dyn FnMut(&UsageFile) + Send>,
}

impl UsageSink for UsageOut {
    fn capture(&mut self, distinct_id: &str, event: &'static str, properties: Map<String, Value>) {
        if let Some(posthog) = &self.posthog {
            posthog.send("capture", distinct_id, event, properties);
        }
    }

    fn alias(&mut self, distinct_id: &str, alias: &str) {
        if let Some(posthog) = &self.posthog {
            let ids = Map::from_iter([("distinct_id".to_owned(), json!(distinct_id)), ("alias".to_owned(), json!(alias))]);
            posthog.send("alias", distinct_id, "$create_alias", ids);
        }
    }

    fn save(&mut self, file: &UsageFile) {
        (self.save)(file);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testing::Server;
    use calm_logic_host::usage::{PhoneUsage, Usage, UsageBase, UsageEvent};

    const PHONE_ID: &str = "019a6f2e-1c2b-7d3e-8f40-123456789abc";

    fn out(posthog: Option<Arc<PostHog>>) -> UsageOut {
        UsageOut { posthog, save: Box::new(|_| {}) }
    }

    #[test]
    fn a_development_run_sends_only_where_it_is_told() {
        assert_eq!(host(true, None).as_deref(), Some(POSTHOG_HOST));
        assert_eq!(host(false, None), None);
        assert_eq!(host(false, Some(String::new())), None);
        assert_eq!(host(false, Some("http://127.0.0.1:1".into())).as_deref(), Some("http://127.0.0.1:1"));
    }

    #[tokio::test]
    async fn each_event_goes_out_alone_and_again_after_a_server_error() {
        // The first answer is an error, and that event comes again.
        let server = Server::start(|got| (if got.seen == 0 { 500 } else { 200 }, Vec::new()));
        let posthog = Arc::new(PostHog::with_retry("key", &format!("{}/", server.url), Duration::from_millis(10)));
        let base = UsageBase { app_version: "0.1.0".into(), os: "macos".into(), arch: "arm64".into() };
        let mut usage = Usage::new(out(Some(posthog.clone())), UsageFile::fresh(), base, true);
        usage.phone_said("a", Some(PhoneUsage { share: true, id: Some(PHONE_ID.into()) }));
        usage.track(UsageEvent::PairingFinished, 0);
        posthog.shutdown().await;

        let requests = server.requests();
        assert_eq!(requests.len(), 3);
        assert!(requests.iter().all(|r| r.path == "/batch/"));
        let bodies: Vec<Value> = requests.iter().map(|r| serde_json::from_slice(&r.body).unwrap()).collect();
        assert!(bodies.iter().all(|b| b["api_key"] == "key" && b["batch"].as_array().unwrap().len() == 1));
        let find = |event: &str| bodies.iter().map(|b| &b["batch"][0]).find(|m| m["event"] == event).unwrap();
        let (alias, event) = (find("$create_alias"), find("pairing_finished"));
        assert_eq!((&alias["type"], &alias["properties"]["distinct_id"]), (&json!("alias"), &json!(PHONE_ID)));
        assert_eq!((&event["type"], &event["distinct_id"]), (&json!("capture"), &json!(PHONE_ID)));
        assert_eq!((&event["properties"]["platform"], &event["properties"]["$geoip_disable"]), (&json!("desktop"), &json!(true)));
    }

    #[tokio::test]
    async fn a_refused_event_is_not_sent_again() {
        let server = Server::start(|_| (400, Vec::new()));
        let posthog = Arc::new(PostHog::with_retry("key", &server.url, Duration::from_millis(1)));
        out(Some(posthog.clone())).capture("someone", "daily_active", Map::new());
        out(None).capture("someone", "daily_active", Map::new());
        posthog.shutdown().await;
        assert_eq!(server.requests().len(), 1);
    }
}
