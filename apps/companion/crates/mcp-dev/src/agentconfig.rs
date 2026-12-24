//! Which coding agents are on this computer, and CalmOS's entry in each one's settings file. The file system comes in
//! as a small trait, so tests run on a made-up computer. The writing and the commands are in [`crate::install`].

use std::collections::HashMap;

use calm_logic::textmatch::by_name;
use calm_logic_host::agents::{AGENT_APPS, AgentApp, ConfigFormat, Folders, InstallBy, SERVER_NAME};
use calm_logic_host::agentsetup::{codex_block, goose_block, server_entry};
use calm_types::bridge::{AgentAppId, AgentAppState, InstallVia, OsName};

use crate::jsonc::{CantEdit, has_at, keys_at, remove_at, set_at};
use crate::textblocks::{toml_has, toml_remove, toml_upsert, yaml_has, yaml_remove, yaml_upsert};

/// What detection may look at. Every path is absolute.
pub(crate) trait Files: Sync {
    fn exists(&self, path: &str) -> bool;
    /// A folder's entries, none when it can't be read.
    fn list(&self, path: &str) -> Vec<String>;
    /// A file's text, `None` when it can't be read.
    fn read(&self, path: &str) -> Option<String>;
}

pub(crate) struct Computer {
    pub home: String,
    pub os: OsName,
    pub env: HashMap<String, String>,
    /// %APPDATA% on Windows.
    pub app_data: Option<String>,
    /// %LOCALAPPDATA% on Windows.
    pub local_app_data: Option<String>,
    /// Lines of /etc/paths and /etc/paths.d on macOS, which login shells add to PATH.
    pub etc_paths: Vec<String>,
}

/// How to tell an agent is installed: a command, an app, a settings folder. Folders are under the home folder, with /.
#[derive(Default)]
struct Markers {
    bins: &'static [&'static str],
    /// macOS app bundles, looked for in /Applications and ~/Applications.
    apps: &'static [&'static str],
    dirs: &'static [&'static str],
    /// Windows: folders under %LOCALAPPDATA%\Programs.
    programs: &'static [&'static str],
}

fn markers(id: AgentAppId) -> Markers {
    let none = Markers::default();
    match id {
        AgentAppId::Claude => Markers { bins: &["claude"], dirs: &[".claude", ".claude.json"], ..none },
        // Codex's own app became part of the ChatGPT app (Jul 2026), which keeps Codex's settings.
        AgentAppId::Codex => Markers { bins: &["codex"], apps: &["Codex.app", "ChatGPT.app"], dirs: &[".codex"], ..none },
        AgentAppId::Opencode => {
            Markers { bins: &["opencode"], apps: &["OpenCode.app"], dirs: &[".config/opencode", ".opencode/bin/opencode"], ..none }
        }
        // Not .gemini on its own: Gemini CLI made that too.
        AgentAppId::Antigravity => Markers {
            bins: &["agy", "agy-ide", "antigravity", "antigravity-ide"],
            apps: &["Antigravity.app", "Antigravity IDE.app"],
            dirs: &[
                ".gemini/antigravity",
                ".gemini/antigravity-cli",
                ".gemini/antigravity-ide",
                ".gemini/config/mcp_config.json",
                ".antigravity",
                ".antigravity-ide",
            ],
            programs: &["Antigravity", "Antigravity IDE"],
        },
        // Cursor, now Grok Build: the renamed app, its commands and the grok command, which reads ~/.cursor/mcp.json too.
        AgentAppId::Cursor => Markers {
            bins: &["cursor", "cursor-agent", "grok-build", "grok"],
            apps: &["Cursor.app", "Grok Build.app"],
            dirs: &[".cursor", ".grok"],
            programs: &["cursor", "Grok Build"],
        },
        AgentAppId::Copilot => {
            Markers { bins: &["copilot", "code"], apps: &["Visual Studio Code.app"], dirs: &[".copilot"], programs: &["Microsoft VS Code"] }
        }
        // Windsurf, now Devin Desktop, and the devin command, which share its settings.
        AgentAppId::Windsurf => Markers {
            bins: &["devin-desktop", "devin", "windsurf"],
            apps: &["Devin.app", "Windsurf.app"],
            dirs: &[".config/devin", ".devin", ".codeium/windsurf"],
            programs: &["Devin", "Windsurf"],
        },
        AgentAppId::Zed => Markers { bins: &["zed"], apps: &["Zed.app"], dirs: &[".config/zed"], programs: &["Zed"] },
        AgentAppId::Cline => Markers { bins: &["cline"], dirs: &[".cline"], ..none },
        // goose and pi are common words for other commands, so only their folders and apps count.
        AgentAppId::Goose => Markers { apps: &["Goose.app"], dirs: &[".config/goose"], ..none },
        AgentAppId::Pi => Markers { dirs: &[".pi"], ..none },
        AgentAppId::Amp => Markers { bins: &["amp"], dirs: &[".config/amp", ".amp/bin/amp"], ..none },
        AgentAppId::Kiro => Markers { bins: &["kiro", "kiro-cli"], apps: &["Kiro.app"], dirs: &[".kiro"], programs: &["Kiro"] },
        AgentAppId::Droid => Markers { bins: &["droid"], dirs: &[".factory"], ..none },
        AgentAppId::Crush => Markers { bins: &["crush"], dirs: &[".config/crush", ".local/share/crush"], ..none },
        AgentAppId::Other => none,
    }
}

impl Computer {
    fn windows(&self) -> bool {
        self.os == OsName::Win32
    }

    fn join(&self, folder: &str, name: &str) -> String {
        if self.windows() {
            format!("{}\\{name}", folder.trim_end_matches(['\\', '/']))
        } else {
            format!("{}/{name}", folder.trim_end_matches('/'))
        }
    }

    /// A path under the home folder, written with /.
    fn at_home(&self, path: &str) -> String {
        path.split('/').fold(self.home.clone(), |folder, name| self.join(&folder, name))
    }

    pub fn folders(&self) -> Folders<'_> {
        Folders { home: &self.home, app_data: self.app_data.as_deref(), os: self.os }
    }

    fn var(&self, name: &str) -> Option<&str> {
        self.env.get(name).map(String::as_str)
    }

    /// The folders a login shell would search, not just the short PATH apps opened from the Dock get: PATH itself,
    /// macOS's /etc/paths, then where the usual installers put commands (Homebrew, npm, bun, cargo, nvm, volta, pnpm and
    /// the agents' own).
    pub fn search_dirs(&self, files: &dyn Files) -> Vec<String> {
        let separator = if self.windows() { ';' } else { ':' };
        let path = self.var("PATH").or_else(|| self.var("Path")).unwrap_or_default();
        let mut dirs: Vec<_> = path.split(separator).map(str::to_owned).collect();
        let home = |paths: &[&str]| paths.iter().map(|path| self.at_home(path)).collect::<Vec<_>>();
        if self.windows() {
            dirs.extend(self.app_data.iter().map(|folder| format!("{folder}\\npm")));
            dirs.extend(home(&[".bun/bin", ".local/bin"]));
        } else {
            dirs.extend(self.etc_paths.iter().cloned());
            dirs.extend(home(&[".local/bin"]));
            let system = ["/opt/homebrew/bin", "/usr/local/bin", "/usr/bin", "/bin", "/home/linuxbrew/.linuxbrew/bin"];
            dirs.extend(system.map(str::to_owned));
            dirs.extend(home(&[".bun/bin", ".npm-global/bin", ".npm/bin", ".cargo/bin", ".volta/bin", "bin", ".deno/bin"]));
            dirs.extend(home(&["Library/pnpm", ".local/share/pnpm", ".yarn/bin", ".opencode/bin", ".amp/bin", ".factory/bin"]));
            dirs.extend(home(&[".claude/local", ".codeium/windsurf/bin"]));
            dirs.extend(self.var("NVM_BIN").map(str::to_owned));
            let nvm = match self.var("NVM_DIR").filter(|dir| !dir.is_empty()) {
                Some(dir) => format!("{dir}/versions/node"),
                None => self.at_home(".nvm/versions/node"),
            };
            // Newest first, so a command installed under the current Node wins.
            for (folder, bin) in [(nvm, "bin"), (self.at_home(".local/share/fnm/node-versions"), "installation/bin")] {
                let mut versions = files.list(&folder);
                versions.sort_by(|a, b| version(b).cmp(&version(a)).then_with(|| by_name(b, a)));
                dirs.extend(versions.iter().map(|version| format!("{folder}/{version}/{bin}")));
            }
        }
        let mut found: Vec<String> = Vec::new();
        for dir in dirs.iter().map(|dir| dir.trim()) {
            // Only absolute folders: a relative one (such as .) would find a command wherever CalmOS happens to run.
            if self.is_absolute(dir) && !found.iter().any(|known| known == dir) {
                found.push(dir.to_owned());
            }
        }
        found
    }

    fn is_absolute(&self, path: &str) -> bool {
        if !self.windows() {
            return path.starts_with('/');
        }
        path.starts_with("\\\\") || matches!(path.as_bytes(), [drive, b':', b'\\' | b'/', ..] if drive.is_ascii_alphabetic())
    }

    /// The command's full path, from the first folder that has it.
    pub fn find_bin(&self, name: &str, dirs: &[String], files: &dyn Files) -> Option<String> {
        let endings: &[&str] = if self.windows() { &[".exe", ".cmd", ".bat", ""] } else { &[""] };
        let paths = dirs.iter().flat_map(|dir| endings.iter().map(move |ending| self.join(dir, &format!("{name}{ending}"))));
        paths.into_iter().find(|path| files.exists(path))
    }

    /// The settings file to use: the first of its names that exists, else the one to make.
    pub fn config_path(&self, app: &AgentApp, files: &dyn Files) -> Option<String> {
        let mut candidates = app.config?.candidates(self.folders(), |name| self.env.get(name).cloned());
        let there = candidates.iter().position(|path| files.exists(path));
        there.map(|at| candidates.swap_remove(at)).or_else(|| candidates.pop())
    }

    /// Every agent: whether it's on this computer, whether CalmOS is in its settings, and how Install would go.
    pub fn detect_apps(&self, files: &dyn Files) -> Vec<AgentAppState> {
        let dirs = self.search_dirs(files);
        let detect = |app: &AgentApp| {
            let Markers { bins, apps, dirs: folders, programs } = markers(app.id);
            let bin = bins.iter().find_map(|name| self.find_bin(name, &dirs, files));
            let is_bundle = |name: &&str| {
                files.exists(&format!("/Applications/{name}")) || files.exists(&self.at_home(&format!("Applications/{name}")))
            };
            let is_program =
                |name: &&str| self.local_app_data.as_ref().is_some_and(|folder| files.exists(&format!("{folder}\\Programs\\{name}")));
            let found = bin.is_some()
                || (self.os == OsName::Darwin && apps.iter().any(is_bundle))
                || folders.iter().any(|path| files.exists(&self.at_home(path)))
                || (self.windows() && programs.iter().any(is_program));
            let file = self.config_path(app, files);
            let connected = file.as_ref().and_then(|file| files.read(file)).is_some_and(|text| has_entry(app, &text));
            let via = self.install_via(app, bin.is_some(), file.is_some_and(|file| files.exists(&file)));
            AgentAppState { id: app.id, found, connected, via }
        };
        AGENT_APPS.iter().map(detect).collect()
    }

    /// Install runs the agent's command when it's found (not on Windows, where scripts need a shell), else edits its
    /// file. An agent that has a command of its own gets its file edited only when the file is already there: CalmOS
    /// never starts one for it.
    pub fn install_via(&self, app: &AgentApp, has_bin: bool, file_there: bool) -> Option<InstallVia> {
        match app.install {
            _ if app.config.is_none() => None,
            InstallBy::Nothing => None,
            InstallBy::File => Some(InstallVia::File),
            InstallBy::Cli if has_bin && !self.windows() => Some(InstallVia::Cli),
            InstallBy::Cli => file_there.then_some(InstallVia::File),
        }
    }
}

/// "v22.3.0" as numbers. A shorter version that is the start of a longer one comes before it.
fn version(name: &str) -> Vec<u64> {
    let number = |part: &str| {
        let digits = part.find(|c: char| !c.is_ascii_digit()).unwrap_or(part.len());
        part[..digits].parse().unwrap_or(0)
    };
    name.trim_start_matches('v').split('.').map(number).collect()
}

/// JSON keys of CalmOS's entry in this agent's file, the first being where Install writes it. OpenCode has two layouts:
/// V1's mcp.<name>, which every version reads, and V2's mcp.servers.<name>. A file already in the V2 layout gets the V2
/// one, so it stays in one format; any other file gets V1, which older versions read too.
fn entry_paths(app: &AgentApp, text: &str) -> Vec<Vec<&'static str>> {
    let servers = app.config.and_then(|config| config.servers_key).unwrap_or("mcpServers");
    let v1 = vec![servers, SERVER_NAME];
    if app.id != AgentAppId::Opencode {
        return vec![v1];
    }
    let v2 = vec!["mcp", "servers", SERVER_NAME];
    // A V1 server that happens to be called servers isn't the V2 layout.
    let is_v2 = keys_at(text, &["mcp", "servers"]).ok().flatten().is_some_and(|keys| !keys.iter().any(|key| key == "type"));
    if is_v2 { vec![v2, v1] } else { vec![v1, v2] }
}

/// Whether the settings text holds CalmOS. False when it can't be read.
pub(crate) fn has_entry(app: &AgentApp, text: &str) -> bool {
    match app.config.map(|config| config.format) {
        None => false,
        Some(ConfigFormat::Toml) => toml_has(text, SERVER_NAME),
        Some(ConfigFormat::Yaml) => yaml_has(text, "extensions", SERVER_NAME).unwrap_or(false),
        Some(ConfigFormat::Json | ConfigFormat::Jsonc) => entry_paths(app, text).iter().any(|path| has_at(text, path).unwrap_or(false)),
    }
}

/// The settings text with CalmOS's entry set to this URL and token.
pub(crate) fn with_entry(app: &AgentApp, text: &str, url: &str, token: &str) -> Result<String, CantEdit> {
    match app.config.ok_or(CantEdit)?.format {
        ConfigFormat::Toml => toml_upsert(text, SERVER_NAME, &codex_block(url, token)),
        ConfigFormat::Yaml => yaml_upsert(text, "extensions", SERVER_NAME, |indent| goose_block(url, token, indent)),
        ConfigFormat::Json | ConfigFormat::Jsonc => {
            let paths = entry_paths(app, text);
            let (main, others) = paths.split_first().ok_or(CantEdit)?;
            let text = others.iter().try_fold(text.to_owned(), |text, path| remove_at(&text, path))?;
            set_at(&text, main, serde_json::to_value(server_entry(app.id, url, token)).map_err(|_| CantEdit)?)
        }
    }
}

/// The settings text without CalmOS. The same text when it wasn't there.
pub(crate) fn without_entry(app: &AgentApp, text: &str) -> Result<String, CantEdit> {
    match app.config.map(|config| config.format) {
        None => Ok(text.to_owned()),
        Some(ConfigFormat::Toml) => toml_remove(text, SERVER_NAME),
        Some(ConfigFormat::Yaml) => yaml_remove(text, "extensions", SERVER_NAME),
        Some(ConfigFormat::Json | ConfigFormat::Jsonc) => {
            entry_paths(app, text).iter().try_fold(text.to_owned(), |text, path| remove_at(&text, path))
        }
    }
}

#[cfg(test)]
mod tests {
    use std::collections::{BTreeSet, HashSet};

    use calm_logic_host::agents::agent_app;
    use serde_json::json;

    use super::*;
    use crate::jsonc::value_at;

    const URL: &str = "http://127.0.0.1:47813/mcp";
    const TOKEN: &str = "calmos_abcDEF123_-xyz";

    #[test]
    fn opencode_keeps_a_v2_file_in_its_layout_and_gets_v1_otherwise() {
        let app = agent_app(AgentAppId::Opencode);
        let with = |text: &str| with_entry(app, text, URL, TOKEN).expect("an edit");
        let entry = json!({ "type": "remote", "url": URL, "oauth": false, "headers": { "Authorization": format!("Bearer {TOKEN}") } });

        let v2 = with("{\n  \"mcp\": {\n    \"servers\": {\n      \"calmos\": { \"url\": \"old\" },\n      \"x\": {}\n    }\n  }\n}\n");
        assert_eq!(value_at(&v2, &["mcp"]), Some(json!({ "servers": { "calmos": entry, "x": {} } })));
        assert!(has_entry(app, &v2));
        assert!(!has_entry(app, &without_entry(app, &v2).expect("an edit")));

        // An old V1 calmos in a V2 file is moved, not doubled.
        let moved = with(r#"{"mcp": {"calmos": {"url": "old"}, "servers": {"x": {}}}}"#);
        assert_eq!(value_at(&moved, &["mcp"]), Some(json!({ "servers": { "x": {}, "calmos": entry } })));

        for v1 in ["", r#"{"mcp": {"x": {"type": "local"}}}"#, r#"{"mcp": {"servers": {"type": "local"}}}"#] {
            assert_eq!(value_at(&with(v1), &["mcp", "calmos"]), Some(entry.clone()), "{v1}");
        }
    }

    #[test]
    fn every_agents_file_takes_the_entry_once_and_gives_it_back() {
        for app in AGENT_APPS.iter().filter(|app| app.config.is_some()) {
            let start = match app.config.expect("filtered").format {
                ConfigFormat::Json => "{\n  \"keep\": true\n}\n",
                ConfigFormat::Jsonc => "// mine\n{\n  \"keep\": true, // yes\n}\n",
                ConfigFormat::Toml => "keep = true\n",
                ConfigFormat::Yaml => "keep: true\n",
            };
            let once = with_entry(app, start, URL, TOKEN).expect("an edit");
            assert!(has_entry(app, &once) && once.contains(TOKEN), "{}", app.name);
            assert_eq!(with_entry(app, &once, URL, TOKEN).as_ref(), Ok(&once), "{}", app.name);
            let back = without_entry(app, &once).expect("an edit");
            assert!(!has_entry(app, &back) && back.contains("keep") && !back.contains(TOKEN), "{}", app.name);
        }
    }

    /// A made-up computer: files with text, folders, and nothing else.
    #[derive(Default)]
    struct Fake {
        files: HashMap<String, String>,
        dirs: Vec<&'static str>,
    }

    impl Fake {
        fn new(files: &[(&str, &str)], dirs: &[&'static str]) -> Self {
            Self { files: files.iter().map(|(path, text)| (path.to_string(), text.to_string())).collect(), dirs: dirs.to_vec() }
        }
    }

    impl Files for Fake {
        fn exists(&self, path: &str) -> bool {
            self.files.contains_key(path) || self.dirs.contains(&path)
        }
        fn list(&self, path: &str) -> Vec<String> {
            let all = self.files.keys().map(String::as_str).chain(self.dirs.iter().copied());
            let names: BTreeSet<_> =
                all.filter_map(|entry| entry.strip_prefix(path)?.strip_prefix('/')?.split('/').next()).map(str::to_owned).collect();
            names.into_iter().collect()
        }
        fn read(&self, path: &str) -> Option<String> {
            self.files.get(path).cloned()
        }
    }

    fn computer(home: &str, os: OsName, env: (&str, &str)) -> Computer {
        let env = HashMap::from([(env.0.to_owned(), env.1.to_owned())]);
        Computer { home: home.into(), os, env, app_data: None, local_app_data: None, etc_paths: vec![] }
    }

    fn mac() -> Computer {
        Computer { etc_paths: vec!["/opt/x/bin".into()], ..computer("/Users/me", OsName::Darwin, ("PATH", "/usr/bin:/bin")) }
    }

    fn states(computer: &Computer, files: &Fake) -> impl Fn(AgentAppId) -> (bool, bool, Option<InstallVia>) + use<> {
        let found = computer.detect_apps(files);
        move |id| {
            let app = found.iter().find(|app| app.id == id).expect("every agent is listed");
            (app.found, app.connected, app.via)
        }
    }

    #[test]
    fn a_short_path_is_filled_in_like_a_login_shell_with_the_newest_node_first() {
        let nvm = |version: &str| format!("/Users/me/.nvm/versions/node/{version}");
        let files = Fake { files: ["v18.0.0", "v22.3.0", "v9.1.0"].map(|version| (nvm(version), String::new())).into(), ..Fake::default() };
        let dirs = mac().search_dirs(&files);
        assert_eq!(dirs[..3], ["/usr/bin", "/bin", "/opt/x/bin"]);
        for dir in ["/Users/me/.local/bin", "/opt/homebrew/bin", "/usr/local/bin", "/Users/me/.bun/bin", "/Users/me/.cargo/bin"] {
            assert!(dirs.iter().any(|known| known == dir), "{dir}");
        }
        let node: Vec<_> = dirs.iter().filter(|dir| dir.contains(".nvm")).cloned().collect();
        assert_eq!(node, ["v22.3.0", "v18.0.0", "v9.1.0"].map(|version| format!("{}/bin", nvm(version))));
        assert_eq!(dirs.iter().collect::<HashSet<_>>().len(), dirs.len());
        assert_eq!(computer("/Users/me", OsName::Darwin, ("PATH", ".:bin:/ok")).search_dirs(&files)[0], "/ok");
    }

    #[test]
    fn finds_commands_apps_and_folders_and_which_already_have_calmos() {
        let files = Fake::new(
            &[
                ("/opt/homebrew/bin/codex", ""),
                ("/Users/me/.nvm/versions/node/v22.3.0/bin/claude", ""),
                ("/Users/me/.claude.json", r#"{"mcpServers": {"calmos": {"type": "http"}}}"#),
                ("/Users/me/.cursor/mcp.json", r#"{"mcpServers": {}}"#),
                ("/Users/me/.config/goose/config.yaml", "extensions:\n  calmos:\n    type: streamable_http\n"),
                ("/usr/local/bin/pi", ""),
                ("/Users/me/.local/bin/agy", ""),
                ("/Users/me/.config/devin/mcp_config.json", r#"{"mcpServers": {"calmos": {}}}"#),
            ],
            &["/Applications/Zed.app", "/Applications/Devin.app", "/Users/me/Applications/Cursor.app", "/Users/me/.config/goose"],
        );
        let (cli, file) = (Some(InstallVia::Cli), Some(InstallVia::File));
        let state = states(&mac(), &files);
        let cases = [
            (AgentAppId::Claude, (true, true, cli)),
            (AgentAppId::Codex, (true, false, file)),
            (AgentAppId::Cursor, (true, false, file)),
            (AgentAppId::Zed, (true, false, file)),
            (AgentAppId::Goose, (true, true, file)),
            // A command called pi isn't enough: it's a common name.
            (AgentAppId::Pi, (false, false, file)),
            // Not installed, and no settings file to edit: only the command and the prompt.
            (AgentAppId::Cline, (false, false, None)),
            (AgentAppId::Opencode, (false, false, file)),
            // Under their new names.
            (AgentAppId::Antigravity, (true, false, file)),
            (AgentAppId::Windsurf, (true, true, file)),
        ];
        for (id, expected) in cases {
            assert_eq!(state(id), expected, "{id:?}");
        }
        let renamed = states(&mac(), &Fake::new(&[], &["/Applications/Grok Build.app", "/Applications/ChatGPT.app", "/Users/me/.gemini"]));
        assert!(renamed(AgentAppId::Cursor).0 && renamed(AgentAppId::Codex).0);
        // The old Gemini CLI folder alone isn't Antigravity.
        assert!(!renamed(AgentAppId::Antigravity).0);
    }

    #[test]
    fn windows_looks_for_scripts_too_and_edits_files_instead_of_running_them() {
        let windows = computer("C:\\Users\\me", OsName::Win32, ("Path", "C:\\tools;C:\\npm"));
        let files = Fake::new(&[("C:\\npm\\claude.cmd", ""), ("C:\\Users\\me\\.claude.json", "{}")], &[]);
        assert_eq!(windows.find_bin("claude", &windows.search_dirs(&files), &files).as_deref(), Some("C:\\npm\\claude.cmd"));
        assert_eq!(states(&windows, &files)(AgentAppId::Claude), (true, false, Some(InstallVia::File)));
    }
}
