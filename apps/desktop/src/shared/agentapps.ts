// The coding agents CalmOS can connect to its MCP server, and the lines that do it (Settings > AI agents, docs/agents.md).
// Pure: no Node or DOM, so the renderer shows the same commands the main process runs, and tests run them as they are.
// Each format comes from the agent's own docs; see the docs links below.

/** The server's name in every agent's settings. Install and Remove touch only this entry. */
export const SERVER_NAME = 'calmos'

export const AGENT_APP_IDS = ['claude', 'codex', 'opencode', 'antigravity', 'cursor', 'copilot', 'windsurf', 'zed', 'cline', 'goose', 'amp', 'kiro', 'droid', 'pi', 'crush', 'other'] as const
export type AgentAppId = (typeof AGENT_APP_IDS)[number]

export const isAgentAppId = (value: unknown): value is AgentAppId => typeof value === 'string' && (AGENT_APP_IDS as readonly string[]).includes(value)

export type ConfigFormat = 'json' | 'jsonc' | 'toml' | 'yaml'
export type Platform = 'darwin' | 'linux' | 'win32'

/** Where a settings file lives: under the home folder, or under %APPDATA% on Windows. */
export interface ConfigWhere {
  base: 'home' | 'appdata'
  /** Folders, then the file. */
  parts: readonly string[]
}

export interface ConfigTarget {
  format: ConfigFormat
  where: ConfigWhere
  /** Where it lives on Windows, when not the same as on macOS and Linux. */
  windows?: ConfigWhere
  /** Other names for the file in the same folder, used instead when one of them exists (opencode.jsonc before opencode.json). */
  alsoNamed?: readonly string[]
  /** An environment variable that moves the folder, such as CODEX_HOME. */
  dirEnv?: string
  /** JSON: the keys down to the object that holds the servers. */
  serversKey?: readonly string[]
  /** The file the agent used before it was renamed. Never written to; Remove takes an old CalmOS entry out of it too. */
  formerly?: ConfigWhere
}

/** Install runs the agent's own command line: remove (any old entry), then add. Arguments only, never a shell string. */
export interface CliSteps {
  bin: string
  remove: string[]
  add: string[]
}

export interface AgentApp {
  id: AgentAppId
  name: string
  /** How Install works: the agent's own command, an edit of its settings file, or not at all (copy and prompt only). */
  install: 'cli' | 'file' | 'none'
  /** Its settings file. CLI agents keep one too: it's how CalmOS tells whether it's connected, and the fallback when the command isn't found. */
  config?: ConfigTarget
  /** Said after Install. */
  after: string
  /** An honest word before setting it up, when it matters. */
  note?: string
  /** The agent's own docs for adding an MCP server. */
  docs: string
}

const home = (...parts: string[]): ConfigWhere => ({ base: 'home', parts })
const appdata = (...parts: string[]): ConfigWhere => ({ base: 'appdata', parts })

export const AGENT_APPS: readonly AgentApp[] = [
  {
    id: 'claude',
    name: 'Claude Code',
    install: 'cli',
    config: { format: 'json', where: home('.claude.json'), serversKey: ['mcpServers'] },
    after: 'Start a new Claude Code session to use it.',
    docs: 'https://code.claude.com/docs/en/mcp',
  },
  {
    id: 'codex',
    name: 'Codex',
    install: 'file',
    config: { format: 'toml', where: home('.codex', 'config.toml'), dirEnv: 'CODEX_HOME' },
    after: 'Restart Codex, or the ChatGPT app, to use it.',
    note: 'Codex in the ChatGPT app uses the same settings as the codex command.',
    docs: 'https://learn.chatgpt.com/docs/extend/mcp',
  },
  {
    id: 'opencode',
    name: 'OpenCode',
    install: 'file',
    config: { format: 'jsonc', where: home('.config', 'opencode', 'opencode.json'), alsoNamed: ['opencode.jsonc'], serversKey: ['mcp'] },
    after: 'Restart OpenCode to use it.',
    docs: 'https://opencode.ai/docs/mcp-servers/',
  },
  {
    id: 'antigravity',
    name: 'Antigravity',
    install: 'file',
    // One file for the Antigravity app, the Antigravity IDE and the agy command.
    config: { format: 'json', where: home('.gemini', 'config', 'mcp_config.json'), serversKey: ['mcpServers'] },
    after: 'Restart Antigravity to use it.',
    note: 'For the Antigravity app, the Antigravity IDE and the agy command, which share one settings file.',
    docs: 'https://antigravity.google/docs/mcp',
  },
  {
    // Cursor became Grok Build (Nov 2026) and kept its settings file, which the grok command reads too. The id stays, so keys made for Cursor keep their link.
    id: 'cursor',
    name: 'Grok Build',
    install: 'file',
    config: { format: 'json', where: home('.cursor', 'mcp.json'), serversKey: ['mcpServers'] },
    after: 'Restart Grok Build to use it.',
    note: 'Formerly Cursor. The Grok Build app and the grok command both use these settings.',
    docs: 'https://docs.grok.com/build/agents-window/mcp',
  },
  {
    id: 'copilot',
    name: 'GitHub Copilot',
    install: 'file',
    config: { format: 'json', where: home('.copilot', 'mcp-config.json'), dirEnv: 'COPILOT_HOME', serversKey: ['mcpServers'] },
    after: 'Restart VS Code or Copilot CLI to use it.',
    note: 'For agent mode in VS Code and for Copilot CLI.',
    docs: 'https://code.visualstudio.com/docs/agents/reference/mcp-configuration',
  },
  {
    // Windsurf became Devin Desktop (Jun 2026), whose agent reads the Devin settings file. The id stays, so keys made for Windsurf keep their link.
    id: 'windsurf',
    name: 'Devin Desktop',
    install: 'file',
    config: { format: 'json', where: home('.config', 'devin', 'mcp_config.json'), windows: appdata('devin', 'mcp_config.json'), serversKey: ['mcpServers'], formerly: home('.codeium', 'windsurf', 'mcp_config.json') },
    after: 'Restart Devin Desktop to use it.',
    note: 'Formerly Windsurf. The devin command uses the same settings.',
    docs: 'https://docs.devin.ai/cli/extensibility/mcp/configuration',
  },
  {
    id: 'zed',
    name: 'Zed',
    install: 'file',
    config: { format: 'jsonc', where: home('.config', 'zed', 'settings.json'), windows: appdata('Zed', 'settings.json'), serversKey: ['context_servers'] },
    after: 'Zed picks it up on its own. If it doesn’t show, restart Zed.',
    docs: 'https://zed.dev/docs/ai/mcp',
  },
  {
    id: 'cline',
    name: 'Cline',
    install: 'cli',
    config: { format: 'json', where: home('.cline', 'data', 'settings', 'cline_mcp_settings.json'), serversKey: ['mcpServers'] },
    after: 'Start a new Cline session to use it.',
    note: 'For the Cline command line. In the editor extension, paste the prompt into Cline instead.',
    docs: 'https://docs.cline.bot/mcp/connecting-to-a-remote-server',
  },
  {
    id: 'goose',
    name: 'Goose',
    install: 'file',
    config: { format: 'yaml', where: home('.config', 'goose', 'config.yaml'), windows: appdata('Block', 'goose', 'config', 'config.yaml') },
    after: 'Restart Goose to use it.',
    docs: 'https://goose-docs.ai/docs/guides/config-files',
  },
  {
    id: 'amp',
    name: 'Amp',
    install: 'file',
    config: { format: 'jsonc', where: home('.config', 'amp', 'settings.json'), windows: appdata('amp', 'settings.json'), serversKey: ['amp.mcpServers'] },
    after: 'Start a new Amp thread to use it.',
    note: 'For the amp command line.',
    docs: 'https://ampcode.com/docs/customize/mcp',
  },
  {
    id: 'kiro',
    name: 'Kiro',
    install: 'file',
    config: { format: 'json', where: home('.kiro', 'settings', 'mcp.json'), serversKey: ['mcpServers'] },
    after: 'Restart Kiro to use it.',
    docs: 'https://kiro.dev/docs/mcp/configuration/',
  },
  {
    id: 'droid',
    name: 'Factory Droid',
    install: 'cli',
    config: { format: 'json', where: home('.factory', 'mcp.json'), serversKey: ['mcpServers'] },
    after: 'Start a new Droid session to use it.',
    docs: 'https://docs.factory.com/harness/mcp',
  },
  {
    id: 'pi',
    name: 'Pi',
    install: 'file',
    config: { format: 'json', where: home('.pi', 'agent', 'mcp.json'), serversKey: ['mcpServers'] },
    after: 'Start a new Pi session to use it.',
    note: 'Needs Pi 1.0 or later, which has MCP built in.',
    docs: 'https://pi.dev/docs/latest/mcp',
  },
  {
    id: 'crush',
    name: 'Crush',
    install: 'none',
    after: 'Restart Crush to use it.',
    note: 'Crush reads its settings from a script, ~/.config/crush/crushrc, so CalmOS gives you the line for it instead of changing it.',
    docs: 'https://github.com/charmbracelet/crush#configuration',
  },
  {
    id: 'other',
    name: 'Another agent',
    install: 'none',
    after: 'Restart the agent to use it.',
    note: 'Any agent that can use an MCP server over Streamable HTTP.',
    docs: 'https://modelcontextprotocol.io/',
  },
]

export function agentApp(id: AgentAppId): AgentApp {
  const app = AGENT_APPS.find((a) => a.id === id)
  if (!app) throw new Error(`Unknown agent ${id}`)
  return app
}

const bearer = (token: string) => `Bearer ${token}`

/** The server's entry in a JSON settings file, in that agent's own shape. */
export function serverEntry(id: AgentAppId, url: string, token: string): Record<string, unknown> {
  const headers = { Authorization: bearer(token) }
  switch (id) {
    case 'claude':
    case 'other':
      return { type: 'http', url, headers }
    case 'copilot':
      // Copilot CLI wants the tools it may use; all of them.
      return { type: 'http', url, headers, tools: ['*'] }
    case 'droid':
      // oauth off, as --no-oauth does: the key is the sign-in.
      return { type: 'http', url, headers, oauth: false }
    case 'opencode':
      // The V1 layout (mcp.<name>), which V2 still reads; oauth off because the key is the sign-in.
      return { type: 'remote', url, oauth: false, headers }
    case 'antigravity':
      // serverUrl is Antigravity's own name for it (url works too); Streamable HTTP only.
      return { serverUrl: url, headers }
    case 'windsurf':
      return { url, transport: 'http', headers }
    case 'cline':
      // Without a type Cline assumes the old SSE transport.
      return { type: 'streamableHttp', url, headers, disabled: false }
    default:
      return { url, headers }
  }
}

/** Codex's TOML table. Its values are a URL and a token, which never hold quotes or backslashes, but they are escaped anyway. */
export function codexBlock(url: string, token: string): string {
  return `[mcp_servers.${SERVER_NAME}]\nurl = ${tomlString(url)}\nhttp_headers = { "Authorization" = ${tomlString(bearer(token))} }\n`
}

export const tomlString = (value: string) => `"${value.replace(/\\/g, '\\\\').replace(/"/g, '\\"').replace(/[\u0000-\u001f\u007f]/g, '')}"`

/** Goose's extension, as the lines under `extensions:` at [indent] spaces. */
export function gooseBlock(url: string, token: string, indent = 2): string[] {
  const pad = ' '.repeat(indent)
  const inner = pad + pad
  return [
    `${pad}${SERVER_NAME}:`,
    `${inner}type: streamable_http`,
    `${inner}name: ${SERVER_NAME}`,
    `${inner}enabled: true`,
    `${inner}bundled: false`,
    `${inner}uri: ${yamlString(url)}`,
    `${inner}headers:`,
    `${inner}${pad}Authorization: ${yamlString(bearer(token))}`,
    `${inner}timeout: 300`,
  ]
}

export const yamlString = (value: string) => JSON.stringify(value.replace(/[\u0000-\u001f\u007f]/g, ''))

/** The agent's own commands for CLI agents: remove the old entry (failing is fine), then add, for this user in every project. */
export function cliSteps(id: AgentAppId, url: string, token: string): CliSteps | null {
  const header = `Authorization: ${bearer(token)}`
  switch (id) {
    case 'claude':
      // The header goes after the URL, as in Claude Code's docs: the flag takes several values.
      return { bin: 'claude', remove: ['mcp', 'remove', SERVER_NAME, '--scope', 'user'], add: ['mcp', 'add', '--scope', 'user', '--transport', 'http', SERVER_NAME, url, '--header', header] }
    case 'droid':
      return { bin: 'droid', remove: ['mcp', 'remove', SERVER_NAME], add: ['mcp', 'add', SERVER_NAME, url, '--type', 'http', '--header', header, '--no-oauth'] }
    case 'cline':
      return { bin: 'cline', remove: ['mcp', 'remove', SERVER_NAME], add: ['mcp', 'add', SERVER_NAME, url, '--transport', 'http', '--header', header, '--yes'] }
    default:
      return null
  }
}

/** One word for a POSIX shell: as is when it's plain, else in single quotes. */
export function shellQuote(word: string): string {
  if (word !== '' && /^[A-Za-z0-9_@%+=:,./-]+$/.test(word)) return word
  return `'${word.replace(/'/g, `'\\''`)}'`
}

/** One word for Windows (cmd or PowerShell): the values here never hold quotes, so double quotes do. */
const winQuote = (word: string) => (/^[A-Za-z0-9_@%+=:,./-]+$/.test(word) ? word : `"${word.replace(/"/g, '')}"`)

/** The settings file as people write it: ~/.codex/config.toml, or %APPDATA%\Zed\settings.json on Windows. */
export function configLabel(target: ConfigTarget, platform: Platform): string {
  const where = platform === 'win32' && target.windows ? target.windows : target.where
  if (platform === 'win32') return [where.base === 'home' ? '%USERPROFILE%' : '%APPDATA%', ...where.parts].join('\\')
  return ['~', ...where.parts].join('/')
}

/** The settings files to look at, first one found wins, else the last is made. All absolute. */
/** The file the agent used before it was renamed, if it had one. */
export function formerConfigPath(target: ConfigTarget, ctx: { home: string; appData?: string; platform: Platform }): string | null {
  if (!target.formerly) return null
  const candidates = configCandidates({ format: target.format, where: target.formerly }, ctx)
  return candidates[candidates.length - 1]
}

export function configCandidates(target: ConfigTarget, ctx: { home: string; appData?: string; platform: Platform; env?: Record<string, string | undefined> }): string[] {
  const sep = ctx.platform === 'win32' ? '\\' : '/'
  const where = ctx.platform === 'win32' && target.windows ? target.windows : target.where
  const movedTo = target.dirEnv ? ctx.env?.[target.dirEnv]?.trim() : undefined
  let dir: string
  if (movedTo && isAbsolute(movedTo, ctx.platform)) dir = movedTo.replace(/[\\/]+$/, '')
  else {
    const base = where.base === 'appdata' ? (ctx.appData ?? [ctx.home, 'AppData', 'Roaming'].join(sep)) : ctx.home
    dir = [base, ...where.parts.slice(0, -1)].join(sep)
  }
  const name = where.parts[where.parts.length - 1]
  return [...(target.alsoNamed ?? []), name].map((n) => `${dir}${sep}${n}`)
}

const isAbsolute = (path: string, platform: Platform) => (platform === 'win32' ? /^([A-Za-z]:[\\/]|\\\\)/.test(path) : path.startsWith('/'))

/** The JSON to paste for a JSON agent: the server under its key path. */
export function jsonSnippet(id: AgentAppId, url: string, token: string): string {
  const key = agentApp(id).config?.serversKey ?? ['mcpServers']
  let value: unknown = { [SERVER_NAME]: serverEntry(id, url, token) }
  for (const part of [...key].reverse()) value = { [part]: value }
  return JSON.stringify(value, null, 2)
}

/** What to paste into the agent's settings file, when it has one. */
export function setupSnippet(id: AgentAppId, url: string, token: string, platform: Platform): { file: string; text: string } | null {
  const app = agentApp(id)
  if (!app.config) return null
  const file = configLabel(app.config, platform)
  if (app.config.format === 'toml') return { file, text: codexBlock(url, token).trimEnd() }
  if (app.config.format === 'yaml') return { file, text: ['extensions:', ...gooseBlock(url, token)].join('\n') }
  return { file, text: jsonSnippet(id, url, token) }
}

/**
 * One line to paste into a terminal, for agents where one line can do it safely: the CLI agents (remove, then add),
 * and Codex (adds the block only when the file has none, never rewriting the file). Null where a line would have to rewrite JSON.
 */
export function setupCommand(id: AgentAppId, url: string, token: string, platform: Platform): string | null {
  const steps = cliSteps(id, url, token)
  if (steps) {
    if (platform === 'win32') return [steps.bin, ...steps.add].map(winQuote).join(' ')
    const remove = [steps.bin, ...steps.remove].map(shellQuote).join(' ')
    const add = [steps.bin, ...steps.add].map(shellQuote).join(' ')
    return `${remove} >/dev/null 2>&1; ${add}`
  }
  if (id === 'codex' && platform !== 'win32') {
    const file = '~/.codex/config.toml'
    const format = `\\n[mcp_servers.${SERVER_NAME}]\\nurl = "%s"\\nhttp_headers = { "Authorization" = "Bearer %s" }\\n`
    return (
      `mkdir -p ~/.codex && if grep -qs '^\\[mcp_servers\\.${SERVER_NAME}\\]' ${file}; ` +
      `then echo ${shellQuote(`CalmOS is already in ${file}. Take out its [mcp_servers.${SERVER_NAME}] lines, then run this again.`)}; ` +
      `else printf '${format}' ${shellQuote(url)} ${shellQuote(token)} >> ${file} && echo ${shellQuote('Added CalmOS to Codex. Restart Codex to use it.')}; fi`
    )
  }
  if (id === 'crush' && platform !== 'win32') {
    // crushrc is a shell script Crush runs as it starts; the line goes at its end, only when it has no CalmOS line yet.
    // The file then holds a key, so it's made, or kept, readable by this user only. A last line with no newline gets one
    // first, so the CalmOS line stays a line of its own, and "Added" shows only when every step worked.
    const file = '~/.config/crush/crushrc'
    return (
      `if grep -qs '^mcp add ${SERVER_NAME} ' ${file}; ` +
      `then echo ${shellQuote(`CalmOS is already in ${file}. Take out its mcp add ${SERVER_NAME} line, then run this again.`)}; ` +
      `else (umask 077 && mkdir -p ~/.config/crush && f=${file} && ` +
      `{ [ -z "$(tail -c 1 "$f" 2>/dev/null)" ] || printf '\\n' >> "$f"; } && ` +
      `printf '%s\\n' ${shellQuote(crushLine(url, token))} >> "$f" && chmod 600 "$f") && ` +
      `echo ${shellQuote('Added CalmOS to Crush. Restart Crush to use it.')}; fi`
    )
  }
  return null
}

/** Crush's line for its crushrc script, which runs in a shell, so the values are quoted. */
export const crushLine = (url: string, token: string) => `mcp add ${SERVER_NAME} --type http --url ${shellQuote(url)} --header Authorization ${shellQuote(bearer(token))}`

/** A prompt to paste into the agent, so it sets itself up: what to add, where, then check and say whether to restart. */
export function setupPrompt(id: AgentAppId, url: string, token: string, platform: Platform): string {
  const app = agentApp(id)
  const header = `Authorization: ${bearer(token)}`
  const lines = [
    `Add the CalmOS MCP server to your own MCP settings, for my user, so it works in every project.`,
    '',
    `Name: ${SERVER_NAME}`,
    `Transport: Streamable HTTP`,
    `URL: ${url}`,
    `Header: ${header}`,
    '',
  ]
  const command = setupCommand(id, url, token, platform)
  const snippet = setupSnippet(id, url, token, platform)
  const fence = (lang: string, text: string) => ['```' + lang, text, '```']
  if (id === 'crush') {
    lines.push(
      'Add this line to the end of ~/.config/crush/crushrc (make the file if it isn’t there):',
      ...fence('sh', crushLine(url, token)),
      'If your version has no crushrc yet and reads crush.json instead, add the server under "mcp" with "type": "http", "url" and "headers" there.',
    )
  } else if (id === 'other') {
    lines.push('Use your own MCP settings format. In the common JSON format it looks like this:', ...fence('json', jsonSnippet('other', url, token)))
  } else if (command && cliSteps(id, url, token)) {
    lines.push('Run this command:', ...fence('sh', command))
  } else if (snippet) {
    lines.push(`Add it to ${snippet.file}:`, ...fence(app.config?.format === 'toml' ? 'toml' : app.config?.format === 'yaml' ? 'yaml' : 'json', snippet.text))
  }
  lines.push(
    '',
    `If a server named ${SERVER_NAME} is already there, replace it. Leave everything else in the file as it is.`,
    `Then list your MCP servers to check that ${SERVER_NAME} is there, and tell me whether I need to restart you before I can use it.`,
    'The header is a private key: don’t repeat it anywhere else.',
  )
  return lines.join('\n')
}
