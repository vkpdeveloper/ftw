import type { Notif } from './protocol'
import type { View } from './bridge'

/**
 * The optional fields a newer phone adds to `notif.posted` (see
 * docs/companion-protocol.md, Richer notifications). Every one may be
 * missing, so anything built on them falls back to the plain notification.
 */
export interface RichFields {
  /** `notif.open` opens it on the phone. */
  canOpen?: boolean
  subText?: string
  category?: string
  /** The app's accent, `#RRGGBB`. */
  color?: string
  /** BigPicture image id for `notif.image`. */
  picture?: string
  /** The large icon, usually the sender's photo. */
  avatar?: string
  progress?: { value: number; max: number; indeterminate: boolean }
  conversation?: { id: string; title?: string; group: boolean }
  messages?: RichMessage[]
  actions: RichAction[]
  /** Ready-made answers, sent like a typed reply. */
  replies?: string[]
  /** Each line of a bundled notification (InboxStyle), only from the phone's history (`notif.history`). */
  lines?: string[]
}

export interface RichMessage {
  sender: string
  text: string
  time: number
  me?: boolean
  avatar?: string
  picture?: string
}

export type Semantic =
  | 'reply'
  | 'mark_read'
  | 'mark_unread'
  | 'delete'
  | 'archive'
  | 'mute'
  | 'unmute'
  | 'thumbs_up'
  | 'thumbs_down'
  | 'call'
  | 'mark_conversation_as_priority'
  | 'conversation_is_phishing'

export interface RichAction {
  id: string
  title: string
  semantic?: Semantic
}

export type RichNotif = Omit<Notif, 'messages' | 'actions'> & RichFields

export const rich = (notif: Notif): RichNotif => notif as RichNotif

/** Where a notification can be opened from the computer. */
export type OpenWhere = 'phone' | 'app' | 'link'

/**
 * The computer's side of a phone app: its web app, a desktop app's link
 * scheme when one is installed, or a CalmOS page that already does the job.
 */
export interface Counterpart {
  name: string
  url?: string
  /** Opened instead of [url] when an app on this computer handles it. */
  scheme?: string
  view?: View
}

const web = (name: string, url: string, scheme?: string): Counterpart => ({ name, url, scheme })

/** Android package to its counterpart here. Only apps with a stable home on the computer. */
export const COUNTERPARTS: Record<string, Counterpart> = {
  'com.google.android.gm': web('Gmail', 'https://mail.google.com/'),
  'com.microsoft.office.outlook': web('Outlook', 'https://outlook.office.com/mail/'),
  'com.Slack': web('Slack', 'https://app.slack.com/client', 'slack://open'),
  'com.whatsapp': web('WhatsApp', 'https://web.whatsapp.com/', 'whatsapp://'),
  'com.whatsapp.w4b': web('WhatsApp', 'https://web.whatsapp.com/', 'whatsapp://'),
  'org.telegram.messenger': web('Telegram', 'https://web.telegram.org/', 'tg://'),
  'com.discord': web('Discord', 'https://discord.com/app', 'discord://'),
  'com.microsoft.teams': web('Teams', 'https://teams.microsoft.com/', 'msteams://'),
  'com.google.android.apps.dynamite': web('Google Chat', 'https://chat.google.com/'),
  'com.google.android.calendar': web('Calendar', 'https://calendar.google.com/'),
  'com.google.android.apps.docs': web('Drive', 'https://drive.google.com/'),
  'com.facebook.orca': web('Messenger', 'https://www.messenger.com/'),
  'com.instagram.android': web('Instagram', 'https://www.instagram.com/'),
  'com.linkedin.android': web('LinkedIn', 'https://www.linkedin.com/notifications/'),
  'com.twitter.android': web('X', 'https://x.com/notifications'),
  'com.github.android': web('GitHub', 'https://github.com/notifications'),
  'notion.id': web('Notion', 'https://www.notion.so/', 'notion://'),
  'com.spotify.music': web('Spotify', 'https://open.spotify.com/', 'spotify:'),
  'us.zoom.videomeetings': web('Zoom', 'https://zoom.us/', 'zoommtg://'),
  'com.reddit.frontpage': web('Reddit', 'https://www.reddit.com/'),
  'com.google.android.youtube': web('YouTube', 'https://www.youtube.com/'),
  'com.google.android.apps.messaging': { name: 'Messages', view: 'messages' },
  'com.samsung.android.messaging': { name: 'Messages', view: 'messages' },
  'com.google.android.dialer': { name: 'Calls', view: 'calls' },
  'com.samsung.android.dialer': { name: 'Calls', view: 'calls' },
}

/** The counterpart of [notif]'s app; a CalmOS page only when this phone offers it. */
export function counterpartOf(notif: Pick<Notif, 'pkg'>, features: readonly string[] = []): Counterpart | null {
  const found = COUNTERPARTS[notif.pkg]
  if (!found) return null
  if (found.view === 'messages' && !features.includes('sms')) return null
  if (found.view === 'calls' && !features.includes('calls')) return null
  return found
}

const URL_IN_TEXT = /\bhttps?:\/\/[^\s<>"')\]]+/i

/** The first web link written in the notification, cleaned of trailing punctuation. Null when there is none. */
export function linkIn(notif: Pick<RichNotif, 'title' | 'text' | 'messages'>): string | null {
  const messages = Array.isArray(notif.messages) ? notif.messages : []
  const texts = [notif.text, notif.title, ...messages.map((m) => m?.text).reverse()]
  for (const text of texts) {
    if (typeof text !== 'string') continue
    const found = text.match(URL_IN_TEXT)?.[0]?.replace(/[.,;:!?]+$/, '')
    if (!found) continue
    try {
      const url = new URL(found)
      if (url.protocol === 'https:' || url.protocol === 'http:') return url.toString()
    } catch {
      // Not a link after all.
    }
  }
  return null
}

/** 64 KB of bytes as base64. */
const MAX_IMAGE_BASE64 = Math.ceil((64 * 1024) / 3) * 4

/**
 * The phone's `data` as a data URL, only when it is plain base64 of a PNG or
 * JPEG within the protocol's 64 KB. Anything else (another type such as SVG,
 * stray characters, an oversized blob) is no picture.
 */
export function imageDataUrl(data: unknown): string | null {
  if (typeof data !== 'string' || !data || data.length > MAX_IMAGE_BASE64) return null
  if (!/^[A-Za-z0-9+/]+={0,2}$/.test(data)) return null
  const type = data.startsWith('iVBORw0KGgo') ? 'image/png' : data.startsWith('/9j/') ? 'image/jpeg' : null
  return type ? `data:${type};base64,${data}` : null
}

/** A link's site for a button label, without `www.`. */
export const siteOf = (url: string) => {
  try {
    return new URL(url).hostname.replace(/^www\./, '')
  } catch {
    return url
  }
}

/** The answers a quick reply chip may send: the phone's own, never more than three. */
export const quickReplies = (notif: RichNotif) =>
  notif.canReply && Array.isArray(notif.replies) ? notif.replies.filter((r) => typeof r === 'string' && r.trim()).slice(0, 3) : []

/** What a banner for a phone notification carries beyond its title and text. */
export interface RichBanner {
  phoneId: string
  notif: RichNotif
  /** The computer app's name for Open in, or null when there is none. */
  counterpart: string | null
  /** A web link written in the notification. */
  link: string | null
  /** This computer's Pictures from notifications switch. */
  pictures: boolean
}

/**
 * Groups for the Notifications page: one per app, newest first, keeping the
 * phone's order inside each. A conversation stays one row; the app header
 * collects them.
 */
export function groupByApp<T extends Pick<Notif, 'pkg' | 'time'>>(items: readonly T[]): { pkg: string; items: T[] }[] {
  const groups = new Map<string, { pkg: string; items: T[]; newest: number }>()
  for (const item of items) {
    const group = groups.get(item.pkg)
    if (group) {
      group.items.push(item)
      group.newest = Math.max(group.newest, item.time)
    } else groups.set(item.pkg, { pkg: item.pkg, items: [item], newest: item.time })
  }
  return [...groups.values()]
    .sort((a, b) => b.newest - a.newest)
    .map(({ pkg, items: grouped }) => ({ pkg, items: grouped }))
}
