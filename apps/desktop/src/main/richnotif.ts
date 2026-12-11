import { app, shell } from 'electron'
import type { Notif } from '../shared/protocol'
import type { View } from '../shared/bridge'
import { counterpartOf, imageDataUrl, linkIn, rich, type OpenWhere, type RichBanner } from '../shared/richnotif'
import type { PhoneLink } from './link'

const IMAGE_TIMEOUT_MS = 8000
/** Pictures kept in memory only: notification pictures are private and never written to disk. */
const KEEP_IMAGES = 120
const MAX_ID = 512

const images = new Map<string, Promise<string | null>>()

/**
 * A notification's picture or sender photo as a data URL, asked of the phone
 * once and then kept in memory for the run. Null when the phone no longer has
 * it, which the windows show as no picture.
 */
export function notifImage(link: PhoneLink, key: string, imageId: string): Promise<string | null> {
  if (typeof key !== 'string' || typeof imageId !== 'string' || !key || !imageId || key.length > MAX_ID || imageId.length > MAX_ID) {
    return Promise.resolve(null)
  }
  const id = `${link.phone.id}\n${key}\n${imageId}`
  const kept = images.get(id)
  if (kept) {
    // Most recently used goes to the end, so the oldest leave first.
    images.delete(id)
    images.set(id, kept)
    return kept
  }
  const peer = link.peer
  if (!peer) return Promise.resolve(null)
  const job = peer
    .request('notif.image', { key, imageId }, { timeoutMs: IMAGE_TIMEOUT_MS })
    .then((reply) => imageDataUrl(reply.data))
    .catch(() => null)
  images.set(id, job)
  // A miss is not kept, so it is asked again next time.
  void job.then((url) => url ?? images.delete(id))
  while (images.size > KEEP_IMAGES) images.delete(images.keys().next().value!)
  return job
}

/** Asks for a notification's pictures ahead, so a banner shows them as it slides in. */
export function warmNotifImages(link: PhoneLink, notif: Notif, pictures: boolean) {
  // Sender photos are pictures too: with the switch off, nothing is asked of the phone.
  if (!pictures) return
  const r = rich(notif)
  const messages = Array.isArray(r.messages) ? r.messages : []
  const ids = [r.avatar, ...messages.slice(-3).map((m) => m?.avatar), r.picture, messages.at(-1)?.picture]
  for (const id of new Set(ids)) if (typeof id === 'string' && id) void notifImage(link, notif.key, id)
}

/** What the banner window needs beyond the plain banner. */
export function richBanner(link: PhoneLink, notif: Notif, pictures: boolean): RichBanner {
  warmNotifImages(link, notif, pictures)
  return {
    phoneId: link.phone.id,
    notif: rich(notif),
    counterpart: counterpartOf(notif, link.live.features)?.name ?? null,
    link: linkIn(rich(notif)),
    pictures,
  }
}

/**
 * Opens a notification on the phone (`notif.open`), in its app on this
 * computer, or the link written in it. [showView] opens a CalmOS page for
 * apps CalmOS already covers, such as texts. True when it opened.
 */
export async function openNotif(link: PhoneLink, key: string, where: OpenWhere, showView: (view: View) => void): Promise<boolean> {
  // Only a notification the phone is showing here now, so the windows cannot name any other key.
  const notif = typeof key === 'string' ? link.live.notifications.find((n) => n.key === key) : undefined
  if (!notif) return false
  if (where === 'phone') {
    if (!link.peer || !rich(notif).canOpen) return false
    await link.peer.request('notif.open', { key: notif.key })
    return true
  }
  if (where === 'link') {
    const url = linkIn(rich(notif))
    if (!url) return false
    await shell.openExternal(url)
    return true
  }
  if (where !== 'app') return false
  const counterpart = counterpartOf(notif, link.live.features)
  if (!counterpart) return false
  if (counterpart.view) {
    showView(counterpart.view)
    return true
  }
  const target = counterpart.scheme && app.getApplicationNameForProtocol(counterpart.scheme) ? counterpart.scheme : counterpart.url
  if (!target) return false
  await shell.openExternal(target)
  return true
}

/** Drops a phone's pictures from memory, as when it is unpaired. */
export function forgetNotifImages(phoneId: string) {
  for (const id of [...images.keys()]) if (id.startsWith(`${phoneId}\n`)) images.delete(id)
}
