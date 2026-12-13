import type { OsName, PathKind } from '../shared/bridge'
import type { CallLogEntry, CallState, DeepState, DeviceStatus, Feature, MediaState, Otp, Photo, PhoneApp, ProfileState, RequestType, ScreenTimeDay, SmsThread, SyncItem, SyncKind } from '../shared/protocol'
import { CODE_FRESH_MS, numberKey, RING_SHOWN_MS, type BarCall, type BarContact, type BarData, type BarGlance, type BarPhone, type BarReplyable, type BarThread } from '../shared/bar'
import { cleanBarKeys, type BarKey } from '../shared/barkeys'
import { cleanBarAction } from './barrun'
import { changeMemory, cleanMemory, emptyMemory, prune, type MemoryChange, type PaletteMemory } from '../shared/palette'
import type { Rates } from '../shared/barcalc'

/** What the store needs of a phone's live state: a PhoneLink's live part fits. */
export interface LiveSource {
  id: string
  name: string
  connected: boolean
  path: PathKind | null
  relayed: boolean
  lastSeen: number | null
  nextTry: number | null
  features: Feature[]
  device: DeviceStatus | null
  deep: DeepState | null
  media: MediaState | null
  profile: ProfileState | null
  otp: Otp | null
  call: CallState | null
  notifications: number
  /** Notifications in the shade now that take a reply, newest first. */
  replies?: BarReplyable[]
  sync: Partial<Record<SyncKind, { items: SyncItem[]; at: number }>>
}

/** What the store keeps on disk (userData/bar.json): the bar's memory, the keys given to rows and, per phone, what it listed last. */
export interface BarFile {
  memory: PaletteMemory
  features: Record<string, Feature[]>
  keys: BarKey[]
}

export function cleanBarFile(raw: unknown): BarFile {
  const file = (raw && typeof raw === 'object' ? raw : {}) as Partial<BarFile>
  const features: Record<string, Feature[]> = {}
  if (file.features && typeof file.features === 'object') {
    for (const [id, list] of Object.entries(file.features)) if (Array.isArray(list)) features[id] = list.filter((f): f is Feature => typeof f === 'string')
  }
  return { memory: cleanMemory(file.memory), features, keys: cleanBarKeys(file.keys, cleanBarAction) }
}

/** Answers per phone that the bar searches. */
interface Kept {
  apps?: PhoneApp[]
  chats?: { id: string; title: string; updated: number }[]
  lastPhoto?: { id: string; name: string; time: number }
  screenTime?: BarData['screenTime']
  /** contacts.list's last whole list and its revision; kept on disk with the other answers (main/cache.ts). */
  contacts?: { rev: string; list: BarContact[] }
  /** calllog.list's newest calls, one per number (full build). */
  calls?: BarCall[]
  /** sms.threads (full build). */
  threads?: BarThread[]
}

/** The bar's lists are capped, so the index stays small whatever the phone holds. */
const CAP = { apps: 600, chats: 300, notes: 800, tasks: 800, habits: 100, contacts: 5000, calls: 60, threads: 300 }
/** device.glance is asked again when the bar opens after this. */
export const GLANCE_FRESH_MS = 60_000
/** The torch's state from the last system.run is trusted this long. */
const TORCH_KNOWN_MS = 15 * 60_000

/** A contacts.list list as the bar keeps it: only the fields it may have; past the cap, starred and often-called ones stay. */
export function cleanContacts(raw: unknown[]): BarContact[] {
  const list: BarContact[] = []
  for (const item of raw) {
    const c = item as Record<string, unknown> | null
    if (!c || typeof c.id !== 'string' || typeof c.name !== 'string' || !Array.isArray(c.numbers)) continue
    const numbers = c.numbers.filter((n): n is string => typeof n === 'string' && n.trim() !== '').slice(0, 20)
    if (!numbers.length) continue
    list.push({
      id: c.id,
      name: c.name.slice(0, 200),
      numbers,
      starred: c.starred === true,
      ...(typeof c.timesContacted === 'number' && c.timesContacted > 0 ? { times: c.timesContacted } : {}),
      ...(typeof c.lastContacted === 'number' && c.lastContacted > 0 ? { last: c.lastContacted } : {}),
    })
  }
  if (list.length <= CAP.contacts) return list
  const order = new Map(list.map((c, i) => [c, i]))
  const rank = (c: BarContact) => (c.starred ? 1e9 : 0) + (c.times ?? 0)
  return [...list]
    .sort((a, b) => rank(b) - rank(a) || order.get(a)! - order.get(b)!)
    .slice(0, CAP.contacts)
    .sort((a, b) => order.get(a)! - order.get(b)!)
}

/** A calllog.list answer as the bar keeps it: the newest call per number, newest first; private numbers left out. */
export function cleanCalls(raw: unknown[]): BarCall[] {
  const out: BarCall[] = []
  const seen = new Set<string>()
  const calls = raw.filter((c): c is CallLogEntry => !!c && typeof (c as CallLogEntry).number === 'string' && typeof (c as CallLogEntry).time === 'number')
  for (const c of [...calls].sort((a, b) => b.time - a.time)) {
    const number = c.number.trim()
    const key = numberKey(number)
    if (c.hidden || !key || seen.has(key)) continue
    seen.add(key)
    const name = typeof c.name === 'string' && c.name.trim() ? c.name.trim().slice(0, 200) : undefined
    out.push({ number: number.slice(0, 60), type: c.type, time: c.time, ...(name ? { name } : {}) })
    if (out.length >= CAP.calls) break
  }
  return out
}

/** An sms.threads answer as the bar keeps it, newest first. */
export function cleanThreads(raw: unknown[]): BarThread[] {
  const out: BarThread[] = []
  for (const item of raw) {
    const t = item as SmsThread | null
    if (!t || (typeof t.threadId !== 'string' && typeof t.threadId !== 'number') || typeof t.address !== 'string') continue
    const names = Array.isArray(t.names) ? t.names.filter((n) => typeof n === 'string' && n.trim()) : []
    const name = typeof t.name === 'string' && t.name.trim() ? t.name.trim() : t.group && names.length ? names.join(', ') : undefined
    out.push({
      threadId: String(t.threadId),
      address: t.address.slice(0, 300),
      snippet: typeof t.snippet === 'string' ? t.snippet.slice(0, 300) : '',
      time: typeof t.time === 'number' ? t.time : 0,
      unread: t.unread === true,
      ...(name ? { name: name.slice(0, 200) } : {}),
      ...(t.group ? { group: true } : {}),
    })
  }
  return out.sort((a, b) => b.time - a.time).slice(0, CAP.threads)
}

const str = (item: SyncItem, key: string) => (typeof item[key] === 'string' ? (item[key] as string) : '')

/** Today as a screen time day: YYYY-MM-DD on this computer's clock. */
export function localDay(now: number): string {
  const d = new Date(now)
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`
}

/** Today's screen time from a screentime.days answer: its total and top three apps. Null without today. */
export function todayScreenTime(days: ScreenTimeDay[], now: number, at: number): BarData['screenTime'] {
  const today = localDay(now)
  const day = days.find((d) => d.date === today)
  if (!day) return null
  const apps = [...day.apps].filter((a) => a.minutes > 0).sort((a, b) => b.minutes - a.minutes)
  return { minutes: apps.reduce((sum, a) => sum + a.minutes, 0), top: apps.slice(0, 3).map((a) => ({ label: a.label, minutes: a.minutes })), at }
}

/**
 * The phone mirror store: one object for the bar, built from what this
 * computer already gets from the phone (its live state, the lists answers
 * main keeps, the synced lists) and the bar's own memory. Sent to the bar
 * window as one message a moment after the last change, so the bar rebuilds
 * its index off the keystroke path.
 */
export class BarMirror {
  private kept = new Map<string, Kept>()
  private file: BarFile
  /** When each phone's device status and media state last changed. */
  private deviceAt = new Map<string, number>()
  private mediaAt = new Map<string, number>()
  private lastDevice = new Map<string, DeviceStatus | null>()
  private lastMedia = new Map<string, MediaState | null>()
  private ringingSince = 0
  private timer: ReturnType<typeof setTimeout> | null = null
  private lastSent = ''
  private ringTimer: ReturnType<typeof setTimeout> | undefined
  /** device.glance per phone, in memory only. */
  private glances = new Map<string, BarGlance>()
  private torches = new Map<string, { on: boolean; at: number }>()
  /** Goes up whenever the kept contacts, calls or threads change, so a send compares this instead of the whole lists. */
  private contactsVersion = 0

  constructor(
    private readonly os: OsName,
    raw: unknown,
    private readonly hooks: {
      /** The phone the bar acts on. */
      live: () => LiveSource | null
      rates: () => Rates | null
      /** Sends the data to the bar window, if it is there. */
      send: (data: BarData) => void
      /** The file changed: written in the background. */
      save: () => void
      /** Search contacts from the bar is on; while off, no contacts are kept. */
      contactsOn?: () => boolean
      now?: () => number
    },
    private readonly delayMs = 250,
  ) {
    this.file = cleanBarFile(raw)
    this.file.memory = prune(this.file.memory, this.now())
  }

  private now() {
    return this.hooks.now?.() ?? Date.now()
  }

  private contactsOn() {
    return this.hooks.contactsOn?.() ?? true
  }

  /** What bar.json holds. */
  get saved(): BarFile {
    return this.file
  }

  get memory(): PaletteMemory {
    return this.file.memory
  }

  /** Something the bar shows changed: it gets new data a moment later, once for a burst of changes. */
  changed() {
    this.timer ??= setTimeout(() => {
      this.timer = null
      this.send(false)
    }, this.delayMs)
  }

  /** Sends now, as when the bar window has just loaded. */
  sendNow() {
    if (this.timer) clearTimeout(this.timer)
    this.timer = null
    this.send(true)
  }

  /** Sends the data, unless it is what the bar has already: most state changes (a transfer's progress) are not the bar's. */
  private send(always: boolean) {
    const data = this.data()
    const { contacts: _contacts, calls: _calls, threads: _threads, ...rest } = data
    const key = `${this.contactsVersion}:${data.contacts.length}:${JSON.stringify(rest)}`
    if (!always && key === this.lastSent) return
    this.lastSent = key
    this.hooks.send(data)
  }

  /** A phone answer, from any window or from the store's own asks: the lists the bar searches are taken from it. */
  answer(phoneId: string, t: RequestType, params: unknown, data: unknown, at = this.now()) {
    const reply = (data ?? {}) as Record<string, unknown>
    const kept = this.kept.get(phoneId) ?? {}
    switch (t) {
      case 'apps.list':
        if (!Array.isArray(reply.apps)) return
        kept.apps = (reply.apps as PhoneApp[])
          .filter((a) => a && typeof a.pkg === 'string' && typeof a.label === 'string')
          .slice(0, CAP.apps)
          .map((a) => ({ pkg: a.pkg, label: a.label }))
        break
      case 'chats.list':
        if (!Array.isArray(reply.chats)) return
        kept.chats = (reply.chats as { id: unknown; title: unknown; updated: unknown }[])
          .filter((c) => c && typeof c.id === 'string')
          .map((c) => ({ id: c.id as string, title: typeof c.title === 'string' ? c.title : '', updated: typeof c.updated === 'number' ? c.updated : 0 }))
          .sort((a, b) => b.updated - a.updated)
          .slice(0, CAP.chats)
        break
      case 'photos.recent': {
        // Only a list from the newest photo on says which is the last one.
        if ((params as { before?: unknown } | undefined)?.before !== undefined || !Array.isArray(reply.photos)) return
        const photo = (reply.photos as Photo[]).find((p) => p && typeof p.id === 'string' && p.kind !== 'video')
        if (!photo) return
        kept.lastPhoto = { id: photo.id, name: photo.name, time: photo.time }
        break
      }
      case 'screentime.days':
        if (!Array.isArray(reply.days)) return
        kept.screenTime = todayScreenTime(reply.days as ScreenTimeDay[], this.now(), at) ?? kept.screenTime
        break
      case 'contacts.list':
        // "unchanged" says the list kept here is still current.
        if (!this.contactsOn() || reply.unchanged === true || typeof reply.rev !== 'string' || !Array.isArray(reply.contacts)) return
        kept.contacts = { rev: reply.rev, list: cleanContacts(reply.contacts) }
        this.contactsVersion++
        break
      case 'calllog.list': {
        // Only a list from the newest call on says what is recent.
        const p = (params ?? {}) as { before?: unknown; after?: unknown }
        if (p.before !== undefined || p.after !== undefined || !Array.isArray(reply.calls)) return
        kept.calls = cleanCalls(reply.calls)
        this.contactsVersion++
        break
      }
      case 'sms.threads':
        if (!Array.isArray(reply.threads)) return
        kept.threads = cleanThreads(reply.threads)
        this.contactsVersion++
        break
      case 'system.run':
        if (typeof reply.torch !== 'boolean') return
        this.torches.set(phoneId, { on: reply.torch, at })
        this.changed()
        return
      case 'device.glance':
        this.glances.set(phoneId, {
          nextAlarm: typeof reply.nextAlarm === 'number' && reply.nextAlarm > 0 ? reply.nextAlarm : null,
          steps: typeof reply.steps === 'number' && reply.steps >= 0 ? Math.round(reply.steps) : null,
          at,
        })
        this.changed()
        return
      default:
        return
    }
    this.kept.set(phoneId, kept)
    this.changed()
  }

  /** Answers kept on disk from earlier runs, so the bar searches apps and chats before the phone is back. */
  seed(answers: { phoneId: string; t: RequestType; params: unknown; data: unknown; at: number }[]) {
    for (const a of answers) this.answer(a.phoneId, a.t, a.params, a.data, a.at)
  }

  /** The revision of the contacts kept for [phoneId], to send with contacts.list; none while nothing is kept. */
  contactsRev(phoneId: string): string | undefined {
    return this.contactsOn() ? this.kept.get(phoneId)?.contacts?.rev : undefined
  }

  /** Whether contacts.changed's [rev] means contacts.list should be asked again. */
  contactsStale(phoneId: string, rev: unknown): boolean {
    return this.contactsOn() && (typeof rev !== 'string' || rev !== this.contactsRev(phoneId))
  }

  /** Search contacts from the bar was turned off: every phone's contacts go. */
  dropContacts() {
    for (const kept of this.kept.values()) delete kept.contacts
    this.contactsVersion++
    this.changed()
  }

  /** Whether device.glance should be asked as the bar opens: never asked, or asked over a minute ago. */
  glanceDue(phoneId: string): boolean {
    const g = this.glances.get(phoneId)
    return !g || this.now() - g.at > GLANCE_FRESH_MS
  }

  /** Find my phone started or stopped ringing from this computer. */
  setRinging(on: boolean) {
    this.ringingSince = on ? this.now() : 0
    clearTimeout(this.ringTimer)
    // The row goes back to Ring my phone by itself after a while.
    if (on) this.ringTimer = setTimeout(() => this.changed(), RING_SHOWN_MS + 50)
    this.changed()
  }

  get ringing(): boolean {
    return this.ringingSince > 0 && this.now() - this.ringingSince < RING_SHOWN_MS
  }

  remember(change: MemoryChange) {
    const next = changeMemory(this.file.memory, change)
    if (next === this.file.memory) return
    this.file = { ...this.file, memory: next }
    this.hooks.save()
    this.changed()
  }

  /** An unpaired phone leaves nothing here. */
  forget(phoneId: string) {
    this.kept.delete(phoneId)
    this.deviceAt.delete(phoneId)
    this.mediaAt.delete(phoneId)
    this.lastDevice.delete(phoneId)
    this.lastMedia.delete(phoneId)
    this.glances.delete(phoneId)
    this.torches.delete(phoneId)
    this.contactsVersion++
    if (this.file.features[phoneId]) {
      const { [phoneId]: _gone, ...rest } = this.file.features
      this.file = { ...this.file, features: rest }
      this.hooks.save()
    }
    this.changed()
  }

  /** The keys given to rows from the bar, in the order they were set. */
  get keys(): readonly BarKey[] {
    return this.file.keys
  }

  setKeys(keys: BarKey[]) {
    this.file = { ...this.file, keys }
    this.hooks.save()
    this.changed()
  }

  /** The cache was cleared: the answers go too. */
  clearAnswers() {
    this.kept.clear()
    this.contactsVersion++
    this.changed()
  }

  data(): BarData {
    const now = this.now()
    const live = this.hooks.live()
    const base: BarData = {
      os: this.os,
      phone: null,
      device: null,
      deviceAt: 0,
      deep: null,
      media: null,
      mediaAt: 0,
      profile: null,
      otp: null,
      ringing: false,
      call: null,
      apps: [],
      screenTime: null,
      notifications: 0,
      tasks: [],
      notes: [],
      habits: [],
      chats: [],
      lastPhoto: null,
      contacts: [],
      calls: [],
      threads: [],
      replies: [],
      glance: null,
      torch: null,
      rates: this.hooks.rates(),
      memory: this.file.memory,
      keys: Object.fromEntries(this.file.keys.map((k) => [k.id, k.accelerator])),
    }
    if (!live) return base
    // While connected the phone's list counts and is remembered; while away, what it listed last.
    let features = live.features
    if (live.connected && features.length) {
      const before = this.file.features[live.id]
      if (!before || before.join() !== features.join()) {
        this.file = { ...this.file, features: { ...this.file.features, [live.id]: [...features] } }
        this.hooks.save()
      }
    } else if (!live.connected) {
      features = this.file.features[live.id] ?? features
    }
    if (this.lastDevice.get(live.id) !== live.device) {
      this.lastDevice.set(live.id, live.device)
      if (live.device) this.deviceAt.set(live.id, now)
    }
    if (this.lastMedia.get(live.id) !== live.media) {
      this.lastMedia.set(live.id, live.media)
      if (live.media) this.mediaAt.set(live.id, now)
    }
    const phone: BarPhone = {
      id: live.id,
      name: live.name,
      connected: live.connected,
      path: live.path,
      relayed: live.relayed,
      features,
      lastSeen: live.lastSeen,
      nextTry: live.nextTry,
    }
    const kept = this.kept.get(live.id) ?? {}
    const torch = this.torches.get(live.id)
    const sync = live.sync
    const media = live.media ? { playing: live.media.playing, title: live.media.title, artist: live.media.artist, appName: live.media.appName } : null
    return {
      ...base,
      phone,
      device: live.device,
      deviceAt: this.deviceAt.get(live.id) ?? 0,
      deep: live.deep,
      media,
      mediaAt: this.mediaAt.get(live.id) ?? 0,
      profile: live.profile,
      otp: live.otp && now - live.otp.time < CODE_FRESH_MS ? { code: live.otp.code, appName: live.otp.appName, time: live.otp.time } : null,
      ringing: live.connected && this.ringing,
      call: live.call,
      apps: kept.apps ?? [],
      screenTime: kept.screenTime ?? null,
      notifications: live.notifications,
      tasks: (sync.tasks?.items ?? []).slice(0, CAP.tasks).map((t) => ({ id: t.id, text: str(t, 'text'), done: t.done === true, date: str(t, 'date') || undefined })),
      notes: (sync.notes?.items ?? []).slice(0, CAP.notes).map((n) => ({ id: n.id, text: str(n, 'text') })),
      habits: (sync.habits?.items ?? []).slice(0, CAP.habits).map((h) => ({ id: h.id, name: str(h, 'name'), doneToday: h.doneToday === true })),
      chats: kept.chats ?? [],
      lastPhoto: kept.lastPhoto ?? null,
      contacts: this.contactsOn() ? (kept.contacts?.list ?? []) : [],
      calls: kept.calls ?? [],
      threads: kept.threads ?? [],
      replies: live.replies ?? [],
      glance: this.glances.get(live.id) ?? null,
      torch: live.connected && torch && now - torch.at < TORCH_KNOWN_MS ? torch.on : null,
    }
  }
}

export const emptyBarFile = (): BarFile => ({ memory: emptyMemory(), features: {}, keys: [] })
