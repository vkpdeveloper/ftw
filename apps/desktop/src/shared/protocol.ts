// Message shapes from docs/companion-protocol.md. Shared by the main process,
// the renderer and the fake phone. Types only, so the renderer can import it.

import type { LauncherTarget } from './launcher'

export const FEATURES = [
  'notifications',
  /**
   * Phone: it keeps every notification's whole text until this computer has taken it for its history (notif.history),
   * also what came while the computer was away or was gone within a moment. Goes with notifications.
   */
  'notifHistory',
  'otp',
  'sms',
  /** Picture and group texts (MMS) in sms.*, and mms.send. Listed with sms by the phone's full build. */
  'mms',
  /**
   * Read on one, read on both: sms.read both ways. Listed with sms by the phone's full build.
   * The phone can't set Android's read flag unless it is the default texting app, so it presses
   * the texting app's Mark as read (or clears its notification) and tells which threads were read there.
   */
  'readSync',
  'calls',
  /** Phone: the whole contact list with a revision (contacts.list) and contacts.changed while connected. Goes with calls. Both builds. */
  'contacts',
  /** Full call history (calllog.list). The phone's full build only, off until Settings > Computers > Call history is on. */
  'calllog',
  'clipboard',
  'clipimage',
  /** Computer only: a clipboard image may come as JPEG (a photo stays as taken); the computer turns it into PNG. */
  'clipjpeg',
  'files',
  'links',
  'photos',
  /** Videos in photos.recent. A phone sends them only to a computer that lists this. */
  'videos',
  'phonefiles',
  /** Phone (full build, with phonefiles): files.search finds files in shared storage by name. */
  'filesSearch',
  /** Phone (full build, with phonefiles): files.move, thumbnails, recent files, storage use and the Trash. */
  'filesManager',
  /** Phone (full build, with phonefiles): files.replace, so a file that arrives can take the place of one with its name. */
  'filesReplace',
  /** Phone (full build, with phonefiles): files.get takes offset and length, so a big video plays while it comes. */
  'filesRange',
  'device',
  /** Phone: system.run, the torch, lock, screenshot and the phone's own panels. Goes with device. */
  'system',
  /** Phone: clock.set hands an alarm or timer to the phone's Clock app. Goes with device. */
  'clock',
  /** Phone: device.glance, the next alarm, today's steps and screen time. Goes with device. */
  'glance',
  'media',
  /** Computer only: the phone may control it (docs/companion-protocol-remote.md). */
  'remote',
  /** Phone: its Nearby beacon is on. Computer: it can listen for one. */
  'proximity',
  'apps',
  /** Phone: it sends apps.changed when an app is installed, removed or changed, so the computer asks apps.list again. Goes with apps. */
  'appsChanged',
  /** Phone: the computer may open its home screen's own pages (launcher.*) and step its volume (device.volume). */
  'launcher',
  'deep',
  'profiles',
  'sync',
  'screentime',
  'assistant',
  'chats',
  'screen',
  /** Both: a screen share survives a short drop of the connection. The phone holds it for its computer, which takes it back with screen.resume. */
  'screenResume',
  /** Phone: screen.wake turns its screen on and brings up its own unlock step, so face unlock can open it. It never unlocks the phone itself. Goes with screen. */
  'screenWake',
  /** Phone (Android 10+): its sound can play here during a screen share (screen.audio.set, screen.audio). */
  'mirror.audio',
  /** Phone (Android 10+): it goes quiet while its sound plays here (mutePhone in screen.audio.set, screen.audio.mute). */
  'mirror.audio.mute',
  /** Phone: it takes the screen share's test switches frameRate60, threadBoost and thermal in `screen.start` and `screen.set`. */
  'mirrorTests',
  /** The computer that shows the phone's screen may also tap and type on it (control.*). Off until turned on on the phone. */
  'control',
  /** Phone: with control, it takes the keyboard's text, keys and shortcuts in order in one message (control.input). */
  'typing',
  /** Phone (Android 8+, with control): it takes control.pinch, two fingers that pinch as the computer's trackpad does. */
  'pinch',
  /** Phone (with control): the computer can take control back with control.resume after it stopped control itself. */
  'controlResume',
  /** Photos, document scans and the live camera; see camera.* below. */
  'camera',
  /** Computer only: it acks live video (screen and camera streams) every 32 KB, so the phone keeps less video in flight. */
  'liveAck',
  /** Computer only: it asks with camera.key whenever its camera window or its camera for meeting apps waits for a key frame, so newer phones make their own every 5 s instead of every second. */
  'cameraKeys',
  /** Computer only: the phone may lower the mirror's bit rate below what `screen.start` / `screen.set` asked for while the link falls behind, and raise it back as it keeps up. */
  'adaptiveBitrate',
  /** Phone: it takes `interactive` in `screen.set`, keeping less video waiting while the person controls it from the mirror. */
  'interactiveVideo',
  /** Both: during a share the phone sends what its own status bar shows (screen.statusBar), to a computer that lists it too. */
  'mirror.statusBar',
  /** Both: the phone says in its screen.start and screen.resume replies whether Android 15's screen share protection is on (protection). */
  'mirror.protection',
  /** Computer only: it takes and ignores screen.nudge, which newer phones send every 30 ms while the person controls them from the mirror, so their Wi-Fi does not doze. */
  'mirror.nudge',
  /**
   * Both: an idle link is pinged every 60 s (120 s while the phone's screen is off, which its pong says with screenOff)
   * instead of every 10 s, and the phone drops a quiet link from such a computer only after 4 minutes (core/peer.ts).
   */
  'slowPing',
  /** Both: a list asked again with `have` comes back as `same: true` when it did not change (core/lean.ts). */
  'same',
  /** Both: JSON over 1 KB may come raw-DEFLATE compressed, as transport kind 0x04 (core/lean.ts). */
  'zjson',
  /** Phone (full build): AI agents on this computer may read and use its screen (agent.*, docs/agents.md). Listed once AI agents is on for this computer on the phone. */
  'agent',
  /** Phone (full build): an agent may send an APK with agent.install, and the phone opens Android's installer for the person. */
  'agentInstall',
  /** Phone (full build): agent.wait waits on the phone until a step handed to the person is done, an app is installed or open, or words show (AgentWait.kt). */
  'agentWait',
  /** Phone (full build): agent.handoff hands the person any step an agent decides is theirs, with Done and Cancel on the phone (AgentWait.kt). */
  'agentHandoff',
  /**
   * Phone (full build): Dev Mode, Settings > Labs, for agents testing apps they build: dev.install streams an APK the phone
   * installs without a tap, dev.result, dev.status, dev.watch (crashes and freezes), dev.adopt, and dev.shell over the
   * phone's own debugging lane. Covered by the AI agents switch per computer.
   */
  'dev',
  /** Phone (full build, with `dev`): test switches through the debugging lane (dev.switch), put back with Restore. */
  'devSwitches',
  /** Phone (full build, with `dev`): it takes dev.install and dev.adopt with `person: true`, an APK the person dropped on the phone screen window, with no agent session. */
  'devDrop',
  /** Phone (full build, with `dev`): dev.inspect, the accessibility check on the screen an agent acts on (check_accessibility). */
  'devInspect',
  /** Phone (full build, with `dev`): hand recording, a test app's screen recorded on the phone by the person (Record while testing); dev_status says so. */
  'devRecord',
  /** Phone (full build): agent.do runs intents (timers, alarms, links, notes, settings pages) and sets sliders and pickers, and agent.act takes view_id (AgentDo.kt). MCP direct tools need it. */
  'agentDo',
  /** Both: streams to this side are acked every 64 KB, and its own files keep about two round trips of the link in flight, not 4 MB (core/ackwindow.ts). */
  'fineAck',
  /** Phone: it can unlock this computer (unlock.*, docs/companion-protocol-unlock.md). Listed once Unlock this computer is on for it on the phone. */
  'unlock',
  /** Phone: a fingerprint can unlock this Mac's login keychain. Uses the same permission as unlock. */
  'loginKeychain',
  /** Phone: it approves sudo here with a fingerprint (sudo.*). Listed once Approve admin commands is on for it on the phone. */
  'sudo',
  /**
   * Both: the phone's mic as this computer's input device. The phone asks mic.start {stream, codec 'pcm', bits 16, rate 48000,
   * channels 1, hold} and sends raw PCM on the stream; either side ends it with a mic.stop event; mic.state {hold} when a held
   * mic is left on; the computer asks mic.ask {on} for its own toggle. Phone: listed once "Use the phone as a mic" is on for it.
   * Computer: listed where it can make the input device (macOS with the driver, Linux with pactl).
   */
  'mic',
  /**
   * Both: the phone as this computer's headset. The computer asks headset.start {stream, codec 'pcm', bits 16, rate 48000,
   * channels 2} and sends its own sound as raw PCM on the stream, which the phone plays as media; either side ends it with a
   * headset.stop event {reason?}; the phone sends headset.call {active} when a call rings or ends, and the computer pauses what
   * it plays, then plays it again; the phone asks headset.ask {on} from its tile. Phone: listed once "Play the computer's sound"
   * is on for it. Computer: listed where it can make the output (macOS with the driver, Linux with pactl and parec).
   */
  'headset',
] as const
export type Feature = (typeof FEATURES)[number]

export type ErrorCode = 'denied' | 'unsupported' | 'not_found' | 'busy' | 'failed'
export type Platform = 'android' | 'macos' | 'linux' | 'windows'

/** The phone's answer to screen.wake. [asked]: it turned the screen on or asked for its unlock step; false when it was already on and unlocked. */
export interface ScreenWoken {
  wasOn: boolean
  locked: boolean
  asked: boolean
}

export interface PhoneHandshake {
  name: string
  platform: string
  pairing: boolean
}

export interface DesktopHandshake {
  name: string
  platform: Platform
  mode: 'pair' | 'connect'
  /** Pair mode after a valid QR proof: the phone that scanned may skip the code. */
  qr?: boolean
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
  /** The phone's Do not disturb is on and did not let this one through. Older phones never send it. */
  dndSilenced?: boolean
}

/** A notification as the phone read it for the history: all its text and every message it held, no pictures or buttons. */
export interface LoggedNotif extends Pick<Notif, 'key' | 'pkg' | 'appName' | 'title' | 'text' | 'time' | 'messages'> {
  /** Its place in the phone's log; always goes up. */
  n: number
  subText?: string
  category?: string
  conversation?: { id: string; title?: string; group: boolean }
  /** Each line of a bundled notification (InboxStyle). */
  lines?: string[]
  /** The phone hid a sign-in code in it before it kept it. */
  codeHidden?: boolean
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
  /** Everyone in a group thread (`mms`), with their contact names in `names` ("" when unknown). */
  addresses?: string[]
  names?: string[]
  group?: boolean
}

export interface SmsMessage {
  id: string
  threadId: string
  address: string
  body: string
  time: number
  out: boolean
  /** The fields below come only with `mms`. */
  mms?: boolean
  /** Pictures and other attachments, never the words. */
  parts?: MmsPart[]
  /** Everyone a group MMS went to. */
  recipients?: string[]
  /** The sender's contact name. */
  name?: string
  /** Not downloaded by the phone's texting app yet. */
  waiting?: boolean
}

export interface MmsPart {
  partId: string
  mime: string
  name?: string
}

export type CallLogType = 'in' | 'out' | 'missed' | 'rejected' | 'blocked' | 'voicemail'

/** One call from the phone's call history (`calllog`). */
export interface CallLogEntry {
  callId: string
  number: string
  name?: string
  type: CallLogType
  time: number
  /** In ms. */
  duration: number
  /** A missed call nobody has looked at yet. */
  new?: boolean
  /** A private or unknown number; `number` is empty. */
  hidden?: boolean
  video?: boolean
}

/** An attachment for mms.send, streamed after the request. */
export interface MmsUpload {
  stream: number
  name: string
  size: number
  mime: string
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

/** One contact from contacts.list: every contact with a phone number. */
export interface PhoneContact {
  /** The phone's contact id; the same contact keeps it between lists. */
  id: string
  name: string
  numbers: string[]
  starred: boolean
  /** Left out where the phone doesn't keep it (Android 10 and newer never do). */
  timesContacted?: number
  lastContacted?: number
}

/** The contacts.list reply: the whole list, or `unchanged` when the computer already holds [rev]. */
export type ContactsList =
  | { rev: string; unchanged: true }
  | { rev: string; contacts: PhoneContact[]; truncated?: boolean }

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

/** A ranged photos.get or files.get answer: [length] bytes from [offset] follow on the stream; size is the whole file's. */
export interface MediaPart extends FileOffer {
  offset?: number
  length?: number
  /** files.get: when the file last changed, so parts of two versions are never mixed. */
  modified?: number
}

/** A file or folder in the phone's shared storage. `path` is absolute on the phone. */
export interface PhoneEntry {
  name: string
  path: string
  dir: boolean
  size: number
  modified: number
  mime?: string
  /** files.recent: when it came to the phone. */
  added?: number
}

/** Something in the phone's Trash, with the name and path it had. */
export interface TrashedEntry extends PhoneEntry {
  id: string
  deleted: number
}

/** What takes the space in a folder: [items] are directly in it, [biggest] are single files anywhere under it, both biggest first. */
export interface StorageUse {
  path: string
  total: number
  items: (PhoneEntry & { files: number })[]
  biggest: PhoneEntry[]
  /** Bytes in the Trash, not in [total]. */
  trash: number
  /** It ran out of time: what it had counted by then. */
  partial?: boolean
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
  /**
   * The phone's Sync Do not disturb: this computer goes quiet while the phone
   * is on Do not disturb. Absent from older phones, which always meant on.
   */
  dndSync?: boolean
  /** The phone's Show during Do not disturb, only ever true while [dndSync] is off. */
  dndShow?: boolean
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

/** What system.run runs on the phone (phones that list `system`). */
export type SystemCommand =
  | 'torch_on'
  | 'torch_off'
  | 'torch_toggle'
  | 'lock'
  | 'screenshot'
  | 'notifications'
  | 'quick_settings'
  | 'recents'
  | 'wifi_panel'
  | 'bluetooth_panel'
  | 'internet_panel'
  | 'volume_panel'

export interface SystemRunResult {
  command: SystemCommand
  /** What happened, in plain words ("Torch on", "Locked the phone"). */
  message: string
  /** Torch commands: whether the torch is on now. */
  torch?: boolean
  /** screenshot: whether the screenshot comes to this computer's clipboard (as a clip file.offer). */
  toClipboard?: boolean
}

/** clock.set: an alarm at a time or in some minutes, or a timer. */
export type ClockSet =
  | { kind: 'alarm'; hour: number; minute: number; label?: string }
  | { kind: 'alarm'; inMinutes: number; label?: string }
  | { kind: 'timer'; seconds: number; label?: string }

/** The phone handed it to its Clock app; an alarm says the time it was set for. */
export interface ClockHandedOff {
  handedOff: true
  kind: 'alarm' | 'timer'
  hour?: number
  minute?: number
  seconds?: number
  label?: string
  message: string
}

/** device.glance: only what the phone could read now. */
export interface DeviceGlance {
  /** When the next alarm rings (unix ms). */
  nextAlarm?: number
  steps?: number
  /** Today so far, summed as screentime.days sums its apps. Only with the screentime feature on for this computer. */
  screenTimeMinutes?: number
  battery?: number
  charging?: boolean
  /** Deep mode is running. */
  deep?: boolean
}

/** What a phone may ask a computer that lists `remote` to do (docs/companion-protocol-remote.md). */
export const REMOTE_ACTIONS = [
  'play_pause',
  'next',
  'prev',
  'volume_up',
  'volume_down',
  'mute',
  'volume_set',
  'lock',
  'slide_next',
  'slide_prev',
  'slides_start',
  'slides_end',
] as const
export type RemoteAction = (typeof REMOTE_ACTIONS)[number]

/** The computer's output volume, where it can read it. */
export interface RemoteVolume {
  volume?: number
  muted?: boolean
}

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
  /** When the running session began; newer phones only. */
  startedAt?: number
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
  /** Newer phones: the chat this talk is kept as in the phone's chat history, for chats.get and chats.send. */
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
  /** Newer phones: screen.key asks for a key frame. */
  keyFrames?: boolean
  /** Newer phones (Android 8+): control.touch moves one finger on the phone as the pointer moves. */
  touch?: boolean
  /** Newer phones: whether the low-latency encoder test mode runs. Left out by phones without it. */
  lowLatency?: boolean
  /** Phones that list mirrorTests: which test switches run. */
  frameRate60?: boolean
  threadBoost?: boolean
  thermal?: boolean
  /**
   * Phones that list mirror.protection, on Android 15 and later: whether the
   * phone blacks out the share while a notification shows (on), has that
   * turned off in Developer options (off), or could not read it (unknown).
   */
  protection?: 'on' | 'off' | 'unknown'
}

/**
 * The answer to a control.touch press. Newer phones, asked with `time: true`,
 * add [ptsUs]: when the finger went down, on the video stream's clock, so the
 * first picture at or after it is the first captured after the touch.
 */
export interface TouchDown {
  ptsUs?: number
}

/** A part of a touch sent as it happens (control.touch): the press, a move, the release, or a release the window lost. */
export type TouchPhase = 'down' | 'move' | 'up' | 'cancel'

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

/** A key control.input takes: every ControlKey, and undo, redo and the page keys. */
export type InputKey = ControlKey | 'undo' | 'redo' | 'page_up' | 'page_down'

/**
 * One part of a control.input, in the order typed. Text is committed at the
 * cursor after taking back [replace] UTF-16 units before it (an accent the
 * input method replaced). A key is pressed [count] times (a held key), with
 * Shift held when [shift] (selecting), moving or deleting a word, to the
 * line's start or end, or to the text's start or end with [by].
 */
export type InputOp = { text: string; replace?: number } | { key: InputKey; shift?: boolean; by?: 'word' | 'line' | 'doc'; count?: number }

/** A phone button or system action. */
export type ControlNav = 'back' | 'home' | 'recents' | 'notifications' | 'quick_settings' | 'lock' | 'volume_up' | 'volume_down'

/** The live phone camera as the computer shows it. */
export interface CameraState {
  /** Degrees to turn each frame clockwise so it stands upright. Changes when the phone turns. */
  rotation: 0 | 90 | 180 | 270
  facing: 'back' | 'front' | 'external'
  torch: boolean
  hasTorch: boolean
  canSwitch: boolean
}

export interface CameraStarted extends CameraState {
  stream: number
  width: number
  height: number
  codec: 'avc'
  /** Newer phones: camera.key asks for a key frame. */
  keyFrames?: boolean
}

/** A photo or scan taken on the phone; its bytes follow on [stream]. */
export interface CameraShot {
  stream: number
  name: string
  size: number
  mime: string
  mode: 'photo' | 'document'
  /** Pages in a scan. */
  pages?: number
}

type Empty = Record<string, never>

/** Requests the desktop sends: [params, reply data]. */
export interface Requests {
  'notif.list': [Empty, { items: Notif[] }]
  /**
   * Phones that list `notifHistory`: what came after [after] in the log named [log]. Asking also says that all up to
   * [after] is kept here, so the phone may drop it; an empty answer means there is no more. A phone whose log has another name starts from its beginning.
   * [off]: this computer keeps no history, so the phone keeps nothing for it.
   */
  'notif.history': [{ log?: string; after?: number; off?: boolean }, { log: string; items: LoggedNotif[]; last: number }]
  'notif.reply': [{ key: string; text: string }, Empty]
  'notif.action': [{ key: string; actionId: string }, Empty]
  'app.icon': [{ pkg: string }, { data: string }]
  'sms.threads': [{ limit?: number }, { threads: SmsThread[] }]
  'sms.messages': [{ threadId: string; before?: number; limit?: number }, { messages: SmsMessage[] }]
  'sms.send': [{ address: string; body: string }, Empty]
  'sms.thumb': [{ partId: string }, { data: string; w: number; h: number }]
  'sms.part': [{ partId: string }, { stream: number; size: number; mime: string; name: string }]
  'mms.send': [{ addresses: string[]; body?: string; attachments?: MmsUpload[] }, Empty]
  /** `readSync`: the thread was read on the computer. `how` says what the phone could do about it. */
  'sms.read': [{ threadId: string }, { how: 'app' | 'cleared' | 'none' }]
  'call.answer': [Empty, Empty]
  'call.decline': [Empty, Empty]
  'call.dial': [{ number: string }, Empty]
  'contacts.search': [{ q: string }, { contacts: Contact[] }]
  /** Phones that list `contacts`. [rev]: the revision the computer holds, answered with unchanged when it is still current. */
  'contacts.list': [{ rev?: string }, ContactsList]
  /** [after]: only calls from that time on, for an update of a list already kept. Older phones ignore it and send their whole list. */
  'calllog.list': [{ before?: number; after?: number; limit?: number }, { calls: CallLogEntry[] }]
  'photos.recent': [{ limit?: number; before?: number }, { photos: Photo[] }]
  'photos.thumb': [{ photoId: string }, { data: string }]
  'photos.get': [{ photoId: string; offset?: number; length?: number }, MediaPart]
  'files.roots': [Empty, { roots: StorageRoot[] }]
  'files.list': [{ path: string }, { path: string; entries: PhoneEntry[] }]
  'files.stat': [{ path: string }, { entry: PhoneEntry }]
  /** Phones that list `filesSearch`: names that hold every word of [q], best fit first. [limit] default 30, at most 100. */
  'files.search': [{ q: string; limit?: number }, { entries: PhoneEntry[]; truncated?: boolean }]
  /** [offset] and [length] only to phones that list `filesRange`. */
  'files.get': [{ path: string; offset?: number; length?: number }, MediaPart]
  'files.put': [{ path: string; name: string; size: number; stream: number }, { entry: PhoneEntry }]
  'files.mkdir': [{ path: string; name: string }, { entry: PhoneEntry }]
  'files.rename': [{ path: string; name: string }, { entry: PhoneEntry }]
  'files.delete': [{ paths: string[] }, { deleted: number }]
  /** The rest of files.* is for phones that list `filesManager`. [failed]: how many stayed where they were. */
  'files.move': [{ paths: string[]; to: string }, { entries: PhoneEntry[]; failed: number }]
  'files.thumb': [{ path: string }, { data: string }]
  'files.recent': [{ limit?: number }, { entries: PhoneEntry[] }]
  'files.usage': [{ path: string }, StorageUse]
  'files.trash': [{ paths: string[] }, { items: TrashedEntry[]; failed: number }]
  /** Phones that list `filesReplace`: the one at [path] takes [name] in its own folder, and what had that name goes to the Trash. */
  'files.replace': [{ path: string; name: string }, { entry: PhoneEntry }]
  'files.trashed': [Empty, { items: TrashedEntry[] }]
  'files.restore': [{ ids: string[] }, { entries: PhoneEntry[]; failed: number }]
  /** For good. Without [ids], everything in the Trash. */
  'files.trashEmpty': [{ ids?: string[] }, { deleted: number }]
  'device.status': [Empty, DeviceStatus]
  'ringer.set': [{ mode: Ringer }, Empty]
  'dnd.set': [{ on: boolean }, Empty]
  /** Phones that list `launcher`: the media volume a step up or down, or set to [level]; neither reads it. Needs `device`. */
  'device.volume': [{ step?: -1 | 1; level?: number }, { level: number; min: number; max: number }]
  'find.ring': [{ on: boolean }, Empty]
  /** Phones that list `screenWake`: the screen on and the phone's own unlock step up. [locked] is how it was when asked; the person still unlocks it. */
  'screen.wake': [Empty, ScreenWoken]
  /** Phones that list `glance`. */
  'device.glance': [Empty, DeviceGlance]
  /** Phones that list `system`. Runs straight away; nothing asks on the phone. */
  'system.run': [{ command: SystemCommand }, SystemRunResult]
  /** Phones that list `clock`. */
  'clock.set': [ClockSet, ClockHandedOff]
  'media.control': [{ action: MediaAction }, Empty]
  /** `now`: the phone's clock (unix ms) as it answered, so the computer knows its current period. `service`: newer phones, the 16-bit service UUID the beacon lists ("ca1e"). */
  'proximity.key': [Empty, { key: string; epochMs: number; now?: number; service?: string }]
  /** Gives the phone K, which opens this computer's sealed password; it answers with its keys (base64 SPKI). */
  'unlock.setup': [{ k: string }, { unlockKey: string; approveKey?: string }]
  /** A round trip, timed: unlocking needs the phone beside the computer. */
  'unlock.ping': [Empty, Empty]
  /** K and the phone's signature over unlockPayload (main/unlockcore.ts); askFirst waits for a fingerprint. */
  'unlock.ask': [{ nonce: string; t: number; askFirst: boolean }, { sig: string; key: 'unlock' | 'approve'; k: string }]
  'unlock.keychain': [{ nonce: string }, { sig: string; k: string }]
  'unlock.forget': [Empty, Empty]
  /**
   * One of macOS's own administrator prompts (the CalmOSAuth plugin): shown on the phone with the app and right,
   * the signature over authPayload (main/unlockcore.ts) after a fingerprint, and K for the sealed password.
   */
  'unlock.auth': [{ nonce: string; user: string; host: string; right: string; client: string }, { sig: string; k: string }]
  /** The phone's fingerprint-bound key, for pam_calmos to pin. */
  'sudo.key': [Empty, { key: string }]
  /** Shown on the phone with the full command; the signature over sudoPayload after a fingerprint. */
  'sudo.ask': [{ nonce: string; user: string; host: string; command: string }, { sig: string }]
  'apps.list': [Empty, { apps: PhoneApp[] }]
  'app.open': [{ pkg: string; shortcutId?: string }, Empty]
  'app.shortcuts': [{ pkg: string }, { shortcuts: AppShortcut[] }]
  /** Phones that list `launcher`: the home screen's pages that open now, and whether Do not disturb can change. */
  'launcher.caps': [Empty, { screens: string[]; dndAccess: boolean }]
  /** Phones that list `launcher`: brings the home screen to the front on one of its pages, or opens Android's Do not disturb access page. */
  'launcher.open': [{ screen: LauncherTarget }, Empty]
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
  /** [rotate]: the frame turns with the phone (newer phones). [bitrate] in bits per second. [lowLatency]: the encoder test mode (newer phones). */
  /** startBitrate (newer phones, adaptive bit rate only): run the encoder this low at first, climbing toward bitrate as the link keeps up. */
  'screen.start': [{ maxSize?: number; rotate?: boolean; bitrate?: number; startBitrate?: number; lowLatency?: boolean; frameRate60?: boolean; threadBoost?: boolean; thermal?: boolean }, ScreenStarted]
  /** Phones that list `screenResume`: takes back a share whose connection dropped, by the stream it had. Replies as screen.start does, with a new stream. */
  'screen.resume': [{ stream: number }, ScreenStarted]
  /**
   * Newer phones: a new size or bit rate for the running share, keeping the phone awake while controlled, the encoder test mode, and [paused] video while the window is out of sight.
   * [stats]: screen.stats every 2 s while true (phones that echo `stats` in the reply).
   */
  'screen.set': [
    { maxSize?: number; bitrate?: number; awake?: boolean; lowLatency?: boolean; interactive?: boolean; stats?: boolean; paused?: boolean; frameRate60?: boolean; threadBoost?: boolean; thermal?: boolean },
    { width: number; height: number; awake?: boolean; lowLatency?: boolean; interactive?: boolean; stats?: boolean; paused?: boolean; frameRate60?: boolean; threadBoost?: boolean; thermal?: boolean },
  ]
  /** Newer phones (keyFrames in the screen.start reply): a key frame for a decoder that lost the picture. */
  'screen.key': [Empty, Empty]
  /**
   * Phones that list `mirror.audio`: the phone's sound on or off for the share this computer runs.
   * [mutePhone], phones that list `mirror.audio.mute`: the phone goes quiet while its sound plays here; sent again with on: true to change it.
   */
  'screen.audio.set': [{ on: boolean; mutePhone?: boolean }, ScreenAudio]
  /** One touch drawn on the mirror: x, y (0..1 of the frame) and ms since the press, flat. */
  /** [wait]: newer phones answer once the gesture has played, so the next one never cuts it off. */
  'control.gesture': [{ path: number[]; wait?: boolean }, Empty]
  /** Newer phones (touch in the screen.start reply): the press of a touch sent as it happens. Its moves and release are events (Actions.controlTouch). */
  'control.touch': [{ phase: 'down'; path: number[]; time?: boolean }, TouchDown]
  /** Phones listing `pinch`: two fingers down for a pinch sent as it happens, path [ax, ay, bx, by, t]. Its moves and release are events (Actions.controlPinch). */
  'control.pinch': [{ phase: 'down'; path: number[] }, Empty]
  'control.text': [{ text: string }, Empty]
  'control.key': [{ key: ControlKey }, Empty]
  'control.nav': [{ action: ControlNav }, Empty]
  /** Phones that list typing: what the keyboard typed since the last one, in order. */
  'control.input': [{ ops: InputOp[] }, Empty]
  /** Newer phones: ends control for this share, like a tap on the phone's pill. */
  'control.stop': [Empty, Empty]
  /** Phones that list controlResume: control back for this share, after this computer stopped it with control.stop. */
  'control.resume': [Empty, { control?: boolean }]

  'camera.capture': [{ mode: 'photo' | 'document' }, CameraShot]
  'camera.start': [{ facing?: 'back' | 'front'; maxSize?: number }, CameraStarted]
  'camera.set': [{ facing?: 'back' | 'front'; torch?: boolean }, CameraState]
  /** Newer phones (keyFrames in the camera.start reply): a key frame for a decoder that lost the picture. */
  'camera.key': [Empty, Empty]
}

/** The phone's sound during a share: on with its AAC stream, or off with why. */
/** on: the phone is quiet; off: it isn't (yet); unsupported: its own volume lowers the shared sound too, so it keeps playing. */
export type PhoneMuteState = 'on' | 'off' | 'unsupported'

export interface ScreenAudio {
  on: boolean
  /** permission (no audio permission on the phone yet), failed, unsupported. */
  reason?: string
  stream?: number
  codec?: 'aac'
  rate?: number
  channels?: number
}

/**
 * What the phone's own status bar shows, sent during a share (`mirror.statusBar`).
 * The whole state each time, but each app's icon only once. Every field may be
 * missing: the phone sends what it can read with what it was allowed.
 */
export interface ScreenStatusBar {
  /** The phone's clock: 24-hour or not, its time zone and its UTC offset in minutes now. */
  h24?: boolean
  zone?: string
  offset?: number
  battery?: number
  charging?: boolean
  ringer?: Ringer
  dnd?: boolean
  /** On Wi-Fi; its signal 0..4 when known. */
  wifi?: boolean
  wifiLevel?: number
  /** The mobile signal 0..4, the network's name (5G, LTE, 3G...) and whether mobile data is in use. */
  cell?: number
  cellType?: string
  data?: boolean
  noSim?: boolean
  airplane?: boolean
  bluetooth?: boolean
  btConnected?: boolean
  vpn?: boolean
  /** An alarm is set. */
  alarm?: boolean
  /** Apps with notifications in the status bar, newest first, and the small icons not sent before (PNG base64, white on clear). */
  apps?: string[]
  icons?: Record<string, string>
}

/** Why a share can't show the phone's screen: off, the phone's own app lock on top, or a share of one app that is out of sight. */
export type ScreenHidden = 'off' | 'app_lock' | 'one_app'

export type RequestType = keyof Requests
export type RequestParams<K extends RequestType> = Requests[K][0]
export type RequestResult<K extends RequestType> = Requests[K][1]

/** Events the phone sends (no id, no reply). */
export interface PhoneEvents {
  hello: { v: number; app: string; features: string[]; usage?: { share: boolean; id?: string } }
  /** Newer phones, the moment their Wi-Fi addresses change: the same `lan` as in hello, so a session moves to the same Wi-Fi at once. */
  lan: { lan: string[] }
  appearance: Appearance
  'notif.posted': Notif
  'notif.removed': { key: string }
  /** Phones that list `notifHistory`: there is more in notif.history for this computer. */
  'notif.logged': Empty
  otp: Otp
  'sms.new': { message: SmsMessage }
  /** `readSync`: these threads were read on the phone. */
  'sms.read': { threadIds: string[] }
  /** The call history changed; ask calllog.list again. */
  'calllog.changed': Empty
  /** Phones that list `contacts`: the contacts changed; [rev] is the new revision. */
  'contacts.changed': { rev: string }
  /** Phones that list `appsChanged`: an app was installed, removed or changed; ask apps.list again. */
  'apps.changed': Empty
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
  /** Newer phones: whether the share can show the phone's screen now; [reason] while it can't; [paused] when the phone paused the picture for it (its screen is off). */
  'screen.state': { shown: boolean; reason?: ScreenHidden | string; paused?: boolean }
  /** Phones that list `mirror.audio`: whether the phone's sound plays here now; names its stream while it does. */
  'screen.audio': ScreenAudio
  /** Phones that list `mirror.audio.mute`, to a computer that sent mutePhone, while the sound plays: whether the phone is quiet now, on every change. */
  'screen.audio.mute': { mute: PhoneMuteState }
  /** Phones that list `mirror.statusBar`, to computers that list it, during a share: what the phone's status bar shows, on every change. */
  'screen.statusBar': ScreenStatusBar
  /** Newer phones, while this computer asked with screen.set `stats: true`: the screen encoder's numbers, every 2 s. */
  'screen.stats': { bitrate?: number; frames?: number; dropped?: number; ms?: number; unacked?: number; nudge?: boolean; wifiLock?: string[]; inFront?: boolean }
  /** Newer phones, to computers that list `mirror.nudge`, while the person controls the phone from the mirror: nothing but traffic that keeps the phone's Wi-Fi awake. Ignored. */
  'screen.nudge': Empty
  /** Control is off for the share running now (control is off on the phone for this computer, or the person stopped it there); the share goes on. */
  'control.state': { on: boolean }
  'camera.state': CameraState
  /** The live camera ended on the phone; [reason] in plain words when there is one. */
  'camera.stop': { reason?: string }
  unpair: Empty
}

export type PhoneEventType = keyof PhoneEvents
