import { describe, expect, test } from 'bun:test'
import {
  aacCodec,
  AUDIO_GAP_US,
  AUDIO_IDLE_S,
  AUDIO_LEAD,
  AUDIO_MAX_AHEAD,
  AudioSchedule,
  audioNote,
  audioSpecificConfig,
  idleWait,
  MUTE_FEATURE,
  MUTE_HELP,
  MUTE_LABEL,
  MUTE_UNSUPPORTED,
  nextSoundAsk,
  parseAudioSpecificConfig,
  parseAudioState,
  parseMuteState,
  silenceSkipped,
  soundChip,
} from '../src/shared/mirroraudio'
import { FEATURES } from '../src/shared/protocol'
import { AccessUnitAssembler, FLAG_CONFIG } from '../src/shared/video'

/** A chunk as the phone frames it: flags, 7 bytes of time, the frame. */
function phoneChunk(flags: number, ptsUs: number, body: number[]): Uint8Array {
  const out = new Uint8Array(8 + body.length)
  out[0] = flags
  let t = BigInt(ptsUs)
  for (let i = 7; i >= 1; i--) {
    out[i] = Number(t & 0xffn)
    t >>= 8n
  }
  out.set(body, 8)
  return out
}

describe('the phone says how its sound is', () => {
  test('on, with its stream', () => {
    expect(parseAudioState({ t: 'screen.audio', on: true, stream: 8, codec: 'aac', rate: 48000, channels: 2 })).toEqual({
      on: true,
      stream: 8,
      rate: 48000,
      channels: 2,
    })
  })

  test('off, with why', () => {
    expect(parseAudioState({ on: false, reason: 'permission', stream: 8 })).toEqual({ on: false, reason: 'permission' })
    expect(parseAudioState({ on: false })).toEqual({ on: false })
  })

  test('a codec this side does not play is no sound', () => {
    expect(parseAudioState({ on: true, stream: 8, codec: 'opus' })).toEqual({ on: false, reason: 'unsupported' })
  })

  test('anything else is not a state, and broken fields are left out', () => {
    expect(parseAudioState(null)).toBeNull()
    expect(parseAudioState({ on: 'yes' })).toBeNull()
    expect(parseAudioState({ on: true, stream: -1, rate: 5, channels: 6 })).toEqual({ on: true })
  })

  test('a short note only when there is a reason', () => {
    expect(audioNote({ on: false, reason: 'permission' })).toContain('allow audio')
    expect(audioNote({ on: false, reason: 'failed' })).toBe("Phone audio stopped.")
    expect(audioNote({ on: false, reason: 'something new' })).toBe("Phone audio stopped.")
    expect(audioNote({ on: false })).toBeNull()
    expect(audioNote({ on: true })).toBeNull()
    expect(audioNote(null)).toBeNull()
  })
})

describe('muting the phone', () => {
  test('the phone says on, off or unsupported', () => {
    expect(MUTE_FEATURE).toBe('mirror.audio.mute')
    expect(FEATURES).toContain(MUTE_FEATURE)
    expect(parseMuteState({ t: 'screen.audio.mute', mute: 'on' })).toBe('on')
    expect(parseMuteState({ mute: 'off' })).toBe('off')
    expect(parseMuteState({ mute: 'unsupported' })).toBe('unsupported')
    expect(parseMuteState({ mute: 'loud' })).toBeNull()
    expect(parseMuteState({ mute: true })).toBeNull()
    expect(parseMuteState({})).toBeNull()
    expect(parseMuteState(null)).toBeNull()
  })

  test('nothing goes until the sound is wanted', () => {
    expect(nextSoundAsk(null, false, true)).toBeNull()
    expect(nextSoundAsk(null, false, undefined)).toBeNull()
  })

  test('the mute goes with the sound to phones that take it', () => {
    expect(nextSoundAsk(null, true, true)).toEqual({ on: true, mutePhone: true })
    expect(nextSoundAsk(null, true, false)).toEqual({ on: true, mutePhone: false })
    // Older phones get no mutePhone at all.
    expect(nextSoundAsk(null, true, undefined)).toEqual({ on: true })
  })

  test('a new mute choice goes again while the sound plays, an unchanged one does not', () => {
    const playing = { on: true, mutePhone: true }
    expect(nextSoundAsk(playing, true, true)).toBeNull()
    expect(nextSoundAsk(playing, true, false)).toEqual({ on: true, mutePhone: false })
    expect(nextSoundAsk({ on: true }, true, undefined)).toBeNull()
    // The phone started listing it mid-share.
    expect(nextSoundAsk({ on: true }, true, true)).toEqual({ on: true, mutePhone: true })
  })

  test('turning the sound off sends only off, and the mute choice alone changes nothing while it is off', () => {
    expect(nextSoundAsk({ on: true, mutePhone: true }, false, true)).toEqual({ on: false })
    expect(nextSoundAsk({ on: false }, false, false)).toBeNull()
    expect(nextSoundAsk({ on: false }, true, false)).toEqual({ on: true, mutePhone: false })
  })

  test('the words are short and plain', () => {
    for (const text of [MUTE_LABEL, MUTE_HELP, MUTE_UNSUPPORTED]) {
      expect(text).not.toContain('\u2014')
      expect(text[0]).toBe(text[0].toUpperCase())
    }
    expect(MUTE_LABEL).toBe('Mute phone while its audio plays here')
  })
})

describe('AAC config', () => {
  test('AAC-LC at 48 kHz stereo is 0x11 0x90', () => {
    expect(Array.from(audioSpecificConfig(48000, 2)!)).toEqual([0x11, 0x90])
    expect(Array.from(audioSpecificConfig(44100, 1)!)).toEqual([0x12, 0x08])
  })

  test('a rate the config cannot name has none', () => {
    expect(audioSpecificConfig(47000, 2)).toBeNull()
    expect(audioSpecificConfig(48000, 0)).toBeNull()
  })

  test('reads back what it writes', () => {
    for (const rate of [8000, 16000, 22050, 32000, 44100, 48000, 96000]) {
      for (const channels of [1, 2]) {
        expect(parseAudioSpecificConfig(audioSpecificConfig(rate, channels)!)).toEqual({ objectType: 2, rate, channels })
      }
    }
  })

  test('an explicit rate is read too', () => {
    // AAC-LC, index 15, 48000 in 24 bits, stereo.
    const bits = (2n << 35n) | (15n << 31n) | (48000n << 7n) | (2n << 3n)
    const bytes = new Uint8Array(5)
    for (let i = 0; i < 5; i++) bytes[i] = Number((bits >> BigInt(8 * (4 - i))) & 0xffn)
    expect(parseAudioSpecificConfig(bytes)).toEqual({ objectType: 2, rate: 48000, channels: 2 })
  })

  test('short, empty or surround configs are refused', () => {
    expect(parseAudioSpecificConfig(new Uint8Array([0x11]))).toBeNull()
    expect(parseAudioSpecificConfig(new Uint8Array([0x00, 0x00]))).toBeNull()
    expect(parseAudioSpecificConfig(new Uint8Array([0x11, 0xb0]))).toBeNull()
  })

  test('the codec string names the object type', () => {
    expect(aacCodec(2)).toBe('mp4a.40.2')
  })
})

describe('sound chunks', () => {
  test('come apart into the config and one frame each, with their times', () => {
    const units = new AccessUnitAssembler()
    const config = units.push(phoneChunk(FLAG_CONFIG, 1_000_000, [0x11, 0x90]))
    expect(config).toHaveLength(1)
    expect(config[0].config).toBe(true)
    expect(Array.from(config[0].data)).toEqual([0x11, 0x90])
    const frame = units.push(phoneChunk(0, 1_021_333, [1, 2, 3]))
    expect(frame).toHaveLength(1)
    expect(frame[0].config).toBe(false)
    expect(frame[0].ptsUs).toBe(1_021_333)
    expect(Array.from(frame[0].data)).toEqual([1, 2, 3])
  })
})

describe('when the sound plays', () => {
  const block = 1024 / 48000

  test('the first block starts a little ahead, the next ones right behind it', () => {
    const schedule = new AudioSchedule()
    expect(schedule.place(10, block)).toBeCloseTo(10 + AUDIO_LEAD)
    expect(schedule.place(10.001, block)).toBeCloseTo(10 + AUDIO_LEAD + block)
    expect(schedule.place(10.002, block)).toBeCloseTo(10 + AUDIO_LEAD + 2 * block)
  })

  test('after a gap it starts a little ahead again', () => {
    const schedule = new AudioSchedule()
    schedule.place(10, block)
    expect(schedule.place(20, block)).toBeCloseTo(20 + AUDIO_LEAD)
  })

  test('a burst too far ahead is dropped until the queue plays down', () => {
    const schedule = new AudioSchedule()
    const placed: (number | null)[] = []
    for (let i = 0; i < 20; i++) placed.push(schedule.place(10, block))
    const kept = placed.filter((at) => at !== null) as number[]
    expect(placed.some((at) => at === null)).toBe(true)
    expect(Math.max(...kept) - 10).toBeLessThanOrEqual(AUDIO_MAX_AHEAD)
    // Once played down, blocks are taken again, still in order.
    const later = schedule.place(10.2, block)
    expect(later).not.toBeNull()
    expect(later!).toBeGreaterThan(Math.max(...kept))
  })

  test('after a silence the phone skipped, sound starts a little ahead again', () => {
    const schedule = new AudioSchedule()
    schedule.place(10, block)
    schedule.place(10.02, block)
    // Sound stopped; the phone sent nothing for a while, then sound again.
    schedule.gap()
    expect(schedule.place(11, block)).toBeCloseTo(11 + AUDIO_LEAD)
    expect(schedule.place(11.001, block)).toBeCloseTo(11 + AUDIO_LEAD + block)
  })

  test('a skipped silence never plays over what is still queued', () => {
    const schedule = new AudioSchedule()
    const placed = [0, 1, 2, 3, 4, 5].map(() => schedule.place(10, block)!)
    const end = placed[placed.length - 1] + block
    schedule.gap()
    // What was queued still runs past now + lead: the new block follows it.
    expect(schedule.place(10.01, block)).toBeCloseTo(Math.max(end, 10.01 + AUDIO_LEAD))
    // Queued sound nearly played out: the new block still gets its lead instead of starting at once.
    const again = new AudioSchedule()
    again.place(10, block)
    again.gap()
    const at = again.place(10 + AUDIO_LEAD + block - 0.01, block)!
    expect(at).toBeCloseTo(10 + AUDIO_LEAD + block - 0.01 + AUDIO_LEAD)
  })

  test("a jump in the phone's times is a skipped silence; frames back to back are not", () => {
    const frame = Math.round(block * 1_000_000)
    expect(silenceSkipped(null, 5_000_000)).toBe(false)
    expect(silenceSkipped(5_000_000, 5_000_000 + frame)).toBe(false)
    expect(silenceSkipped(5_000_000, 5_000_000 + AUDIO_GAP_US + frame)).toBe(true)
    // Half a second of silence goes out before the phone stops, so a real skip is always longer than a frame or two.
    expect(AUDIO_GAP_US).toBeGreaterThan(4 * frame)
    expect(AUDIO_GAP_US).toBeLessThan(500_000)
  })

  test('a reset starts over', () => {
    const schedule = new AudioSchedule()
    schedule.place(10, block)
    schedule.place(10, block)
    schedule.reset()
    expect(schedule.place(10, block)).toBeCloseTo(10 + AUDIO_LEAD)
  })
})

describe('the speaker button', () => {
  const options = { x: 20, y: 10, width: 26, height: 26 }
  const title = { x: 54, y: 10, width: 200, height: 26 }

  test('sits beside Options toward the middle, and the title keeps centred clear of it', () => {
    const { sound, title: narrowed } = soundChip(options, title, false)
    expect(sound).toEqual({ x: 52, y: 10, width: 26, height: 26 })
    expect(narrowed.width).toBe(200 - 64)
    expect(narrowed.x + narrowed.width / 2).toBe(title.x + title.width / 2)
    expect(narrowed.x).toBeGreaterThanOrEqual(sound.x + sound.width)
  })

  test('on a Mac, where Options is on the right, it sits to its left', () => {
    const right = { x: 300, y: 10, width: 26, height: 26 }
    expect(soundChip(right, title, true).sound.x).toBe(268)
  })
})

describe('idleWait', () => {
  test('waits until the queue has been empty for the idle time', () => {
    expect(idleWait(10, 10.5)).toBe(Math.ceil((0.5 + AUDIO_IDLE_S) * 1000))
    expect(idleWait(12, 10.5)).toBe(Math.ceil((AUDIO_IDLE_S - 1.5) * 1000))
  })

  test('zero once the output has been quiet that long', () => {
    expect(idleWait(10.5 + AUDIO_IDLE_S, 10.5)).toBe(0)
    expect(idleWait(100, 10.5)).toBe(0)
  })

  test('nothing ever queued: quiet from the start', () => {
    expect(idleWait(0, 0)).toBe(AUDIO_IDLE_S * 1000)
    expect(idleWait(5, 0)).toBe(0)
  })

  test('sleeps after about two seconds of nothing', () => {
    expect(AUDIO_IDLE_S).toBeGreaterThanOrEqual(1)
    expect(AUDIO_IDLE_S).toBeLessThanOrEqual(3)
  })
})
