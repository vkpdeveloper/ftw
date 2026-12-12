// Finds phones on the same Wi-Fi when mDNS can't: networks that block
// multicast (many office, guest and mesh Wi-Fi), or a Mac that never got the
// mDNS answer. Every address on this computer's own private /24 is tried on
// the phone port; a host that answers gets a peek at handshake msg 2, which
// carries the phone's name and key. The peek uses a throwaway key and stops
// before msg 3, so this computer's own key never leaves it and the phone
// shows nothing: it only sees an attempt that times out.

import { connect, type Socket } from 'node:net'
import { networkInterfaces } from 'node:os'
import { initiate } from '../core/channel'
import { fingerprint, generateKeyPair } from '../core/noise'
import { PHONE_PORT, type LanPhone } from './discovery'

const CONNECT_TIMEOUT_MS = 700
const PEEK_TIMEOUT_MS = 3000
const PARALLEL = 48
/** Even a computer on several networks sweeps a few at most. */
const MAX_SUBNETS = 3

type Iface = { address: string; family: string | number; internal: boolean }

function isPrivateV4(address: string): boolean {
  const [a, b] = address.split('.').map(Number)
  return a === 10 || (a === 172 && b >= 16 && b <= 31) || (a === 192 && b === 168)
}

/**
 * The addresses to try: every other host on the /24 of each private IPv4
 * address this computer has (Tailscale's 100.64.0.0/10 is not private here,
 * and the tailnet has its own list). Larger networks are cut to the /24
 * around this computer, which is where a home or office router puts phones.
 */
export function sweepTargets(interfaces: Record<string, Iface[] | undefined>): string[] {
  const own = Object.values(interfaces)
    .flatMap((list) => list ?? [])
    .filter((i) => (i.family === 'IPv4' || i.family === 4) && !i.internal && isPrivateV4(i.address))
    .map((i) => i.address)
  const prefixes = [...new Set(own.map((a) => a.split('.').slice(0, 3).join('.')))].slice(0, MAX_SUBNETS)
  const mine = new Set(own)
  return prefixes.flatMap((prefix) =>
    Array.from({ length: 254 }, (_, i) => `${prefix}.${i + 1}`).filter((a) => !mine.has(a)),
  )
}

function open(host: string, port: number): Promise<Socket | null> {
  return new Promise((resolve) => {
    const socket = connect({ host, port })
    const timer = setTimeout(() => {
      socket.destroy()
      resolve(null)
    }, CONNECT_TIMEOUT_MS)
    socket.once('connect', () => {
      clearTimeout(timer)
      resolve(socket)
    })
    socket.once('error', () => {
      clearTimeout(timer)
      resolve(null)
    })
  })
}

const PEEKED = 'peeked'

/** The phone answering at [host], from its msg 2, or null when nothing there speaks the companion protocol. */
export async function peekPhone(host: string, port = PHONE_PORT): Promise<LanPhone | null> {
  const socket = await open(host, port)
  if (!socket) return null
  let found: LanPhone | null = null
  const timer = setTimeout(() => socket.destroy(), PEEK_TIMEOUT_MS)
  await initiate(socket, generateKeyPair(), (payload, remoteStatic) => {
    let name = host
    try {
      const info = JSON.parse(payload.toString('utf8')) as { name?: unknown; platform?: unknown }
      if (typeof info.name === 'string' && info.name) name = info.name.slice(0, 80)
    } catch {
      // A phone always sends JSON; anything else is still a key, named by its address.
    }
    found = { name, fingerprint: fingerprint(remoteStatic), addresses: [host], port }
    throw new Error(PEEKED)
  }).catch(() => {})
  clearTimeout(timer)
  socket.destroy()
  return found
}

/** Every phone found on this computer's own Wi-Fi networks. */
export async function sweepLan(targets = sweepTargets(networkInterfaces())): Promise<LanPhone[]> {
  const found: LanPhone[] = []
  let next = 0
  const worker = async () => {
    while (next < targets.length) {
      const host = targets[next++]
      const phone = await peekPhone(host)
      if (phone) found.push(phone)
    }
  }
  await Promise.all(Array.from({ length: Math.min(PARALLEL, targets.length) }, worker))
  return found.sort((a, b) => a.addresses[0].localeCompare(b.addresses[0]))
}
