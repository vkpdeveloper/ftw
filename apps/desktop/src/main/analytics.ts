import { randomUUID } from 'node:crypto'
import { PostHog } from 'posthog-node'
import type { PathKind } from '../shared/bridge'
import type { UsageFeature, UsageSource } from '../shared/analytics'

/**
 * Anonymous usage stats for the desktop app, sent to the same PostHog
 * project as the phone. Every event goes through [Usage.track]; nothing else
 * talks to PostHog.
 *
 * Privacy rules:
 *  - Properties are ids from fixed lists, counts and durations, plus the app
 *    version, OS and CPU arch. Never message text, contact names or numbers,
 *    file names or paths, photos, notification or clipboard text, app names,
 *    or the phone's or computer's name. [allowed] drops any other key and any
 *    value that is not a short id or a number.
 *  - `$geoip_disable` on every event, no person profiles.
 *  - On by default. Off on this computer, or off on any paired phone, and
 *    nothing is sent, not even queued events: each event goes out on its own.
 *
 * One person across devices: until a phone tells us its id, events use a
 * random id made on this computer. When a phone with Share anonymous usage on
 * sends its id (in `hello`, see docs/companion-protocol.md), this computer
 * aliases its own id to it once, so the events from before pairing join the
 * same person, then sends everything under the phone's id. Every event says
 * `platform: "desktop"`, the phone's say `android`.
 *
 * Events
 *  - `app_opened`: the main window was shown, at most once per [OPEN_GAP_MS].
 *  - `daily_active`: once per local day while CalmOS runs.
 *  - `pairing_started`, `pairing_finished`, `pairing_failed` (`reason`).
 *  - `phone_connected` (`path`), `phone_disconnected` (`minutes`).
 *  - `feature_used`: `feature`, `source` (shared/analytics.ts).
 *  - `error`: `kind`, `code?`, `request?` (a protocol message type).
 */

/** The phone's project (app/build.gradle). A public key that can only send events. */
export const POSTHOG_KEY = 'phc_znSpaWKL6qC7Y4oSRyHw5eyBBfef4G2a7h9bEiMC8mo7'
export const POSTHOG_HOST = 'https://us.i.posthog.com'

export const OPEN_GAP_MS = 30 * 60 * 1000
/** The same feature from the same place counts once in this window. */
export const REPEAT_GAP_MS = 5 * 60 * 1000

export type PairFailReason = 'cancelled' | 'not_open' | 'unreachable' | 'declined' | 'timeout' | 'closed' | 'other'
export type ErrorKind = 'request_failed' | 'no_keyring'

export type UsageEvent =
  | { event: 'app_opened' }
  | { event: 'daily_active' }
  | { event: 'pairing_started' }
  | { event: 'pairing_finished' }
  | { event: 'pairing_failed'; reason: PairFailReason }
  | { event: 'phone_connected'; path: PathKind }
  | { event: 'phone_disconnected'; minutes: number }
  | { event: 'feature_used'; feature: UsageFeature; source: UsageSource }
  | { event: 'error'; kind: ErrorKind; code?: string; request?: string }

/** What a phone said in its hello: its switch, and its id while the switch is on. */
export interface PhoneUsage {
  share: boolean
  id?: string
}

/** Kept in usage.json. App state only, never sent. */
export interface UsageFile {
  /** Made on first run; the id before any phone. */
  localId: string
  /** Who events are sent as: [localId], then the latest phone's id. */
  distinctId: string
  /** The latest id a phone sent. Adopted on the next event that may be sent. */
  phoneId: string | null
  /** True once [localId] was aliased to a phone's id. PostHog takes an id as an alias only once. */
  aliased: boolean
  /** Each paired phone's switch, by phone fingerprint. */
  phones: Record<string, boolean>
  lastOpenAt: number
  lastActiveDay: string
}

/** Where events go. Tests swap in a recorder. */
export interface Sink {
  capture(distinctId: string, event: string, properties: Record<string, string | number | boolean>): void
  alias(distinctId: string, alias: string): void
}

const PROPERTY_KEYS = new Set(['feature', 'source', 'reason', 'path', 'minutes', 'kind', 'code', 'request'])
const BASE_KEYS = new Set(['platform', 'app_version', 'os', 'arch', '$geoip_disable', '$process_person_profile'])
/** Ids and versions only: no spaces, slashes or anything long enough to carry text. */
const SHORT_ID = /^[a-z0-9_.-]{1,40}$/i
/** A PostHog anonymous id: a UUID or similar, nothing else. */
const DISTINCT_ID = /^[A-Za-z0-9-]{8,64}$/

/** Drops any key we do not own and any value that could carry content. */
export function allowed(properties: Record<string, unknown>): Record<string, string | number | boolean> {
  const out: Record<string, string | number | boolean> = {}
  for (const [key, value] of Object.entries(properties)) {
    if (!PROPERTY_KEYS.has(key) && !BASE_KEYS.has(key)) continue
    if (typeof value === 'boolean' || (typeof value === 'number' && Number.isFinite(value))) out[key] = value
    else if (typeof value === 'string' && SHORT_ID.test(value)) out[key] = value
  }
  return out
}

/** The phone's usage fields from a hello, or null when it sent none (an older phone). */
export function phoneUsageOf(hello: Record<string, unknown>): PhoneUsage | null {
  const usage = hello.usage
  if (!usage || typeof usage !== 'object') return null
  const { share, id } = usage as Record<string, unknown>
  if (typeof share !== 'boolean') return null
  return share && typeof id === 'string' && DISTINCT_ID.test(id) ? { share, id } : { share }
}

export const freshUsageFile = (): UsageFile => ({
  localId: randomUUID(),
  distinctId: '',
  phoneId: null,
  aliased: false,
  phones: {},
  lastOpenAt: 0,
  lastActiveDay: '',
})

const localDay = (time: number) => {
  const d = new Date(time)
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`
}

export class Usage {
  private file: UsageFile
  private readonly lastUse = new Map<string, number>()

  constructor(
    private readonly sink: Sink | null,
    stored: UsageFile,
    private readonly save: (file: UsageFile) => void,
    /** app_version, os, arch. */
    private readonly base: { app_version: string; os: string; arch: string },
    /** This computer's own switch. */
    private readonly switchOn: () => boolean,
    private readonly now: () => number = Date.now,
  ) {
    this.file = { ...stored, distinctId: stored.distinctId || stored.localId }
  }

  /** On here, and no paired phone has its switch off. */
  get enabled(): boolean {
    return !!this.sink && this.switchOn() && Object.values(this.file.phones).every(Boolean)
  }

  get phoneOff(): boolean {
    return Object.values(this.file.phones).some((on) => !on)
  }

  /** The id events go out under right now. For tests and the E2E check. */
  get distinctId(): string {
    return this.file.distinctId
  }

  /** A phone's hello. Without usage fields (an older phone) nothing changes. */
  phoneSaid(phoneFingerprint: string, usage: PhoneUsage | null) {
    if (!usage) return
    const phones = { ...this.file.phones, [phoneFingerprint]: usage.share }
    this.update({ phones, phoneId: usage.share && usage.id ? usage.id : this.file.phoneId })
  }

  /** An unpaired phone's switch no longer counts. The id stays: it is still the same person. */
  phoneForgotten(phoneFingerprint: string) {
    if (!(phoneFingerprint in this.file.phones)) return
    const { [phoneFingerprint]: _gone, ...phones } = this.file.phones
    this.update({ phones })
  }

  track(event: UsageEvent) {
    if (!this.enabled || !this.sink) return
    const { event: name, ...properties } = event
    if (name === 'feature_used') {
      const key = `${event.feature}:${event.source}`
      const last = this.lastUse.get(key)
      if (last !== undefined && this.now() - last < REPEAT_GAP_MS) return
      this.lastUse.set(key, this.now())
    }
    this.adoptPhoneId()
    this.sink.capture(
      this.file.distinctId,
      name,
      allowed({ ...properties, ...this.base, platform: 'desktop', $geoip_disable: true, $process_person_profile: false }),
    )
  }

  /** The main window came up. */
  opened() {
    if (!this.enabled || this.now() - this.file.lastOpenAt < OPEN_GAP_MS) return
    this.update({ lastOpenAt: this.now() })
    this.track({ event: 'app_opened' })
  }

  /** Call at launch and every hour or so. */
  tick() {
    const today = localDay(this.now())
    if (!this.enabled || this.file.lastActiveDay === today) return
    this.update({ lastActiveDay: today })
    this.track({ event: 'daily_active' })
  }

  /**
   * Moves to the phone's id. The first time, the local id is aliased to it
   * so PostHog merges this computer's earlier events into the phone's
   * person. Later phones (rare: a second phone, or a reinstall) are switched
   * to without an alias, because an id can only be merged away once.
   */
  private adoptPhoneId() {
    const target = this.file.phoneId
    if (!target || target === this.file.distinctId || !this.sink) return
    if (!this.file.aliased) this.sink.alias(target, this.file.localId)
    this.update({ distinctId: target, aliased: true })
  }

  private update(patch: Partial<UsageFile>) {
    this.file = { ...this.file, ...patch }
    this.save(this.file)
  }
}

/**
 * The PostHog client. Each event is sent on its own (flushAt 1), so turning
 * the switch off leaves nothing queued to go out later.
 */
export function postHogSink(apiKey: string, host: string): Sink & { shutdown(): Promise<void> } {
  const client = new PostHog(apiKey, { host, flushAt: 1, flushInterval: 0, disableGeoip: true })
  return {
    capture: (distinctId, event, properties) => client.capture({ distinctId, event, properties, disableGeoip: true }),
    alias: (distinctId, alias) => client.alias({ distinctId, alias, disableGeoip: true }),
    shutdown: () => client.shutdown(2000),
  }
}
