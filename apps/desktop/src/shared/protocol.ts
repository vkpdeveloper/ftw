// Message shapes from docs/companion-protocol.md. Shared by the main process,
// the renderer and the fake phone. Types only, so the renderer can import it.

export const FEATURES = [
  'notifications',
  'otp',
  'sms',
  'calls',
  'clipboard',
  'clipimage',
  'files',
  'links',
  'photos',
  /** Videos in photos.recent. A phone sends them only to a computer that lists this. */
  'videos',
  'phonefiles',
  'device',
  'media',
  'apps',
  'deep',
  'profiles',
  'sync',
  'screentime',
  'assistant',
  'chats',
  'screen',
  /** The computer that shows the phone's screen may also tap and type on it (control.*). Off until turned on on the phone. */
  'control',
] as const
export type Feature = (typeof FEATURES)[number]

export type ErrorCode = 'denied' | 'unsupported' | 'not_found' | 'busy' | 'failed'
export type Platform = 'android' | 'macos' | 'linux' | 'windows'

export interface PhoneHandshake {
  name: string
  platform: string
  pairing: boolean
}

export interface DesktopHandshake {
  name: string
  platform: Platform
  mode: 'pair' | 'connect'
}

export interface Notif {
  key: string
  pkg: string
  appName: string
  title: string
  text: string
  time: number
  canReply: boolean
  actions: { id: string; title: string }[]
  messages?: { sender: string; text: string; time: number }[]
  silent: boolean
}

export interface Otp {
  code: string
  appName: string
  time: number
}

export interface SmsThread {
  threadId: string
  address: string
  name?: string
  snippet: string
  time: number
  unread: boolean
}

export interface SmsMessage {
  id: string
  threadId: string
  address: string
  body: string
  time: number
  out: boolean
}

export interface CallState {
  state: 'ringing' | 'active' | 'idle'
  number?: string
  name?: string
}

export interface Contact {
  name: string
  numbers: string[]
}

export interface FileOffer {
  stream: number
  name: string
  size: number
  mime: string
  /** An image for the clipboard rather than a file to save. Only sent to a side with `clipimage`. */
  clip?: boolean
}

export interface Photo {
  id: string
  name: string
  time: number
  width: number
  height: number
  size: number
  /** Only videos say so; older phones never send one. */
  kind?: 'video'
  /** Videos: length in ms. */
  duration?: number
  mime?: string
}

/** A ranged photos.get answer: [length] bytes from [offset] follow on the stream; size is the whole file's. */
export interface MediaPart extends FileOffer {
  offset?: number
  length?: number
}

/** A file or folder in the phone's shared storage. `path` is absolute on the phone. */
export interface PhoneEntry {
  name: string
  path: string
  dir: boolean
  size: number
  modified: number
  mime?: string
}

export interface StorageRoot {
  path: string
  name: string
  free: number
  total: number
}

export type Ringer = 'normal' | 'vibrate' | 'silent'

export interface DeviceStatus {
  battery: number
  charging: boolean
  ringer: Ringer
  dnd: boolean
}

export interface MediaState {
  playing: boolean
  title?: string
  artist?: string
  appName?: string
  pkg?: string
  position?: number
  duration?: number
  art?: string | null
}

/** A live notification on the phone: a ride, an order, an upload. */
export interface LiveUpdate {
  key: string
  pkg: string
  appName: string
  title: string
  status: string
  /** Rides and deliveries. */
  trip: boolean
  /** 0-100 when it has a progress bar with an end. */
  percent?: number
}

export type MediaAction = 'play' | 'pause' | 'next' | 'prev' | 'volume_up' | 'volume_down'

export interface PhoneApp {
  pkg: string
  label: string
}

export interface AppShortcut {
  id: string
  label: string
}

export interface DeepState {
  active: boolean
  goal?: string
  endsAt?: number
}

export interface ProfileState {
  id: string
  name: string
  profiles: { id: string; name: string }[]
}

export type SyncKind = 'tasks' | 'spends' | 'habits' | 'notes'

/**
 * Sync items are whatever the phone's own models serialize to. The desktop
 * only reads the fields below and passes everything else back untouched.
 */
export interface SyncItem {
  id: string
  [field: string]: unknown
}

export interface ScreenTimeDay {
  date: string
  apps: { pkg: string; label: string; minutes: number }[]
}

export interface ChatSummary {
  id: string
  title: string
  updated: number
}

export interface ChatAttachment {
  id: string
  kind: 'image' | 'file'
  name: string
  mime: string
  size: number
  w?: number
  h?: number
}

/** A thinking or tool step, in the words the phone's step rows use. */
export interface ChatStep {
  kind: 'thought' | 'tool'
  label: string
  detail?: string
  state: 'active' | 'done' | 'failed'
}

/** One row of a chat as the phone shows it; each persona bubble is its own assistant row. */
export type ChatMessage =
  | { role: 'user'; text: string; time: number; attachments?: ChatAttachment[] }
  | { role: 'assistant'; text: string; time: number; sources?: string[] }
  | ({ role: 'step'; time: number } & ChatStep)

/** A photo or file sent with chats.send; its bytes follow on [stream]. */
export interface ChatUpload {
  stream: number
  name: string
  size: number
  mime: string
}

export interface AssistantAnswer {
  /** The whole answer; replaces the streamed deltas. */
  text?: string
  chatId?: string
  failed?: boolean
  /** The phone wants a pick: send assistant.ask again with `choice` instead of text. */
  choices?: { id: string; label: string; detail?: string }[]
  sources?: string[]
}

export interface Appearance {
  theme: 'dark' | 'light'
  ink: string
  font: string
}

export interface ScreenStarted {
  stream: number
  width: number
  height: number
  codec: 'avc'
  /** This computer may control the phone through this share (control.*). */
  control?: boolean
}

/** A key typed into the phone's focused field. Android 13+ on the phone. */
export type ControlKey =
  | 'backspace'
  | 'delete'
  | 'enter'
  | 'tab'
  | 'left'
  | 'right'
  | 'up'
  | 'down'
  | 'home'
  | 'end'
  | 'select_all'
  | 'copy'
  | 'cut'

/** A phone button or system action. */
export type ControlNav = 'back' | 'home' | 'recents' | 'notifications' | 'quick_settings' | 'lock' | 'volume_up' | 'volume_down'

type Empty = Record<string, never>

/** Requests the desktop sends: [params, reply data]. */
export interface Requests {
  'notif.list': [Empty, { items: Notif[] }]
  'notif.reply': [{ key: string; text: string }, Empty]
  'notif.action': [{ key: string; actionId: string }, Empty]
  'app.icon': [{ pkg: string }, { data: string }]
  'sms.threads': [{ limit?: number }, { threads: SmsThread[] }]
  'sms.messages': [{ threadId: string; before?: number; limit?: number }, { messages: SmsMessage[] }]
  'sms.send': [{ address: string; body: string }, Empty]
  'call.answer': [Empty, Empty]
  'call.decline': [Empty, Empty]
  'call.dial': [{ number: string }, Empty]
  'contacts.search': [{ q: string }, { contacts: Contact[] }]
  'photos.recent': [{ limit?: number; before?: number }, { photos: Photo[] }]
  'photos.thumb': [{ photoId: string }, { data: string }]
  'photos.get': [{ photoId: string; offset?: number; length?: number }, MediaPart]
  'files.roots': [Empty, { roots: StorageRoot[] }]
  'files.list': [{ path: string }, { path: string; entries: PhoneEntry[] }]
  'files.stat': [{ path: string }, { entry: PhoneEntry }]
  'files.get': [{ path: string }, FileOffer]
  'files.put': [{ path: string; name: string; size: number; stream: number }, { entry: PhoneEntry }]
  'files.mkdir': [{ path: string; name: string }, { entry: PhoneEntry }]
  'files.rename': [{ path: string; name: string }, { entry: PhoneEntry }]
  'files.delete': [{ paths: string[] }, { deleted: number }]
  'device.status': [Empty, DeviceStatus]
  'ringer.set': [{ mode: Ringer }, Empty]
  'dnd.set': [{ on: boolean }, Empty]
  'find.ring': [{ on: boolean }, Empty]
  'media.control': [{ action: MediaAction }, Empty]
  'apps.list': [Empty, { apps: PhoneApp[] }]
  'app.open': [{ pkg: string; shortcutId?: string }, Empty]
  'app.shortcuts': [{ pkg: string }, { shortcuts: AppShortcut[] }]
  'deep.state': [Empty, DeepState]
  'deep.start': [{ goal?: string; minutes: 25 | 50 | 90 }, Empty]
  'deep.end': [Empty, Empty]
  'profile.set': [{ profileId: string }, Empty]
  'sync.list': [{ kind: SyncKind }, { items: SyncItem[] }]
  'sync.upsert': [{ kind: SyncKind; item: Partial<SyncItem> }, { item: SyncItem }]
  'sync.delete': [{ kind: SyncKind; itemId: string; date?: string }, Empty]
  'screentime.days': [{ days: number }, { days: ScreenTimeDay[] }]
  'assistant.ask': [{ text?: string; chatId?: string; choice?: string }, AssistantAnswer]
  'chats.list': [Empty, { chats: ChatSummary[]; bot?: string }]
  'chats.get': [{ chatId: string }, { messages: ChatMessage[] }]
  'chats.send': [
    { chatId?: string; text: string; attachments?: ChatUpload[] },
    { chatId: string; title?: string; text?: string; messages?: ChatMessage[] },
  ]
  'chats.thumb': [{ attachmentId: string }, { data: string }]
  'chats.file': [{ attachmentId: string }, { stream: number; size: number; mime: string }]
  'screen.start': [{ maxSize?: number }, ScreenStarted]
  /** One touch drawn on the mirror: x, y (0..1 of the frame) and ms since the press, flat. */
  'control.gesture': [{ path: number[] }, Empty]
  'control.text': [{ text: string }, Empty]
  'control.key': [{ key: ControlKey }, Empty]
  'control.nav': [{ action: ControlNav }, Empty]
}

export type RequestType = keyof Requests
export type RequestParams<K extends RequestType> = Requests[K][0]
export type RequestResult<K extends RequestType> = Requests[K][1]

/** Events the phone sends (no id, no reply). */
export interface PhoneEvents {
  hello: { v: number; app: string; features: string[]; usage?: { share: boolean; id?: string } }
  appearance: Appearance
  'notif.posted': Notif
  'notif.removed': { key: string }
  otp: Otp
  'sms.new': { message: SmsMessage }
  'call.state': CallState
  'clip.set': { text: string }
  'file.offer': FileOffer
  'link.open': { url: string }
  'device.status': DeviceStatus
  'media.state': MediaState
  /** The whole list on every change, in the phone's order. Part of `notifications`. */
  'live.state': { items: LiveUpdate[] }
  'deep.state': DeepState
  'profile.state': ProfileState
  'sync.changed': { kind: SyncKind }
  /** [bubble] marks the first text of a new persona bubble (chats.send only). */
  'assistant.delta': { re: number; text: string; bubble?: boolean }
  'chats.step': { re: number; stepId: string } & ChatStep
  'screen.stop': Empty
  /** Control is off for the share running now (the person chose show only, or stopped control on the phone); the share goes on. */
  'control.state': { on: boolean }
  unpair: Empty
}

export type PhoneEventType = keyof PhoneEvents
