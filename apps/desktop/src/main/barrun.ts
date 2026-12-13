import { LAUNCHER_SCREENS } from '../shared/launcher'
import type { BarAction, BarOutcome } from '../shared/bar'
import type { RequestOutcome, View } from '../shared/bridge'
import type { ClockSet, Feature, MediaAction, Notif, PhoneEntry, Photo, RequestParams, RequestType, Ringer, SyncKind, SystemCommand } from '../shared/protocol'
import { CLOCK_LIMITS } from '../shared/barclock'
import { phoneErrorWords } from '../shared/phoneerrors'

/**
 * What the bar's actions run on in main. Most are the same helpers the tray
 * and the global shortcuts call, so all three share one code path.
 */
export interface BarRunDeps {
  /** The phone the bar acts on: its name, whether it is here, what it lists, its notifications now. */
  phone(): { id: string; name: string; connected: boolean; features: readonly Feature[]; notifications: readonly Notif[] } | null
  /** One request to that phone, as a window's request goes (usage stats, kept answers). */
  request<K extends RequestType>(t: K, params: RequestParams<K>): Promise<RequestOutcome<K>>
  /** A request the windows may not send themselves (launcher.*), straight to the phone. */
  direct<K extends RequestType>(t: K, params: RequestParams<K>): Promise<RequestOutcome<K>>
  ringing(on: boolean): void
  dndOn(): boolean
  toggleDnd(): Promise<void>
  setRinger(mode: Ringer): Promise<void>
  cameraShot(mode: 'photo' | 'document'): Promise<{ ok: true; name: string } | { ok: false; msg: string }>
  showMirror(): void
  showMain(
    view: View,
    then?: { type: 'historyShow'; text: string } | { type: 'listShow'; kind: SyncKind } | { type: 'chatOpen'; chatId?: string } | { type: 'compose'; address: string; name?: string; threadId?: string },
  ): void
  sendClipboard(): Promise<void>
  /** macOS: the files selected in Finder, in order; empty when none or not allowed. */
  finderSelection(): Promise<string[]>
  sendPaths(paths: string[]): void
  copyCode(): void
  /** Saves the photo to the save folder and puts it on the clipboard. */
  savePhoto(photo: Photo): Promise<boolean>
  readClipboard(): Promise<string>
  sendLink(url: string): void
  copy(text: string): void
  /** Opens a notification the phone shows now on the phone; false when it can't. */
  openNotif(phoneId: string, key: string): Promise<boolean>
  used(what: 'deep_start'): void
  /** A call placed from the bar, for Calls' recent list. */
  dialed(number: string, name?: string): void
  /** A phone file into the save folder (as the Files page saves it); its path here, or null when it didn't arrive. */
  downloadPhoneFile(entry: PhoneEntry): Promise<string | null>
  /** Opens a file that came from the phone, or shows it in its folder: [reveal], or a kind that could run code. */
  openFile(path: string, reveal: boolean): Promise<void>
}

const ok: BarOutcome = { ok: true }
const fail = (msg: string, stay = true): BarOutcome => ({ ok: false, msg, stay })
const said = <K extends RequestType>(outcome: RequestOutcome<K>, words: string): BarOutcome => (outcome.ok ? ok : fail(outcome.msg || words))

const RINGERS: readonly Ringer[] = ['normal', 'vibrate', 'silent']
const MEDIA: readonly MediaAction[] = ['play', 'pause', 'next', 'prev', 'volume_up', 'volume_down']
const VIEWS: readonly View[] = ['home', 'notifications', 'messages', 'calls', 'photos', 'files', 'apps', 'lists', 'chats', 'time', 'settings']
const KINDS: readonly SyncKind[] = ['tasks', 'spends', 'habits', 'notes']
const SYSTEM: readonly SystemCommand[] = [
  'torch_on',
  'torch_off',
  'torch_toggle',
  'lock',
  'screenshot',
  'notifications',
  'quick_settings',
  'recents',
  'wifi_panel',
  'bluetooth_panel',
  'internet_panel',
  'volume_panel',
]
/** Commands that show something on the phone's screen, so the phone screen comes up with them. */
const SHOWN: readonly SystemCommand[] = ['notifications', 'quick_settings', 'recents', 'wifi_panel', 'bluetooth_panel', 'internet_panel', 'volume_panel']

const whole = (v: unknown, min: number, max: number): v is number => typeof v === 'number' && Number.isInteger(v) && v >= min && v <= max

function cleanClock(raw: unknown): ClockSet | null {
  if (!raw || typeof raw !== 'object') return null
  const c = raw as Record<string, unknown>
  const label = text(c.label, CLOCK_LIMITS.label) && c.label.trim() ? { label: c.label.trim() } : {}
  if (c.kind === 'timer') return whole(c.seconds, 1, CLOCK_LIMITS.seconds) ? { kind: 'timer', seconds: c.seconds, ...label } : null
  if (c.kind !== 'alarm') return null
  if (c.inMinutes !== undefined) return whole(c.inMinutes, 1, CLOCK_LIMITS.inMinutes) ? { kind: 'alarm', inMinutes: c.inMinutes, ...label } : null
  return whole(c.hour, 0, 23) && whole(c.minute, 0, 59) ? { kind: 'alarm', hour: c.hour, minute: c.minute, ...label } : null
}

function cleanEntry(raw: unknown): PhoneEntry | null {
  if (!raw || typeof raw !== 'object') return null
  const e = raw as Record<string, unknown>
  if (!text(e.path, 4096) || !e.path.startsWith('/') || !text(e.name, 1000) || !e.name) return null
  if (typeof e.size !== 'number' || !Number.isFinite(e.size) || e.size < 0) return null
  return { path: e.path, name: e.name, dir: e.dir === true, size: e.size, modified: typeof e.modified === 'number' ? e.modified : 0, ...(text(e.mime, 200) ? { mime: e.mime } : {}) }
}

const text = (v: unknown, max = 2000): v is string => typeof v === 'string' && v.length <= max

/** An action from the bar window, with only the fields and values it may have; null for anything else. */
export function cleanBarAction(raw: unknown): BarAction | null {
  if (!raw || typeof raw !== 'object') return null
  const a = raw as Record<string, unknown>
  switch (a.do) {
    case 'ring':
    case 'dnd':
      return typeof a.on === 'boolean' ? { do: a.do, on: a.on } : null
    case 'ringer':
      return RINGERS.includes(a.mode as Ringer) ? { do: 'ringer', mode: a.mode as Ringer } : null
    case 'deepStart':
      return a.minutes === 25 || a.minutes === 50 || a.minutes === 90
        ? { do: 'deepStart', minutes: a.minutes, ...(text(a.goal, 200) && a.goal.trim() ? { goal: a.goal.trim() } : {}) }
        : null
    case 'camera':
      return a.mode === 'photo' || a.mode === 'document' ? { do: 'camera', mode: a.mode } : null
    case 'volume':
      return a.step === 1 || a.step === -1 ? { do: 'volume', step: a.step } : null
    case 'media':
      return MEDIA.includes(a.action as MediaAction) ? { do: 'media', action: a.action as MediaAction } : null
    case 'profile':
      return text(a.id, 200) ? { do: 'profile', id: a.id } : null
    case 'app':
      return text(a.pkg, 300) && a.pkg ? { do: 'app', pkg: a.pkg, mirror: a.mirror === true, ...(text(a.shortcutId, 300) ? { shortcutId: a.shortcutId } : {}) } : null
    case 'launcher':
      return (LAUNCHER_SCREENS as readonly unknown[]).includes(a.screen) ? { do: 'launcher', screen: a.screen as (typeof LAUNCHER_SCREENS)[number] } : null
    case 'view':
      return VIEWS.includes(a.view as View) ? { do: 'view', view: a.view as View } : null
    case 'list':
      return KINDS.includes(a.kind as SyncKind) ? { do: 'list', kind: a.kind as SyncKind } : null
    case 'chat':
      return { do: 'chat', ...(text(a.chatId, 300) && a.chatId ? { chatId: a.chatId } : {}) }
    case 'notif':
      return text(a.phoneId, 300) && text(a.pkg, 300) && text(a.title, 2000) && typeof a.time === 'number' && text(a.search, 200)
        ? { do: 'notif', phoneId: a.phoneId, pkg: a.pkg, title: a.title, time: a.time, search: a.search }
        : null
    case 'task':
      return text(a.text, 500) && a.text.trim() && text(a.date, 10) && /^\d{4}-\d{2}-\d{2}$/.test(a.date)
        ? { do: 'task', text: a.text.trim(), date: a.date, ...(text(a.time, 5) && /^\d{2}:\d{2}$/.test(a.time) ? { time: a.time } : {}) }
        : null
    case 'spend':
      return typeof a.amount === 'number' && Number.isFinite(a.amount) && a.amount > 0 && a.amount < 1e12
        ? { do: 'spend', amount: a.amount, ...(text(a.note, 200) && a.note.trim() ? { note: a.note.trim() } : {}) }
        : null
    case 'habit':
      return text(a.id, 300) ? { do: 'habit', id: a.id } : null
    case 'copy':
      return text(a.text, 100_000) ? { do: 'copy', text: a.text } : null
    case 'system':
      return SYSTEM.includes(a.command as SystemCommand) ? { do: 'system', command: a.command as SystemCommand, ...(a.mirror === true ? { mirror: true } : {}) } : null
    case 'clock': {
      const set = cleanClock(a.set)
      return set ? { do: 'clock', set } : null
    }
    case 'dial':
      return text(a.number, 60) && /\d/.test(a.number) ? { do: 'dial', number: a.number.trim(), ...(text(a.name, 200) && a.name ? { name: a.name } : {}) } : null
    case 'phoneFile': {
      const entry = cleanEntry(a.entry)
      return entry ? { do: 'phoneFile', entry, reveal: a.reveal === true } : null
    }
    case 'sms':
      return text(a.address, 60) && /\d/.test(a.address) && text(a.body, 5000) && a.body.trim()
        ? { do: 'sms', address: a.address.trim(), body: a.body, ...(text(a.name, 200) && a.name ? { name: a.name } : {}) }
        : null
    case 'reply':
      return text(a.key, 1000) && a.key && text(a.text, 5000) && a.text.trim() && text(a.to, 300) ? { do: 'reply', key: a.key, text: a.text, to: a.to } : null
    case 'thread':
      return text(a.threadId, 100) && a.threadId && text(a.address, 300)
        ? { do: 'thread', threadId: a.threadId, address: a.address, ...(text(a.name, 300) && a.name ? { name: a.name } : {}) }
        : null
    case 'deepEnd':
    case 'mirror':
    case 'sendClipboard':
    case 'sendFinder':
    case 'copyCode':
    case 'lastPhoto':
    case 'clipLink':
    case 'answerCall':
    case 'declineCall':
      return { do: a.do }
    default:
      return null
  }
}

/** Runs one row's action. The bar hides once it succeeded; a failure says why and keeps it open. */
export async function runBarAction(action: BarAction, deps: BarRunDeps): Promise<BarOutcome> {
  // Things this computer does on its own, phone or not.
  switch (action.do) {
    case 'view':
      deps.showMain(action.view)
      return ok
    case 'copy':
      deps.copy(action.text)
      return ok
    case 'copyCode':
      deps.copyCode()
      return ok
    case 'list':
      deps.showMain('lists', { type: 'listShow', kind: action.kind })
      return ok
    case 'chat':
      deps.showMain('chats', { type: 'chatOpen', chatId: action.chatId })
      return ok
    case 'notif':
      return openNotification(action, deps)
    case 'thread':
      deps.showMain('messages', { type: 'compose', address: action.address, threadId: action.threadId, ...(action.name ? { name: action.name } : {}) })
      return ok
    case 'dnd':
      // With the phone away, this computer still keeps its own Do not disturb, as the tray does.
      if (deps.dndOn() !== action.on) await deps.toggleDnd()
      return ok
  }

  const phone = deps.phone()
  if (!phone) return fail('Pair a phone first')
  if (!phone.connected) return fail(`${phone.name} is away. Try again once it is back.`)

  switch (action.do) {
    case 'ring': {
      const outcome = await deps.request('find.ring', { on: action.on })
      if (outcome.ok) deps.ringing(action.on)
      return said(outcome, 'Your phone did not ring')
    }
    case 'ringer':
      await deps.setRinger(action.mode)
      return ok
    case 'deepStart':
      deps.used('deep_start')
      return said(await deps.request('deep.start', { minutes: action.minutes, ...(action.goal ? { goal: action.goal } : {}) }), 'Deep mode did not start')
    case 'deepEnd':
      return said(await deps.request('deep.end', {}), 'Deep mode did not end')
    case 'camera': {
      const shot = await deps.cameraShot(action.mode)
      return shot.ok ? ok : fail(shot.msg)
    }
    case 'volume':
      return said(await deps.request('device.volume', { step: action.step }), 'The volume did not change')
    case 'media':
      return said(await deps.request('media.control', { action: action.action }), 'The phone did not respond')
    case 'profile':
      return said(await deps.request('profile.set', { profileId: action.id }), 'The profile did not change')
    case 'app': {
      const outcome = await deps.request('app.open', { pkg: action.pkg, ...(action.shortcutId ? { shortcutId: action.shortcutId } : {}) })
      if (!outcome.ok) return fail(outcome.msg || 'The app did not open')
      if (action.mirror && phone.features.includes('screen')) deps.showMirror()
      return ok
    }
    case 'launcher': {
      const outcome = await deps.direct('launcher.open', { screen: action.screen })
      if (!outcome.ok) return fail(outcome.msg || 'The page did not open')
      if (phone.features.includes('screen')) deps.showMirror()
      return ok
    }
    case 'mirror':
      deps.showMirror()
      return ok
    case 'sendClipboard':
      await deps.sendClipboard()
      return ok
    case 'sendFinder': {
      const paths = await deps.finderSelection()
      if (!paths.length) return fail('Nothing is selected in Finder')
      deps.sendPaths(paths)
      return ok
    }
    case 'lastPhoto': {
      const outcome = await deps.request('photos.recent', { limit: 5 })
      const photo = outcome.ok ? outcome.data.photos.find((p) => p.kind !== 'video') : undefined
      if (!photo) return fail(outcome.ok ? 'No photos on the phone' : outcome.msg || 'The phone did not respond')
      return (await deps.savePhoto(photo)) ? ok : fail('The photo did not arrive')
    }
    case 'clipLink': {
      const url = (await deps.readClipboard()).trim()
      if (!/^https?:\/\/\S+$/i.test(url)) return fail('The clipboard has no link')
      deps.sendLink(url)
      return ok
    }
    case 'task':
      return said(await deps.request('sync.upsert', { kind: 'tasks', item: { text: action.text, date: action.date, ...(action.time ? { time: action.time } : {}) } }), 'The task was not added')
    case 'spend':
      return said(await deps.request('sync.upsert', { kind: 'spends', item: { amount: action.amount, ...(action.note ? { note: action.note } : {}) } }), 'The spend was not saved')
    case 'habit':
      return said(await deps.request('sync.upsert', { kind: 'habits', item: { id: action.id, doneToday: true } }), 'The habit was not marked')
    case 'answerCall':
      return said(await deps.request('call.answer', {}), 'The call was not answered')
    case 'declineCall':
      return said(await deps.request('call.decline', {}), 'The call was not declined')
    case 'system':
      return runSystem(action, deps, phone.features)
    case 'clock':
      return said(await deps.request('clock.set', action.set), "The phone's Clock app did not take it")
    case 'dial': {
      const outcome = await deps.request('call.dial', { number: action.number })
      if (!outcome.ok) return fail(outcome.msg || 'The call did not start')
      deps.dialed(action.number, action.name)
      return ok
    }
    case 'sms': {
      // One Enter sends it; the bar stays to say so, or why not, in the phone's words made plain.
      const outcome = await deps.request('sms.send', { address: action.address, body: action.body })
      if (!outcome.ok) return fail(phoneErrorWords(outcome.code, outcome.msg, 'sms.send', phone.name).text)
      return { ok: true, stay: true, msg: `Sent to ${action.name || action.address}` }
    }
    case 'reply': {
      const outcome = await deps.request('notif.reply', { key: action.key, text: action.text })
      if (!outcome.ok) return fail(phoneErrorWords(outcome.code, outcome.msg, 'notif.reply', phone.name).text)
      return { ok: true, stay: true, msg: `Replied to ${action.to}` }
    }
    case 'phoneFile': {
      const path = await deps.downloadPhoneFile(action.entry)
      if (!path) return fail(`${action.entry.name} did not arrive`)
      await deps.openFile(path, action.reveal)
      return ok
    }
  }
  return fail('That does not work here')
}

/**
 * One of the phone's own commands. A screenshot keeps the bar open to say it
 * is on its way to the clipboard (or why not); a panel brings up the phone
 * screen beside it, as an app does. A refusal (no Accessibility, the phone
 * locked) comes back as the phone's own line.
 */
async function runSystem(action: Extract<BarAction, { do: 'system' }>, deps: BarRunDeps, features: readonly Feature[]): Promise<BarOutcome> {
  const outcome = await deps.request('system.run', { command: action.command })
  if (!outcome.ok) return fail(outcome.msg || 'The phone did not do it')
  if (action.command === 'screenshot') {
    return { ok: true, stay: true, msg: outcome.data.toClipboard ? 'Screenshot taken. It comes to the clipboard in a moment.' : outcome.data.message || 'Screenshot taken. It stays on the phone.' }
  }
  if (action.mirror && SHOWN.includes(action.command) && features.includes('screen')) deps.showMirror()
  return ok
}

/** On the phone while it still shows it; otherwise in History, searched for what was typed. */
async function openNotification(action: Extract<BarAction, { do: 'notif' }>, deps: BarRunDeps): Promise<BarOutcome> {
  const phone = deps.phone()
  if (phone?.connected && phone.id === action.phoneId) {
    // The same app and title; a conversation's newest message, not this one, may be the notification now.
    const matches = phone.notifications.filter((n) => n.pkg === action.pkg && n.title === action.title)
    const live = matches.find((n) => Math.abs(n.time - action.time) < 1000) ?? matches[0]
    if (live && (await deps.openNotif(phone.id, live.key).catch(() => false))) return ok
  }
  deps.showMain('notifications', { type: 'historyShow', text: action.search })
  return ok
}
