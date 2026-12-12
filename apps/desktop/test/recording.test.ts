import { describe, expect, test } from 'bun:test'
import { fitInside, formatElapsed, isRecordingExt, pickRecordingType, recordingName, recordingFolder, recordSize } from '../src/shared/recording'

describe('recordingName', () => {
  test('is named like a screenshot, by when it started', () => {
    expect(recordingName(new Date(2026, 11, 12, 17, 5, 32), 'mp4')).toBe('Phone screen 2026-12-12 at 17.05.32.mp4')
    expect(recordingName(new Date(2026, 0, 3, 9, 0, 7), 'webm')).toBe('Phone screen 2026-01-03 at 09.00.07.webm')
  })

  test('holds no characters a file name cannot', () => {
    expect(recordingName(new Date(), 'mp4')).not.toMatch(/[\\/:*?"<>|]/)
  })
})

describe('pickRecordingType', () => {
  const only = (...mimes: string[]) => (mime: string) => mimes.includes(mime)

  test('MP4 with H.264 first', () => {
    expect(pickRecordingType(() => true, false)).toEqual({ mime: 'video/mp4;codecs=avc1', ext: 'mp4', audio: false })
  })

  test('WebM VP9, then VP8, when MP4 cannot be recorded', () => {
    expect(pickRecordingType(only('video/webm;codecs=vp9', 'video/webm;codecs=vp8'), false)?.mime).toBe('video/webm;codecs=vp9')
    expect(pickRecordingType(only('video/webm;codecs=vp8'), false)).toEqual({ mime: 'video/webm;codecs=vp8', ext: 'webm', audio: false })
    expect(pickRecordingType(only('video/webm'), false)?.ext).toBe('webm')
  })

  test('with sound, a type that carries it first', () => {
    expect(pickRecordingType(() => true, true)).toEqual({ mime: 'video/mp4;codecs=avc1,mp4a.40.2', ext: 'mp4', audio: true })
    expect(pickRecordingType(only('video/mp4;codecs=avc1,opus', 'video/mp4;codecs=avc1'), true)?.mime).toBe('video/mp4;codecs=avc1,opus')
    expect(pickRecordingType(only('video/webm;codecs=vp9,opus', 'video/mp4;codecs=avc1'), true)?.mime).toBe('video/webm;codecs=vp9,opus')
  })

  test('without sound when no type carries it', () => {
    expect(pickRecordingType(only('video/mp4;codecs=avc1'), true)).toEqual({ mime: 'video/mp4;codecs=avc1', ext: 'mp4', audio: false })
  })

  test('never a type with sound when none is asked for', () => {
    expect(pickRecordingType(only('video/mp4;codecs=avc1,mp4a.40.2'), false)).toBeNull()
  })

  test('null when nothing records, and a check that throws counts as no', () => {
    expect(pickRecordingType(() => false, false)).toBeNull()
    expect(
      pickRecordingType((mime) => {
        if (mime.startsWith('video/mp4')) throw new Error('nope')
        return true
      }, false)?.ext,
    ).toBe('webm')
  })
})

describe('formatElapsed', () => {
  test('minutes and seconds, then hours', () => {
    expect(formatElapsed(0)).toBe('0:00')
    expect(formatElapsed(5_400)).toBe('0:05')
    expect(formatElapsed(59_999)).toBe('0:59')
    expect(formatElapsed(60_000)).toBe('1:00')
    expect(formatElapsed(754_000)).toBe('12:34')
    expect(formatElapsed(3_723_000)).toBe('1:02:03')
  })

  test('never negative or broken', () => {
    expect(formatElapsed(-500)).toBe('0:00')
    expect(formatElapsed(Number.NaN)).toBe('0:00')
  })
})

describe('recordSize', () => {
  test('keeps the shape, with even sides', () => {
    const size = recordSize({ width: 1080, height: 2400 })
    expect(size).toEqual({ width: 864, height: 1920 })
    expect(size.width % 2).toBe(0)
    expect(size.height % 2).toBe(0)
  })

  test('a small stream records at the smallest size, a large one at the largest', () => {
    expect(Math.max(...Object.values(recordSize({ width: 300, height: 667 })))).toBe(960)
    expect(recordSize({ width: 2400, height: 1080 })).toEqual({ width: 1920, height: 864 })
  })

  test('odd sizes come out even', () => {
    const size = recordSize({ width: 721, height: 1601 })
    expect(size.width % 2).toBe(0)
    expect(size.height % 2).toBe(0)
  })

  test('an unknown size is a common phone shape', () => {
    expect(recordSize({ width: 0, height: 0 })).toEqual({ width: 864, height: 1920 })
  })
})

describe('fitInside', () => {
  test('the same shape fills the video', () => {
    expect(fitInside({ width: 540, height: 1200 }, { width: 864, height: 1920 })).toEqual({ x: 0, y: 0, width: 864, height: 1920 })
  })

  test('a phone turned on its side sits in the middle with bars above and below', () => {
    const r = fitInside({ width: 2400, height: 1080 }, { width: 864, height: 1920 })
    expect(r.x).toBe(0)
    expect(r.width).toBe(864)
    expect(r.height).toBeCloseTo(388.8)
    expect(r.y).toBeCloseTo((1920 - 388.8) / 2)
  })

  test('an empty picture fills the box', () => {
    expect(fitInside({ width: 0, height: 0 }, { width: 10, height: 20 })).toEqual({ x: 0, y: 0, width: 10, height: 20 })
  })
})

describe('recordingFolder', () => {
  test('saves to the Desktop on every system', () => {
    expect(recordingFolder('/Users/me/Desktop', '/Users/me', () => true)).toEqual({ dir: '/Users/me/Desktop', folder: 'Desktop' })
    expect(recordingFolder('C:\\Users\\me\\OneDrive\\Desktop', 'C:\\Users\\me', () => true)).toEqual({
      dir: 'C:\\Users\\me\\OneDrive\\Desktop',
      folder: 'Desktop',
    })
    expect(recordingFolder('/home/me/Schreibtisch', '/home/me', () => true)).toEqual({ dir: '/home/me/Schreibtisch', folder: 'Desktop' })
  })

  test('falls back to the home folder when there is no Desktop', () => {
    expect(recordingFolder('/home/me/Desktop', '/home/me', () => false)).toEqual({ dir: '/home/me', folder: 'your home folder' })
    expect(recordingFolder(undefined, '/home/me', () => true)).toEqual({ dir: '/home/me', folder: 'your home folder' })
  })
})

test('isRecordingExt', () => {
  expect(isRecordingExt('mp4')).toBe(true)
  expect(isRecordingExt('webm')).toBe(true)
  expect(isRecordingExt('exe')).toBe(false)
  expect(isRecordingExt(undefined)).toBe(false)
})
