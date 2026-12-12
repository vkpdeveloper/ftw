/**
 * Home's words and lists, kept pure so they can be tested: the phone card's
 * status line and battery chip, and the Needs you groups for notifications
 * and texts.
 */
import type { PathKind } from './bridge'
import type { DeviceStatus, Notif, SmsThread } from './protocol'

/** At or under this, a phone that is not charging shows its battery in amber. */
export const LOW_BATTERY = 20

export function batteryLow(device: Pick<DeviceStatus, 'battery' | 'charging'> | null | undefined): boolean {
  return !!device && !device.charging && device.battery <= LOW_BATTERY
}

/** "Battery 82%, charging", "Battery 14%, not charging" when low, else "Battery 64%". */
export function batteryLine(device: Pick<DeviceStatus, 'battery' | 'charging'>): string {
  if (device.charging) return `Battery ${device.battery}%, charging`
  return batteryLow(device) ? `Battery ${device.battery}%, not charging` : `Battery ${device.battery}%`
}

/** How the session runs, short: "Same Wi‑Fi, direct", "Tailscale, relayed", "USB cable". */
export function routeShort(path: PathKind | null, relayed = false): string {
  if (path === 'usb') return 'USB cable'
  if (path === 'tailscale') return relayed ? 'Tailscale, relayed' : 'Tailscale, direct'
  if (path === 'lan') return 'Same Wi‑Fi, direct'
  return 'Connected'
}

/** How the session runs, as a sentence start: "Connected on the same Wi‑Fi, direct". */
export function routeLong(path: PathKind | null, relayed = false): string {
  if (path === 'usb') return 'Connected by USB cable'
  if (path === 'tailscale') return relayed ? 'Connected over Tailscale, relayed' : 'Connected over Tailscale, direct'
  if (path === 'lan') return 'Connected on the same Wi‑Fi, direct'
  return 'Connected'
}

export interface StatusInput {
  connected: boolean
  path: PathKind | null
  relayed?: boolean
  /** The phone screen window shows the phone now. */
  sharing?: boolean
  /** Rows in Needs you. */
  needs?: number
  /** Deep mode runs until then. */
  deepUntil?: number | null
  lastSeen?: number | null
  /** While away: when the next dial is due; null while one is under way. */
  nextTry?: number | null
  now: number
  /** "4:12 PM": the clock as the person reads it. */
  clock: (time: number) => string
}

/** The phone card's top line. */
export function phoneStatusLine(s: StatusInput): string {
  if (!s.connected) {
    const since = s.lastSeen ? `Away since ${s.clock(s.lastSeen)}` : 'Away'
    if (s.nextTry == null || s.nextTry <= s.now) return `${since} · trying now`
    return `${since} · trying again in ${Math.ceil((s.nextTry - s.now) / 1000)} s`
  }
  if (s.sharing) return `Showing the phone screen · ${routeShort(s.path, s.relayed)}`
  const head = routeLong(s.path, s.relayed)
  if (s.needs && s.needs > 0) return `${head} · ${s.needs === 1 ? '1 thing needs' : `${s.needs} things need`} you`
  if (s.deepUntil) return `${head} · deep mode until ${s.clock(s.deepUntil)}`
  return head
}

/** Apps that show texts as notifications: their groups step aside while unread texts show on their own. */
export const TEXT_APPS = new Set([
  'com.google.android.apps.messaging',
  'com.android.mms',
  'com.android.messaging',
  'com.samsung.android.messaging',
  'com.oneplus.mms',
])

/** One app's notifications, as Home shows them: the newest on top, how many in all. */
export interface NotifGroup {
  pkg: string
  appName: string
  count: number
  newest: Notif
  /** The newest one that takes a reply, if any. */
  replyTo: Notif | null
  time: number
}

/**
 * Notifications grouped by app, newest group first. Silent ones (ongoing,
 * low priority) and the ones the phone's Do not disturb held stay on the
 * Notifications page only. [hide] leaves out apps shown some other way.
 */
export function notifGroups(items: readonly Notif[], hide: ReadonlySet<string> = new Set()): NotifGroup[] {
  const groups = new Map<string, Notif[]>()
  for (const item of items) {
    if (item.silent || item.dndSilenced || hide.has(item.pkg)) continue
    const list = groups.get(item.pkg)
    if (list) list.push(item)
    else groups.set(item.pkg, [item])
  }
  return [...groups.entries()]
    .map(([pkg, list]) => {
      const sorted = [...list].sort((a, b) => b.time - a.time)
      const newest = sorted[0]
      return {
        pkg,
        appName: newest.appName || pkg,
        count: list.length,
        newest,
        replyTo: sorted.find((n) => n.canReply) ?? null,
        time: newest.time,
      }
    })
    .sort((a, b) => b.time - a.time)
}

/** One line under a notification group: its newest title and text, or the last message of a conversation. */
export function notifPreview(n: Pick<Notif, 'title' | 'text' | 'messages'>): { title: string; text: string } {
  const last = n.messages?.length ? n.messages[n.messages.length - 1] : null
  if (last) return { title: n.title || last.sender, text: last.text }
  return { title: n.title, text: n.text }
}

/** Unread text threads, newest first: one row per person or group. */
export function unreadThreads(threads: readonly SmsThread[]): SmsThread[] {
  return threads.filter((t) => t.unread).sort((a, b) => b.time - a.time)
}

/** "2 unread texts", "1 unread text". */
export const unreadTextsLine = (count: number) => (count === 1 ? '1 unread text' : `${count} unread texts`)

/** "7 new notifications", "1 new notification". */
export const newNotifsLine = (count: number) => (count === 1 ? '1 new notification' : `${count} new notifications`)

/** A code is worth showing for this long after it came. */
export const CODE_FRESH_MS = 10 * 60_000

export interface NeedsInput {
  call: boolean
  code: boolean
  unreadTexts: number
  failedSends: number
  notifGroups: number
}

/** Rows in Needs you: a call, a code, the texts, each failed send, the notifications. */
export function needsRows(n: NeedsInput): number {
  return (n.call ? 1 : 0) + (n.code ? 1 : 0) + (n.unreadTexts > 0 ? 1 : 0) + n.failedSends + (n.notifGroups > 0 ? 1 : 0)
}

/** The first letter of a name for a round badge, or # for a number. */
export function initialOf(name: string): string {
  const letter = [...name.trim()].find((c) => /\p{L}/u.test(c))
  return letter ? letter.toUpperCase() : '#'
}

/** The lengths deep mode starts with, in minutes. */
export const DEEP_LENGTHS = [25, 50, 90] as const

/**
 * How long a deep session runs in all, for its progress bar: the phone sends
 * only its end, so the shortest usual length that still holds what is left
 * stands in; a longer one is taken as it is.
 */
export function deepSpanMs(leftMs: number): number {
  const left = Math.max(0, leftMs)
  const fit = DEEP_LENGTHS.find((m) => m * 60_000 >= left)
  return fit ? fit * 60_000 : left
}
