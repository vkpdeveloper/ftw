import { app } from 'electron'
import { randomBytes } from 'node:crypto'
import { mkdirSync, readFileSync, renameSync, writeFileSync } from 'node:fs'
import { join } from 'node:path'
import type { PathKind, Settings } from '../shared/bridge'
import type { Unshared } from '../shared/buildshares'
import { ASK_DEFAULT } from '../shared/shortcuts'
import { HISTORY_DEFAULT_DAYS } from '../shared/history'
import { withoutRetiredSettings } from './oldsecrets'

const dir = () => app.getPath('userData')

export function readJson<T>(name: string, fallback: T): T {
  try {
    return { ...fallback, ...JSON.parse(readFileSync(join(dir(), name), 'utf8')) }
  } catch {
    return fallback
  }
}

/** Where a file of [name] lives, beside the others readJson reads. */
export const dataPath = (name: string) => join(dir(), name)

/** Write through a temp file so a crash never leaves half a file behind. */
export function writeJson(name: string, value: unknown) {
  mkdirSync(dir(), { recursive: true })
  const path = join(dir(), name)
  writeFileSync(`${path}.tmp`, JSON.stringify(value, null, 1))
  renameSync(`${path}.tmp`, path)
}

export interface PairedPhone {
  id: string
  publicKey: string
  name: string
  platform: string
  pairedAt: number
  lastSeen: number | null
  lastPath: PathKind | null
  /** Every host that completed a handshake, most recent first. */
  addresses: string[]
  tailscaleName?: string
  /** What its build of CalmOS can't share at all, learned from its answers (shared/buildshares.ts). */
  unshared?: Unshared[]
}

interface PhonesFile {
  phones: PairedPhone[]
}

export const phonesStore = {
  load: () => readJson<PhonesFile>('phones.json', { phones: [] }).phones,
  save: (phones: PairedPhone[]) => writeJson('phones.json', { phones }),
}

export const defaultSettings = (): Settings => ({
  clipboardSync: true,
  startAtLogin: false,
  notifPictures: true,
  shortcut: ASK_DEFAULT,
  shortcuts: {},
  blockedApps: [],
  blockedSites: [],
  extensionToken: randomBytes(16).toString('hex'),
  phoneRemote: true,
  nearbyLock: false,
  nearbyGraceS: 30,
  nearbyRange: 'room',
  hideDockInBackground: false,
  shareUsage: true,
  look: process.platform === 'darwin' ? 'liquid' : 'paper',
  sendToMenus: true,
  notifHistory: true,
  // A new history keeps 90 days. A settings.json from before already holds its own choice.
  notifHistoryDays: HISTORY_DEFAULT_DAYS,
  phoneChoice: '',
  bannerShow: true,
  bannerKeepS: 6,
  // Windows keeps its own notifications in the bottom corner, so CalmOS's go there too.
  bannerCorner: process.platform === 'win32' ? 'bottom' : 'top',
  bannerDisplay: 'pointer',
  bannerMuted: {},
  barContacts: true,
  batteryLowBanner: true,
  batteryFullBanner: true,
  saveFolder: '',
  agentsOn: false,
  agents: [],
  unlockWithPhone: false,
  unlockAskFirst: false,
  sudoWithPhone: false,
  adminPromptsWithPhone: false,
  headsetAuto: false,
})

export const settingsStore = {
  load: () => {
    const settings = withoutRetiredSettings(readJson<Settings>('settings.json', defaultSettings()))
    writeJson('settings.json', settings)
    return settings
  },
  save: (settings: Settings) => writeJson('settings.json', settings),
}
