// The typed surface between the renderer and the main process.
import type {
  Appearance,
  CallState,
  CameraState,
  DeepState,
  DeviceStatus,
  Feature,
  LiveUpdate,
  MediaState,
  Notif,
  PhoneEntry,
  PhoneMuteState,
  Otp,
  ProfileState,
  RequestParams,
  RequestResult,
  RequestType,
  ChatStep,
  ScreenStarted,
  SyncItem,
  SmsMessage,
  SyncKind,
  TouchPhase,
} from './protocol'
import type { UsageFeature } from './analytics'
import type { Unshared } from './buildshares'
import type { OpenWhere, RichBanner } from './richnotif'
import type { MirrorPrefs, Turn } from './mirrorframe'
import type { RecordingExt } from './recording'
import type { LauncherMenuState, LauncherScreen } from './launcher'
import type { DropProgress, DropResult } from './mirrordrop'
import type { BannerCorner, BannerDisplay, BannerKeepS, MutedApps } from './banners'
import type { HistoryItem, HistoryKeepDays, HistoryPage, HistoryQuery, HistoryStats } from './history'
import type { AgentAppId } from './agentapps'
import type { MirrorSummary } from './mirrorsummary'
import type { DeepDone } from './home'
import type { FileWork } from './filework'
import type { Named } from './clashes'
import type { RouteStatus } from './routes'
import type { Held, HeldSend } from './outbox'
import type { ExtraShortcutId, KeyState, SetShortcutOutcome, ShortcutId, ShortcutState } from './shortcuts'
import type { BarAction, BarData, BarOutcome } from './bar'
import type { MemoryChange } from './palette'
import type { BarTime } from './bartiming'

/** usb: the phone's link port forwarded over the cable with adb (main/usb.ts). relay: the CalmOS relay (core/relay.ts). */
export type PathKind = 'lan' | 'tailscale' | 'usb' | 'relay'
export type OsName = 'darwin' | 'linux' | 'win32'

/** Paper is the flat black or white look; Liquid glass is macOS only. */
export type Look = 'paper' | 'liquid'

export interface Settings {
  clipboardSync: boolean
  startAtLogin: boolean
  /** Pictures and sender photos from phone notifications, in banners and on the Notifications page. */
  notifPictures: boolean
  /** Ask's global shortcut; '' when off. */
  shortcut: string
  /** The other global shortcuts (shared/shortcuts.ts): '' when off, missing for the default. Changed only with setShortcut. */
  shortcuts: Partial<Record<ExtraShortcutId, string>>
  blockedApps: string[]
  blockedSites: string[]
  extensionToken: string
  /** Let phone control this computer: lists `remote` in hello. */
  phoneRemote: boolean
  /** Lock when my phone walks away (docs/companion-protocol-remote.md). Off by default. */
  nearbyLock: boolean
  /** How long the phone must be away before the lock: 15, 30, 60 or 120 s. */
  nearbyGraceS: number
  nearbyRange: NearbyRange
  /** macOS: no Dock icon while only the tray is showing. */
  hideDockInBackground: boolean
  /** Anonymous usage stats; see main/analytics.ts. */
  shareUsage: boolean
  /** macOS only; other systems always draw Paper. */
  look: Look
  /** "Send to phone" in Windows' Send to menu and Linux file managers (see main/sendto.ts). */
  sendToMenus: boolean
  // Notification history (main/history.ts).
  /** Keep every phone notification on this computer, to search later. */
  notifHistory: boolean
  /** How long, in days; 0 keeps it forever. */
  notifHistoryDays: HistoryKeepDays
  /** The phone the person picked to act on when several are paired; '' or missing picks by itself (shared/pairing.ts). */
  phoneChoice?: string
  // Banners (shared/banners.ts).
  /** Phone notifications as banners in the corner of the screen. */
  bannerShow: boolean
  /** Seconds a banner stays: 4, 6 or 10, or 0 until dismissed. */
  bannerKeepS: BannerKeepS
  /** Top right or bottom right. */
  bannerCorner: BannerCorner
  /** The display with the pointer, or the main display. */
  bannerDisplay: BannerDisplay
  /** Apps whose banners are stopped here. Changed only with muteBanners. */
  bannerMuted: MutedApps
  /** Search or ask finds the phone's contacts, kept on this computer; off drops them. */
  barContacts: boolean
  /** A quiet banner when the phone is at 15% (main/notices.ts batteryMoment). */
  batteryLowBanner: boolean
  /** A quiet banner when the phone is fully charged. */
  batteryFullBanner: boolean
  /** Where screenshots, recordings, photos, scans and files from the phone are saved; '' for Downloads/CalmOS. Changed only with chooseSaveFolder and resetSaveFolder. */
  saveFolder: string
  /** Let AI agents use the phone through the local MCP server (main/mcp). Off by default. */
  agentsOn: boolean
  /** Agents that may connect, each with its own token. Changed only with agentAdd, agentRemove, agentInstall and agentUninstall. */
  agents: AgentToken[]
  /** The phone unlocks this Mac when you sit down with it (main/unlock.ts). Off by default; changed only with unlockSetup and unlockForget. */
  unlockWithPhone: boolean
  /** Unlocking waits for a fingerprint on the phone each time, rather than going ahead while the phone is unlocked. */
  unlockAskFirst: boolean
  /** sudo in Terminal asks the phone first (native/pam_calmos). Off by default; changed only with sudoInstall and sudoUninstall. */
  sudoWithPhone: boolean
  /** macOS's own administrator prompts ask the phone first (native/pam_calmos/calmos_auth.c). Off by default; changed only with authInstall and authUninstall. */
  adminPromptsWithPhone: boolean
  /** This computer's sound goes to the phone whenever it connects (main/headset.ts). Off by default. */
  headsetAuto: boolean
}

/** One agent's access to the MCP server. Only the token's SHA-256 is kept; the token itself is shown once. */
export interface AgentToken {
  id: string
  /** What the phone calls it, such as "Claude Code". */
  name: string
  /** SHA-256 of the token, hex. */
  hash: string
  createdAt: number
  lastUsed?: number
  /** The coding agent this key was made for, when one was picked in Settings. */
  app?: AgentAppId
  /** CalmOS put this key into that agent's settings with Install, so removing it can take it out there too. */
  installed?: true
}

/** One coding agent as Settings > AI agents lists it (main/mcp/agentconfig.ts). */
export interface AgentAppState {
  id: AgentAppId
  /** Installed on this computer: its command, its app or its settings folder is there. */
  found: boolean
  /** Its settings already have a calmos server. */
  connected: boolean
  /** How Install goes: its own command, an edit of its settings file, or not at all (copy and prompt only). */
  via: 'cli' | 'file' | null
}

/** What Install or Remove did, in words for Settings. */
export interface AgentInstallOutcome {
  ok: boolean
  message: string
}

/** A new agent's token, returned once by agentAdd. */
export interface NewAgent {
  id: string
  name: string
  token: string
}

/** The MCP server for agents, as Settings shows it. */
export interface AgentServerStatus {
  /** Listening now. */
  on: boolean
  /** Why it could not start, such as its port being taken. */
  error?: string
  url: string
}

/** Where things from the phone are saved now (main/savefolderPure.ts), for Settings and the save buttons. */
export interface SaveTo {
  /** "Downloads/CalmOS", or a chosen folder's own name. */
  label: string
  path: string
  chosen: boolean
  /** The chosen folder is not there now, so the default is used meanwhile. */
  missing: boolean
}

/** Updates as Settings > About shows them. off: this copy does not update itself, with why. */
export type UpdateStatus =
  | { kind: 'off'; reason: string }
  | { kind: 'idle'; checked: 'ok' | 'failed' | null }
  | { kind: 'checking' }
  | { kind: 'downloading'; version: string }
  | { kind: 'ready'; version: string }

/** Unlock with phone and sudo with phone, for Settings (main/unlock.ts). */
export interface UnlockStatus {
  unlockSupported: boolean
  sudoSupported: boolean
  /** Set up and on. */
  unlockOn: boolean
  sudoOn: boolean
  /** macOS's own administrator prompts (System Settings, installers) with the phone. */
  authSupported: boolean
  authOn: boolean
  /** Installed, but Unlock with phone was turned off or set up with another phone since: prompts ask for the password until it is turned off and on again. */
  authStale: boolean
  /** On, but admin prompts can't reach the phone now, in plain words: the plugin was taken out, an older install covers only some prompts, or the phone isn't offering unlock. */
  authProblem?: string
  /** Turning it on again (the installer) fixes [authProblem]: Settings shows a Fix or Update button. */
  authFix?: boolean
  /** How the last admin prompt went, for half an hour after it. */
  authLast?: string
  phoneName?: string
  /** A connected phone has the matching switch on for this computer. */
  phoneOffersUnlock: boolean
  phoneOffersSudo: boolean
  /** Why the last unlock did not work, until the next one does. */
  note?: string
}

export interface UnlockOutcome {
  ok: boolean
  message: string
}

/** How far counts as near: close by, the same room, or anywhere the beacon is heard. */
export type NearbyRange = 'close' | 'room' | 'any'

/** Nearby on this computer, for Settings. */
export interface NearbyStatus {
  /** unsupported: cannot listen here. phone_off: no phone has Nearby on. blocked: Bluetooth off or not allowed. */
  state: 'unsupported' | 'phone_off' | 'blocked' | 'listening'
  reason?: string
  /** A phone's beacon is near right now. */
  near: boolean
  phoneName?: string
}

export interface PhoneSummary {
  id: string
  name: string
  path: PathKind | null
  lastSeen: number | null
  connected: boolean
  /** While away: when the next dial is due; null while one is under way. */
  nextTry: number | null
  /** What its build of CalmOS can't share at all, kept while it is away too (shared/buildshares.ts). */
  unshared?: Unshared[]
}

export interface Candidate {
  key: string
  name: string
  host: string
  port: number
  /** The route pairing dials: the same Wi-Fi when the phone is on it, else Tailscale. */
  path: PathKind
  /** Every route the phone was seen on. */
  routes?: PathKind[]
  fingerprint?: string
  /** Its Tailscale name, when it is on the tailnet too; pairing saves it. */
  tailscaleName?: string
  /** Its Tailscale address when [host] is a Wi-Fi one; pairing tries it if Wi-Fi does not answer. */
  tailscaleHost?: string
  /** Its forwarded USB address, when it is plugged in too. */
  usbHost?: string
  /** Its static public key (hex) while it is on this computer's relay account: pairing goes over the relay, and the phone asks. */
  relayKey?: string
  paired: boolean
}

/**
 * [asked]: the phone asked to pair, over the relay. The computer asks the
 * person wherever they are, not only on the pairing page.
 */
export type Pairing = { asked?: boolean } & (
  | { stage: 'connecting'; name: string }
  | { stage: 'code'; name: string; code: string; until: number }
  /** The person clicks Pair here: a phone that scanned the QR code, or one that asked to pair. */
  | { stage: 'confirm'; name: string; code: string; until: number }
  | { stage: 'done'; name: string }
  /**
   * [retry] is what Try again dials: the same phone. [waiting]: its Pair a
   * computer page was closed, and CalmOS tries again by itself until it opens.
   */
  | { stage: 'failed'; name: string; message: string; retry?: string; waiting?: boolean }
)

export interface Transfer {
  id: string
  name: string
  size: number
  done: number
  direction: 'in' | 'out'
  state: 'running' | 'done' | 'failed'
  path?: string
  /** Why a failed transfer stopped, in plain words. */
  reason?: string
}

export interface LivePhone {
  id: string
  name: string
  connected: boolean
  path: PathKind | null
  /** The session runs over Tailscale through a relay server, not directly. */
  relayed?: boolean
  /** The session runs over Tailscale directly, to the phone's address on this computer's own network. */
  tailnetOnLan?: boolean
  /**
   * Over Tailscale, where it reaches the phone: directly on this computer's
   * own network (`lan`), on another private network, over the internet,
   * through a relay, or `unknown` (Tailscale did not say).
   */
  tailnetVia?: 'lan' | 'private' | 'internet' | 'relay' | 'unknown'
  /** Where the phone's own Wi-Fi is, as it said in its hello: on this computer's network, another, none. */
  phoneWifi?: 'here' | 'elsewhere' | 'none'
  /** A move to the phone's address on this Wi-Fi was tried lately and nothing answered there. */
  lanRefused?: boolean
  /** A move to a better route waits for the share to end. */
  routeHeld?: boolean
  /** This session ended a long away that began then (main/notices.ts backFrom); null after a short one. */
  backFrom?: number | null
  /** The deep mode session that ended last, for a line on Home (shared/home.ts followDeep). */
  deepDone?: DeepDone | null
  features: Feature[]
  appearance: Appearance | null
  device: DeviceStatus | null
  media: MediaState | null
  liveUpdates: LiveUpdate[]
  deep: DeepState | null
  profile: ProfileState | null
  call: CallState | null
  otp: Otp | null
  notifications: Notif[]
  sync: Partial<Record<SyncKind, { items: SyncItem[]; at: number }>>
  /** Calls this computer saw ring or placed, newest first. The phone has no call log to share. */
  recentCalls: RecentCall[]
}

export interface RecentCall {
  number: string
  name?: string
  time: number
}

export interface Snapshot {
  os: OsName
  desktopName: string
  /** False when safeStorage cannot hold the key (Linux without a keyring). */
  keysAvailable: boolean
  phones: PhoneSummary[]
  candidates: Candidate[]
  pairing: Pairing | null
  phone: LivePhone | null
  settings: Settings
  nearby: NearbyStatus
  unlock: UnlockStatus
  transfers: Transfer[]
  /** Copies, downloads and uploads under way, newest first, and for a few seconds how each ended. */
  work: FileWork[]
  /** The newest drop on the phone screen window still on its way, for the card over the screen. */
  drop: DropProgress | null
  /** Every global shortcut: what it is set to, whether it works, and why not. */
  shortcuts: Record<ShortcutId, ShortcutState>
  /** Keys given to rows from the bar, in the order they were set (Settings > Keyboard shortcuts, From the bar). */
  barShortcuts: { id: string; title: string; state: KeyState }[]
  notes: {
    tray?: string
    /** About the global shortcuts as a whole, such as the desktop asking to confirm them. */
    shortcut?: string
    activity?: string
    /** Why pairing is off: no safe place for the key. */
    keys?: string
    /** How to use the USB cable, or how it is going (main/usb.ts usbNote). */
    usb?: string
  }
  version: string
  fingerprint: string
  extensionConnected: boolean
  /** A paired phone has Share anonymous usage off, so this computer sends nothing either. */
  usagePhoneOff: boolean
  /** The phone screen window, for Home's phone card. */
  mirror: MirrorSummary
  /** While the focused phone is away: each route CalmOS tries and what it found. Empty while connected. */
  routes: RouteStatus[]
  /** While away: the one thing most worth checking, from the last dial (shared/routes.ts thingsToCheck). */
  routeHint: string | null
  /** Replies and texts that wait for the focused phone to come back, or did not go once it did. */
  held: Held[]
  update: UpdateStatus
  saveTo: SaveTo
  agentServer: AgentServerStatus
  /** Liquid glass draws plainly in every window: the Mac is in Low Power Mode, or Reduce transparency is on. */
  plainGlass: boolean
  relay: RelayStatus
}

/** Signing in to the relay (main/relayauth.ts). Signed in is the relay on. */
export interface RelayStatus {
  /** The Google account's email while signed in. */
  email: string | null
  /** A sign-in waits for the browser. */
  signingIn: boolean
  /** Why the last sign-in did not finish, or why the relay signed this computer out. */
  error?: string
  /** A paired phone said in its hello that it is signed in with another Google account. */
  otherAccount?: boolean
}

export type View =
  | 'home'
  | 'notifications'
  | 'messages'
  | 'calls'
  | 'photos'
  | 'files'
  | 'apps'
  | 'lists'
  | 'chats'
  | 'time'
  | 'settings'

/** A reply sent now, held until the phone is back, or refused. */
export type ReplyOutcome = { ok: true; held: boolean } | { ok: false; code: string; msg: string }

export type RequestOutcome<K extends RequestType> =
  | { ok: true; data: RequestResult<K> }
  | { ok: false; code: string; msg: string }

export interface DesktopDay {
  date: string
  apps: { name: string; minutes: number }[]
}

export interface CallAudioStatus {
  supported: boolean
  reason?: string
  checks: { label: string; ok: boolean; detail?: string }[]
  configured: boolean
}

/** The phone's mic as an input device here; see main/phonemic.ts. */
export interface PhoneMicStatus {
  supported: boolean
  /** The phone's mic can come here now. */
  ready: boolean
  /** Mac: the CalmOS Phone Mic driver is in /Library/Audio/Plug-Ins/HAL. Linux: pactl is there. */
  installed: boolean
  /** Mac: this build carries the driver and its installer. */
  canInstall: boolean
  reason?: string
  /** The input device's name, as apps list it. */
  device: string
  /** The mic is on here now, from [phone]. */
  active: boolean
  phone: string | null
  /** Held on the phone (hold to talk) rather than left on. */
  hold: boolean
  checks: { label: string; ok: boolean; detail?: string }[]
}

/** Whether this computer's sound can play on the phone; see main/headset.ts. */
export interface PhoneHeadsetStatus {
  supported: boolean
  /** The sound can go to the phone now. */
  ready: boolean
  /** Mac: the CalmOS Phone driver is in /Library/Audio/Plug-Ins/HAL. Linux: pactl and parec are there. */
  installed: boolean
  /** Mac: this build carries the driver and its installer. */
  canInstall: boolean
  reason?: string
  /** The output device's name, as the Sound menu lists it. */
  device: string
  /** The sound plays on [phone] now. */
  active: boolean
  phone: string | null
  /** A call is on at the phone, and the sound here is paused for it. */
  calling: boolean
  /** Starts by itself whenever the phone connects (Settings.headsetAuto). */
  auto: boolean
  checks: { label: string; ok: boolean; detail?: string }[]
}

/** Whether meeting apps can pick the phone camera here; see main/vcam.ts. */
export interface VirtualCameraStatus {
  supported: boolean
  /** Ready to turn on now. */
  ready: boolean
  reason?: string
  /** The loopback camera's name, as meeting apps list it. */
  device?: string
  /** A command for the person to run once, when the loopback camera is missing. */
  setup?: string
  checks: { label: string; ok: boolean; detail?: string }[]
}

/** A photo or scan from the phone camera, saved in the save folder. */
export type CameraShotOutcome =
  | { ok: true; name: string; path: string; copied: 'image' | 'file' | null }
  | { ok: false; code: string; msg: string }

/** A phone answer kept on disk from an earlier run; see main/cache.ts. */
export interface CachedAnswer {
  phoneId: string
  t: RequestType
  params: unknown
  data: unknown
  /** When the phone gave it. */
  at: number
}

/** Something on the phone the viewer can show, save, copy, drag or open. */
export type PhoneItem = { kind: 'photo' | 'video'; id: string; name: string } | ({ kind: 'file' } & PhoneEntry)

export interface OpenWithApp {
  id: string
  name: string
  isDefault: boolean
  /** A data URL, macOS only. */
  icon: string | null
}

/** How a drag of phone files out of the window ended: taken by another app, let go over one that did not take it, or back in CalmOS. */
export type DragOutEnd = 'dropped' | 'nowhere' | 'inside'

/** Local actions handled in the main process. */
export interface Actions {
  request<K extends RequestType>(t: K, params: RequestParams<K>, tag?: string): Promise<RequestOutcome<K>>
  /** call.dial that also keeps [name] for Recent in Calls. */
  dial(number: string, name?: string): Promise<RequestOutcome<'call.dial'>>
  event(t: 'notif.dismiss' | 'clip.set' | 'link.open', fields: Record<string, string>): Promise<void>
  /** Pairs a found phone, or a typed address as `addr:host[:port]`. False when there is nothing to dial. */
  pair(candidateKey: string): Promise<boolean>
  pairCancel(): Promise<void>
  /** Shows a pairing QR code: a fresh `calmos://pair` link, null without a key. Found phones are dialed until one proves it scanned it; then Pairing asks to confirm. */
  qrStart(): Promise<string | null>
  /** Stops dialing for the QR code; it no longer pairs. */
  qrStop(): Promise<void>
  /** The person clicked Pair for the phone that scanned the QR code. */
  qrConfirm(): Promise<void>
  unpair(phoneId: string): Promise<void>
  /** Sends a reply or a text now, or holds it for the phone's return when it surely did not go (shared/outbox.ts). */
  replySend(send: HeldSend): Promise<ReplyOutcome>
  /** Lets a held reply go without sending it. False once it is on its way. */
  heldDrop(id: string): Promise<boolean>
  /** Dials away phones now instead of waiting out the backoff. */
  tryNow(): Promise<void>
  /** Signs in to the relay with Google in the browser. */
  relaySignIn(): Promise<void>
  /** Stops a sign-in that waits for the browser. */
  relayCancel(): Promise<void>
  relaySignOut(): Promise<void>
  refreshCandidates(): Promise<void>
  setSettings(patch: Partial<Settings>): Promise<void>
  /** Sets one global shortcut ('' turns it off), refused with the reason when something else holds it. */
  setShortcut(id: ShortcutId, accelerator: string): Promise<SetShortcutOutcome>
  /** Puts one global shortcut back to what it is out of the box, checked like a new one. */
  resetShortcut(id: ShortcutId): Promise<SetShortcutOutcome>
  /** Settings is recording a shortcut: the others step aside meanwhile, so their keys reach it. */
  shortcutRecording(on: boolean): Promise<void>
  /**
   * Gives a bar row a global key, checked like the other shortcuts; '' takes it
   * away. [row] says what the row is and runs, from the bar; Settings leaves it out to change a key.
   */
  setBarShortcut(id: string, accelerator: string, row?: { title: string; action?: BarAction; fill?: string }): Promise<SetShortcutOutcome>
  sendFiles(paths: string[]): Promise<void>
  sendText(text: string): Promise<'link' | 'clip'>
  openDownload(path: string): Promise<void>
  /** Sends a stopped file to the phone again. */
  retryTransfer(id: string): Promise<void>
  /** chats.send with photos and files from this computer; their bytes stream right after the request. */
  chatSend(params: { chatId?: string; text: string; paths: string[] }, tag: string): Promise<RequestOutcome<'chats.send'>>
  /** Opens a photo or file from a chat in its app on this computer. */
  chatOpenFile(attachmentId: string, name: string): Promise<boolean>
  /** mms.send with pictures from this computer; their bytes stream right after the request. */
  mmsSend(params: { addresses: string[]; body: string; paths: string[] }): Promise<RequestOutcome<'mms.send'>>
  /** Opens a picture or file from a text in its app on this computer. */
  smsOpenPart(partId: string, name: string): Promise<boolean>
  /** Fetches the full item to disk, so a drag can start right away. */
  itemPrefetch(item: PhoneItem): Promise<boolean>
  /** Waits a moment for items still on their way. False when they did not arrive in time. */
  itemDrag(items: PhoneItem[]): Promise<boolean>
  /** Whether filesDragOut works here: macOS only. */
  canDragOut(): Promise<boolean>
  /**
   * Drags phone files and folders out before they are here; what they are
   * dropped on gets them straight from the phone. Call with the mouse button
   * down. [mark] is the drag type this page knows its own drag by. Answers
   * when the drag is over, null when it never began.
   */
  filesDragOut(entries: PhoneEntry[], mark: string): Promise<DragOutEnd | null>
  /** Copies the full item into the save folder; with [replace], in place of what has its name there, which goes to the computer's Trash. */
  itemSave(item: PhoneItem, replace?: boolean): Promise<boolean>
  itemCopyImage(item: PhoneItem): Promise<boolean>
  /** Opens the item with the computer's own app for it. */
  itemOpen(item: PhoneItem): Promise<boolean>
  /** Apps on this computer that can open the item, default first. */
  itemApps(item: PhoneItem): Promise<OpenWithApp[]>
  /** Opens the item with an app from itemApps, or, with null, one the user picks. */
  itemOpenWith(item: PhoneItem, appId: string | null): Promise<boolean>
  /** Puts the items on the clipboard as files, to paste into a folder. macOS and Linux. */
  itemCopyFiles(items: PhoneItem[]): Promise<boolean>
  /** Fetches what a drag to another app needed but was not here yet; the pill says when it can be dragged again. */
  itemsReady(items: PhoneItem[]): Promise<boolean>
  /** The phone item behind each local path that is one of CalmOS's own fetched copies, else null: a phone file dragged out and back. */
  itemsAt(paths: string[]): Promise<(PhoneItem | null)[]>
  /** Stops a copy, download or upload; the half that came is deleted. */
  stopWork(id: string): Promise<void>
  /** Shows what [work] saved in its folder. */
  showWork(id: string): Promise<void>
  /** Files copied in Finder or another file manager, as paths. */
  clipboardFiles(): Promise<string[]>
  /** The start of a text file, for the preview. */
  itemText(item: PhoneItem): Promise<{ text: string; cut: boolean } | null>
  /** What the save folder already has of [names]. */
  savedNames(names: string[]): Promise<Named[]>
  /** What the files at [paths] on this computer are, those that can be read. */
  localFiles(paths: string[]): Promise<(Named & { path: string })[]>
  /** Phone files and folders into the save folder, with progress in transfers. Those whose paths are in [replace] take the place of what has their name, which goes to the computer's Trash. */
  filesDownload(entries: PhoneEntry[], replace?: string[]): Promise<number>
  /** Computer files and folders into [folder] on the phone, [label] as people read it. [replace] as in filesDownload, with the phone's Trash. How many arrived. */
  filesUpload(folder: string, paths: string[], label: string, replace?: string[]): Promise<number>
  /** Files dropped on the phone screen window, sent to that phone as Send files does. */
  mirrorSendFiles(paths: string[]): Promise<DropResult>
  /** Stops the drops on their way from the phone screen window; the file going now is deleted on the phone. */
  mirrorCancelDrop(): Promise<void>
  /** Drags a PNG of the phone screen out of its window as a file; call with the mouse button still down. */
  mirrorDragShot(png: Uint8Array): Promise<boolean>
  openMirror(): Promise<void>
  /** Home's phone card acting on the phone screen window; see MirrorHomeDo. */
  mirrorHome(what: MirrorHomeDo): Promise<void>
  /** From the phone screen window: its click to picture delay while it times clicks, else null. */
  mirrorDelay(ms: number | null): Promise<void>
  /** The phone camera window: a live picture, and the camera for meeting apps where the computer allows it. */
  openCamera(): Promise<void>
  /** Has the phone take a photo or scan a document, saves it in the save folder and copies it. */
  cameraShot(mode: 'photo' | 'document'): Promise<CameraShotOutcome>
  /** From the camera window: starts the live camera; its frames come as video pushes. */
  cameraLive(params: RequestParams<'camera.start'>): Promise<RequestOutcome<'camera.start'>>
  virtualCameraStatus(): Promise<VirtualCameraStatus>
  /** Feeds the live camera to the loopback camera, or stops. The error says why it could not start. */
  virtualCamera(on: boolean): Promise<{ on: boolean; error?: string }>
  openBar(): Promise<void>
  hideBar(): Promise<void>
  resizeBar(height: number): Promise<void>
  /** The bar's data now, for a bar window that has just loaded; then it comes as barData pushes. */
  barData(): Promise<BarData>
  /** Runs a bar row's action in main (main/barrun.ts). */
  barRun(action: BarAction): Promise<BarOutcome>
  /** A pick, pin, hidden row or Clear for the bar's memory (userData/bar.json). */
  barRemember(change: MemoryChange): Promise<void>
  /** The bar's own timings, sent when it hides; kept in memory for Copy stats. */
  barTimes(samples: BarTime[]): Promise<void>
  /** The "Bar" block for Copy stats; '' before the bar was used this run. */
  barStats(): Promise<string>
  /** The "Phone agents" block for Copy stats (main/mcp/timings.ts); '' before an agent used the phone this run. */
  agentStats(): Promise<string>
  /** The "Link" block for Copy stats (shared/linktiming.ts): how long the link to the phone the windows show took to come up this run; '' before it did. */
  linkStats(): Promise<string>
  openMain(view?: View): Promise<void>
  /** Shows one notification the way phone ones show, to check they work. */
  testNotice(): Promise<void>
  /** A notification's picture or sender photo from the phone, as a data URL; null when it has none now. */
  notifImage(phoneId: string, key: string, imageId: string): Promise<string | null>
  /** Opens a notification on the phone, in its app here, or the link written in it. */
  notifOpen(phoneId: string, key: string, where: OpenWhere): Promise<boolean>
  /** From the call popup: Messages on [address] with the text field ready. */
  textBack(address: string, name?: string): Promise<void>
  openExternal(url: string): Promise<void>
  openExtensionFolder(): Promise<void>
  /** macOS: opens System Settings > Privacy & Security > Local Network. */
  openLocalNetworkSettings(): Promise<void>
  desktopTime(days: number): Promise<DesktopDay[]>
  desktopApps(): Promise<string[]>
  callAudioStatus(): Promise<CallAudioStatus>
  callAudioSetup(): Promise<CallAudioStatus>
  phoneMicStatus(): Promise<PhoneMicStatus>
  /** Mac: installs or removes the CalmOS Phone Mic driver behind the administrator prompt. */
  phoneMicInstall(install: boolean): Promise<UnlockOutcome>
  /** Asks the phone to turn its mic on for this computer, or turns it off. */
  phoneMicToggle(on: boolean): Promise<{ on: boolean; pending?: boolean; error?: string }>
  phoneHeadsetStatus(): Promise<PhoneHeadsetStatus>
  /** Mac: installs or removes the CalmOS Phone driver behind the administrator prompt. */
  phoneHeadsetInstall(install: boolean): Promise<UnlockOutcome>
  /** Sends this computer's sound to the phone, or stops. */
  phoneHeadsetToggle(on: boolean): Promise<{ on: boolean; error?: string }>
  /** Phone answers kept from earlier runs, for the main window to open with. */
  cachedAnswers(): Promise<CachedAnswer[]>
  /** Bytes kept from the phone on disk: answers, thumbnails and icons. */
  cacheSize(): Promise<number>
  cacheClear(): Promise<void>
  closeWindow(): Promise<void>
  /** The phone screen window's Phone sound choice, from its speaker button. */
  mirrorSound(on: boolean): Promise<void>
  /** The phone screen window's Always on top, turned over from its shortcut. */
  mirrorOnTop(): Promise<void>
  /** The phone screen window's note about screen share protections: Don't show again. */
  mirrorHideProtectionHint(): Promise<void>
  /** The phone screen window's saved choices. */
  mirrorPrefs(): Promise<MirrorPrefs>
  /** From Settings > Phone screen: changes the everyday choices (size, on top, desktops, frame, awake, audio). The choices after. */
  mirrorSetPrefs(patch: Partial<MirrorPrefs>): Promise<MirrorPrefs>
  /** Settings > This computer > Save to: picks a folder. False when none was picked. */
  chooseSaveFolder(): Promise<boolean>
  /** Back to Downloads/CalmOS. */
  resetSaveFolder(): Promise<void>
  /** Opens the save folder in the computer's file manager. */
  showSaveFolder(): Promise<void>
  /** Settings > About: checks for an update now, or restarts into one that is ready. */
  updateCheck(): Promise<void>
  /** Settings > About: the notes for this version, or diagnostics copied for a bug report. */
  aboutDo(what: 'whatsNew' | 'diagnostics'): Promise<void>
  /** The phone's frame size from the stream (null while unknown) and the manual turn; the window sizes itself to them. */
  mirrorLayout(frame: { width: number; height: number } | null, turn: Turn): Promise<void>
  /** The phone screen window's options menu, at [at] in the page or under the pointer. */
  mirrorMenu(state: MirrorMenuState, at?: { x: number; y: number }): Promise<void>
  /** Saves a PNG of the phone screen to the save folder, or copies it. */
  mirrorShot(png: Uint8Array, copy: boolean): Promise<boolean>
  /** Starts a video of the phone screen in the save folder; false when it can't be written. */
  mirrorRecord(ext: RecordingExt): Promise<boolean>
  /** The video's next part, in order; false once it can't be written. */
  mirrorRecordChunk(bytes: Uint8Array): Promise<boolean>
  /** Ends the video, kept or deleted; the folder's name when kept. [tell] shows a notice, as the window is going. */
  mirrorRecordEnd(keep: boolean, tell: boolean): Promise<string | null>
  /** Shows the last video saved in its folder. */
  mirrorRecordShow(): Promise<void>
  /** A move or the release of a touch whose press went as control.touch: sent to the phone as is, with no answer to wait for. */
  controlTouch(phase: Exclude<TouchPhase, 'down'>, path: number[]): Promise<void>
  /** The same for a pinch whose press went as control.pinch. */
  controlPinch(phase: Exclude<TouchPhase, 'down'>, path: number[]): Promise<void>
  /** Stops or starts again the banners from one phone app on this computer; the Notifications page still lists them. */
  muteBanners(pkg: string, appName: string, on: boolean): Promise<void>
  /** A banner was right-clicked: its menu, such as Stop banners from this app. */
  bannerMenu(id: string): Promise<void>
  /** Something done on a banner: open it, close it, run one of its actions or reply. False when the phone could not do it. */
  banner(id: string, what: BannerDo): Promise<boolean>
  /** The banner window's content height; 0 hides it. */
  bannerHeight(height: number): Promise<void>
  /** Lets the banner window take the keyboard while a reply is typed. */
  bannerFocus(on: boolean): Promise<void>
  /** Whether the banner window takes the mouse; off lets clicks through to the apps below. */
  bannerMouse(on: boolean): Promise<void>
  /** One usage feature from a window; see shared/analytics.ts. */
  track(feature: UsageFeature): Promise<void>

  // Notification history (main/history.ts), kept on this computer only.
  /** A page of the history, best matches first, or newest first with no text. */
  historySearch(query: HistoryQuery): Promise<HistoryPage>
  /** One entry with its whole text, marked for the search [text]; null once it is gone. */
  historyEntry(id: string, text?: string): Promise<HistoryItem | null>
  historyStats(): Promise<HistoryStats>
  /** Deletes the whole history from this computer. */
  historyClear(): Promise<void>
  /** Deletes one app's notifications from the history. */
  historyForget(pkg: string): Promise<void>

  // AI agents (main/mcp): Settings only.
  /** Makes a token for a new agent, for [app] when one was picked, and returns it the one time it is shown; null from any other window. */
  agentAdd(name: string, app?: AgentAppId): Promise<NewAgent | null>
  /** Takes an agent's access away; its token stops working at once. [fromApp] also takes CalmOS out of the settings Install wrote. */
  agentRemove(id: string, fromApp?: boolean): Promise<void>
  /** The coding agents, installed ones and the rest, and whether CalmOS is in each one's settings. */
  agentApps(): Promise<AgentAppState[]>
  /** Puts the server with this new key into the agent's own settings, by its command or its settings file. Only known agents and their own files. */
  agentInstall(app: AgentAppId, token: string): Promise<AgentInstallOutcome>
  /** Takes CalmOS out of the agent's settings. */
  agentUninstall(app: AgentAppId): Promise<AgentInstallOutcome>

  // Unlock with phone and sudo with phone (main/unlock.ts): Settings only.
  /** Checks the login password, seals it, and gives the connected phone the key that opens it. */
  unlockSetup(password: string): Promise<UnlockOutcome>
  /** Drops the sealed password here and its key on the phone. */
  unlockForget(): Promise<void>
  /** Puts pam_calmos in place behind macOS's administrator prompt, pinned to the phone's key. */
  sudoInstall(): Promise<UnlockOutcome>
  /** Takes pam_calmos out again, behind the same prompt. */
  sudoUninstall(): Promise<UnlockOutcome>
  /** Puts the CalmOSAuth plugin in place and wraps macOS's administrator rights, behind macOS's administrator prompt. */
  authInstall(): Promise<UnlockOutcome>
  /** Puts every right back from its backup and removes the plugin, behind the same prompt. */
  authUninstall(): Promise<UnlockOutcome>
}

export type ActionName = keyof Actions

/** Pushed from main to renderer windows. */
export type PushEvent =
  | { type: 'delta'; tag: string; text: string; bubble?: boolean }
  | { type: 'step'; tag: string; stepId: string; step: ChatStep }
  | { type: 'navigate'; view: View }
  /** Notifications should show the one with [key]: from the tray's Recent notifications. */
  /** [reply] opens its reply field too, as Reply to the latest notification does. */
  | { type: 'notifFocus'; key: string; reply?: boolean }
  | { type: 'compose'; address: string; name?: string; threadId?: string }
  | { type: 'video'; chunk: Uint8Array }
  | { type: 'videoStop' }
  /** The share's connection dropped; it waits to be taken back (screenResume). videoStop follows if it is not. */
  | { type: 'mirrorReconnecting' }
  /** The share was taken back over a new connection: as the screen.start reply, with its new stream. */
  | { type: 'mirrorResumed'; started: ScreenStarted }
  | { type: 'controlState'; on: boolean }
  | { type: 'screenState'; shown: boolean; reason?: string }
  /** The phone's screen.statusBar, for the status bar drawn over a blank top (shared/statusbar.ts). */
  | { type: 'statusBar'; state: unknown }
  /** The phone's screen.stats, for the delay readout's panel (shared/diagnostics.ts). */
  | { type: 'screenStats'; stats: unknown }
  /** The phone's sound: AAC chunks on its stream, and whether it plays (mirror.audio). */
  | { type: 'audio'; chunk: Uint8Array }
  | { type: 'audioState'; on: boolean; reason?: string; rate?: number; channels?: number }
  /** Whether the phone is quiet while its sound plays here (mirror.audio.mute). */
  | { type: 'audioMute'; mute: PhoneMuteState }
  | { type: 'mirrorPrefs'; prefs: MirrorPrefs }
  /** The mirror window was minimized or hidden (false), or shown again (true). */
  | { type: 'mirrorShown'; shown: boolean }
  | { type: 'mirrorDo'; what: MirrorDo }
  | { type: 'cameraState'; state: CameraState }
  | { type: 'virtualCamera'; on: boolean; error?: string }
  /** The phone mic started, stopped or was set up here; Settings reads its status again. */
  | { type: 'phoneMic' }
  /** The phone headset started, stopped, a call paused it, or it was set up here; Settings reads its status again. */
  | { type: 'phoneHeadset' }
  | { type: 'otp'; code: string; appName: string }
  /** A new text on [phoneId]: placed into lists on screen when it can be, else they are asked for again. */
  | { type: 'sms'; phoneId?: string; message?: SmsMessage }
  /** Threads read on [phoneId]'s phone. */
  | { type: 'smsRead'; phoneId: string; threadIds: string[] }
  | { type: 'calllog' }
  | { type: 'banner'; banner: Banner }
  | { type: 'bannerGone'; id: string }
  /** Open this banner's reply field and focus it. */
  | { type: 'bannerReply'; id: string }
  /** The notification history changed: something came in, or was deleted. */
  | { type: 'history' }
  /** The bar's data (main/barmirror.ts), to the bar window only. */
  | { type: 'barData'; data: BarData }
  /** The bar was shown at [at] (Date.now() in main), for its open to paint time. */
  | { type: 'barShown'; at: number }
  /** A row's key needs the bar: it opens with [text] typed. */
  | { type: 'barFill'; text: string }
  /** Notifications should show its History, searched for [text]: from the bar. */
  | { type: 'historyShow'; text: string }
  /** Lists should show [kind]: from the bar. */
  | { type: 'listShow'; kind: SyncKind }
  /** Chats should open [chatId], or a new chat: from the bar. */
  | { type: 'chatOpen'; chatId?: string }
  /** A reply held while the phone was away went once it came back. */
  | { type: 'heldSent'; held: Held; phoneName: string }

/** A banner in the corner: a phone notification, or one of CalmOS's own notices. */
export interface Banner {
  id: string
  title: string
  body: string
  time: number
  /** Data URL of the phone app's icon. CalmOS's own notices have none. */
  icon: string | null
  phone?: { name: string; appName: string; canReply: boolean; actions: Notif['actions'] }
  /** Pictures, the conversation and more ways to open it, from phones that send them. */
  rich?: RichBanner
  /** How long it stays, in ms; null until it is closed. */
  life: number | null
  /** One of CalmOS's own notices, drawn as one short line rather than a message card. */
  notice?: boolean
  /** What clicking a notice does, shown on it, such as Show for a saved file. */
  openLabel?: string
  /** The banners sit in the bottom corner, so the stack grows upwards. */
  bottom: boolean
}

/** What the phone screen window shows now, for its menu. */
export interface MirrorMenuState {
  live: boolean
  control: boolean
  turned: boolean
  /** The phone can play its sound here (mirror.audio); the menu offers Phone sound then. */
  sound?: boolean
  /** The phone can go quiet while its sound plays here (mirror.audio.mute); the menu offers Mute phone then. */
  mute?: boolean
  /** The phone said its own volume lowers the shared sound, so it can't go quiet. */
  muteUnsupported?: boolean
  /** Recording a video of the screen now. */
  recording?: boolean
  /** The phone lists mirrorTests: the menu offers its test switches. */
  tests?: boolean
  /** Control was stopped from here and the phone can give it back (controlResume): the menu offers Take control. */
  takeControl?: boolean
  /** Option (Mac) or Shift held as the menu opened: it shows Advanced. */
  advanced?: boolean
  /** The phone's pages, Do not disturb and profiles the page offers under the phone; the menu shows the same. */
  phone?: LauncherMenuState
}

/**
 * Menu picks the phone screen page carries out; leave is the window about to
 * close, for the page to fade out. open: opens a home screen page on the
 * phone, record starts or stops a video, dnd turns Do not disturb over (or asks for its access), profile:
 * switches to that profile. stop ends control, take asks for it back, keys shows the keyboard and mouse card.
 */
export type MirrorDo =
  | 'rotate'
  | 'unrotate'
  | 'save'
  | 'copy'
  | 'record'
  | 'stats'
  | 'stop'
  | 'take'
  | 'keys'
  | 'menu'
  | 'leave'
  | `open:${LauncherScreen}`
  | 'dnd'
  | `profile:${string}`

export type BannerDo = { type: 'open' } | { type: 'close' } | { type: 'action'; actionId: string } | { type: 'reply'; text: string }

export interface CalmBridge {
  invoke<K extends ActionName>(name: K, ...args: Parameters<Actions[K]>): ReturnType<Actions[K]>
  onState(listener: (snapshot: Snapshot) => void): () => void
  onPush(listener: (event: PushEvent) => void): () => void
  pathForFile(file: File): string
  windowKind: 'main' | 'bar' | 'call' | 'mirror' | 'banner' | 'camera'
}

// ---- Home's phone card ------------------------------------------------------

export type { Held, HeldSend, MirrorSummary, RouteStatus }

/**
 * What Home's phone card does to the phone screen window: bring it to the
 * front, stop sharing (closes it), turn the phone's sound or a recording over,
 * or stop controlling the phone.
 */
export type MirrorHomeDo = 'front' | 'stop' | 'sound' | 'record' | 'control'
