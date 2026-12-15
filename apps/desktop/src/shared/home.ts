/**
 * Home's words, lists and layout, kept pure so they can be tested: the phone
 * card's status line and battery chip, the Needs you groups for
 * notifications, and how Home fits its window without scrolling.
 */
import type { PathKind } from './bridge'
import type { DeepState, DeviceStatus, Notif } from './protocol'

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

/**
 * The one spelling of Wi-Fi in what people read, with a plain hyphen so it
 * copies and searches like the "Wi-Fi" people type and phones send.
 */
export const WIFI = 'Wi-Fi'

/** Why a relayed Tailscale route is the slower one: the tooltip on its status line. */
export const SLOWER_ROUTE_TIP = `Tailscale can't reach the phone directly, so it goes through a relay server and the phone screen may lag. On the same ${WIFI} it's faster.`

/** How the session runs, short: "Same Wi-Fi", "Tailscale (slower route)", "USB cable". */
export function routeShort(path: PathKind | null, relayed = false): string {
  if (path === 'usb') return 'USB cable'
  if (path === 'tailscale') return relayed ? 'Tailscale (slower route)' : 'Tailscale'
  if (path === 'lan') return `Same ${WIFI}`
  if (path === 'relay') return 'Relay'
  return 'Connected'
}

/** How the session runs, as a sentence start: "Connected on the same Wi-Fi". */
export function routeLong(path: PathKind | null, relayed = false): string {
  if (path === 'usb') return 'Connected by USB cable'
  if (path === 'tailscale') return relayed ? 'Connected over Tailscale (slower route)' : 'Connected over Tailscale'
  if (path === 'lan') return `Connected on the same ${WIFI}`
  if (path === 'relay') return 'Connected over the relay'
  return 'Connected'
}

export interface PillInput {
  name: string
  connected: boolean
  path: PathKind | null
  device?: Pick<DeviceStatus, 'battery' | 'charging'> | null
  /** The phone's profile, when it has more than the one. */
  profile?: string | null
}

/** The route in a word, for the title bar: "Wi-Fi", "Tailscale", "USB". */
function routeWord(path: PathKind | null): string | null {
  if (path === 'usb') return 'USB'
  if (path === 'tailscale') return 'Tailscale'
  if (path === 'lan') return WIFI
  if (path === 'relay') return 'Relay'
  return null
}

/** The phone in the title bar: "Nord 6 · Wi-Fi · 82%", "Nord 6 · away". */
export function phonePillText(p: PillInput): string {
  const parts = [p.name]
  if (!p.connected) parts.push('away')
  else {
    const route = routeWord(p.path)
    if (route) parts.push(route)
    if (p.device) parts.push(`${p.device.battery}%${p.device.charging ? ' charging' : ''}`)
  }
  if (p.profile) parts.push(p.profile)
  return parts.join(' · ')
}

/** What a screen reader says as the call card opens: "Incoming call from Sam". */
export function incomingCallLabel(name: string | null | undefined, number: string | null | undefined): string {
  return `Incoming call from ${name || number || 'an unknown number'}`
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

/** How long until the next dial: "8 s", or "3 min" from 90 s on, as waits now run to 15 minutes. */
export function retryWait(ms: number): string {
  const s = Math.max(1, Math.ceil(ms / 1000))
  return s < 90 ? `${s} s` : `${Math.ceil(s / 60)} min`
}

/**
 * How often a line about the phone has to be redrawn: each second only while
 * it counts down to the next try (away, with a try still to come), else each
 * minute while away ("since" times move by the minute), and never while
 * the phone is connected and [whenConnected] is null.
 */
export function awayTick(away: boolean, nextTry: number | null | undefined, now: number, whenConnected: number | null = null): number | null {
  if (!away) return whenConnected
  return nextTry != null && nextTry > now ? 1000 : 60_000
}

/** The phone card's top line. */
export function phoneStatusLine(s: StatusInput): string {
  if (!s.connected) {
    const since = s.lastSeen ? `Away since ${s.clock(s.lastSeen)}` : 'Away'
    if (s.nextTry == null || s.nextTry <= s.now) return `${since} · trying now`
    return `${since} · trying again in ${retryWait(s.nextTry - s.now)}`
  }
  if (s.sharing) return `Showing the phone screen · ${routeShort(s.path, s.relayed)}`
  const head = routeLong(s.path, s.relayed)
  if (s.needs && s.needs > 0) return `${head} · ${s.needs === 1 ? '1 thing needs' : `${s.needs} things need`} you`
  if (s.deepUntil) return `${head} · deep mode until ${s.clock(s.deepUntil)}`
  return head
}

/** Apps that show texts as notifications. Texts stay off Home (mostly carriers and banks); the Messages page has them. */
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

/** "7 new notifications", "1 new notification". */
export const newNotifsLine = (count: number) => (count === 1 ? '1 new notification' : `${count} new notifications`)

/** A code is worth showing for this long after it came. */
export const CODE_FRESH_MS = 10 * 60_000

export interface NeedsInput {
  call: boolean
  code: boolean
  failedSends: number
  notifGroups: number
}

/** Rows in Needs you: a call, a code, each failed send, the notifications. Texts are not among them. */
export function needsRows(n: NeedsInput): number {
  return (n.call ? 1 : 0) + (n.code ? 1 : 0) + n.failedSends + (n.notifGroups > 0 ? 1 : 0)
}

/** How tightly Home packs its cards: roomy as designed, short with slimmer rows, tiny with the least. */
export type HomeDensity = 'roomy' | 'short' | 'tiny'

export interface HomeLayout {
  /** One stack, Needs you beside Focus, or Needs you, Focus and Send and do side by side. */
  columns: 1 | 2 | 3
  density: HomeDensity
}

/** Widths of Home's content (inside its side padding) from which it splits into more columns. */
export const HOME_TWO_COLUMNS = 640
export const HOME_THREE_COLUMNS = 1180
/** Heights of Home's own box (the window under the title bar) under which it packs tighter. */
export const HOME_SHORT = 780
export const HOME_TINY = 600

/**
 * How Home lays itself out in a box of [width] by [height] CSS px, so it fits
 * without scrolling: wide windows put each part in its own column, narrow
 * ones stack two, short ones slim the cards down.
 */
export function homeLayout(width: number, height: number): HomeLayout {
  const columns = width >= HOME_THREE_COLUMNS ? 3 : width >= HOME_TWO_COLUMNS ? 2 : 1
  const density = height < HOME_TINY ? 'tiny' : height < HOME_SHORT ? 'short' : 'roomy'
  return { columns, density }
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

/**
 * What stays readable here while the phone is away; texts only from a phone
 * that shares them: its last hello listed them, or none came yet this run and
 * its build isn't known to leave them out ([unshared], shared/buildshares.ts).
 */
export function awayKeepsLine(features: readonly string[], unshared: readonly string[] = []): string {
  const texts = !unshared.includes('texts') && (features.includes('sms') || features.length === 0)
  const kept = [...(texts ? ['texts'] : []), 'calls', 'photos', 'lists']
  return `Your last ${kept.slice(0, -1).join(', ')} and ${kept[kept.length - 1]} stay readable.`
}

/**
 * How many notifications came in since [since], counted as Home counts them:
 * silent ones, the ones the phone's Do not disturb held, and [hide] (texts)
 * left out. Only ones posted after the phone went away count.
 */
export function arrivedSince(items: readonly Notif[], since: number, hide: ReadonlySet<string> = new Set()): number {
  return items.filter((n) => n.time >= since && !n.silent && !n.dndSilenced && !hide.has(n.pkg)).length
}

/** "Welcome back. 3 things came in while Pixel 9 was away."; null when nothing did. */
export function welcomeLine(count: number, name: string): string | null {
  if (count <= 0) return null
  return `Welcome back. ${count === 1 ? '1 thing' : `${count} things`} came in while ${name} was away.`
}

/**
 * A deep mode session seen running. [startedAt] and [endsAt] are on this
 * computer's clock (startedAt null when it can't be known); [sent] is what
 * the phone said, on its own clock, which tells one session from the next.
 */
export interface DeepSeen {
  startedAt: number | null
  endsAt: number | null
  sent: { startedAt: number | null; endsAt: number | null }
}

/** A session that just ended, for one line on Home. */
export interface DeepDone {
  minutes: number
  at: number
}

/** A session that ended longer ago than this (the phone was away) is not marked. */
export const DEEP_DONE_FRESH_MS = 2 * 60_000

/**
 * Follows the phone's deep mode from one state to the next and notices the
 * moment a session ends, on either device. The phone's clock may differ from
 * this one's, so only spans are taken from it (its planned length, end minus
 * start) and every moment is on this computer's clock. A session seen
 * starting here ([watched], the state before was known) began now; one found
 * running on connect began as far back as the phone's `startedAt` says, held
 * within its planned length. An older phone sends no `startedAt`, so a
 * session of its found running has no known start and gets no line. It ends
 * at the earlier of now and its planned end.
 */
export function followDeep(
  seen: DeepSeen | null,
  state: Pick<DeepState, 'active' | 'endsAt' | 'startedAt'> | null,
  now: number,
  watched = true,
): { seen: DeepSeen | null; done: DeepDone | null } {
  if (state?.active) {
    const sentEnd = finite(state.endsAt)
    const rawStart = finite(state.startedAt)
    const sentStart = rawStart !== null && (sentEnd === null || rawStart <= sentEnd) ? rawStart : null
    const sent = { startedAt: sentStart, endsAt: sentEnd }
    const planned = sentStart !== null && sentEnd !== null ? sentEnd - sentStart : null
    const same = seen && (sentStart !== null && seen.sent.startedAt !== null ? sentStart === seen.sent.startedAt : sentEnd === seen.sent.endsAt)
    if (same) {
      // Same session; a newer phone's end may have moved.
      const endsAt = planned !== null && seen.startedAt !== null ? seen.startedAt + planned : seen.endsAt
      return { seen: { startedAt: seen.startedAt, endsAt, sent }, done: null }
    }
    let startedAt: number | null = null
    if (watched) startedAt = now
    else if (sentStart !== null) startedAt = now - Math.min(Math.max(0, now - sentStart), planned ?? Infinity)
    let endsAt: number | null = null
    if (startedAt !== null && planned !== null) endsAt = startedAt + planned
    else if (startedAt !== null && sentEnd !== null) endsAt = startedAt + usualLength(sentEnd - now)
    return { seen: { startedAt, endsAt, sent }, done: null }
  }
  if (!seen) return { seen: null, done: null }
  if (seen.startedAt === null) return { seen: null, done: null }
  const end = seen.endsAt !== null ? Math.min(now, seen.endsAt) : now
  const minutes = Math.round((end - seen.startedAt) / 60_000)
  return { seen: null, done: minutes >= 1 && now - end <= DEEP_DONE_FRESH_MS ? { minutes, at: now } : null }
}

function finite(value: number | undefined): number | null {
  return typeof value === 'number' && Number.isFinite(value) ? value : null
}

/**
 * An older phone's session seen starting here: how long it runs, from what
 * its end says is left. A usual length within a couple of minutes of that is
 * taken (the two clocks may differ a little); otherwise what is left.
 */
function usualLength(leftMs: number): number {
  const left = Math.max(0, leftMs)
  const usual = DEEP_LENGTHS.map((m) => m * 60_000).find((l) => Math.abs(l - left) <= DEEP_DONE_FRESH_MS)
  return usual ?? left
}

/** "50 min of deep work.", as the phone says it when a session is saved. */
export function deepDoneLine(minutes: number): string {
  return `${minutes} min of deep work.`
}
