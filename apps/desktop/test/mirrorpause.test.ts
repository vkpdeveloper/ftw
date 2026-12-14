import { describe, expect, test } from 'bun:test'
import { mirrorAwake, mirrorHidden, PAUSE_AFTER_MS, shouldPauseMirror } from '../src/shared/mirrorpause'

describe('pausing the picture while the mirror is out of sight', () => {
  test('a live share whose window is out of sight pauses', () => {
    expect(shouldPauseMirror({ live: true, hidden: true, recording: false })).toBe(true)
  })

  test('a window that shows never pauses', () => {
    expect(shouldPauseMirror({ live: true, hidden: false, recording: false })).toBe(false)
  })

  test('nothing to pause before the share runs or after it ends', () => {
    expect(shouldPauseMirror({ live: false, hidden: true, recording: false })).toBe(false)
  })

  test('a recording of the picture keeps it going, out of sight or not', () => {
    expect(shouldPauseMirror({ live: true, hidden: true, recording: true })).toBe(false)
    expect(shouldPauseMirror({ live: true, hidden: false, recording: true })).toBe(false)
  })

  test("the phone's sound and the cameras are not inputs: they run on streams of their own and keep going", () => {
    // Only the three inputs decide; sound playing in the background still lets the picture pause.
    const inputs = { live: true, hidden: true, recording: false, sound: true, camera: true }
    expect(shouldPauseMirror(inputs)).toBe(true)
  })

  test('waits a moment, so a quick minimize and restore asks nothing', () => {
    expect(PAUSE_AFTER_MS).toBeGreaterThanOrEqual(300)
    expect(PAUSE_AFTER_MS).toBeLessThanOrEqual(2_000)
  })
})

describe('out of sight', () => {
  test('minimized or hidden, as the main process says', () => {
    expect(mirrorHidden(false, 'visible')).toBe(true)
  })

  test('the page hidden, as when the window is fully covered on systems that tell', () => {
    expect(mirrorHidden(true, 'hidden')).toBe(true)
  })

  test('shown and visible', () => {
    expect(mirrorHidden(true, 'visible')).toBe(false)
  })
})

describe('keeping the phone awake while controlled', () => {
  test('as chosen while the window shows', () => {
    expect(mirrorAwake(true, false)).toBe(true)
    expect(mirrorAwake(false, false)).toBe(false)
  })

  test('never while the picture is paused out of sight', () => {
    expect(mirrorAwake(true, true)).toBe(false)
    expect(mirrorAwake(false, true)).toBe(false)
  })
})
