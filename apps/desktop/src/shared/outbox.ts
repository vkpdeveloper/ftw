/**
 * Replies that wait for the phone: a reply to a notification or a text sent
 * while the phone was away. Each goes once, when the phone comes back, and is
 * taken out before it goes, so it is never sent twice. Only what surely never
 * reached the phone waits here ([neverSent]); a send cut off on its way might
 * have gone, so it is not tried again. Kept in memory: it does not outlive
 * the app.
 */

/** What core/peer.ts and main/index.ts say when there is no session to send on: nothing went out. */
export const NOT_CONNECTED = 'Phone is not connected'

export type HeldSend =
  | { t: 'notif.reply'; params: { key: string; text: string } }
  | { t: 'sms.send'; params: { address: string; body: string } }

export type Held = HeldSend & {
  id: string
  phoneId: string
  at: number
}

/** Whether a failed request surely never reached the phone, so sending it later cannot send it twice. */
export function neverSent(code: string, message: string): boolean {
  return code === 'failed' && message === NOT_CONNECTED
}

/** A send from a window, checked: only these two, with words in them. */
export function cleanHeldSend(value: unknown): HeldSend | null {
  if (!value || typeof value !== 'object') return null
  const { t, params } = value as { t?: unknown; params?: Record<string, unknown> }
  if (!params || typeof params !== 'object') return null
  const words = (v: unknown) => typeof v === 'string' && v.trim().length > 0
  if (t === 'notif.reply' && words(params.key) && words(params.text)) return { t, params: { key: String(params.key), text: String(params.text) } }
  if (t === 'sms.send' && words(params.address) && words(params.body)) return { t, params: { address: String(params.address), body: String(params.body) } }
  return null
}

/** The words of a held send. */
export const heldText = (held: HeldSend) => (held.t === 'notif.reply' ? held.params.text : held.params.body)

export class Outbox {
  private items: Held[] = []

  add(item: Held) {
    this.items.push(item)
  }

  /** Lets a held send go without sending it. False once it is on its way. */
  drop(id: string): boolean {
    const before = this.items.length
    this.items = this.items.filter((item) => item.id !== id)
    return this.items.length < before
  }

  /** What waits for [phoneId], oldest first. */
  list(phoneId: string): Held[] {
    return this.items.filter((item) => item.phoneId === phoneId)
  }

  /** Takes what waits for [phoneId] out, oldest first, to send it. */
  take(phoneId: string): Held[] {
    const due = this.items.filter((item) => item.phoneId === phoneId)
    this.items = this.items.filter((item) => item.phoneId !== phoneId)
    return due
  }

  /** Puts sends back that surely did not go, ahead of newer ones. */
  putBack(items: Held[]) {
    this.items = [...items, ...this.items.filter((item) => !items.some((i) => i.id === item.id))]
  }

  /** Forgets everything held for a phone that was unpaired. */
  forget(phoneId: string) {
    this.items = this.items.filter((item) => item.phoneId !== phoneId)
  }
}
