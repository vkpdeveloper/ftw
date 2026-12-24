// The phone as this computer's headset (main/headset.ts). Pure parts, so tests can check them.

/** What goes to the phone: 48 kHz stereo signed 16-bit little-endian PCM. */
export const HEADSET_RATE = 48_000
export const HEADSET_CHANNELS = 2
const BYTES_PER_SECOND = HEADSET_RATE * HEADSET_CHANNELS * 2

/** 20 ms a chunk: small enough to stay live, few enough frames for the link. */
export const HEADSET_CHUNK_BYTES = BYTES_PER_SECOND / 50

/**
 * Stream bytes allowed to wait on the link before new audio is dropped:
 * about 100 ms. Sound stays close to live when Wi-Fi stalls for a moment.
 */
export const HEADSET_MAX_QUEUED_BYTES = BYTES_PER_SECOND / 10

/** Split incoming PCM without retaining an oversized source buffer for a short remainder. */
export class HeadsetChunks {
  private pending: Uint8Array | null = null
  private length = 0

  push(data: Uint8Array, onChunk: (chunk: Uint8Array) => void): void {
    let offset = 0
    if (this.pending) {
      const take = Math.min(HEADSET_CHUNK_BYTES - this.length, data.length)
      this.pending.set(data.subarray(0, take), this.length)
      this.length += take
      offset = take
      if (this.length === HEADSET_CHUNK_BYTES) {
        onChunk(this.pending)
        this.pending = null
        this.length = 0
      }
    }
    while (offset + HEADSET_CHUNK_BYTES <= data.length) {
      onChunk(data.subarray(offset, offset + HEADSET_CHUNK_BYTES))
      offset += HEADSET_CHUNK_BYTES
    }
    if (offset < data.length) {
      this.pending ??= new Uint8Array(HEADSET_CHUNK_BYTES)
      this.pending.set(data.subarray(offset))
      this.length = data.length - offset
    }
  }
}

/** The output device apps and the Sound menu list, and the hidden device CalmOS records from (native/calmos_mic). */
export const HEADSET_DEVICE_NAME = 'CalmOS Phone'
export const MAC_OUT_UID = 'CalmOSPhone_UID'
export const MAC_TAP_UID = 'CalmOSPhone_2_UID'
export const MAC_OUT_DRIVER = 'CalmOSPhone.driver'

/**
 * The Mac's privacy setting for recording: macOS counts reading the CalmOS
 * Phone driver's hidden tap as recording, like any input, and hands an app
 * without Microphone access silence instead of an error. So the phone got a
 * stream of zeros and played nothing.
 */
export type MacRecordAccess = 'not-determined' | 'granted' | 'denied' | 'restricted' | 'unknown'

/** Why the Mac's sound can't reach the phone for [access], or null when it can (or macOS will ask first). */
export function macRecordProblem(access: MacRecordAccess): string | null {
  if (access === 'granted' || access === 'not-determined') return null
  if (access === 'restricted') return 'This Mac’s settings don’t let apps record sound, so CalmOS can’t pass the Mac’s sound to the phone'
  return 'Allow CalmOS under Privacy & Security > Microphone in System Settings. macOS gives CalmOS only silence without it, so the phone plays nothing'
}

/**
 * Whether a phone's hello starts the sound by itself ("Start when the phone
 * connects"): on the hello of a new connection, and on a later hello that
 * newly lists `headset`, because "Play the computer's sound" was just turned
 * on for this computer on the phone while it stayed connected.
 */
export function autoStartOnHello(o: {
  auto: boolean
  first: boolean
  /** This hello lists `headset`. */
  has: boolean
  /** The hello before it on this connection listed `headset`. */
  had: boolean
  /** The sound already plays on a phone. */
  active: boolean
  /** The driver or pactl is here (PhoneHeadset.canStart). */
  canStart: boolean
}): boolean {
  if (!o.auto || !o.has || o.active || !o.canStart) return false
  return o.first || !o.had
}

/** The check row for whether [phone] lets this computer play there, or null with no phone connected. */
export function phoneAllowsCheck(phone: { name: string; headset: boolean } | null): { label: string; ok: boolean; detail?: string } | null {
  if (!phone) return null
  return {
    label: `Allowed on ${phone.name}`,
    ok: phone.headset,
    detail: phone.headset ? undefined : 'Turn on “Play the computer’s sound” for this computer in Settings > Computers on the phone',
  }
}

/** Linux: the null sink CalmOS loads while the phone plays this computer's sound, and its monitor it records. */
export const PULSE_SINK = 'calmos_phone'

/** The fields of a `headset.start` request: the stream the sound comes on, and its format. */
export function headsetStartParams(stream: number) {
  return { stream, codec: 'pcm' as const, bits: 16 as const, rate: HEADSET_RATE, channels: HEADSET_CHANNELS }
}

/** `pactl load-module` arguments for the CalmOS Phone sink. */
export function nullSinkArgs(): string[] {
  return [
    'load-module',
    'module-null-sink',
    `sink_name=${PULSE_SINK}`,
    'format=s16le',
    `rate=${HEADSET_RATE}`,
    `channels=${HEADSET_CHANNELS}`,
    `sink_properties="device.description='${HEADSET_DEVICE_NAME}'"`,
  ]
}

/** `parec` arguments that record the sink's monitor as raw PCM on stdout. */
export function parecArgs(): string[] {
  return ['--raw', '--format=s16le', `--rate=${HEADSET_RATE}`, `--channels=${HEADSET_CHANNELS}`, '--latency-msec=20', '-d', `${PULSE_SINK}.monitor`]
}

/** `pactl list short modules` lines for CalmOS Phone sinks left behind (a crash): their indexes. */
export function leftoverSinks(list: string): number[] {
  return list
    .split('\n')
    .map((line) => line.split('\t'))
    .filter((cols) => cols[1] === 'module-null-sink' && (cols[2] ?? '').includes(`sink_name=${PULSE_SINK}`))
    .map((cols) => Number(cols[0]))
    .filter((n) => Number.isInteger(n) && n >= 0)
}

/** `pactl list short sink-inputs` lines: the index of every stream playing now. */
export function sinkInputs(list: string): number[] {
  return list
    .split('\n')
    .filter((line) => line.trim())
    .map((line) => Number(line.split('\t')[0]))
    .filter((n) => Number.isInteger(n) && n >= 0)
}

/** The phone's `headset.stop` and `headset.call`, as this computer acts on them. */
export type HeadsetEvent = { t: 'stop'; reason?: string } | { t: 'call'; active: boolean }

export function headsetEvent(message: unknown): HeadsetEvent | null {
  if (!message || typeof message !== 'object') return null
  const m = message as Record<string, unknown>
  if (m.t === 'headset.stop') return typeof m.reason === 'string' && m.reason ? { t: 'stop', reason: m.reason } : { t: 'stop' }
  if (m.t === 'headset.call' && typeof m.active === 'boolean') return { t: 'call', active: m.active }
  return null
}

/** The loudest sample in a chunk of s16le PCM, from 0 to 1. */
export function peakLevel(chunk: Uint8Array): number {
  let peak = 0
  const view = new DataView(chunk.buffer, chunk.byteOffset, chunk.byteLength)
  for (let i = 0; i + 1 < chunk.byteLength; i += 2) {
    const s = Math.abs(view.getInt16(i, true))
    if (s > peak) peak = s
  }
  return Math.min(1, peak / 32767)
}

/** About -48 dBFS: quieter than this is a paused player, not music. */
export const AUDIBLE_PEAK = 0.004
/** Sound within this long counts as still playing, so a quiet bar between songs doesn't. */
export const PLAYING_WITHIN_MS = 1500

/** Whether anything played into CalmOS Phone lately, from the audio on its way to the phone. */
export class SoundMeter {
  private lastHeard = -Infinity

  heard(chunk: Uint8Array, now: number) {
    if (peakLevel(chunk) >= AUDIBLE_PEAK) this.lastHeard = now
  }

  playing(now: number): boolean {
    return now - this.lastHeard <= PLAYING_WITHIN_MS
  }

  reset() {
    this.lastHeard = -Infinity
  }
}

/**
 * Pause for a call, resume after: what to do when the phone says a call
 * started or ended. It pauses only what was playing, and resumes only what
 * it paused, so a player the person had stopped stays stopped.
 */
export class CallPause {
  private inCall = false
  private paused = false

  get calling(): boolean {
    return this.inCall
  }

  /** [playing]: sound reached the phone just now. */
  onCall(active: boolean, playing: boolean): 'pause' | 'resume' | null {
    if (active) {
      if (this.inCall) return null
      this.inCall = true
      if (!playing) return null
      this.paused = true
      return 'pause'
    }
    if (!this.inCall) return null
    this.inCall = false
    if (!this.paused) return null
    this.paused = false
    return 'resume'
  }

  /** The sound stopped going to the phone: nothing is resumed later, as it would play on the speakers. */
  reset() {
    this.inCall = false
    this.paused = false
  }
}

/** MediaRemote's commands, as the Now Playing controls send them. */
export const MEDIA_PLAY = 0
export const MEDIA_PAUSE = 1

/**
 * JXA that sends Play or Pause to whatever the Mac's Now Playing controls
 * reach, through MediaRemote, the way Control Center's button does. Unlike
 * the play/pause key it never starts what was stopped.
 */
export function mediaRemoteScript(command: typeof MEDIA_PLAY | typeof MEDIA_PAUSE): string {
  return [
    "ObjC.import('Foundation')",
    "var bundle = $.NSBundle.bundleWithPath('/System/Library/PrivateFrameworks/MediaRemote.framework')",
    'if (!bundle.load) throw new Error("no MediaRemote")',
    "ObjC.bindFunction('MRMediaRemoteSendCommand', ['bool', ['int', 'id']])",
    `if (!$.MRMediaRemoteSendCommand(${command}, null)) throw new Error("refused")`,
  ].join('\n')
}
