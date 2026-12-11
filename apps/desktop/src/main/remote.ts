// The phone remote (`remote` in docs/companion-protocol-remote.md): media
// keys, volume, lock and presentation keys, each a fixed command per system.
// No Electron here, so the mapping can be tested on its own.
import { execFile, spawn, type ChildProcessWithoutNullStreams } from 'node:child_process'
import { accessSync, constants } from 'node:fs'
import { delimiter, join } from 'node:path'
import type { Peer, Wire } from '../core/peer'
import { REMOTE_ACTIONS, type RemoteAction, type RemoteVolume } from '../shared/protocol'

export type Os = 'darwin' | 'win32' | 'linux'

/** One way to do an action. `access`: macOS needs CalmOS allowed under Accessibility for it. */
export type Step =
  | { kind: 'exec'; argv: string[]; access?: boolean }
  /** Windows virtual-key codes pressed in order through the key helper. */
  | { kind: 'keys'; vk: number[] }
  /** Linux without playerctl: the first MPRIS player on the session bus. */
  | { kind: 'mpris'; method: 'PlayPause' | 'Next' | 'Previous' }

export interface Tools {
  has(name: string): boolean
  wayland: boolean
}

const VOLUME_STEP = 6

// macOS: NX_KEYTYPE_PLAY, NX_KEYTYPE_NEXT, NX_KEYTYPE_PREVIOUS, sent as system-defined media key events.
const MAC_MEDIA = { play_pause: 16, next: 17, prev: 18 } as const
// Windows virtual keys.
const VK = { play_pause: 0xb3, next: 0xb0, prev: 0xb1, volume_up: 0xaf, volume_down: 0xae, mute: 0xad, next_page: 0x22, prior_page: 0x21, f5: 0x74, escape: 0x1b } as const

/** JXA that presses one media key the way the keyboard's own keys do. [code] is one of [MAC_MEDIA]. */
export function macMediaScript(code: number): string {
  return [
    "ObjC.import('Cocoa')",
    "ObjC.import('ApplicationServices')",
    'function press(down) {',
    `  var data1 = (${code} << 16) | ((down ? 0xa : 0xb) << 8)`,
    '  var event = $.NSEvent.otherEventWithTypeLocationModifierFlagsTimestampWindowNumberContextSubtypeData1Data2(14, { x: 0, y: 0 }, down ? 0xa00 : 0xb00, 0, 0, $(), 8, data1, -1)',
    '  $.CGEventPost(0, event.CGEvent)',
    '}',
    'press(true)',
    'press(false)',
  ].join('\n')
}

/** Locks at once through the login framework, as the menu bar's Lock Screen does. */
export const MAC_LOCK_SCRIPT = [
  "ObjC.import('Foundation')",
  "var bundle = $.NSBundle.bundleWithPath('/System/Library/PrivateFrameworks/login.framework')",
  'if (!bundle.load) throw new Error("no login framework")',
  "ObjC.bindFunction('SACLockScreenImmediate', ['int', []])",
  'if ($.SACLockScreenImmediate() !== 0) throw new Error("lock refused")',
].join('\n')

const macKey = (code: number): Step => ({
  kind: 'exec',
  argv: ['osascript', '-e', `tell application "System Events" to key code ${code}`],
  access: true,
})

const clampLevel = (level: unknown): number | null => {
  const n = Number(level)
  return Number.isFinite(n) ? Math.max(0, Math.min(100, Math.round(n))) : null
}

/** Ways to do [action] on [os], best first. Empty when this computer cannot do it. */
export function plan(os: Os, action: RemoteAction, tools: Tools, level?: unknown): Step[] {
  if (os === 'darwin') return planMac(action, level)
  if (os === 'win32') return planWindows(action)
  return planLinux(action, tools, level)
}

function planMac(action: RemoteAction, level: unknown): Step[] {
  const osa = (script: string): Step => ({ kind: 'exec', argv: ['osascript', '-e', script] })
  switch (action) {
    case 'play_pause':
    case 'next':
    case 'prev':
      return [{ kind: 'exec', argv: ['osascript', '-l', 'JavaScript', '-e', macMediaScript(MAC_MEDIA[action])], access: true }]
    case 'volume_up':
      return [osa(`set volume output volume ((output volume of (get volume settings)) + ${VOLUME_STEP}) without output muted`)]
    case 'volume_down':
      return [osa(`set volume output volume ((output volume of (get volume settings)) - ${VOLUME_STEP})`)]
    case 'mute':
      return [osa('set volume output muted (not (output muted of (get volume settings)))')]
    case 'volume_set': {
      const value = clampLevel(level)
      return value === null ? [] : [osa(`set volume output volume ${value}`)]
    }
    case 'lock':
      return [
        { kind: 'exec', argv: ['osascript', '-l', 'JavaScript', '-e', MAC_LOCK_SCRIPT] },
        { kind: 'exec', argv: ['osascript', '-e', 'tell application "System Events" to keystroke "q" using {control down, command down}'], access: true },
      ]
    case 'slide_next':
      return [macKey(121)]
    case 'slide_prev':
      return [macKey(116)]
    case 'slides_start':
      // No one key starts a show in every Mac app.
      return []
    case 'slides_end':
      return [macKey(53)]
  }
}

function planWindows(action: RemoteAction): Step[] {
  switch (action) {
    case 'play_pause':
    case 'next':
    case 'prev':
    case 'volume_up':
    case 'volume_down':
    case 'mute':
      return [{ kind: 'keys', vk: [VK[action]] }]
    case 'volume_set':
      return []
    case 'lock':
      return [{ kind: 'exec', argv: ['rundll32.exe', 'user32.dll,LockWorkStation'] }]
    case 'slide_next':
      return [{ kind: 'keys', vk: [VK.next_page] }]
    case 'slide_prev':
      return [{ kind: 'keys', vk: [VK.prior_page] }]
    case 'slides_start':
      return [{ kind: 'keys', vk: [VK.f5] }]
    case 'slides_end':
      return [{ kind: 'keys', vk: [VK.escape] }]
  }
}

const SINK_WP = '@DEFAULT_AUDIO_SINK@'
const SINK_PA = '@DEFAULT_SINK@'

function planLinux(action: RemoteAction, tools: Tools, level: unknown): Step[] {
  const steps: Step[] = []
  const add = (tool: string, ...argv: string[]) => {
    if (tools.has(tool)) steps.push({ kind: 'exec', argv: [tool, ...argv] })
  }
  const media = { play_pause: ['play-pause', 'PlayPause'], next: ['next', 'Next'], prev: ['previous', 'Previous'] } as const
  const keys = { slide_next: 'Next', slide_prev: 'Prior', slides_start: 'F5', slides_end: 'Escape' } as const
  switch (action) {
    case 'play_pause':
    case 'next':
    case 'prev':
      add('playerctl', media[action][0])
      if (tools.has('dbus-send')) steps.push({ kind: 'mpris', method: media[action][1] })
      return steps
    case 'volume_up':
      add('wpctl', 'set-volume', '-l', '1.0', SINK_WP, `${VOLUME_STEP}%+`)
      add('pactl', 'set-sink-volume', SINK_PA, `+${VOLUME_STEP}%`)
      return steps
    case 'volume_down':
      add('wpctl', 'set-volume', SINK_WP, `${VOLUME_STEP}%-`)
      add('pactl', 'set-sink-volume', SINK_PA, `-${VOLUME_STEP}%`)
      return steps
    case 'mute':
      add('wpctl', 'set-mute', SINK_WP, 'toggle')
      add('pactl', 'set-sink-mute', SINK_PA, 'toggle')
      return steps
    case 'volume_set': {
      const value = clampLevel(level)
      if (value === null) return []
      add('wpctl', 'set-volume', SINK_WP, (value / 100).toFixed(2))
      add('pactl', 'set-sink-volume', SINK_PA, `${value}%`)
      return steps
    }
    case 'lock':
      add('loginctl', 'lock-session')
      add('xdg-screensaver', 'lock')
      return steps
    case 'slide_next':
    case 'slide_prev':
    case 'slides_start':
    case 'slides_end':
      if (tools.wayland) add('wtype', '-k', keys[action])
      else add('xdotool', 'key', keys[action])
      return steps
  }
}

/** What to tell the phone when an action has no way on this computer. */
export function missingWords(os: Os, action: RemoteAction, tools: Tools): string {
  if (os === 'darwin' && action === 'slides_start') return 'Start the show on the Mac itself'
  if (os === 'win32' && action === 'volume_set') return 'Windows can only step the volume up or down'
  if (os !== 'linux') return 'Not on this computer'
  if (action === 'play_pause' || action === 'next' || action === 'prev') return 'Install playerctl on this computer'
  if (action === 'lock') return 'This computer has no loginctl or xdg-screensaver to lock it'
  if (action.startsWith('slide')) return tools.wayland ? 'Install wtype on this computer for slides' : 'Install xdotool on this computer for slides'
  return 'Install PipeWire (wpctl) or PulseAudio (pactl) on this computer'
}

/** Commands that read the output volume, and how to read their answers. Null where it cannot be read cheaply. */
export function volumeProbe(os: Os, tools: Tools): { argv: string[][]; read: (outputs: string[]) => RemoteVolume } | null {
  if (os === 'darwin') {
    return { argv: [['osascript', '-e', 'get volume settings']], read: ([out]) => parseMacVolume(out ?? '') }
  }
  if (os !== 'linux') return null
  if (tools.has('wpctl')) return { argv: [['wpctl', 'get-volume', SINK_WP]], read: ([out]) => parseWpctl(out ?? '') }
  if (tools.has('pactl')) {
    return {
      argv: [
        ['pactl', 'get-sink-volume', SINK_PA],
        ['pactl', 'get-sink-mute', SINK_PA],
      ],
      read: ([volume, mute]) => parsePactl(volume ?? '', mute ?? ''),
    }
  }
  return null
}

/** "output volume:50, input volume:75, alert volume:100, output muted:false" */
export function parseMacVolume(text: string): RemoteVolume {
  const volume = /output volume:(\d+)/.exec(text)
  const muted = /output muted:(true|false)/.exec(text)
  return {
    ...(volume ? { volume: Math.min(100, Number(volume[1])) } : {}),
    ...(muted ? { muted: muted[1] === 'true' } : {}),
  }
}

/** "Volume: 0.40" or "Volume: 0.40 [MUTED]" */
export function parseWpctl(text: string): RemoteVolume {
  const match = /Volume:\s*([\d.]+)/.exec(text)
  if (!match) return {}
  return { volume: Math.min(100, Math.round(Number(match[1]) * 100)), muted: /\[MUTED\]/.test(text) }
}

/** "Volume: front-left: 26214 /  40% / ..." and "Mute: no" */
export function parsePactl(volume: string, mute: string): RemoteVolume {
  const level = /\/\s*(\d+)%/.exec(volume)
  const muted = /Mute:\s*(yes|no)/.exec(mute)
  return {
    ...(level ? { volume: Math.min(100, Number(level[1])) } : {}),
    ...(muted ? { muted: muted[1] === 'yes' } : {}),
  }
}

/** The first MPRIS player name in `dbus-send ... ListNames` output. */
export function firstMprisPlayer(listNames: string): string | null {
  const match = /"(org\.mpris\.MediaPlayer2\.[^"]+)"/.exec(listNames)
  return match ? match[1] : null
}

/** Actions this computer can do with the tools it has. */
export function available(os: Os, tools: Tools): RemoteAction[] {
  return REMOTE_ACTIONS.filter((action) => plan(os, action, tools, 50).length > 0)
}

// ---- running -------------------------------------------------------------

const toolCache = new Map<string, boolean>()

/** Looks for [name] on PATH once per run. */
export const systemTools: Tools = {
  has(name) {
    const known = toolCache.get(name)
    if (known !== undefined) return known
    const found = (process.env.PATH ?? '')
      .split(delimiter)
      .filter(Boolean)
      .some((dir) => {
        try {
          accessSync(join(dir, name), constants.X_OK)
          return true
        } catch {
          return false
        }
      })
    toolCache.set(name, found)
    return found
  },
  get wayland() {
    return process.env.XDG_SESSION_TYPE === 'wayland' || !!process.env.WAYLAND_DISPLAY
  },
}

function run(argv: string[], timeout = 5000): Promise<string> {
  return new Promise((resolve, reject) => {
    execFile(argv[0], argv.slice(1), { timeout, windowsHide: true }, (error, stdout) => (error ? reject(error) : resolve(String(stdout))))
  })
}

/**
 * Windows: one PowerShell kept open while the remote is in use, so a tap
 * does not wait for PowerShell to start. It reads lines of hex virtual-key
 * codes from fixed tables above, never anything from the phone.
 */
const KEY_HELPER = `
Add-Type -Namespace CalmOS -Name Keys -MemberDefinition '[DllImport("user32.dll")] public static extern void keybd_event(byte bVk, byte bScan, uint dwFlags, UIntPtr dwExtraInfo);'
[Console]::Out.WriteLine('READY')
while ($null -ne ($line = [Console]::In.ReadLine())) {
  foreach ($k in $line.Split(' ')) {
    if ($k -notmatch '^[0-9a-f]{2}$') { continue }
    $v = [Convert]::ToByte($k, 16)
    [CalmOS.Keys]::keybd_event($v, 0, 1, [UIntPtr]::Zero)
    [CalmOS.Keys]::keybd_event($v, 0, 3, [UIntPtr]::Zero)
  }
  [Console]::Out.WriteLine('DONE')
}
`

/** Arguments that run [script] in Windows PowerShell without a profile or a window. */
export function powershellArgs(script: string): string[] {
  return ['-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-EncodedCommand', Buffer.from(script, 'utf16le').toString('base64')]
}

class KeyHelper {
  private child: ChildProcessWithoutNullStreams | null = null
  private buffer = ''
  private waiting: ((ok: boolean) => void)[] = []
  private idle: ReturnType<typeof setTimeout> | null = null

  press(vk: number[]): Promise<boolean> {
    const child = this.child ?? this.start()
    if (this.idle) clearTimeout(this.idle)
    this.idle = setTimeout(() => this.stop(), 120_000)
    return new Promise((resolve) => {
      const timer = setTimeout(() => {
        this.waiting = this.waiting.filter((w) => w !== done)
        resolve(false)
      }, 8000)
      const done = (ok: boolean) => {
        clearTimeout(timer)
        resolve(ok)
      }
      this.waiting.push(done)
      child.stdin.write(vk.map((v) => v.toString(16).padStart(2, '0')).join(' ') + '\n')
    })
  }

  private start(): ChildProcessWithoutNullStreams {
    const child = spawn('powershell.exe', powershellArgs(KEY_HELPER), { windowsHide: true })
    this.child = child
    this.buffer = ''
    child.stdout.setEncoding('utf8')
    child.stdout.on('data', (text: string) => {
      this.buffer += text
      let at: number
      while ((at = this.buffer.indexOf('\n')) >= 0) {
        const line = this.buffer.slice(0, at).trim()
        this.buffer = this.buffer.slice(at + 1)
        if (line === 'DONE') this.waiting.shift()?.(true)
      }
    })
    const gone = () => {
      if (this.child === child) this.child = null
      for (const w of this.waiting.splice(0)) w(false)
    }
    child.on('exit', gone)
    child.on('error', gone)
    child.stdin.on('error', () => {})
    return child
  }

  stop() {
    if (this.idle) clearTimeout(this.idle)
    this.idle = null
    this.child?.kill()
    this.child = null
  }
}

const keyHelper = new KeyHelper()

async function runStep(step: Step): Promise<boolean> {
  try {
    if (step.kind === 'exec') {
      await run(step.argv)
      return true
    }
    if (step.kind === 'keys') return await keyHelper.press(step.vk)
    const names = await run(['dbus-send', '--session', '--print-reply', '--dest=org.freedesktop.DBus', '/org/freedesktop/DBus', 'org.freedesktop.DBus.ListNames'])
    const player = firstMprisPlayer(names)
    if (!player) return false
    await run(['dbus-send', '--session', '--type=method_call', `--dest=${player}`, '/org/mpris/MediaPlayer2', `org.mpris.MediaPlayer2.Player.${step.method}`])
    return true
  } catch {
    return false
  }
}

export async function readVolume(os: Os, tools: Tools = systemTools): Promise<RemoteVolume> {
  const probe = volumeProbe(os, tools)
  if (!probe) return {}
  try {
    return probe.read(await Promise.all(probe.argv.map((argv) => run(argv, 3000))))
  } catch {
    return {}
  }
}

export interface RemoteContext {
  os: Os
  /** The Let phone control this computer switch. */
  enabled: boolean
  /** macOS: whether CalmOS may press keys (Accessibility). Asks the system to prompt when [prompt]. */
  trusted(prompt: boolean): boolean
  tools?: Tools
}

export class RemoteError extends Error {
  constructor(
    readonly code: 'denied' | 'unsupported' | 'failed',
    message: string,
  ) {
    super(message)
  }
}

const isAction = (value: unknown): value is RemoteAction => typeof value === 'string' && (REMOTE_ACTIONS as readonly string[]).includes(value)

/** macOS: the system's Accessibility prompt is asked for once per run, however often the phone taps. */
let accessPrompted = false

/** Runs one action: the first way that works. Throws [RemoteError]. */
export async function perform(context: RemoteContext, action: RemoteAction, level?: unknown): Promise<RemoteVolume> {
  const tools = context.tools ?? systemTools
  const steps = plan(context.os, action, tools, level)
  if (!steps.length) throw new RemoteError('unsupported', missingWords(context.os, action, tools))
  let needAccess = false
  for (const step of steps) {
    if (step.kind === 'exec' && step.access && !context.trusted(false)) {
      needAccess = true
      continue
    }
    if (await runStep(step)) {
      const volumeAction = action === 'volume_up' || action === 'volume_down' || action === 'mute' || action === 'volume_set'
      return volumeAction ? readVolume(context.os, tools) : {}
    }
  }
  if (needAccess) {
    if (!accessPrompted) {
      accessPrompted = true
      context.trusted(true)
    }
    throw new RemoteError('denied', 'Allow CalmOS under Privacy & Security > Accessibility on the Mac, then try again')
  }
  throw new RemoteError('failed', 'The computer could not do that')
}

/** Locks this computer, for nearby. False when nothing worked. */
export async function lockComputer(context: RemoteContext): Promise<boolean> {
  try {
    await perform({ ...context, enabled: true }, 'lock')
    return true
  } catch {
    return false
  }
}

/**
 * Requests from the phone being worked on at once. Each starts a process, so
 * a phone sending a flood cannot pile up hundreds of them; a person tapping
 * never comes near this.
 */
export const MAX_REMOTE_IN_FLIGHT = 4
let inFlight = 0

/** Answers `remote.state` and `remote.control` from the phone. */
export async function handleRemote(peer: Peer, message: Wire, context: RemoteContext) {
  if (typeof message.id !== 'number') return
  const id = message.id
  if (!context.enabled) {
    peer.replyError(id, 'denied', 'Phone control is off on this computer')
    return
  }
  if (inFlight >= MAX_REMOTE_IN_FLIGHT) {
    peer.replyError(id, 'failed', 'The computer is busy, try again')
    return
  }
  inFlight++
  const tools = context.tools ?? systemTools
  try {
    if (message.t === 'remote.state') {
      peer.reply(id, { actions: available(context.os, tools), ...(await readVolume(context.os, tools)) })
      return
    }
    if (!isAction(message.action)) throw new RemoteError('unsupported', 'This computer does not know that')
    peer.reply(id, await perform(context, message.action, message.level))
  } catch (error) {
    if (error instanceof RemoteError) peer.replyError(id, error.code, error.message)
    else peer.replyError(id, 'failed', 'The computer could not do that')
  } finally {
    inFlight--
  }
}

export function stopRemote() {
  keyHelper.stop()
}
