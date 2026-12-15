// Which coding agents are on this computer, and CalmOS's entry in each one's settings file. Pure: the file system
// comes in as a small interface, so tests run on a made-up computer. The writing and the commands are in agentinstall.ts.

import { agentApp, AGENT_APPS, codexBlock, configCandidates, gooseBlock, SERVER_NAME, serverEntry, type AgentApp, type AgentAppId, type Platform } from '../../shared/agentapps'
import type { AgentAppState } from '../../shared/bridge'
import { getAt, hasAt, removeAt, setAt } from './jsonc'
import { tomlHas, tomlRemove, tomlUpsert, yamlHas, yamlRemove, yamlUpsert } from './textblocks'

/** What detection may look at. Every path is absolute. */
export interface DetectFs {
  exists(path: string): boolean
  /** A folder's entries, [] when it can't be read. */
  list(path: string): string[]
  /** A file's text, null when it can't be read. */
  read(path: string): string | null
}

export interface AgentCtx {
  home: string
  platform: Platform
  env: Record<string, string | undefined>
  /** %APPDATA% on Windows. */
  appData?: string
  /** %LOCALAPPDATA% on Windows. */
  localAppData?: string
  /** Lines of /etc/paths and /etc/paths.d on macOS, which login shells add to PATH. */
  etcPaths?: string[]
}

/** How to tell an agent is installed: a command, an app, a settings folder. Folders are under the home folder, written with /. */
interface Markers {
  bins?: string[]
  /** macOS app bundles, looked for in /Applications and ~/Applications. */
  apps?: string[]
  dirs?: string[]
  /** Windows: folders under %LOCALAPPDATA%\Programs. */
  winPrograms?: string[]
}

// goose and pi are common words for other commands, so only their folders and apps count.
const MARKERS: Record<AgentAppId, Markers> = {
  claude: { bins: ['claude'], dirs: ['.claude', '.claude.json'] },
  // Codex's own app became part of the ChatGPT app (Jul 2026), which keeps Codex's settings.
  codex: { bins: ['codex'], apps: ['Codex.app', 'ChatGPT.app'], dirs: ['.codex'] },
  opencode: { bins: ['opencode'], apps: ['OpenCode.app'], dirs: ['.config/opencode', '.opencode/bin/opencode'] },
  // Not .gemini on its own: Gemini CLI made that too.
  antigravity: {
    bins: ['agy', 'agy-ide', 'antigravity', 'antigravity-ide'],
    apps: ['Antigravity.app', 'Antigravity IDE.app'],
    dirs: ['.gemini/antigravity', '.gemini/antigravity-cli', '.gemini/antigravity-ide', '.gemini/config/mcp_config.json', '.antigravity', '.antigravity-ide'],
    winPrograms: ['Antigravity', 'Antigravity IDE'],
  },
  // Cursor, now Grok Build: the renamed app, its commands and the grok command, which reads ~/.cursor/mcp.json too.
  cursor: { bins: ['cursor', 'cursor-agent', 'grok-build', 'grok'], apps: ['Cursor.app', 'Grok Build.app'], dirs: ['.cursor', '.grok'], winPrograms: ['cursor', 'Grok Build'] },
  copilot: { bins: ['copilot', 'code'], apps: ['Visual Studio Code.app'], dirs: ['.copilot'], winPrograms: ['Microsoft VS Code'] },
  // Windsurf, now Devin Desktop, and the devin command, which share its settings.
  windsurf: { bins: ['devin-desktop', 'devin', 'windsurf'], apps: ['Devin.app', 'Windsurf.app'], dirs: ['.config/devin', '.devin', '.codeium/windsurf'], winPrograms: ['Devin', 'Windsurf'] },
  zed: { bins: ['zed'], apps: ['Zed.app'], dirs: ['.config/zed'], winPrograms: ['Zed'] },
  cline: { bins: ['cline'], dirs: ['.cline'] },
  goose: { apps: ['Goose.app'], dirs: ['.config/goose'] },
  amp: { bins: ['amp'], dirs: ['.config/amp', '.amp/bin/amp'] },
  kiro: { bins: ['kiro', 'kiro-cli'], apps: ['Kiro.app'], dirs: ['.kiro'], winPrograms: ['Kiro'] },
  droid: { bins: ['droid'], dirs: ['.factory'] },
  pi: { dirs: ['.pi'] },
  crush: { bins: ['crush'], dirs: ['.config/crush', '.local/share/crush'] },
  other: {},
}

const join = (platform: Platform, ...parts: string[]) => parts.join(platform === 'win32' ? '\\' : '/').replace(/([^:])[\\/]{2,}/g, `$1${platform === 'win32' ? '\\' : '/'}`)
const homePath = (ctx: AgentCtx, rel: string) => join(ctx.platform, ctx.home, ...rel.split('/'))

/**
 * The folders a login shell would search, not just the short PATH apps opened from the Dock get: PATH itself, macOS's
 * /etc/paths, then where the usual installers put commands (Homebrew, npm, bun, cargo, nvm, volta, pnpm and the agents' own).
 */
export function searchDirs(ctx: AgentCtx, fs: DetectFs): string[] {
  const sep = ctx.platform === 'win32' ? ';' : ':'
  const dirs: string[] = (ctx.env.PATH ?? ctx.env.Path ?? '').split(sep).filter(Boolean)
  if (ctx.platform !== 'win32') {
    dirs.push(...(ctx.etcPaths ?? []))
    const h = (rel: string) => homePath(ctx, rel)
    dirs.push(h('.local/bin'), '/opt/homebrew/bin', '/usr/local/bin', '/usr/bin', '/bin', '/home/linuxbrew/.linuxbrew/bin')
    dirs.push(h('.bun/bin'), h('.npm-global/bin'), h('.npm/bin'), h('.cargo/bin'), h('.volta/bin'), h('bin'), h('.deno/bin'))
    dirs.push(h('Library/pnpm'), h('.local/share/pnpm'), h('.yarn/bin'), h('.opencode/bin'), h('.amp/bin'), h('.factory/bin'), h('.claude/local'), h('.codeium/windsurf/bin'))
    if (ctx.env.NVM_BIN) dirs.push(ctx.env.NVM_BIN)
    const nvm = ctx.env.NVM_DIR ? `${ctx.env.NVM_DIR}/versions/node` : h('.nvm/versions/node')
    // Newest first, so a command installed under the current Node wins.
    for (const version of fs.list(nvm).sort(compareVersions).reverse()) dirs.push(`${nvm}/${version}/bin`)
    const fnm = h('.local/share/fnm/node-versions')
    for (const version of fs.list(fnm).sort(compareVersions).reverse()) dirs.push(`${fnm}/${version}/installation/bin`)
  } else {
    if (ctx.appData) dirs.push(`${ctx.appData}\\npm`)
    dirs.push(homePath(ctx, '.bun/bin'), homePath(ctx, '.local/bin'))
  }
  // Only absolute folders: a relative one (such as .) would find a command wherever CalmOS happens to run.
  const absolute = ctx.platform === 'win32' ? /^([A-Za-z]:[\\/]|\\\\)/ : /^\//
  return [...new Set(dirs.map((d) => d.trim()).filter((d) => absolute.test(d)))]
}

function compareVersions(a: string, b: string): number {
  const pa = a.replace(/^v/, '').split('.').map((n) => Number.parseInt(n, 10) || 0)
  const pb = b.replace(/^v/, '').split('.').map((n) => Number.parseInt(n, 10) || 0)
  for (let i = 0; i < Math.max(pa.length, pb.length); i++) {
    const diff = (pa[i] ?? 0) - (pb[i] ?? 0)
    if (diff !== 0) return diff
  }
  return a.localeCompare(b)
}

/** The command's full path, from the first folder that has it. */
export function findBin(name: string, dirs: string[], ctx: AgentCtx, fs: DetectFs): string | null {
  const names = ctx.platform === 'win32' ? [`${name}.exe`, `${name}.cmd`, `${name}.bat`, name] : [name]
  for (const dir of dirs) {
    for (const file of names) {
      const path = join(ctx.platform, dir, file)
      if (fs.exists(path)) return path
    }
  }
  return null
}

/** The settings file to use: the first of its names that exists, else the one to make. */
export function configPath(app: AgentApp, ctx: AgentCtx, fs: DetectFs): string | null {
  if (!app.config) return null
  const candidates = configCandidates(app.config, ctx)
  return candidates.find((path) => fs.exists(path)) ?? candidates[candidates.length - 1]
}

/**
 * JSON keys of CalmOS's entry in this agent's file, the first being where Install writes it.
 * OpenCode has two layouts: V1's mcp.<name>, which every version reads, and V2's mcp.servers.<name>. A file already in
 * the V2 layout gets the V2 one, so it stays in one format; any other file gets V1, which older versions read too.
 */
export function entryPaths(app: AgentApp, text?: string): string[][] {
  const servers = app.config?.serversKey ?? ['mcpServers']
  const v1 = [...servers, SERVER_NAME]
  if (app.id !== 'opencode') return [v1]
  const v2 = ['mcp', 'servers', SERVER_NAME]
  return text !== undefined && usesV2(text) ? [v2, v1] : [v1, v2]
}

const usesV2 = (text: string) => {
  try {
    const servers = getAt(text, ['mcp', 'servers'])
    return typeof servers === 'object' && servers !== null && !Array.isArray(servers) && !('type' in servers)
  } catch {
    return false
  }
}

/** Whether the settings text holds CalmOS. False when it can't be read. */
export function hasEntry(app: AgentApp, text: string): boolean {
  if (!app.config) return false
  try {
    switch (app.config.format) {
      case 'toml':
        return tomlHas(text, SERVER_NAME)
      case 'yaml':
        return yamlHas(text, 'extensions', SERVER_NAME)
      default:
        return entryPaths(app).some((path) => hasAt(text, path))
    }
  } catch {
    return false
  }
}

/** The settings text with CalmOS's entry set to this URL and token. Throws when the file can't be read or safely edited. */
export function withEntry(app: AgentApp, text: string, url: string, token: string): string {
  if (!app.config) throw new Error(`${app.name} has no settings file`)
  switch (app.config.format) {
    case 'toml':
      return tomlUpsert(text, SERVER_NAME, codexBlock(url, token))
    case 'yaml':
      return yamlUpsert(text, 'extensions', SERVER_NAME, (indent) => gooseBlock(url, token, indent))
    default: {
      const [main, ...others] = entryPaths(app, text)
      let out = text
      for (const path of others) out = removeAt(out, path)
      return setAt(out, main, serverEntry(app.id, url, token))
    }
  }
}

/** The settings text without CalmOS. The same text when it wasn't there. */
export function withoutEntry(app: AgentApp, text: string): string {
  if (!app.config) return text
  switch (app.config.format) {
    case 'toml':
      return tomlRemove(text, SERVER_NAME)
    case 'yaml':
      return yamlRemove(text, 'extensions', SERVER_NAME)
    default: {
      let out = text
      for (const path of entryPaths(app)) out = removeAt(out, path)
      return out
    }
  }
}

/** Every agent: whether it's on this computer, whether CalmOS is in its settings, and how Install would go. */
export function detectApps(ctx: AgentCtx, fs: DetectFs): AgentAppState[] {
  const dirs = searchDirs(ctx, fs)
  return AGENT_APPS.map((app) => {
    const markers = MARKERS[app.id]
    const bin = (markers.bins ?? []).map((name) => findBin(name, dirs, ctx, fs)).find((path) => path !== null) ?? null
    const bundle =
      ctx.platform === 'darwin' && (markers.apps ?? []).some((name) => fs.exists(`/Applications/${name}`) || fs.exists(homePath(ctx, `Applications/${name}`)))
    const folder = (markers.dirs ?? []).some((rel) => fs.exists(homePath(ctx, rel)))
    const program = ctx.platform === 'win32' && !!ctx.localAppData && (markers.winPrograms ?? []).some((name) => fs.exists(`${ctx.localAppData}\\Programs\\${name}`))
    const file = configPath(app, ctx, fs)
    const text = file ? fs.read(file) : null
    const connected = text !== null && hasEntry(app, text)
    return {
      id: app.id,
      found: bin !== null || bundle || folder || program,
      connected,
      via: installVia(app, bin, ctx.platform, file !== null && fs.exists(file)),
    }
  })
}

/**
 * Install runs the agent's command when it's found (not on Windows, where scripts need a shell), else edits its file.
 * An agent that has a command of its own gets its file edited only when the file is already there: CalmOS never starts one for it.
 */
export function installVia(app: AgentApp, bin: string | null, platform: Platform, fileThere: boolean): AgentAppState['via'] {
  if (app.install === 'none' || !app.config) return null
  if (app.install === 'cli') return bin && platform !== 'win32' ? 'cli' : fileThere ? 'file' : null
  return 'file'
}

/** Keeps a token out of anything shown or logged. */
export function redact(text: string, token: string): string {
  return token ? text.split(token).join('…') : text
}

export { agentApp }
