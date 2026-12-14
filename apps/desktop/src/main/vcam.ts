import { execFile, spawn, type ChildProcess } from 'node:child_process'
import { accessSync, constants, existsSync, readdirSync, readFileSync, realpathSync } from 'node:fs'
import { join, posix } from 'node:path'
import type { VirtualCameraStatus } from '../shared/bridge'
import { parameterSets, type AccessUnit } from '../shared/video'

// The phone camera as a camera that meeting apps can pick. Only Linux can do
// this without a signed driver: a v4l2loopback device, fed by ffmpeg. CalmOS
// never loads the module or installs anything; it shows the command instead.

/** The label CalmOS suggests for its loopback device, so it can find it again. */
export const LOOPBACK_LABEL = 'CalmOS phone camera'

export const SETUP_COMMAND = `sudo modprobe v4l2loopback devices=1 video_nr=10 card_label="${LOOPBACK_LABEL}" exclusive_caps=1`

export interface LoopbackDevice {
  /** /dev/videoN */
  path: string
  name: string
}

const SYS = '/sys/class/video4linux'

/** Virtual video devices; v4l2loopback ones live under /devices/virtual, real cameras under a bus. */
export function findLoopbacks(root = SYS, dev = '/dev'): LoopbackDevice[] {
  if (!existsSync(root)) return []
  const found: LoopbackDevice[] = []
  for (const entry of readdirSync(root).sort(byNumber)) {
    if (!/^video\d+$/.test(entry)) continue
    let real = ''
    try {
      real = realpathSync(join(root, entry))
    } catch {
      continue
    }
    if (!real.replace(/\\/g, '/').includes('/virtual/')) continue
    let name = ''
    try {
      name = readFileSync(join(root, entry, 'name'), 'utf8').trim()
    } catch {
      // A device without a name is still usable.
    }
    found.push({ path: posix.join(dev, entry), name })
  }
  return found
}

function byNumber(a: string, b: string) {
  return Number(a.replace(/\D/g, '')) - Number(b.replace(/\D/g, ''))
}

/** CalmOS's own device first, then any other loopback. */
export function pickLoopback(devices: LoopbackDevice[]): LoopbackDevice | null {
  return devices.find((d) => d.name === LOOPBACK_LABEL) ?? devices.find((d) => /calmos/i.test(d.name)) ?? devices[0] ?? null
}

/** Meeting apps want one landscape size for the whole call, whichever way the phone is held. */
export function frameSize(width: number, height: number): { width: number; height: number } {
  const even = (n: number) => Math.max(2, Math.round(n / 2) * 2)
  return { width: even(Math.max(width, height)), height: even(Math.min(width, height)) }
}

/** ffmpeg filters that turn the sensor image upright; [rotation] is clockwise degrees. */
export function rotationFilter(rotation: number): string | null {
  switch (((Math.round(rotation / 90) * 90) % 360 + 360) % 360) {
    case 90:
      return 'transpose=clock'
    case 180:
      return 'hflip,vflip'
    case 270:
      return 'transpose=cclock'
    default:
      return null
  }
}

/** Raw H.264 in on stdin, an upright picture letterboxed into [size] out to [target]. */
export function ffmpegArgs(target: string, rotation: number, size: { width: number; height: number }, format = 'v4l2'): string[] {
  const { width, height } = size
  const filters = [
    rotationFilter(rotation),
    `scale=${width}:${height}:force_original_aspect_ratio=decrease`,
    `pad=${width}:${height}:(ow-iw)/2:(oh-ih)/2`,
    'format=yuv420p',
  ].filter(Boolean)
  return [
    '-hide_banner',
    '-loglevel',
    'error',
    '-fflags',
    'nobuffer',
    '-flags',
    'low_delay',
    '-probesize',
    '32',
    '-analyzeduration',
    '0',
    '-f',
    'h264',
    '-framerate',
    '30',
    '-i',
    'pipe:0',
    '-vf',
    filters.join(','),
    '-f',
    format,
    target,
  ]
}

/** Bytes waiting for ffmpeg before frames are dropped instead of adding delay: a quarter second or so, and room for two key frames. */
export function queueLimit(lastKey: number): number {
  return Math.max(256 * 1024, 2 * lastKey)
}

/**
 * Feeds access units from the phone into ffmpeg. ffmpeg starts on a key frame,
 * with the parameter sets in front, and starts again when the phone turns.
 */
export class LoopbackFeed {
  private proc: ChildProcess | null = null
  private config: Uint8Array | null = null
  private waitingForKey = true
  private lastKey = 0
  private rotation = 0
  private stopped = false
  private stderr = ''
  /** Asks the phone for a key frame (camera.key), where it can: its own come only every few seconds. */
  onKeyWanted: (() => void) | null = null
  private askedAt = -Infinity
  now: () => number = Date.now

  constructor(
    private readonly target: string,
    private readonly size: { width: number; height: number },
    /** ffmpeg quit on its own, with the end of what it printed. */
    private readonly onFail: (message: string) => void,
    private readonly format = 'v4l2',
    private readonly run: typeof spawn = spawn,
  ) {}

  push(unit: AccessUnit) {
    if (this.stopped) return
    if (unit.config) {
      this.config = parameterSets(unit.data) ?? this.config
      if (!unit.key) return
    }
    if (!this.proc) {
      if (!unit.key || !this.config) return this.wantKey()
      this.start()
    }
    const stdin = this.proc?.stdin
    if (!stdin || !stdin.writable) return
    if (this.waitingForKey && !unit.key) return this.wantKey()
    if (stdin.writableLength > queueLimit(this.lastKey) && !unit.key) {
      // Behind: skip to the next key frame rather than fall further back.
      this.waitingForKey = true
      return this.wantKey()
    }
    this.waitingForKey = false
    if (unit.key) this.lastKey = unit.data.length
    let data = unit.data
    if (unit.key && !unit.config && this.config) {
      data = new Uint8Array(this.config.length + unit.data.length)
      data.set(this.config)
      data.set(unit.data, this.config.length)
    }
    stdin.write(data)
  }

  /** Waiting for a key frame: ask the phone for one, at most once a second. */
  private wantKey() {
    const at = this.now()
    if (!this.onKeyWanted || at - this.askedAt < 1000) return
    this.askedAt = at
    this.onKeyWanted()
  }

  /** The phone turned; ffmpeg starts again at the next key frame with the new filter. */
  setRotation(rotation: number) {
    if (rotation === this.rotation) return
    this.rotation = rotation
    this.kill()
  }

  stop() {
    this.stopped = true
    this.kill()
  }

  private start() {
    this.waitingForKey = true
    this.stderr = ''
    const proc = this.run('ffmpeg', ffmpegArgs(this.target, this.rotation, this.size, this.format), { stdio: ['pipe', 'ignore', 'pipe'] })
    this.proc = proc
    proc.stdin?.on('error', () => {})
    proc.stderr?.on('data', (chunk: Buffer) => {
      this.stderr = (this.stderr + chunk.toString()).slice(-600)
    })
    const ended = (message: string) => {
      if (this.proc !== proc) return
      this.proc = null
      if (!this.stopped) this.onFail(message)
    }
    proc.on('error', (error: NodeJS.ErrnoException) => ended(error.code === 'ENOENT' ? 'ffmpeg is not installed.' : error.message))
    proc.on('exit', () => ended(this.stderr.trim().split('\n').pop() || 'ffmpeg stopped.'))
  }

  private kill() {
    const proc = this.proc
    this.proc = null
    if (!proc) return
    proc.stdin?.end()
    proc.kill()
  }
}

function hasFfmpeg(): Promise<boolean> {
  return new Promise((resolve) => execFile('ffmpeg', ['-hide_banner', '-version'], { timeout: 5000 }, (error) => resolve(!error)))
}

function writable(path: string): boolean {
  try {
    accessSync(path, constants.W_OK)
    return true
  } catch {
    return false
  }
}

const SHARE_WINDOW = 'You can still share the Phone camera window in a meeting.'

export async function virtualCameraStatus(): Promise<VirtualCameraStatus> {
  if (process.platform === 'darwin') {
    return {
      supported: false,
      ready: false,
      reason: `macOS only lets a signed camera extension add a camera, so meeting apps can't pick the phone yet. ${SHARE_WINDOW}`,
      checks: [],
    }
  }
  if (process.platform === 'win32') {
    return {
      supported: false,
      ready: false,
      reason: `Windows needs a signed virtual camera for this, so meeting apps can't pick the phone yet. ${SHARE_WINDOW}`,
      checks: [],
    }
  }
  const [ffmpeg, device] = [await hasFfmpeg(), pickLoopback(findLoopbacks())]
  const canWrite = !!device && writable(device.path)
  return {
    supported: true,
    ready: ffmpeg && canWrite,
    device: device ? device.name || device.path : undefined,
    setup: device ? undefined : SETUP_COMMAND,
    checks: [
      { label: 'ffmpeg', ok: ffmpeg, detail: ffmpeg ? undefined : 'Install ffmpeg with your package manager.' },
      {
        label: 'Loopback camera',
        ok: !!device,
        detail: device ? `${device.name || 'Unnamed'} (${device.path})` : 'Install v4l2loopback, then load it with the command below.',
      },
      ...(device ? [{ label: 'Can write to it', ok: canWrite, detail: canWrite ? undefined : `Add yourself to the video group, or allow writing to ${device.path}.` }] : []),
    ],
  }
}

/** Where the feed goes, or null when it can't run here. */
export function loopbackTarget(): string | null {
  if (process.platform !== 'linux') return null
  const device = pickLoopback(findLoopbacks())
  return device && writable(device.path) ? device.path : null
}
