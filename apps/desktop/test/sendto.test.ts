import { describe, expect, test } from 'bun:test'
import {
  MAX_SEND_TEXT,
  Outbox,
  SEND_FLAG,
  desktopExecArg,
  kdeServiceMenu,
  nautilusScript,
  nemoAction,
  nemoExecArg,
  parseSendMessage,
  sendArgs,
  shQuote,
  type Outgoing,
} from '../src/main/sendtoPure'

const sleep = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms))

describe('send to phone: command line', () => {
  test('no flag is an ordinary launch', () => {
    expect(sendArgs(['/opt/CalmOS/calmos'])).toBeNull()
    expect(sendArgs(['/opt/CalmOS/calmos', '--hidden'])).toBeNull()
  })

  test('the paths after the flag', () => {
    expect(sendArgs(['calmos', SEND_FLAG, '/home/a/report.pdf', '/home/a/photo 1.jpg'])).toEqual(['/home/a/report.pdf', '/home/a/photo 1.jpg'])
    expect(sendArgs(['calmos', SEND_FLAG])).toEqual([])
  })

  test('switches Chromium adds on a second instance are dropped, wherever they land', () => {
    const argv = ['C:\\CalmOS\\CalmOS.exe', SEND_FLAG, '--allow-file-access-from-files', 'C:\\Users\\a\\x.txt', '--original-process-start-time=1']
    expect(sendArgs(argv)).toEqual(['C:\\Users\\a\\x.txt'])
  })

  test("a dev run's app path is ignored", () => {
    expect(sendArgs(['electron', SEND_FLAG, '/src/ftw/apps/desktop', 'a.txt'], ['/src/ftw/apps/desktop'])).toEqual(['a.txt'])
  })
})

describe('send to phone: quoting', () => {
  test('sh words', () => {
    expect(shQuote('/opt/CalmOS/calmos')).toBe(`'/opt/CalmOS/calmos'`)
    expect(shQuote(`/home/a/it's here/CalmOS.AppImage`)).toBe(`'/home/a/it'\\''s here/CalmOS.AppImage'`)
    expect(shQuote('$HOME `x` "y"')).toBe(`'$HOME \`x\` "y"'`)
  })

  test('nautilus script hands every file over', () => {
    expect(nautilusScript(['/home/a/Apps/CalmOS.AppImage'])).toBe(`#!/bin/sh\nexec '/home/a/Apps/CalmOS.AppImage' ${SEND_FLAG} "$@"\n`)
    expect(nautilusScript(['/usr/bin/electron', '/src/app'])).toContain(`exec '/usr/bin/electron' '/src/app' ${SEND_FLAG} "$@"`)
  })

  test('desktop entry Exec arguments', () => {
    expect(desktopExecArg('/opt/CalmOS/calmos')).toBe('"/opt/CalmOS/calmos"')
    expect(desktopExecArg('/home/a/My Apps/CalmOS')).toBe('"/home/a/My Apps/CalmOS"')
    // " ` $ are escaped once; a backslash takes four in the file; % doubles.
    expect(desktopExecArg('a"b`c$d')).toBe('"a\\\\"b\\\\`c\\\\$d"')
    expect(desktopExecArg('a\\b')).toBe('"a\\\\\\\\b"')
    expect(desktopExecArg('100%')).toBe('"100%%"')
  })

  test('KDE service menu', () => {
    const menu = kdeServiceMenu(['/opt/CalmOS/calmos'])
    expect(menu).toContain('[Desktop Entry]\nType=Service\nMimeType=all/allfiles;\nActions=send\nX-KDE-ServiceTypes=KonqPopupMenu/Plugin\n')
    expect(menu).toContain('[Desktop Action send]\nName=Send to phone\nIcon=phone\n')
    expect(menu).toContain(`Exec="/opt/CalmOS/calmos" ${SEND_FLAG} %F\n`)
  })

  test('Nemo action', () => {
    expect(nemoExecArg(`/a/it's`)).toBe(`'/a/it'\\\\''s'`)
    const action = nemoAction(['/opt/CalmOS/calmos'])
    expect(action.startsWith('[Nemo Action]\n')).toBe(true)
    expect(action).toContain(`Exec='/opt/CalmOS/calmos' ${SEND_FLAG} %F\n`)
    expect(action).toContain('Selection=notnone\n')
    expect(action).toContain('Extensions=nodirs;\n')
  })
})

describe('send to phone: browser extension message', () => {
  test('links and text', () => {
    expect(parseSendMessage(JSON.stringify({ type: 'send', kind: 'link', value: 'https://example.com/a' }))).toEqual({ kind: 'link', value: 'https://example.com/a' })
    expect(parseSendMessage(JSON.stringify({ type: 'send', kind: 'text', value: 'hello' }))).toEqual({ kind: 'text', value: 'hello' })
  })

  test('pings and anything else are not sends', () => {
    expect(parseSendMessage('ping')).toBeNull()
    expect(parseSendMessage('null')).toBeNull()
    expect(parseSendMessage(JSON.stringify({ type: 'state' }))).toBeNull()
    expect(parseSendMessage(JSON.stringify({ type: 'send', kind: 'file', value: '/etc/passwd' }))).toBeNull()
    expect(parseSendMessage(JSON.stringify({ type: 'send', kind: 'text', value: 42 }))).toBeNull()
    expect(parseSendMessage(JSON.stringify({ type: 'send', kind: 'text', value: '   ' }))).toBeNull()
  })

  test('text over the limit is refused', () => {
    expect(parseSendMessage(JSON.stringify({ type: 'send', kind: 'text', value: 'x'.repeat(MAX_SEND_TEXT) }))).not.toBeNull()
    expect(parseSendMessage(JSON.stringify({ type: 'send', kind: 'text', value: 'x'.repeat(MAX_SEND_TEXT + 1) }))).toBeNull()
  })
})

describe('send to phone: outbox', () => {
  const file = (path: string): Outgoing => ({ kind: 'file', path })

  test('files opened close together go out as one batch', async () => {
    const batches: Outgoing[][] = []
    const box = new Outbox({ send: (items) => (batches.push(items), []), giveUp: () => {}, gatherMs: 20, waitMs: 500 })
    box.add([file('/a')])
    box.add([file('/b')])
    await sleep(60)
    expect(batches).toEqual([[file('/a'), file('/b')]])
    expect(box.size).toBe(0)
  })

  test('waits for a phone, then sends when one connects', async () => {
    let phone = false
    const sent: Outgoing[] = []
    const gaveUp: Outgoing[] = []
    const box = new Outbox({
      send: (items) => (phone ? (sent.push(...items), []) : items),
      giveUp: (items) => gaveUp.push(...items),
      gatherMs: 5,
      waitMs: 200,
    })
    box.add([file('/a')])
    await sleep(30)
    expect(sent).toEqual([])
    phone = true
    box.flush()
    expect(sent).toEqual([file('/a')])
    await sleep(250)
    expect(gaveUp).toEqual([])
  })

  test('gives up after the wait with what is left', async () => {
    const gaveUp: Outgoing[] = []
    const box = new Outbox({ send: (items) => items, giveUp: (items) => gaveUp.push(...items), gatherMs: 5, waitMs: 40 })
    box.add([file('/a'), { kind: 'text', value: 'hi' }])
    await sleep(80)
    expect(gaveUp).toEqual([file('/a'), { kind: 'text', value: 'hi' }])
    expect(box.size).toBe(0)
  })
})
