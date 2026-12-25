//! What is on the phone: texts, calls, contacts, files and photos.

use std::time::Duration;

use serde_json::{Value, json};

use crate::text::{Fields, Read, fields, number_text, quoted, round, short, trim};
use crate::turn::{Done, Turn, fail};
use crate::words::{ago, bytes, plural, when};

/// A big folder, or a search of the whole storage, takes the phone a while.
const FILES_WAIT: Duration = Duration::from_secs(60);

fn limit(args: &Fields, usual: i64) -> Value {
    args.get("limit").cloned().unwrap_or_else(|| usual.into())
}

/// "Mum (+44…)", or whichever there is.
fn who(name: &str, number: &str) -> String {
    if name.is_empty() { number.to_owned() } else { format!("{name} ({number})") }
}

fn lines(items: Vec<&Fields>, line: impl Fn(&Fields) -> String) -> String {
    items.into_iter().map(line).collect::<Vec<_>>().join("\n")
}

fn entry_line(entry: &Fields) -> String {
    let path = entry.said("path");
    if entry.is("dir") {
        return format!("{path}/");
    }
    format!("{path} · {} · {}", bytes(entry.count("size")), when(entry.count("modified")))
}

/// call's answer, from `call.dial`'s reply: `placed` once the call started (or not), `sim` the SIM it went from. A phone
/// from before them replies with neither, so it can only be said that it was asked.
fn call_result(number: &str, asked: &str, reply: &Fields) -> Done<String> {
    let from = reply.fields("sim").map_or_else(String::new, |sim| {
        let slot = format!("SIM {}", number_text(sim.count("slot")));
        match sim.said("label") {
            label if label.is_empty() || label == slot => format!(" from {slot}"),
            label => format!(" from {slot} ({label})"),
        }
    });
    match reply.flag("placed") {
        Some(true) => Ok(format!("Calling {number}{from}: the call has started.")),
        Some(false) => fail(format!(
            "Asked the phone to call {number}{from}, but no call started within 4 s. Read the screen: it may be asking something, such as which SIM to use."
        )),
        None if !asked.is_empty() && !reply.get("sims").is_some_and(Value::is_array) => Ok(format!(
            "Asked the phone to call {number}. CalmOS on the phone is too old to pick a SIM, so it may be asking which one on screen: read the screen."
        )),
        None => Ok(format!("Asked the phone to call {number}{from}. It can't say whether the call started: read the screen to check.")),
    }
}

impl Turn<'_> {
    // Texts.

    pub async fn text_threads(&self, args: &Fields) -> Done<String> {
        let data = self.request("sms.threads", json!({"limit": limit(args, 30)})).await?;
        let threads = data.items("threads");
        if threads.is_empty() {
            return Ok("No text conversations.".into());
        }
        let now = self.now();
        Ok(lines(threads, |thread| {
            format!(
                "thread_id={} · {} · {}{}\n  {}",
                thread.said("threadId"),
                who(&thread.said("name"), &thread.said("address")),
                ago(thread.count("time"), now),
                if thread.is("unread") { " · unread" } else { "" },
                quoted(&short(&thread.said("snippet"), 200))
            )
        }))
    }

    pub async fn text_thread(&self, args: &Fields) -> Done<String> {
        let data = self.request("sms.messages", json!({"threadId": args.said("thread_id"), "limit": limit(args, 30)})).await?;
        let mut messages = data.items("messages");
        if messages.is_empty() {
            return Ok("No messages in that conversation.".into());
        }
        messages.sort_by(|a, b| a.count("time").total_cmp(&b.count("time")));
        Ok(lines(messages, |message| {
            let who = if message.is("out") { "Me".into() } else { message.said("name") };
            let who = if who.is_empty() { message.said("address") } else { who };
            let parts = message.items("parts").len();
            let parts = if parts == 0 { String::new() } else { format!(" [{parts} attachment{}]", plural(parts)) };
            format!("{} {who}: {}{parts}", when(message.count("time")), message.said("body"))
        }))
    }

    pub async fn send_text(&self, to: &str, body: &str) -> Done<String> {
        self.check_secret(body)?;
        self.count_send().await?;
        self.request("sms.send", json!({"address": to, "body": body})).await?;
        Ok(format!("Text sent to {to}."))
    }

    // Calls and contacts.

    pub async fn call(&self, args: &Fields) -> Done<String> {
        let number = args.text("number").unwrap_or_default();
        let sim = trim(args.text("sim").unwrap_or_default());
        let mut params = json!({"number": number});
        if !sim.is_empty() {
            params["sim"] = sim.into();
        }
        call_result(number, sim, &self.request("call.dial", params).await?)
    }

    pub async fn call_log(&self, args: &Fields) -> Done<String> {
        let data = self.request("calllog.list", json!({"limit": limit(args, 30)})).await?;
        let calls = data.items("calls");
        if calls.is_empty() {
            return Ok("No calls.".into());
        }
        Ok(lines(calls, |call| {
            let kind = call.said("type");
            let who = if call.is("hidden") { "private number".into() } else { who(&call.said("name"), &call.said("number")) };
            let length = match round(call.count("duration") / 1000.0) {
                0 => String::new(),
                secs @ ..60 => format!(" · {secs} s"),
                secs => format!(" · {} min {} s", secs / 60, secs % 60),
            };
            format!(
                "{} · {who} · {}{length}{}",
                if kind.is_empty() { "call" } else { &kind },
                when(call.count("time")),
                if call.is("video") { " · video" } else { "" }
            )
        }))
    }

    pub async fn contacts(&self, query: &str) -> Done<String> {
        let data = self.request("contacts.search", json!({"q": query})).await?;
        let contacts = data.items("contacts");
        if contacts.is_empty() {
            return Ok(format!("No contact matches \"{query}\"."));
        }
        Ok(lines(contacts, |contact| {
            let numbers = contact.get("numbers").and_then(Value::as_array).into_iter().flatten();
            format!("{}: {}", contact.said("name"), numbers.filter_map(Value::as_str).collect::<Vec<_>>().join(", "))
        }))
    }

    // Files and photos.

    pub async fn list_files(&self, path: &str) -> Done<String> {
        if path.is_empty() {
            let data = self.request("files.roots", json!({})).await?;
            let roots = data.items("roots");
            if roots.is_empty() {
                return Ok("No storage found.".into());
            }
            return Ok(lines(roots, |root| {
                let (free, total) = (bytes(root.count("free")), bytes(root.count("total")));
                format!("{} · {} · {free} free of {total}", root.said("path"), root.said("name"))
            }));
        }
        let data = self.request_for("files.list", fields(json!({"path": path})), FILES_WAIT).await?;
        let entries = data.items("entries");
        let shown = data.said("path");
        let head = format!("{}: {} item{}", if shown.is_empty() { path } else { &shown }, entries.len(), plural(entries.len()));
        Ok(std::iter::once(head).chain(entries.into_iter().map(entry_line)).collect::<Vec<_>>().join("\n"))
    }

    pub async fn search_files(&self, args: &Fields) -> Done<String> {
        let query = args.text("query").unwrap_or_default();
        let data = self.request_for("files.search", fields(json!({"q": query, "limit": limit(args, 50)})), FILES_WAIT).await?;
        let entries = data.items("entries");
        if entries.is_empty() {
            return Ok(format!("No file matches \"{query}\"."));
        }
        let more = if data.is("truncated") { "\n(more match; search with more of the name)" } else { "" };
        Ok(lines(entries, entry_line) + more)
    }

    pub async fn recent_photos(&self, args: &Fields) -> Done<String> {
        let data = self.request("photos.recent", json!({"limit": limit(args, 20)})).await?;
        let photos = data.items("photos");
        if photos.is_empty() {
            return Ok("No photos.".into());
        }
        Ok(lines(photos, |photo| {
            let video = match photo.said("kind").as_str() {
                "video" => format!(" · video {} s", round(photo.count("duration") / 1000.0)),
                _ => String::new(),
            };
            format!(
                "photo_id={} · {} · {} · {}×{} · {}{video}",
                photo.said("id"),
                photo.said("name"),
                when(photo.count("time")),
                number_text(photo.count("width")),
                number_text(photo.count("height")),
                bytes(photo.count("size"))
            )
        }))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_call_is_said_to_have_started_only_when_the_phone_says_so() {
        let sim = json!({"slot": 2, "label": "Work"});
        for (asked, reply, said) in [
            ("", json!({"placed": true}), "Calling 123: the call has started."),
            ("2", json!({"placed": true, "sim": sim}), "Calling 123 from SIM 2 (Work): the call has started."),
            ("1", json!({"placed": true, "sim": {"slot": 1, "label": "SIM 1"}}), "Calling 123 from SIM 1: the call has started."),
            (
                "2",
                json!({}),
                "Asked the phone to call 123. CalmOS on the phone is too old to pick a SIM, so it may be asking which one on screen: read the screen.",
            ),
            ("", json!({}), "Asked the phone to call 123. It can't say whether the call started: read the screen to check."),
        ] {
            assert_eq!(call_result("123", asked, &fields(reply)).as_deref(), Ok(said));
        }
        let error = call_result("123", "", &fields(json!({"placed": false}))).unwrap_err();
        assert!(error.message.contains("no call started within 4 s"), "{}", error.message);
    }
}
