// The typed surface between the renderer and the main process.
import type {
  Appearance,
  CallState,
  DeepState,
  DeviceStatus,
  Feature,
  MediaState,
  Notif,
  Otp,
  ProfileState,
  RequestParams,
  RequestResult,
  RequestType,
  ChatStep,
  SyncItem,
  SyncKind,
} from './protocol'

export type PathKind = 'lan' | 'tailscale'
export type OsName = 'darwin' | 'linux' | 'win32'

export interface Settings {
  clipboardSync: boolean
  startAtLogin: boolean
  shortcut: string
  blockedApps: string[]
  blockedSites: string[]
  extensionToken: string
  /** macOS: no Dock icon while only the tray is showing. */
  hideDockInBackground: boolean
}

export interface PhoneSummary {
  id: string
  name: string
  path: PathKind | null
  lastSeen: number | null
  connected: boolean
}

export interface Candidate {
  key: string
  name: string
  host: string
  port: number
  path: PathKind
  fingerprint?: string
  paired: boolean
}

export type Pairing =
  | { stage: 'connecting'; name: string }
  | { stage: 'code'; name: string; code: string }
  | { stage: 'done'; name: string }
  | { stage: 'failed'; name: string; message: string }

export interface Transfer {
  id: string
  name: string
  size: number
  done: number
  direction: 'in' | 'out'
  state: 'running' | 'done' | 'failed'
  path?: string
}

export interface LivePhone {
  id: string
  name: string
  connected: boolean
  path: PathKind | null
  features: Feature[]
  appearance: Appearance | null
  device: DeviceStatus | null
  media: MediaState | null
  deep: DeepState | null
  profile: ProfileState | null
  call: CallState | null
  otp: Otp | null
  notifications: Notif[]
  sync: Partial<Record<SyncKind, { items: SyncItem[]; at: number }>>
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
  transfers: Transfer[]
  notes: {
    tray?: string
    shortcut?: string
    activity?: string
    /** Why pairing is off: no safe place for the key. */
    keys?: string
  }
  version: string
  fingerprint: string
  extensionConnected: boolean
}

export type View =
  | 'home'
  | 'notifications'
  | 'messages'
  | 'calls'
  | 'photos'
  | 'apps'
  | 'lists'
  | 'chats'
  | 'time'
  | 'settings'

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

/** Local actions handled in the main process. */
export interface Actions {
  request<K extends RequestType>(t: K, params: RequestParams<K>, tag?: string): Promise<RequestOutcome<K>>
  event(t: 'notif.dismiss' | 'clip.set' | 'link.open', fields: Record<string, string>): Promise<void>
  pair(candidateKey: string): Promise<void>
  pairCancel(): Promise<void>
  unpair(phoneId: string): Promise<void>
  refreshCandidates(): Promise<void>
  setSettings(patch: Partial<Settings>): Promise<void>
  sendFiles(paths: string[]): Promise<void>
  sendText(text: string): Promise<'link' | 'clip'>
  openDownload(path: string): Promise<void>
  photoPrefetch(id: string): Promise<boolean>
  photoDrag(id: string): Promise<void>
  photoSave(id: string): Promise<void>
  /** chats.send with photos and files from this computer; their bytes stream right after the request. */
  chatSend(params: { chatId?: string; text: string; paths: string[] }, tag: string): Promise<RequestOutcome<'chats.send'>>
  /** Opens a photo or file from a chat in its app on this computer. */
  chatOpenFile(attachmentId: string, name: string): Promise<boolean>
  openMirror(): Promise<void>
  openBar(): Promise<void>
  hideBar(): Promise<void>
  resizeBar(height: number): Promise<void>
  openMain(view?: View): Promise<void>
  openExternal(url: string): Promise<void>
  openExtensionFolder(): Promise<void>
  desktopTime(days: number): Promise<DesktopDay[]>
  desktopApps(): Promise<string[]>
  callAudioStatus(): Promise<CallAudioStatus>
  callAudioSetup(): Promise<CallAudioStatus>
  appIcon(pkg: string): Promise<string | null>
  closeWindow(): Promise<void>
  resizeMirror(width: number, height: number): Promise<void>
}

export type ActionName = keyof Actions

/** Pushed from main to renderer windows. */
export type PushEvent =
  | { type: 'delta'; tag: string; text: string; bubble?: boolean }
  | { type: 'step'; tag: string; stepId: string; step: ChatStep }
  | { type: 'navigate'; view: View }
  | { type: 'video'; chunk: Uint8Array }
  | { type: 'videoStop' }
  | { type: 'otp'; code: string; appName: string }
  | { type: 'sms' }

export interface CalmBridge {
  invoke<K extends ActionName>(name: K, ...args: Parameters<Actions[K]>): ReturnType<Actions[K]>
  onState(listener: (snapshot: Snapshot) => void): () => void
  onPush(listener: (event: PushEvent) => void): () => void
  pathForFile(file: File): string
  windowKind: 'main' | 'bar' | 'call' | 'mirror'
}
