import { randomBytes } from 'node:crypto'
import { buildPairUri } from '../core/pairuri'
import type { Candidate } from '../shared/bridge'
import { PairingAttempt, type Local, type PairResult } from './link'

const PROBE_EVERY_MS = 2500
/** As long as the phone's pairing window. */
export const QR_LIFETIME_MS = 2 * 60_000
const MAX_IN_FLIGHT = 4

export interface QrPairingHost {
  local: () => Local | null
  /** Phones found on the network, paired ones flagged. */
  candidates: () => Candidate[]
  /** The phone that scanned the code is through: ask the person to confirm, showing [code] as the phone does. */
  onAsk: (code: string, phoneName: string, until: number) => void
  /** The person confirmed and the phone answered with pair.ok. */
  onPaired: (result: PairResult) => void
  /** The pairing that waited for the person ended without them cancelling it here (the phone said no, timeout, lost). */
  onFailed: (message: string) => void
}

/**
 * The computer side of QR pairing. While the Add phone sheet is open it shows
 * a code holding this computer's key and a fresh secret, and keeps dialing
 * every found phone in QR mode. Only the phone that scanned the code can
 * prove it in msg 2; every other phone fails quietly and is tried again later.
 * The first phone through spends the code: dialing stops, and nothing is
 * stored until the person clicks Pair on the computer ([confirm]).
 */
export class QrPairing {
  private secret: Buffer | null = null
  private timer: ReturnType<typeof setInterval> | null = null
  private deadline: ReturnType<typeof setTimeout> | null = null
  /** One attempt per host:port at a time. */
  private readonly inFlight = new Map<string, PairingAttempt>()
  /** The phone that proved it scanned the code, waiting for the person. */
  private waiting: PairingAttempt | null = null

  constructor(private readonly host: QrPairingHost) {}

  /** Starts over with a new secret. The link to show as a QR code, or null without a key or while a phone waits for the person. */
  start(): string | null {
    this.stop()
    const local = this.host.local()
    if (!local || this.waiting) return null
    const secret = randomBytes(16)
    this.secret = secret
    this.timer = setInterval(() => this.probe(), PROBE_EVERY_MS)
    this.deadline = setTimeout(() => this.stop(), QR_LIFETIME_MS)
    this.probe()
    return buildPairUri({ key: local.key.publicKey, secret, name: local.name, platform: local.platform })
  }

  /** Drops the code: it no longer pairs. A phone already waiting for the person stays until [confirm] or [cancel]. */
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

  /** The person clicked Pair: the waiting phone may pair. */
  confirm(): boolean {
    if (!this.waiting) return false
    this.waiting.approve()
    return true
  }

  /** Cancel, or the sheet closed: the waiting phone is told pair.no, and the code is dropped too. */
  cancel() {
    const waiting = this.waiting
    this.waiting = null
    this.stop()
    waiting?.cancel()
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
          tailscaleName: candidate.tailscaleName,
          fallbackHost: candidate.tailscaleHost,
        },
        secret,
      )
      this.inFlight.set(id, attempt)
      attempt
        .run(({ code, phoneName, until }) => {
          // Single use: the first phone through spends the code, and the rest are dropped.
          if (this.waiting || this.inFlight.get(id) !== attempt) {
            attempt.cancel()
            return
          }
          this.inFlight.delete(id)
          this.waiting = attempt
          this.stop()
          this.host.onAsk(code, phoneName, until)
        })
        .then(
          (result) => {
            if (this.waiting !== attempt) {
              // Never shown to the person: it may not pair.
              result.peer.send({ t: 'pair.no' })
              result.peer.close()
              return
            }
            this.waiting = null
            this.host.onPaired(result)
          },
          (error: unknown) => {
            // Phones that did not scan this code, or have no pairing window open, say no quietly.
            if (this.waiting !== attempt) return
            this.waiting = null
            this.host.onFailed(error instanceof Error ? error.message : 'Pairing failed')
          },
        )
        .catch((error: unknown) => console.warn('qr pairing:', error))
        .finally(() => {
          if (this.inFlight.get(id) === attempt) this.inFlight.delete(id)
        })
    }
  }
}
