// The phone's mic as an input device here (main/phonemic.ts). Pure parts, so tests can check them.

/** What the phone's `mic.start` describes: a live stream of raw PCM. */
export interface PcmStream {
  stream: number
  rate: number
  channels: number
  bits: 16
  /** Held on the phone (hold to talk) rather than left on. */
  hold: boolean
}

/** The one format both sinks take as is; anything else is refused so nothing plays at the wrong speed. */
export const MIC_RATE = 48_000
export const MIC_CHANNELS = 1

/**
 * A `mic.start`'s stream, or why it can't be taken. Kept apart from the mic
 * so a later stream the other way (computer audio to the phone) can describe
 * itself the same way.
 */
export function parsePcmStream(message: unknown): PcmStream | { error: string } {
  if (!message || typeof message !== 'object') return { error: 'No stream' }
  const m = message as Record<string, unknown>
  if (typeof m.stream !== 'number' || !Number.isInteger(m.stream) || m.stream <= 0) return { error: 'No stream' }
  if (m.codec !== undefined && m.codec !== 'pcm') return { error: `This computer can't play ${String(m.codec)}` }
  if (m.bits !== undefined && m.bits !== 16) return { error: 'Only 16-bit audio is supported' }
  const rate = typeof m.rate === 'number' ? m.rate : MIC_RATE
  const channels = typeof m.channels === 'number' ? m.channels : MIC_CHANNELS
  if (rate !== MIC_RATE || channels !== MIC_CHANNELS) return { error: 'Only 48 kHz mono is supported' }
  return { stream: m.stream, rate, channels, bits: 16, hold: m.hold === true }
}

/** The input device every app lists, and the hidden device CalmOS writes into (native/calmos_mic). */
export const MIC_DEVICE_NAME = 'CalmOS Phone Mic'
export const MAC_FEED_UID = 'CalmOSPhoneMic_2_UID'
export const MAC_DRIVER = 'CalmOSPhoneMic.driver'
export const MAC_HAL_DIR = '/Library/Audio/Plug-Ins/HAL'

/** Linux: the PulseAudio or PipeWire source CalmOS loads while the mic is on. */
export const PULSE_SOURCE = 'calmos_phone_mic'

/** `pactl load-module` arguments for a pipe source reading s16le mono 48 kHz from [fifo]. */
export function pipeSourceArgs(fifo: string): string[] {
  return [
    'load-module',
    'module-pipe-source',
    `source_name=${PULSE_SOURCE}`,
    `file=${fifo}`,
    'format=s16le',
    `rate=${MIC_RATE}`,
    `channels=${MIC_CHANNELS}`,
    `source_properties="device.description='${MIC_DEVICE_NAME}'"`,
  ]
}

/** `pactl list short modules` lines for pipe sources CalmOS left behind (a crash mid-call): their indexes. */
export function leftoverModules(list: string): number[] {
  return list
    .split('\n')
    .map((line) => line.split('\t'))
    .filter((cols) => cols[1] === 'module-pipe-source' && (cols[2] ?? '').includes(`source_name=${PULSE_SOURCE}`))
    .map((cols) => Number(cols[0]))
    .filter((n) => Number.isInteger(n) && n >= 0)
}

/**
 * Bytes waiting to reach the device before new audio is dropped: about
 * 120 ms. Talking stays live when the computer is busy for a moment.
 */
export const MAX_QUEUED_BYTES = (MIC_RATE * 2 * 120) / 1000

/** The phone's `mic.stop` and `mic.state`, as the computer acts on them. */
export function micEvent(message: unknown): { t: 'stop' } | { t: 'hold'; hold: boolean } | null {
  if (!message || typeof message !== 'object') return null
  const m = message as Record<string, unknown>
  if (m.t === 'mic.stop') return { t: 'stop' }
  if (m.t === 'mic.state' && typeof m.hold === 'boolean') return { t: 'hold', hold: m.hold }
  return null
}
