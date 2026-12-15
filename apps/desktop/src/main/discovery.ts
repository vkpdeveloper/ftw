import { Bonjour, type Browser, type Service } from 'bonjour-service'
import { execFile } from 'node:child_process'
import { existsSync } from 'node:fs'
import { networkInterfaces } from 'node:os'
import type { Candidate, PathKind } from '../shared/bridge'
import { peekPhone, sweepLan, sweepTargets } from './sweep'
import { askStatus, findApis, type LocalApi } from './tsapi'
import { isUsbHost, UsbRoutes, type UsbPhone } from './usb'
import { RELAY_HOST } from '../core/relay'
import { fingerprint } from '../core/noise'

export const PHONE_PORT = 47811

export function pathOf(host: string): PathKind {
  if (isUsbHost(host)) return 'usb'
  if (host === RELAY_HOST) return 'relay'
  const v4 = host.match(/^(\d+)\.(\d+)\./)
  if (v4 && Number(v4[1]) === 100 && Number(v4[2]) >= 64 && Number(v4[2]) <= 127) return 'tailscale'
  if (host.toLowerCase().startsWith('fd7a:115c:a1e0:')) return 'tailscale'
  return 'lan'
}

/** Key prefix for a phone the person typed in, when discovery does not see it. */
export const ADDRESS_KEY = 'addr:'

/**
 * A typed address ("192.168.1.20", "pixel.tail1234.ts.net:47811", "[fd7a::1]")
 * as a pairing target, or null when it is not one.
 */
export function addressTarget(text: string): { host: string; port: number } | null {
  const input = text.trim()
  const v6 = /^\[([0-9a-fA-F:.]+)\](?::(\d+))?$/.exec(input)
  const plain = /^([A-Za-z0-9.-]+)(?::(\d+))?$/.exec(input)
  const match = v6 ?? plain
  if (!match) return null
  const host = match[1]
  const port = match[2] ? Number(match[2]) : PHONE_PORT
  if (!v6 && (host.startsWith('.') || host.endsWith('.') || host.startsWith('-') || !/[A-Za-z0-9]/.test(host))) return null
  if (!v6 && /^[\d.]+$/.test(host) && !/^(\d{1,3})(\.\d{1,3}){3}$/.test(host)) return null
  if (port < 1 || port > 65535) return null
  return { host, port }
}

export interface TailscalePeer {
  name: string
  dnsName: string
  ip: string
  /** The phone's key fingerprint, once a peek at its handshake read it; how one phone is told apart from another. */
  fingerprint?: string
  /**
   * Where Tailscale reaches the phone directly (`CurAddr`, an address and
   * port), when it does; absent while it goes through a relay or is idle.
   */
  curAddr?: string
  /** The relay Tailscale would go through (`Relay`, a DERP region, or `PeerRelay`), when it says. */
  relay?: string
  /** Tailscale said this peer is not active, so an empty [curAddr] says nothing about the route. */
  idle?: boolean
}

/**
 * Whether Tailscale reaches [peer] through a relay (a DERP server or a peer
 * relay) rather than directly: it names a relay and no direct address, while
 * the peer is active. Tailscale always names its home DERP region, so a
 * relay alone is not enough.
 */
export const isRelayed = (peer: TailscalePeer | undefined): boolean => !!peer && !peer.idle && !peer.curAddr && !!peer.relay

/** The address part of a `CurAddr` ("192.168.1.20:41641", "[fd00::2]:41641"), or null. */
export function addressOf(curAddr: string | undefined): string | null {
  if (!curAddr) return null
  const v6 = /^\[([^\]]+)\](?::\d+)?$/.exec(curAddr)
  if (v6) return v6[1]
  const v4 = /^(\d{1,3}(?:\.\d{1,3}){3})(?::\d+)?$/.exec(curAddr)
  return v4 ? v4[1] : null
}

const ipv4 = (address: string): number | null => {
  const parts = /^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/.exec(address)
  if (!parts) return null
  const bytes = parts.slice(1).map(Number)
  if (bytes.some((b) => b > 255)) return null
  return ((bytes[0] << 24) | (bytes[1] << 16) | (bytes[2] << 8) | bytes[3]) >>> 0
}

/** A private IPv4 address (10/8, 172.16/12, 192.168/16). */
export function isPrivateV4(address: string): boolean {
  const n = ipv4(address)
  if (n === null) return false
  return n >>> 24 === 10 || n >>> 20 === (172 << 4) + 1 || n >>> 16 === (192 << 8) + 168
}

/** Whether IPv4 [address] is inside one of [cidrs] ("192.168.1.5/24", as `os.networkInterfaces()` gives them). */
export function inSubnets(address: string, cidrs: string[]): boolean {
  const n = ipv4(address)
  if (n === null) return false
  return cidrs.some((cidr) => {
    const [base, bits] = cidr.split('/')
    const b = ipv4(base)
    const len = Number(bits)
    if (b === null || !Number.isInteger(len) || len < 8 || len > 32) return false
    const mask = len === 32 ? 0xffffffff : (~0 << (32 - len)) >>> 0
    return ((n & mask) >>> 0) === ((b & mask) >>> 0)
  })
}

/**
 * The same-Wi-Fi address Tailscale found for [peer]: its direct address when
 * that is private and on one of this computer's subnets ([cidrs]), else null.
 * The app listens there too, so it is one more address to dial, and the
 * handshake checks the phone's key, so mDNS being blocked no longer hides it.
 */
export function lanAddressOf(peer: TailscalePeer, cidrs: string[]): string | null {
  const address = addressOf(peer.curAddr)
  return address && isPrivateV4(address) && inSubnets(address, cidrs) ? address : null
}

/** The first 64 bits of IPv6 [address] as four lower-case groups ("2401:4900:1c2a:7f10"), or null for none or a malformed one. */
export function v6Prefix64(address: string): string | null {
  const plain = address.split('%')[0].toLowerCase()
  if (!plain.includes(':') || !/^[0-9a-f:.]+$/.test(plain)) return null
  const halves = plain.split('::')
  if (halves.length > 2) return null
  const groups = (part: string) => (part ? part.split(':') : [])
  const head = groups(halves[0])
  const tail = halves.length === 2 ? groups(halves[1]) : []
  // An embedded IPv4 tail takes two groups.
  const width = (list: string[]) => list.reduce((n, g) => n + (g.includes('.') ? 2 : 1), 0)
  const missing = 8 - width(head) - width(tail)
  if (halves.length === 1 ? missing !== 0 : missing < 1) return null
  const all = [...head, ...Array(halves.length === 2 ? missing : 0).fill('0'), ...tail]
  const first = all.slice(0, 4)
  if (first.some((g) => !/^[0-9a-f]{1,4}$/.test(g))) return null
  return first.map((g) => parseInt(g, 16).toString(16)).join(':')
}

/** A global IPv6 address: not link-local, loopback, unique local or Tailscale's own range. */
const isGlobalV6 = (address: string) => {
  const a = address.toLowerCase()
  return a.includes(':') && !a.startsWith('fe80') && a !== '::1' && !a.startsWith('fc') && !a.startsWith('fd')
}

/** This computer's own global IPv6 networks, as /64 prefixes ([v6Prefix64]). */
export function localV6Prefixes(): string[] {
  const prefixes = Object.values(networkInterfaces())
    .flat()
    .filter((i) => i && !i.internal && i.family === 'IPv6' && isGlobalV6(i.address))
    .map((i) => v6Prefix64(i!.address))
    .filter((p): p is string => !!p)
  return [...new Set(prefixes)]
}

/**
 * Where Tailscale reaches [peer], for the delay panel and the move to the
 * same Wi-Fi: `lan`, directly at an address on this computer's own network
 * (a private IPv4 on one of [cidrs], or an IPv6 address in one of [v6] /64s);
 * `private`, directly at a private IPv4 address on another network;
 * `internet`, directly at a public address (the phone is on another network
 * or on mobile data); `relay`, through a relay; `unknown` when Tailscale
 * does not say (not read, idle, or no direct address).
 */
export type TailnetVia = 'lan' | 'private' | 'internet' | 'relay' | 'unknown'

export function tailnetVia(peer: TailscalePeer | undefined, cidrs: string[], v6: string[] = []): TailnetVia {
  if (!peer) return 'unknown'
  if (isRelayed(peer)) return 'relay'
  const address = addressOf(peer.curAddr)
  if (!address) return 'unknown'
  if (address.includes(':')) {
    const prefix = v6Prefix64(address)
    return prefix && isGlobalV6(address) && v6.includes(prefix) ? 'lan' : 'internet'
  }
  if (!isPrivateV4(address)) return 'internet'
  return inSubnets(address, cidrs) ? 'lan' : 'private'
}

/**
 * Every address Tailscale says [peer] is directly reachable at on this
 * computer's own network ([tailnetVia] `lan`): its private IPv4, or its IPv6
 * address in one of this computer's /64s. Tailscale often prefers IPv6 on a
 * home network that has it, so the IPv4 check alone ([lanAddressOf]) misses
 * a phone on the same Wi-Fi there.
 */
export function lanAddressesOf(peer: TailscalePeer, cidrs: string[], v6: string[] = []): string[] {
  const v4 = lanAddressOf(peer, cidrs)
  if (v4) return [v4]
  const address = addressOf(peer.curAddr)
  return address && address.includes(':') && tailnetVia(peer, cidrs, v6) === 'lan' ? [address] : []
}

/** This computer's own IPv4 subnets, as "address/bits". */
export function localSubnets(): string[] {
  return Object.values(networkInterfaces())
    .flat()
    .filter((i) => i && !i.internal && i.family === 'IPv4' && !!i.cidr)
    .map((i) => i!.cidr!)
}

export const sameTailnetName = (a: string | undefined, b: string | undefined) =>
  !!a && !!b && a.replace(/\.$/, '').toLowerCase() === b.replace(/\.$/, '').toLowerCase()

/** Faster routes first: the USB cable, then the same Wi-Fi, then Tailscale. */
export const routeRank = (host: string): number => ({ usb: 0, lan: 1, tailscale: 2, relay: 3 })[pathOf(host)]

/**
 * The addresses to dial for one paired phone, USB cable first, then the same
 * Wi-Fi. [usb] is this phone's forwarded USB address, when it is plugged in. [lan] is what
 * mDNS sees for its fingerprint, [known] every address that worked before.
 * On the tailnet, the phone's own Tailscale name wins. A phone paired on the
 * same Wi-Fi (QR pairing nearly always is) has no Tailscale name yet, so then
 * every online Android peer no other paired phone claims is tried too: the
 * handshake checks the phone's key, so another device just fails and the
 * right one is learned ([tailnetNameOf]) for next time.
 */
export function dialHosts(
  phone: { id?: string; addresses: string[]; tailscaleName?: string },
  lan: string[],
  tailnet: TailscalePeer[],
  claimedByOthers: Set<string>,
  usb: string[] = [],
  subnets: string[] = [],
  v6: string[] = [],
): string[] {
  const own = tailnet.filter(
    (p) => sameTailnetName(p.dnsName, phone.tailscaleName) || (!!phone.id && p.fingerprint === phone.id),
  )
  const claimed = [...claimedByOthers]
  const tail = own.length
    ? own.map((p) => p.ip)
    : tailnet.filter((p) => !claimed.some((name) => sameTailnetName(name, p.dnsName))).map((p) => p.ip)
  // Tailscale reaches this phone directly on this computer's own Wi-Fi: dial it there too, even when mDNS is blocked.
  const near = own.flatMap((p) => lanAddressesOf(p, subnets, v6))
  // A saved USB address is an old forward: only the one plugged in now is dialed.
  const all = [...usb, ...lan, ...near, ...phone.addresses.filter((a) => !isUsbHost(a)), ...tail]
  // The cable first, then the same Wi-Fi: both are faster than Tailscale and need nothing else up.
  return [...new Set(all)].sort((a, b) => routeRank(a) - routeRank(b))
}

/** The Tailscale name of the tailnet peer at [host], if it is one. */
export function tailnetNameOf(host: string, tailnet: TailscalePeer[]): string | undefined {
  // A typed name like pixel.tailnet.ts.net counts as much as its address.
  return tailnet.find((p) => p.ip.toLowerCase() === host.toLowerCase() || sameTailnetName(p.dnsName, host))?.dnsName
}

/**
 * Pairing again with a phone the computer already knew (same key) keeps the
 * addresses and Tailscale name it had, so re-pairing on the same Wi-Fi does
 * not drop the way back over Tailscale.
 */
export function keepKnownRoutes<T extends { publicKey: string; addresses: string[]; tailscaleName?: string }>(
  fresh: T,
  before: T | undefined,
): T {
  if (!before || before.publicKey !== fresh.publicKey) return fresh
  return {
    ...fresh,
    addresses: [...new Set([...fresh.addresses, ...before.addresses])].slice(0, 6),
    tailscaleName: fresh.tailscaleName ?? before.tailscaleName,
  }
}

/**
 * Where the Tailscale CLI may live, tried in order until one answers. An app
 * opened from Finder, the Dock, at login or from the Start menu does not get
 * the shell's PATH, so the usual install spots are listed by full path.
 */
export function tailscaleCommands(platform: NodeJS.Platform = process.platform): string[] {
  if (platform === 'darwin') {
    return [
      // Mac App Store and standalone app: the app binary is the CLI.
      '/Applications/Tailscale.app/Contents/MacOS/Tailscale',
      // Standalone app's CLI integration, Homebrew on Intel and Apple silicon.
      '/usr/local/bin/tailscale',
      '/opt/homebrew/bin/tailscale',
      'tailscale',
    ]
  }
  if (platform === 'win32') {
    const programFiles = process.env.ProgramFiles ?? 'C:\\Program Files'
    return [`${programFiles}\\Tailscale\\tailscale.exe`, 'tailscale']
  }
  return ['/usr/bin/tailscale', '/usr/local/bin/tailscale', '/snap/bin/tailscale', 'tailscale']
}

/** Online Android peers in `tailscale status --json` output, or [] when it is not that. */
export function androidPeers(json: string): TailscalePeer[] {
  try {
    const status = JSON.parse(json) as {
      Peer?: Record<string, { HostName: string; DNSName: string; OS: string; Online: boolean; TailscaleIPs?: string[] } & Record<string, unknown>>
    }
    const text = (value: unknown) => (typeof value === 'string' && value.trim() ? value.trim() : undefined)
    return Object.values(status.Peer ?? {})
      .filter((p) => p.OS === 'android' && p.Online && p.TailscaleIPs?.length)
      .map((p) => {
        const peer: TailscalePeer = { name: p.HostName, dnsName: p.DNSName.replace(/\.$/, ''), ip: p.TailscaleIPs![0] }
        // Not every Tailscale version has these: only what is there, and of the right kind, is kept.
        const curAddr = text(p.CurAddr)
        const relay = text(p.Relay) ?? text(p.PeerRelay)
        if (curAddr) peer.curAddr = curAddr
        if (relay) peer.relay = relay
        if (p.Active === false) peer.idle = true
        return peer
      })
  } catch {
    return []
  }
}

function runStatus(bin: string): Promise<string | null> {
  return new Promise((resolve) => {
    // The Mac app binary runs as the CLI only when it sees a shell (SHLVL, TERM, ...). Started
    // from CalmOS opened from Finder, the Dock or at login, it opened the Tailscale app instead
    // and printed nothing, so no phone on the tailnet was ever found. TAILSCALE_BE_CLI forces
    // CLI mode (Tailscale's own documented switch); other platforms ignore it.
    const env = { ...process.env, TAILSCALE_BE_CLI: '1' }
    execFile(bin, ['status', '--json'], { timeout: 5000, maxBuffer: 4 * 1024 * 1024, env, windowsHide: true }, (_error, stdout) => {
      // `status` can exit non-zero (for example with a version warning) yet still print the JSON.
      const out = String(stdout ?? '')
      resolve(isStatusJson(out) ? out : null)
    })
  })
}

/** Whether [text] is `tailscale status --json` output. */
export function isStatusJson(text: string): boolean {
  try {
    const value = JSON.parse(text) as unknown
    return typeof value === 'object' && value !== null && ('BackendState' in value || 'Peer' in value || 'Self' in value)
  } catch {
    return false
  }
}

/** The command that answered last time, tried first. */
let workingCommand: string | null = null
/** The LocalAPI endpoint that answered last time; null while none has. */
let workingApi: LocalApi | null = null
let apiLookedAt = -Infinity
/** With no LocalAPI answering, it is looked for again this often (the App Store app's needs an lsof), and on a change of network. */
export const API_LOOK_EVERY_MS = 5 * 60_000

/** Whether Tailscale answered here the last time the tailnet was read. */
export const tailscaleHere = (): boolean => workingApi !== null || workingCommand !== null

/** Whether the tailnet is read through tailscaled's LocalAPI, which costs no process, so it can be read often. */
export const tailscaleApiHere = (): boolean => workingApi !== null

async function statusJson(fresh: boolean): Promise<string | null> {
  if (workingApi) {
    const out = await askStatus(workingApi)
    if (out !== null && isStatusJson(out)) return out
    workingApi = null
    fresh = true
  }
  const now = Date.now()
  if (fresh || now - apiLookedAt >= API_LOOK_EVERY_MS) {
    apiLookedAt = now
    for (const api of await findApis().catch(() => [])) {
      const out = await askStatus(api)
      if (out !== null && isStatusJson(out)) {
        workingApi = api
        return out
      }
    }
  }
  const commands = tailscaleCommands().filter((p) => (!p.includes('/') && !p.includes('\\')) || existsSync(p))
  const order = workingCommand ? [workingCommand, ...commands.filter((c) => c !== workingCommand)] : commands
  for (const bin of order) {
    const out = await runStatus(bin)
    if (out !== null) {
      workingCommand = bin
      return out
    }
  }
  workingCommand = null
  return null
}

/**
 * Online Android peers on the tailnet, or [] when Tailscale is not here:
 * from tailscaled's LocalAPI where it answers, else from the CLI. [fresh]
 * looks for the LocalAPI again now (the network changed).
 */
export async function tailscalePeers(fresh = false): Promise<TailscalePeer[]> {
  const out = await statusJson(fresh)
  return out === null ? [] : androidPeers(out)
}

export interface LanPhone {
  name: string
  fingerprint?: string
  addresses: string[]
  port: number
}

function pickAddresses(service: Service): string[] {
  const all = service.addresses ?? []
  const v4 = all.filter((a) => /^\d+\.\d+\.\d+\.\d+$/.test(a))
  return v4.length ? v4 : all.filter((a) => !a.startsWith('fe80'))
}

function txtString(service: Service, key: string): string | undefined {
  const txt = service.txt as Record<string, unknown> | undefined
  const value = txt?.[key]
  if (typeof value === 'string') return value
  if (value instanceof Uint8Array) return Buffer.from(value).toString('utf8')
  return undefined
}

/**
 * Watches the local network for `_calmos._tcp` and the tailnet for Android
 * peers. [onChange] fires whenever the combined list changes.
 */
/**
 * Development only: `CALMOS_EXTRA_PHONES="Fake Pixel@127.0.0.1:47811"` lists
 * phones that mDNS cannot see, such as the fake phone on a host that blocks
 * multicast. Comma separated.
 */
function extraPhones(): LanPhone[] {
  return (process.env.CALMOS_EXTRA_PHONES ?? '')
    .split(',')
    .map((entry) => /^(.+)@([^@:]+):(\d+)$/.exec(entry.trim()))
    .filter((m) => m !== null)
    .map(([, name, host, port]) => ({ name, fingerprint: undefined, addresses: [host], port: Number(port) }))
}

const PEEK_EVERY_MS = 2 * 60_000
/** How soon a tailnet phone that did not answer the key read is tried again. */
const PEEK_RETRY_MS = 10_000
/** How often the Wi-Fi is swept while every paired phone is connected over it. */
export const SETTLED_SWEEP_MS = 5 * 60_000
/** The first sweep after a start, wake or change of network comes this soon (mDNS answers first) ... */
export const SWEEP_START_MS = 5000
/** ... the next this long after it, each wait after that twice the one before ... */
export const SWEEP_FIRST_MS = 30_000
/** ... up to this. A phone that turns up meanwhile is found by mDNS, the tailnet, the cable, Nearby, or its own dials. */
export const SWEEP_MAX_MS = 15 * 60_000
/**
 * The pairing page asks for a fresh look every PAIRING_REFRESH_MS
 * (shared/pairing.ts); a sweep or tailnet read for it never comes sooner than
 * this after the last (a timer's jitter, two pages open).
 */
export const PAIRING_MIN_GAP_MS = 12_000
/** The tailnet through the LocalAPI, while some paired phone is away or on Tailscale. */
export const TAILNET_API_MS = 60_000
/** The tailnet otherwise: through the LocalAPI with every phone on the cable or Wi-Fi, or through the CLI. */
export const TAILNET_SLOW_MS = 5 * 60_000

/** The wait before the sweep after one that waited [previous]. */
export const nextSweepMs = (previous: number): number => Math.min(SWEEP_MAX_MS, Math.max(SWEEP_FIRST_MS, previous * 2))

/** Every paired phone is connected over the cable or the same Wi-Fi. */
const settledLinks = (links: LinkView[]) => links.length > 0 && links.every((l) => !!l.host && (pathOf(l.host) === 'lan' || pathOf(l.host) === 'usb'))

/**
 * How long until the tailnet is read again. Through the LocalAPI (no process),
 * every minute while it may tell of something: a phone that is away coming
 * online, or how a Tailscale session runs. The CLI starts a process each time,
 * so with it, and while every phone is on the cable or the same Wi-Fi, only
 * every few minutes; a change of network, a wake and the pairing page read it
 * sooner.
 */
export function tailnetEveryMs(state: { api: boolean; links: LinkView[] }): number {
  return state.api && !settledLinks(state.links) ? TAILNET_API_MS : TAILNET_SLOW_MS
}

/** A paired phone, and the address its session runs over while connected. */
export interface LinkView {
  id: string
  name: string
  host: string | null
}

/**
 * Whether the sweep timer ([nextSweepMs]) sweeps the Wi-Fi now. Only while mDNS sees no
 * phone or the sweep found one, as mDNS tracks phones by itself; and once
 * every paired phone is connected over Wi-Fi, only every few minutes. A
 * phone that drops or moves to Tailscale brings the next tick back.
 */
export function sweepDue(state: { mdns: number; swept: number; links: LinkView[]; lastSweepAt: number; now: number }): boolean {
  if (state.mdns > 0 && state.swept === 0) return false
  return !settledLinks(state.links) || state.now - state.lastSweepAt >= SETTLED_SWEEP_MS
}

/**
 * One entry per phone. A phone is known by its key, so the same phone seen on
 * the same Wi-Fi and on the tailnet is one candidate: it dials over Wi-Fi and
 * carries its Tailscale name, so pairing saves both routes. A tailnet peer is
 * listed only once its key was read, which also leaves out Android devices
 * on the tailnet that do not run the app. A phone on the USB cable is one
 * more route of the same entry, or its own entry when it is seen nowhere else;
 * it too is listed only once its key was read.
 */
export function mergeCandidates(
  lan: LanPhone[],
  tailnet: TailscalePeer[],
  pairedFingerprints: Set<string>,
  pairedTailnetNames: Set<string>,
  usb: UsbPhone[] = [],
): Candidate[] {
  const byKey = new Map<string, Candidate>()
  for (const p of lan) {
    const key = `lan:${p.fingerprint ?? p.addresses[0]}`
    if (byKey.has(key)) continue
    byKey.set(key, {
      key,
      name: p.name,
      host: p.addresses[0],
      port: p.port,
      path: pathOf(p.addresses[0]),
      routes: [pathOf(p.addresses[0])],
      fingerprint: p.fingerprint,
      paired: !!p.fingerprint && pairedFingerprints.has(p.fingerprint),
    })
  }
  for (const p of tailnet) {
    if (!p.fingerprint) continue
    const both = byKey.get(`lan:${p.fingerprint}`)
    if (both) {
      both.tailscaleName = p.dnsName
      both.tailscaleHost = p.ip
      if (!both.routes?.includes('tailscale')) both.routes = [...(both.routes ?? []), 'tailscale']
      continue
    }
    const key = `ts:${p.dnsName}`
    if ([...byKey.values()].some((c) => c.fingerprint === p.fingerprint)) continue
    byKey.set(key, {
      key,
      name: p.name,
      host: p.ip,
      port: PHONE_PORT,
      path: 'tailscale',
      routes: ['tailscale'],
      fingerprint: p.fingerprint,
      tailscaleName: p.dnsName,
      paired: pairedFingerprints.has(p.fingerprint) || pairedTailnetNames.has(p.dnsName),
    })
  }
  for (const p of usb) {
    if (!p.fingerprint) continue
    const same = [...byKey.values()].find((c) => c.fingerprint === p.fingerprint)
    if (same) {
      same.usbHost = p.host
      if (!same.routes?.includes('usb')) same.routes = [...(same.routes ?? []), 'usb']
      continue
    }
    byKey.set(`usb:${p.fingerprint}`, {
      key: `usb:${p.fingerprint}`,
      name: p.name,
      host: p.host,
      port: PHONE_PORT,
      path: 'usb',
      routes: ['usb'],
      fingerprint: p.fingerprint,
      usbHost: p.host,
      paired: pairedFingerprints.has(p.fingerprint),
    })
  }
  return [...byKey.values()]
}

/**
 * [candidates] with the phones on this computer's relay account: one already
 * found gets the relay as one more route (the same key is the same phone),
 * and one found nowhere else is its own entry. Either pairs over the relay.
 */
export function withAccountPhones(candidates: Candidate[], devices: readonly { key: string; name: string; role: string }[], pairedFingerprints: Set<string>): Candidate[] {
  const list = candidates.map((c) => ({ ...c }))
  for (const device of devices) {
    if (device.role !== 'phone') continue
    const id = fingerprint(Buffer.from(device.key, 'hex'))
    const same = list.find((c) => c.fingerprint === id)
    if (same) {
      same.relayKey = device.key
      if (!same.routes?.includes('relay')) same.routes = [...(same.routes ?? [same.path]), 'relay']
      continue
    }
    list.push({
      key: `relay:${id}`,
      name: device.name || 'Phone',
      host: RELAY_HOST,
      port: PHONE_PORT,
      path: 'relay',
      routes: ['relay'],
      fingerprint: id,
      relayKey: device.key,
      paired: pairedFingerprints.has(id),
    })
  }
  return list
}

export class Discovery {
  private bonjour: Bonjour | null = null
  private browser: Browser | null = null
  private tailnet: TailscalePeer[] = []
  /** Phones found by trying this computer's own Wi-Fi subnets, for when mDNS finds none. */
  private swept: LanPhone[] = []
  /** Tailnet address to the phone key read there, and when. */
  private readonly peeked = new Map<string, { fingerprint?: string; at: number }>()
  private sweeping = false
  private lastSweepAt = 0
  private sweepTimer: ReturnType<typeof setTimeout> | null = null
  /** The wait after the next sweep: doubles each time, back to the start on a change of network or a wake. */
  private sweepWaitMs = SWEEP_FIRST_MS
  private tailnetTimer: ReturnType<typeof setTimeout> | null = null
  private tailnetRead: Promise<void> | null = null
  /** A fresh read asked for while another ran (a change of network mid-read): one more, once that one is done. */
  private tailnetFreshNext: Promise<void> | null = null
  private lastTailnetAt = 0
  /** Phones mDNS has shown since the network last changed: there mDNS works, so their coming back is heard. */
  private readonly mdnsSeen = new Set<string>()
  private running = false
  /** Phones on a USB cable, when adb is on this computer. */
  readonly usb = new UsbRoutes((host, port) => peekPhone(host, port))
  onChange: () => void = () => {}
  /** Paired phones and their sessions, set by the app: connected phones are not peeked again. */
  links: () => LinkView[] = () => []

  start() {
    this.running = true
    // bonjour-service throws on socket errors by default, which would take the
    // whole app down when a network has no multicast route. Discovery just goes quiet.
    this.bonjour = new Bonjour({}, (error: Error) => console.warn('mdns:', error.message))
    this.browser = this.bonjour.find({ type: 'calmos', protocol: 'tcp' })
    const changed = () => {
      this.noteMdns()
      this.onChange()
    }
    this.browser.on('up', changed)
    this.browser.on('down', () => this.onChange())
    this.browser.on('txt-update', changed)
    this.usb.sessionOn = (host) => this.links().find((l) => l.host === host)?.id
    this.usb.onChange = () => this.onChange()
    this.usb.start()
    void this.readTailnet(true)
    // Give mDNS a few seconds to answer before sweeping.
    this.scheduleSweep(SWEEP_START_MS)
  }

  /**
   * A fresh look. `network` (a change of network, a wake): everything now,
   * the sweep's backoff from the start, the LocalAPI looked for again.
   * `pairing` (the pairing page, every [PAIRING_REFRESH_MS]): mDNS asked
   * again, and a sweep and a tailnet read unless one ran in the last
   * [PAIRING_MIN_GAP_MS].
   */
  async refresh(reason: 'network' | 'pairing' = 'network') {
    this.browser?.update()
    const now = Date.now()
    if (reason === 'network') {
      this.mdnsSeen.clear()
      this.noteMdns()
      this.sweepWaitMs = SWEEP_FIRST_MS
      if (this.running) this.scheduleSweep(this.sweepWaitMs)
      this.sweepWaitMs = nextSweepMs(this.sweepWaitMs)
      await Promise.all([this.readTailnet(true), this.sweep(), this.usb.poll()])
      return
    }
    await Promise.all([
      now - this.lastTailnetAt >= PAIRING_MIN_GAP_MS ? this.readTailnet(false) : null,
      now - this.lastSweepAt >= PAIRING_MIN_GAP_MS ? this.sweep() : null,
      this.usb.poll(),
    ])
  }

  /** Whether mDNS showed the phone with [fingerprint] since the network last changed. */
  mdnsSaw(fingerprint: string): boolean {
    return this.mdnsSeen.has(fingerprint)
  }

  private noteMdns() {
    for (const p of this.mdnsPhones()) if (p.fingerprint) this.mdnsSeen.add(p.fingerprint)
  }

  private scheduleSweep(ms: number) {
    if (this.sweepTimer) clearTimeout(this.sweepTimer)
    this.sweepTimer = setTimeout(() => {
      this.sweepTimer = null
      void this.sweepIfQuiet().finally(() => {
        if (!this.running || this.sweepTimer) return
        this.scheduleSweep(this.sweepWaitMs)
        this.sweepWaitMs = nextSweepMs(this.sweepWaitMs)
      })
    }, ms)
  }

  /**
   * Reads the tailnet now (or joins the read under way), then sets the next
   * read ([tailnetEveryMs]). A fresh read asked for during one began before
   * what changed, so one fresh read follows it, shared by every such ask.
   */
  private readTailnet(fresh: boolean): Promise<void> {
    if (this.tailnetRead) {
      if (!fresh) return this.tailnetRead
      this.tailnetFreshNext ??= this.tailnetRead.then(() => {
        this.tailnetFreshNext = null
        return this.readTailnet(true)
      })
      return this.tailnetFreshNext
    }
    if (this.tailnetTimer) clearTimeout(this.tailnetTimer)
    this.tailnetTimer = null
    this.lastTailnetAt = Date.now()
    this.tailnetRead = this.refreshTailnet(fresh)
      .catch((error) => console.warn('tailnet:', error instanceof Error ? error.message : error))
      .finally(() => {
        this.tailnetRead = null
        if (!this.running) return
        const wait = tailnetEveryMs({ api: tailscaleApiHere(), links: this.links() })
        this.tailnetTimer = setTimeout(() => void this.readTailnet(false), wait)
      })
    return this.tailnetRead
  }

  private async sweepIfQuiet() {
    const state = { mdns: this.mdnsPhones().length, swept: this.swept.length, links: this.links(), lastSweepAt: this.lastSweepAt, now: Date.now() }
    if (sweepDue(state)) await this.sweep()
  }

  private async sweep() {
    if (this.sweeping) return
    this.sweeping = true
    this.lastSweepAt = Date.now()
    try {
      // A connected phone is not peeked: it stays listed as it was, or as its session knows it.
      const busy = new Map(this.links().flatMap((l) => (l.host ? [[l.host, l] as const] : [])))
      const targets = sweepTargets(networkInterfaces())
      const kept = targets
        .filter((host) => busy.has(host))
        .map((host) => {
          const link = busy.get(host)!
          const before = this.swept.find((p) => p.addresses[0] === host && p.fingerprint === link.id)
          return before ?? { name: link.name, fingerprint: link.id, addresses: [host], port: PHONE_PORT }
        })
      const found = await sweepLan(targets.filter((host) => !busy.has(host)))
      const next = [...found, ...kept].sort((a, b) => a.addresses[0].localeCompare(b.addresses[0]))
      if (JSON.stringify(next) !== JSON.stringify(this.swept)) {
        this.swept = next
        this.onChange()
      }
    } catch (error) {
      console.warn('lan sweep:', error instanceof Error ? error.message : error)
    } finally {
      this.sweeping = false
    }
  }

  private async refreshTailnet(fresh = false) {
    const peers = await tailscalePeers(fresh)
    const now = Date.now()
    const connected = this.links().filter((l) => l.host)
    // Read each phone's key once in a while, so a phone seen on both Wi-Fi and Tailscale is one phone.
    const next = await Promise.all(
      peers.map(async (p) => {
        const cached = this.peeked.get(p.ip)
        // A connected phone's key is known: its session runs over this address, or a read here found it before.
        const live = connected.find((l) => l.host === p.ip || (!!cached?.fingerprint && cached.fingerprint === l.id))
        if (live) {
          this.peeked.set(p.ip, { fingerprint: live.id, at: now })
          return { ...p, fingerprint: live.id }
        }
        // A phone that did not answer is tried again soon: it may just have turned on Computers.
        const recent = cached && now - cached.at < (cached.fingerprint ? PEEK_EVERY_MS : PEEK_RETRY_MS)
        if (recent) return { ...p, fingerprint: cached?.fingerprint }
        const phone = await peekPhone(p.ip).catch(() => null)
        this.peeked.set(p.ip, { fingerprint: phone?.fingerprint, at: now })
        return { ...p, fingerprint: phone?.fingerprint }
      }),
    )
    if (JSON.stringify(next) !== JSON.stringify(this.tailnet)) {
      this.tailnet = next
      this.onChange()
    }
  }

  private mdnsPhones(): LanPhone[] {
    return (this.browser?.services ?? [])
      .map((s) => ({
        name: txtString(s, 'name') ?? s.name,
        fingerprint: txtString(s, 'id'),
        addresses: pickAddresses(s),
        port: s.port || PHONE_PORT,
      }))
      .filter((p) => p.addresses.length)
  }

  /** Phones on the same Wi-Fi: what mDNS sees, plus what the sweep found that mDNS did not. */
  lanPhones(): LanPhone[] {
    const found = this.mdnsPhones()
    const known = new Set(found.map((p) => p.fingerprint).filter((f): f is string => !!f))
    return [...found, ...this.swept.filter((p) => !p.fingerprint || !known.has(p.fingerprint)), ...extraPhones()]
  }

  tailnetPhones(): TailscalePeer[] {
    return this.tailnet
  }

  usbPhones(): UsbPhone[] {
    return this.usb.list()
  }

  candidates(pairedFingerprints: Set<string>, pairedTailnetNames: Set<string>): Candidate[] {
    return mergeCandidates(this.lanPhones(), this.tailnet, pairedFingerprints, pairedTailnetNames, this.usb.list())
  }

  stop() {
    this.running = false
    if (this.sweepTimer) clearTimeout(this.sweepTimer)
    if (this.tailnetTimer) clearTimeout(this.tailnetTimer)
    this.sweepTimer = null
    this.tailnetTimer = null
    this.usb.stop()
    this.browser?.stop()
    this.bonjour?.destroy()
  }
}
