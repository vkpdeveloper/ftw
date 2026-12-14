import { describe, expect, test } from 'bun:test'
import { leftoverModules, MAX_QUEUED_BYTES, micEvent, parsePcmStream, pipeSourceArgs } from '../src/shared/phonemic'

describe('parsePcmStream', () => {
  test('takes the phone mic stream', () => {
    expect(parsePcmStream({ t: 'mic.start', stream: 7, codec: 'pcm', bits: 16, rate: 48000, channels: 1, hold: true })).toEqual({
      stream: 7,
      rate: 48000,
      channels: 1,
      bits: 16,
      hold: true,
    })
  })

  test('refuses what it would play wrong', () => {
    expect(parsePcmStream({ stream: 7, codec: 'opus' })).toHaveProperty('error')
    expect(parsePcmStream({ stream: 7, rate: 44100 })).toHaveProperty('error')
    expect(parsePcmStream({ stream: 7, channels: 2 })).toHaveProperty('error')
    expect(parsePcmStream({ stream: 7, bits: 24 })).toHaveProperty('error')
    expect(parsePcmStream({ codec: 'pcm' })).toHaveProperty('error')
    expect(parsePcmStream(null)).toHaveProperty('error')
  })
})

test('the pipe source is named so meeting apps list it', () => {
  const args = pipeSourceArgs('/tmp/x/mic')
  expect(args.slice(0, 2)).toEqual(['load-module', 'module-pipe-source'])
  expect(args).toContain('file=/tmp/x/mic')
  expect(args).toContain('format=s16le')
  expect(args).toContain('rate=48000')
  expect(args).toContain('channels=1')
  expect(args.at(-1)).toBe(`source_properties="device.description='CalmOS Phone Mic'"`)
})

test('finds only its own leftover pipe sources', () => {
  const list = [
    '12\tmodule-pipe-source\tsource_name=calmos_phone_mic file=/tmp/a/mic format=s16le\t',
    '13\tmodule-pipe-source\tsource_name=other file=/tmp/b\t',
    '14\tmodule-null-sink\tsink_name=calmos_phone_mic\t',
  ].join('\n')
  expect(leftoverModules(list)).toEqual([12])
  expect(leftoverModules('')).toEqual([])
})

test('the queue holds about 120 ms of 48 kHz mono', () => {
  expect(MAX_QUEUED_BYTES).toBe(11520)
})

test('reads the phone mic events', () => {
  expect(micEvent({ t: 'mic.stop' })).toEqual({ t: 'stop' })
  expect(micEvent({ t: 'mic.state', hold: false })).toEqual({ t: 'hold', hold: false })
  expect(micEvent({ t: 'mic.state' })).toBeNull()
  expect(micEvent({ t: 'camera.stop' })).toBeNull()
})
