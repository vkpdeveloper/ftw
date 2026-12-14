import { powerMonitor } from 'electron'
import { execFile, spawn, type ChildProcess } from 'node:child_process'
import type { DesktopDay } from '../shared/bridge'
import { freshSampleDue, parseLsappinfo, type FrontApp } from './activitycore'
import { readJson, writeJson } from './store'

export type { FrontApp } from './activitycore'

const IDLE_LIMIT_S = 120
const KEEP_DAYS = 35

function run(cmd: string, args: string[]): Promise<string> {
  return new Promise((resolve) => {
    execFile(cmd, args, { timeout: 3000 }, (error, stdout) => resolve(error ? '' : stdout))
  })
}

/**
 * The app behind each application serial number (ASN) seen in front. An ASN
 * names one run of one app, so its name and pid never change: while the
 * same app stays in front, one `lsappinfo front` is all a sample runs.
 */
const macApps = new Map<string, FrontApp>()

async function macFront(): Promise<FrontApp | null> {
  const asn = (await run('lsappinfo', ['front'])).trim()
  if (!asn) return null
  const known = macApps.get(asn)
  if (known) return known
  const app = parseLsappinfo(await run('lsappinfo', ['info', '-only', 'name', '-only', 'pid', asn]))
  if (!app) return null
  if (macApps.size >= 64) macApps.clear()
  macApps.set(asn, app)
  return app
}

function findFocused(node: unknown): { name: string; pid: number } | null {
  if (!node || typeof node !== 'object') return null
  const n = node as { focused?: boolean; app_id?: string | null; pid?: number; window_properties?: { class?: string }; nodes?: unknown[]; floating_nodes?: unknown[] }
  if (n.focused && n.pid) return { name: n.app_id ?? n.window_properties?.class ?? 'Unknown', pid: n.pid }
  for (const child of [...(n.nodes ?? []), ...(n.floating_nodes ?? [])]) {
    const hit = findFocused(child)
    if (hit) return hit
  }
  return null
}

async function linuxFront(): Promise<FrontApp | null> {
  const env = process.env
  if (env.HYPRLAND_INSTANCE_SIGNATURE) {
    try {
      const w = JSON.parse(await run('hyprctl', ['activewindow', '-j'])) as { class?: string; pid?: number }
      return w.class && w.pid ? { name: w.class, pid: w.pid } : null
    } catch {
      return null
    }
  }
  if (env.SWAYSOCK) {
    try {
      return findFocused(JSON.parse(await run('swaymsg', ['-t', 'get_tree'])))
    } catch {
      return null
    }
  }
  if (env.XDG_SESSION_TYPE === 'wayland' && /kde/i.test(env.XDG_CURRENT_DESKTOP ?? '')) {
    const out = await run('kdotool', ['getactivewindow', 'getwindowclassname', 'getwindowpid'])
    const [name, pid] = out.trim().split('\n')
    return name && Number(pid) ? { name, pid: Number(pid) } : null
  }
  if (env.DISPLAY) {
    const id = (await run('xprop', ['-root', '_NET_ACTIVE_WINDOW'])).match(/# (0x[0-9a-f]+)/i)?.[1]
    if (!id || id === '0x0') return null
    const props = await run('xprop', ['-id', id, 'WM_CLASS', '_NET_WM_PID'])
    const name = props.match(/WM_CLASS\(STRING\) = "[^"]*", "([^"]+)"/)?.[1]
    const pid = Number(props.match(/_NET_WM_PID\(CARDINAL\) = (\d+)/)?.[1])
    return name && pid ? { name, pid } : null
  }
  return null
}

/** Windows: one long-running PowerShell that prints the foreground app every 2 s. Not tested. */
let winWatcher: ChildProcess | null = null
let winLatest: FrontApp | null = null
function windowsFront(): FrontApp | null {
  if (!winWatcher) {
    const script = `
Add-Type @"
using System; using System.Runtime.InteropServices;
public class Fg { [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
[DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr h, out uint p); }
"@
while ($true) { $p = 0; [void][Fg]::GetWindowThreadProcessId([Fg]::GetForegroundWindow(), [ref]$p)
  $proc = Get-Process -Id $p -ErrorAction SilentlyContinue
  if ($proc) { $n = $proc.MainModule.FileVersionInfo.FileDescription; if (-not $n) { $n = $proc.ProcessName }; Write-Output "$p|$n" }
  Start-Sleep -Seconds 2 }`
    winWatcher = spawn('powershell.exe', ['-NoProfile', '-NonInteractive', '-Command', script], { windowsHide: true })
    winWatcher.stdout?.on('data', (data: Buffer) => {
      const line = data.toString().trim().split('\n').at(-1) ?? ''
      const [pid, name] = line.split('|')
      if (Number(pid) && name) winLatest = { name: name.trim(), pid: Number(pid) }
    })
    winWatcher.on('exit', () => (winWatcher = null))
  }
  return winLatest
}

export function frontApp(): Promise<FrontApp | null> {
  if (process.platform === 'darwin') return macFront()
  if (process.platform === 'linux') return linuxFront()
  if (process.platform === 'win32') return Promise.resolve(windowsFront())
  return Promise.resolve(null)
}

/** Why tracking or blocking may not work here, in plain words, or undefined. */
export function activityNote(): string | undefined {
  if (process.platform !== 'linux') return undefined
  const env = process.env
  if (env.XDG_SESSION_TYPE !== 'wayland') return undefined
  if (env.HYPRLAND_INSTANCE_SIGNATURE || env.SWAYSOCK) return undefined
  if (/kde/i.test(env.XDG_CURRENT_DESKTOP ?? '')) return 'On KDE Wayland, computer time and app blocking need kdotool installed.'
  return 'This desktop does not tell apps which window is in front, so computer time and app blocking are off here.'
}

type Usage = Record<string, Record<string, number>> // date -> app -> seconds

const localDate = (time = Date.now()) => {
  const d = new Date(time)
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`
}

/**
 * Samples the app in front and adds up time per app per day, skipping idle
 * and locked time. Kept only on this computer.
 */
export class ActivityTracker {
  private usage: Usage = readJson<Usage>('screentime.json', {})
  private last = Date.now()
  private locked = false
  private timer: ReturnType<typeof setInterval> | null = null
  private dirty = 0
  /** The app read last, and when; reused while nobody is at the keys. */
  private previous: FrontApp | null = null
  private previousAt = 0
  /** Called with each sample, for deep mode app blocking. */
  onSample: (app: FrontApp) => void = () => {}

  start(intervalMs = 5000) {
    powerMonitor.on('lock-screen', () => (this.locked = true))
    powerMonitor.on('unlock-screen', () => (this.locked = false))
    this.timer = setInterval(() => void this.sample(), intervalMs)
  }

  setInterval(intervalMs: number) {
    if (this.timer) clearInterval(this.timer)
    this.timer = setInterval(() => void this.sample(), intervalMs)
  }

  private async sample() {
    const now = Date.now()
    const elapsed = Math.min((now - this.last) / 1000, 10)
    this.last = now
    const idleS = powerMonitor.getSystemIdleTime()
    if (this.locked || idleS >= IDLE_LIMIT_S) {
      this.previous = null
      return
    }
    let app: FrontApp | null
    if (freshSampleDue(idleS, now - this.previousAt, !!this.previous)) {
      app = await frontApp()
      this.previous = app
      this.previousAt = now
      if (!app) return
      this.onSample(app)
    } else {
      // Nobody at the keys: the same app is still in front, counted without asking again (and not handed to deep mode twice).
      app = this.previous
      if (!app) return
    }
    const day = (this.usage[localDate(now)] ??= {})
    day[app.name] = (day[app.name] ?? 0) + elapsed
    if (++this.dirty >= 12) this.flush()
  }

  flush() {
    this.dirty = 0
    const cutoff = localDate(Date.now() - KEEP_DAYS * 86_400_000)
    for (const date of Object.keys(this.usage)) if (date < cutoff) delete this.usage[date]
    writeJson('screentime.json', this.usage)
  }

  days(count: number): DesktopDay[] {
    const out: DesktopDay[] = []
    for (let i = count - 1; i >= 0; i--) {
      const date = localDate(Date.now() - i * 86_400_000)
      const apps = Object.entries(this.usage[date] ?? {})
        .map(([name, seconds]) => ({ name, minutes: Math.round(seconds / 60) }))
        .filter((a) => a.minutes > 0)
        .sort((a, b) => b.minutes - a.minutes)
      out.push({ date, apps })
    }
    return out
  }

  /** Apps seen on this computer lately, most used first, for the block list. */
  knownApps(): string[] {
    const totals = new Map<string, number>()
    for (const day of Object.values(this.usage)) {
      for (const [name, seconds] of Object.entries(day)) totals.set(name, (totals.get(name) ?? 0) + seconds)
    }
    return [...totals.entries()].sort((a, b) => b[1] - a[1]).map(([name]) => name)
  }

  stop() {
    if (this.timer) clearInterval(this.timer)
    winWatcher?.kill()
    this.flush()
  }
}
