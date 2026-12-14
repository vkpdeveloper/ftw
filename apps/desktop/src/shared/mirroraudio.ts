// The phone's sound in the phone screen window (`mirror.audio`): what the
// phone says about it, the AAC config the decoder needs, and when each
// decoded block plays. Pure, so tests can run it; the page plays it with
// WebCodecs and Web Audio (renderer/lib/phonesound.ts).

import type { Rect } from './mirrorframe'
import type { PhoneMuteState } from './protocol'

/** The phone's hello feature: it can send its sound with a screen share (Android 10+). */
export const AUDIO_FEATURE = 'mirror.audio'

/** The phone's hello feature: it goes quiet while its sound plays here (mutePhone, screen.audio.mute). */
export const MUTE_FEATURE = 'mirror.audio.mute'

/** Words for the Mute phone choice. */
export const MUTE_LABEL = 'Mute phone while its audio plays here'
export const MUTE_HELP = 'Your phone goes quiet while its audio plays here, and its volume comes back when you stop.'
export const MUTE_UNSUPPORTED = 'This phone lowers the shared audio with its own volume, so it keeps playing on the phone.'

/** The sound stream is acked this often (bytes), so the phone sees within a quarter second that this side fell behind. */
export const AUDIO_ACK_EVERY = 4 * 1024

/** Why there is no sound, as the phone says it. */
export type AudioReason = 'permission' | 'failed' | 'unsupported'

/** The phone's `screen.audio` event, checked. */
export interface AudioState {
  on: boolean
  reason?: AudioReason | string
  /** While on: the stream the sound comes on. */
  stream?: number
  rate?: number
  channels?: number
}

/** A `screen.audio` event or `screen.audio.set` reply, or null for anything that isn't one. */
export function parseAudioState(raw: unknown): AudioState | null {
  if (!raw || typeof raw !== 'object') return null
  const r = raw as Record<string, unknown>
  if (typeof r.on !== 'boolean') return null
  const state: AudioState = { on: r.on }
  if (typeof r.reason === 'string' && r.reason) state.reason = r.reason
  if (r.on) {
    if (typeof r.stream === 'number' && Number.isInteger(r.stream) && r.stream >= 0) state.stream = r.stream
    if (r.codec !== undefined && r.codec !== 'aac') return { on: false, reason: 'unsupported' }
    if (typeof r.rate === 'number' && r.rate >= 8000 && r.rate <= 96000) state.rate = Math.round(r.rate)
    if (typeof r.channels === 'number' && r.channels >= 1 && r.channels <= 2) state.channels = Math.round(r.channels)
  }
  return state
}

/** The phone's `screen.audio.mute` event, or null for anything that isn't one. */
export function parseMuteState(raw: unknown): PhoneMuteState | null {
  if (!raw || typeof raw !== 'object') return null
  const mute = (raw as Record<string, unknown>).mute
  return mute === 'on' || mute === 'off' || mute === 'unsupported' ? mute : null
}

/** What `screen.audio.set` asks: the sound, and on phones that take it, whether the phone goes quiet. */
export interface SoundAsk {
  on: boolean
  mutePhone?: boolean
}

/**
 * What to send the phone for the window's choices, or null when it already
 * has them. [mute] is undefined for a phone that can't go quiet. The phone
 * starts with no sound, so nothing goes until the sound is wanted; while it
 * plays, a new mute choice goes again with on: true.
 */
export function nextSoundAsk(last: SoundAsk | null, on: boolean, mute: boolean | undefined): SoundAsk | null {
  const next: SoundAsk = on && mute !== undefined ? { on, mutePhone: mute } : { on }
  if (last === null) return on ? next : null
  if (last.on === next.on && (!on || last.mutePhone === next.mutePhone)) return null
  return next
}

/** What the window says for a state with no sound; null when it needs no word. */
export function audioNote(state: AudioState | null): string | null {
  if (!state || state.on || !state.reason) return null
  if (state.reason === 'permission') return 'To hear the phone here, tap the note on the phone and allow audio.'
  if (state.reason === 'unsupported') return "This phone can't share its audio."
  return "Phone audio stopped."
}

// ---- AAC config ---------------------------------------------------------------

/** The sample rates an AudioSpecificConfig names by index. */
const RATES = [96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350] as const

export interface AacConfig {
  /** 2 is AAC-LC. */
  objectType: number
  rate: number
  channels: number
}

/** The 2-byte AudioSpecificConfig for [rate] and [channels]; null for a rate it can't name. */
export function audioSpecificConfig(rate: number, channels: number, objectType = 2): Uint8Array | null {
  const index = RATES.indexOf(rate as (typeof RATES)[number])
  if (index < 0 || channels < 1 || channels > 7 || objectType < 1 || objectType > 30) return null
  return new Uint8Array([(objectType << 3) | (index >> 1), ((index & 1) << 7) | (channels << 3)])
}

/** Reads an AudioSpecificConfig's object type, sample rate and channels; null when it is not one this side plays. */
export function parseAudioSpecificConfig(bytes: Uint8Array): AacConfig | null {
  if (bytes.length < 2) return null
  const objectType = bytes[0] >> 3
  if (objectType === 0 || objectType === 31) return null
  const index = ((bytes[0] & 0x07) << 1) | (bytes[1] >> 7)
  if (index === 15) {
    // An explicit 24-bit rate follows.
    if (bytes.length < 5) return null
    const rate = ((bytes[1] & 0x7f) << 17) | (bytes[2] << 9) | (bytes[3] << 1) | (bytes[4] >> 7)
    const channels = (bytes[4] >> 3) & 0x0f
    return rate > 0 && channels > 0 && channels <= 2 ? { objectType, rate, channels } : null
  }
  const rate = RATES[index]
  const channels = (bytes[1] >> 3) & 0x0f
  if (!rate || channels < 1 || channels > 2) return null
  return { objectType, rate, channels }
}

/** The WebCodecs codec string for an AAC object type: mp4a.40.2 for AAC-LC. */
export const aacCodec = (objectType: number): string => `mp4a.40.${objectType}`

// ---- playing on time ------------------------------------------------------------

/** How far ahead of now a block starts when playback starts or catches up, in seconds. */
export const AUDIO_LEAD = 0.08
/** A block that would start further ahead than this is dropped, so sound never drifts late. */
export const AUDIO_MAX_AHEAD = 0.25
/**
 * Newer phones send nothing in silence (after half a second of it) and the
 * first sound again at once. Their frames' times run on through the silence,
 * so a jump in time past this, in microseconds, is such a gap.
 */
export const AUDIO_GAP_US = 200_000

/** Whether a frame at [ptsUs] comes after a silence the phone did not send, given the last frame's time. */
export function silenceSkipped(lastPtsUs: number | null, ptsUs: number): boolean {
  return lastPtsUs !== null && ptsUs - lastPtsUs > AUDIO_GAP_US
}

/**
 * The sound output is put to sleep once nothing has been queued to play for
 * this long, in seconds, so a silent phone costs this computer no audio
 * work; the next sound wakes it.
 */
export const AUDIO_IDLE_S = 2

/**
 * How long to wait, in ms, before the output may sleep: [idle] seconds after
 * what is queued ends at [queuedUntil], on an audio clock now at [now].
 * Zero once that has passed.
 */
export function idleWait(now: number, queuedUntil: number, idle = AUDIO_IDLE_S): number {
  return Math.max(0, Math.ceil((queuedUntil + idle - now) * 1000))
}

/**
 * When each decoded block plays on an audio clock: back to back while they
 * keep coming, [lead] ahead of now after a gap, and not at all while the
 * queue already runs [maxAhead] past now, so a hiccup on the way costs a
 * moment of sound instead of a lasting delay. After a silence the phone
 * skipped ([gap]), the next block starts [lead] ahead of now again, never
 * glued to what was queued before the silence and never sooner than that.
 */
export class AudioSchedule {
  private next = 0
  private fresh = false

  constructor(
    private readonly lead = AUDIO_LEAD,
    private readonly maxAhead = AUDIO_MAX_AHEAD,
  ) {}

  /** The start time for a block of [duration] seconds at [now], or null to drop it. */
  place(now: number, duration: number): number | null {
    // Ran dry (or first block), or the phone skipped a silence: start again a little ahead, so the next ones can line up behind it.
    if (this.fresh || this.next < now + 0.005) this.next = Math.max(this.next, now + this.lead)
    this.fresh = false
    if (this.next - now > this.maxAhead) return null
    const at = this.next
    this.next += Math.max(0, duration)
    return at
  }

  /** The phone skipped a silence: the next block anchors afresh. */
  gap(): void {
    this.fresh = true
  }

  reset(): void {
    this.next = 0
    this.fresh = false
  }
}

// ---- the window's control -----------------------------------------------------

/** The volume steps the options menu offers, as gain. */
export const SOUND_LEVELS: readonly number[] = [0.25, 0.5, 0.75, 1]

/**
 * The speaker button beside Options, toward the middle, and the title
 * narrowed on both sides to keep clear of it and stay centred.
 */
export function soundChip(options: Rect, title: Rect, mac: boolean, gap = 6): { sound: Rect; title: Rect } {
  const step = options.width + gap
  const sound: Rect = { ...options, x: mac ? options.x - step : options.x + step }
  const width = Math.max(0, title.width - 2 * step)
  return { sound, title: { ...title, x: title.x + (title.width - width) / 2, width } }
}
