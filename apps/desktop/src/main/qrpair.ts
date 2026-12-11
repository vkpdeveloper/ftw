import { randomBytes } from 'node:crypto'
import { buildPairUri } from '../core/pairuri'
import type { Candidate } from '../shared/bridge'
import { PairingAttempt, type Local, type PairResult } from './link'

const PROBE_EVERY_MS = 2500
const LIFETIME_MS = 5 * 60_000
const MAX_IN_FLIGHT = 4

export interface QrPairingHost {
  local: () => Local | null
  /** Phones found on the network, paired ones flagged. */
  candidates: () => Candidate[]
  /** The phone that scanned the code confirmed with pair.ok. */
  onPaired: (result: PairResult) => void
}

/**
 * The computer side of QR pairing. While the Add phone sheet is open it shows
 * a code holding this computer's key and a fresh secret, and keeps dialing
 * every found phone in QR mode. Only the phone that scanned the code can
 * prove it in msg 2; every other phone fails quietly and is tried again later.
 */
export class QrPairing {
  private secret: Buffer | null = null
  private timer: ReturnType<typeof setInterval> | null = null
  private deadline: ReturnType<typeof setTimeout> | null = null
  /** One attempt per host:port at a time. */
  private readonly inFlight = new Map<string, PairingAttempt>()

  constructor(private readonly host: QrPairingHost) {}

  /** Starts over with a new secret. The link to show as a QR code, or null without a key. */
  start(): string | null {
    this.stop()
    const local = this.host.local()
    if (!local) return null
    const secret = randomBytes(16)
    this.secret = secret
    this.timer = setInterval(() => this.probe(), PROBE_EVERY_MS)
    this.deadline = setTimeout(() => this.stop(), LIFETIME_MS)
    this.probe()
    return buildPairUri({ key: local.key.publicKey, secret, name: local.name, platform: local.platform })
  }

  stop() {
    if (this.timer) clearInterval(this.timer)
    if (this.deadline) clearTimeout(this.deadline)
    this.timer = null
    this.deadline = null
    this.secret = null
    const attempts = [...this.inFlight.values()]
    this.inFlight.clear()
    for (const attempt of attempts) attempt.cancel()
  }

  private probe() {
    const local = this.host.local()
    const secret = this.secret
    if (!local || !secret) return
    for (const candidate of this.host.candidates()) {
      if (this.inFlight.size >= MAX_IN_FLIGHT) return
      const id = `${candidate.host}:${candidate.port}`
      if (candidate.paired || this.inFlight.has(id)) continue
      const attempt = new PairingAttempt(
        local,
        {
          name: candidate.name,
          host: candidate.host,
          port: candidate.port,
          tailscaleName: candidate.key.startsWith('ts:') ? candidate.key.slice(3) : undefined,
        },
        secret,
      )
      this.inFlight.set(id, attempt)
      attempt
        .run()
        .then(
          (result) => {
            if (this.inFlight.get(id) === attempt) this.inFlight.delete(id)
            this.stop()
            this.host.onPaired(result)
          },
          () => {
            // Phones that did not scan this code, or have no pairing window open, say no.
          },
        )
        .catch((error: unknown) => console.warn('qr pairing:', error))
        .finally(() => {
          if (this.inFlight.get(id) === attempt) this.inFlight.delete(id)
        })
    }
  }
}
