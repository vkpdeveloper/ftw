import { useEffect, useRef, useState } from 'react'
import {
  aacCodec,
  AudioSchedule,
  audioNote,
  audioSpecificConfig,
  idleWait,
  MUTE_UNSUPPORTED,
  nextSoundAsk,
  parseAudioSpecificConfig,
  parseAudioState,
  parseMuteState,
  silenceSkipped,
  type AacConfig,
  type AudioState,
  type SoundAsk,
} from '../../shared/mirroraudio'
import type { PhoneMuteState } from '../../shared/protocol'
import { AccessUnitAssembler, sameBytes } from '../../shared/video'
import { request, RequestError, usePush } from './calm'

/** A decoder this far behind drops frames instead of playing them late. */
const MAX_QUEUE = 12

/**
 * Plays the phone's sound: AAC frames from its stream, decoded with
 * WebCodecs and played through Web Audio a moment behind as they come
 * (shared/mirroraudio.ts says when), at the level chosen. The audio
 * output sleeps once nothing has been queued for a while, and wakes with the
 * next sound.
 */
export class PhoneSound {
  private ctx: AudioContext | null = null
  private gain: GainNode | null = null
  private decoder: AudioDecoder | null = null
  private config: Uint8Array | null = null
  private settings: AacConfig | null = null
  private units = new AccessUnitAssembler()
  private readonly schedule = new AudioSchedule()
  private level = 1
  /** The time of the last frame sent to the decoder, to see a silence the phone skipped. */
  private lastPtsUs: number | null = null
  /** Set once this computer can't decode the sound at all. */
  private broken = false
  private heard = false
  /** When what is queued ends, on the audio clock. */
  private queuedUntil = 0
  /** The check for a quiet output, while one is set. */
  private idleTimer: ReturnType<typeof setTimeout> | null = null
  /** The output was put to sleep here, for want of sound. */
  private asleep = false

  constructor(private readonly onBroken: () => void) {}

  /** A new stream: [rate] and [channels] from `screen.audio`, until its own config says otherwise. */
  start(rate = 48000, channels = 2) {
    this.reset()
    this.useConfig(audioSpecificConfig(rate, channels))
    this.asleep = false
    const ctx = this.context()
    void ctx?.resume().catch(() => {})
    // A phone that is silent from the start sends nothing, so the idle check starts here too.
    if (ctx) this.queuedUntil = Math.max(this.queuedUntil, ctx.currentTime)
    this.armIdle()
  }

  setLevel(level: number) {
    this.level = Math.min(1, Math.max(0, level))
    if (this.ctx && this.gain) this.gain.gain.setTargetAtTime(this.level, this.ctx.currentTime, 0.02)
  }

  push(chunk: Uint8Array) {
    this.wake()
    for (const unit of this.units.push(chunk)) {
      if (unit.config) {
        this.useConfig(unit.data)
        continue
      }
      const d = this.ensureDecoder()
      if (!d) continue
      // Behind: lose a frame rather than fall further behind.
      if (d.decodeQueueSize > MAX_QUEUE) continue
      // Everything before a skipped silence was decoded and placed long ago: what comes now starts afresh.
      if (silenceSkipped(this.lastPtsUs, unit.ptsUs)) this.schedule.gap()
      this.lastPtsUs = unit.ptsUs
      try {
        d.decode(new EncodedAudioChunk({ type: 'key', timestamp: unit.ptsUs, data: unit.data }))
      } catch {
        this.closeDecoder()
      }
    }
  }

  /** The stream ended: what is queued plays out, nothing more comes. */
  reset() {
    this.closeDecoder()
    this.units = new AccessUnitAssembler()
    this.schedule.reset()
    this.lastPtsUs = null
  }

  close() {
    this.reset()
    this.clearIdle()
    const ctx = this.ctx
    this.ctx = null
    this.gain = null
    void ctx?.close().catch(() => {})
  }

  private useConfig(bytes: Uint8Array | null) {
    if (!bytes) return
    const parsed = parseAudioSpecificConfig(bytes)
    if (!parsed || (this.config && sameBytes(this.config, bytes))) return
    this.config = bytes.slice()
    this.settings = parsed
    this.closeDecoder()
  }

  private context(): AudioContext | null {
    if (this.ctx) return this.ctx
    if (typeof AudioContext === 'undefined') return null
    const ctx = new AudioContext({ latencyHint: 'interactive' })
    const gain = ctx.createGain()
    gain.gain.value = this.level
    gain.connect(ctx.destination)
    this.ctx = ctx
    this.gain = gain
    return ctx
  }

  private ensureDecoder(): AudioDecoder | null {
    if (this.broken) return null
    if (this.decoder && this.decoder.state !== 'closed') return this.decoder
    const settings = this.settings
    const config = this.config
    if (!settings || !config || !this.context()) return null
    if (typeof AudioDecoder === 'undefined') {
      this.fail()
      return null
    }
    const d = new AudioDecoder({
      output: (data) => this.play(data),
      error: () => {
        if (this.decoder === d) this.decoder = null
        // Never decoded anything: this computer can't play it.
        if (!this.heard) this.fail()
      },
    })
    try {
      d.configure({ codec: aacCodec(settings.objectType), sampleRate: settings.rate, numberOfChannels: settings.channels, description: config })
    } catch {
      this.fail()
      return null
    }
    this.decoder = d
    return d
  }

  private play(data: AudioData) {
    const ctx = this.ctx
    const gain = this.gain
    try {
      if (!ctx || !gain || data.numberOfFrames <= 0) return
      this.heard = true
      const frames = data.numberOfFrames
      const channels = data.numberOfChannels
      const at = this.schedule.place(ctx.currentTime, frames / data.sampleRate)
      if (at === null) return
      const buffer = ctx.createBuffer(channels, frames, data.sampleRate)
      for (let c = 0; c < channels; c++) {
        const plane = new Float32Array(frames)
        data.copyTo(plane, { planeIndex: c, format: 'f32-planar' })
        buffer.copyToChannel(plane, c)
      }
      const source = ctx.createBufferSource()
      source.buffer = buffer
      source.connect(gain)
      source.start(at)
      this.queuedUntil = Math.max(this.queuedUntil, at + buffer.duration)
      // The idle check may have put the output to sleep while this was being decoded.
      this.wake()
      this.armIdle()
    } catch {
      // A block that can't be played is a moment of silence.
    } finally {
      data.close()
    }
  }

  /** Checks, about every [AUDIO_IDLE_S], whether the output has had nothing to play for that long, and puts it to sleep then. */
  private armIdle() {
    if (this.idleTimer || !this.ctx) return
    const wait = idleWait(this.ctx.currentTime, this.queuedUntil)
    this.idleTimer = setTimeout(() => {
      this.idleTimer = null
      const ctx = this.ctx
      if (!ctx || ctx.state !== 'running') return
      if (idleWait(ctx.currentTime, this.queuedUntil) > 0) return this.armIdle()
      this.asleep = true
      void ctx.suspend().catch(() => {})
    }, wait)
  }

  private clearIdle() {
    if (this.idleTimer) clearTimeout(this.idleTimer)
    this.idleTimer = null
  }

  /** Sound is coming again: wake the output if it was put to sleep here. Its clock picks up where it stopped. */
  private wake() {
    if (!this.asleep) return
    this.asleep = false
    void this.ctx?.resume().catch(() => {})
  }

  private closeDecoder() {
    const d = this.decoder
    this.decoder = null
    if (d && d.state !== 'closed') {
      try {
        d.close()
      } catch {
        // Already closed.
      }
    }
  }

  private fail() {
    if (this.broken) return
    this.broken = true
    this.closeDecoder()
    this.onBroken()
  }
}

/**
 * The phone's sound in the phone screen window. Once the share is live and
 * the window's choices are read, asks the phone for its sound when Phone
 * sound is on and to stop when it is turned off, and on phones that can, to
 * go quiet meanwhile; plays what comes, and says once why there is none, or
 * why the phone keeps playing, when the phone tells.
 */
export function usePhoneSound({
  live,
  offered,
  muteOffered,
  ready,
  on,
  mutePhone,
  level,
  say,
}: {
  /** The share runs. */
  live: boolean
  /** The phone lists `mirror.audio`. */
  offered: boolean
  /** The phone lists `mirror.audio.mute`. */
  muteOffered: boolean
  /** The window's choices are read, so [on] is the person's. */
  ready: boolean
  on: boolean
  /** Mute phone while sharing sound. */
  mutePhone: boolean
  level: number
  say: (text: string, once?: boolean) => void
}): { state: AudioState | null; broken: boolean; mute: PhoneMuteState | null } {
  const [state, setState] = useState<AudioState | null>(null)
  const [broken, setBroken] = useState(false)
  /** What the phone said about going quiet, while its sound plays. */
  const [mute, setMute] = useState<PhoneMuteState | null>(null)
  const player = useRef<PhoneSound | null>(null)
  /** What was last asked of the phone, so an unchanged choice is not sent again. */
  const asked = useRef<SoundAsk | null>(null)

  const sound = () => (player.current ??= new PhoneSound(() => setBroken(true)))

  useEffect(() => () => player.current?.close(), [])

  useEffect(() => {
    sound().setLevel(level)
  }, [level])

  useEffect(() => {
    if (!live) {
      asked.current = null
      return
    }
    if (!offered || !ready) return
    // The phone starts with no sound; only a change needs a word.
    const ask = nextSoundAsk(asked.current, on && !broken, muteOffered ? mutePhone : undefined)
    if (!ask) return
    asked.current = ask
    request('screen.audio.set', ask).then(
      (reply) => {
        const next = parseAudioState(reply)
        if (next && !next.on) setState(next)
      },
      (e: unknown) => {
        if (e instanceof RequestError && e.code === 'unsupported') setState({ on: false, reason: 'unsupported' })
      },
    )
  }, [live, offered, muteOffered, ready, on, mutePhone, broken])

  useEffect(() => {
    if (broken) say("This computer can't play the phone's audio.", true)
  }, [broken])

  usePush((event) => {
    if (event.type === 'audio') {
      if (on && !broken) sound().push(event.chunk)
      return
    }
    if (event.type === 'audioState') {
      const next = parseAudioState(event)
      if (!next) return
      setState(next)
      if (next.on) sound().start(next.rate, next.channels)
      else {
        player.current?.reset()
        setMute(null)
      }
      const note = on ? audioNote(next) : null
      if (note) say(note, true)
      return
    }
    if (event.type === 'audioMute') {
      const next = parseMuteState(event)
      if (!next) return
      setMute(next)
      if (next === 'unsupported' && on && mutePhone) say(MUTE_UNSUPPORTED, true)
      return
    }
    if (event.type === 'videoStop' || event.type === 'mirrorReconnecting') {
      player.current?.reset()
      setState(null)
      setMute(null)
    }
  })

  return { state, broken, mute }
}
