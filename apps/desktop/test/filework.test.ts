import { describe, expect, test } from 'bun:test'
import { DONE_MS, WorkList } from '../src/main/worklist'
import { percent, shownWork, workNotice, workWords, type FileWork } from '../src/shared/filework'
import { pathsInPlist, pathsInUriList } from '../src/shared/clipfiles'

const line = (work: FileWork) => {
  const { before, name, after } = workWords(work)
  return [before, name, after].filter(Boolean).join(' ')
}

describe('work list', () => {
  test('a copy shows the moment it starts, moves, and says when it is done', () => {
    let at = 0
    const list = new WorkList(() => at)
    let told = 0
    const ended: FileWork[] = []
    list.onChange = () => told++
    list.onEnd = (work) => ended.push(work)
    const run = list.start('copy', ['IMG_1.jpg'])
    expect(told).toBe(1)
    expect(line(list.list[0])).toBe('Copying IMG_1.jpg')
    at = 200
    run.part(0, 45, 100)
    expect(percent(list.list[0])).toBe(45)
    run.end({ ok: true })
    expect(line(list.list[0])).toBe('Copied IMG_1.jpg ready to paste')
    expect(ended).toHaveLength(1)
    expect(workNotice(ended[0])).toEqual({ title: 'Copied IMG_1.jpg', body: 'Ready to paste' })
  })

  test('progress reaches the windows ten times a second at most and never goes back', () => {
    let at = 0
    const list = new WorkList(() => at)
    let told = 0
    const run = list.start('download', ['a', 'b'], 'Downloads')
    list.onChange = () => told++
    for (let i = 1; i <= 1000; i++) {
      at++
      run.part(0, i, 1000)
    }
    expect(told).toBe(10)
    // A folder's size joins the total late.
    at += 1000
    run.part(1, 0, 9000)
    expect(list.list[0].progress).toBe(1)
  })

  test('a newer copy takes over, so an older one can not land on the clipboard after it', () => {
    const list = new WorkList()
    const slow = list.start('copy', ['big.mp4'])
    const other = list.start('download', ['c.zip'], 'Downloads')
    const quick = list.start('copy', ['small.jpg'])
    expect(slow.signal.aborted).toBe(true)
    expect(other.signal.aborted).toBe(false)
    slow.end({ ok: true })
    quick.end({ ok: true })
    expect(list.list.map((w) => [w.name, w.state])).toEqual([['small.jpg', 'done'], ['c.zip', 'running']])
    expect(shownWork(list.list)?.name).toBe('small.jpg')
  })

  test('what was just asked for takes the place of how something earlier ended', () => {
    const list = new WorkList()
    list.start('upload', ['a'], 'Download').end({ ok: true })
    list.start('copy', ['b'])
    expect(line(shownWork(list.list)!)).toBe('Copying b')
    expect(list.list).toHaveLength(1)
  })

  test('Stop aborts it and shows at once; what it answers later changes nothing', () => {
    const list = new WorkList()
    const ended: FileWork[] = []
    list.onEnd = (work) => ended.push(work)
    const run = list.start('upload', ['a', 'b', 'c'], 'Download')
    list.stop(run.id)
    expect(run.signal.aborted).toBe(true)
    run.end({ ok: false, failed: 3 })
    expect(list.list[0].state).toBe('stopped')
    expect(ended).toHaveLength(0)
    expect(list.running).toBe(false)
  })

  test('opening leaves no trace when it works, and says why when it does not', () => {
    const list = new WorkList()
    list.start('open', ['a.pdf']).end({ ok: true })
    expect(list.list).toEqual([])
    list.start('open', ['b.pdf']).end({ ok: false, reason: 'The phone is away' })
    expect(line(list.list[0])).toBe('Could not open b.pdf The phone is away')
  })

  test('some that did not make it are counted', () => {
    const list = new WorkList()
    list.start('download', ['a', 'b', 'c'], 'Downloads').end({ ok: false, failed: 1, path: '/x/a' })
    expect(line(list.list[0])).toBe('Saved 2 items 1 did not make it')
    list.start('download', ['a', 'b', 'c'], 'Downloads').end({ ok: true, path: '/x/a' })
    expect(line(list.list[0])).toBe('Saved 3 items to Downloads')
    expect(DONE_MS).toBeGreaterThan(2000)
  })
})

describe('files on the clipboard', () => {
  test('Finder’s list, names with & and spaces whole', () => {
    expect(pathsInPlist('<plist version="1.0"><array><string>/Users/v/a &amp; b.txt</string><string>/tmp/&lt;x&gt;</string></array></plist>')).toEqual(['/Users/v/a & b.txt', '/tmp/<x>'])
    expect(pathsInPlist('')).toEqual([])
  })
  test('a Linux file manager’s list', () => {
    expect(pathsInUriList('# copied\r\nfile:///home/v/my%20file.txt\r\nhttps://example.com\r\nfile:///b')).toEqual(['/home/v/my file.txt', '/b'])
  })
})
