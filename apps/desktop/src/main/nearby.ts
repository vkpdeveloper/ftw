// Nearby on this computer: keeps each phone's beacon key, runs the system's
// Bluetooth scanner while it is needed, dials a phone the moment it shows up,
// and locks the computer when the phone walks away (when that is turned on).
// The rules live in proximity.ts; see docs/companion-protocol-remote.md.
import { app, powerMonitor, safeStorage, systemPreferences } from 'electron'
import { execFile, spawn, type ChildProcess } from 'node:child_process'
import type { PhoneLink } from './link'
import type { Feature } from '../shared/protocol'
import type { NearbyStatus, Settings } from '../shared/bridge'
import { readJson, writeJson } from './store'
import { powershellArgs, systemTools, type Os, type RemoteContext } from './remote'
import { BeaconKey, clockOffset, NearTracker, nearOptions, parseBluez, parseScanLine, RANGE_DBM, SCANNER_SILENT_MS, type ScanLine } from './proximity'

const OS: Os = process.platform === 'darwin' ? 'darwin' : process.platform === 'win32' ? 'win32' : 'linux'

/** How the remote runs here. macOS asks for Accessibility to press keys. */
export function remoteContext(enabled: boolean): RemoteContext {
  return {
    os: OS,
    enabled,
    trusted: (prompt) => OS !== 'darwin' || systemPreferences.isTrustedAccessibilityClient(prompt),
  }
}

/** While the scanner runs: the walk-away lock and what Settings shows follow the beacon this closely. */
const TICK_MS = 2000
/** With no scanner wanted, only keys and the hello's features are kept up; [Nearby.poke] brings a tick sooner. */
const IDLE_TICK_MS = 15_000
const KICK_EVERY_MS = 10_000
const BLUEZ_POLL_MS = 3000

/** macOS: CoreBluetooth from JavaScript for Automation. Prints the lines parseScanLine reads. */
const MAC_SCANNER = `
ObjC.import('Foundation')
ObjC.import('CoreBluetooth')
var out = $.NSFileHandle.fileHandleWithStandardOutput
function say(text) { out.writeData($(text + '\\n').dataUsingEncoding($.NSUTF8StringEncoding)) }
var B64 = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/'
function hex(data) {
  var text = data.base64EncodedStringWithOptions(0).js, bits = 0, value = 0, result = ''
  for (var i = 0; i < text.length; i++) {
    var c = B64.indexOf(text[i])
    if (c < 0) continue
    value = ((value << 6) | c) & 0xffffff
    bits += 6
    if (bits >= 8) {
      bits -= 8
      var b = (value >> bits) & 0xff
      result += (b < 16 ? '0' : '') + b.toString(16)
    }
  }
  return result
}
ObjC.registerSubclass({
  name: 'CalmNearbyScanner',
  superclass: 'NSObject',
  protocols: ['CBCentralManagerDelegate'],
  methods: {
    'centralManagerDidUpdateState:': {
      types: ['void', ['id']],
      implementation: function (central) {
        var state = central.state
        if (state === 5) {
          central.scanForPeripheralsWithServicesOptions($(), $({ kCBScanOptionAllowDuplicates: true }))
          say('READY')
        } else if (state === 4) say('OFF bluetooth')
        else if (state === 3) say('OFF unauthorized')
        else if (state === 2) say('OFF unsupported')
      }
    },
    'centralManager:didDiscoverPeripheral:advertisementData:RSSI:': {
      types: ['void', ['id', 'id', 'id', 'id']],
      implementation: function (central, peripheral, advertisement, rssi) {
        var data = advertisement.objectForKey('kCBAdvDataManufacturerData')
        if (!data || data.isNil() || data.length < 2 || data.length > 31) return
        var text = hex(data)
        say('ADV ' + text.slice(2, 4) + text.slice(0, 2) + ' ' + text.slice(4) + ' ' + rssi.intValue)
      }
    }
  }
})
var delegate = $.CalmNearbyScanner.alloc.init
var manager = $.CBCentralManager.alloc.initWithDelegateQueue(delegate, $())
while (true) {
  $.NSRunLoop.currentRunLoop.runUntilDate($.NSDate.dateWithTimeIntervalSinceNow(5))
  say('TICK')
}
`

/** Windows: the WinRT advertisement watcher, passive, from Windows PowerShell. */
const WINDOWS_SCANNER = `
try {
  Add-Type -AssemblyName System.Runtime.WindowsRuntime
  $null = [Windows.Devices.Bluetooth.Advertisement.BluetoothLEAdvertisementWatcher, Windows.Devices.Bluetooth, ContentType = WindowsRuntime]
  $null = [Windows.Storage.Streams.DataReader, Windows.Storage.Streams, ContentType = WindowsRuntime]
  $watcher = New-Object Windows.Devices.Bluetooth.Advertisement.BluetoothLEAdvertisementWatcher
  $watcher.ScanningMode = [Windows.Devices.Bluetooth.Advertisement.BluetoothLEScanningMode]::Passive
  $null = Register-ObjectEvent -InputObject $watcher -EventName Received -SourceIdentifier calmnear
  $watcher.Start()
} catch {
  [Console]::Out.WriteLine('OFF unsupported')
  exit 0
}
[Console]::Out.WriteLine('READY')
$clock = [Diagnostics.Stopwatch]::StartNew()
while ($true) {
  $got = Wait-Event -SourceIdentifier calmnear -Timeout 5
  if ($got) {
    $info = $got.SourceEventArgs
    foreach ($maker in $info.Advertisement.ManufacturerData) {
      if ($maker.CompanyId -eq 65535 -and $maker.Data.Length -le 27) {
        $bytes = New-Object byte[] ($maker.Data.Length)
        [Windows.Storage.Streams.DataReader]::FromBuffer($maker.Data).ReadBytes($bytes)
        [Console]::Out.WriteLine('ADV ffff ' + (($bytes | ForEach-Object { $_.ToString('x2') }) -join '') + ' ' + $info.RawSignalStrengthInDBm)
      }
    }
    Remove-Event -EventIdentifier $got.EventIdentifier
  }
  if ($watcher.Status -eq [Windows.Devices.Bluetooth.Advertisement.BluetoothLEAdvertisementWatcherStatus]::Aborted) {
    [Console]::Out.WriteLine('OFF bluetooth')
    exit 0
  }
  if ($clock.ElapsedMilliseconds -ge 5000) {
    [Console]::Out.WriteLine('TICK')
    $clock.Restart()
  }
}
`

/** Linux: bluetoothctl keeps an LE discovery open while its stdin stays open. */
const BLUETOOTHCTL_SCAN = ['menu scan', 'transport le', 'duplicate-data on', 'back', 'scan on'].join('\n') + '\n'

interface KeysFile {
  /** Phone id -> beacon key, encrypted by safeStorage, base64. */
  keys: Record<string, string>
  /** Phone id -> how far its clock is ahead of ours, ms. */
  offsets?: Record<string, number>
}

const OFF_WORDS: Record<string, string> = {
  bluetooth: 'Bluetooth is off on this computer',
  unauthorized: 'Allow CalmOS to use Bluetooth in System Settings > Privacy & Security > Bluetooth',
  unsupported: 'This computer cannot listen for Bluetooth beacons',
}

export class Nearby {
  private readonly keys = new Map<string, BeaconKey>()
  private readonly trackers = new Map<string, NearTracker>()
  private readonly lastKick = new Map<string, number>()
  /** Sessions already asked for their phone's key. */
  private readonly asked = new WeakSet<object>()
  private child: ChildProcess | null = null
  private bluezTimer: ReturnType<typeof setInterval> | null = null
  private restartTimer: ReturnType<typeof setTimeout> | null = null
  private restartMs = 5000
  private scanning = false
  private lastHeard = 0
  private listeningSince: number | null = null
  private offReason: string | null = null
  private timer: ReturnType<typeof setTimeout> | null = null
  private base: (() => readonly Feature[]) | null = null
  private lastFeatures = ''
  private lastStatus = ''
  private locking = false

  private readonly os = OS

  constructor(
    private readonly settings: () => Settings,
    private readonly links: () => Iterable<PhoneLink>,
    private readonly hooks: {
      lock(): Promise<boolean>
      changed(): void
      /** Something else needs the scanner (Unlock with phone, main/unlock.ts). */
      wantsScanner?(): boolean
    },
  ) {}

  /** When each phone's beacon was last heard Close by, whatever distance the lock uses. */
  private readonly closeHeard = new Map<string, number>()

  /** When [phoneId]'s beacon was last heard Close by (RANGE_DBM.close); null when not since it was keyed. */
  closeAt(phoneId: string): number | null {
    return this.closeHeard.get(phoneId) ?? null
  }

  /** Whether this computer can listen for beacons at all. */
  get supported(): boolean {
    if (this.os === 'darwin' || this.os === 'win32') return true
    return systemTools.has('bluetoothctl') && systemTools.has('busctl')
  }

  /** This computer's hello: `remote` only while its switch is on, `proximity` only where it can listen. */
  features(base: readonly Feature[]): readonly Feature[] {
    const remote = this.settings()?.phoneRemote !== false
    return base.filter((f) => (f !== 'remote' || remote) && (f !== 'proximity' || this.supported))
  }

  start(base: () => readonly Feature[]) {
    this.loadKeys()
    this.lastFeatures = this.features(base()).join(',')
    this.base = base
    this.later(TICK_MS)
    powerMonitor.on('lock-screen', () => this.disarmAll())
    powerMonitor.on('suspend', () => {
      this.disarmAll()
      this.listeningSince = null
    })
    powerMonitor.on('resume', () => (this.listeningSince = null))
    app.on('will-quit', () => this.stop())
  }

  stop() {
    if (this.timer) clearTimeout(this.timer)
    this.timer = null
    this.base = null
    this.stopScanner()
  }

  /** Something Nearby follows changed (a phone connected or left, a setting): tick now rather than at the next slow tick. */
  poke() {
    if (this.base) this.later(0)
  }

  private later(ms: number) {
    if (this.timer) clearTimeout(this.timer)
    this.timer = setTimeout(() => {
      this.timer = null
      const base = this.base
      if (!base) return
      const fast = this.tick(base)
      if (!this.timer && this.base) this.later(fast ? TICK_MS : IDLE_TICK_MS)
    }, ms)
  }

  /** The phone made a new key (`proximity.changed`): ask for it again. */
  keyChanged(link: PhoneLink) {
    if (link.peer) this.asked.delete(link.peer)
  }

  status(): NearbyStatus {
    const now = Date.now()
    const options = this.options()
    const keyed = [...this.links()].filter((l) => this.keys.has(l.phone.id))
    const near = keyed.find((l) => this.trackers.get(l.phone.id)?.isNear(now, options))
    if (!this.supported) return { state: 'unsupported', reason: 'Nearby is not available on this computer', near: false }
    if (!keyed.length) return { state: 'phone_off', near: false }
    if (this.offReason) return { state: 'blocked', reason: OFF_WORDS[this.offReason] ?? OFF_WORDS.bluetooth, near: false }
    return { state: 'listening', near: !!near, phoneName: (near ?? keyed[0]).phone.name }
  }

  private options() {
    const settings = this.settings()
    return nearOptions(settings?.nearbyGraceS ?? 30, settings?.nearbyRange ?? 'room')
  }

  /** One look at keys, features, the scanner and the lock; true while the scanner is wanted, so the next comes soon. */
  private tick(base: () => readonly Feature[]): boolean {
    const now = Date.now()
    const all = [...this.links()]
    // Hello again when what this computer offers changed (a switch here).
    const features = this.features(base()).join(',')
    if (features !== this.lastFeatures) {
      this.lastFeatures = features
      for (const link of all) link.sayHello()
    }
    for (const id of [...this.keys.keys()]) if (!all.some((l) => l.phone.id === id)) this.forget(id)
    for (const link of all) this.syncKey(link)
    if (now - this.lastHeard > SCANNER_SILENT_MS) this.listeningSince = null

    const others = !!this.hooks.wantsScanner?.() || all.some((l) => !l.peer && this.keys.has(l.phone.id))
    const wanted = this.supported && this.keys.size > 0 && (this.settings()?.nearbyLock || others)
    if (wanted && !this.child && !this.restartTimer) this.startScanner()
    if (!wanted && (this.child || this.restartTimer)) this.stopScanner()
    if (wanted) this.maybeLock(now, all)

    const status = JSON.stringify(this.status())
    if (status !== this.lastStatus) {
      this.lastStatus = status
      this.hooks.changed()
    }
    return wanted || !!this.child || !!this.restartTimer
  }

  /** Fetches the key while the phone's hello lists proximity; forgets it once a hello does not. */
  private syncKey(link: PhoneLink) {
    const peer = link.peer
    const features = link.live.features
    if (!peer || !features.length) return
    if (!features.includes('proximity')) {
      this.asked.delete(peer)
      if (this.keys.has(link.phone.id)) this.forget(link.phone.id)
      return
    }
    if (this.asked.has(peer)) return
    this.asked.add(peer)
    const sentAt = Date.now()
    void peer
      .request('proximity.key', {}, { timeoutMs: 10_000 })
      .then((reply) => {
        const key = typeof reply.key === 'string' ? Buffer.from(reply.key, 'base64') : null
        if (!key || key.length !== 32) return
        this.keys.set(link.phone.id, new BeaconKey(key, clockOffset(reply.now, sentAt, Date.now())))
        this.saveKeys()
        this.hooks.changed()
      })
      .catch(() => this.asked.delete(peer))
  }

  private forget(id: string) {
    this.keys.delete(id)
    this.closeHeard.delete(id)
    this.trackers.delete(id)
    this.lastKick.delete(id)
    this.saveKeys()
  }

  private disarmAll() {
    for (const tracker of this.trackers.values()) tracker.disarm()
  }

  private maybeLock(now: number, all: PhoneLink[]) {
    const settings = this.settings()
    if (!settings?.nearbyLock || this.locking) return
    const options = this.options()
    const keyed = all.filter((l) => this.keys.has(l.phone.id))
    if (keyed.some((l) => this.trackers.get(l.phone.id)?.isNear(now, options))) return
    const idleMs = powerMonitor.getSystemIdleTime() * 1000
    const due = keyed.find((l) => {
      const phoneOff = !!l.peer && l.live.features.length > 0 && !l.live.features.includes('proximity')
      return this.trackers.get(l.phone.id)?.shouldLock(now, options, { enabled: true, listeningSince: this.listeningSince, idleMs, phoneOff })
    })
    if (!due) return
    this.disarmAll()
    this.locking = true
    void this.hooks.lock().finally(() => (this.locking = false))
  }

  // ---- scanner -----------------------------------------------------------

  private onLine(line: ScanLine) {
    const now = Date.now()
    if (line.kind === 'off') {
      this.scanning = false
      this.offReason = line.reason
      this.listeningSince = null
      return
    }
    if (line.kind === 'ready') {
      this.scanning = true
      this.offReason = null
      this.restartMs = 5000
    }
    if (!this.scanning) return
    this.lastHeard = now
    if (this.listeningSince === null) this.listeningSince = now
    if (line.kind !== 'adv') return
    const options = this.options()
    for (const [id, key] of this.keys) {
      if (!key.accept(line.payload, now)) continue
      if (RANGE_DBM.close !== null && line.rssi >= RANGE_DBM.close) this.closeHeard.set(id, now)
      let tracker = this.trackers.get(id)
      if (!tracker) this.trackers.set(id, (tracker = new NearTracker()))
      const arrived = tracker.reading(now, line.rssi, options)
      const link = [...this.links()].find((l) => l.phone.id === id)
      if (arrived && link && !link.peer && now - (this.lastKick.get(id) ?? 0) > KICK_EVERY_MS) {
        this.lastKick.set(id, now)
        link.kick()
      }
    }
  }

  private startScanner() {
    this.restartTimer = null
    this.scanning = false
    let child: ChildProcess
    if (this.os === 'darwin') {
      child = spawn('osascript', ['-l', 'JavaScript', '-e', MAC_SCANNER], { stdio: ['ignore', 'pipe', 'ignore'] })
    } else if (this.os === 'win32') {
      child = spawn('powershell.exe', powershellArgs(WINDOWS_SCANNER), { stdio: ['ignore', 'pipe', 'ignore'], windowsHide: true })
    } else {
      child = spawn('bluetoothctl', [], { stdio: ['pipe', 'ignore', 'ignore'] })
      child.stdin?.on('error', () => {})
      child.stdin?.write(BLUETOOTHCTL_SCAN)
      this.pollBluez()
      this.bluezTimer = setInterval(() => this.pollBluez(), BLUEZ_POLL_MS)
    }
    this.child = child
    let buffer = ''
    child.stdout?.setEncoding('utf8')
    child.stdout?.on('data', (text: string) => {
      buffer += text
      let at: number
      while ((at = buffer.indexOf('\n')) >= 0) {
        const line = parseScanLine(buffer.slice(0, at))
        buffer = buffer.slice(at + 1)
        if (line) this.onLine(line)
      }
      if (buffer.length > 64 * 1024) buffer = ''
    })
    const ended = () => {
      if (this.child !== child) return
      this.child = null
      this.clearBluez()
      this.scanning = false
      this.listeningSince = null
      // Try again later; the next tick stops for good if it is no longer wanted.
      this.restartTimer = setTimeout(() => this.startScanner(), this.restartMs)
      this.restartMs = Math.min(this.restartMs * 2, 5 * 60_000)
    }
    child.on('exit', ended)
    child.on('error', ended)
  }

  private pollBluez() {
    execFile(
      'busctl',
      ['--system', '--json=short', 'call', 'org.bluez', '/', 'org.freedesktop.DBus.ObjectManager', 'GetManagedObjects'],
      { timeout: 2500, maxBuffer: 8 * 1024 * 1024 },
      (error, stdout) => {
        if (error || !this.child) return
        const { powered, adverts } = parseBluez(String(stdout))
        if (!powered) return this.onLine({ kind: 'off', reason: 'bluetooth' })
        if (!this.scanning) this.onLine({ kind: 'ready' })
        this.onLine({ kind: 'tick' })
        for (const advert of adverts) this.onLine({ kind: 'adv', ...advert })
      },
    )
  }

  private clearBluez() {
    if (this.bluezTimer) clearInterval(this.bluezTimer)
    this.bluezTimer = null
  }

  private stopScanner() {
    if (this.restartTimer) clearTimeout(this.restartTimer)
    this.restartTimer = null
    this.clearBluez()
    const child = this.child
    this.child = null
    child?.kill()
    this.scanning = false
    this.listeningSince = null
    this.offReason = null
    this.restartMs = 5000
  }

  // ---- keys --------------------------------------------------------------

  private loadKeys() {
    if (!safeStorage.isEncryptionAvailable()) return
    const file = readJson<KeysFile>('nearby.json', { keys: {} })
    for (const [id, sealed] of Object.entries(file.keys ?? {})) {
      try {
        const key = Buffer.from(safeStorage.decryptString(Buffer.from(sealed, 'base64')), 'base64')
        const offset = file.offsets?.[id]
        if (key.length === 32) this.keys.set(id, new BeaconKey(key, typeof offset === 'number' && Number.isFinite(offset) ? offset : 0))
      } catch {
        // A key from another keychain: the phone gives it again on its next hello.
      }
    }
  }

  /** Kept only where safeStorage can encrypt it; otherwise only for this run. */
  private saveKeys() {
    if (!safeStorage.isEncryptionAvailable()) return
    const keys: Record<string, string> = {}
    const offsets: Record<string, number> = {}
    for (const [id, beacon] of this.keys) {
      keys[id] = safeStorage.encryptString(beacon.key.toString('base64')).toString('base64')
      offsets[id] = beacon.offsetMs
    }
    writeJson('nearby.json', { keys, offsets } satisfies KeysFile)
  }
}
