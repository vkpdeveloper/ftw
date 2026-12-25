//! "Send to phone" from file managers and the browser: reading the command line, quoting for each
//! file manager's menu file, the browser extension's message, and the queue that waits for a phone.

use std::path::PathBuf;

use calm_types::Millis;
use serde_json::Value;

/// File managers start CalmOS with this, then the chosen files.
pub const SEND_FLAG: &str = "--send-to-phone";

/// The longest text or link the browser extension may send, in UTF-16 units as the extension counts.
pub const MAX_SEND_TEXT: usize = 100_000;

/// The paths after [`SEND_FLAG`], or `None` when it is not there. A desktop may add switches of its own
/// among them, so anything starting with `--` is dropped.
pub fn send_args<S: AsRef<str>>(args: &[S]) -> Option<Vec<&str>> {
    let mut args = args.iter().map(AsRef::as_ref);
    args.find(|arg| *arg == SEND_FLAG)?;
    Some(args.filter(|arg| !arg.is_empty() && !arg.starts_with("--")).collect())
}

/// One word for /bin/sh: single quotes, with each ' closed, escaped and reopened.
pub fn sh_quote(word: &str) -> String {
    format!("'{}'", word.replace('\'', r"'\''"))
}

/// One argument of a desktop entry's `Exec=` (KDE service menus), as written in the file: double quotes
/// with " ` $ \ escaped, then the file's own string escaping doubles every backslash, and % becomes %%.
fn desktop_exec_arg(word: &str) -> String {
    let mut quoted = String::from('"');
    for c in word.chars() {
        match c {
            '"' | '`' | '$' => quoted.extend([r"\\", c.encode_utf8(&mut [0; 4])]),
            '\\' => quoted.push_str(r"\\\\"),
            '%' => quoted.push_str("%%"),
            c => quoted.push(c),
        }
    }
    quoted + "\""
}

/// A Nemo action's `Exec=` runs through a shell-like split after GKeyFile unescapes backslashes.
fn nemo_exec_arg(word: &str) -> String {
    sh_quote(word).replace('\\', r"\\")
}

fn command_line(command: &[&str], quote: fn(&str) -> String) -> String {
    command.iter().map(|word| quote(word)).collect::<Vec<_>>().join(" ")
}

/// Nautilus runs this with the selected files; it hands them to CalmOS. `command` starts CalmOS.
pub fn nautilus_script(command: &[&str]) -> String {
    format!("#!/bin/sh\nexec {} {SEND_FLAG} \"$@\"\n", command_line(command, sh_quote))
}

/// Dolphin and other KDE file managers: ~/.local/share/kio/servicemenus.
pub fn kde_service_menu(command: &[&str]) -> String {
    format!(
        "[Desktop Entry]\nType=Service\nMimeType=all/allfiles;\nActions=send\nX-KDE-ServiceTypes=KonqPopupMenu/Plugin\n\n\
         [Desktop Action send]\nName=Send to phone\nIcon=phone\nExec={} {SEND_FLAG} %F\n",
        command_line(command, desktop_exec_arg)
    )
}

/// Nemo (Cinnamon): ~/.local/share/nemo/actions.
pub fn nemo_action(command: &[&str]) -> String {
    format!(
        "[Nemo Action]\nName=Send to phone\nComment=Send to your phone with CalmOS\nExec={} {SEND_FLAG} %F\n\
         Quote=double\nSelection=notnone\nExtensions=nodirs;\nIcon-Name=phone\n",
        command_line(command, nemo_exec_arg)
    )
}

/// Something to send to the phone.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Outgoing {
    File(PathBuf),
    Link(String),
    Text(String),
}

/// `{ "type": "send", "kind", "value" }` from the browser extension, or `None` for anything else (its
/// pings).
pub fn parse_send_message(text: &str) -> Option<Outgoing> {
    let units = |text: &str| text.encode_utf16().count();
    // Refused before it is read.
    if units(text) > MAX_SEND_TEXT + 1000 {
        return None;
    }
    let message: Value = serde_json::from_str(text).ok()?;
    let field = |name: &str| message.get(name).and_then(Value::as_str);
    let value = field("value").filter(|value| !value.trim().is_empty() && units(value) <= MAX_SEND_TEXT)?;
    match (field("type")?, field("kind")?) {
        ("send", "link") => Some(Outgoing::Link(value.into())),
        ("send", "text") => Some(Outgoing::Text(value.into())),
        _ => None,
    }
}

/// Whether the text is one web link and nothing else.
pub fn is_web_link(text: &str) -> bool {
    let text = text.trim();
    let scheme =
        |scheme: &str| text.get(..scheme.len()).is_some_and(|start| start.eq_ignore_ascii_case(scheme)) && text.len() > scheme.len();
    (scheme("http://") || scheme("https://")) && !text.contains(char::is_whitespace)
}

/// Files opened one by one in quick succession go out as one batch.
const GATHER_MS: Millis = 300;
/// How long things wait for a phone.
const WAIT_MS: Millis = 20_000;

/// Things to send, held until a phone that can take them is connected.
///
/// ```text
/// box.add(items, now)              then wake at box.due()
/// box.ready(now)       -> items    try to send them; what can't go yet goes to box.put_back
/// box.give_up(now)     -> items    still waiting when the wait ran out
/// ```
#[derive(Clone, Debug, Default)]
pub struct SendQueue {
    waiting: Vec<Outgoing>,
    /// More files may still be coming until then.
    gathering: Option<Millis>,
    gives_up: Option<Millis>,
}

impl SendQueue {
    pub fn add(&mut self, items: impl IntoIterator<Item = Outgoing>, now: Millis) {
        let had = self.waiting.len();
        self.waiting.extend(items);
        if self.waiting.len() > had {
            self.gathering = Some(now + GATHER_MS);
            self.gives_up.get_or_insert(now + WAIT_MS);
        }
    }

    /// When to call [`Self::ready`] and [`Self::give_up`] again.
    pub fn due(&self) -> Option<Millis> {
        self.gathering.into_iter().chain(self.gives_up).min()
    }

    /// What to try now: empty while files are still gathering. Call it when due and whenever a phone
    /// connects.
    pub fn ready(&mut self, now: Millis) -> Vec<Outgoing> {
        // The wait running out ends the gathering too, for one last try.
        let gathering = self.gathering.is_some_and(|until| now < until) && self.gives_up.is_none_or(|until| now < until);
        if gathering {
            return Vec::new();
        }
        self.gathering = None;
        std::mem::take(&mut self.waiting)
    }

    /// What a try could not send, ahead of anything added meanwhile. Call it after every try, also with
    /// nothing left, which ends the wait.
    pub fn put_back(&mut self, mut left: Vec<Outgoing>) {
        left.append(&mut self.waiting);
        self.waiting = left;
        if self.waiting.is_empty() {
            self.gives_up = None;
        }
    }

    /// What is still here when the wait runs out.
    pub fn give_up(&mut self, now: Millis) -> Vec<Outgoing> {
        if self.gives_up.is_none_or(|until| now < until) {
            return Vec::new();
        }
        (self.gathering, self.gives_up) = (None, None);
        std::mem::take(&mut self.waiting)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn the_paths_after_the_flag_without_a_desktops_own_switches() {
        assert_eq!(send_args(&["/opt/CalmOS/calmos", "--hidden"]), None);
        assert_eq!(send_args(&["calmos", SEND_FLAG]), Some(vec![]));
        let args = ["calmos", SEND_FLAG, "--started-by=menu", "/home/a/report.pdf", "", "/home/a/photo 1.jpg"];
        assert_eq!(send_args(&args), Some(vec!["/home/a/report.pdf", "/home/a/photo 1.jpg"]));
    }

    #[test]
    fn menu_files_quote_the_command_for_each_file_manager() {
        assert_eq!(sh_quote("$HOME `x` it's"), r"'$HOME `x` it'\''s'");
        assert_eq!(nautilus_script(&["/usr/bin/run it", "/src"]), format!("#!/bin/sh\nexec '/usr/bin/run it' '/src' {SEND_FLAG} \"$@\"\n"));
        // " ` $ are escaped once; a backslash takes four in the file; % doubles.
        for (word, arg) in [
            ("/home/a/My Apps/CalmOS", r#""/home/a/My Apps/CalmOS""#),
            (r#"a"b`c$d"#, r#""a\\"b\\`c\\$d""#),
            (r"a\b", r#""a\\\\b""#),
            ("100%", r#""100%%""#),
        ] {
            assert_eq!(desktop_exec_arg(word), arg);
        }
        assert_eq!(nemo_exec_arg("/a/it's"), r"'/a/it'\\''s'");
        assert!(kde_service_menu(&["/opt/calmos"]).ends_with(&format!("\nIcon=phone\nExec=\"/opt/calmos\" {SEND_FLAG} %F\n")));
        assert!(nemo_action(&["/opt/calmos"]).contains(&format!("\nExec='/opt/calmos' {SEND_FLAG} %F\nQuote=double\nSelection=notnone\n")));
    }

    #[test]
    fn the_browser_extension_sends_links_and_text_only() {
        let parse = |message: Value| parse_send_message(&message.to_string());
        let send = |kind: &str, value: Value| parse(json!({ "type": "send", "kind": kind, "value": value }));
        assert_eq!(send("link", json!("https://example.com/a")), Some(Outgoing::Link("https://example.com/a".into())));
        assert_eq!(send("text", json!("hello")), Some(Outgoing::Text("hello".into())));
        assert!(send("text", json!("é".repeat(MAX_SEND_TEXT))).is_some());
        assert_eq!(send("text", json!("x".repeat(MAX_SEND_TEXT + 1))), None);
        for refused in [
            send("file", json!("/etc/passwd")),
            send("text", json!(42)),
            send("text", json!("  ")),
            parse(json!({ "type": "state" })),
            parse_send_message("ping"),
        ] {
            assert_eq!(refused, None);
        }
        assert!(
            is_web_link(" HTTPS://x.com/a ") && !is_web_link("https://x.com and more") && !is_web_link("https://") && !is_web_link("x.com")
        );
    }

    fn files(names: &[&str]) -> Vec<Outgoing> {
        names.iter().map(|name| Outgoing::File(name.into())).collect()
    }

    #[test]
    fn files_opened_close_together_go_out_as_one_batch() {
        let mut queue = SendQueue::default();
        queue.add(files(&["/a"]), 0);
        queue.add(files(&["/b"]), 200);
        // A phone that connects meanwhile does not split them.
        assert!(queue.ready(400).is_empty());
        assert_eq!(queue.due(), Some(500));
        assert_eq!(queue.ready(500), files(&["/a", "/b"]));
        queue.put_back(vec![]);
        assert_eq!(queue.due(), None);
    }

    #[test]
    fn they_wait_for_a_phone_and_are_given_up_in_the_end() {
        let mut queue = SendQueue::default();
        queue.add(files(&["/a", "/b"]), 0);
        let tried = queue.ready(GATHER_MS);
        queue.put_back(tried);
        assert_eq!(queue.due(), Some(WAIT_MS));
        // The phone took one and left the other.
        assert_eq!(queue.ready(1000).len(), 2);
        queue.put_back(files(&["/b"]));
        // Added late: one last try with the rest, still gathering or not.
        queue.add(files(&["/c"]), WAIT_MS - 1);
        assert!(queue.give_up(WAIT_MS - 1).is_empty());
        let last = queue.ready(WAIT_MS);
        assert_eq!(last, files(&["/b", "/c"]));
        queue.put_back(last);
        assert_eq!(queue.give_up(WAIT_MS), files(&["/b", "/c"]));
        assert_eq!(queue.due(), None);
    }
}
