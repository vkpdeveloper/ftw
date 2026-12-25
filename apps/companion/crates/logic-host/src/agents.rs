//! The coding agents CalmOS can connect to its MCP server (Settings > AI agents, docs/agents.md), and
//! where each keeps its settings. Each format comes from the agent's own docs, linked in the catalog.
//! What goes into those files is in [`crate::agentsetup`].

use calm_types::bridge::{AgentAppId, OsName};

/// The server's name in every agent's settings. Install and Remove touch only this entry.
pub const SERVER_NAME: &str = "calmos";

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ConfigFormat {
    Json,
    /// JSON with comments and trailing commas.
    Jsonc,
    Toml,
    Yaml,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Base {
    Home,
    /// %APPDATA% on Windows.
    AppData,
}

/// Where a settings file lives: folders, then the file.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct ConfigWhere {
    pub base: Base,
    pub parts: &'static [&'static str],
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct ConfigTarget {
    pub format: ConfigFormat,
    pub place: ConfigWhere,
    /// Where it lives on Windows, when not the same as on macOS and Linux.
    pub windows: Option<ConfigWhere>,
    /// Another name for the file in the same folder, used instead when it exists (opencode.jsonc
    /// before opencode.json).
    pub also_named: Option<&'static str>,
    /// An environment variable that moves the folder, such as CODEX_HOME.
    pub dir_env: Option<&'static str>,
    /// JSON: the key of the object that holds the servers.
    pub servers_key: Option<&'static str>,
    /// The file the agent used before it was renamed. Never written to; Remove takes an old CalmOS
    /// entry out of it too.
    pub formerly: Option<ConfigWhere>,
}

/// How Install works.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum InstallBy {
    /// The agent's own command.
    Cli,
    /// An edit of its settings file.
    File,
    /// Not at all: copy and prompt only.
    Nothing,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct AgentApp {
    pub id: AgentAppId,
    pub name: &'static str,
    pub install: InstallBy,
    /// Its settings file. CLI agents keep one too: it's how CalmOS tells whether it's connected, and
    /// the fallback when the command isn't found.
    pub config: Option<ConfigTarget>,
    /// Said after Install.
    pub after: &'static str,
    /// An honest word before setting it up, when it matters.
    pub note: Option<&'static str>,
    /// The agent's own docs for adding an MCP server.
    pub docs: &'static str,
}

const fn home(parts: &'static [&'static str]) -> ConfigWhere {
    ConfigWhere { base: Base::Home, parts }
}

const fn appdata(parts: &'static [&'static str]) -> ConfigWhere {
    ConfigWhere { base: Base::AppData, parts }
}

const fn file(format: ConfigFormat, place: ConfigWhere) -> ConfigTarget {
    ConfigTarget { format, place, windows: None, also_named: None, dir_env: None, servers_key: None, formerly: None }
}

/// A JSON settings file with its servers under `mcpServers`, as most agents have.
const fn json(place: ConfigWhere) -> ConfigTarget {
    ConfigTarget { servers_key: Some("mcpServers"), ..file(ConfigFormat::Json, place) }
}

pub const AGENT_APPS: [AgentApp; 16] = [
    AgentApp {
        id: AgentAppId::Claude,
        name: "Claude Code",
        install: InstallBy::Cli,
        config: Some(json(home(&[".claude.json"]))),
        after: "Start a new Claude Code session to use it.",
        note: None,
        docs: "https://code.claude.com/docs/en/mcp",
    },
    AgentApp {
        id: AgentAppId::Codex,
        name: "Codex",
        install: InstallBy::File,
        config: Some(ConfigTarget { dir_env: Some("CODEX_HOME"), ..file(ConfigFormat::Toml, home(&[".codex", "config.toml"])) }),
        after: "Restart Codex, or the ChatGPT app, to use it.",
        note: Some("Codex in the ChatGPT app uses the same settings as the codex command."),
        docs: "https://learn.chatgpt.com/docs/extend/mcp",
    },
    AgentApp {
        id: AgentAppId::Opencode,
        name: "OpenCode",
        install: InstallBy::File,
        config: Some(ConfigTarget {
            also_named: Some("opencode.jsonc"),
            servers_key: Some("mcp"),
            ..file(ConfigFormat::Jsonc, home(&[".config", "opencode", "opencode.json"]))
        }),
        after: "Restart OpenCode to use it.",
        note: None,
        docs: "https://opencode.ai/docs/mcp-servers/",
    },
    AgentApp {
        id: AgentAppId::Antigravity,
        name: "Antigravity",
        install: InstallBy::File,
        // One file for the Antigravity app, the Antigravity IDE and the agy command.
        config: Some(json(home(&[".gemini", "config", "mcp_config.json"]))),
        after: "Restart Antigravity to use it.",
        note: Some("For the Antigravity app, the Antigravity IDE and the agy command, which share one settings file."),
        docs: "https://antigravity.google/docs/mcp",
    },
    AgentApp {
        // Cursor became Grok Build (Nov 2026) and kept its settings file, which the grok command reads
        // too. The id stays, so keys made for Cursor keep their link.
        id: AgentAppId::Cursor,
        name: "Grok Build",
        install: InstallBy::File,
        config: Some(json(home(&[".cursor", "mcp.json"]))),
        after: "Restart Grok Build to use it.",
        note: Some("Formerly Cursor. The Grok Build app and the grok command both use these settings."),
        docs: "https://docs.grok.com/build/agents-window/mcp",
    },
    AgentApp {
        id: AgentAppId::Copilot,
        name: "GitHub Copilot",
        install: InstallBy::File,
        config: Some(ConfigTarget { dir_env: Some("COPILOT_HOME"), ..json(home(&[".copilot", "mcp-config.json"])) }),
        after: "Restart VS Code or Copilot CLI to use it.",
        note: Some("For agent mode in VS Code and for Copilot CLI."),
        docs: "https://code.visualstudio.com/docs/agents/reference/mcp-configuration",
    },
    AgentApp {
        // Windsurf became Devin Desktop (Jun 2026), whose agent reads the Devin settings file. The id
        // stays, so keys made for Windsurf keep their link.
        id: AgentAppId::Windsurf,
        name: "Devin Desktop",
        install: InstallBy::File,
        config: Some(ConfigTarget {
            windows: Some(appdata(&["devin", "mcp_config.json"])),
            formerly: Some(home(&[".codeium", "windsurf", "mcp_config.json"])),
            ..json(home(&[".config", "devin", "mcp_config.json"]))
        }),
        after: "Restart Devin Desktop to use it.",
        note: Some("Formerly Windsurf. The devin command uses the same settings."),
        docs: "https://docs.devin.ai/cli/extensibility/mcp/configuration",
    },
    AgentApp {
        id: AgentAppId::Zed,
        name: "Zed",
        install: InstallBy::File,
        config: Some(ConfigTarget {
            windows: Some(appdata(&["Zed", "settings.json"])),
            servers_key: Some("context_servers"),
            ..file(ConfigFormat::Jsonc, home(&[".config", "zed", "settings.json"]))
        }),
        after: "Zed picks it up on its own. If it doesn’t show, restart Zed.",
        note: None,
        docs: "https://zed.dev/docs/ai/mcp",
    },
    AgentApp {
        id: AgentAppId::Cline,
        name: "Cline",
        install: InstallBy::Cli,
        config: Some(json(home(&[".cline", "data", "settings", "cline_mcp_settings.json"]))),
        after: "Start a new Cline session to use it.",
        note: Some("For the Cline command line. In the editor extension, paste the prompt into Cline instead."),
        docs: "https://docs.cline.bot/mcp/connecting-to-a-remote-server",
    },
    AgentApp {
        id: AgentAppId::Goose,
        name: "Goose",
        install: InstallBy::File,
        config: Some(ConfigTarget {
            windows: Some(appdata(&["Block", "goose", "config", "config.yaml"])),
            ..file(ConfigFormat::Yaml, home(&[".config", "goose", "config.yaml"]))
        }),
        after: "Restart Goose to use it.",
        note: None,
        docs: "https://goose-docs.ai/docs/guides/config-files",
    },
    AgentApp {
        id: AgentAppId::Amp,
        name: "Amp",
        install: InstallBy::File,
        config: Some(ConfigTarget {
            windows: Some(appdata(&["amp", "settings.json"])),
            servers_key: Some("amp.mcpServers"),
            ..file(ConfigFormat::Jsonc, home(&[".config", "amp", "settings.json"]))
        }),
        after: "Start a new Amp thread to use it.",
        note: Some("For the amp command line."),
        docs: "https://ampcode.com/docs/customize/mcp",
    },
    AgentApp {
        id: AgentAppId::Kiro,
        name: "Kiro",
        install: InstallBy::File,
        config: Some(json(home(&[".kiro", "settings", "mcp.json"]))),
        after: "Restart Kiro to use it.",
        note: None,
        docs: "https://kiro.dev/docs/mcp/configuration/",
    },
    AgentApp {
        id: AgentAppId::Droid,
        name: "Factory Droid",
        install: InstallBy::Cli,
        config: Some(json(home(&[".factory", "mcp.json"]))),
        after: "Start a new Droid session to use it.",
        note: None,
        docs: "https://docs.factory.com/harness/mcp",
    },
    AgentApp {
        id: AgentAppId::Pi,
        name: "Pi",
        install: InstallBy::File,
        config: Some(json(home(&[".pi", "agent", "mcp.json"]))),
        after: "Start a new Pi session to use it.",
        note: Some("Needs Pi 1.0 or later, which has MCP built in."),
        docs: "https://pi.dev/docs/latest/mcp",
    },
    AgentApp {
        id: AgentAppId::Crush,
        name: "Crush",
        install: InstallBy::Nothing,
        config: None,
        after: "Restart Crush to use it.",
        note: Some(
            "Crush reads its settings from a script, ~/.config/crush/crushrc, so CalmOS gives you the line for it instead of changing it.",
        ),
        docs: "https://github.com/charmbracelet/crush#configuration",
    },
    AgentApp {
        id: AgentAppId::Other,
        name: "Another agent",
        install: InstallBy::Nothing,
        config: None,
        after: "Restart the agent to use it.",
        note: Some("Any agent that can use an MCP server over Streamable HTTP."),
        docs: "https://modelcontextprotocol.io/",
    },
];

pub fn agent_app(id: AgentAppId) -> &'static AgentApp {
    static APPS: [AgentApp; 16] = AGENT_APPS;
    APPS.iter().find(|app| app.id == id).expect("the catalog has every agent")
}

/// The folders settings files are found from.
#[derive(Clone, Copy, Debug)]
pub struct Folders<'a> {
    pub home: &'a str,
    /// %APPDATA% on Windows.
    pub app_data: Option<&'a str>,
    pub os: OsName,
}

impl ConfigTarget {
    fn place_on(&self, os: OsName) -> ConfigWhere {
        self.windows.filter(|_| os == OsName::Win32).unwrap_or(self.place)
    }

    /// The settings file as people write it: `~/.codex/config.toml`, or `%APPDATA%\Zed\settings.json`
    /// on Windows.
    pub fn label(&self, os: OsName) -> String {
        let place = self.place_on(os);
        let (base, separator) = match (os, place.base) {
            (OsName::Win32, Base::Home) => ("%USERPROFILE%", "\\"),
            (OsName::Win32, Base::AppData) => ("%APPDATA%", "\\"),
            _ => ("~", "/"),
        };
        format!("{base}{separator}{}", place.parts.join(separator))
    }

    /// The settings files to look at: the first one found wins, else the last is made. All absolute.
    pub fn candidates(&self, folders: Folders<'_>, env: impl Fn(&str) -> Option<String>) -> Vec<String> {
        let separator = if folders.os == OsName::Win32 { "\\" } else { "/" };
        let place = self.place_on(folders.os);
        let (name, dirs) = place.parts.split_last().expect("a settings file has a name");
        let moved = self.dir_env.and_then(env).map(|dir| dir.trim().to_owned()).filter(|dir| is_absolute(dir, folders.os));
        let dir = match moved {
            Some(dir) => dir.trim_end_matches(['\\', '/']).to_owned(),
            None => {
                let base = match (place.base, folders.app_data) {
                    (Base::Home, _) => folders.home.to_owned(),
                    (Base::AppData, Some(app_data)) => app_data.to_owned(),
                    (Base::AppData, None) => [folders.home, "AppData", "Roaming"].join(separator),
                };
                std::iter::once(base.as_str()).chain(dirs.iter().copied()).collect::<Vec<_>>().join(separator)
            }
        };
        self.also_named.iter().chain([name]).map(|name| format!("{dir}{separator}{name}")).collect()
    }

    /// The file the agent used before it was renamed, if it had one.
    pub fn former_path(&self, folders: Folders<'_>) -> Option<String> {
        file(self.format, self.formerly?).candidates(folders, |_| None).pop()
    }
}

fn is_absolute(path: &str, os: OsName) -> bool {
    if os != OsName::Win32 {
        return path.starts_with('/');
    }
    let drive = matches!(path.as_bytes(), [letter, b':', b'\\' | b'/', ..] if letter.is_ascii_alphabetic());
    drive || path.starts_with("\\\\")
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::agentsetup::cli_steps;

    fn config(id: AgentAppId) -> ConfigTarget {
        agent_app(id).config.expect("has a settings file")
    }

    #[test]
    fn every_agent_has_an_install_route_that_fits_its_settings() {
        for id in AgentAppId::ALL {
            let app = agent_app(*id);
            assert!(app.docs.starts_with("https://"));
            assert!(app.install == InstallBy::Nothing || app.config.is_some(), "{id}");
            assert_eq!(app.install == InstallBy::Cli, cli_steps(*id, "u", "t").is_some(), "{id}");
        }
    }

    #[test]
    fn settings_files_per_system() {
        use AgentAppId::*;
        let at = |id, home, app_data, os, env: Option<&str>| config(id).candidates(Folders { home, app_data, os }, |_| env.map(Into::into));
        let mac = |env| at(Codex, "/Users/me", None, OsName::Darwin, env);
        assert_eq!(mac(None), ["/Users/me/.codex/config.toml"]);
        assert_eq!(mac(Some("/data/codex/")), ["/data/codex/config.toml"]);
        assert_eq!(mac(Some("relative")), ["/Users/me/.codex/config.toml"]);
        let opencode = ["/home/me/.config/opencode/opencode.jsonc", "/home/me/.config/opencode/opencode.json"];
        assert_eq!(at(Opencode, "/home/me", None, OsName::Linux, None), opencode);
        let zed = ["C:\\Users\\me\\AppData\\Roaming\\Zed\\settings.json"];
        assert_eq!(at(Zed, "C:\\Users\\me", Some("C:\\Users\\me\\AppData\\Roaming"), OsName::Win32, None), zed);
        assert_eq!(at(Zed, "C:\\Users\\me", None, OsName::Win32, None), zed);
        assert_eq!(at(Codex, "C:\\Users\\me", None, OsName::Win32, Some("D:\\codex\\")), ["D:\\codex\\config.toml"]);
        let linux = Folders { home: "/home/me", app_data: None, os: OsName::Linux };
        assert_eq!(config(Windsurf).former_path(linux).as_deref(), Some("/home/me/.codeium/windsurf/mcp_config.json"));
        assert_eq!(config(Zed).former_path(linux), None);
    }

    #[test]
    fn settings_files_as_people_write_them() {
        use AgentAppId::*;
        for (id, os, want) in [
            (Cursor, OsName::Darwin, "~/.cursor/mcp.json"),
            (Zed, OsName::Win32, "%APPDATA%\\Zed\\settings.json"),
            (Antigravity, OsName::Darwin, "~/.gemini/config/mcp_config.json"),
            (Windsurf, OsName::Darwin, "~/.config/devin/mcp_config.json"),
            (Windsurf, OsName::Win32, "%APPDATA%\\devin\\mcp_config.json"),
            (Pi, OsName::Win32, "%USERPROFILE%\\.pi\\agent\\mcp.json"),
        ] {
            assert_eq!(config(id).label(os), want);
        }
    }
}
