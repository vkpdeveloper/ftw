import { createHash } from 'node:crypto'
import type { Notif } from '../shared/protocol'

const LIMIT = 2000

/**
 * Phone notifications this computer has already announced.
 *
 * Android reports a notification again every time its app re-posts or
 * refreshes it (an order that keeps nudging until it is dismissed), with the
 * same key. A notification is announced once per key and content: a re-post
 * that reads the same stays quiet even after it was dismissed and posted
 * again, or after this app restarts, while changed text or a new chat message
 * counts as new. Only hashes are kept, so no notification text reaches disk.
 */
export class SeenNotifications {
  private readonly seen: Set<string>

  constructor(
    saved: readonly string[] = [],
    private readonly save: (ids: string[]) => void = () => {},
  ) {
    this.seen = new Set(saved.slice(-LIMIT))
  }

  /** True the first time [notif] comes in from [phoneId] reading as it does now. */
  first(phoneId: string, notif: Notif): boolean {
    const id = createHash('sha256')
      .update(JSON.stringify([phoneId, notif.key, notif.title, notif.text, notif.messages?.at(-1)?.time ?? null]))
      .digest('base64url')
      .slice(0, 22)
    if (this.seen.has(id)) return false
    this.seen.add(id)
    // Sets keep insertion order, so the first entry is the oldest.
    if (this.seen.size > LIMIT) this.seen.delete(this.seen.values().next().value!)
    this.save([...this.seen])
    return true
  }
}
