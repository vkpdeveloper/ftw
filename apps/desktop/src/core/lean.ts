// Fewer bytes for JSON replies (docs/companion-protocol.md, "Lean replies").
// Both need the other side's hello to list them first.
//
// same: a list asked again comes back as `same: true` when it did not change.
// The asking side sends `have` with the `hash` of the reply it holds; the
// answering side hashes its reply and leaves the data out when they match.
//
// zjson: a JSON message over MIN_DEFLATE bytes goes raw-DEFLATE compressed, as
// KIND_JSON_Z, when that makes it smaller.
import { createHash } from 'node:crypto'
import { deflateRawSync, inflateRawSync } from 'node:zlib'

export const SAME = 'same'
export const ZJSON = 'zjson'

/** Requests whose reply carries a `hash` and may come back as `same`. contacts.list has its own `rev`. */
export const SAME_REQUESTS: ReadonlySet<string> = new Set([
  'notif.list',
  'sms.threads',
  'sms.messages',
  'contacts.search',
  'calllog.list',
  'photos.recent',
  'files.list',
  'apps.list',
  'sync.list',
  'screentime.days',
  'chats.list',
])

/** Smaller bodies are sent as they are: deflate gains little there. */
export const MIN_DEFLATE = 1024

/** The first 16 hex digits of SHA-256 of the reply's data as JSON (without t, re and hash). */
export function replyHash(data: object): string {
  return createHash('sha256').update(JSON.stringify(data), 'utf8').digest('hex').slice(0, 16)
}

/**
 * The reply to send for [request] with [data] when the other side listed
 * `same`: `{ same: true }` when its `have` matches, otherwise the data with
 * its `hash`. Null when the request is not one of [SAME_REQUESTS] or the data
 * announces a stream.
 */
export function sameReply(request: { t: string; have?: unknown }, data: object): object | null {
  if (!SAME_REQUESTS.has(request.t) || 'stream' in data) return null
  const hash = replyHash(data)
  if (request.have === hash) return { same: true }
  return { ...data, hash }
}

/** [body] raw-DEFLATE compressed, or null when it is short or does not get smaller. */
export function deflateBody(body: Buffer): Buffer | null {
  if (body.length < MIN_DEFLATE) return null
  const packed = deflateRawSync(body)
  return packed.length < body.length ? packed : null
}

export class InflateError extends Error {
  constructor(readonly tooLong: boolean) {
    super(tooLong ? 'message too long' : 'bad compressed message')
  }
}

/** Inflates a KIND_JSON_Z body, refusing to grow past [max] bytes. */
export function inflateBody(packed: Buffer, max: number): Buffer {
  try {
    return inflateRawSync(packed, { maxOutputLength: max })
  } catch (error) {
    throw new InflateError((error as { code?: string }).code === 'ERR_BUFFER_TOO_LARGE')
  }
}

/** JSON with object keys sorted, so the same params always make the same key. */
export function stableJson(value: unknown): string {
  if (Array.isArray(value)) return `[${value.map(stableJson).join(',')}]`
  if (value && typeof value === 'object') {
    const keys = Object.keys(value).sort()
    return `{${keys
      .filter((k) => (value as Record<string, unknown>)[k] !== undefined)
      .map((k) => `${JSON.stringify(k)}:${stableJson((value as Record<string, unknown>)[k])}`)
      .join(',')}}`
  }
  return JSON.stringify(value) ?? 'null'
}

export interface HeldReply {
  hash: string
  /** The reply as JSON, so a caller that changes what it got never changes what is kept. */
  json: string
}

/**
 * The last reply with a `hash` to each request (type and params), for one
 * phone across its connections. The ones used longest ago go first past
 * [maxEntries] or [maxChars].
 */
export class ReplyCache {
  private readonly held = new Map<string, HeldReply>()
  private chars = 0

  constructor(
    readonly maxEntries = 64,
    readonly maxChars = 8 * 1024 * 1024,
  ) {}

  static key(t: string, params: object): string {
    return `${t} ${stableJson(params)}`
  }

  get size(): number {
    return this.held.size
  }

  get(key: string): HeldReply | undefined {
    const entry = this.held.get(key)
    if (!entry) return undefined
    this.held.delete(key)
    this.held.set(key, entry)
    return entry
  }

  set(key: string, hash: string, reply: object) {
    this.delete(key)
    const json = JSON.stringify(reply)
    if (json.length > this.maxChars) return
    this.held.set(key, { hash, json })
    this.chars += json.length
    for (const [oldest, entry] of this.held) {
      if (this.held.size <= this.maxEntries && this.chars <= this.maxChars) break
      this.held.delete(oldest)
      this.chars -= entry.json.length
    }
  }

  delete(key: string) {
    const entry = this.held.get(key)
    if (!entry) return
    this.held.delete(key)
    this.chars -= entry.json.length
  }

  clear() {
    this.held.clear()
    this.chars = 0
  }
}
