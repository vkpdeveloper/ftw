import { globalShortcut } from 'electron'
import { execFile } from 'node:child_process'
import { readFile } from 'node:fs/promises'
import { homedir } from 'node:os'
import { join } from 'node:path'
import type { OsName } from '../shared/bridge'
import {
  refusal,
  sameShortcut,
  SHORTCUT_IDS,
  type Holder,
  type SetShortcutOutcome,
  type ShortcutId,
  type ShortcutState,
} from '../shared/shortcuts'
import { findHolder, parsePlistXml, parseSkhd, systemShortcuts, type ClashInputs, type SystemShortcut } from './hotkeys'

const os: OsName = process.platform === 'darwin' ? 'darwin' : process.platform === 'win32' ? 'win32' : 'linux'

function run(cmd: string, args: string[]): Promise<string | null> {
  return new Promise((resolve) => {
    execFile(cmd, args, { timeout: 3000, maxBuffer: 8 * 1024 * 1024 }, (error, stdout) => resolve(error ? null : stdout))
  })
}

/** The macOS system shortcuts switched on now, read fresh each time. */
async function macSystemShortcuts(): Promise<SystemShortcut[]> {
  let xml = await run('defaults', ['export', 'com.apple.symbolichotkeys', '-'])
  if (!xml) xml = await run('plutil', ['-convert', 'xml1', '-o', '-', join(homedir(), 'Library/Preferences/com.apple.symbolichotkeys.plist')])
  let plist: unknown = null
  try {
    plist = xml ? parsePlistXml(xml) : null
  } catch {
    plist = null
  }
  return systemShortcuts(plist)
}

/** Where skhd looks for its config; every one that exists is read. */
function skhdPaths(): string[] {
  const home = homedir()
  const xdg = process.env.XDG_CONFIG_HOME
  return [...new Set([...(xdg ? [join(xdg, 'skhd', 'skhdrc')] : []), join(home, '.config', 'skhd', 'skhdrc'), join(home, '.skhdrc')])]
}

const tilde = (path: string) => {
  const home = homedir()
  return path.startsWith(`${home}/`) ? `~${path.slice(home.length)}` : path
}

async function skhdConfigs(): Promise<ClashInputs['skhd']> {
  const found: ClashInputs['skhd'] = []
  for (const path of skhdPaths()) {
    const text = await readFile(path, 'utf8').catch(() => null)
    if (text !== null) found.push({ path: tilde(path), bindings: parseSkhd(text) })
  }
  return found
}

/**
 * CalmOS's global shortcuts, each registered on its own: Ask and the other
 * actions. A shortcut is checked against the system, the skhd config and
 * the other actions before it is saved, then registered; the system can
 * still refuse it when another app holds it.
 */
export class ShortcutRegistry {
  /** What each action is registered as now. */
  private active = new Map<ShortcutId, string>()
  /** Why a shortcut that is set is not working. */
  private notes = new Map<ShortcutId, string>()
  /** While Settings records a shortcut, the others step aside so their keys reach the recorder. */
  private paused = false
  private pauseTimer: ReturnType<typeof setTimeout> | undefined

  constructor(private handlers: Record<ShortcutId, () => void>) {}

  /** The accelerator [id] is registered as, or undefined. */
  registered(id: ShortcutId): string | undefined {
    return this.active.get(id)
  }

  /** Each shortcut for Settings; [setting] says what it is set to and what Reset would put back. */
  states(setting: (id: ShortcutId) => Pick<ShortcutState, 'accelerator' | 'default' | 'atDefault'>): Record<ShortcutId, ShortcutState> {
    const out = {} as Record<ShortcutId, ShortcutState>
    for (const id of SHORTCUT_IDS) {
      const note = this.notes.get(id)
      out[id] = { ...setting(id), on: this.active.has(id), ...(note ? { note } : {}) }
    }
    return out
  }

  /** Registers for real; while paused it only tests that the system takes it, and lets go again. */
  private register(id: ShortcutId, accelerator: string): boolean {
    let ok = false
    try {
      ok = globalShortcut.register(accelerator, () => this.handlers[id]())
    } catch {
      ok = false
    }
    if (ok && this.paused) this.unregister(accelerator, true)
    return ok
  }

  private unregister(accelerator: string, always = false) {
    if (this.paused && !always) return
    try {
      globalShortcut.unregister(accelerator)
    } catch {
      // Never registered.
    }
  }

  /** Who holds [accelerator] besides [id], from everything that can be read. */
  async check(id: ShortcutId, accelerator: string, own: Partial<Record<ShortcutId, string>>): Promise<Holder | null> {
    const mac = os === 'darwin'
    const [system, skhd] = mac ? await Promise.all([macSystemShortcuts(), skhdConfigs()]) : [[], []]
    return findHolder(id, accelerator, { os, own, system, skhd })
  }

  /**
   * Sets [id] to [accelerator], or turns it off with ''. Refused, with the
   * reason, when something else holds it; the old one stays then.
   */
  async set(id: ShortcutId, accelerator: string, own: Partial<Record<ShortcutId, string>>): Promise<SetShortcutOutcome> {
    const old = this.active.get(id)
    if (!accelerator) {
      if (old) this.unregister(old)
      this.active.delete(id)
      this.notes.delete(id)
      return { ok: true }
    }
    if (old && sameShortcut(old, accelerator, os)) return { ok: true }
    const holder = await this.check(id, accelerator, own)
    if (holder) return { ok: false, reason: refusal(holder, os) }
    if (old) this.unregister(old)
    this.active.delete(id)
    if (!this.register(id, accelerator)) {
      if (old && this.register(id, old)) this.active.set(id, old)
      return { ok: false, reason: refusal({ kind: 'taken' }, os) }
    }
    this.active.set(id, accelerator)
    this.notes.delete(id)
    return { ok: true }
  }

  /**
   * Registers every shortcut from scratch, as at launch. [fullCheck] ids
   * (defaults never chosen by the person) are checked like a new one first;
   * the rest only need the system to take them. What fails stays off, with
   * a note saying why.
   */
  async applyAll(configured: (id: ShortcutId) => string, fullCheck: (id: ShortcutId) => boolean): Promise<void> {
    if (!this.paused) globalShortcut.unregisterAll()
    this.active.clear()
    this.notes.clear()
    const own = Object.fromEntries(SHORTCUT_IDS.map((id) => [id, configured(id)])) as Record<ShortcutId, string>
    // Everything the person chose first, so a default never takes their keys.
    const order = [...SHORTCUT_IDS].sort((a, b) => Number(fullCheck(a)) - Number(fullCheck(b)))
    for (const id of order) {
      const accelerator = own[id]
      if (!accelerator) continue
      if (fullCheck(id)) {
        const holder = await this.check(id, accelerator, own)
        if (holder) {
          this.notes.set(id, `Couldn't set it. ${refusal(holder, os)}`)
          continue
        }
      }
      if (this.register(id, accelerator)) this.active.set(id, accelerator)
      else this.notes.set(id, `Couldn't set it. ${refusal({ kind: 'taken' }, os)}`)
    }
  }

  /** Lets every key through to Settings while it records, for at most a minute. */
  pause(on: boolean) {
    clearTimeout(this.pauseTimer)
    if (on === this.paused) {
      if (on) this.pauseTimer = setTimeout(() => this.pause(false), 60_000)
      return
    }
    if (on) {
      globalShortcut.unregisterAll()
      this.paused = true
      this.pauseTimer = setTimeout(() => this.pause(false), 60_000)
      return
    }
    this.paused = false
    for (const [id, accelerator] of [...this.active]) {
      if (!this.register(id, accelerator)) {
        this.active.delete(id)
        this.notes.set(id, `Couldn't set it. ${refusal({ kind: 'taken' }, os)}`)
      }
    }
  }
}
