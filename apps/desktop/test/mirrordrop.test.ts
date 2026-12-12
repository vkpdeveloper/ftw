import { describe, expect, test } from 'bun:test'
import type { Transfer } from '../src/shared/bridge'
import {
  carriesFiles,
  dragHandleRect,
  draggedFar,
  dropResultLine,
  dropShare,
  dropVerdict,
  ownShotDrop,
  sendingNote,
  startsShotDrag,
  titleBeside,
} from '../src/shared/mirrordrop'
import { shotName } from '../src/shared/mirrorframe'

describe('dropVerdict', () => {
  test('a connected phone that takes files', () => {
    expect(dropVerdict({ name: 'Pixel', connected: true, files: true })).toEqual({ ok: true, title: 'Drop to send to Pixel' })
  })

  test('a phone with no name is the phone', () => {
    expect(dropVerdict({ name: '  ', connected: true, files: true })).toEqual({ ok: true, title: 'Drop to send to the phone' })
  })

  test('the access switch off on the phone says where to turn it on', () => {
    const v = dropVerdict({ name: 'Pixel', connected: true, files: false })
    expect(v.ok).toBe(false)
    if (!v.ok) {
      expect(v.title).toBe('Sending files is off')
      expect(v.line).toContain('Settings > Computers')
    }
  })

  test('no phone, or one away, is not connected', () => {
    expect(dropVerdict(null).ok).toBe(false)
    const v = dropVerdict({ name: 'Pixel', connected: false, files: true })
    expect(v.ok).toBe(false)
    if (!v.ok) expect(v.title).toBe('Phone is not connected')
  })

  test('no line has an em dash', () => {
    for (const v of [dropVerdict(null), dropVerdict({ connected: true, files: false }), dropVerdict({ connected: true, files: true })]) {
      expect(JSON.stringify(v)).not.toContain('—')
    }
  })
})

describe('carriesFiles', () => {
  test('only drags with files', () => {
    expect(carriesFiles(['Files'])).toBe(true)
    expect(carriesFiles(['text/plain', 'Files'])).toBe(true)
    expect(carriesFiles(['text/plain', 'text/uri-list'])).toBe(false)
    expect(carriesFiles(undefined)).toBe(false)
  })
})

describe('dropResultLine', () => {
  test('all sent', () => {
    expect(dropResultLine({ sent: 1, failed: 0, skipped: 0 }, 'Pixel')).toBe('Sent 1 file to Pixel')
    expect(dropResultLine({ sent: 3, failed: 0, skipped: 0 }, 'Pixel')).toBe('Sent 3 files to Pixel')
  })

  test('some failed', () => {
    expect(dropResultLine({ sent: 2, failed: 1, skipped: 0 }, 'Pixel')).toBe('Sent 2 of 3 files to Pixel')
    expect(dropResultLine({ sent: 0, failed: 1, skipped: 0 })).toBe('The file could not be sent')
    expect(dropResultLine({ sent: 0, failed: 2, skipped: 0 })).toBe('The files could not be sent')
  })

  test('folders are left out and said so', () => {
    expect(dropResultLine({ sent: 0, failed: 0, skipped: 2 })).toBe('Folders cannot be sent, only files.')
    expect(dropResultLine({ sent: 1, failed: 0, skipped: 1 }, 'Pixel')).toBe('Sent 1 file to Pixel. A folder was left out.')
    expect(dropResultLine({ sent: 1, failed: 0, skipped: 2 }, 'Pixel')).toBe('Sent 1 file to Pixel. 2 folders were left out.')
  })

  test('a reason wins', () => {
    expect(dropResultLine({ sent: 0, failed: 0, skipped: 0, reason: 'The phone is not connected.' })).toBe('The phone is not connected.')
  })
})

describe('sendingNote', () => {
  test('with and without progress', () => {
    expect(sendingNote(1, null)).toBe('Sending 1 file')
    expect(sendingNote(2, 0.426)).toBe('Sending 2 files, 43%')
    expect(sendingNote(2, 1.4)).toBe('Sending 2 files, 100%')
  })
})

describe('dropShare', () => {
  const row = (id: string, path: string, size: number, done: number, state: Transfer['state'] = 'running', direction: Transfer['direction'] = 'out'): Transfer => ({
    id,
    name: path,
    size,
    done,
    direction,
    state,
    path,
  })

  test('null until a row shows', () => {
    expect(dropShare([], ['/a'], new Set())).toBeNull()
  })

  test('counts only rows that came after the drop', () => {
    const old = row('old', '/a', 100, 100, 'done')
    expect(dropShare([old], ['/a'], new Set(['old']))).toBeNull()
    const fresh = row('new', '/a', 100, 25)
    // Newest first, as the transfers list is.
    expect(dropShare([fresh, old], ['/a'], new Set(['old']))).toBe(0.25)
  })

  test('sums across files, a finished one in full', () => {
    const list = [row('1', '/a', 100, 0, 'done'), row('2', '/b', 300, 150)]
    expect(dropShare(list, ['/a', '/b'], new Set())).toBe((100 + 150) / 400)
  })

  test('ignores incoming rows and empty files', () => {
    expect(dropShare([row('1', '/a', 100, 50, 'running', 'in')], ['/a'], new Set())).toBeNull()
    expect(dropShare([row('1', '/a', 0, 0, 'done')], ['/a'], new Set())).toBe(1)
  })
})

describe('drag out', () => {
  test('a press drags the screen out view only, and only with Alt while controlling', () => {
    expect(startsShotDrag({ altKey: false, button: 0 }, false)).toBe(true)
    expect(startsShotDrag({ altKey: false, button: 0 }, true)).toBe(false)
    expect(startsShotDrag({ altKey: true, button: 0 }, true)).toBe(true)
    expect(startsShotDrag({ altKey: true, button: 2 }, true)).toBe(false)
    expect(startsShotDrag({ altKey: true, button: 0, metaKey: true }, true)).toBe(false)
    expect(startsShotDrag({ altKey: false, button: 0, ctrlKey: true }, false)).toBe(false)
  })

  test('a small move is still a click', () => {
    expect(draggedFar({ x: 0, y: 0 }, { x: 2, y: 2 })).toBe(false)
    expect(draggedFar({ x: 0, y: 0 }, { x: 3, y: 3 })).toBe(true)
  })

  test('the window ignores its own screenshot dropped back on it', () => {
    const name = shotName(new Date(2026, 11, 12, 9, 5, 7))
    expect(ownShotDrop([name], true)).toBe(true)
    expect(ownShotDrop([name], false)).toBe(false)
    expect(ownShotDrop([name, 'notes.txt'], true)).toBe(false)
    expect(ownShotDrop(['holiday.png'], true)).toBe(false)
  })
})

describe('the handle', () => {
  const options = { x: 300, y: 8, width: 26, height: 26 }

  test('sits beside Options on the title side', () => {
    expect(dragHandleRect(options, true)).toEqual({ x: 268, y: 8, width: 26, height: 26 })
    expect(dragHandleRect({ ...options, x: 10 }, false)).toEqual({ x: 42, y: 8, width: 26, height: 26 })
  })

  test('the title narrows on both sides and stays centred', () => {
    const title = { x: 44, y: 8, width: 222, height: 26 }
    const narrowed = titleBeside(title, dragHandleRect(options, true))
    expect(narrowed.x + narrowed.width / 2).toBe(title.x + title.width / 2)
    expect(narrowed.width).toBe(222 - 64)
    expect(titleBeside({ ...title, width: 20 }, dragHandleRect(options, true)).width).toBe(0)
  })
})
