import { app, shell } from 'electron'
import type { Notif } from '../shared/protocol'
import type { View } from '../shared/bridge'
import { counterpartOf, linkIn, rich, type OpenWhere, type RichBanner } from '../shared/richnotif'
import type { PhoneLink } from './link'

const IMAGE_TIMEOUT_MS = 8000
/** Pictures kept in memory only: notification pictures are private and never written to disk. */
const KEEP_IMAGES = 120

const images = new Map<string, Promise<string | null>>()

const imageType = (base64: string) => (base64.startsWith('iVBOR') ? 'image/png' : 'image/jpeg')

/**
 * A notification's picture or sender photo as a data URL, asked of the phone
 * once and then kept in memory for the run. Null when the phone no longer has
 * it, which the windows show as no picture.
 */
export function notifImage(link: PhoneLink, key: string, imageId: string): Promise<string | null> {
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
    .then((reply) => (typeof reply.data === 'string' && reply.data ? `data:${imageType(reply.data)};base64,${reply.data}` : null))
    .catch(() => null)
  images.set(id, job)
  // A miss is not kept, so it is asked again next time.
  void job.then((url) => url ?? images.delete(id))
  while (images.size > KEEP_IMAGES) images.delete(images.keys().next().value!)
  return job
}

/** Asks for a notification's pictures ahead, so a banner shows them as it slides in. */
export function warmNotifImages(link: PhoneLink, notif: Notif, pictures: boolean) {
  const r = rich(notif)
  const ids = [r.avatar, ...(r.messages ?? []).slice(-3).map((m) => m.avatar)]
  if (pictures) ids.push(r.picture, (r.messages ?? []).at(-1)?.picture)
  for (const id of new Set(ids)) if (id) void notifImage(link, notif.key, id)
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
  if (where === 'phone') {
    if (!link.peer) return false
    await link.peer.request('notif.open', { key })
    return true
  }
  const notif = link.live.notifications.find((n) => n.key === key)
  if (!notif) return false
  if (where === 'link') {
    const url = linkIn(rich(notif))
    if (!url) return false
    await shell.openExternal(url)
    return true
  }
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
