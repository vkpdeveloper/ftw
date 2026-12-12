import { Bonjour, type Browser, type Service } from 'bonjour-service'
import { execFile } from 'node:child_process'
import { existsSync } from 'node:fs'
import type { Candidate, PathKind } from '../shared/bridge'

export const PHONE_PORT = 47811

export function pathOf(host: string): PathKind {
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
}

const sameTailnetName = (a: string | undefined, b: string | undefined) =>
  !!a && !!b && a.replace(/\.$/, '').toLowerCase() === b.replace(/\.$/, '').toLowerCase()

/**
 * The addresses to dial for one paired phone, same Wi-Fi first. [lan] is what
 * mDNS sees for its fingerprint, [known] every address that worked before.
 * On the tailnet, the phone's own Tailscale name wins. A phone paired on the
 * same Wi-Fi (QR pairing nearly always is) has no Tailscale name yet, so then
 * every online Android peer no other paired phone claims is tried too: the
 * handshake checks the phone's key, so another device just fails and the
 * right one is learned ([tailnetNameOf]) for next time.
 */
export function dialHosts(
  phone: { addresses: string[]; tailscaleName?: string },
  lan: string[],
  tailnet: TailscalePeer[],
  claimedByOthers: Set<string>,
): string[] {
  const own = tailnet.filter((p) => sameTailnetName(p.dnsName, phone.tailscaleName))
  const claimed = [...claimedByOthers]
  const tail = own.length
    ? own.map((p) => p.ip)
    : tailnet.filter((p) => !claimed.some((name) => sameTailnetName(name, p.dnsName))).map((p) => p.ip)
  const all = [...lan, ...phone.addresses, ...tail]
  // Same Wi-Fi first: it is faster and does not need Tailscale up.
  return [...new Set(all)].sort((a, b) => Number(pathOf(a) === 'tailscale') - Number(pathOf(b) === 'tailscale'))
}

/** The Tailscale name of the tailnet peer at [host], if it is one. */
export function tailnetNameOf(host: string, tailnet: TailscalePeer[]): string | undefined {
  return tailnet.find((p) => p.ip.toLowerCase() === host.toLowerCase())?.dnsName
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
 * Where the Tailscale CLI lives. An app opened from Finder or the Dock does not
 * get the shell's PATH, so the usual install spots are listed by full path:
 * the Mac App Store / standalone app bundle, the standalone app's CLI
 * integration, Homebrew on Intel and on Apple silicon. Bare `tailscale` last,
 * for Linux and Windows.
 */
const TAILSCALE_PATHS = [
  '/Applications/Tailscale.app/Contents/MacOS/Tailscale',
  '/usr/local/bin/tailscale',
  '/opt/homebrew/bin/tailscale',
  'tailscale',
]

/** Online Android peers in `tailscale status --json` output, or [] when it is not that. */
export function androidPeers(json: string): TailscalePeer[] {
  try {
    const status = JSON.parse(json) as {
      Peer?: Record<string, { HostName: string; DNSName: string; OS: string; Online: boolean; TailscaleIPs?: string[] }>
    }
    return Object.values(status.Peer ?? {})
      .filter((p) => p.OS === 'android' && p.Online && p.TailscaleIPs?.length)
      .map((p) => ({ name: p.HostName, dnsName: p.DNSName.replace(/\.$/, ''), ip: p.TailscaleIPs![0] }))
  } catch {
    return []
  }
}

/** Online Android peers on the tailnet, or [] when Tailscale is not here. */
export function tailscalePeers(): Promise<TailscalePeer[]> {
  const bin = TAILSCALE_PATHS.find((p) => p === 'tailscale' || existsSync(p)) ?? 'tailscale'
  return new Promise((resolve) => {
    // The Mac app binary runs as the CLI only when it sees a shell (SHLVL, TERM, ...). Started
    // from CalmOS, which has none of those when opened from Finder, it opened the Tailscale app
    // instead and printed nothing, so no phone on the tailnet was ever found. TAILSCALE_BE_CLI
    // forces CLI mode (Tailscale's own documented switch).
    const env = { ...process.env, TAILSCALE_BE_CLI: '1' }
    execFile(bin, ['status', '--json'], { timeout: 5000, maxBuffer: 4 * 1024 * 1024, env }, (_error, stdout) => {
      // `status` can exit non-zero (for example with a version warning) yet still print the JSON.
      resolve(androidPeers(String(stdout ?? '')))
    })
  })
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

export class Discovery {
  private bonjour: Bonjour | null = null
  private browser: Browser | null = null
  private tailnet: TailscalePeer[] = []
  private timer: ReturnType<typeof setInterval> | null = null
  onChange: () => void = () => {}

  start() {
    // bonjour-service throws on socket errors by default, which would take the
    // whole app down when a network has no multicast route. Discovery just goes quiet.
    this.bonjour = new Bonjour({}, (error: Error) => console.warn('mdns:', error.message))
    this.browser = this.bonjour.find({ type: 'calmos', protocol: 'tcp' })
    this.browser.on('up', () => this.onChange())
    this.browser.on('down', () => this.onChange())
    this.browser.on('txt-update', () => this.onChange())
    void this.refreshTailnet()
    this.timer = setInterval(() => void this.refreshTailnet(), 30_000)
  }

  async refresh() {
    this.browser?.update()
    await this.refreshTailnet()
  }

  private async refreshTailnet() {
    const next = await tailscalePeers()
    if (JSON.stringify(next) !== JSON.stringify(this.tailnet)) {
      this.tailnet = next
      this.onChange()
    }
  }

  lanPhones(): LanPhone[] {
    const found = (this.browser?.services ?? [])
      .map((s) => ({
        name: txtString(s, 'name') ?? s.name,
        fingerprint: txtString(s, 'id'),
        addresses: pickAddresses(s),
        port: s.port || PHONE_PORT,
      }))
      .filter((p) => p.addresses.length)
    return [...found, ...extraPhones()]
  }

  tailnetPhones(): TailscalePeer[] {
    return this.tailnet
  }

  candidates(pairedFingerprints: Set<string>, pairedTailnetNames: Set<string>): Candidate[] {
    const lan: Candidate[] = this.lanPhones().map((p) => ({
      key: `lan:${p.fingerprint ?? p.addresses[0]}`,
      name: p.name,
      host: p.addresses[0],
      port: p.port,
      path: pathOf(p.addresses[0]),
      fingerprint: p.fingerprint,
      paired: !!p.fingerprint && pairedFingerprints.has(p.fingerprint),
    }))
    const tail: Candidate[] = this.tailnet.map((p) => ({
      key: `ts:${p.dnsName}`,
      name: p.name,
      host: p.ip,
      port: PHONE_PORT,
      path: 'tailscale',
      paired: pairedTailnetNames.has(p.dnsName),
    }))
    return [...lan, ...tail]
  }

  stop() {
    if (this.timer) clearInterval(this.timer)
    this.browser?.stop()
    this.bonjour?.destroy()
  }
}
