import { createHash } from 'node:crypto'
import { IMAGE_SCHEME } from '../shared/items'

const HOST = 'art'
/** A window still showing an older snapshot can load the art it names. */
const KEEP = 8

/**
 * Album art arrives from the phone as base64 in media.state. The windows get
 * a short calmimg://art/<hash> URL in its place, so the picture is not copied
 * into every state broadcast, and load it through the image protocol.
 */
export class MediaArt {
  private readonly kept = new Map<string, Buffer>()
  private lastArt: string | null = null
  private lastUrl: string | null = null

  url(base64: string | null | undefined): string | null {
    if (!base64) return null
    if (base64 === this.lastArt) return this.lastUrl
    const bytes = Buffer.from(base64, 'base64')
    const id = createHash('sha1').update(bytes).digest('hex').slice(0, 24)
    this.kept.delete(id)
    this.kept.set(id, bytes)
    while (this.kept.size > KEEP) this.kept.delete(this.kept.keys().next().value!)
    this.lastArt = base64
    this.lastUrl = bytes.length ? `${IMAGE_SCHEME}://${HOST}/${id}` : null
    return this.lastUrl
  }

  /** The picture a URL from [url] names, or null when it is not one. */
  bytes(url: string): Buffer | null {
    let parsed: URL
    try {
      parsed = new URL(url)
    } catch {
      return null
    }
    if (parsed.host !== HOST) return null
    return this.kept.get(parsed.pathname.slice(1)) ?? null
  }
}
