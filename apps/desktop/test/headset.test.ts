import { describe, expect, test } from 'bun:test'
import {
  autoStartOnHello,
  CallPause,
  HEADSET_CHUNK_BYTES,
  HeadsetChunks,
  HEADSET_MAX_QUEUED_BYTES,
  headsetEvent,
  headsetStartParams,
  leftoverSinks,
  macRecordProblem,
  MEDIA_PAUSE,
  MEDIA_PLAY,
  mediaRemoteScript,
  nullSinkArgs,
  parecArgs,
  peakLevel,
  phoneAllowsCheck,
  PLAYING_WITHIN_MS,
  sinkInputs,
  SoundMeter,
} from '../src/shared/headset'

/** s16le samples as bytes. */
function pcm(...samples: number[]): Uint8Array {
  const bytes = new Uint8Array(samples.length * 2)
  const view = new DataView(bytes.buffer)
  samples.forEach((s, i) => view.setInt16(i * 2, s, true))
  return bytes
}

describe('the stream to the phone', () => {
  test('is 48 kHz stereo 16-bit PCM in 20 ms chunks, with about 100 ms allowed to wait', () => {
    expect(headsetStartParams(9)).toEqual({ stream: 9, codec: 'pcm', bits: 16, rate: 48000, channels: 2 })
    expect(HEADSET_CHUNK_BYTES).toBe(3840)
    expect(HEADSET_MAX_QUEUED_BYTES).toBe(19200)
  })

  test('reads the phone events and nothing else', () => {
    expect(headsetEvent({ t: 'headset.stop' })).toEqual({ t: 'stop' })
    expect(headsetEvent({ t: 'headset.stop', reason: 'Earbuds gone' })).toEqual({ t: 'stop', reason: 'Earbuds gone' })
    expect(headsetEvent({ t: 'headset.call', active: true })).toEqual({ t: 'call', active: true })
    expect(headsetEvent({ t: 'headset.call', active: 'yes' })).toBeNull()
    expect(headsetEvent({ t: 'mic.stop' })).toBeNull()
    expect(headsetEvent(null)).toBeNull()
  })
})

test('headset chunks preserve PCM across partial, exact, and oversized source buffers', () => {
  const chunks = new HeadsetChunks()
  const result: Buffer[] = []
  const collect = (chunk: Uint8Array) => result.push(Buffer.from(chunk))
  const input = Buffer.alloc(HEADSET_CHUNK_BYTES * 4 + 17)
  for (let i = 0; i < input.length; i++) input[i] = i % 251
  chunks.push(input.subarray(0, 1), collect)
  chunks.push(Buffer.alloc(0), collect)
  chunks.push(input.subarray(1, HEADSET_CHUNK_BYTES - 1), collect)
  expect(result).toHaveLength(0)
  chunks.push(input.subarray(HEADSET_CHUNK_BYTES - 1, HEADSET_CHUNK_BYTES * 3 + 5), collect)
  expect(result).toHaveLength(3)
  chunks.push(input.subarray(HEADSET_CHUNK_BYTES * 3 + 5), collect)
  expect(result).toHaveLength(4)
  expect(Buffer.concat(result)).toEqual(input.subarray(0, HEADSET_CHUNK_BYTES * 4))
  chunks.push(Buffer.alloc(HEADSET_CHUNK_BYTES - 17, 42), collect)
  expect(result[4]).toEqual(Buffer.concat([input.subarray(HEADSET_CHUNK_BYTES * 4), Buffer.alloc(HEADSET_CHUNK_BYTES - 17, 42)]))
})

describe('Linux', () => {
  test('loads a null sink and records its monitor', () => {
    expect(nullSinkArgs()).toContain('sink_name=calmos_phone')
    expect(nullSinkArgs()).toContain('channels=2')
    expect(parecArgs()).toEqual(['--raw', '--format=s16le', '--rate=48000', '--channels=2', '--latency-msec=20', '-d', 'calmos_phone.monitor'])
  })

  test('finds its own sinks left behind, not other modules', () => {
    const list = [
      '12\tmodule-null-sink\tsink_name=calmos_phone format=s16le',
      '13\tmodule-pipe-source\tsource_name=calmos_phone_mic',
      '14\tmodule-null-sink\tsink_name=other',
      '',
    ].join('\n')
    expect(leftoverSinks(list)).toEqual([12])
  })

  test('lists playing streams', () => {
    expect(sinkInputs('5\t0\t3\tprotocol-native.c\ts16le 2ch 44100Hz\n8\t0\t4\tx\ty\n')).toEqual([5, 8])
    expect(sinkInputs('')).toEqual([])
  })
})

describe('SoundMeter', () => {
  test('peaks', () => {
    expect(peakLevel(pcm(0, 0))).toBe(0)
    expect(peakLevel(pcm(100, -32767))).toBe(1)
  })

  test('counts sound as playing for a short while, and silence as paused', () => {
    const meter = new SoundMeter()
    expect(meter.playing(0)).toBe(false)
    meter.heard(pcm(1, 2, 3), 1000)
    expect(meter.playing(1000)).toBe(false)
    meter.heard(pcm(0, 4000, 0), 1000)
    expect(meter.playing(1000 + PLAYING_WITHIN_MS)).toBe(true)
    expect(meter.playing(1001 + PLAYING_WITHIN_MS)).toBe(false)
    meter.heard(pcm(4000), 5000)
    meter.reset()
    expect(meter.playing(5000)).toBe(false)
  })
})

describe('CallPause', () => {
  test('pauses what was playing for a call and plays it after', () => {
    const calls = new CallPause()
    expect(calls.onCall(true, true)).toBe('pause')
    expect(calls.calling).toBe(true)
    // Ringing, then answered: one call.
    expect(calls.onCall(true, false)).toBeNull()
    expect(calls.onCall(false, false)).toBe('resume')
    expect(calls.calling).toBe(false)
    expect(calls.onCall(false, false)).toBeNull()
  })

  test('leaves a stopped player stopped', () => {
    const calls = new CallPause()
    expect(calls.onCall(true, false)).toBeNull()
    expect(calls.onCall(false, true)).toBeNull()
  })

  test('resumes nothing once the sound no longer goes to the phone', () => {
    const calls = new CallPause()
    expect(calls.onCall(true, true)).toBe('pause')
    calls.reset()
    expect(calls.calling).toBe(false)
    expect(calls.onCall(false, false)).toBeNull()
  })
})

test('MediaRemote script sends the command asked', () => {
  expect(mediaRemoteScript(MEDIA_PAUSE)).toContain('MRMediaRemoteSendCommand(1, null)')
  expect(mediaRemoteScript(MEDIA_PLAY)).toContain('MRMediaRemoteSendCommand(0, null)')
})

describe('Mac recording access', () => {
  test('sound can go once allowed, or while macOS has yet to ask', () => {
    expect(macRecordProblem('granted')).toBeNull()
    expect(macRecordProblem('not-determined')).toBeNull()
  })

  test('refused or unknown says where to allow it', () => {
    expect(macRecordProblem('denied')).toContain('Microphone')
    expect(macRecordProblem('unknown')).toContain('System Settings')
    expect(macRecordProblem('restricted')).not.toBeNull()
  })
})

describe('start when the phone connects', () => {
  const base = { auto: true, first: true, has: true, had: false, active: false, canStart: true }

  test('starts on a new connection whose hello lists headset', () => {
    expect(autoStartOnHello(base)).toBe(true)
  })

  test('starts when the phone turns its switch on while it stays connected', () => {
    expect(autoStartOnHello({ ...base, first: false, had: false })).toBe(true)
  })

  test('a later hello for another switch does not start it again', () => {
    expect(autoStartOnHello({ ...base, first: false, had: true })).toBe(false)
  })

  test('not when it is off, the phone does not allow it, it already plays, or setup is missing', () => {
    expect(autoStartOnHello({ ...base, auto: false })).toBe(false)
    expect(autoStartOnHello({ ...base, has: false })).toBe(false)
    expect(autoStartOnHello({ ...base, active: true })).toBe(false)
    expect(autoStartOnHello({ ...base, canStart: false })).toBe(false)
  })
})

describe('the phone’s own switch in Settings', () => {
  test('shows nothing with no phone connected', () => {
    expect(phoneAllowsCheck(null)).toBeNull()
  })

  test('says where to turn it on when the phone does not allow it', () => {
    const check = phoneAllowsCheck({ name: 'Nord 6', headset: false })
    expect(check?.ok).toBe(false)
    expect(check?.label).toBe('Allowed on Nord 6')
    expect(check?.detail).toContain('Play the computer’s sound')
  })

  test('is ready when the phone allows it', () => {
    expect(phoneAllowsCheck({ name: 'Nord 6', headset: true })).toEqual({ label: 'Allowed on Nord 6', ok: true, detail: undefined })
  })
})
