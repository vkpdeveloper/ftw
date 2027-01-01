//! The phone's shell and logcat: dev_shell, dev_logs and dev_reset.

use std::time::Duration;

use calm_logic::textmatch::utf16_prefix;
use calm_logic_host::sendto::sh_quote;
use serde_json::{Value, json};

use super::status::{Shell, is_true, text};
use super::switches::{USE_SWITCH, is_switch_command};
use super::{Answer, Session, fields, package_name};
use crate::apk::{has_word, last_line};
use crate::policy::{check_command, is_package};
use crate::port::ToolFail;
use crate::report::EventKind;

pub(super) const SHELL_LIMIT: Duration = Duration::from_secs(60);
/// How much of a command's output dev_shell shows.
const SHOWN_CHARS: usize = 60_000;
/// How many crash-buffer lines are looked through for one app's crashes.
const CRASH_SCAN: i64 = 2_000;

/// What a run without the cable or lane leaves out: a note for the report, never a question for the person.
pub(super) const NO_LOGCAT: &str =
    "No USB cable or debugging lane in this run, so the report has no logcat; the phone still watched for crashes and freezes.";

fn no_lane(phone: &str) -> ToolFail {
    ToolFail::new(format!(
        "This needs the USB cable or Dev Mode's debugging lane on {phone}, and neither is in this session. Carry on without it: \
         dev_install, test runs and crash watching all work, and dev_finish's summary can say what wasn't covered. To restart the app, go \
         home, open recents and swipe it away, then open it again."
    ))
}

/// A command's output on the phone.
pub(super) struct ShellOut {
    out: String,
    code: Option<i64>,
    /// The lane kept only the start of it.
    cut: bool,
}

impl ShellOut {
    fn failed(&self) -> bool {
        self.code.is_some_and(|code| code != 0)
    }

    fn crash_log_failure(&self) -> String {
        let (code, said) = (self.code.unwrap_or_default(), self.out.trim());
        let said = if said.is_empty() { ".".to_owned() } else { format!(": {said}") };
        format!("Couldn't read the crash log (exit {code}){said}")
    }
}

/// The app an uninstall command removes.
fn uninstalled<'a>(argv: &[&'a str]) -> Option<&'a str> {
    let (["pm", "uninstall", rest @ ..] | ["cmd", "package", "uninstall", rest @ ..]) = argv else { return None };
    rest.iter().copied().rfind(|word| is_package(word))
}

fn last_lines(text: &str, count: i64) -> String {
    let lines: Vec<_> = text.split('\n').collect();
    lines[lines.len().saturating_sub(count as usize)..].join("\n")
}

impl Session<'_> {
    /// Whether anything runs shell commands now: the cable, or the phone's own lane. A paired lane connects when a
    /// command needs it, so it counts too.
    pub(super) async fn has_shell(&self) -> bool {
        self.ctx.phone.cable().is_some() || self.status().await.is_ok_and(|st| matches!(st.shell, Shell::Connected | Shell::Paired))
    }

    /// One allowed command, over the cable or the phone's debugging lane.
    async fn shell(&self, argv: &[&str]) -> Result<ShellOut, ToolFail> {
        let Some(cable) = self.ctx.phone.cable() else {
            let reply = self.ctx.turn.agent("dev.shell", fields(json!({ "argv": argv }))).await?;
            let code = reply.get("code").and_then(Value::as_i64);
            return Ok(ShellOut { out: text(reply.get("out")), code, cut: is_true(reply.get("cut")) });
        };
        let status = self.adb_status.get_or_try_init(|| self.status()).await?;
        check_command(argv, &status.apps).map_err(ToolFail::new)?;
        // adb's own shell joins the words with spaces, so each goes in quotes.
        let args = ["-s".to_owned(), cable.serial, "shell".into()].into_iter().chain(argv.iter().map(|word| sh_quote(word)));
        let ran = self.host().adb(cable.bin, args.collect(), SHELL_LIMIT).await;
        let mut out = ran.stdout;
        if !ran.stderr.is_empty() {
            out = format!("{out}\n{}", ran.stderr);
        }
        out.truncate(out.trim_end().len());
        // The phone's lane forgets an app it uninstalls itself; over the cable it's told, so a later app with the same
        // name isn't a test app by inheritance. Older phones don't know dev.forget, which changes nothing.
        if let Some(pkg) = uninstalled(argv).filter(|_| ran.ok && has_word(&out, "Success")) {
            let _ = self.ctx.turn.agent("dev.forget", fields(json!({ "pkg": pkg }))).await;
        }
        Ok(ShellOut { out, code: Some(i64::from(!ran.ok)), cut: false })
    }

    /// logcat's crash buffer, kept to `pkg`'s crashes when it is given, or `pkg`'s own lines.
    pub(super) async fn logs(&self, pkg: &str, crash_only: bool, lines: i64) -> Answer {
        if crash_only {
            return self.crash_log(pkg, lines).await;
        }
        let count = lines.to_string();
        if pkg.is_empty() {
            return Ok(self.shell(&["logcat", "-d", "-v", "threadtime", "-t", &count]).await?.out);
        }
        let pids = self.shell(&["pidof", pkg]).await?.out;
        let pid = pids.split_whitespace().next().unwrap_or_default();
        if pid.is_empty() || !pid.bytes().all(|b| b.is_ascii_digit()) {
            return Ok(format!(
                "{pkg} isn't running, so it has no log lines of its own now. Its crashes are in the crash log (crash_only true)."
            ));
        }
        Ok(self.shell(&["logcat", "-d", "-v", "threadtime", "--pid", pid, "-t", &count]).await?.out)
    }

    /// The buffer keeps crashes from days back and from every process (init, system apps): only `pkg`'s are shown.
    async fn crash_log(&self, pkg: &str, lines: i64) -> Answer {
        let read = async |count: i64| self.shell(&["logcat", "-d", "-b", "crash", "-v", "threadtime", "-t", &count.to_string()]).await;
        if pkg.is_empty() {
            return Ok(read(lines).await?.out);
        }
        // The lane keeps only the start of long output, which is the oldest lines: a cut scan is read again shorter,
        // keeping what the first scan found when the shorter one finds nothing.
        let first = read(lines.max(CRASH_SCAN)).await?;
        if first.failed() {
            return Ok(first.crash_log_failure());
        }
        let mut mine = crashes_of(&first.out, pkg);
        if first.cut && lines < CRASH_SCAN {
            let again = read(lines).await?;
            if again.failed() {
                let why = again.crash_log_failure();
                let missing = "Its newest lines may be missing";
                return Ok(if mine.is_empty() {
                    format!("{why} {missing}.")
                } else {
                    format!("{}\n\n{why} {missing}, so a later crash may not be shown above.", last_lines(&mine, lines))
                });
            }
            let newer = crashes_of(&again.out, pkg);
            if !newer.is_empty() {
                mine = newer;
            }
        }
        if !mine.is_empty() {
            return Ok(last_lines(&mine, lines));
        }
        // Even when the retry came back whole: a crash between the two reads wasn't searched.
        if first.cut {
            return Ok(format!(
                "No crash of {pkg} in the parts of the crash log that came back; the log was too long to read whole, so part of it wasn't \
                 searched."
            ));
        }
        let all = first.out.trim();
        let only_title = all.trim_start_matches('-') == " beginning of crash";
        Ok(if all.is_empty() || only_title {
            String::new()
        } else {
            format!("No crash of {pkg} in the crash log. Crashes of other processes there were left out.")
        })
    }

    /// dev_logs. A crash log with no package is kept to the run's app, while a run is under way.
    pub(super) async fn read_logs(&self, pkg: &str, crash_only: bool, lines: i64) -> Answer {
        if !pkg.is_empty() {
            package_name(pkg)?;
        }
        if !self.has_shell().await {
            return Err(no_lane(&self.ctx.phone.name()));
        }
        let own = self.run().filter(|_| pkg.is_empty() && crash_only);
        let app = own.as_ref().map_or(pkg, |run| &run.about.pkg);
        let said = self.logs(app, crash_only, lines).await?;
        Ok(if !said.trim().is_empty() {
            said
        } else if !crash_only {
            "No log lines.".into()
        } else if app.is_empty() {
            "The crash log is empty.".into()
        } else {
            format!("No crash of {app} in the crash log.")
        })
    }

    /// dev_shell.
    pub(super) async fn run_shell(&self, argv: &[String]) -> Answer {
        if is_switch_command(argv) {
            return Err(ToolFail::new(USE_SWITCH));
        }
        if !self.has_shell().await {
            return Err(no_lane(&self.ctx.phone.name()));
        }
        let ShellOut { out, code, cut } = self.shell(&argv.iter().map(String::as_str).collect::<Vec<_>>()).await?;
        if let Some(run) = self.run() {
            run.note(self.now(), EventKind::Note, format!("shell: {}", utf16_prefix(&argv.join(" "), 300)));
        }
        let shown = utf16_prefix(&out, SHOWN_CHARS);
        let place =
            if shown.len() < out.len() { Some(format!("at {SHOWN_CHARS} characters")) } else { cut.then(|| "on the phone".to_owned()) };
        let end = place.map_or_else(String::new, |place| {
            format!("\n(Output was cut {place}; narrow the command, such as logcat -t, to see the rest.)")
        });
        let exit = code.filter(|code| *code != 0).map_or_else(String::new, |code| format!("Exit code {code}.\n"));
        let shown = if out.trim().is_empty() { "(no output)" } else { shown };
        Ok(format!("{exit}{shown}{end}"))
    }

    /// dev_reset: clears a test app's data, stops it, or uninstalls it.
    pub(super) async fn reset(&self, pkg: &str, what: &str) -> Answer {
        if !self.has_shell().await {
            return Err(no_lane(&self.ctx.phone.name()));
        }
        let (argv, done) = match what {
            "uninstall" => (["pm", "uninstall", pkg], format!("Uninstalled {pkg}.")),
            "stop" => (["am", "force-stop", pkg], format!("Stopped {pkg}.")),
            _ => (["pm", "clear", pkg], format!("Cleared {pkg}'s data: it starts as if just installed.")),
        };
        let ran = self.shell(&argv).await?;
        // am force-stop prints nothing when it works, so its exit code says.
        let ok = if what == "stop" { !ran.failed() } else { has_word(&ran.out.to_lowercase(), "success") };
        if ok {
            return Ok(done);
        }
        let why = Some(last_line(&ran.out)).filter(|why| !why.is_empty()).unwrap_or("no answer");
        Err(ToolFail::new(format!("{} didn't work: {why}.", argv.join(" "))))
    }
}

/// A logcat line printed with -v threadtime.
struct LogLine<'a> {
    pid: &'a str,
    level: &'a str,
    /// Its tag and message.
    rest: &'a str,
}

fn log_line(line: &str) -> Option<LogLine<'_>> {
    let digits = |text: &str| !text.is_empty() && text.bytes().all(|b| b.is_ascii_digit());
    let mut rest = line;
    let mut next = || {
        let (word, after) = rest.split_once(char::is_whitespace)?;
        rest = after.trim_start();
        Some(word)
    };
    let (date, time, pid, tid, level) = (next()?, next()?, next()?, next()?, next()?);
    let shape = |text: &str| text.bytes().map(|b| if b.is_ascii_digit() { '0' } else { b.into() }).collect::<String>();
    let is_time = time.split_once('.').is_some_and(|(clock, fraction)| shape(clock) == "00:00:00" && digits(fraction));
    let is_line = shape(date) == "00-00" && is_time && digits(pid) && digits(tid);
    (is_line && matches!(level, "V" | "D" | "I" | "W" | "E" | "F" | "A")).then_some(LogLine { pid, level, rest })
}

impl LogLine<'_> {
    /// Whether it is the first line of a crash, by its tag and the start of its message: a Java crash, a native one, or
    /// crash_dump's report of it. It starts a new entry even in the same pid; the same words later in a message don't.
    fn starts_crash(&self) -> bool {
        let Some((tag, message)) = self.rest.split_once(": ") else { return false };
        let ends_word = |rest: &str| !rest.starts_with(|c: char| c.is_ascii_alphanumeric() || c == '_');
        matches!(self.level, "E" | "F")
            && match tag.trim_end() {
                "AndroidRuntime" => message.strip_prefix("FATAL EXCEPTION").is_some_and(ends_word),
                "libc" => message.strip_prefix("Fatal signal ").is_some_and(|signal| signal.starts_with(|c: char| c.is_ascii_digit())),
                "DEBUG" => message.starts_with("*** ***"),
                _ => false,
            }
    }
}

/// The entries of `pkg`'s crashes in a crash buffer printed with -v threadtime. An entry is one crash's lines from one
/// process (the app itself, or crash_dump for a native crash), kept when one of its lines names the package. Lines from
/// other processes in between don't end it; a crash's first line does, so a later process reusing the pid is its own.
fn crashes_of(text: &str, pkg: &str) -> String {
    let mut entries: Vec<(&str, Vec<&str>)> = Vec::new();
    for line in text.split('\n') {
        let Some(read) = log_line(line) else { continue };
        match entries.iter_mut().rfind(|(pid, _)| *pid == read.pid) {
            Some((_, lines)) if !read.starts_crash() => lines.push(line),
            _ => entries.push((read.pid, vec![line])),
        }
    }
    // A match next to one of these is another package's name.
    let in_name = |c: char| c.is_ascii_alphanumeric() || c == '_' || c == '.';
    let names =
        |line: &&str| line.match_indices(pkg).any(|(at, _)| !line[..at].ends_with(in_name) && !line[at + pkg.len()..].starts_with(in_name));
    entries.into_iter().filter(|(_, lines)| lines.iter().any(names)).flat_map(|(_, lines)| lines).collect::<Vec<_>>().join("\n")
}

#[cfg(test)]
mod tests {
    use super::*;

    const APP: &str = "com.example.todo";

    #[test]
    fn a_crash_log_is_kept_to_the_apps_own_entries() {
        let buffer = "\
--------- beginning of crash
12-10 08:00:01.000     1     1 F libc    : Fatal signal 6 (SIGABRT) in tid 1 (init), pid 1 (init)
12-17 01:40:00.100  4321  4321 E AndroidRuntime: FATAL EXCEPTION: main
12-17 01:40:00.100  4321  4321 E AndroidRuntime: Process: com.example.todo, PID: 4321
12-17 01:40:00.100  4321  4321 E AndroidRuntime: java.lang.IllegalStateException: boom
12-17 01:41:00.100  5555  5555 E AndroidRuntime: Process: com.example.todo.helper, PID: 5555";
        let mine = crashes_of(buffer, APP);
        assert_eq!(mine, buffer.lines().skip(2).take(3).collect::<Vec<_>>().join("\n"));
        assert_eq!(crashes_of(buffer, "com.other.app"), "");

        // A later process that reuses the pid is another entry.
        let reused = format!(
            "{buffer}\n12-17 02:00:00.000  4321  4321 E AndroidRuntime: FATAL EXCEPTION: main\n\
             12-17 02:00:00.000  4321  4321 E AndroidRuntime: Process: com.other.app, PID: 4321"
        );
        assert_eq!(crashes_of(&reused, APP), mine);
    }

    #[test]
    fn crashes_in_a_row_are_apart_and_one_that_is_interrupted_stays_whole() {
        let twice = "\
12-17 03:00:00.000  7777  7777 E AndroidRuntime: FATAL EXCEPTION: main
12-17 03:00:00.000  7777  7777 E AndroidRuntime: Process: com.example.todo, PID: 7777
12-17 04:00:00.000  7777  7777 F libc    : Fatal signal 11 (SIGSEGV), code 1 in tid 7777 (other)
12-17 04:00:00.000  7777  7777 E AndroidRuntime: FATAL EXCEPTION: main
12-17 04:00:00.000  7777  7777 E AndroidRuntime: Process: com.other.app, PID: 7777";
        assert_eq!(crashes_of(twice, APP).lines().count(), 2);

        // The words inside a message start nothing.
        let split = "\
12-17 05:00:00.000  8888  8888 E AndroidRuntime: FATAL EXCEPTION: main
12-17 05:00:00.000  8888  8888 E AndroidRuntime: Process: com.example.todo, PID: 8888
12-17 05:00:00.000  9999  9999 F libc    : Fatal signal 6 (SIGABRT) in tid 9999 (other)
12-17 05:00:00.001  8888  8888 E AndroidRuntime: java.lang.IllegalStateException: FATAL EXCEPTION in worker
12-17 05:00:00.001  8888  8888 E AndroidRuntime: \tat com.example.todo.Main.run(Main.kt:9)";
        let kept = crashes_of(split, APP);
        assert_eq!(kept.lines().count(), 4);
        assert!(kept.contains("Main.kt:9") && !kept.contains("SIGABRT"));
    }

    #[test]
    fn an_uninstall_command_names_the_app_it_removes() {
        assert_eq!(uninstalled(&["cmd", "package", "uninstall", "-k", APP]), Some(APP));
        assert_eq!(uninstalled(&["pm", "uninstall", APP]), Some(APP));
        assert_eq!(uninstalled(&["pm", "clear", APP]), None);
    }
}
