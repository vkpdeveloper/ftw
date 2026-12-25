//! Dev Mode's shell commands: which ones an agent may run on the phone, over a cable or the phone's own debugging
//! lane. The same rules as the phone's DevShellPolicy.kt, which checks them again for its own lane.

/// Settings an agent may change for a test: animations and text size.
const SETTINGS_PUT: [&str; 4] = ["window_animation_scale", "transition_animation_scale", "animator_duration_scale", "font_scale"];

/// Test switches that are on or off (0 or 1), each in its own table.
const SETTINGS_SWITCHES: [(&str, &str); 3] =
    [("show_touches", "system"), ("pointer_location", "system"), ("always_finish_activities", "global")];

/// Display sizes a test switch may set, in dpi.
const DENSITY: std::ops::RangeInclusive<u32> = 72..=1000;

/// dumpsys services worth reading for a test; others (notifications, accounts) hold the person's own things.
const DUMPSYS: [&str; 13] = [
    "activity",
    "package",
    "meminfo",
    "gfxinfo",
    "window",
    "display",
    "cpuinfo",
    "batterystats",
    "procstats",
    "jobscheduler",
    "alarm",
    "battery",
    "input",
];

/// dumpsys arguments that change state rather than read it.
const DUMPSYS_ACTIONS: [&str; 15] = [
    "set",
    "unplug",
    "reset",
    "--reset",
    "enable",
    "disable",
    "--enable",
    "--disable",
    "--write",
    "write",
    "run",
    "clear",
    "--clear",
    "suspend",
    "--settle",
];

const RUN_AS: [&str; 4] = ["ls", "cat", "du", "stat"];

const LOGCAT_WORDS: [&str; 18] = [
    "-d",
    "-b",
    "-v",
    "-t",
    "-T",
    "-e",
    "--pid",
    "--uid",
    "-s",
    "crash",
    "main",
    "system",
    "events",
    "all",
    "brief",
    "threadtime",
    "time",
    "long",
];

/// monkey options that read packages or input from a file or a port, past the -p check.
const MONKEY_FILES: [&str; 6] =
    ["--pkg-whitelist-file", "--pkg-blacklist-file", "--pkg-allowlist-file", "--pkg-blocklist-file", "-f", "--port"];

/// Options a command takes, by how many values each has.
struct Options {
    none: &'static [&'static str],
    one: &'static [&'static str],
    two: &'static [&'static str],
}

/// Options of am's intent commands. Anything else, including a trailing intent URI, is refused.
const INTENT_FLAGS: Options = Options {
    none: &[
        "-W",
        "-S",
        "-D",
        "--activity-clear-task",
        "--activity-new-task",
        "--activity-clear-top",
        "--activity-single-top",
        "--activity-no-history",
        "--activity-reorder-to-front",
        "--receiver-foreground",
        "--include-stopped-packages",
    ],
    one: &["-n", "-p", "-a", "-d", "-t", "-c", "-f", "--user", "--esn", "--display"],
    two: &["-e", "--es", "--ei", "--ez", "--el", "--ef", "--eu", "--ecn"],
};
const USER: Options = Options { none: &[], one: &["--user"], two: &[] };
const PM: Options = Options { none: &["-k"], one: &["--user"], two: &[] };
const DEBUG_APP: Options = Options { none: &["-w", "--persistent"], one: &[], two: &[] };
const INSTRUMENT: Options = Options {
    none: &["-r", "-w", "--no-window-animation", "--no-hidden-api-checks", "--no-isolated-storage"],
    one: &["--user"],
    two: &["-e"],
};
const LOCALES: Options = Options { none: &[], one: &["--user", "--locales"], two: &[] };

/// `Err` says why not, worded for the agent.
pub type Verdict = Result<(), String>;

fn no(why: impl Into<String>) -> Verdict {
    Err(why.into())
}

fn yes_or(ok: bool, why: impl FnOnce() -> String) -> Verdict {
    if ok { Ok(()) } else { Err(why()) }
}

/// A package name, as Android writes one.
pub fn is_package(name: &str) -> bool {
    let word = |part: &str| !part.is_empty() && part.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'_');
    name.starts_with(|c: char| c.is_ascii_alphabetic()) && name.contains('.') && name.split('.').all(word)
}

/// Whether `argv` may run. `tests` are the packages Dev Mode tests (installed through it or added in Labs); a command
/// that acts on an app must name one of them.
pub fn check_command<S: AsRef<str>>(argv: &[S], tests: &[String]) -> Verdict {
    let argv: Vec<&str> = argv.iter().map(AsRef::as_ref).collect();
    let Some((&command, rest)) = argv.split_first() else { return no("Give the command as a list of words.") };
    if argv.iter().any(|word| word.encode_utf16().count() > 2000 || word.contains('\0')) {
        return no("Give the command as a list of words.");
    }
    let tests = Tests(tests);
    match command {
        "getprop" => Ok(()),
        "pidof" => {
            if rest.len() == 1 {
                tests.check(rest.first().copied())
            } else {
                tests.refuse(rest.first().copied())
            }
        }
        "pm" => check_pm(rest, tests),
        "am" => check_am(rest, tests),
        "cmd" => check_cmd(rest, tests),
        "dumpsys" => check_dumpsys(rest),
        "settings" => check_settings(rest),
        "wm" => check_wm(rest),
        "setprop" => {
            yes_or(matches!(rest, ["debug.layout", "true" | "false"]), || "Only setprop debug.layout true or false is allowed.".into())
        }
        "logcat" => {
            if !rest.contains(&"-d") {
                return no("logcat needs -d, so it prints what is there and stops.");
            }
            yes_or(rest.iter().all(|word| is_logcat_word(word)), || "That logcat option isn't allowed.".into())
        }
        "run-as" => {
            tests.check(rest.first().copied())?;
            yes_or(rest.get(1).is_some_and(|tool| RUN_AS.contains(tool)), || format!("run-as can run {}.", RUN_AS.join(", ")))
        }
        "monkey" => {
            if rest.iter().any(|word| MONKEY_FILES.contains(word)) {
                return no("monkey's package list files, script files and --port aren't allowed; name test apps with -p.");
            }
            let targets: Vec<_> =
                rest.iter().enumerate().filter(|(_, word)| **word == "-p").map(|(i, _)| rest.get(i + 1).copied()).collect();
            if targets.is_empty() {
                return tests.refuse(None);
            }
            targets.into_iter().try_for_each(|target| tests.check(target))
        }
        _ => no(format!(
            "{command} isn't allowed. These are: pm, am, cmd, dumpsys, settings, wm, logcat, getprop, setprop, pidof, run-as, monkey. \
             To tap, type or press keys, use the agent's own tools, which leave protected screens to the person."
        )),
    }
}

#[derive(Clone, Copy)]
struct Tests<'a>(&'a [String]);

impl Tests<'_> {
    /// `app` is a test app: "pkg" or "pkg/.Activity".
    fn check(self, app: Option<&str>) -> Verdict {
        let pkg = app.and_then(|app| app.split('/').next()).unwrap_or_default();
        if !pkg.is_empty() && self.0.iter().any(|test| test == pkg) { Ok(()) } else { self.refuse(app) }
    }

    fn refuse(self, app: Option<&str>) -> Verdict {
        no(format!(
            "{} isn't one of Dev Mode's test apps. Install it with dev_install first, or ask the person to add it in \
             Settings > Labs > Dev Mode.",
            app.unwrap_or("That app")
        ))
    }
}

fn is_logcat_word(word: &str) -> bool {
    let is_filter = || {
        word.rsplit_once(':').is_some_and(|(tag, level)| {
            let plain = !tag.is_empty() && tag.bytes().all(|b| b.is_ascii_alphanumeric() || b"_.$-".contains(&b));
            matches!(level, "V" | "D" | "I" | "W" | "E" | "F" | "S") && (tag == "*" || plain)
        })
    };
    LOGCAT_WORDS.contains(&word) || is_digits(word) || is_filter()
}

fn is_digits(text: &str) -> bool {
    !text.is_empty() && text.bytes().all(|b| b.is_ascii_digit())
}

/// Digits, with or without a fraction.
fn is_decimal(text: &str) -> bool {
    let (whole, fraction) = text.split_once('.').map_or((text, None), |(whole, fraction)| (whole, Some(fraction)));
    is_digits(whole) && fraction.is_none_or(is_digits)
}

/// A list of BCP-47 language tags, such as "hi" or "en-US,fr".
fn are_locales(text: &str) -> bool {
    text.split(',').all(|tag| {
        let mut parts = tag.split('-');
        parts.next().is_some_and(|language| (2..=8).contains(&language.len()) && language.bytes().all(|b| b.is_ascii_alphabetic()))
            && parts.all(|part| (1..=8).contains(&part.len()) && part.bytes().all(|b| b.is_ascii_alphanumeric()))
    })
}

fn check_cmd(rest: &[&str], tests: Tests) -> Verdict {
    match rest {
        ["package", args @ ..] => check_pm(args, tests),
        ["activity", args @ ..] => check_am(args, tests),
        ["uimode", "night"] | ["uimode", "night", "yes" | "no" | "auto", ..] => Ok(()),
        ["appops", "get" | "set" | "reset", args @ ..] => tests.check(args.first().copied()),
        ["locale", "set-app-locales", args @ ..] => check_locales(args, tests),
        _ => no(format!(
            "cmd {} isn't allowed. Use cmd package, cmd activity, cmd appops, cmd uimode night or cmd locale set-app-locales.",
            rest.first().unwrap_or(&"")
        )),
    }
}

fn check_dumpsys(rest: &[&str]) -> Verdict {
    let service = rest.first().copied().unwrap_or_default();
    if !DUMPSYS.contains(&service) {
        return no(format!("dumpsys {service} isn't allowed. These are: {}.", DUMPSYS.join(", ")));
    }
    // Read only: battery's set/unplug/reset and batterystats --reset change the phone, not a test app.
    if service == "battery" && rest.len() > 1 {
        return no("dumpsys battery reads the battery; it takes nothing more.");
    }
    match rest[1..].iter().find(|word| DUMPSYS_ACTIONS.contains(word)) {
        Some(action) => no(format!("dumpsys {service} {action} changes the phone; only reading is allowed.")),
        None => Ok(()),
    }
}

fn check_settings(rest: &[&str]) -> Verdict {
    if !matches!(rest.get(1), Some(&("global" | "system" | "secure"))) {
        return no("settings needs global, system or secure.");
    }
    let ok = match rest {
        ["get", _, key] => !key.is_empty(),
        ["put", table, key, value] => {
            (SETTINGS_PUT.contains(key) && is_decimal(value))
                || (SETTINGS_SWITCHES.contains(&(*key, *table)) && matches!(*value, "0" | "1"))
        }
        _ => false,
    };
    yes_or(ok, || {
        let switches: Vec<_> = SETTINGS_SWITCHES.iter().map(|(key, table)| format!("{table} {key}")).collect();
        format!("Only settings get, settings put for {}, and 0 or 1 for {}, are allowed.", SETTINGS_PUT.join(", "), switches.join(", "))
    })
}

fn check_wm(rest: &[&str]) -> Verdict {
    let ok = match rest {
        ["size" | "density"] | ["density", "reset"] => true,
        ["density", dpi] => dpi.len() <= 4 && is_digits(dpi) && dpi.parse().is_ok_and(|dpi| DENSITY.contains(&dpi)),
        _ => false,
    };
    yes_or(ok, || format!("Only wm size and wm density to read them, and wm density {} to {} or reset.", DENSITY.start(), DENSITY.end()))
}

struct Parsed<'a> {
    /// Each option that takes values, with its first.
    values: Vec<(&'a str, &'a str)>,
    words: Vec<&'a str>,
}

/// An argument list split into its options and its other words; `None` when it has an option `options` lacks.
fn parse_options<'a>(args: &[&'a str], options: &Options) -> Option<Parsed<'a>> {
    let mut parsed = Parsed { values: Vec::new(), words: Vec::new() };
    let mut args = args.iter().copied();
    while let Some(arg) = args.next() {
        if options.none.contains(&arg) {
            continue;
        }
        if options.one.contains(&arg) {
            parsed.values.push((arg, args.next()?));
        } else if options.two.contains(&arg) {
            parsed.values.push((arg, args.next()?));
            args.next()?;
        } else if arg.starts_with('-') {
            return None;
        } else {
            parsed.words.push(arg);
        }
    }
    Some(parsed)
}

/// One test app after the options, and only the words after it that `extra` allows.
fn one_app(args: &[&str], options: &Options, tests: Tests, extra: impl Fn(&[&str]) -> bool) -> Verdict {
    let Some(parsed) = parse_options(args, options) else { return no("That option isn't allowed here.") };
    tests.check(parsed.words.first().copied())?;
    yes_or(extra(&parsed.words[1..]), || "Name one test app, and nothing else.".into())
}

/// One test app, optionally --user and --locales (none puts back the phone's language).
fn check_locales(args: &[&str], tests: Tests) -> Verdict {
    tests.check(args.first().copied())?;
    let Some(Parsed { values, words }) = parse_options(&args[1..], &LOCALES) else {
        return no("cmd locale set-app-locales takes --user and --locales only.");
    };
    if !words.is_empty() {
        return no("Name one test app, and nothing else.");
    }
    if values.iter().enumerate().any(|(i, (flag, _))| values[..i].iter().any(|(before, _)| before == flag)) {
        return no("Give --user and --locales once each.");
    }
    if values.iter().any(|(flag, value)| *flag == "--user" && !(is_digits(value) && value.len() <= 6)) {
        return no("--user takes a number.");
    }
    if values.iter().any(|(flag, value)| *flag == "--locales" && !are_locales(value)) {
        return no("--locales takes language tags, such as hi or en-US,fr.");
    }
    Ok(())
}

fn check_pm(args: &[&str], tests: Tests) -> Verdict {
    let verb = args.first().copied().unwrap_or_default();
    let rest = args.get(1..).unwrap_or_default();
    match verb {
        "list" | "path" | "dump" => Ok(()),
        "clear" | "uninstall" | "enable" | "disable-user" | "suspend" | "unsuspend" => one_app(rest, &PM, tests, |more| more.is_empty()),
        "grant" | "revoke" => one_app(rest, &USER, tests, |more| more.len() == 1),
        "reset-permissions" => no("reset-permissions resets every app; use pm revoke."),
        _ => no(format!(
            "pm {verb} isn't allowed. Use list, path, dump, clear, uninstall, grant, revoke, enable, disable-user, suspend or unsuspend."
        )),
    }
}

fn check_am(args: &[&str], tests: Tests) -> Verdict {
    let verb = args.first().copied().unwrap_or_default();
    let rest = args.get(1..).unwrap_or_default();
    match verb {
        "force-stop" | "kill" | "clear-debug-app" => one_app(rest, &USER, tests, |more| more.is_empty()),
        "set-inactive" => one_app(rest, &USER, tests, |more| matches!(more, [] | ["true" | "false"])),
        "set-debug-app" => one_app(rest, &DEBUG_APP, tests, |more| more.is_empty()),
        "instrument" => one_app(rest, &INSTRUMENT, tests, |more| more.is_empty()),
        "start" | "start-activity" | "startservice" | "start-service" | "start-foreground-service" | "broadcast" => {
            // Only intents aimed at test apps: every -n pkg/class and -p pkg, and no intent URI that could name another.
            let Some(parsed) = parse_options(rest, &INTENT_FLAGS) else {
                return no(
                    "That am option isn't allowed. Use -n, -p, -a, -d, -t, -c, -f, the extras (-e, --es, --ei, --ez, --el, --ef, --eu), \
                     --display, -W and -S.",
                );
            };
            if !parsed.words.is_empty() {
                return no(format!("am {verb} takes no intent URI; use -n, -p, -a and -d."));
            }
            let mut targets = parsed.values.iter().filter(|(flag, _)| matches!(*flag, "-n" | "-p")).peekable();
            if targets.peek().is_none() {
                return no(format!("am {verb} needs -n package/activity or -p package, naming a test app."));
            }
            targets.try_for_each(|(_, target)| tests.check(Some(target)))
        }
        // list and info read; move-task and remove act on the person's own tasks.
        "stack" => yes_or(matches!(rest.first(), Some(&("list" | "info"))), || {
            "am stack list and am stack info are the only stack commands allowed.".into()
        }),
        "get-current-user" => Ok(()),
        _ => no(format!("am {verb} isn't allowed. Use start, force-stop, kill, broadcast, instrument or set-debug-app.")),
    }
}

#[cfg(test)]
mod tests {
    use serde::Deserialize;

    use super::*;

    #[derive(Deserialize)]
    struct Vectors {
        tests: Vec<String>,
        allow: Vec<Vec<String>>,
        refuse: Vec<Vec<String>>,
    }

    #[test]
    fn the_cases_shared_with_the_phone_hold() {
        let file = concat!(env!("CARGO_MANIFEST_DIR"), "/../../../../docs/dev-policy-vectors.json");
        let vectors: Vectors = serde_json::from_slice(&std::fs::read(file).unwrap()).unwrap();
        assert!(!vectors.allow.is_empty() && !vectors.refuse.is_empty());
        for argv in &vectors.allow {
            assert_eq!(check_command(argv, &vectors.tests), Ok(()), "{argv:?}");
        }
        for argv in &vectors.refuse {
            assert!(check_command(argv, &vectors.tests).is_err(), "{argv:?}");
        }
    }

    #[test]
    fn allows_test_app_commands_and_reads_and_refuses_the_rest() {
        let tests = ["com.example.todo".to_owned()];
        let ok = |line: &str| check_command(&line.split_whitespace().collect::<Vec<_>>(), &tests).is_ok();
        for line in [
            "pm clear com.example.todo",
            "pm clear --user 0 com.example.todo",
            "cmd package grant com.example.todo android.permission.CAMERA",
            "am start -n com.example.todo/.MainActivity",
            "am broadcast -a x.Y -p com.example.todo",
            "am force-stop com.example.todo",
            "pm list packages",
            "settings put global animator_duration_scale 0",
            "settings get secure android_id",
            "logcat -d -b crash -t 100",
            "am stack list",
            "run-as com.example.todo ls files",
            "monkey -p com.example.todo -v 500",
            "cmd uimode night yes",
            "am instrument -w -r -e class com.example.todo.LoginTest com.example.todo/androidx.test.runner.AndroidJUnitRunner",
            "am start -W -a android.intent.action.VIEW -d https://example.com -n com.example.todo/.Main --es user test",
        ] {
            assert!(ok(line), "{line}");
        }
        for line in [
            "",
            "input tap 10 20",
            "am stack remove 12",
            "dumpsys battery set level 5",
            "dumpsys batterystats --reset",
            "monkey -p com.example.todo -f /sdcard/s.txt 1",
            "monkey -p com.example.todo --port 1080",
            "pm clear com.whatsapp",
            "pm uninstall com.vkpdeveloper.ftw",
            "am start -a android.intent.action.VIEW -d https://example.com",
            "settings put secure enabled_accessibility_services x",
            "logcat",
            "dumpsys notification",
            "rm -rf /sdcard",
            "sh -c reboot",
            "run-as com.example.todo sh",
            // A second app can't ride along on a test app's command.
            "am start -n com.example.todo/.Main -n com.android.settings/.Settings",
            "am start -n com.example.todo/.Main -p com.whatsapp",
            "am start -n com.example.todo/.Main intent:#Intent;component=com.android.settings/.Settings;end",
            "am start -n com.example.todo/.Main --selector -n com.whatsapp/.Main",
            "pm suspend com.example.todo com.whatsapp",
            "pm grant com.example.todo android.permission.CAMERA com.whatsapp",
            "am force-stop com.example.todo com.whatsapp",
            "am instrument -w com.example.todo/x.Runner com.whatsapp/x.Runner",
            "monkey -p com.example.todo -p com.whatsapp 100",
            "monkey -p com.example.todo --pkg-whitelist-file /sdcard/a.txt 100",
            "run-as com.example.todo find . -exec sh -c rm ;",
        ] {
            assert!(!ok(line), "{line}");
        }
    }
}
