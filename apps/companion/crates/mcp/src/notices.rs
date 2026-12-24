//! The phone's notifications.

use std::time::Duration;

use serde_json::json;

use crate::text::{Fields, Read, curly, fields, quoted, short};
use crate::turn::{Done, Turn, fail};
use crate::words::ago;

/// How long `dismiss_notification` gives the phone to clear one before it checks.
const DISMISS_WAIT: Duration = Duration::from_millis(300);

impl Turn<'_> {
    /// Newest first.
    pub async fn notifications(&self) -> Done<Vec<Fields>> {
        let reply = self.request("notif.list", json!({})).await?;
        let mut items: Vec<Fields> = reply.items("items").into_iter().cloned().collect();
        items.sort_by(|a, b| b.count("time").total_cmp(&a.count("time")));
        Ok(items)
    }

    async fn notification(&self, key: &str) -> Done<Fields> {
        match self.notifications().await?.into_iter().find(|item| item.said("key") == key) {
            Some(item) => Ok(item),
            None => fail("No notification has that key now. Call list_notifications for the current ones."),
        }
    }

    pub async fn list_notifications(&self) -> Done<String> {
        let items = self.notifications().await?;
        if items.is_empty() {
            return Ok("No notifications.".into());
        }
        let now = self.now();
        let mut lines = Vec::new();
        for item in &items {
            let app = [item.said("appName"), item.said("pkg")].into_iter().find(|name| !name.is_empty()).unwrap_or_default();
            let reply = if item.is("canReply") { " · can reply" } else { "" };
            lines.push(format!("key={} · {app} · {}{reply}", item.said("key"), ago(item.count("time"), now)));
            let words = [item.said("title"), item.said("text")];
            let words: Vec<String> = words.iter().filter(|words| !words.is_empty()).map(|words| short(words, 300)).collect();
            if !words.is_empty() {
                lines.push(format!("  {}", words.join(": ")));
            }
            let messages = item.items("messages");
            for message in &messages[messages.len().saturating_sub(3)..] {
                let sender = message.said("sender");
                lines.push(format!("  {}: {}", if sender.is_empty() { "?" } else { &sender }, short(&message.said("text"), 200)));
            }
            let button = |action: &Fields| format!("{} {}", action.said("id"), quoted(&action.said("title")));
            let buttons: Vec<String> = item.items("actions").into_iter().map(button).collect();
            if !buttons.is_empty() {
                lines.push(format!("  buttons: {}", buttons.join(", ")));
            }
        }
        Ok(lines.join("\n"))
    }

    pub async fn open_notification(&self, key: &str) -> Done<String> {
        self.request("notif.open", json!({"key": key})).await?;
        Ok("Opened it on the phone. Call read_screen to see what opened.".into())
    }

    /// The key is checked first (`notif.dismiss` is sent with no answer, so a wrong key would say nothing), then the list
    /// read again to say whether it went: an app can keep an ongoing one.
    pub async fn dismiss_notification(&self, key: &str) -> Done<String> {
        self.notification(key).await?;
        self.phone.send("notif.dismiss", fields(json!({"key": key})));
        self.sleep(DISMISS_WAIT).await;
        if self.notifications().await?.iter().any(|item| item.said("key") == key) {
            return fail(
                "Asked the phone to clear it, but it still shows: its app keeps it, as with an ongoing one. Use open_notification or the app instead.",
            );
        }
        Ok("Dismissed.".into())
    }

    pub async fn reply_notification(&self, key: &str, text: &str) -> Done<String> {
        if !self.notification(key).await?.is("canReply") {
            return fail("That notification doesn't take a reply. Open it with open_notification and reply in its app.");
        }
        self.check_secret(text)?;
        self.count_send().await?;
        self.request("notif.reply", json!({"key": key, "text": text})).await?;
        Ok("Reply sent.".into())
    }

    pub async fn notification_action(&self, key: &str, id: &str) -> Done<String> {
        let item = self.notification(key).await?;
        let Some(action) = item.items("actions").into_iter().find(|action| action.said("id") == id) else {
            return fail(format!("That notification has no button \"{id}\". Call list_notifications to see its buttons."));
        };
        self.count_send().await?;
        self.request("notif.action", json!({"key": key, "actionId": id})).await?;
        Ok(format!("Pressed {}.", curly(&action.said("title"))))
    }
}
