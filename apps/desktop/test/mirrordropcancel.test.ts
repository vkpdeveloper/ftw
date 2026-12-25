import { afterAll, describe, expect, mock, test } from 'bun:test'
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { DEV_AGENTS_HINT, DEV_MODE_HINT, DEV_UPDATE_HINT, doneNotice, dropResultLine, NOT_ADOPTED } from '../src/shared/mirrordrop'
import { FakePhone } from './mcpfake'

mock.module('electron', () => ({ app: { getPath: () => tmpdir() } }))
const { DropRun, sendDropped } = await import('../src/main/dropsend')
const { Transfers } = await import('../src/main/files')

const dir = mkdtempSync(join(tmpdir(), 'calmos-drop-'))
afterAll(() => rmSync(dir, { recursive: true, force: true }))
const file = (name: string) => {
  const path = join(dir, name)
  writeFileSync(path, Buffer.alloc(1024, 1))
  return path
}

/** A phone that holds each stream open until it is cancelled or let go. */
function fakePeer() {
  const sent: { t: string; stream?: number }[] = []
  const waiting = new Map<number, (ok: boolean) => void>()
  let next = 1
  const peer = {
    closed: false,
    sent,
    allocStream: () => next++,
    send: (message: { t: string; stream?: number }) => sent.push(message),
    sendStream: (stream: number) => new Promise<boolean>((resolve) => waiting.set(stream, resolve)),
    cancelOutgoing: (stream: number) => {
      sent.push({ t: 'stream.cancel', stream })
      waiting.get(stream)?.(false)
    },
    holds: (stream: number) => waiting.has(stream),
    finish: (stream: number) => waiting.get(stream)?.(true),
    drop: () => {
      peer.closed = true
      for (const resolve of waiting.values()) resolve(false)
    },
  }
  return peer
}

async function until(check: () => boolean, ms = 2000) {
  const end = Date.now() + ms
  while (!check()) {
    if (Date.now() > end) throw new Error('the drop never got that far')
    await new Promise((resolve) => setTimeout(resolve, 1))
  }
}

describe('stopping a drop', () => {
  test('Cancel stops the file going now on the wire and sends no more', async () => {
    const peer = fakePeer()
    const run = new DropRun(peer as never)
    const done = sendDropped(peer as never, ['files'], [file('a.txt'), file('b.txt'), file('c.txt')], new Transfers(), run)
    await until(() => peer.holds(1))
    peer.finish(1)
    await until(() => peer.holds(2))
    run.cancel()
    const result = await done
    expect(result).toEqual({ sent: 1, failed: 2, skipped: 0, cancelled: true })
    expect(peer.sent.filter((m) => m.t === 'stream.cancel')).toEqual([{ t: 'stream.cancel', stream: 2 }])
    expect(peer.sent.filter((m) => m.t === 'file.offer').length).toBe(2)
  })

  test('a phone that goes away partway is told apart from a stop', async () => {
    const peer = fakePeer()
    const transfers = new Transfers()
    const done = sendDropped(peer as never, ['files'], [file('d.txt'), file('e.txt')], transfers, new DropRun(peer as never))
    await until(() => peer.holds(1))
    peer.drop()
    const result = await done
    expect(result).toEqual({ sent: 0, failed: 2, skipped: 0, lost: true })
    expect(transfers.list[0].state).toBe('failed')
    expect(transfers.list[0].reason).toBe('the phone went away')
  })

  test('the drop knows its totals up front and follows the file going now', async () => {
    const peer = fakePeer()
    const transfers = new Transfers()
    const run = new DropRun(peer as never)
    const done = sendDropped(peer as never, ['files'], [file('g.txt'), dir, file('h.txt'), file('g.txt')], transfers, run)
    await until(() => peer.holds(1))
    // The folder is left out and the repeat counted once.
    expect(run.progress(transfers.list)).toEqual({ name: 'g.txt', index: 1, count: 2, done: 0, size: 2048 })
    peer.finish(1)
    await until(() => peer.holds(2))
    expect(run.progress(transfers.list)).toEqual({ name: 'h.txt', index: 2, count: 2, done: 1024, size: 2048 })
    peer.finish(2)
    expect(await done).toEqual({ sent: 2, failed: 0, skipped: 1 })
  })

  test('a stopped row says it was stopped', async () => {
    const peer = fakePeer()
    const transfers = new Transfers()
    const run = new DropRun(peer as never)
    const done = sendDropped(peer as never, ['files'], [file('f.txt')], transfers, run)
    await until(() => peer.holds(1))
    run.cancel()
    await done
    expect(transfers.list[0].reason).toBe('you stopped it')
  })
})

describe('an APK dropped on a phone with Dev Mode', () => {
  const DEV = ['files', 'agent', 'dev', 'devDrop']
  const apk = (name: string, bytes = 2048) => {
    const path = join(dir, name)
    const body = Buffer.alloc(bytes, 9)
    body.set([0x50, 0x4b, 0x03, 0x04])
    writeFileSync(path, body)
    return path
  }
  const installedReply = (p: Record<string, unknown>) => ({ state: 'installed', how: 'silent', pkg: 'com.example.todo', label: 'Todo', versionName: '1.4.2', versionCode: 142, token: p.token })

  test('installs it through the phone instead of copying it, as the person, and it becomes a test app', async () => {
    const peer = fakePeer()
    const phone = new FakePhone()
    phone.handlers['dev.result'] = installedReply
    const path = apk('todo.apk')
    const result = await sendDropped(peer as never, DEV as never, [path], new Transfers(), new DropRun(peer as never), { phone })
    expect(peer.sent.filter((m) => m.t === 'file.offer')).toEqual([])
    expect(phone.files).toHaveLength(1)
    expect(phone.files[0]).toMatchObject({ t: 'dev.install', path, fields: { name: 'todo.apk', size: 2048, agent: 'CalmOS', person: true, grant: false } })
    expect(phone.last('dev.result')?.params.token).toBe(phone.files[0]?.fields.token)
    // No agent session is started for the person's own install.
    expect(phone.types(true)).not.toContain('agent.start')
    expect(result).toEqual({ sent: 0, failed: 0, skipped: 0, apps: [{ name: 'todo.apk', state: 'installed', label: 'Todo', version: '1.4.2 (142)' }] })
    expect(dropResultLine(result, 'Pixel')).toBe('Installed Todo 1.4.2 (142)')
    expect(doneNotice(result, 'Pixel')).toEqual({ title: 'Installed Todo 1.4.2 (142)', body: "It's on Pixel as a test app." })
  })

  test('over the USB cable it goes in with adb, CalmOS as installer, and the phone adopts it', async () => {
    const peer = fakePeer()
    const phone = new FakePhone()
    phone.cable = () => ({ bin: '/opt/adb', serial: 'S1' })
    phone.handlers['dev.adopt'] = () => ({ pkg: 'com.example.todo', label: 'Todo', versionName: '2.0', versionCode: 20 })
    const ran: string[][] = []
    const adb = async (_bin: string, args: string[]) => (ran.push(args), { ok: true, stdout: 'Performing Streamed Install\nSuccess\n', stderr: '' })
    const path = apk('todo-cable.apk')
    const run = new DropRun(peer as never)
    const result = await sendDropped(peer as never, DEV as never, [path], new Transfers(), run, { phone, adb })
    expect(ran).toEqual([['-s', 'S1', 'install', '-r', '-t', '-i', 'com.vkpdeveloper.ftw', path]])
    expect(phone.files).toEqual([])
    expect(phone.last('dev.adopt')?.params).toMatchObject({ agent: 'CalmOS', person: true, since: expect.any(Number) })
    expect(result.apps).toEqual([{ name: 'todo-cable.apk', state: 'installed', label: 'Todo', version: '2.0 (20)' }])
  })

  test('adb and the phone say why it failed in plain words, and a wait for the person says what to do', async () => {
    const peer = fakePeer()
    const phone = new FakePhone()
    phone.cable = () => ({ bin: 'adb', serial: 'S1' })
    const adb = async () => ({ ok: false, stdout: '', stderr: 'adb: failed to install x.apk: Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE: Package com.example.todo signatures do not match newer version]' })
    const failed = await sendDropped(peer as never, DEV as never, [apk('old.apk')], new Transfers(), undefined, { phone, adb })
    expect(failed.apps).toEqual([{ name: 'old.apk', state: 'failed', why: 'signed with a different key than the build on the phone' }])
    expect(dropResultLine(failed)).toBe("Couldn't install old: signed with a different key than the build on the phone")
    expect(doneNotice(failed, 'Pixel')).toEqual({ title: "Couldn't install old", body: 'Signed with a different key than the build on the phone.' })

    const wire = new FakePhone()
    wire.handlers['dev.result'] = () => ({ state: 'person', pkg: 'com.example.todo', label: 'Todo', message: "Android's Install screen for Todo waits on the phone with a question CalmOS leaves to them" })
    const waiting = await sendDropped(peer as never, DEV as never, [apk('todo-wait.apk')], new Transfers(), undefined, { phone: wire })
    expect(dropResultLine(waiting)).toBe("Waiting for you on the phone: answer Android's question on the Install screen")
    expect(doneNotice(waiting, 'Pixel')).toEqual({ title: 'Waiting for you on Pixel', body: "Answer Android's question on the Install screen on the phone to install Todo." })

    // Android doesn't let CalmOS install apps yet: the phone let the APK go, so it has to be dropped again.
    const unknown = new FakePhone()
    unknown.handlers['dev.result'] = () => ({ state: 'person', pkg: 'com.example.todo', label: 'Todo', message: "Android doesn't let CalmOS install apps yet. On the phone: Settings > Apps > Special app access > Install unknown apps > CalmOS > Allow, once." })
    const redrop = await sendDropped(peer as never, DEV as never, [apk('todo-unknown.apk')], new Transfers(), undefined, { phone: unknown })
    expect(dropResultLine(redrop)).toBe("Couldn't install Todo: allow installs from CalmOS on the phone (Install unknown apps), then drop it again")
    expect(doneNotice(redrop, 'Pixel')).toEqual({ title: "Couldn't install Todo", body: 'Allow installs from CalmOS on the phone (Install unknown apps), then drop it again.' })
  })

  test("over the cable, an app the phone won't take as a test app is installed but says so", async () => {
    const peer = fakePeer()
    const phone = new FakePhone()
    phone.cable = () => ({ bin: 'adb', serial: 'S1' })
    phone.handlers['dev.adopt'] = () => {
      throw new Error('Dev Mode is off on the phone.')
    }
    const adb = async () => ({ ok: true, stdout: 'Success\n', stderr: '' })
    const result = await sendDropped(peer as never, DEV as never, [apk('todo-noadopt.apk')], new Transfers(), undefined, { phone, adb })
    expect(result.apps).toEqual([{ name: 'todo-noadopt.apk', state: 'installed', why: NOT_ADOPTED }])
    expect(doneNotice(result, 'Pixel')).toEqual({ title: 'Installed todo-noadopt', body: `It's on Pixel, but ${NOT_ADOPTED}.` })
  })

  test('Dev Mode turned off partway through a drop: the APKs after that are copied, not installed over the cable', async () => {
    const peer = fakePeer()
    const phone = new FakePhone()
    phone.cable = () => ({ bin: 'adb', serial: 'S1' })
    phone.handlers['dev.adopt'] = () => ({ pkg: 'com.example.one', label: 'One' })
    let features: string[] = DEV
    const ran: string[][] = []
    const adb = async (_bin: string, args: string[]) => {
      ran.push(args)
      // The first install is in; the person turns Dev Mode off before the second.
      features = ['files', 'agent']
      return { ok: true, stdout: 'Success\n', stderr: '' }
    }
    const done = sendDropped(peer as never, DEV as never, [apk('one.apk'), apk('two.apk')], new Transfers(), undefined, { phone, adb, features: () => features })
    await until(() => peer.holds(1))
    peer.finish(peer.sent.find((m) => m.t === 'file.offer')?.stream as number)
    const result = await done
    expect(ran.length).toBe(1)
    expect(result).toEqual({ sent: 1, failed: 0, skipped: 0, hint: DEV_MODE_HINT, apps: [{ name: 'one.apk', state: 'installed', label: 'One' }] })
  })

  test('without Dev Mode it is copied like any file, and the banner says how to have it installed', async () => {
    const peer = fakePeer()
    const phone = new FakePhone()
    const path = apk('plain.apk')
    const done = sendDropped(peer as never, ['files', 'agent'] as never, [path], new Transfers(), undefined, { phone })
    await until(() => peer.holds(1))
    peer.finish(peer.sent.find((m) => m.t === 'file.offer')?.stream as number)
    const result = await done
    expect(phone.files).toEqual([])
    expect(result).toEqual({ sent: 1, failed: 0, skipped: 0, hint: DEV_MODE_HINT })
    expect(doneNotice(result, 'Pixel')).toEqual({ title: 'Copied to Pixel', body: `The file is in Downloads/CalmOS on the phone. ${DEV_MODE_HINT}` })
  })

  test('the hint fits the phone: AI agents off here, or a phone too old for installs by dropping', async () => {
    for (const [features, hint] of [
      [['files'], DEV_AGENTS_HINT],
      [['files', 'agent', 'dev'], DEV_UPDATE_HINT],
    ] as const) {
      const peer = fakePeer()
      const done = sendDropped(peer as never, features as never, [apk('hint.apk')], new Transfers(), undefined, { phone: new FakePhone() })
      await until(() => peer.holds(1))
      peer.finish(1)
      expect((await done).hint).toBe(hint)
    }
  })

  test('a file named .apk that is no app is copied, with no hint', async () => {
    const peer = fakePeer()
    const phone = new FakePhone()
    const done = sendDropped(peer as never, DEV as never, [file('notes.apk')], new Transfers(), undefined, { phone })
    await until(() => peer.holds(1))
    peer.finish(1)
    expect(await done).toEqual({ sent: 1, failed: 0, skipped: 0 })
    expect(phone.files).toEqual([])
  })

  test('a mixed drop copies the files and installs the apps, one at a time in order', async () => {
    const peer = fakePeer()
    const phone = new FakePhone()
    const order: string[] = []
    phone.handlers['dev.result'] = (p) => (order.push('install'), installedReply(p))
    const done = sendDropped(peer as never, DEV as never, [file('one.txt'), apk('mixed.apk'), file('two.txt')], new Transfers(), new DropRun(peer as never), { phone })
    await until(() => peer.holds(1))
    order.push('copy')
    peer.finish(1)
    await until(() => peer.holds(2))
    order.push('copy')
    peer.finish(2)
    const result = await done
    expect(order).toEqual(['copy', 'install', 'copy'])
    expect(peer.sent.filter((m) => m.t === 'file.offer')).toHaveLength(2)
    expect(phone.files.map((f) => f.t)).toEqual(['dev.install'])
    expect(result).toEqual({ sent: 2, failed: 0, skipped: 0, apps: [{ name: 'mixed.apk', state: 'installed', label: 'Todo', version: '1.4.2 (142)' }] })
    expect(dropResultLine(result, 'Pixel')).toBe('Installed Todo 1.4.2 (142). Sent 2 files to Pixel')
    expect(doneNotice(result, 'Pixel')).toEqual({ title: 'Installed Todo 1.4.2 (142)', body: "It's on Pixel as a test app. All 2 files are in Downloads/CalmOS on the phone." })
  })

  test('the card follows the app on the wire, then says it is installing; Stop cancels the stream', async () => {
    const peer = fakePeer()
    const phone = new FakePhone()
    phone.sendFile = (t, fields, path, watch) => {
      phone.files.push({ t, fields, path })
      const stream = peer.allocStream()
      watch?.onStream?.(stream)
      watch?.onProgress?.(1024)
      return peer.sendStream(stream)
    }
    const run = new DropRun(peer as never)
    const done = sendDropped(peer as never, DEV as never, [apk('big.apk', 4096), apk('next.apk')], new Transfers(), run, { phone })
    await until(() => peer.holds(1))
    expect(run.progress([])).toEqual({ name: 'big.apk', index: 1, count: 2, done: 1024, size: 6144, install: true })
    run.cancel()
    const result = await done
    expect(peer.sent.filter((m) => m.t === 'stream.cancel')).toEqual([{ t: 'stream.cancel', stream: 1 }])
    expect(phone.files).toHaveLength(1)
    expect(result).toEqual({ sent: 0, failed: 2, skipped: 0, cancelled: true })

    const slow = new FakePhone()
    let answer: ((v: Record<string, unknown>) => void) | undefined
    slow.handlers['dev.result'] = () => new Promise((resolve) => (answer = resolve))
    const watching = new DropRun(peer as never)
    const going = sendDropped(peer as never, DEV as never, [apk('slow.apk')], new Transfers(), watching, { phone: slow })
    await until(() => answer !== undefined)
    expect(watching.progress([])).toMatchObject({ install: true, installing: true, done: 2048, size: 2048 })
    answer?.({ state: 'failed', label: 'Slow', message: 'INSTALL_FAILED_OLDER_SDK: Requires newer sdk version #35 (current version is #30)' })
    expect((await going).apps).toEqual([{ name: 'slow.apk', state: 'failed', label: 'Slow', why: 'needs a newer Android' }])
  })

  test('Stop while the phone installs stops waiting at once, and says the phone may still finish', async () => {
    const peer = fakePeer()
    const slow = new FakePhone()
    // The phone never answers; Stop must not wait for it.
    slow.handlers['dev.result'] = () => new Promise(() => {})
    const run = new DropRun(peer as never)
    const going = sendDropped(peer as never, DEV as never, [apk('wait.apk'), file('after.txt')], new Transfers(), run, { phone: slow })
    await until(() => run.progress([])?.installing === true)
    expect(run.progress([])).toMatchObject({ install: true, installing: true })
    run.cancel()
    const result = await going
    expect(result).toEqual({ sent: 0, failed: 1, skipped: 0, cancelled: true, apps: [{ name: 'wait.apk', state: 'stopped' }] })
    expect(dropResultLine(result, 'Pixel')).toBe('Stopped waiting. The phone may still finish installing. Stopped. Nothing was copied.')
    // Stopped by hand: no banner.
    expect(doneNotice(result, 'Pixel')).toBeNull()
    // The install itself is left alone: nothing was cancelled on the phone.
    expect(peer.sent.filter((m) => m.t === 'stream.cancel')).toEqual([])
  })

  test('Stop while adb installs over the cable stops waiting for it', async () => {
    const peer = fakePeer()
    const phone = new FakePhone()
    phone.cable = () => ({ bin: 'adb', serial: 'S1' })
    let adbRan = false
    const adb = () => ((adbRan = true), new Promise<never>(() => {}))
    const run = new DropRun(peer as never)
    const going = sendDropped(peer as never, DEV as never, [apk('cable.apk')], new Transfers(), run, { phone, adb })
    await until(() => adbRan)
    expect(adbRan).toBe(true)
    run.cancel()
    const result = await going
    expect(result.apps).toEqual([{ name: 'cable.apk', state: 'stopped' }])
    expect(result.cancelled).toBe(true)
    expect(dropResultLine(result)).toBe('Stopped waiting. The phone may still finish installing')
  })

  test('Stop while the phone adopts a cable install stops waiting for it too', async () => {
    const peer = fakePeer()
    const phone = new FakePhone()
    phone.cable = () => ({ bin: 'adb', serial: 'S1' })
    let asked = false
    phone.handlers['dev.adopt'] = () => ((asked = true), new Promise<never>(() => {}))
    const adb = async () => ({ ok: true, stdout: 'Success\n', stderr: '' })
    const run = new DropRun(peer as never)
    const going = sendDropped(peer as never, DEV as never, [apk('adopt.apk')], new Transfers(), run, { phone, adb })
    await until(() => asked)
    expect(asked).toBe(true)
    run.cancel()
    const result = await going
    expect(result.apps).toEqual([{ name: 'adopt.apk', state: 'stopped' }])
    expect(result.cancelled).toBe(true)
  })
})
