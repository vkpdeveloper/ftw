import { describe, expect, test } from 'bun:test'
import type { Transfer } from '../src/shared/bridge'
import {
  carriesFiles,
  dragHandleRect,
  draggedFar,
  dropResultLine,
  doneNotice,
  dropNow,
  dropShare,
  dropVerdict,
  ownShotDrop,
  sendingNote,
  sentLine,
  sizeText,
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

describe('copying many files', () => {
  const row = (id: string, path: string, size: number, done: number, state: Transfer['state'] = 'running'): Transfer => ({
    id,
    name: path.slice(1),
    size,
    done,
    direction: 'out',
    state,
    path,
  })

  test('names the file going now and its place in the drop', () => {
    const list = [row('2', '/b.pdf', 300, 150), row('1', '/a.jpg', 100, 100, 'done')]
    const now = dropNow(list, ['/a.jpg', '/b.pdf', '/c.zip'], new Set())
    expect(now).toEqual({ name: 'b.pdf', index: 2, doneAll: 250, sizeAll: 400 })
    expect(sendingNote(3, 0.5, now)).toBe('Copying b.pdf (2 of 3)')
    expect(sendingNote(1, 0.5, { name: 'a.jpg', index: 1, doneAll: 1, sizeAll: 2 })).toBe('Copying a.jpg')
  })

  test('before any row shows there is no file yet', () => {
    expect(dropNow([], ['/a'], new Set())).toBeNull()
    expect(sentLine(null, null)).toBeNull()
  })

  test('the last finished file stays named until the next starts', () => {
    const now = dropNow([row('1', '/a.jpg', 100, 100, 'done')], ['/a.jpg', '/b.pdf'], new Set())
    expect(now?.name).toBe('a.jpg')
    expect(now?.index).toBe(1)
  })

  test('how much is copied, in bytes a person reads', () => {
    expect(sizeText(820 * 1024)).toBe('820 KB')
    expect(sizeText(12.4 * 1024 * 1024)).toBe('12.4 MB')
    expect(sizeText(1.25 * 1024 ** 3)).toBe('1.3 GB')
    expect(sentLine(0.45, { name: 'x', index: 1, doneAll: 12.4 * 1024 * 1024, sizeAll: 27.6 * 1024 * 1024 })).toBe('45%, 12.4 MB of 27.6 MB')
  })

  test('a stopped drop says so', () => {
    expect(dropResultLine({ sent: 0, failed: 2, skipped: 0, cancelled: true }, 'Pixel')).toBe('Stopped. Nothing was copied.')
    expect(dropResultLine({ sent: 1, failed: 2, skipped: 0, cancelled: true }, 'Pixel')).toBe('Stopped. Copied 1 of 3 files to Pixel')
  })

  test('a phone that went away partway says so', () => {
    expect(dropResultLine({ sent: 0, failed: 1, skipped: 0, lost: true }, 'Pixel')).toBe('The phone went away. Nothing was copied.')
    expect(dropResultLine({ sent: 2, failed: 1, skipped: 0, lost: true }, 'Pixel')).toBe('The phone went away. Copied 2 of 3 files to Pixel')
  })
})

describe('doneNotice', () => {
  test('a banner once files are on the phone', () => {
    expect(doneNotice({ sent: 1, failed: 0, skipped: 0 }, 'Pixel')).toEqual({ title: 'Copied to Pixel', body: 'The file is in Downloads/CalmOS on the phone.' })
    expect(doneNotice({ sent: 3, failed: 0, skipped: 0 }, 'Pixel')?.body).toBe('All 3 files are in Downloads/CalmOS on the phone.')
    expect(doneNotice({ sent: 2, failed: 1, skipped: 0, lost: true }, 'Pixel')?.title).toBe('Copied 2 of 3 files to Pixel')
  })

  test('none when nothing went or it was stopped by hand', () => {
    expect(doneNotice({ sent: 0, failed: 1, skipped: 0 })).toBeNull()
    expect(doneNotice({ sent: 1, failed: 1, skipped: 0, cancelled: true })).toBeNull()
    expect(doneNotice({ sent: 0, failed: 0, skipped: 0, reason: 'The phone is not connected.' })).toBeNull()
  })

  test('no line has an em dash', () => {
    const lines = [doneNotice({ sent: 2, failed: 1, skipped: 0 }, 'Pixel'), dropResultLine({ sent: 1, failed: 1, skipped: 0, cancelled: true })]
    expect(JSON.stringify(lines)).not.toContain('—')
  })
})
