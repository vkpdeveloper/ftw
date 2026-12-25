//! Install and Remove for coding agents (Settings > AI agents): runs the agent's own command, or edits its own settings
//! file. Only agents in the catalog and only their own files: no path or command ever comes from a window. Files:
//! follows links to the real file, keeps a .calmos.bak copy, writes a temporary file and renames it over. Tokens are
//! never logged.

use std::io::{self, Write};
use std::path::{Path, PathBuf};
use std::time::Duration;
use std::{env, fs};

use calm_logic::textmatch::utf16_prefix;
use calm_logic_host::agents::agent_app;
use calm_logic_host::agentsetup::cli_steps;
use calm_types::bridge::{AgentAppId, AgentAppState, InstallVia, OsName, Outcome};
use tokio::process::Command;

use crate::agentconfig::{Computer, Files, has_entry, with_entry, without_entry};
use crate::command;
use crate::jsonc::CantEdit;
use crate::port::{Boxed, Ran};

/// Settings files bigger than this are left alone.
const MAX_FILE: u64 = 20 * 1024 * 1024;
const RUN_LIMIT: Duration = Duration::from_secs(30);
const RUN_OUTPUT: u64 = 1024 * 1024;

/// Every agent in the catalog: whether it's on this computer and has CalmOS, and how [`install`] would go.
pub fn agent_apps() -> Vec<AgentAppState> {
    this_computer().detect_apps(&Disk)
}

/// Adds the server at `url` with this key to the agent: by its own command when found, else in its settings file.
pub async fn install(id: AgentAppId, url: &str, token: &str) -> Outcome {
    Installer { computer: this_computer(), run: &run_file }.install(id, url, token).await
}

/// Takes CalmOS out of the agent's settings.
pub async fn uninstall(id: AgentAppId) -> Outcome {
    Installer { computer: this_computer(), run: &run_file }.uninstall(id).await
}

/// This computer's files.
struct Disk;

impl Files for Disk {
    fn exists(&self, path: &str) -> bool {
        Path::new(path).exists()
    }

    fn list(&self, path: &str) -> Vec<String> {
        let entries = fs::read_dir(path).into_iter().flatten().flatten();
        entries.map(|entry| entry.file_name().to_string_lossy().into_owned()).collect()
    }

    fn read(&self, path: &str) -> Option<String> {
        fs::metadata(path).ok().filter(|file| file.len() <= MAX_FILE)?;
        Some(String::from_utf8_lossy(&fs::read(path).ok()?).into_owned())
    }
}

/// This computer, as detection sees it.
fn this_computer() -> Computer {
    let os = match env::consts::OS {
        "windows" => OsName::Win32,
        "macos" => OsName::Darwin,
        _ => OsName::Linux,
    };
    let etc_paths = if os == OsName::Darwin {
        let more = Disk.list("/etc/paths.d").into_iter().map(|name| format!("/etc/paths.d/{name}"));
        let texts = std::iter::once("/etc/paths".to_owned()).chain(more).filter_map(|file| Disk.read(&file));
        texts
            .flat_map(|text| text.lines().map(|line| line.trim().to_owned()).collect::<Vec<_>>())
            .filter(|line| line.starts_with('/'))
            .collect()
    } else {
        Vec::new()
    };
    let text = |text: std::ffi::OsString| text.to_string_lossy().into_owned();
    Computer {
        home: text(env::home_dir().unwrap_or_default().into()),
        os,
        env: env::vars_os().map(|(name, value)| (text(name), text(value))).collect(),
        app_data: env::var_os("APPDATA").map(text),
        local_app_data: env::var_os("LOCALAPPDATA").map(text),
        etc_paths,
    }
}

/// Runs a command with its arguments and PATH.
type Runner = dyn Fn(String, Vec<String>, String) -> Boxed<'static, Ran> + Send + Sync;

fn run_file(bin: String, args: Vec<String>, path: String) -> Boxed<'static, Ran> {
    Box::pin(async move {
        let mut command = Command::new(bin);
        command.args(args).env("PATH", path);
        command::run(command, RUN_LIMIT, RUN_OUTPUT).await
    })
}

struct Installer<'a> {
    computer: Computer,
    run: &'a Runner,
}

fn outcome(ok: bool, message: String) -> Outcome {
    Outcome { ok, message }
}

impl Installer<'_> {
    async fn install(&self, id: AgentAppId, url: &str, token: &str) -> Outcome {
        let app = agent_app(id);
        let dirs = self.computer.search_dirs(&Disk);
        let steps = cli_steps(id, url, token);
        let bin = steps.as_ref().and_then(|steps| self.computer.find_bin(steps.bin, &dirs, &Disk));
        let path = self.computer.config_path(app, &Disk);
        let file_there = path.as_ref().is_some_and(|path| Disk.exists(path));
        let added = || outcome(true, format!("Added to {}. {}", app.name, app.after));
        match (self.computer.install_via(app, bin.is_some(), file_there), steps, bin, app.config, path) {
            (Some(InstallVia::Cli), Some(steps), Some(bin), ..) => {
                (self.run)(bin.clone(), steps.remove, dirs.join(":")).await;
                let ran = (self.run)(bin, steps.add, dirs.join(":")).await;
                if ran.ok {
                    return added();
                }
                let why = [ran.stderr, ran.stdout].iter().find_map(|said| first_line(&redact(said, token)));
                outcome(
                    false,
                    match why {
                        Some(why) => format!("{} didn’t add it: {why}", app.name),
                        None => format!("{} didn’t add it. Try the command or the prompt instead.", app.name),
                    },
                )
            }
            (Some(InstallVia::File), _, _, Some(config), Some(path)) => match edit_file(&path, |text| with_entry(app, text, url, token)) {
                Ok(_) => added(),
                Err(why) => {
                    let file = config.label(self.computer.os);
                    outcome(false, format!("Couldn’t add it to {file}: {why}. The command and the prompt still work."))
                }
            },
            (_, Some(steps), None, ..) => outcome(
                false,
                format!(
                    "CalmOS can’t find the {} command. Run the command below in a terminal, or copy the prompt into {}.",
                    steps.bin, app.name
                ),
            ),
            _ => outcome(false, format!("{} sets this up itself: copy the prompt into it.", app.name)),
        }
    }

    async fn uninstall(&self, id: AgentAppId) -> Outcome {
        let app = agent_app(id);
        let dirs = self.computer.search_dirs(&Disk);
        let path = self.computer.config_path(app, &Disk);
        let text = path.as_ref().and_then(|path| Disk.read(path));
        let listed = text.as_ref().is_some_and(|text| has_entry(app, text));
        let steps = cli_steps(id, "", "");
        let bin = steps.as_ref().and_then(|steps| self.computer.find_bin(steps.bin, &dirs, &Disk));
        let removed = || outcome(true, format!("Removed from {}.", app.name));
        let had_none = || outcome(true, format!("{} didn’t have CalmOS.", app.name));
        match (self.computer.install_via(app, bin.is_some(), text.is_some()), steps, bin, app.config, path) {
            (Some(InstallVia::Cli), Some(steps), Some(bin), ..) => {
                if text.is_some() && !listed {
                    return had_none();
                }
                if (self.run)(bin, steps.remove, dirs.join(":")).await.ok {
                    return removed();
                }
                let line = format!("Run {} mcp remove calmos to take it out.", steps.bin);
                outcome(false, format!("{} didn’t remove it. {line}", app.name))
            }
            (Some(InstallVia::File), _, _, Some(config), Some(path)) => {
                // A renamed agent may still have CalmOS in its old file (Windsurf's, for Devin Desktop): take that out too.
                let former = config.former_path(self.computer.folders());
                let former = former.filter(|file| Disk.read(file).is_some_and(|text| has_entry(app, &text)));
                if let Some(file) = &former
                    && let Err(why) = edit_file(file, |text| without_entry(app, text))
                {
                    return outcome(false, format!("Couldn’t change {file}: {why}."));
                }
                if !listed {
                    return if former.is_some() { removed() } else { had_none() };
                }
                match edit_file(&path, |text| without_entry(app, text)) {
                    Ok(_) => removed(),
                    Err(why) => outcome(false, format!("Couldn’t change {}: {why}.", config.label(self.computer.os))),
                }
            }
            _ => outcome(false, format!("Remove CalmOS in {}’s own settings.", app.name)),
        }
    }
}

fn first_line(text: &str) -> Option<String> {
    text.lines().map(str::trim).find(|line| !line.is_empty()).map(|line| utf16_prefix(line, 200).to_owned())
}

/// Keeps a token out of anything shown.
fn redact(text: &str, token: &str) -> String {
    if token.is_empty() { text.to_owned() } else { text.replace(token, "…") }
}

/// Reads the real file behind `path`, changes it with `change`, and saves it safely. Whether anything changed; when
/// nothing does, nothing is written. The error says why not, to go after "Couldn’t change it: ".
fn edit_file(path: &str, change: impl FnOnce(&str) -> Result<String, CantEdit>) -> Result<bool, &'static str> {
    const UNREAD: &str = "it couldn’t be read";
    const UNSAFE: &str = "CalmOS couldn’t read it safely, so it was left as it is";
    let there = Path::new(path).exists();
    let real = if there { fs::canonicalize(path).map_err(|_| UNREAD)? } else { PathBuf::from(path) };
    let mut text = String::new();
    if there {
        let file = fs::metadata(&real).map_err(|_| UNREAD)?;
        if !file.is_file() {
            return Err("it isn’t a file");
        }
        if file.len() > MAX_FILE {
            return Err("it’s too big to edit");
        }
        text = String::from_utf8(fs::read(&real).map_err(|_| UNREAD)?).map_err(|_| UNSAFE)?;
    }
    let next = change(&text).map_err(|_| UNSAFE)?;
    if next == text {
        return Ok(false);
    }
    save(&real, there, &next).map(|()| true).map_err(|error| match error.kind() {
        io::ErrorKind::PermissionDenied => "CalmOS isn’t allowed to change it",
        _ => "it couldn’t be saved",
    })
}

fn beside(path: &Path, ending: &str) -> PathBuf {
    let mut name = path.as_os_str().to_owned();
    name.push(ending);
    name.into()
}

/// Writes a new file next to `path` and renames it over, so a stop halfway leaves the old one whole.
fn save(path: &Path, there: bool, text: &str) -> io::Result<()> {
    if there {
        fs::copy(path, beside(path, ".calmos.bak"))?;
    } else if let Some(folder) = path.parent() {
        private_folder(folder)?;
    }
    let mut random = [0; 4];
    getrandom::fill(&mut random).map_err(io::Error::other)?;
    let temp = beside(path, &format!(".calmos-{:08x}.tmp", u32::from_ne_bytes(random)));
    let write = || {
        // It holds a key, so only this user can read a new one; an old one keeps who may.
        let mut file = private_file(&temp)?;
        file.write_all(text.as_bytes())?;
        if there {
            file.set_permissions(fs::metadata(path)?.permissions())?;
        }
        drop(file);
        fs::rename(&temp, path)
    };
    write().inspect_err(|_| {
        let _ = fs::remove_file(&temp);
    })
}

fn private_file(path: &Path) -> io::Result<fs::File> {
    let mut options = fs::OpenOptions::new();
    options.write(true).create_new(true);
    #[cfg(unix)]
    std::os::unix::fs::OpenOptionsExt::mode(&mut options, 0o600);
    options.open(path)
}

fn private_folder(path: &Path) -> io::Result<()> {
    let mut folder = fs::DirBuilder::new();
    folder.recursive(true);
    #[cfg(unix)]
    std::os::unix::fs::DirBuilderExt::mode(&mut folder, 0o700);
    folder.create(path)
}

/// On this computer's disk, always in a temporary home folder. They pretend to be a Linux home, which Windows can't
/// stand in for.
#[cfg(all(test, unix))]
mod tests {
    use std::collections::HashMap;
    use std::os::unix::fs::{PermissionsExt, symlink};
    use std::sync::Mutex;

    use calm_logic_host::agentsetup::codex_block;
    use serde_json::{Value, json};
    use tempfile::TempDir;

    use super::*;
    use crate::jsonc::value_at;

    const URL: &str = "http://127.0.0.1:47813/mcp";
    const TOKEN: &str = "calmos_abcDEF123_-xyz";

    struct Home(TempDir);

    impl Home {
        fn new() -> Self {
            Self(tempfile::tempdir().expect("a temporary home"))
        }

        fn path(&self, path: &str) -> PathBuf {
            self.0.path().join(path)
        }

        fn write(&self, path: &str, text: &str) {
            let path = self.path(path);
            fs::create_dir_all(path.parent().expect("a folder")).expect("made");
            fs::write(path, text).expect("written");
        }

        fn read(&self, path: &str) -> String {
            fs::read_to_string(self.path(path)).expect("a file")
        }

        fn json(&self, path: &str) -> Value {
            serde_json::from_str(&self.read(path)).expect("JSON")
        }

        fn installer<'a>(&self, run: &'a Runner) -> Installer<'a> {
            let home = self.0.path().to_string_lossy().into_owned();
            let env = HashMap::from([("PATH".into(), String::new())]);
            let computer = Computer { home, os: OsName::Linux, env, app_data: None, local_app_data: None, etc_paths: vec![] };
            Installer { computer, run }
        }
    }

    fn no_run(_: String, _: Vec<String>, _: String) -> Boxed<'static, Ran> {
        panic!("no commands here")
    }

    fn done(message: &str) -> Outcome {
        outcome(true, message.into())
    }

    fn mode(path: &Path) -> u32 {
        fs::metadata(path).expect("a file").permissions().mode() & 0o777
    }

    #[tokio::test]
    async fn a_settings_file_is_made_private_then_changed_with_a_backup_then_cleared() {
        let home = Home::new();
        let installer = home.installer(&no_run);
        let (id, file, backup) = (AgentAppId::Cursor, ".cursor/mcp.json", ".cursor/mcp.json.calmos.bak");
        let entry = |token: &str| json!({ "url": URL, "headers": { "Authorization": format!("Bearer {token}") } });

        assert_eq!(installer.install(id, URL, TOKEN).await, done("Added to Grok Build. Restart Grok Build to use it."));
        assert_eq!(home.json(file), json!({ "mcpServers": { "calmos": entry(TOKEN) } }));
        assert_eq!((mode(&home.path(file)), mode(&home.path(".cursor"))), (0o600, 0o700));
        assert!(!home.path(backup).exists());

        home.write(file, "{\n  \"mcpServers\": {\n    \"mine\": {\"url\": \"https://m\"},\n    \"calmos\": {\"url\": \"old\"}\n  }\n}\n");
        fs::set_permissions(home.path(file), fs::Permissions::from_mode(0o664)).expect("changed");
        installer.install(id, URL, "calmos_new").await;
        assert_eq!(home.json(file), json!({ "mcpServers": { "mine": { "url": "https://m" }, "calmos": entry("calmos_new") } }));
        assert_eq!(mode(&home.path(file)), 0o664);
        assert!(home.read(backup).contains("\"old\""));

        assert_eq!(installer.uninstall(id).await, done("Removed from Grok Build."));
        assert_eq!(home.json(file), json!({ "mcpServers": { "mine": { "url": "https://m" } } }));
        assert_eq!(installer.uninstall(id).await, done("Grok Build didn’t have CalmOS."));
        // Nothing but the file and its backup is left in its folder.
        assert_eq!(fs::read_dir(home.path(".cursor")).expect("a folder").count(), 2);
    }

    #[tokio::test]
    async fn remove_also_clears_a_renamed_agents_old_file_and_install_never_writes_there() {
        let home = Home::new();
        let installer = home.installer(&no_run);
        let (id, old) = (AgentAppId::Windsurf, ".codeium/windsurf/mcp_config.json");
        let mine = json!({ "mcpServers": { "mine": { "serverUrl": "https://m" } } });
        home.write(old, r#"{"mcpServers":{"mine":{"serverUrl":"https://m"},"calmos":{"serverUrl":"u"}}}"#);
        assert_eq!(installer.uninstall(id).await, done("Removed from Devin Desktop."));
        assert_eq!(home.json(old), mine);
        assert!(installer.install(id, URL, TOKEN).await.ok);
        assert_eq!(home.json(old), mine);
        assert_eq!(installer.uninstall(id).await, done("Removed from Devin Desktop."));
        assert_eq!(installer.uninstall(id).await, done("Devin Desktop didn’t have CalmOS."));
    }

    #[tokio::test]
    async fn a_file_that_cannot_be_read_safely_is_left_exactly_as_it_was() {
        let home = Home::new();
        let file = ".kiro/settings/mcp.json";
        home.write(file, "");
        for broken in [&b"{ \"mcpServers\": { oops"[..], b"{ \"a\": \"\xff\" }"] {
            fs::write(home.path(file), broken).expect("written");
            let said = home.installer(&no_run).install(AgentAppId::Kiro, URL, TOKEN).await;
            assert!(!said.ok && said.message.contains("~/.kiro/settings/mcp.json") && !said.message.contains(TOKEN));
            assert_eq!(fs::read(home.path(file)).expect("a file"), broken);
        }
        assert_eq!(fs::read_dir(home.path(".kiro/settings")).expect("a folder").count(), 1);
    }

    #[tokio::test]
    async fn a_linked_settings_file_is_edited_where_it_really_lives() {
        let home = Home::new();
        home.write("dotfiles/codex.toml", "model = \"x\"\n");
        fs::create_dir(home.path(".codex")).expect("made");
        symlink(home.path("dotfiles/codex.toml"), home.path(".codex/config.toml")).expect("linked");
        assert!(home.installer(&no_run).install(AgentAppId::Codex, URL, TOKEN).await.ok);
        assert!(home.path(".codex/config.toml").is_symlink());
        assert_eq!(home.read("dotfiles/codex.toml"), format!("model = \"x\"\n\n{}", codex_block(URL, TOKEN)));
    }

    #[tokio::test]
    async fn agents_with_a_command_run_it_and_fall_back_to_a_file_that_is_there() {
        let home = Home::new();
        home.write(".local/bin/claude", "");
        let bin = home.path(".local/bin/claude").to_string_lossy().into_owned();
        let calls = std::sync::Arc::new(Mutex::new(Vec::new()));
        let run = {
            let calls = calls.clone();
            move |bin: String, args: Vec<String>, path: String| -> Boxed<'static, Ran> {
                calls.lock().expect("calls").push((bin, args.join(" "), path));
                Box::pin(async { Ran { ok: true, ..Ran::default() } })
            }
        };
        let said = home.installer(&run).install(AgentAppId::Claude, URL, TOKEN).await;
        assert_eq!(said, done("Added to Claude Code. Start a new Claude Code session to use it."));
        let calls = calls.lock().expect("calls").clone();
        let lines: Vec<_> = calls.iter().map(|(bin, args, _)| (bin.clone(), args.clone())).collect();
        let add = format!("mcp add --scope user --transport http calmos {URL} --header Authorization: Bearer {TOKEN}");
        assert_eq!(lines, [(bin.clone(), "mcp remove calmos --scope user".into()), (bin, add)]);
        assert!(calls[0].2.contains(&*home.path(".local/bin").to_string_lossy()));

        // The key stays out of the message, also where the line is cut.
        for (error, shown) in [
            (format!("\nInvalid header Authorization: Bearer {TOKEN}\nmore"), "Invalid header Authorization: Bearer …".to_owned()),
            (format!("{}{TOKEN}", "x".repeat(190)), format!("{}…", "x".repeat(190))),
        ] {
            let failing = move |_, _, _| -> Boxed<'static, Ran> {
                let stderr = error.clone();
                Box::pin(async { Ran { stderr, ..Ran::default() } })
            };
            let failed = home.installer(&failing).install(AgentAppId::Claude, URL, TOKEN).await;
            assert_eq!(failed, outcome(false, format!("Claude Code didn’t add it: {shown}")));
        }

        // Cline has no command here and no settings file: nothing is made for it. With the file there, it is edited.
        let installer = home.installer(&no_run);
        assert!(!installer.install(AgentAppId::Cline, URL, TOKEN).await.ok);
        assert!(!home.path(".cline").exists());
        let settings = ".cline/data/settings/cline_mcp_settings.json";
        home.write(settings, "{\n  \"mcpServers\": {}\n}\n");
        assert!(installer.install(AgentAppId::Cline, URL, TOKEN).await.ok);
        let entry = value_at(&home.read(settings), &["mcpServers", "calmos"]).expect("the entry");
        assert_eq!((&entry["type"], &entry["disabled"]), (&json!("streamableHttp"), &json!(false)));

        // Set up by prompt only: never written.
        assert!(!installer.install(AgentAppId::Crush, URL, TOKEN).await.ok);
        assert!(!home.path(".config/crush").exists());
    }

    #[tokio::test]
    async fn a_command_gets_the_fuller_path_and_ends_at_its_exit() {
        let args = |line: &str| vec!["-c".to_owned(), line.to_owned()];
        let ran = run_file("/bin/sh".into(), args("echo $PATH; echo no >&2; exit 3"), "/a:/b".into()).await;
        assert_eq!(ran, Ran { ok: false, stdout: "/a:/b\n".into(), stderr: "no\n".into() });
    }
}
