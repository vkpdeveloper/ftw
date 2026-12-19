import { describe, expect, test } from 'bun:test'
import {
  carriesFiles,
  dragHandleRect,
  draggedFar,
  dropResultLine,
  doneNotice,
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
  const p = (name: string, index: number, count: number, done: number, size: number) => ({ name, index, count, done, size })

  test('names the file going now and its place in the drop', () => {
    expect(sendingNote(p('b.pdf', 2, 3, 250, 400))).toBe('Copying b.pdf (2 of 3)')
    expect(sendingNote(p('a.jpg', 1, 1, 0, 100))).toBe('Copying a.jpg')
  })

  test('the bar is the whole drop, and an empty drop is full', () => {
    expect(dropShare(p('b', 2, 3, 250, 400))).toBe(0.625)
    expect(dropShare(p('e', 1, 1, 0, 0))).toBe(1)
    expect(dropShare(p('x', 1, 1, 500, 400))).toBe(1)
  })

  test('how much is copied, in bytes a person reads', () => {
    expect(sizeText(820 * 1024)).toBe('820 KB')
    expect(sizeText(12.4 * 1024 * 1024)).toBe('12.4 MB')
    expect(sizeText(1.25 * 1024 ** 3)).toBe('1.3 GB')
    expect(sentLine(p('x', 1, 2, 12.4 * 1024 * 1024, 27.6 * 1024 * 1024))).toBe('45%, 12.4 MB of 27.6 MB')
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
