// A network in a box for the link benchmark: a TCP proxy on 127.0.0.1 that
// holds each direction's bytes as a slow, far link would. Everything happens in
// this process; no network interface or system setting is touched.
//
// Each direction is a single bottleneck queue: bytes leave it at [mbps] and
// arrive [rttMs]/2 later. While more than [bufferBytes] wait in the queue the
// proxy stops reading from the sender, so the sender's own socket buffer fills,
// as it would behind a real slow link. A lost packet is modelled as TCP sees
// it: the bytes after it arrive one round trip later, in order.
import { createServer, connect, type AddressInfo, type Server, type Socket } from 'node:net'

export interface LinkProfile {
  name: string
  /** Round trip in ms, split evenly between the two directions. */
  rttMs: number
  /** Bottleneck rate in Mbit/s, each direction. */
  mbps: number
  /** Chance that any one 1400-byte packet is lost. */
  loss: number
  /** Bytes the bottleneck queue holds before back-pressure. */
  bufferBytes: number
}

export const PROFILES: Record<string, LinkProfile | null> = {
  /** The bare loopback: no proxy. */
  loopback: null,
  /** Same Wi-Fi: ~10 ms round trip, as the Nord 6 stats showed. */
  wifi: { name: 'wifi', rttMs: 10, mbps: 120, loss: 0.001, bufferBytes: 512 * 1024 },
  /** Tailscale direct, phone off the home network: ~90 ms, 20 Mbit/s, 1% loss. */
  tailscale: { name: 'tailscale', rttMs: 90, mbps: 20, loss: 0.01, bufferBytes: 256 * 1024 },
}

/** Mulberry32: the same losses every run. */
function rng(seed: number) {
  let a = seed >>> 0
  return () => {
    a = (a + 0x6d2b79f5) >>> 0
    let t = a
    t = Math.imul(t ^ (t >>> 15), t | 1)
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61)
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296
  }
}

const PACKET = 1400

class Pipe {
  bytes = 0
  private queue: { chunk: Buffer; at: number }[] = []
  private lastDepart = 0
  private lastArrive = 0
  private timer: ReturnType<typeof setTimeout> | null = null
  private paused = false
  private readonly random: () => number

  constructor(
    private readonly from: Socket,
    private readonly to: Socket,
    private readonly profile: LinkProfile,
    seed: number,
  ) {
    this.random = rng(seed)
    from.on('data', (chunk: Buffer) => this.push(chunk))
  }

  /** Bytes not yet sent onto the slow link. */
  private backlog(now: number): number {
    return Math.max(0, this.lastDepart - now) * (this.profile.mbps * 125)
  }

  private push(chunk: Buffer) {
    const now = performance.now()
    this.bytes += chunk.length
    // Packets of one read can be lost one by one; the first loss delays the rest by a round trip.
    let at = 0
    for (let offset = 0; offset < chunk.length; offset += PACKET) {
      const piece = chunk.subarray(offset, Math.min(chunk.length, offset + PACKET))
      const depart = Math.max(now, this.lastDepart) + piece.length / (this.profile.mbps * 125)
      this.lastDepart = depart
      let arrive = depart + this.profile.rttMs / 2
      if (this.random() < this.profile.loss) arrive += this.profile.rttMs + 2
      at = Math.max(arrive, this.lastArrive)
      this.lastArrive = at
    }
    this.queue.push({ chunk, at })
    if (!this.paused && this.backlog(now) > this.profile.bufferBytes) {
      this.paused = true
      this.from.pause()
    }
    this.schedule()
  }

  private schedule() {
    if (this.timer || !this.queue.length) return
    this.timer = setTimeout(() => {
      this.timer = null
      this.release()
    }, Math.max(0, this.queue[0].at - performance.now()))
  }

  private release() {
    const now = performance.now()
    while (this.queue.length && this.queue[0].at <= now + 0.5) {
      const { chunk } = this.queue.shift()!
      if (!this.to.destroyed) this.to.write(chunk)
    }
    if (this.paused && this.backlog(now) <= this.profile.bufferBytes / 2) {
      this.paused = false
      this.from.resume()
    }
    if (this.paused) setTimeout(() => this.release(), 1)
    this.schedule()
  }
}

export interface Proxy {
  port: number
  /** Bytes the computer sent and the phone sent, since start. */
  bytes(): { up: number; down: number }
  close(): Promise<void>
}

/** A proxy on 127.0.0.1 that carries connections to [targetPort] over [profile]. */
export async function startProxy(targetPort: number, profile: LinkProfile, seed = 1): Promise<Proxy> {
  const pipes: { up: Pipe; down: Pipe }[] = []
  const sockets = new Set<Socket>()
  const server: Server = createServer((client) => {
    client.setNoDelay(true)
    const upstream = connect(targetPort, '127.0.0.1')
    upstream.setNoDelay(true)
    sockets.add(client).add(upstream)
    pipes.push({ up: new Pipe(client, upstream, profile, seed), down: new Pipe(upstream, client, profile, seed + 7) })
    const end = () => {
      client.destroy()
      upstream.destroy()
    }
    client.on('close', end).on('error', end)
    upstream.on('close', end).on('error', end)
  })
  await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve))
  return {
    port: (server.address() as AddressInfo).port,
    bytes: () => ({ up: pipes.reduce((s, p) => s + p.up.bytes, 0), down: pipes.reduce((s, p) => s + p.down.bytes, 0) }),
    close: () =>
      new Promise((resolve) => {
        for (const s of sockets) s.destroy()
        server.close(() => resolve())
      }),
  }
}
