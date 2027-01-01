import { expect, jest, test } from 'bun:test'
import { generateKeyPair } from '../src/core/noise'
import { dialHosts, mergeCandidates, pathOf, sweepDue } from '../src/main/discovery'
import { PhoneLink, raceHosts, type RaceSteps, type RaceTiming } from '../src/main/link'
import type { Discovery } from '../src/main/discovery'
import type { PairedPhone } from '../src/main/store'
import { adbCommands, endpointOf, isCabled, parseDevices, parseForwardPort, parseForwards, TrackParser, USB_SAFETY_POLL_MS, usbHost, usbNote, UsbRoutes, type Run, type Track } from '../src/main/usb'
import { pathLabel, routesLabel } from '../src/renderer/lib/format'

test('adb is looked for in the SDK, Android Studio, Homebrew and PATH on macOS', () => {
  expect(adbCommands('darwin', {}, '/Users/me')).toEqual([
    '/Users/me/Library/Android/sdk/platform-tools/adb',
    '/opt/homebrew/bin/adb',
    '/usr/local/bin/adb',
    'adb',
  ])
  expect(adbCommands('darwin', { ANDROID_HOME: '/opt/sdk' }, '/Users/me')[0]).toBe('/opt/sdk/platform-tools/adb')
})

test('adb is looked for under %LOCALAPPDATA% on Windows, then PATH', () => {
  expect(adbCommands('win32', { LOCALAPPDATA: 'C:\\Users\\me\\AppData\\Local' }, 'C:\\Users\\me')).toEqual([
    'C:\\Users\\me\\AppData\\Local\\Android\\Sdk\\platform-tools\\adb.exe',
    'adb.exe',
  ])
  expect(adbCommands('win32', {}, 'C:\\Users\\me')[0]).toBe('C:\\Users\\me\\AppData\\Local\\Android\\Sdk\\platform-tools\\adb.exe')
})

test('adb is looked for in the SDK and system spots on Linux', () => {
  expect(adbCommands('linux', { ANDROID_SDK_ROOT: '/sdk' }, '/home/me')).toEqual([
    '/sdk/platform-tools/adb',
    '/home/me/Android/Sdk/platform-tools/adb',
    '/usr/bin/adb',
    '/usr/local/bin/adb',
    'adb',
  ])
})

const DEVICES = `* daemon not running; starting now at tcp:5037
* daemon started successfully
List of devices attached
0A1B2C3D4E5F6          device usb:1-1 product:oriole model:Pixel_6 device:oriole transport_id:3
R58M12ABCDE            unauthorized usb:1-2 transport_id:4
ZY22ABCD               no permissions (missing udev rules? user is in the plugdev group); see [http://developer.android.com/tools/device.html]
192.168.1.20:5555      device product:oriole model:Pixel_6 device:oriole transport_id:5
adb-0A1B2C3D-xyz._adb-tls-connect._tcp device product:oriole model:Pixel_6 device:oriole transport_id:6
emulator-5554          device product:sdk_gphone64 model:sdk_gphone64_arm64 device:emu64a transport_id:7
WIN0SERIAL	device product:a52q model:SM_A525F device:a52q transport_id:8

`

test('adb devices -l is parsed into serial, state and properties', () => {
  const devices = parseDevices(DEVICES)
  expect(devices.map((d) => [d.serial, d.state])).toEqual([
    ['0A1B2C3D4E5F6', 'device'],
    ['R58M12ABCDE', 'unauthorized'],
    ['ZY22ABCD', 'no permissions'],
    ['192.168.1.20:5555', 'device'],
    ['adb-0A1B2C3D-xyz._adb-tls-connect._tcp', 'device'],
    ['emulator-5554', 'device'],
    ['WIN0SERIAL', 'device'],
  ])
  expect(devices[0]).toEqual({ serial: '0A1B2C3D4E5F6', state: 'device', usb: '1-1', product: 'oriole', model: 'Pixel 6', transportId: '3' })
  // Windows lists no usb: field; the plain `adb devices` form has none of the properties.
  expect(devices[6].model).toBe('SM A525F')
  expect(parseDevices('List of devices attached\nABC\tdevice\n')).toEqual([{ serial: 'ABC', state: 'device' }])
  expect(parseDevices('')).toEqual([])
})

test('only phones on a cable count: not wireless debugging, not an emulator', () => {
  const cabled = parseDevices(DEVICES).filter(isCabled).map((d) => d.serial)
  expect(cabled).toEqual(['0A1B2C3D4E5F6', 'R58M12ABCDE', 'ZY22ABCD', 'WIN0SERIAL'])
})

test('forwards to the phone link port are read per serial, and the port tcp:0 picked is read back', () => {
  const list = '0A1B2C3D4E5F6 tcp:41234 tcp:47811\nR58M12ABCDE tcp:5000 tcp:8080\nWIN0SERIAL tcp:41300 tcp:47811\r\n'
  expect([...parseForwards(list)]).toEqual([
    ['0A1B2C3D4E5F6', 41234],
    ['WIN0SERIAL', 41300],
  ])
  expect(parseForwardPort('41234\n')).toBe(41234)
  expect(parseForwardPort('error: device offline\n')).toBeNull()
})

test('a USB address dials the forwarded port on this computer', () => {
  expect(usbHost(41234)).toBe('usb:41234')
  expect(pathOf('usb:41234')).toBe('usb')
  expect(endpointOf('usb:41234', 47811)).toEqual({ host: '127.0.0.1', port: 41234 })
  expect(endpointOf('192.168.1.20', 47811)).toEqual({ host: '192.168.1.20', port: 47811 })
})

test('Settings says how to use the cable, and how it is going', () => {
  expect(usbNote({ adb: false, devices: [] })).toContain('Needs adb')
  expect(usbNote({ adb: true, devices: [] })).toContain('USB debugging on')
  expect(usbNote({ adb: true, devices: [{ serial: 'A', state: 'unauthorized' }] })).toContain('Allow USB debugging')
  expect(usbNote({ adb: true, devices: [{ serial: 'A', state: 'device' }] })).toContain('used ahead of Wi-Fi')
  // Wireless debugging is not the cable.
  expect(usbNote({ adb: true, devices: [{ serial: '10.0.0.2:5555', state: 'device' }] })).not.toContain('used ahead')
})

test('the phone list names the cable, fastest route first', () => {
  expect(pathLabel('usb')).toBe('USB cable')
  expect(routesLabel('lan', ['lan', 'tailscale'])).toBe('Same Wi-Fi + Tailscale')
  expect(routesLabel('lan', ['lan', 'tailscale', 'usb'])).toBe('USB cable + Same Wi-Fi + Tailscale')
  expect(routesLabel('usb', ['usb'])).toBe('USB cable')
})

/** A fake adb: answers by argument list, and logs every call. */
function fakeAdb(answers: { devices: string; forwards?: string; forward?: Record<string, string> }) {
  const calls: string[][] = []
  const run: Run = async (bin, args) => {
    calls.push([bin, ...args])
    if (args[0] === 'version') return { ok: bin === '/sdk/adb', stdout: 'Android Debug Bridge version 1.0.41' }
    if (args[0] === 'devices') return { ok: true, stdout: answers.devices }
    if (args[0] === 'forward') return { ok: true, stdout: answers.forwards ?? '' }
    if (args[0] === '-s') return answers.forward?.[args[1]] ? { ok: true, stdout: answers.forward[args[1]] } : { ok: false, stdout: '' }
    return { ok: false, stdout: '' }
  }
  return { run, calls }
}

test('a plugged-in phone gets a forward, reusing one that is there, and its key is read', async () => {
  const adb = fakeAdb({
    devices: 'List of devices attached\nAAA device usb:1-1 model:Pixel_6\nBBB device usb:1-2 model:Nord\nCCC unauthorized usb:1-3\n',
    forwards: 'AAA tcp:41234 tcp:47811\n',
    forward: { BBB: '41500\n' },
  })
  const peeks: number[] = []
  const usb = new UsbRoutes(
    async (_host, port) => {
      peeks.push(port)
      return port === 41234 ? { name: 'Pixel', fingerprint: 'aa11' } : null
    },
    adb.run,
    () => ['/missing/adb', '/sdk/adb', 'adb'],
    (path) => path === '/sdk/adb',
  )
  let changes = 0
  usb.onChange = () => void changes++
  await usb.poll()
  // A full path that is not there is not even run.
  expect(adb.calls.some((c) => c[0] === '/missing/adb')).toBe(false)
  expect(adb.calls).toContainEqual(['/sdk/adb', '-s', 'BBB', 'forward', 'tcp:0', 'tcp:47811'])
  expect(adb.calls.some((c) => c.includes('AAA') && c.includes('tcp:0'))).toBe(false)
  expect(usb.list()).toEqual([
    { serial: 'AAA', name: 'Pixel', host: 'usb:41234', fingerprint: 'aa11' },
    // Its key is not read yet (the app is off, say): it is listed, but no phone dials it.
    { serial: 'BBB', name: 'Nord', host: 'usb:41500', fingerprint: undefined },
  ])
  expect(changes).toBe(1)
  expect(usb.state().adb).toBe(true)

  // The next poll does not read the key again, and nothing changed.
  peeks.length = 0
  await usb.poll()
  expect(peeks).toEqual([])
  expect(changes).toBe(1)
})

test('without adb nothing runs again for minutes, and nothing is listed', async () => {
  const calls: string[][] = []
  const usb = new UsbRoutes(
    async () => null,
    async (bin, args) => {
      calls.push([bin, ...args])
      return { ok: false, stdout: '' }
    },
    () => ['adb'],
    () => false,
  )
  await usb.poll()
  await usb.poll()
  expect(calls).toEqual([['adb', 'version']])
  expect(usb.list()).toEqual([])
  expect(usb.state().adb).toBe(false)
})

test('a pulled cable drops the phone from the list', async () => {
  let devices = 'List of devices attached\nAAA device usb:1-1\n'
  const usb = new UsbRoutes(
    async () => ({ name: 'Pixel', fingerprint: 'aa11' }),
    async (_bin, args) => {
      if (args[0] === 'devices') return { ok: true, stdout: devices }
      if (args[0] === 'forward') return { ok: true, stdout: 'AAA tcp:41234 tcp:47811\n' }
      return { ok: true, stdout: '' }
    },
    () => ['adb'],
  )
  await usb.poll()
  expect(usb.list().map((p) => p.host)).toEqual(['usb:41234'])
  devices = 'List of devices attached\n'
  await usb.poll()
  expect(usb.list()).toEqual([])
})

test('a paired phone dials its cable first, then Wi-Fi, then Tailscale', () => {
  const tailnet = [{ name: 'pixel', dnsName: 'pixel.tail1234.ts.net', ip: '100.101.2.3' }]
  const hosts = dialHosts({ addresses: ['192.168.1.20', 'usb:40000'] }, [], tailnet, new Set(), ['usb:41234'])
  // An old USB address that was saved is not dialed: only the cable plugged in now.
  expect(hosts).toEqual(['usb:41234', '192.168.1.20', '100.101.2.3'])
  expect(dialHosts({ addresses: ['192.168.1.20'] }, [], tailnet, new Set())).toEqual(['192.168.1.20', '100.101.2.3'])
})

test('a phone on the cable and the Wi-Fi is one entry; one on the cable alone is its own entry', () => {
  const lan = [{ name: 'Nord', fingerprint: 'aa11', addresses: ['192.168.1.20'], port: 47811 }]
  const usb = [
    { serial: 'AAA', name: 'Nord', host: 'usb:41234', fingerprint: 'aa11' },
    { serial: 'BBB', name: 'Pixel', host: 'usb:41500', fingerprint: 'bb22' },
    { serial: 'CCC', name: 'Unknown', host: 'usb:41600' },
  ]
  const list = mergeCandidates(lan, [], new Set(['bb22']), new Set(), usb)
  expect(list.map((c) => c.key)).toEqual(['lan:aa11', 'usb:bb22'])
  expect(list[0]).toMatchObject({ host: '192.168.1.20', path: 'lan', routes: ['lan', 'usb'], usbHost: 'usb:41234' })
  expect(list[1]).toMatchObject({ host: 'usb:41500', path: 'usb', routes: ['usb'], paired: true })
})

test('a phone on the cable needs no Wi-Fi sweeps more often than one on Wi-Fi', () => {
  const now = 1_000_000
  expect(sweepDue({ mdns: 0, swept: 1, lastSweepAt: now - 30_000, now, links: [{ id: 'a', name: 'A', host: 'usb:41234' }] })).toBe(false)
})

const timing: RaceTiming = { staggerMs: 30, usbAfterMs: 100, tailnetAfterMs: 120, lanGraceMs: 150, lanConnectMs: 400, tailnetConnectMs: 400 }

function fakeSteps(plan: Record<string, { connect?: number; handshake?: number; fail?: 'connect' | 'handshake' }>) {
  const log = { started: [] as Array<{ host: string; at: number }>, destroyed: new Set<string>() }
  const t0 = Date.now()
  const steps: RaceSteps<{ host: string }, string> = {
    connect: (host, _timeoutMs, signal) =>
      new Promise((resolve, reject) => {
        log.started.push({ host, at: Date.now() - t0 })
        const p = plan[host] ?? {}
        const timer = setTimeout(() => (p.fail === 'connect' ? reject(new Error('refused')) : resolve({ host })), p.connect ?? 0)
        signal.addEventListener('abort', () => {
          clearTimeout(timer)
          log.destroyed.add(host)
          reject(new Error('cancelled'))
        })
      }),
    handshake: (socket, host, claim) =>
      new Promise((resolve, reject) => {
        const p = plan[host] ?? {}
        setTimeout(() => {
          if (log.destroyed.has(host)) return reject(new Error('connection closed'))
          if (p.fail === 'handshake') return reject(new Error('the phone hung up'))
          if (!claim()) return reject(new Error('another address answered first'))
          resolve(`session over ${socket.host}`)
        }, p.handshake ?? 0)
      }),
    destroy: (socket) => log.destroyed.add(socket.host),
  }
  return { steps, log }
}

test('the cable wins over a faster Wi-Fi address: Wi-Fi waits its turn', async () => {
  const { steps, log } = fakeSteps({ 'usb:41234': { connect: 0, handshake: 40 }, '192.168.1.20': { connect: 0, handshake: 0 } })
  const won = await raceHosts(['192.168.1.20', 'usb:41234'], steps, timing)
  expect(won.host).toBe('usb:41234')
  expect(log.started.map((s) => s.host)).toEqual(['usb:41234'])
})

test('Wi-Fi starts at once when the cable fails, as when it was just pulled', async () => {
  const { steps, log } = fakeSteps({ 'usb:41234': { connect: 0, handshake: 5, fail: 'handshake' }, '192.168.1.20': { connect: 5, handshake: 5 } })
  const won = await raceHosts(['usb:41234', '192.168.1.20', '100.101.2.3'], steps, timing)
  expect(won.host).toBe('192.168.1.20')
  expect(log.started.find((s) => s.host === '192.168.1.20')!.at).toBeLessThan(timing.usbAfterMs!)
})

test('Wi-Fi starts after the cable head start when the cable says nothing', async () => {
  const { steps, log } = fakeSteps({ 'usb:41234': { connect: 0, handshake: 1000 }, '192.168.1.20': { connect: 5, handshake: 5 } })
  const won = await raceHosts(['usb:41234', '192.168.1.20'], steps, { ...timing, lanGraceMs: 0 })
  expect(won.host).toBe('192.168.1.20')
  expect(log.started.find((s) => s.host === '192.168.1.20')!.at).toBeGreaterThanOrEqual(timing.usbAfterMs! - 5)
  expect(log.destroyed.has('usb:41234')).toBe(true)
})

function linkWith(usb: Array<{ host: string; fingerprint?: string }>) {
  const discovery = {
    lanPhones: () => [],
    tailnetPhones: () => [],
    usbPhones: () => usb.map((p) => ({ serial: 'AAA', name: 'Pixel', ...p })),
  } as unknown as Discovery
  const phone: PairedPhone = { id: 'aa11', publicKey: '00', name: 'Pixel', platform: 'android', pairedAt: 0, lastSeen: 0, lastPath: null, addresses: [] }
  const local = { key: generateKeyPair(), name: 'Mac', platform: 'macos' as const, version: '1', features: () => [] }
  const hooks = { onMessage() {}, onConnected() {}, onDisconnected() {}, onChange() {}, onUnpaired() {}, onPhoneUpdated() {} }
  return new PhoneLink(phone, local, discovery, hooks)
}

test('a session over the cable ends as soon as the cable is gone from the list', async () => {
  const usb = [{ host: 'usb:41234', fingerprint: 'aa11' }]
  const link = linkWith(usb)
  const closed: string[] = []
  const peer = { close: (error?: Error) => closed.push(error?.message ?? '') }
  Object.assign(link, { peer, host: 'usb:41234' })
  await link.reroute([])
  expect(closed).toEqual([])
  usb.length = 0
  await link.reroute([])
  expect(closed).toEqual(['unplugged'])
  link.stop()
})

test('a Wi-Fi session tries the cable once the phone is plugged in, and only this phone’s cable', async () => {
  const usb = [{ host: 'usb:41500', fingerprint: 'someone-else' }]
  const link = linkWith(usb)
  const raced: string[][] = []
  Object.assign(link, {
    peer: { close() {} },
    host: '192.168.1.20',
    race: async (hosts: string[]) => {
      raced.push(hosts)
      throw new Error('no answer')
    },
  })
  await link.reroute(['192.168.1.5'])
  expect(raced).toEqual([])
  usb.push({ host: 'usb:41234', fingerprint: 'aa11' })
  await link.reroute(['192.168.1.5'])
  expect(raced).toEqual([['usb:41234']])
  link.stop()
})

test('a phone that gets plugged in while away is dialed at once', () => {
  const usb: Array<{ host: string; fingerprint?: string }> = []
  const link = linkWith(usb)
  let kicks = 0
  link.kick = () => void kicks++
  link.discovered()
  usb.push({ host: 'usb:41234' })
  link.discovered()
  expect(kicks).toBe(0)
  usb[0].fingerprint = 'aa11'
  link.discovered()
  expect(kicks).toBe(1)
  link.discovered()
  expect(kicks).toBe(1)
})

/** One `adb track-devices` message: four hex digits of length in bytes, then the list. */
const message = (list: string) => {
  const body = Buffer.from(list, 'utf8')
  return Buffer.concat([Buffer.from(body.length.toString(16).padStart(4, '0'), 'latin1'), body])
}

test('the track-devices stream is read message by message, however it is cut', () => {
  const parser = new TrackParser()
  const one = message('AAA\tdevice usb:1-1 product:oriole model:Pixel_6 device:oriole transport_id:3\n')
  const two = message('')
  const three = message('AAA\tdevice usb:1-1 model:Pixel_6\nBBB\tunauthorized usb:1-2 transport_id:4\n')
  const all = Buffer.concat([one, two, three])
  // Byte by byte: nothing comes out early, and every message comes out once.
  const out: string[] = []
  for (const byte of all) out.push(...parser.push(Buffer.from([byte])))
  expect(out.length).toBe(3)
  expect(parseDevices(out[0])).toEqual([{ serial: 'AAA', state: 'device', usb: '1-1', product: 'oriole', model: 'Pixel 6', transportId: undefined }].map(({ transportId: _t, ...d }) => ({ ...d, ...(parseDevices(out[0])[0].transportId ? { transportId: '3' } : {}) })))
  // An empty list is a message too: the last phone was unplugged.
  expect(out[1]).toBe('')
  expect(parseDevices(out[1])).toEqual([])
  expect(parseDevices(out[2]).map((d) => [d.serial, d.state])).toEqual([
    ['AAA', 'device'],
    ['BBB', 'unauthorized'],
  ])
  // All at once, the same.
  expect(new TrackParser().push(all)).toEqual(out)
})

test('a fragmented long track-devices frame is read without dropping its next frame', () => {
  const parser = new TrackParser()
  const body = 'AAA\tdevice model:Pixel_6\n'.repeat(1000)
  const frame = Buffer.concat([message(body), message('')])
  const out: string[] = []
  for (const byte of frame) out.push(...parser.push(Buffer.from([byte])))
  expect(out).toEqual([body, ''])
})

test('the track-devices length counts bytes, not characters', () => {
  const parser = new TrackParser()
  const list = 'ÄÖÜ\tdevice model:Téléphone\n'
  const bytes = message(list)
  expect(bytes.subarray(0, 4).toString()).toBe(Buffer.byteLength(list).toString(16).padStart(4, '0'))
  expect(parser.push(Buffer.concat([bytes, message('')]))).toEqual([list, ''])
})

test('a stray line in the track-devices stream is skipped up to its newline', () => {
  const parser = new TrackParser()
  const stray = Buffer.from('* daemon not running; starting now at tcp:5037\n* daemon started successfully\n', 'latin1')
  expect(parser.push(Buffer.concat([stray, message('AAA\tdevice\n')]))).toEqual(['AAA\tdevice\n'])
  // Half a stray line waits for the rest.
  expect(parser.push('* half')).toEqual([])
  expect(parser.push(Buffer.concat([Buffer.from(' a line\n'), message('')]))).toEqual([''])
})

/** A fake `adb track-devices`: each start is logged, and the test says what it prints and when it ends. */
function fakeTrack() {
  const starts: { args: string[]; data: (chunk: Buffer) => void; ended: () => void; killed: boolean }[] = []
  const track: Track = (_bin, args, on) => {
    const entry = { args, data: on.data, ended: on.ended, killed: false }
    starts.push(entry)
    return { kill: () => void (entry.killed = true) }
  }
  return { track, starts }
}

const settle = async () => {
  for (let i = 0; i < 50; i++) await Promise.resolve()
}

test('a plug and an unplug come from track-devices, not from a timer', async () => {
  jest.useFakeTimers()
  try {
    const adb = fakeAdb({ devices: 'List of devices attached\n', forwards: 'AAA tcp:41234 tcp:47811\n' })
    const tracked = fakeTrack()
    const usb = new UsbRoutes(async () => ({ name: 'Pixel', fingerprint: 'aa11' }), adb.run, () => ['/sdk/adb'], () => true, Date.now, tracked.track)
    let changes = 0
    usb.onChange = () => void changes++
    usb.start()
    await settle()
    expect(tracked.starts.map((s) => s.args)).toEqual([['track-devices', '-l']])
    const listed = adb.calls.filter((c) => c[1] === 'devices').length

    // Plugged in: the tracker says so, and the phone is forwarded and listed.
    tracked.starts[0].data(message('AAA\tdevice usb:1-1 model:Pixel_6\n'))
    await settle()
    expect(usb.list().map((p) => p.host)).toEqual(['usb:41234'])
    // Unplugged: gone again.
    tracked.starts[0].data(message(''))
    await settle()
    expect(usb.list()).toEqual([])
    // The first list (nothing), the plug, the unplug.
    expect(changes).toBe(3)

    // Minutes go by with nothing plugged in: `adb devices` runs only on the slow safety check, never every few seconds.
    jest.advanceTimersByTime(5 * 60_000)
    await settle()
    expect(adb.calls.filter((c) => c[1] === 'devices').length - listed).toBeLessThanOrEqual(5 * 60_000 / USB_SAFETY_POLL_MS)
    expect(tracked.starts.length).toBe(1)

    usb.stop()
    expect(tracked.starts[0].killed).toBe(true)
  } finally {
    jest.useRealTimers()
  }
})

test('track-devices that ends starts again, slower each time it ends without a word', async () => {
  jest.useFakeTimers()
  try {
    const adb = fakeAdb({ devices: 'List of devices attached\n' })
    const tracked = fakeTrack()
    const usb = new UsbRoutes(async () => null, adb.run, () => ['/sdk/adb'], () => true, Date.now, tracked.track)
    usb.start()
    await settle()
    expect(tracked.starts.length).toBe(1)

    // It ran and spoke, then ended (adb kill-server, say): back a second later.
    tracked.starts[0].data(message(''))
    tracked.starts[0].ended()
    jest.advanceTimersByTime(999)
    expect(tracked.starts.length).toBe(1)
    jest.advanceTimersByTime(1)
    expect(tracked.starts.length).toBe(2)

    // An adb too old for -l ends at once without a word: asked again without -l, after a longer wait.
    tracked.starts[1].ended()
    jest.advanceTimersByTime(1999)
    expect(tracked.starts.length).toBe(2)
    jest.advanceTimersByTime(1)
    expect(tracked.starts[2].args).toEqual(['track-devices'])
    tracked.starts[2].data(message(''))
    expect(usb.state().adb).toBe(true)
    usb.stop()
  } finally {
    jest.useRealTimers()
  }
})

test('track-devices that never speaks is given up on, and adb is looked for again only after minutes', async () => {
  jest.useFakeTimers()
  try {
    const adb = fakeAdb({ devices: 'List of devices attached\n' })
    const tracked = fakeTrack()
    const usb = new UsbRoutes(async () => null, adb.run, () => ['/sdk/adb'], () => true, Date.now, tracked.track)
    usb.start()
    await settle()
    for (let i = 0; i < 6; i++) {
      tracked.starts.at(-1)!.ended()
      jest.advanceTimersByTime(60_000)
      await settle()
    }
    const started = tracked.starts.length
    expect(usb.state().adb).toBe(false)
    const versions = adb.calls.filter((c) => c[1] === 'version').length
    // Nothing is started again for a while: no spawn loop when adb is broken.
    jest.advanceTimersByTime(3 * 60_000)
    await settle()
    expect(tracked.starts.length).toBe(started)
    expect(adb.calls.filter((c) => c[1] === 'version').length).toBe(versions)
    usb.stop()
  } finally {
    jest.useRealTimers()
  }
})

test('without adb, start runs nothing again for minutes and starts no tracker', async () => {
  jest.useFakeTimers()
  try {
    const calls: string[][] = []
    const tracked = fakeTrack()
    const usb = new UsbRoutes(
      async () => null,
      async (bin, args) => {
        calls.push([bin, ...args])
        return { ok: false, stdout: '' }
      },
      () => ['adb'],
      () => false,
      Date.now,
      tracked.track,
    )
    usb.start()
    await settle()
    jest.advanceTimersByTime(4 * 60_000)
    await settle()
    expect(calls).toEqual([['adb', 'version']])
    expect(tracked.starts).toEqual([])
    usb.stop()
  } finally {
    jest.useRealTimers()
  }
})

test('a phone on the cable whose key was not read is read again when a phone connects', async () => {
  const adb = fakeAdb({ devices: 'List of devices attached\nAAA device usb:1-1\n', forwards: 'AAA tcp:41234 tcp:47811\n' })
  let answer: { name: string; fingerprint: string } | null = null
  let peeks = 0
  const tracked = fakeTrack()
  const usb = new UsbRoutes(
    async () => {
      peeks++
      return answer
    },
    adb.run,
    () => ['/sdk/adb'],
    () => true,
    Date.now,
    tracked.track,
  )
  usb.start()
  await settle()
  expect(peeks).toBe(1)
  expect(usb.list()[0].fingerprint).toBeUndefined()
  // The app came up and the phone connected over Wi-Fi: its key is read on the cable now, not minutes later.
  answer = { name: 'Pixel', fingerprint: 'aa11' }
  usb.phoneConnected()
  await settle()
  expect(peeks).toBe(2)
  expect(usb.list()[0].fingerprint).toBe('aa11')
  usb.stop()
})
