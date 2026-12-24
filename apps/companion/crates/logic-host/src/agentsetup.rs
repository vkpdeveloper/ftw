//! What connects a coding agent to CalmOS's MCP server: the entry for its settings file, its own
//! commands, one line for a terminal, and a prompt that lets it set itself up. The page shows the same
//! commands the host runs, and the tests run them as they are.

use calm_types::bridge::{AgentAppId, OsName};
use serde::ser::{Serialize, SerializeMap, Serializer};

use crate::agents::{ConfigFormat, SERVER_NAME, agent_app};
use crate::sendto::sh_quote;

fn bearer(token: &str) -> String {
    format!("Bearer {token}")
}

fn without_controls(value: &str) -> String {
    value.chars().filter(|c| !c.is_ascii_control()).collect()
}

#[derive(Clone, Debug, PartialEq, Eq, serde::Serialize)]
pub struct Headers {
    #[serde(rename = "Authorization")]
    pub authorization: String,
}

/// The server's entry in a JSON settings file. Which fields it has is the agent's own shape.
#[derive(Clone, Debug, Default, PartialEq, Eq, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ServerEntry {
    #[serde(rename = "type", skip_serializing_if = "Option::is_none")]
    pub kind: Option<&'static str>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub url: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub server_url: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub transport: Option<&'static str>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub oauth: Option<bool>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub headers: Option<Headers>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub tools: Option<[&'static str; 1]>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub disabled: Option<bool>,
}

pub fn server_entry(id: AgentAppId, url: &str, token: &str) -> ServerEntry {
    let plain = ServerEntry { url: Some(url.into()), headers: Some(Headers { authorization: bearer(token) }), ..Default::default() };
    match id {
        AgentAppId::Claude | AgentAppId::Other => ServerEntry { kind: Some("http"), ..plain },
        // Copilot CLI wants the tools it may use; all of them.
        AgentAppId::Copilot => ServerEntry { kind: Some("http"), tools: Some(["*"]), ..plain },
        // oauth off, as --no-oauth does: the key is the sign-in.
        AgentAppId::Droid => ServerEntry { kind: Some("http"), oauth: Some(false), ..plain },
        // The V1 layout (mcp.<name>), which V2 still reads; oauth off because the key is the sign-in.
        AgentAppId::Opencode => ServerEntry { kind: Some("remote"), oauth: Some(false), ..plain },
        // serverUrl is Antigravity's own name for it (url works too); Streamable HTTP only.
        AgentAppId::Antigravity => ServerEntry { url: None, server_url: Some(url.into()), ..plain },
        AgentAppId::Windsurf => ServerEntry { transport: Some("http"), ..plain },
        // Without a type Cline assumes the old SSE transport.
        AgentAppId::Cline => ServerEntry { kind: Some("streamableHttp"), disabled: Some(false), ..plain },
        _ => plain,
    }
}

/// Codex's TOML table. Its values are a URL and a token, which never hold quotes or backslashes, but
/// they are escaped anyway.
pub fn codex_block(url: &str, token: &str) -> String {
    let authorization = toml_string(&bearer(token));
    format!("[mcp_servers.{SERVER_NAME}]\nurl = {}\nhttp_headers = {{ \"Authorization\" = {authorization} }}\n", toml_string(url))
}

pub fn toml_string(value: &str) -> String {
    format!("\"{}\"", without_controls(&value.replace('\\', "\\\\").replace('"', "\\\"")))
}

/// Goose's extension, as the lines under `extensions:` at `indent` spaces.
pub fn goose_block(url: &str, token: &str, indent: usize) -> Vec<String> {
    let pad = " ".repeat(indent);
    let inner = " ".repeat(indent * 2);
    vec![
        format!("{pad}{SERVER_NAME}:"),
        format!("{inner}type: streamable_http"),
        format!("{inner}name: {SERVER_NAME}"),
        format!("{inner}enabled: true"),
        format!("{inner}bundled: false"),
        format!("{inner}uri: {}", yaml_string(url)),
        format!("{inner}headers:"),
        format!("{inner}{pad}Authorization: {}", yaml_string(&bearer(token))),
        format!("{inner}timeout: 300"),
    ]
}

/// A JSON string is a YAML one too.
pub fn yaml_string(value: &str) -> String {
    serde_json::Value::from(without_controls(value)).to_string()
}

/// An agent's own commands: remove the old entry (failing is fine), then add, for this user in every
/// project. Arguments only, never a shell string.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct CliSteps {
    pub bin: &'static str,
    pub remove: Vec<String>,
    pub add: Vec<String>,
}

pub fn cli_steps(id: AgentAppId, url: &str, token: &str) -> Option<CliSteps> {
    let header = format!("Authorization: {}", bearer(token));
    let words = |words: &[&str]| words.iter().map(|word| (*word).to_owned()).collect();
    match id {
        // The header goes after the URL, as in Claude Code's docs: the flag takes several values.
        AgentAppId::Claude => Some(CliSteps {
            bin: "claude",
            remove: words(&["mcp", "remove", SERVER_NAME, "--scope", "user"]),
            add: words(&["mcp", "add", "--scope", "user", "--transport", "http", SERVER_NAME, url, "--header", &header]),
        }),
        AgentAppId::Droid => Some(CliSteps {
            bin: "droid",
            remove: words(&["mcp", "remove", SERVER_NAME]),
            add: words(&["mcp", "add", SERVER_NAME, url, "--type", "http", "--header", &header, "--no-oauth"]),
        }),
        AgentAppId::Cline => Some(CliSteps {
            bin: "cline",
            remove: words(&["mcp", "remove", SERVER_NAME]),
            add: words(&["mcp", "add", SERVER_NAME, url, "--transport", "http", "--header", &header, "--yes"]),
        }),
        _ => None,
    }
}

fn is_plain(word: &str) -> bool {
    !word.is_empty() && word.chars().all(|c| c.is_ascii_alphanumeric() || "_@%+=:,./-".contains(c))
}

/// One word for a POSIX shell: as is when it's plain, else in single quotes.
pub fn shell_word(word: &str) -> String {
    if is_plain(word) { word.into() } else { sh_quote(word) }
}

/// One word for Windows (cmd or PowerShell): the values here never hold quotes, so double quotes do.
fn windows_word(word: &str) -> String {
    if is_plain(word) { word.into() } else { format!("\"{}\"", word.replace('"', "")) }
}

/// The entry under the agent's key and the server's name, in that order.
struct Under<'a>(&'a [&'a str], &'a ServerEntry);

impl Serialize for Under<'_> {
    fn serialize<S: Serializer>(&self, serializer: S) -> Result<S::Ok, S::Error> {
        let Some((key, rest)) = self.0.split_first() else { return self.1.serialize(serializer) };
        let mut map = serializer.serialize_map(Some(1))?;
        map.serialize_entry(key, &Under(rest, self.1))?;
        map.end()
    }
}

/// The JSON to paste for a JSON agent: the server under its key.
pub fn json_snippet(id: AgentAppId, url: &str, token: &str) -> String {
    let key = agent_app(id).config.and_then(|config| config.servers_key).unwrap_or("mcpServers");
    let entry = server_entry(id, url, token);
    serde_json::to_string_pretty(&Under(&[key, SERVER_NAME], &entry)).expect("strings and flags always serialize")
}

/// What to paste into a settings file.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Snippet {
    /// The file as people write it.
    pub file: String,
    pub text: String,
}

/// What to paste into the agent's settings file, when it has one.
pub fn setup_snippet(id: AgentAppId, url: &str, token: &str, os: OsName) -> Option<Snippet> {
    let config = agent_app(id).config?;
    let text = match config.format {
        ConfigFormat::Toml => codex_block(url, token).trim_end().to_owned(),
        ConfigFormat::Yaml => format!("extensions:\n{}", goose_block(url, token, 2).join("\n")),
        ConfigFormat::Json | ConfigFormat::Jsonc => json_snippet(id, url, token),
    };
    Some(Snippet { file: config.label(os), text })
}

/// One line to paste into a terminal, for agents where one line can do it safely: the CLI agents
/// (remove, then add), Codex and Crush (add only when the file has none, never rewriting it). `None`
/// where a line would have to rewrite JSON.
pub fn setup_command(id: AgentAppId, url: &str, token: &str, os: OsName) -> Option<String> {
    let windows = os == OsName::Win32;
    if let Some(steps) = cli_steps(id, url, token) {
        let line = |args: &[String], quote: fn(&str) -> String| {
            let words = std::iter::once(steps.bin).chain(args.iter().map(String::as_str));
            words.map(quote).collect::<Vec<_>>().join(" ")
        };
        return Some(if windows {
            line(&steps.add, windows_word)
        } else {
            format!("{} >/dev/null 2>&1; {}", line(&steps.remove, shell_word), line(&steps.add, shell_word))
        });
    }
    match id {
        AgentAppId::Codex if !windows => Some(codex_command(url, token)),
        AgentAppId::Crush if !windows => Some(crush_command(url, token)),
        _ => None,
    }
}

fn codex_command(url: &str, token: &str) -> String {
    let file = "~/.codex/config.toml";
    let already = format!("CalmOS is already in {file}. Take out its [mcp_servers.{SERVER_NAME}] lines, then run this again.");
    let format = format!(r#"\n[mcp_servers.{SERVER_NAME}]\nurl = "%s"\nhttp_headers = {{ "Authorization" = "Bearer %s" }}\n"#);
    format!(
        "mkdir -p ~/.codex && if grep -qs '^\\[mcp_servers\\.{SERVER_NAME}\\]' {file}; then echo {}; \
         else printf '{format}' {} {} >> {file} && echo {}; fi",
        shell_word(&already),
        shell_word(url),
        shell_word(token),
        shell_word("Added CalmOS to Codex. Restart Codex to use it."),
    )
}

/// crushrc is a shell script Crush runs as it starts; the line goes at its end, only when it has no
/// CalmOS line yet. The file then holds a key, so it's made, or kept, readable by this user only. A last
/// line with no newline gets one first, so the CalmOS line stays a line of its own, and "Added" shows
/// only when every step worked.
fn crush_command(url: &str, token: &str) -> String {
    let file = "~/.config/crush/crushrc";
    let already = format!("CalmOS is already in {file}. Take out its mcp add {SERVER_NAME} line, then run this again.");
    format!(
        "if grep -qs '^mcp add {SERVER_NAME} ' {file}; then echo {}; \
         else (umask 077 && mkdir -p ~/.config/crush && f={file} && \
         {{ [ -z \"$(tail -c 1 \"$f\" 2>/dev/null)\" ] || printf '\\n' >> \"$f\"; }} && \
         printf '%s\\n' {} >> \"$f\" && chmod 600 \"$f\") && echo {}; fi",
        shell_word(&already),
        shell_word(&crush_line(url, token)),
        shell_word("Added CalmOS to Crush. Restart Crush to use it."),
    )
}

/// Crush's line for its crushrc script, which runs in a shell, so the values are quoted.
pub fn crush_line(url: &str, token: &str) -> String {
    let (url, key) = (shell_word(url), shell_word(&bearer(token)));
    format!("mcp add {SERVER_NAME} --type http --url {url} --header Authorization {key}")
}

/// A prompt to paste into the agent, so it sets itself up: what to add, where, then check and say
/// whether to restart.
pub fn setup_prompt(id: AgentAppId, url: &str, token: &str, os: OsName) -> String {
    let fence = |lang: &str, text: &str| format!("```{lang}\n{text}\n```");
    let how = if id == AgentAppId::Crush {
        format!(
            "Add this line to the end of ~/.config/crush/crushrc (make the file if it isn’t there):\n{}\n\
             If your version has no crushrc yet and reads crush.json instead, add the server under \"mcp\" with \"type\": \"http\", \"url\" and \"headers\" there.",
            fence("sh", &crush_line(url, token))
        )
    } else if id == AgentAppId::Other {
        let json = fence("json", &json_snippet(id, url, token));
        format!("Use your own MCP settings format. In the common JSON format it looks like this:\n{json}")
    } else if let Some(command) = cli_steps(id, url, token).and_then(|_| setup_command(id, url, token, os)) {
        format!("Run this command:\n{}", fence("sh", &command))
    } else if let Some(snippet) = setup_snippet(id, url, token, os) {
        let lang = match agent_app(id).config.map(|config| config.format) {
            Some(ConfigFormat::Toml) => "toml",
            Some(ConfigFormat::Yaml) => "yaml",
            _ => "json",
        };
        format!("Add it to {}:\n{}", snippet.file, fence(lang, &snippet.text))
    } else {
        String::new()
    };
    format!(
        "Add the CalmOS MCP server to your own MCP settings, for my user, so it works in every project.\n\n\
         Name: {SERVER_NAME}\n\
         Transport: Streamable HTTP\n\
         URL: {url}\n\
         Header: Authorization: {}\n\n\
         {how}\n\n\
         If a server named {SERVER_NAME} is already there, replace it. Leave everything else in the file as it is.\n\
         Then list your MCP servers to check that {SERVER_NAME} is there, and tell me whether I need to restart you before I can use it.\n\
         The header is a private key: don’t repeat it anywhere else.",
        bearer(token)
    )
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const URL: &str = "http://127.0.0.1:47813/mcp";
    const TOKEN: &str = "calmos_abcDEF123_-xyz";

    #[test]
    fn each_json_agent_gets_its_own_documented_shape() {
        use AgentAppId::*;
        let auth = json!({ "Authorization": format!("Bearer {TOKEN}") });
        for (id, want) in [
            (Claude, json!({ "type": "http", "url": URL, "headers": auth })),
            (Antigravity, json!({ "serverUrl": URL, "headers": auth })),
            (Opencode, json!({ "type": "remote", "url": URL, "oauth": false, "headers": auth })),
            (Windsurf, json!({ "url": URL, "transport": "http", "headers": auth })),
            (Cline, json!({ "type": "streamableHttp", "url": URL, "headers": auth, "disabled": false })),
            (Cursor, json!({ "url": URL, "headers": auth })),
            (Copilot, json!({ "type": "http", "url": URL, "headers": auth, "tools": ["*"] })),
            (Droid, json!({ "type": "http", "url": URL, "headers": auth, "oauth": false })),
            (Pi, json!({ "url": URL, "headers": auth })),
        ] {
            assert_eq!(serde_json::to_value(server_entry(id, URL, TOKEN)).unwrap(), want, "{id}");
        }
        let codex = format!("[mcp_servers.calmos]\nurl = \"{URL}\"\nhttp_headers = {{ \"Authorization\" = \"Bearer {TOKEN}\" }}\n");
        assert_eq!(codex_block(URL, TOKEN), codex);
    }

    #[test]
    fn words_are_quoted_for_the_shell() {
        for (word, want) in [
            ("plain-word_1.2:3/4", "plain-word_1.2:3/4"),
            ("Authorization: Bearer x", "'Authorization: Bearer x'"),
            ("it's", r"'it'\''s'"),
            ("", "''"),
            ("$(rm -rf ~)", "'$(rm -rf ~)'"),
        ] {
            assert_eq!(shell_word(word), want);
        }
    }

    #[test]
    fn the_cli_agents_line_removes_then_adds() {
        use AgentAppId::*;
        let auth = format!("Authorization: Bearer {TOKEN}");
        for (id, os, want) in [
            (
                Claude,
                OsName::Darwin,
                format!(
                    "claude mcp remove calmos --scope user >/dev/null 2>&1; claude mcp add --scope user --transport http calmos {URL} --header '{auth}'"
                ),
            ),
            (Claude, OsName::Win32, format!("claude mcp add --scope user --transport http calmos {URL} --header \"{auth}\"")),
            (
                Droid,
                OsName::Linux,
                format!("droid mcp remove calmos >/dev/null 2>&1; droid mcp add calmos {URL} --type http --header '{auth}' --no-oauth"),
            ),
            (
                Cline,
                OsName::Linux,
                format!("cline mcp remove calmos >/dev/null 2>&1; cline mcp add calmos {URL} --transport http --header '{auth}' --yes"),
            ),
        ] {
            assert_eq!(setup_command(id, URL, TOKEN, os), Some(want));
        }
        for (id, os) in [(Codex, OsName::Win32), (Crush, OsName::Win32), (Cursor, OsName::Darwin)] {
            assert_eq!(setup_command(id, URL, TOKEN, os), None);
        }
    }

    /// The lines run in `sh` with a temporary folder as the home folder.
    #[cfg(unix)]
    mod in_sh {
        use super::*;
        use std::fs::{self, Permissions};
        use std::os::unix::fs::PermissionsExt;
        use std::path::PathBuf;
        use std::process::Command;

        struct Home(PathBuf);

        impl Home {
            fn new(name: &str) -> Self {
                let dir = std::env::temp_dir().join(format!("calmos-sh-{name}-{}", std::process::id()));
                fs::create_dir_all(&dir).unwrap();
                Self(dir)
            }

            fn run(&self, line: &str) -> String {
                let path = std::env::var("PATH").unwrap_or("/usr/bin:/bin".into());
                let out = Command::new("sh").args(["-c", line]).env_clear().env("HOME", &self.0).env("PATH", path).output().unwrap();
                assert!(out.status.success(), "{}", String::from_utf8_lossy(&out.stderr));
                String::from_utf8(out.stdout).unwrap()
            }
        }

        impl Drop for Home {
            fn drop(&mut self) {
                let _ = fs::remove_dir_all(&self.0);
            }
        }

        #[test]
        fn the_codex_line_appends_only_when_the_file_has_no_calmos_table() {
            let line = setup_command(AgentAppId::Codex, URL, TOKEN, OsName::Darwin).unwrap();
            let home = Home::new("codex");
            let file = home.0.join(".codex/config.toml");
            fs::create_dir(home.0.join(".codex")).unwrap();
            fs::write(&file, "model = \"x\"\n").unwrap();
            home.run(&line);
            let once = format!("model = \"x\"\n\n{}", codex_block(URL, TOKEN));
            assert_eq!(fs::read_to_string(&file).unwrap(), once);
            assert!(home.run(&line).contains("already in"));
            assert_eq!(fs::read_to_string(&file).unwrap(), once);
        }

        #[test]
        fn the_crush_line_goes_at_the_end_once_and_reads_back_whole() {
            let line = setup_command(AgentAppId::Crush, URL, TOKEN, OsName::Darwin).unwrap();
            let home = Home::new("crush");
            let file = home.0.join(".config/crush/crushrc");
            let mode = || fs::metadata(&file).unwrap().permissions().mode() & 0o777;
            home.run(&line);
            let once = format!("{}\n", crush_line(URL, TOKEN));
            assert_eq!(fs::read_to_string(&file).unwrap(), once);
            assert!(home.run(&line).contains("already in"));
            assert_eq!(fs::read_to_string(&file).unwrap(), once);
            // It holds a key, so only this user can read it.
            assert_eq!(mode(), 0o600);
            // A last line with no newline stays whole, and an open file is made private.
            fs::write(&file, "export X=1").unwrap();
            fs::set_permissions(&file, Permissions::from_mode(0o644)).unwrap();
            assert!(home.run(&line).contains("Added CalmOS"));
            assert_eq!(fs::read_to_string(&file).unwrap(), format!("export X=1\n{once}"));
            assert_eq!(mode(), 0o600);
            let words = home.run(&format!("mcp() {{ printf '%s\\n' \"$@\"; }}; . {}", shell_word(&file.to_string_lossy())));
            let key = format!("Bearer {TOKEN}");
            let want = ["add", "calmos", "--type", "http", "--url", URL, "--header", "Authorization", &key];
            assert_eq!(words.lines().collect::<Vec<_>>(), want);
        }
    }

    #[test]
    fn snippets_sit_under_the_agents_own_key() {
        use AgentAppId::*;
        let snippet = |id| setup_snippet(id, URL, TOKEN, OsName::Linux);
        for (id, key) in [(Cursor, "mcpServers"), (Amp, "amp.mcpServers"), (Zed, "context_servers"), (Opencode, "mcp")] {
            let parsed: serde_json::Value = serde_json::from_str(&snippet(id).unwrap().text).unwrap();
            assert_eq!(parsed, json!({ key: { "calmos": server_entry(id, URL, TOKEN) } }));
        }
        assert_eq!(snippet(Cursor).unwrap().file, "~/.cursor/mcp.json");
        assert!(snippet(Goose).unwrap().text.starts_with("extensions:\n  calmos:\n    type: streamable_http\n"));
        assert_eq!(snippet(Crush), None);
    }

    #[test]
    fn prompts_say_what_where_replace_verify_and_restart() {
        use AgentAppId::*;
        let prompt = |id| setup_prompt(id, URL, TOKEN, OsName::Darwin);
        for id in AgentAppId::ALL {
            let auth = format!("Authorization: Bearer {TOKEN}");
            for part in [URL, &auth, "every project", "replace it", "list your MCP servers", "restart"] {
                assert!(prompt(*id).contains(part), "{id}: {part}");
            }
        }
        let crush = format!("mcp add calmos --type http --url {URL} --header Authorization 'Bearer {TOKEN}'");
        for (id, part) in [
            (Claude, "claude mcp add --scope user"),
            (Codex, "~/.codex/config.toml"),
            (Pi, "~/.pi/agent/mcp.json"),
            (Antigravity, "~/.gemini/config/mcp_config.json"),
            (Crush, &crush),
        ] {
            assert!(prompt(id).contains(part), "{id}");
        }
    }
}
