// Install and Remove for coding agents (Settings > AI agents): runs the agent's own command, or edits its own settings file.
// Only agents in shared/agentapps.ts and only their own files: no path or command ever comes from a window.
// Files: follows links to the real file, keeps a .calmos.bak copy, writes a temporary file and renames it over. Tokens are never logged.

import { execFile } from 'node:child_process'
import { randomBytes } from 'node:crypto'
import { copyFileSync, existsSync, mkdirSync, readdirSync, readFileSync, realpathSync, renameSync, statSync, unlinkSync, writeFileSync } from 'node:fs'
import { homedir } from 'node:os'
import { dirname } from 'node:path'
import { agentApp, cliSteps, configLabel, formerConfigPath, type AgentAppId, type Platform } from '../../shared/agentapps'
import type { AgentAppState, AgentInstallOutcome } from '../../shared/bridge'
import { configPath, detectApps, findBin, hasEntry, installVia, redact, searchDirs, withEntry, withoutEntry, type AgentCtx, type DetectFs } from './agentconfig'

/** Settings files bigger than this are left alone. */
const MAX_FILE = 20 * 1024 * 1024
const RUN_MS = 30_000

export interface RunResult {
  code: number | null
  stdout: string
  stderr: string
}
export type Runner = (bin: string, args: string[], env: Record<string, string | undefined>) => Promise<RunResult>

export interface InstallDeps {
  ctx: AgentCtx
  fs: DetectFs
  run: Runner
}

export const realFs: DetectFs = {
  exists: (path) => existsSync(path),
  list: (path) => {
    try {
      return readdirSync(path)
    } catch {
      return []
    }
  },
  read: (path) => {
    try {
      if (statSync(path).size > MAX_FILE) return null
      return readFileSync(path, 'utf8')
    } catch {
      return null
    }
  },
}

/** This computer, as detection sees it. */
export function realCtx(): AgentCtx {
  const platform: Platform = process.platform === 'win32' ? 'win32' : process.platform === 'darwin' ? 'darwin' : 'linux'
  const etcPaths: string[] = []
  if (platform === 'darwin') {
    const files = ['/etc/paths', ...realFs.list('/etc/paths.d').map((name) => `/etc/paths.d/${name}`)]
    for (const file of files) etcPaths.push(...(realFs.read(file) ?? '').split('\n').map((line) => line.trim()).filter((line) => line.startsWith('/')))
  }
  return { home: homedir(), platform, env: { ...process.env }, appData: process.env.APPDATA, localAppData: process.env.LOCALAPPDATA, etcPaths }
}

/** Runs a command with its arguments as a list (no shell), a fuller PATH, and a time limit. */
export const runFile: Runner = (bin, args, env) =>
  new Promise((resolve) => {
    execFile(bin, args, { env, timeout: RUN_MS, windowsHide: true, maxBuffer: 1024 * 1024 }, (error, stdout, stderr) => {
      // A number is the exit code; a word such as ENOENT means it never ran.
      const raw: unknown = error ? (error as { code?: unknown }).code : 0
      const code = typeof raw === 'number' ? raw : 1
      resolve({ code, stdout: String(stdout ?? ''), stderr: String(stderr ?? '') })
    })
  })

export const realDeps = (): InstallDeps => ({ ctx: realCtx(), fs: realFs, run: runFile })

export function listAgentApps(deps: Pick<InstallDeps, 'ctx' | 'fs'> = realDeps()): AgentAppState[] {
  return detectApps(deps.ctx, deps.fs)
}

const firstLine = (text: string) =>
  text
    .split('\n')
    .map((line) => line.trim())
    .find((line) => line.length > 0)
    ?.slice(0, 200) ?? ''

type Edit = { changed: boolean } | { error: string }

/** Reads the real file behind [path], changes it with [change], and saves it safely. Nothing is written when nothing changes. */
export function editFile(path: string, change: (text: string) => string): Edit {
  let real = path
  let existed = false
  let mode = 0o600
  let text = ''
  try {
    if (existsSync(path)) {
      real = realpathSync(path)
      const stat = statSync(real)
      if (!stat.isFile()) return { error: 'it isn’t a file' }
      if (stat.size > MAX_FILE) return { error: 'it’s too big to edit' }
      existed = true
      mode = stat.mode & 0o777
      text = readFileSync(real, 'utf8')
    }
  } catch {
    return { error: 'it couldn’t be read' }
  }
  let next: string
  try {
    next = change(text)
  } catch {
    return { error: 'CalmOS couldn’t read it safely, so it was left as it is' }
  }
  if (next === text) return { changed: false }
  const temp = `${real}.calmos-${randomBytes(4).toString('hex')}.tmp`
  try {
    mkdirSync(dirname(real), { recursive: true, mode: 0o700 })
    if (existed) copyFileSync(real, `${real}.calmos.bak`)
    writeFileSync(temp, next, { mode })
    renameSync(temp, real)
    return { changed: true }
  } catch (error) {
    try {
      unlinkSync(temp)
    } catch {
      // Never made.
    }
    const code = (error as NodeJS.ErrnoException).code
    return { error: code === 'EACCES' || code === 'EPERM' ? 'CalmOS isn’t allowed to change it' : 'it couldn’t be saved' }
  }
}

/** Adds the server with this key to the agent: its own command when found, else its settings file. */
export async function installAgentApp(id: AgentAppId, token: string, url: string, deps: InstallDeps): Promise<AgentInstallOutcome> {
  const app = agentApp(id)
  const dirs = searchDirs(deps.ctx, deps.fs)
  const steps = cliSteps(id, url, token)
  const bin = steps ? findBin(steps.bin, dirs, deps.ctx, deps.fs) : null
  const path = configPath(app, deps.ctx, deps.fs)
  const via = installVia(app, bin, deps.ctx.platform, path !== null && deps.fs.exists(path))
  if (via === 'cli' && steps && bin) {
    const env = { ...deps.ctx.env, PATH: dirs.join(':') }
    await deps.run(bin, steps.remove, env)
    const result = await deps.run(bin, steps.add, env)
    if (result.code === 0) return { ok: true, message: `Added to ${app.name}. ${app.after}` }
    const why = redact(firstLine(result.stderr) || firstLine(result.stdout), token)
    return { ok: false, message: why ? `${app.name} didn’t add it: ${why}` : `${app.name} didn’t add it. Try the command or the prompt instead.` }
  }
  if (via === 'file' && app.config && path) {
    const edit = editFile(path, (text) => withEntry(app, text, url, token))
    const where = configLabel(app.config, deps.ctx.platform)
    if ('error' in edit) return { ok: false, message: `Couldn’t add it to ${where}: ${edit.error}. The command and the prompt still work.` }
    return { ok: true, message: `Added to ${app.name}. ${app.after}` }
  }
  if (steps && !bin) return { ok: false, message: `CalmOS can’t find the ${steps.bin} command. Run the command below in a terminal, or copy the prompt into ${app.name}.` }
  return { ok: false, message: `${app.name} sets this up itself: copy the prompt into it.` }
}

/** Takes CalmOS out of the agent's settings. */
export async function uninstallAgentApp(id: AgentAppId, deps: InstallDeps): Promise<AgentInstallOutcome> {
  const app = agentApp(id)
  const path = configPath(app, deps.ctx, deps.fs)
  const text = path ? deps.fs.read(path) : null
  const listed = text !== null && hasEntry(app, text)
  const dirs = searchDirs(deps.ctx, deps.fs)
  const steps = cliSteps(id, '', '')
  const bin = steps ? findBin(steps.bin, dirs, deps.ctx, deps.fs) : null
  const via = installVia(app, bin, deps.ctx.platform, text !== null)
  if (via === 'cli' && steps && bin) {
    if (path && text !== null && !listed) return { ok: true, message: `${app.name} didn’t have CalmOS.` }
    const result = await deps.run(bin, steps.remove, { ...deps.ctx.env, PATH: dirs.join(':') })
    if (result.code === 0) return { ok: true, message: `Removed from ${app.name}.` }
    return { ok: false, message: `${app.name} didn’t remove it. Run ${steps.bin} mcp remove calmos to take it out.` }
  }
  if (via === 'file' && app.config && path) {
    // A renamed agent may still have CalmOS in its old file (Windsurf's, for Devin Desktop): take that out too.
    const former = formerConfigPath(app.config, deps.ctx)
    const formerText = former ? deps.fs.read(former) : null
    const formerEdit = former && formerText !== null && hasEntry(app, formerText) ? editFile(former, (current) => withoutEntry(app, current)) : null
    if (formerEdit && 'error' in formerEdit) return { ok: false, message: `Couldn’t change ${former}: ${formerEdit.error}.` }
    if (!listed) return formerEdit ? { ok: true, message: `Removed from ${app.name}.` } : { ok: true, message: `${app.name} didn’t have CalmOS.` }
    const edit = editFile(path, (current) => withoutEntry(app, current))
    if ('error' in edit) return { ok: false, message: `Couldn’t change ${configLabel(app.config, deps.ctx.platform)}: ${edit.error}.` }
    return { ok: true, message: `Removed from ${app.name}.` }
  }
  return { ok: false, message: `Remove CalmOS in ${app.name}’s own settings.` }
}
