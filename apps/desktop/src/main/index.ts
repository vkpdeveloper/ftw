import {
  app,
  BrowserWindow,
  clipboard,
  ClipboardItem,
  dialog,
  ipcMain,
  Menu,
  type MenuItemConstructorOptions,
  nativeImage,
  nativeTheme,
  net,
  Notification,
  powerMonitor,
  protocol,
  session,
  shell,
  systemPreferences,
  Tray,
  type IpcMainInvokeEvent,
} from 'electron'
import { afterBurst } from '../shared/startup'
import { execFile, execFileSync } from 'node:child_process'
import { randomUUID } from 'node:crypto'
import { createReadStream, existsSync, mkdirSync, rmSync, statSync } from 'node:fs'
import { homedir, hostname, networkInterfaces, userInfo } from 'node:os'
import { readFile } from 'node:fs/promises'
import { basename, extname, join } from 'node:path'
import { pathToFileURL } from 'node:url'
import { Readable } from 'node:stream'
import { dataPath, defaultSettings, readJson, writeJson, phonesStore, settingsStore, type PairedPhone } from './store'
import { JsonSaver } from './jsonsaver'
import { keyUnavailableReason, loadIdentity } from './identity'
import { RelayAuth } from './relayauth'
import { RelayAccount } from '../core/relayaccount'
import { RELAY_HOST } from '../core/relay'
import { ADDRESS_KEY, addressTarget, Discovery, keepKnownRoutes, pathOf, PHONE_PORT, tailnetNameOf, tailscaleHere, withAccountPhones } from './discovery'
import { cableState, usbNote } from './usb'
import { PlainGlass } from './lowpower'
import { PAIRING_NOT_OPEN, PairingAttempt, PhoneLink, type Local, type PairResult } from './link'
import { QrPairing } from './qrpair'
import { ActivityTracker, activityNote } from './activity'
import { DesktopDeep } from './deep'
import { launchedToSend, listenForOpenFile, phoneReady, queueSendArgs, queueSendPaths, queueSendText, setSendMenus, startSendTo } from './sendto'
import { Banners } from './banners'
import { forgetNotifImages, notifImage, openNotif, richBanner } from './richnotif'
import { bannerLife, cleanMuted, NOTICE_MS, withMuted, type NoticeKind } from '../shared/banners'
import { listSync } from '../shared/notesync'
import { touchEvent } from '../shared/touch'
import { pinchEvent } from '../shared/pinch'
import { SeenNotifications } from './seen'
import { heldByPhoneDnd } from './dnd'
import { backFrom, batteryMoment, batteryNotice, connectNotice, stillRunningNotice, type BatteryArmed } from './notices'
import { setAppMenu, type AppMenuActions, type AppMenuState } from './menu'
import { Nearby, remoteContext } from './nearby'
import { PhoneUnlock } from './unlock'
import { OLD_SECRET_FILES, oldSecretSockets } from './oldsecrets'
import { handleRemote, lockComputer } from './remote'
import { callAudioSetup, callAudioStatus } from './callaudio'
import { PhoneCamera } from './camera'
import { PhoneMic, phoneMicSupported } from './phonemic'
import { PhoneHeadset, phoneHeadsetSupported } from './headset'
import { autoStartOnHello } from '../shared/headset'
import { enableWaylandShortcuts, setStartAtLogin, shortcutNote, trayNote } from './system'
import { ShortcutRegistry } from './shortcuts'
import { liquidOn } from './glass'
import { consumeQuietRestart, releaseNotesUrl, startUpdates, updatesUnavailableReason } from './updates'
import { readyNotice, updateMenuLabel, updatedTo } from './updatePolicy'
import { updateStatus } from '../shared/updatestatus'
import { saveFolder, saveFolderNow, setChosenSaveFolder } from './savefolder'
import { followDeep, type DeepDone, type DeepSeen } from '../shared/home'
import { safeLocale } from '../shared/locale'
import { clockFormat, DEEP_LENGTHS, pauseEnd, savedPause, screenLabel, trayMenu, trayStatus, untilLabel, type DeepLength, type TrayAction, type TrayItem, type TrayState } from './traymenu'
import type { Rect } from './placement'
import { createBarWindow, createCallWindow, createMainWindow, placeBar, placeCall } from './windows'
import { MirrorFrame } from './mirrorwin'
import { MirrorSound } from './mirrorsound'
import { MirrorLiveWatch } from '../shared/mirrorpause'
import { canResume, MirrorResume } from './mirrorresume'
import { DropRun, sendDropped } from './dropsend'
import { ShotDrags } from './mirrordnd'
import { doneNotice } from '../shared/mirrordrop'
import { MirrorRecording } from './recording'
import { readLauncherMenu } from '../shared/launcher'
import { MIME, ItemCache, itemKey, SignalStop, Transfers, mimeOf, receiveTo } from './files'
import { fromOwnWindow } from './ipcguard'
import { cleanSettingsPatch } from './settingspatch'
import { safeToOpen } from './safeopen'
import { NetWatch } from './netwatch'
import { MAX_BYTES, clipLookDue, fitWithin, imageReadDue, isPng, rawImageType, sampledHash } from './clipimage'
import { MediaArt } from './mediaart'
import { appsFor, openWith, windowsOpenAs } from './openwith'
import { isOpenablePart, isPartId, partFileName } from './textparts'
import { downloadAll, downloadEntry, fetchFolder, lanes, saveEntry, segment, uploadPaths, type Replacing } from './phonefiles'
import { dragEnd, dragNative, DropWork, webCustomData } from './dragout'
import { WorkList, type WorkRun } from './worklist'
import { workNotice } from '../shared/filework'
import { pathsInPlist, pathsInUriList } from '../shared/clipfiles'
import { type AskPart, firstPart, parseRange, partialHeaders, StreamedFiles } from './range'
import { DiskCache } from './cache'
import { snapshotWakeKey, StateFanout } from './statefanout'
import { cleanDelay, CLOSED_MIRROR, Latest, reduceMirror, type MirrorChange, type MirrorSummary } from '../shared/mirrorsummary'
import { routeStatuses, thingsToCheck } from '../shared/routes'
import { BUILD_PROBES, canTextBack, hiddenViews, nextUnshared, outcomeOf, toProbe, unsharedKey, type ProbeOutcome, type Unshared } from '../shared/buildshares'
import { cleanHeldSend, heldText, neverSent, NOT_CONNECTED, Outbox, type HeldSend } from '../shared/outbox'
import { phoneErrorWords } from '../shared/phoneerrors'
import { focusedPhoneId, phoneChoices } from '../shared/pairing'
import { parseAudioState, parseMuteState } from '../shared/mirroraudio'
import { EarlyBars } from '../shared/statusbar'
import { freshUsageFile, phoneUsageOf, postHogSink, Usage, POSTHOG_HOST, POSTHOG_KEY, type PairFailReason, type UsageFile } from './analytics'
import { LIVE_ACK_EVERY, PeerError, type Peer, type Wire } from '../core/peer'
import { fingerprint } from '../core/noise'
import type { Actions, Candidate, MirrorHomeDo, OsName, Pairing, PhoneItem, PushEvent, RecentCall, RequestOutcome, SaveTo, Settings, Snapshot, View } from '../shared/bridge'
import { atDefault, configuredShortcut, defaultShortcut, isDefaultShortcut, isShortcutId, SHORTCUT_IDS, SHORTCUT_LABELS, type ShortcutId } from '../shared/shortcuts'
import { CALMOS_SITE, diagnosticsText } from '../shared/appmenu'
import { addRecent } from './recentCalls'
import { startHistory } from './historyhost'
import { BarMirror } from './barmirror'
import { cleanBarAction, runBarAction, type BarRunDeps } from './barrun'
import { findBarRow } from '../shared/bar'
import { cleanBarKey, keyable, keyPress, MAX_BAR_KEYS, withBarKey, withoutBarKey } from '../shared/barkeys'
import { startRates } from './rates'
import { BarTimes } from '../shared/bartiming'
import { isFeature, type UsageFeature, type UsageSource } from '../shared/analytics'
import type { Named } from '../shared/clashes'
import { fileOfThumb, IMAGE_SCHEME, ITEM_SCHEME, imageFromUrl, itemFromUrl, previewOf, type ImageKind } from '../shared/items'
import {
  FEATURES,
  type ChatStep,
  type ChatUpload,
  type FileOffer,
  type MediaPart,
  type MmsUpload,
  type Feature,
  type Notif,
  type Otp,
  type Platform,
  type RequestParams,
  type RequestType,
  type Ringer,
  type ScreenStarted,
  type SyncItem,
  type SyncKind,
} from '../shared/protocol'
import { startBitrate } from '../shared/mirrorframe'
import { AgentServer } from './mcp/server'
import { DevRuns } from './mcp/devrun'
import { makeFilm } from './devfilmmaker'
import { AgentTimes } from './mcp/timings'
import { agentForToken, cleanAgents, makeAgent, mcpUrl } from './mcp/auth'
import { installAgentApp, listAgentApps, realDeps, uninstallAgentApp } from './mcp/agentinstall'
import { isAgentAppId } from '../shared/agentapps'
import type { PhonePort } from './mcp/phone'
import trayIconMac from '../../resources/trayTemplate.png?asset'
import trayIconMac2x from '../../resources/trayTemplate@2x.png?asset'
import trayIconOther from '../../resources/tray.png?asset'
import appIcon from '../../resources/icon.png?asset'

// Unpackaged runs get their own name before anything touches safeStorage, so
// they never read the installed app's keychain item ("CalmOS Safe Storage")
// or its profile.
app.setName(app.isPackaged ? 'CalmOS' : 'CalmOS Dev')
// A separate profile for test runs, so they never touch the real pairing.
if (process.env.CALMOS_USER_DATA) app.setPath('userData', process.env.CALMOS_USER_DATA)
else if (!app.isPackaged) app.setPath('userData', join(app.getPath('appData'), 'CalmOS Dev'))
enableWaylandShortcuts()
if (!app.requestSingleInstanceLock()) app.exit(0)
// Before ready: macOS hands over the files that launched CalmOS from Open With or the Dock.
listenForOpenFile()
app.setName(app.isPackaged ? 'CalmOS' : 'CalmOS Dev')
// Full-size phone photos and files load from calmfile://, thumbnails and icons from calmimg:// (see shared/items.ts).
protocol.registerSchemesAsPrivileged([
  { scheme: ITEM_SCHEME, privileges: { standard: true, secure: true, stream: true } },
  { scheme: IMAGE_SCHEME, privileges: { standard: true, secure: true } },
])
if (process.platform === 'win32') app.setAppUserModelId('com.vkpdeveloper.calmos')

// After an update installed itself while nobody was at the computer, CalmOS comes back in the background.
const startHidden = process.argv.includes('--hidden') || consumeQuietRestart()
const platform: Platform = process.platform === 'darwin' ? 'macos' : process.platform === 'win32' ? 'windows' : 'linux'
const osName: OsName = process.platform === 'darwin' ? 'darwin' : process.platform === 'win32' ? 'win32' : 'linux'

function desktopName(): string {
  if (process.platform === 'darwin') {
    try {
      return execFileSync('scutil', ['--get', 'ComputerName'], { encoding: 'utf8' }).trim()
    } catch {
      // fall through
    }
  }
  return hostname().replace(/\.local$/, '')
}

// ---- state ---------------------------------------------------------------

let settings: Settings
let phones: PairedPhone[] = []
const links = new Map<string, PhoneLink>()
const discovery = new Discovery()
const transfers = new Transfers()
const items = new ItemCache(fetchFolder)
const streamed = new StreamedFiles()
/** What the person asked to have done with phone files, shown in the pill above the dock (main/worklist.ts). */
const work = new WorkList()
const shotDrags = new ShotDrags()
const diskCache = new DiskCache()
const mediaArt = new MediaArt()
const tracker = new ActivityTracker()
let local: Local | null = null
/** Signing in to the relay; there only with a key, since the token is kept like it. */
let relayAuth: RelayAuth | null = null
/** The account connection: the devices on the relay account, calls to phones, and phones asking to pair. */
let relayAccount: RelayAccount | null = null
let pairing: Pairing | null = null
let pairAttempt: PairingAttempt | null = null
const notes: Snapshot['notes'] = {}
type SyncCache = Record<string, Partial<Record<SyncKind, { items: SyncItem[]; at: number }>>>
const syncCache = readJson<SyncCache>('sync-cache.json', {})
/** Written in the background a moment after a change: a connect refreshes four lists in a row. Flushed on quit. */
const syncCacheFile = new JsonSaver(() => dataPath('sync-cache.json'), () => syncCache)
/** Every phone notification, kept on this computer to search (main/history.ts). */
const history = startHistory({ dir: dataPath('notif-history'), settings: () => settings, changed: () => push({ type: 'history' }) })
/** Currency rates for the bar, fetched once a day (main/rates.ts). */
const rates = startRates(() => barMirror.changed())
/** What the bar searches, sent to its window (main/barmirror.ts); its memory is userData/bar.json. */
const barMirror = new BarMirror(process.platform === 'darwin' ? 'darwin' : process.platform === 'win32' ? 'win32' : 'linux', readJson<unknown>('bar.json', {}), {
  live: () => barLive(),
  rates: () => rates.rates,
  send: (data) => push({ type: 'barData', data }, barWindow),
  save: () => barFile.later(),
  contactsOn: () => contactsOn(),
})
const barFile = new JsonSaver(() => dataPath('bar.json'), () => barMirror.saved)
/** The bar's own timings this run, for Copy stats. */
const barTimes = new BarTimes()
/** How long agents' phone calls take this run, for Copy stats. */
const agentTimes = new AgentTimes()
/** Recent calls per phone id. */
const recentCalls = readJson<Record<string, RecentCall[]>>('calls.json', {})

function rememberCall(phoneId: string, call: { number: string; name?: string }) {
  recentCalls[phoneId] = addRecent(recentCalls[phoneId] ?? [], call, Date.now())
  writeJson('calls.json', recentCalls)
  changed()
}

let mainWindow: BrowserWindow | null = null
let barWindow: BrowserWindow | null = null
/** The bar window has loaded; until then a shortcut press waits for it. */
let barReady = false
let barShowWhenReady = false
let callWindow: BrowserWindow | null = null
let mirrorWindow: BrowserWindow | null = null
let mirrorStream: number | null = null
/** The phone session whose screen the mirror window shows; control.* goes only there. */
let mirrorPeer: Peer | null = null
/** Sessions a screen.start waits on, while the phone asks the person to allow the share. */
const screenAsking = new Set<Peer>()
/** screen.nudge messages from the phone whose screen shows here, since its last screen.stats. */
let nudgesSeen = 0
/** Status bars from a session whose screen.start or screen.resume still waits on its reply. */
const earlyBars = new EarlyBars<Peer>()
/** The phone screen window as Home's phone card shows it (shared/mirrorsummary.ts). */
let mirrorSummary: MirrorSummary = CLOSED_MIRROR
function mirrorChanged(change: MirrorChange) {
  const next = reduceMirror(mirrorSummary, change)
  if (next === mirrorSummary) return
  mirrorSummary = next
  changed()
}
/** The window's delay readout, let through at most once a second. */
const delayGate = new Latest<number | null>((ms) => mirrorChanged({ t: 'delay', ms }))

/**
 * Whether [peer] is sharing its screen to this computer (or asking to), or
 * streaming its camera here. The phone ends those when their session closes,
 * so a move to a better route waits for them (PhoneLink.reroute).
 */
function sessionBusy(peer: Peer): boolean {
  if (screenAsking.has(peer)) return true
  if (mirrorPeer === peer && (mirrorStream !== null || mirrorRecording.recording)) return true
  return camera.busyWith(peer) || phoneMic.busyWith(peer) || phoneHeadset.busyWith(peer)
}
let tray: Tray | null = null
let quitting = false
let updates: ReturnType<typeof startUpdates> = null
/** A downloaded release that installs on quit, offered in the tray as a restart. */
let updateReady: string | null = null

const deep = new DesktopDeep(
  () => settings,
  (name, until) => {
    const time = until ? new Date(until).toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' }) : null
    showNotice(`${name} is closed`, time ? `Deep mode runs until ${time}.` : 'Deep mode is on.')
  },
)
deep.onChange = () => changed()
deep.onSend = (kind, value) => queueSendText(kind, value)

/** The phone remote and Nearby (docs/companion-protocol-remote.md). */
const nearby: Nearby = new Nearby(() => settings, () => links.values(), {
  lock: () => lockComputer(remoteContext(true)),
  changed: () => changed(),
  wantsScanner: () => phoneUnlock.wantsScanner,
})

/** Unlock with phone and sudo with phone (main/unlock.ts, docs/companion-protocol-unlock.md). */
/** The phone's mic as an input device here (main/phonemic.ts). */
const phoneMic = new PhoneMic({
  changed: () => {
    changed()
    push({ type: 'phoneMic' })
  },
  notice: (title, body) => showNotice(title, body) })
/** This computer's sound on the phone, paused for its calls (main/headset.ts). */
const phoneHeadset = new PhoneHeadset({
  changed: () => {
    changed()
    push({ type: 'phoneHeadset' })
  },
  notice: (title, body) => showNotice(title, body),
})
const phoneUnlock: PhoneUnlock = new PhoneUnlock(() => settings, () => links.values(), {
  closeAt: (phoneId) => nearby.closeAt(phoneId),
  fingerprint: () => (local ? fingerprint(local.key.publicKey) : ''),
  save: (patch) => {
    settings = { ...settings, ...patch }
    settingsStore.save(settings)
    // Unlock with phone needs the scanner: Nearby starts or stops it now.
    nearby.poke()
    changed()
  },
  changed: () => changed(),
  // Locked or unlocked: Nearby listens all the time only while locked with Unlock with phone set up.
  scannerChanged: () => nearby.poke(),
})

/** Passwords and SSH keys is gone: clear the sockets and sealed secrets an older version left (main/oldsecrets.ts). */
function removeOldSecrets() {
  if (process.platform !== 'darwin' && process.platform !== 'linux') return
  let sockets: string[] = []
  try {
    // The sockets sit outside the profile, so only the installed app's own
    // profile removes them; a dev or test run leaves them to it.
    if (app.isPackaged && !process.env.CALMOS_USER_DATA) sockets = oldSecretSockets(process.platform, homedir(), userInfo().uid)
  } catch {
    // No home or user: there were no sockets either.
  }
  for (const path of [...sockets, ...OLD_SECRET_FILES.map(dataPath)]) {
    try {
      rmSync(path, { force: true })
    } catch {
      // Left for the next start.
    }
  }
}

// Dev runs send nothing unless pointed at a host on purpose (CALMOS_POSTHOG_HOST), so tests never reach the real project.
const postHogHost = app.isPackaged ? POSTHOG_HOST : process.env.CALMOS_POSTHOG_HOST
const usageSink = postHogHost ? postHogSink(POSTHOG_KEY, postHogHost) : null
const usage = new Usage(
  usageSink,
  readJson<UsageFile>('usage.json', freshUsageFile()),
  (file) => writeJson('usage.json', file),
  { app_version: app.getVersion(), os: platform, arch: process.arch },
  () => settings?.shareUsage !== false,
)
const used = (feature: UsageFeature, source: UsageSource) => usage.track({ event: 'feature_used', feature, source })
/** When each live session said hello, for phone_connected and phone_disconnected. */
const sessionStart = new WeakMap<Peer, number>()
/** Whether each connection's last hello listed headset, so a hello that newly lists it is told apart. */
const headsetListed = new WeakMap<Peer, boolean>()

/** Starts the sound on [link]'s phone by itself (Start when the phone connects); a failure is shown, not dropped. */
function autoStartHeadset(link: PhoneLink, interactive = false) {
  void phoneHeadset.start(link, interactive).then((outcome) => {
    if (!outcome.on && outcome.error && link.peer) showNotice('Phone headset didn’t start', outcome.error)
  })
}
/** Sessions that ended a long away, and when it began: Home welcomes the person back (DL-2). */
const welcomes = new WeakMap<Peer, number>()
/** Replies and texts that wait for their phone to come back. */
const outbox = new Outbox()
/** Per phone: which battery moments can still be told (DL-1). */
const batteryArmed = new Map<string, BatteryArmed>()
/** Per phone: the deep mode session seen running, and the last one that ended, for Home's line (DL-3). */
const deepSeen = new Map<string, DeepSeen>()
/** Per phone: the connection its deep mode was read on, so a session that turns on now, on that connection, just began. */
const deepWatched = new Map<string, Peer>()
const deepDone = new Map<string, DeepDone>()

/** The phone the windows show and the actions use: the one picked under Phone, else the connected one seen last, else the last seen. */
function focused(): PhoneLink | null {
  const all = [...links.values()]
  const id = focusedPhoneId(
    all.map((l) => ({ id: l.phone.id, connected: !!l.peer, lastSeen: l.phone.lastSeen })),
    settings?.phoneChoice,
  )
  return (id && links.get(id)) || null
}

/** One paired phone as the agents' MCP tools use it (main/mcp/phone.ts). */
function agentPhone(link: PhoneLink): PhonePort {
  const peer = link.peer
  return {
    session: peer ?? link,
    id: link.phone.id,
    name: link.phone.name,
    connected: !!peer,
    path: peer ? link.live.path : link.phone.lastPath,
    features: link.live.features,
    request: async (t, params, timeoutMs) => {
      if (!peer) throw new PeerError('failed', 'Phone is not connected')
      const { t: _t, re: _re, ...data } = await peer.request(t, params, { timeoutMs })
      return data
    },
    send: (t, fields) => peer?.send({ ...fields, t }),
    sendFile: async (t, fields, path, watch) => {
      if (!peer) return false
      const stream = peer.allocStream()
      watch?.onStream?.(stream)
      peer.send({ ...fields, t, stream })
      return peer.sendStream(stream, createReadStream(path, { highWaterMark: 240_000 }), watch?.onProgress).catch(() => false)
    },
    cable: () => discovery.usb.adbFor(link.phone.id),
  }
}

/** Every paired phone for the agents' tools, the focused one first. */
function agentPhones(): PhonePort[] {
  const first = focused()
  return [...links.values()].sort((a, b) => (a === first ? -1 : b === first ? 1 : 0)).map(agentPhone)
}

/** Dev Mode's test runs, saved under ~/CalmOS/Dev runs (docs/agents.md), with their step films drawn in a hidden window. */
const devRuns = new DevRuns(undefined, undefined, makeFilm)

/** The local MCP server for AI agents (docs/agents.md), listening only while Settings > AI agents is on. */
const agentServer = new AgentServer({
  version: app.getVersion(),
  agents: () => settings?.agents ?? [],
  phones: agentPhones,
  timings: agentTimes,
  runs: devRuns,
  computerName: () => local?.name ?? desktopName(),
  used: (id, at) => {
    if (!settings.agents.some((a) => a.id === id)) return
    settings = { ...settings, agents: settings.agents.map((a) => (a.id === id ? { ...a, lastUsed: at } : a)) }
    settingsStore.save(settings)
    changed()
  },
  changed: () => changed(),
})

/** Starts or stops the agents' server to match the setting. */
function applyAgentServer() {
  if (settings.agentsOn) void agentServer.start()
  else if (agentServer.listening || agentServer.error) void agentServer.stop()
}

/** Picks the phone everything acts on, from the header's or the tray's Phone menu; kept across restarts. */
function choosePhone(id: string) {
  if (!links.has(id) || settings.phoneChoice === id) return
  settings = { ...settings, phoneChoice: id }
  settingsStore.save(settings)
  changed()
  // Settings shows the picked phone's own switch for the sound.
  push({ type: 'phoneHeadset' })
}

/** Low Power Mode or Reduce transparency: Liquid glass draws plainly. Watched only while the look is on. */
const plainGlass = new PlainGlass(() => changed())

function snapshot(): Snapshot {
  const link = focused()
  const pairedIds = new Set(phones.map((p) => p.id))
  const pairedTail = new Set(phones.map((p) => p.tailscaleName).filter((n): n is string => !!n))
  return {
    os: process.platform === 'darwin' ? 'darwin' : process.platform === 'win32' ? 'win32' : 'linux',
    desktopName: local?.name ?? desktopName(),
    keysAvailable: !!local,
    phones: [...links.values()].map((l) => ({
      id: l.phone.id,
      name: l.phone.name,
      path: l.peer ? l.live.path : l.phone.lastPath,
      lastSeen: l.phone.lastSeen,
      connected: !!l.peer,
      nextTry: l.peer ? null : l.nextTry,
      unshared: l.phone.unshared,
    })),
    candidates: candidatesNow(pairedIds, pairedTail),
    pairing,
    phone: link
      ? {
          ...link.live,
          media: link.live.media?.art ? { ...link.live.media, art: mediaArt.url(link.live.media.art) } : link.live.media,
          relayed: link.relayed,
          tailnetOnLan: link.tailnetOnLan,
          tailnetVia: link.tailnetVia ?? undefined,
          phoneWifi: link.peer ? (link.phoneWifi(localAddresses()) ?? undefined) : undefined,
          lanRefused: link.lanRefused || undefined,
          routeHeld: link.routeHeld || undefined,
          sync: syncCache[link.phone.id] ?? {},
          recentCalls: recentCalls[link.phone.id] ?? [],
          backFrom: link.peer ? (welcomes.get(link.peer) ?? null) : null,
          deepDone: deepDone.get(link.phone.id) ?? null,
        }
      : null,
    settings,
    shortcuts: shortcutRegistry.states((id) => ({
      accelerator: configuredShortcut(settings, id, osName),
      default: defaultShortcut(id, osName),
      atDefault: atDefault(settings, id, osName),
    })),
    barShortcuts: shortcutRegistry.barStates(),
    nearby: nearby.status(),
    unlock: phoneUnlock.status(),
    transfers: transfers.list,
    work: work.list,
    drop: [...dropRuns].reverse().map((run) => run.progress(transfers.list)).find((p) => p !== null) ?? null,
    notes: { ...notes, usb: usbNote(discovery.usb.state()) },
    version: app.getVersion(),
    fingerprint: local ? fingerprint(local.key.publicKey) : '',
    extensionConnected: deep.extensionConnected,
    usagePhoneOff: usage.phoneOff,
    mirror: mirrorSummary,
    routes:
      link && !link.peer
        ? routeStatuses(link.lastDial, {
            cable: cableState(discovery.usb.state()),
            tailscaleHere: tailscaleHere(),
            dialing: link.nextTry === null,
            relay: !relayAuth?.access() ? 'signed_out' : link.relayOtherAccount ? 'other_account' : 'signed_in',
          })
        : [],
    routeHint:
      link && !link.peer
        ? thingsToCheck(link.lastDial, { tailscaleHere: tailscaleHere(), phoneOnTailnet: !!link.phone.tailscaleName, relayOtherAccount: link.relayOtherAccount })
        : null,
    relay: {
      ...(relayAuth?.status() ?? { email: null, signingIn: false }),
      otherAccount: [...links.values()].some((l) => l.relayOtherAccount) || undefined,
    },
    held: link ? outbox.list(link.phone.id) : [],
    update: updateStatus(updates?.state, updates ? updateReady : null, updates ? null : (updatesUnavailableReason() ?? 'This copy of CalmOS does not update itself.'), updates?.checked ?? null),
    saveTo: saveToNow(),
    agentServer: { on: agentServer.listening, error: agentServer.error ?? undefined, url: mcpUrl() },
    plainGlass: plainGlass.plain,
  }
}

/** The focused phone as the bar's mirror store reads it. */
function barLive() {
  const link = focused()
  if (!link) return null
  const live = link.live
  return {
    id: link.phone.id,
    name: link.phone.name,
    connected: !!link.peer,
    path: link.peer ? live.path : link.phone.lastPath,
    relayed: link.relayed,
    lastSeen: link.phone.lastSeen,
    nextTry: link.peer ? null : link.nextTry,
    features: live.features,
    device: live.device,
    deep: live.deep,
    media: live.media,
    profile: live.profile,
    otp: live.otp,
    call: live.call,
    notifications: live.notifications.length,
    replies: live.notifications
      .filter((n) => n.canReply)
      .sort((a, b) => b.time - a.time)
      .map((n) => ({
        key: n.key,
        pkg: n.pkg,
        appName: n.appName,
        title: n.title,
        senders: [...new Set((n.messages ?? []).map((m) => m.sender).filter(Boolean))],
        time: n.time,
      })),
    sync: syncCache[link.phone.id] ?? {},
  }
}

/** Where things are saved, for Settings and the save buttons; looked at once a snapshot at most. */
function saveToNow(): SaveTo {
  const folder = saveFolderNow()
  return { label: folder.label, path: folder.dir, chosen: folder.chosen, missing: folder.missing }
}

/** Windows out of sight get the state when they show again; see statefanout.ts. */
const fanout = new StateFanout<Snapshot>(snapshotWakeKey)
app.on('browser-window-created', (_, win) => {
  const catchUp = () => fanout.catchUp(win, snapshot)
  win.on('show', catchUp)
  win.on('restore', catchUp)
})

let pendingBroadcast = false
function changed() {
  if (pendingBroadcast) return
  pendingBroadcast = true
  setImmediate(() => {
    pendingBroadcast = false
    const snap = snapshot()
    fanout.send(snap, BrowserWindow.getAllWindows())
    applyLook(snap)
    updateTray(snap)
    applyMenu()
    barMirror.changed()
  })
}

/** The app menu, built again only when what it shows changed. */
let lastMenuKey: string | null = null
/**
 * The View menu leaves out pages the focused phone's build can't fill, so
 * their shortcuts don't open a dead page. The Phone menu follows the phone in
 * use, as the tray does.
 */
function applyMenu() {
  const link = focused()
  const here = !!link?.peer
  const has = (feature: Feature) => here && !!link?.live.features.includes(feature)
  const updateItem = updateMenuLabel(updates?.state, updates ? updateReady : null)
  const mirrorOpen = !!mirrorWindow && !mirrorWindow.isDestroyed()
  const state: AppMenuState = {
    hidden: hiddenViews(link?.phone.unshared),
    update: { label: updateItem.action === 'check' ? 'Check for updates…' : updateItem.label, enabled: updateItem.enabled },
    screen: { label: screenLabel({ open: mirrorOpen, live: false, recording: false, front: mirrorInFront() }), enabled: here || mirrorOpen },
    connected: here,
    camera: has('camera'),
    deep: has('deep'),
    deepActive: !!link?.live.deep?.active,
    shortcuts: Object.fromEntries(SHORTCUT_IDS.flatMap((id) => (shortcutRegistry.registered(id) ? [[id, shortcutRegistry.registered(id)]] : []))),
  }
  const key = JSON.stringify(state)
  if (key === lastMenuKey) return
  lastMenuKey = key
  setAppMenu(appMenuActions, state)
}

const appMenuActions: AppMenuActions = {
  open: (view) => showMain(view),
  update: () => runUpdateItem(),
  screen: () => toggleMirror(),
  findPhone: () => findPhone('menu'),
  sendClipboard: () => void sendClipboardToPhone('menu'),
  photo: () => void takePhoto('menu'),
  deepStart: (minutes) => startDeep(minutes, 'menu'),
  deepEnd: () => endDeep(),
  website: () => void shell.openExternal(CALMOS_SITE),
  // The notes page for the version that's running, the same page the "Updated to" notice opens.
  whatsNew: () => void shell.openExternal(releaseNotesUrl(app.getVersion())),
  copyDiagnostics: () => {
    writeClipboard(diagnostics())
    showNotice('Diagnostics copied', 'Paste them into your message to us.')
  },
}

/** Help > Copy diagnostics: versions and states, nothing personal (shared/appmenu.ts). */
function diagnostics(): string {
  const snap = snapshot()
  const updateItem = updateMenuLabel(updates?.state, updates ? updateReady : null)
  return diagnosticsText({
    version: app.getVersion(),
    os: osName,
    osVersion: process.getSystemVersion(),
    arch: process.arch,
    look: settings.look,
    phones: snap.phones.map((p) => ({ name: p.name, connected: p.connected, path: p.path, unshared: p.unshared })),
    focused: snap.phone?.name ?? null,
    features: snap.phone?.features ?? [],
    keychain: phoneUnlock.keychainStatus,
    update: updates ? updateItem.label : (updatesUnavailableReason() ?? 'off'),
    shortcuts: SHORTCUT_IDS.map((id) => ({ label: SHORTCUT_LABELS[id], ...snap.shortcuts[id] })),
  })
}

function push(event: PushEvent, win: BrowserWindow | null = mainWindow) {
  if (win && !win.isDestroyed()) win.webContents.send('push', event)
}

/** Follow the phone's theme once paired; the system's before that. */
function applyLook(snap: Snapshot) {
  const theme = snap.phone?.appearance?.theme
  const source = theme ?? 'system'
  if (nativeTheme.themeSource !== source) nativeTheme.themeSource = source
  const dark = theme ? theme === 'dark' : nativeTheme.shouldUseDarkColors
  // Quitting destroys the window before a state update queued with setImmediate runs.
  // A Liquid glass window stays see-through; its page draws the tint.
  if (mainWindow && !mainWindow.isDestroyed() && !liquidOn(settings)) mainWindow.setBackgroundColor(dark ? '#000000' : '#ffffff')
}

// ---- windows -------------------------------------------------------------

/** [then] follows the navigate, for a view that should open on something in particular. */
function showMain(view?: View, then?: PushEvent, place?: Rect) {
  if (!mainWindow || mainWindow.isDestroyed()) {
    mainWindow = createMainWindow(true, liquidOn(settings), place)
    mainWindow.on('close', (event) => {
      if (quitting) return
      event.preventDefault()
      mainWindow?.hide()
      dockToBackground()
      sayStillRunning()
    })
    mainWindow.webContents.once('did-finish-load', () => {
      if (view) push({ type: 'navigate', view })
      if (then) push(then)
    })
  } else {
    fanout.catchUp(mainWindow, snapshot)
    if (mainWindow.isMinimized()) mainWindow.restore()
    mainWindow.show()
    mainWindow.focus()
    if (view) push({ type: 'navigate', view })
    if (then) push(then)
  }
  if (process.platform === 'darwin') void app.dock?.show()
  usage.opened()
}

/**
 * Glass can only be set up when a window is made, so a new look makes the
 * main window again in the same place, on the same view. The bar and the call
 * card are made again the next time they show.
 */
function lookChanged() {
  if (liquidOn(settings)) plainGlass.start()
  for (const win of [barWindow, callWindow]) if (win && !win.isDestroyed()) win.destroy()
  barWindow = null
  barReady = false
  callWindow = null
  // The bar is kept warm: made again for the new look once things settle.
  setTimeout(warmBar, 1500)
  const old = mainWindow
  if (!old || old.isDestroyed()) return
  const place = old.getNormalBounds()
  const visible = old.isVisible()
  mainWindow = null
  if (visible) showMain('settings', undefined, place)
  old.destroy()
}

/** One-time hints already given. */
const TIPS_FILE = 'tips.json'

/** The first time the window is closed, one notice that CalmOS keeps running by its tray icon. */
function sayStillRunning() {
  const tips = readJson<{ stillRunning?: boolean }>(TIPS_FILE, {})
  if (tips.stillRunning) return
  writeJson(TIPS_FILE, { ...tips, stillRunning: true })
  const { title, body } = stillRunningNotice(process.platform)
  showNotice(title, body)
}

/** macOS: with the setting on, a hidden main window leaves only the tray icon. showMain brings the Dock icon back. */
function dockToBackground() {
  if (process.platform !== 'darwin' || !settings.hideDockInBackground) return
  if (mainWindow && !mainWindow.isDestroyed() && mainWindow.isVisible()) return
  app.dock?.hide()
}

/**
 * Makes the bar window if it is not there, hidden, so the shortcut only has
 * to place and show it. It stays loaded from then on: blur and Esc hide it.
 */
function warmBar(): BrowserWindow {
  if (barWindow && !barWindow.isDestroyed()) return barWindow
  const win = createBarWindow(liquidOn(settings))
  barWindow = win
  barReady = false
  win.on('blur', () => win.hide())
  win.on('closed', () => {
    if (barWindow === win) {
      barWindow = null
      barReady = false
    }
  })
  win.webContents.once('did-finish-load', () => {
    if (barWindow !== win) return
    barReady = true
    barMirror.sendNow()
    if (barShowWhenReady) {
      barShowWhenReady = false
      toggleBar()
    }
  })
  return win
}

function toggleBar() {
  const win = warmBar()
  if (!barReady) {
    // The first press right after launch: it shows as soon as it has loaded.
    barShowWhenReady = true
    return
  }
  if (win.isVisible()) {
    win.hide()
    return
  }
  const at = Date.now()
  placeBar(win)
  fanout.catchUp(win, snapshot)
  win.show()
  win.focus()
  push({ type: 'barShown', at }, win)
  // A code or a ring that ran out while it was hidden.
  barMirror.changed()
  refreshGlance()
}

let glanceAsking = false
/** The next alarm and today's steps for the bar, asked as it opens when over a minute old; kept in memory only. */
function refreshGlance() {
  const link = focused()
  const peer = link?.peer
  if (!link || !peer || glanceAsking || !link.live.features.includes('glance') || !barMirror.glanceDue(link.phone.id)) return
  glanceAsking = true
  void peer
    .request('device.glance', {}, { timeoutMs: 10_000 })
    .then(
      ({ t: _t, re: _re, ...data }) => barMirror.answer(link.phone.id, 'device.glance', {}, data),
      () => {},
    )
    .finally(() => (glanceAsking = false))
}

/** Search contacts from the bar (Settings); on when never set. */
function contactsOn() {
  return settings.barContacts !== false
}

/** Phones whose contacts are being asked for; true when contacts.changed came meanwhile, to ask once more. */
const contactsAsking = new Map<string, boolean>()
/**
 * The phone's contacts for the bar (main/barmirror.ts), kept with its other
 * answers on disk. Sends the revision kept here, so a list that didn't change
 * comes back as "unchanged" instead of whole.
 */
async function refreshContacts(link: PhoneLink) {
  const peer = link.peer
  const id = link.phone.id
  if (!peer || !contactsOn() || !link.live.features.includes('contacts')) return
  if (contactsAsking.has(id)) {
    contactsAsking.set(id, true)
    return
  }
  contactsAsking.set(id, false)
  try {
    const rev = barMirror.contactsRev(id)
    const { t: _t, re: _re, ...data } = await peer.request('contacts.list', rev ? { rev } : {}, { timeoutMs: 30_000 })
    // Turned off, or the phone gone or unpaired, while it was asked.
    if (contactsOn() && link.peer === peer && links.get(id) === link) {
      barMirror.answer(id, 'contacts.list', {}, data)
      diskCache.keepAnswer(id, 'contacts.list', {}, data)
    }
  } catch {
    // Asked again on the next connect or change.
  } finally {
    const again = contactsAsking.get(id)
    contactsAsking.delete(id)
    if (again) void refreshContacts(link)
  }
}

/** An app was installed or removed: the bar's apps come from a new apps.list. */
/** The bar's recent calls and text threads, asked as the Calls and Messages pages ask, so one answer serves both. */
const BAR_CALLS: RequestParams<'calllog.list'> = { limit: 200 }
const BAR_THREADS: RequestParams<'sms.threads'> = { limit: 60 }
const barListTimers = new Map<string, ReturnType<typeof setTimeout>>()

/** The call history or the texts changed on the phone: the bar's copy is asked again a moment later, once for a burst. */
function refreshBarList(link: PhoneLink, t: 'calllog.list' | 'sms.threads') {
  const feature = t === 'calllog.list' ? 'calllog' : 'sms'
  const id = `${link.phone.id}:${t}`
  if (barListTimers.has(id) || !link.live.features.includes(feature)) return
  barListTimers.set(
    id,
    setTimeout(() => {
      barListTimers.delete(id)
      const peer = link.peer
      if (!peer || links.get(link.phone.id) !== link) return
      const params = t === 'calllog.list' ? BAR_CALLS : BAR_THREADS
      peer.request(t, params, { timeoutMs: 20_000 }).then(
        ({ t: _t, re: _re, ...data }) => {
          if (links.get(link.phone.id) !== link) return
          diskCache.keepAnswer(link.phone.id, t, params, data)
          barMirror.answer(link.phone.id, t, params, data)
        },
        () => {},
      )
    }, 1500),
  )
}

async function refreshApps(link: PhoneLink) {
  const peer = link.peer
  if (!peer || !link.live.features.includes('apps')) return
  try {
    const { t: _t, re: _re, ...data } = await peer.request('apps.list', {}, { timeoutMs: 20_000 })
    if (links.get(link.phone.id) !== link) return
    diskCache.keepAnswer(link.phone.id, 'apps.list', {}, data)
    barMirror.answer(link.phone.id, 'apps.list', {}, data)
  } catch {
    // The next connect asks again.
  }
}

function barFromShortcut() {
  used('ask_bar', 'shortcut')
  toggleBar()
}

function showCall() {
  const call = focused()?.live.call
  if (!call || call.state !== 'ringing') {
    if (callWindow && !callWindow.isDestroyed()) callWindow.hide()
    return
  }
  if (!callWindow || callWindow.isDestroyed()) {
    callWindow = createCallWindow(liquidOn(settings))
    callWindow.webContents.once('did-finish-load', () => callWindow?.showInactive())
    return
  }
  // The card was hidden since the last ring: it shows this call, not that one, where the pointer is now.
  if (!callWindow.isVisible()) placeCall(callWindow, liquidOn(settings))
  fanout.catchUp(callWindow, snapshot)
  callWindow.showInactive()
}

// ---- notifications -------------------------------------------------------

const shown = new Map<string, Notification>()
const banners = new Banners(() => ({ bottom: settings.bannerCorner === 'bottom', display: settings.bannerDisplay === 'main' ? 'main' : 'pointer' }))
const seenNotifications = new SeenNotifications(
  readJson<{ ids: string[] }>('seen-notifications.json', { ids: [] }).ids,
  (ids) => writeJson('seen-notifications.json', { ids }),
)
let heldBack = 0
const iconCache = new Map<string, string | null>()

/** A phone app's icon as base64, for banners. */
async function appIconData(pkg: string): Promise<string | null> {
  if (iconCache.has(pkg)) return iconCache.get(pkg) ?? null
  const link = focused()
  if (!link) return null
  const bytes = await phoneImage(link.phone.id, 'icon', pkg)
  const data = bytes ? bytes.toString('base64') : null
  // A miss while the phone is away is asked again later.
  if (data || link.peer) iconCache.set(pkg, data)
  return data
}

const IMAGE_REQUESTS = {
  photo: (id: string) => ['photos.thumb', { photoId: id }],
  chat: (id: string) => ['chats.thumb', { attachmentId: id }],
  file: (id: string) => ['files.thumb', { path: fileOfThumb(id) }],
  icon: (id: string) => ['app.icon', { pkg: id }],
  // Part ids stay with their picture, so a thumbnail is asked for once.
  mms: (id: string) => ['sms.thumb', { partId: id }],
} as const satisfies Record<ImageKind, (id: string) => [RequestType, object]>

/** A thumbnail or icon from the disk cache, else from the phone when it is connected. */
function phoneImage(phoneId: string, kind: ImageKind, id: string): Promise<Buffer | null> {
  return diskCache.image(phoneId, kind, id, async () => {
    const peer = links.get(phoneId)?.peer
    if (!peer) return null
    const [t, params] = IMAGE_REQUESTS[kind](id)
    const reply = await peer.request(t, params, { timeoutMs: kind === 'icon' ? 4000 : 20_000 })
    return typeof reply.data === 'string' ? Buffer.from(reply.data, 'base64') : null
  })
}

const imageType = (bytes: Buffer) =>
  bytes[0] === 0x89 ? 'image/png' : bytes[0] === 0xff ? 'image/jpeg' : bytes.subarray(8, 12).toString() === 'WEBP' ? 'image/webp' : 'application/octet-stream'

async function serveImage(request: Request): Promise<Response> {
  const art = mediaArt.bytes(request.url)
  if (art) return new Response(new Uint8Array(art), { headers: { 'content-type': imageType(art), 'cache-control': 'max-age=31536000, immutable' } })
  const image = imageFromUrl(request.url)
  const bytes = image ? await phoneImage(image.phoneId, image.kind, image.id) : null
  if (!bytes) return new Response(null, { status: 404, headers: { 'cache-control': 'no-store' } })
  // The same id always means the same picture, so the window may keep it for the run.
  return new Response(new Uint8Array(bytes), { headers: { 'content-type': imageType(bytes), 'cache-control': 'max-age=31536000, immutable' } })
}

/** Drops on the phone screen window still on their way: the newest shows its progress there, and Stop stops them all. */
const dropRuns = new Set<DropRun>()

/**
 * One of CalmOS's own notices, as one short line that leaves after a few
 * seconds. News that arrives by itself waits out a pause or Do not disturb
 * here; an answer to something just done always shows (shared/banners.ts).
 */
function showNotice(title: string, body: string, onClick?: () => void, kind: NoticeKind = 'answer', openLabel?: string) {
  if (kind === 'news' && quietHere()) return
  if (banners.supported) {
    banners.show(
      { id: `notice:${Date.now()}:${Math.random()}`, title, body, time: Date.now(), icon: null, life: NOTICE_MS, notice: true, bottom: settings.bannerCorner === 'bottom', openLabel },
      { open: onClick },
    )
    return
  }
  if (!Notification.isSupported()) return
  const note = new Notification({ title, body, icon: process.platform === 'darwin' ? undefined : appIcon })
  if (onClick) note.on('click', onClick)
  note.show()
}

/** Something saved on this computer: "Screenshot saved · In Downloads/CalmOS", with Show to see it in its folder. */
function showSaved(title: string, body: string, path: string | null | undefined) {
  showNotice(title, body, path ? () => shell.showItemInFolder(path) : undefined, 'answer', path ? 'Show' : undefined)
}

/** Banners never take focus, so a click on one does not bring CalmOS forward by itself. */
function showNotifications() {
  if (process.platform === 'darwin') app.focus({ steal: true })
  showMain('notifications')
}

/** A pause from the tray or Do not disturb here: banners and CalmOS's news wait. */
function quietHere(): boolean {
  return dndHere || Date.now() < bannersPausedUntil
}

/** Stops, or starts again, the banners from one phone app here; the Notifications page still lists them. */
function muteApp(pkg: string, appName: string, on: boolean) {
  settings = { ...settings, bannerMuted: withMuted(settings.bannerMuted, pkg, appName, on) }
  settingsStore.save(settings)
  if (on) banners.removeApp(pkg)
  changed()
}

function closeShown(key: string) {
  shown.get(key)?.close()
  shown.delete(key)
  banners.remove(key)
}

// ---- replies that wait for the phone ----------------------------------------

/** Holds [send] for [link]'s phone: it goes once the phone is back (sendHeld). */
function hold(link: PhoneLink, send: HeldSend) {
  outbox.add({ ...send, id: randomUUID(), phoneId: link.phone.id, at: Date.now() })
  changed()
}

/**
 * A reply from a banner or a system notification: sent now, or held when the
 * phone is away and nothing went out. False when the phone said no.
 */
async function replyOrHold(link: PhoneLink, key: string, text: string): Promise<boolean> {
  const peer = link.peer
  const send: HeldSend = { t: 'notif.reply', params: { key, text } }
  try {
    if (!peer) throw new PeerError('failed', NOT_CONNECTED)
    await peer.request(send.t, send.params, { timeoutMs: requestTimeout(send.t) })
    return true
  } catch (error) {
    if (!(error instanceof PeerError) || !neverSent(error.code, error.message)) return false
    hold(link, send)
    showNotice(`Reply waits for ${link.phone.name}`, 'It goes when the phone is back.')
    return true
  }
}

/** The phone is back: what waited for it goes, once each, oldest first. Taken out first, so nothing goes twice. */
async function sendHeld(link: PhoneLink, peer: Peer) {
  const due = outbox.take(link.phone.id)
  if (!due.length) return
  changed()
  for (const [i, held] of due.entries()) {
    try {
      await peer.request(held.t, held.params, { timeoutMs: requestTimeout(held.t) })
      const win = mainWindow && !mainWindow.isDestroyed() ? mainWindow : null
      push({ type: 'heldSent', held, phoneName: link.phone.name }, win)
      if (!win?.isVisible()) showNotice(`Sent when ${link.phone.name} came back`, heldText(held), undefined, 'news')
    } catch (error) {
      const code = error instanceof PeerError ? error.code : 'failed'
      const message = error instanceof Error ? error.message : String(error)
      // Dropped again before it went: it and the rest wait for the next return.
      if (neverSent(code, message)) {
        outbox.putBack(due.slice(i))
        break
      }
      const why = phoneErrorWords(code, message, held.t, link.phone.name).text
      showNotice(`Not sent when ${link.phone.name} came back`, `${heldText(held)}\n${why}`)
    }
  }
  changed()
}

async function mirrorNotification(link: PhoneLink, notif: Notif) {
  if (notif.silent || (!banners.supported && !Notification.isSupported())) return
  // The phone's Do not disturb, as its Computers settings say, a pause from the tray, banners turned off and
  // an app whose banners were stopped quiet this computer; the Notifications page still lists them.
  if (heldByPhoneDnd(link.live.device, notif) || quietHere()) return
  if (!settings.bannerShow || Object.hasOwn(settings.bannerMuted, notif.pkg)) return
  // Marked only once it is announced, so one first seen while quiet still gets its banner on a re-post later.
  // Deep mode counts as announced: its end notice reports what came in, and re-posts must not inflate that count.
  if (!seenNotifications.first(link.phone.id, notif)) return
  if (link.live.deep?.active) {
    heldBack++
    return
  }
  const iconData = await Promise.race([
    appIconData(notif.pkg),
    new Promise<null>((resolve) => setTimeout(() => resolve(null), 800)),
  ])
  const replyFailed = () => showNotice('Reply not sent', 'The phone could not send it.')
  if (banners.supported) {
    const asked = async <K extends 'notif.action' | 'notif.reply'>(t: K, params: RequestParams<K>) => {
      const peer = link.peer
      if (!peer) return false
      try {
        await peer.request(t, params)
        return true
      } catch {
        return false
      }
    }
    banners.show(
      {
        id: notif.key,
        title: notif.title || notif.appName,
        body: notif.text,
        time: notif.time,
        icon: iconData ? `data:image/png;base64,${iconData}` : null,
        phone: { name: link.phone.name, appName: notif.appName, canReply: notif.canReply, actions: notif.actions },
        rich: richBanner(link, notif, settings.notifPictures),
        life: bannerLife(settings.bannerKeepS),
        bottom: settings.bannerCorner === 'bottom',
      },
      {
        app: { pkg: notif.pkg, name: notif.appName },
        open: showNotifications,
        action: (actionId) => asked('notif.action', { key: notif.key, actionId }),
        reply: async (text) => {
          const sent = await replyOrHold(link, notif.key, text)
          if (!sent) replyFailed()
          return sent
        },
      },
    )
    return
  }
  const mac = process.platform === 'darwin'
  const icon = iconData ? nativeImage.createFromDataURL(`data:image/png;base64,${iconData}`) : undefined
  const note = new Notification({
    title: notif.title || notif.appName,
    subtitle: mac ? notif.appName : undefined,
    body: mac || !notif.title ? notif.text : `${notif.text}\n${notif.appName}`,
    icon,
    hasReply: mac && notif.canReply,
    replyPlaceholder: 'Reply',
    actions: mac ? notif.actions.slice(0, 3).map((a) => ({ type: 'button' as const, text: a.title })) : [],
    closeButtonText: mac && notif.actions.length ? 'Close' : undefined,
  })
  note.on('click', () => showMain('notifications'))
  note.on('reply', (_event, text) => {
    void replyOrHold(link, notif.key, text).then((sent) => {
      if (!sent) replyFailed()
    })
  })
  note.on('action', (_event, index) => {
    const action = notif.actions[index]
    if (action) void link.peer?.request('notif.action', { key: notif.key, actionId: action.id }).catch(() => {})
  })
  shown.get(notif.key)?.close()
  shown.set(notif.key, note)
  note.show()
}

// ---- otp + clipboard -----------------------------------------------------

let lastClip = ''
/** Fingerprint of the image last seen on, or written to, the clipboard; '' when it holds none. */
let lastImage = ''
/** A watch tick or an image write is running; the next tick waits. */
let clipBusy = false
let clipTimer: ReturnType<typeof setInterval> | null = null

/** With Share clipboard off the phone is told so, and sends only what the person sends on purpose. */
const desktopFeatures = () =>
  FEATURES.filter((f) => (f !== 'clipboard' || settings.clipboardSync) && (f !== 'mic' || phoneMicSupported()) && (f !== 'headset' || phoneHeadsetSupported()))

function writeClipboard(text: string) {
  lastClip = text
  void clipboard.writeText(text)
}

function handleOtp(otp: Otp) {
  used('otp_copy', 'phone')
  writeClipboard(otp.code)
  push({ type: 'otp', code: otp.code, appName: otp.appName })
  // Always said, even while paused: the clipboard here just changed.
  showNotice(`${otp.code} copied`, `Code from ${otp.appName}`)
  clearCodeLater(otp.code)
  codeInMenuBar(otp.code)
}

/** How long a new code shows beside the menu bar icon on a Mac. */
const CODE_TITLE_MS = 30_000
let codeTitleTimer: ReturnType<typeof setTimeout> | undefined
/** macOS: the code beside the menu bar icon for a while, so it can be read without opening anything. */
function codeInMenuBar(code: string) {
  if (process.platform !== 'darwin' || !tray || tray.isDestroyed()) return
  clearTimeout(codeTitleTimer)
  tray.setTitle(` ${code}`, { fontType: 'monospacedDigit' })
  codeTitleTimer = setTimeout(() => {
    if (tray && !tray.isDestroyed()) tray.setTitle('')
  }, CODE_TITLE_MS)
}

/** A code leaves the clipboard after a minute, unless something else was copied since. */
function clearCodeLater(code: string) {
  setTimeout(async () => {
    if ((await clipboard.readText()) === code) writeClipboard('')
  }, 60_000)
}

/**
 * Text first, as before. Images only when there is no text, and only once
 * the cheap raw fingerprint changes: reading `image/png` re-encodes it.
 */
async function imageFingerprint(item: ClipboardItem | undefined): Promise<string> {
  if (!item?.types.includes('image/png')) return ''
  const blob = await item.getType(rawImageType(item.types) ?? 'image/png')
  if (!(blob instanceof Blob)) return ''
  return sampledHash(new Uint8Array(await blob.arrayBuffer()))
}

async function sendClipImage(item: ClipboardItem) {
  const targets = [...links.values()].filter((link) => link.live.features.includes('clipboard') && link.live.features.includes('clipimage'))
  if (targets.length === 0) return
  const original = Buffer.from(await (await item.getType('image/png')).arrayBuffer())
  const image = nativeImage.createFromBuffer(original)
  if (image.isEmpty()) return
  const { width, height } = image.getSize()
  const fit = fitWithin(width, height)
  const png = fit ? image.resize(fit).toPNG() : original
  if (png.length > MAX_BYTES) return
  for (const link of targets) {
    const peer = link.peer
    if (!peer) continue
    const stream = peer.allocStream()
    peer.send({ t: 'file.offer', stream, name: 'Clipboard.png', size: png.length, mime: 'image/png', clip: true })
    void peer.sendStream(stream, [png]).catch(() => false)
  }
  used('clipboard_sync', 'computer')
}

/** An image the phone copied, put on the clipboard so Cmd/Ctrl+V pastes it. */
function receiveClipImage(peer: Peer, offer: FileOffer) {
  if (offer.size > MAX_BYTES) {
    peer.send({ t: 'stream.cancel', stream: offer.stream })
    return
  }
  const chunks: Buffer[] = []
  let size = 0
  peer.acceptStream(offer.stream, {
    data: (chunk) => {
      size += chunk.length
      if (size <= MAX_BYTES) chunks.push(chunk)
    },
    end: async (ok) => {
      const bytes = Buffer.concat(chunks)
      const image = ok && size <= MAX_BYTES ? nativeImage.createFromBuffer(bytes) : null
      if (!image || image.isEmpty()) return
      // With clipjpeg a photo comes as the JPEG it is; the clipboard takes PNG.
      const png = isPng(bytes) ? bytes : image.toPNG()
      while (clipBusy) await new Promise((resolve) => setTimeout(resolve, 50))
      clipBusy = true
      try {
        await clipboard.write([new ClipboardItem({ 'image/png': new Blob([new Uint8Array(png)], { type: 'image/png' }) })])
        // Seen already, so the watch does not send it straight back.
        lastClip = ''
        lastImage = await imageFingerprint((await clipboard.read())[0])
      } finally {
        clipBusy = false
      }
    },
  })
}

/**
 * Looks at the clipboard every second while someone is at the keys, and only
 * every IDLE_LOOK_MS otherwise. Text and the list of formats are cheap and
 * compared first; image bytes are read only when those changed, or when an
 * image with the same formats sat there IMAGE_RECHECK_MS with input since.
 */
function startClipboardWatch() {
  void clipboard.readText().then((text) => (lastClip = text))
  let wasOn = settings.clipboardSync
  // The formats on the clipboard at the last image read, and when that was.
  let lastTypes = ''
  let lastImageAt = 0
  let lastLookAt = 0
  clipTimer = setInterval(async () => {
    // With sync off, or no phone connected to send to, there is nothing to watch;
    // starting again takes what is on the clipboard then as the starting point, not as a new copy.
    const on = settings.clipboardSync && [...links.values()].some((link) => link.peer)
    if (!on || clipBusy) {
      wasOn = on && wasOn
      if (!on) lastTypes = ''
      return
    }
    const now = Date.now()
    const idleS = powerMonitor.getSystemIdleTime()
    // Nobody has touched the keys since the last look: a copy is unlikely, so look only now and then.
    if (wasOn && !clipLookDue(now, idleS, lastLookAt)) return
    lastLookAt = now
    clipBusy = true
    try {
      const fresh = wasOn
      wasOn = true
      const text = await clipboard.readText()
      if (text !== lastClip) {
        lastClip = text
        if (fresh && text && text.length <= 1_000_000) {
          for (const link of links.values()) if (link.live.features.includes('clipboard')) link.peer?.send({ t: 'clip.set', text })
          used('clipboard_sync', 'computer')
        }
      }
      const item = text ? undefined : (await clipboard.read())[0]
      const types = item?.types.join('\n') ?? ''
      if (!imageReadDue({ signalsChanged: types !== lastTypes, hasImage: !!item?.types.includes('image/png'), now, idleS, lastReadAt: lastImageAt })) return
      lastTypes = types
      lastImageAt = now
      const image = await imageFingerprint(item)
      if (image === lastImage) return
      lastImage = image
      if (fresh && item && image) await sendClipImage(item)
    } catch {
      // The clipboard changed mid-read; the next look reads it again.
      lastTypes = '\0'
    } finally {
      clipBusy = false
    }
  }, 1000)
}

// ---- phone events --------------------------------------------------------

async function refreshSync(link: PhoneLink, kind: SyncKind) {
  try {
    const peer = link.peer
    if (!peer) return
    const items = await listSync((params) => peer.request('sync.list', params), kind, syncCache[link.phone.id]?.[kind]?.items)
    // Unpaired while it was asked: nothing of the phone comes back to the disk.
    if (!items || links.get(link.phone.id) !== link) return
    syncCache[link.phone.id] = { ...syncCache[link.phone.id], [kind]: { items, at: Date.now() } }
    syncCacheFile.later()
    changed()
  } catch {
    // Unsupported kinds stay empty.
  }
}

/** Brings the notification history up to what [link]'s phone kept for it; with the history off, tells the phone to keep nothing. */
function takeNotifLog(link: PhoneLink) {
  const peer = link.peer
  if (peer) void history.takeLog(link.phone, (params) => peer.request('notif.history', params, { timeoutMs: 30_000 }) as Promise<never>)
}

async function onConnected(link: PhoneLink, hello: Wire) {
  const peer = link.peer
  if (!peer) return
  phoneUnlock.askKeychain()
  // Its hello may list Nearby: the beacon key is fetched now, not at the next slow tick.
  nearby.poke()
  // A session over Tailscale or the relay with a phone that says it is on this Wi-Fi moves there (held while a share runs).
  const route = link.sessionHost ? pathOf(link.sessionHost) : null
  if ((route === 'tailscale' || route === 'relay') && link.phoneWifi(localAddresses()) === 'here') void link.reroute(localAddresses())
  // A session that started on the relay looks for a better route at once (the cable, the same Wi-Fi, Tailscale).
  else if (route === 'relay' && !sessionStart.has(peer)) void link.reroute(localAddresses())
  // Before anything is tracked: an off phone keeps this computer quiet too.
  usage.phoneSaid(link.phone.id, phoneUsageOf(hello))
  // hello comes again whenever a phone switch changes; only the first one is a connect.
  const first = !sessionStart.has(peer)
  if (first) {
    sessionStart.set(peer, Date.now())
    // A phone on the cable whose app was off answers now: read its key there, so the session can move to the cable.
    if (link.live.path !== 'usb') discovery.usb.phoneConnected()
    usage.track({ event: 'phone_connected', path: link.live.path ?? 'lan' })
    const context = { ...link.session, quietBefore: lastResume, now: Date.now() }
    const notice = connectNotice(link.phone.name, link.live.path, context)
    if (notice) showNotice(notice.title, notice.body, undefined, 'news')
    const since = backFrom(context)
    if (since !== null) welcomes.set(peer, since)
  }
  void sendHeld(link, peer)
  phoneReady()
  const has = (f: string) => link.live.features.includes(f as never)
  // Play here goes to the phone as soon as it connects, when asked for in Settings; one phone at a time.
  // Also when the phone turns "Play the computer's sound" on for this computer while connected: its hello lists headset anew.
  const hadHeadset = headsetListed.get(peer) ?? false
  headsetListed.set(peer, has('headset'))
  // Settings shows whether this phone allows it: refreshed when it connects and when that changes.
  if (first || hadHeadset !== has('headset')) push({ type: 'phoneHeadset' })
  if (autoStartOnHello({ auto: settings.headsetAuto, first, has: has('headset'), had: hadHeadset, active: phoneHeadset.active, canStart: phoneHeadset.canStart(link) })) {
    autoStartHeadset(link)
  }
  // The first requests, small and shown at once; the lists wait for them (afterBurst).
  const burst: Promise<unknown>[] = []
  const load = async (t: RequestType, apply: (reply: Wire) => void) => {
    try {
      apply(await peer.request(t))
      changed()
    } catch {
      // The phone may not offer it.
    }
  }
  if (has('notifications')) {
    burst.push(load('notif.list', (r) => {
      if (Array.isArray(r.items)) link.live.notifications = (r.items as Notif[]).filter((n) => typeof n.key === 'string')
      if (!has('notifHistory')) for (const notif of link.live.notifications) history.record(link.phone, notif)
    }))
  }
  if (has('notifHistory')) takeNotifLog(link)
  if (has('device')) {
    burst.push(load('device.status', (r) => {
      link.live.device = r as never
      watchBattery(link)
    }))
  }
  if (has('deep')) {
    burst.push(load('deep.state', (r) => {
      link.live.deep = r as never
      deep.update(link.live.deep)
      // hello comes again on a feature change; only the first read since connecting is a fresh start (watchDeep).
      watchDeep(link)
    }))
  }
  if (has('sync')) for (const kind of ['tasks', 'spends', 'habits', 'notes'] as const) burst.push(refreshSync(link, kind))
  void checkBuild(link, peer)
  // The lists the bar searches, once the burst above has answered; asked with the same params as their pages, so one answer serves both.
  void afterBurst(burst).then(() => {
    if (link.peer !== peer) return
    const keep = async <K extends RequestType>(t: K, params: RequestParams<K>) => {
      try {
        const { t: _t, re: _re, ...data } = await peer.request(t, params, { timeoutMs: 20_000 })
        diskCache.keepAnswer(link.phone.id, t, params, data)
        barMirror.answer(link.phone.id, t, params, data)
      } catch {
        // The phone may not offer it.
      }
    }
    if (has('apps')) void keep('apps.list', {})
    if (has('chats')) void keep('chats.list', {})
    if (has('photos')) void keep('photos.recent', { limit: 60 })
    if (has('screentime')) void keep('screentime.days', { days: 7 })
    if (has('contacts')) void refreshContacts(link)
    // Recent calls and text threads for the bar (full build), with the params the Calls and Messages pages use.
    if (has('calllog')) void keep('calllog.list', BAR_CALLS)
    if (has('sms')) void keep('sms.threads', BAR_THREADS)
  })
}

/**
 * Learns what the phone's build of CalmOS can't share at all: what hello
 * lists is shared; for what it leaves out, a small request answers
 * `unsupported` only on a build without it (switched off answers `denied`).
 * Kept with the phone, so the dock stays right while it is away.
 */
async function checkBuild(link: PhoneLink, peer: Peer) {
  const { listed, missing } = toProbe(link.live.features)
  for (const kind of listed) learnBuild(link, kind, 'shared')
  for (const kind of missing) {
    const probe = BUILD_PROBES[kind]
    let outcome: ProbeOutcome
    try {
      await peer.request(probe.request, probe.params, { timeoutMs: 10_000 })
      outcome = 'shared'
    } catch (error) {
      outcome = outcomeOf(error instanceof PeerError ? error.code : 'failed')
    }
    if (link.peer !== peer) return
    learnBuild(link, kind, outcome)
  }
}

/** A quiet banner when the phone's battery just went low or finished charging, each switchable in Settings (DL-1). */
function watchBattery(link: PhoneLink) {
  const device = link.live.device
  if (!device) return
  const { armed, moment } = batteryMoment(batteryArmed.get(link.phone.id) ?? null, device)
  if (armed) batteryArmed.set(link.phone.id, armed)
  if (!moment) return
  if (moment === 'low' ? settings.batteryLowBanner === false : settings.batteryFullBanner === false) return
  showNotice(batteryNotice(moment, link.phone.name, device.battery), '', undefined, 'news')
}

/**
 * Notices a deep mode session ending, on either device, for one line on Home (DL-3).
 * The first read on a connection is a fresh start, so a session that ended
 * while the phone was away is not marked; later reads (a second hello on a
 * feature change included) follow on from it.
 */
function watchDeep(link: PhoneLink) {
  const id = link.phone.id
  const peer = link.peer
  const watched = !!peer && deepWatched.get(id) === peer
  const { seen, done } = followDeep(watched ? (deepSeen.get(id) ?? null) : null, link.live.deep, Date.now(), watched)
  if (peer) deepWatched.set(id, peer)
  if (seen) deepSeen.set(id, seen)
  else deepSeen.delete(id)
  if (!done) return
  deepDone.set(id, done)
  changed()
}

function learnBuild(link: PhoneLink, kind: Unshared, outcome: ProbeOutcome) {
  const next = nextUnshared(link.phone.unshared, kind, outcome)
  if (unsharedKey(next) === unsharedKey(link.phone.unshared)) return
  link.phone = { ...link.phone, unshared: [...next] }
  phoneUpdated(link.phone)
}

function onPhoneMessage(link: PhoneLink, message: Wire) {
  const peer = link.peer
  switch (message.t) {
    case 'hello':
      void resumeMirror(link)
      return
    case 'lan':
      // The phone's Wi-Fi changed (the link noted where): a session over Tailscale or the relay moves there now.
      void link.reroute(localAddresses(), true)
      return
    case 'device.status':
      // DND turned off on the phone ends it here too; a toggle from here waits for its own answer first.
      if (dndHere && message.dnd === false && link === focused() && Date.now() - dndAskedAt > 5000) {
        dndHere = false
        changed()
      }
      watchBattery(link)
      return
    case 'appearance':
    case 'media.state':
    case 'profile.state':
      return
    case 'notif.posted':
      // A phone that keeps its own log hands it all over from there, whole (notif.logged).
      if (!link.live.features.includes('notifHistory')) history.record(link.phone, message as unknown as Notif)
      void mirrorNotification(link, message as unknown as Notif)
      return
    case 'notif.logged':
      takeNotifLog(link)
      return
    case 'notif.removed':
      closeShown(String(message.key))
      return
    case 'otp':
      if (typeof message.code === 'string') {
        history.codeSeen(message.code)
        handleOtp(message as unknown as Otp)
      }
      return
    case 'call.state':
      if (link.live.call?.state === 'ringing' && link.live.call.number) rememberCall(link.phone.id, { number: link.live.call.number, name: link.live.call.name })
      showCall()
      return
    case 'deep.state': {
      const wasActive = deep.active
      deep.update(link.live.deep)
      watchDeep(link)
      // What the phone's blocked apps said meanwhile was held back until now.
      if (!link.live.deep?.active && link.live.features.includes('notifHistory')) takeNotifLog(link)
      tracker.setInterval(deep.active ? 2000 : 5000)
      if (wasActive && !deep.active && heldBack > 0) {
        const count = heldBack
        heldBack = 0
        showNotice('Deep mode ended', `${count} notification${count === 1 ? '' : 's'} came in.`, showNotifications, 'news')
      }
      return
    }
    case 'remote.state':
    case 'remote.control':
      if (peer) void handleRemote(peer, message, remoteContext(settings.phoneRemote))
      return
    case 'proximity.changed':
      nearby.keyChanged(link)
      nearby.poke()
      return
    case 'clip.set':
      if (typeof message.text === 'string') writeClipboard(message.text)
      used('clipboard_sync', 'phone')
      return
    case 'link.open':
      if (typeof message.url === 'string' && /^https?:\/\//i.test(message.url)) void shell.openExternal(message.url)
      used('receive_link', 'phone')
      return
    case 'file.offer': {
      if (!peer) return
      const offer = message as unknown as FileOffer
      if (offer.clip === true) {
        receiveClipImage(peer, offer)
        used('clipboard_sync', 'phone')
        return
      }
      used('receive_file', 'phone')
      void transfers.receive(peer, offer).then((path) => {
        if (path) showSaved(`Saved ${offer.name}`, `In ${saveFolderNow().label}`, path)
      })
      return
    }
    case 'sync.changed':
      if (typeof message.kind === 'string') void refreshSync(link, message.kind as SyncKind)
      return
    case 'sms.new': {
      const sms: Extract<PushEvent, { type: 'sms' }> = { type: 'sms', phoneId: link.phone.id }
      if (message.message && typeof message.message === 'object') sms.message = message.message as typeof sms.message
      push(sms)
      refreshBarList(link, 'sms.threads')
      return
    }
    case 'sms.read': {
      const ids = Array.isArray(message.threadIds) ? message.threadIds.filter((id): id is string => typeof id === 'string') : []
      if (ids.length) push({ type: 'smsRead', phoneId: link.phone.id, threadIds: ids })
      refreshBarList(link, 'sms.threads')
      return
    }
    case 'calllog.changed':
      push({ type: 'calllog' })
      refreshBarList(link, 'calllog.list')
      return
    case 'apps.changed':
      void refreshApps(link)
      return
    case 'contacts.changed':
      if (barMirror.contactsStale(link.phone.id, message.rev)) void refreshContacts(link)
      return
    case 'screen.stop':
      mirrorSound.drop()
      if (mirrorPeer) mirrorPeer.live = false
      mirrorStream = null
      mirrorPeer = null
      push({ type: 'videoStop' }, mirrorWindow)
      mirrorChanged({ t: 'stopped' })
      return
    case 'control.state':
      if (!mirrorPeer || link.peer === mirrorPeer) {
        push({ type: 'controlState', on: message.on === true }, mirrorWindow)
        mirrorChanged({ t: 'control', on: message.on === true })
      }
      return
    case 'screen.state':
      if (!mirrorPeer || link.peer === mirrorPeer) {
        if (link.peer) mirrorLive.screenState(link.peer, message)
        watchMirrorLive()
        push({ type: 'screenState', shown: message.shown !== false, reason: typeof message.reason === 'string' ? message.reason : undefined }, mirrorWindow)
      }
      return
    case 'screen.audio':
      if (peer && mirrorWindow && link.peer === mirrorPeer) {
        mirrorSound.onEvent(peer, message, mirrorWindow)
        const sound = parseAudioState(message)
        if (sound) mirrorChanged({ t: 'sound', on: sound.on })
      }
      return
    case 'screen.audio.mute':
      if (mirrorWindow && link.peer === mirrorPeer) {
        const mute = parseMuteState(message)
        if (mute) push({ type: 'audioMute', mute }, mirrorWindow)
      }
      return
    // Only there to keep the phone's Wi-Fi awake while it is controlled from here; counted for the delay panel.
    case 'screen.nudge':
      if (link.peer === mirrorPeer) nudgesSeen++
      return
    case 'screen.stats':
      // With the nudges that arrived since the last, so the panel shows whether they ran, not only whether they run now.
      if (mirrorWindow && link.peer === mirrorPeer) push({ type: 'screenStats', stats: { ...message, nudgesSeen } }, mirrorWindow)
      nudgesSeen = 0
      return
    case 'screen.statusBar':
      if (mirrorWindow && link.peer === mirrorPeer) push({ type: 'statusBar', state: message }, mirrorWindow)
      // One that comes before its share is taken here waits for it (takeMirrorStream).
      else if (peer) earlyBars.keep(peer, message)
      return
    case 'camera.state':
    case 'camera.stop':
      camera.onMessage(peer, message)
      return
    case 'mic.start':
      if (peer) phoneMic.start(link, peer, message)
      return
    case 'mic.stop':
    case 'mic.state':
      phoneMic.onMessage(peer, message)
      return
    case 'headset.stop':
    case 'headset.call':
      phoneHeadset.onMessage(peer, message)
      return
    case 'headset.ask':
      if (peer) void phoneHeadset.ask(link, peer, message)
      return
    default:
      if (typeof message.id === 'number') peer?.replyError(message.id, 'unsupported', 'Not on this computer')
      else peer?.logUnknown(message.t)
  }
}

function persistPhones() {
  phonesStore.save(phones)
}

function phoneUpdated(updated: PairedPhone) {
  phones = phones.map((p) => (p.id === updated.id ? updated : p))
  persistPhones()
  changed()
}

function addLink(phone: PairedPhone): PhoneLink {
  if (!local) throw new Error('no key')
  const link = new PhoneLink(phone, local, discovery, {
    onMessage: onPhoneMessage,
    onConnected: (l, hello) => void onConnected(l, hello),
    onDisconnected: (l, peer) => {
      if (peer === mirrorPeer) mirrorDropped(l)
      phoneMic.onDisconnected(peer)
      phoneHeadset.onDisconnected(peer)
      // Settings stops showing that phone's own switch for the sound.
      push({ type: 'phoneHeadset' })
      // A keyed phone that left is listened for: Nearby starts its scanner now.
      nearby.poke()
      // What happens to deep mode and the battery while the phone is away is not seen, so it is not told.
      deepSeen.delete(l.phone.id)
      deepWatched.delete(l.phone.id)
      batteryArmed.delete(l.phone.id)
      const started = sessionStart.get(peer)
      if (started === undefined) return
      sessionStart.delete(peer)
      usage.track({ event: 'phone_disconnected', minutes: Math.round((Date.now() - started) / 60_000) })
    },
    onChange: changed,
    onUnpaired: (l) => removePhone(l.phone.id),
    onPhoneUpdated: phoneUpdated,
    tailnetNamesOfOthers: (l) =>
      new Set(phones.filter((p) => p.id !== l.phone.id).map((p) => p.tailscaleName).filter((n): n is string => !!n)),
    busy: (_l, peer) => sessionBusy(peer),
    onHeld: () => watchHeld(),
  })
  links.set(phone.id, link)
  return link
}

function removePhone(id: string) {
  const link = links.get(id)
  if (link?.peer) link.peer.send({ t: 'unpair' })
  setTimeout(() => link?.stop(), 150)
  links.delete(id)
  phones = phones.filter((p) => p.id !== id)
  nearby.poke()
  delete syncCache[id]
  // An unpaired phone's lists leave the disk now, not with the next change.
  syncCacheFile.later()
  void syncCacheFile.save()
  diskCache.dropPhone(id)
  barMirror.forget(id)
  forgetNotifImages(id)
  outbox.forget(id)
  delete recentCalls[id]
  writeJson('calls.json', recentCalls)
  usage.phoneForgotten(id)
  persistPhones()
  if (settings.phoneChoice === id) {
    settings = { ...settings, phoneChoice: '' }
    settingsStore.save(settings)
  }
  changed()
}

/** Keeps a phone that confirmed pairing (by code or QR) and hands its connection to a link. */
function finishPairing(result: PairResult) {
  const phone = keepKnownRoutes(result.phone, phones.find((p) => p.id === result.phone.id))
  phones = [phone, ...phones.filter((p) => p.id !== phone.id)]
  persistPhones()
  links.get(phone.id)?.stop()
  addLink(phone).adopt(result.peer, result.host, result.early, true)
  pairing = { stage: 'done', name: result.phone.name }
  changed()
  usage.track({ event: 'pairing_finished' })
  setTimeout(() => {
    if (pairing?.stage === 'done') {
      pairing = null
      changed()
    }
  }, 2500)
}

const qrPairing = new QrPairing({
  local: () => local,
  candidates: () =>
    discovery.candidates(new Set(phones.map((p) => p.id)), new Set(phones.map((p) => p.tailscaleName).filter((n): n is string => !!n))),
  onAsk: (code, name, until) => {
    // The phone that scanned is through; a code attempt still open is moot.
    pairAttempt?.cancel()
    pairAttempt = null
    pairing = { stage: 'confirm', name, code, until }
    changed()
  },
  onPaired: (result) => finishPairing(result),
  onFailed: (message) => {
    pairing = { stage: 'failed', name: pairing?.name ?? 'Phone', message }
    changed()
    usage.track({ event: 'pairing_failed', reason: pairFailReason(message) })
  },
})

/** Phones found on the Wi-Fi, Tailscale and the cable, and the ones on the relay account, paired ones flagged. */
function candidatesNow(
  pairedIds = new Set(phones.map((p) => p.id)),
  pairedTail = new Set(phones.map((p) => p.tailscaleName).filter((n): n is string => !!n)),
): Candidate[] {
  const found = discovery.candidates(pairedIds, pairedTail)
  return relayAuth?.access() && relayAccount ? withAccountPhones(found, relayAccount.devices, pairedIds) : found
}

/** A pairing is under way: one dialing, a code showing, or a closed Pair a computer page waited for. */
function pairingBusy(): boolean {
  if (pairAttempt) return true
  if (!pairing || pairing.stage === 'done') return false
  return pairing.stage !== 'failed' || pairing.waiting === true
}

/**
 * A phone on the relay account asks to pair: someone tapped this computer on
 * its Computers page. Unless a pairing is under way here, the pair's room
 * opens and the phone is called there; once both show the code, CalmOS comes
 * forward and asks. A failure before the code says nothing here: the phone
 * says it.
 */
function phoneAsksToPair(from: string) {
  const device = relayAccount?.device(from)
  if (!local || device?.role !== 'phone' || pairingBusy()) return
  const attempt = new PairingAttempt(local, { name: device.name || 'Phone', host: RELAY_HOST, port: PHONE_PORT, relayKey: from })
  pairAttempt = attempt
  usage.track({ event: 'pairing_started' })
  // This attempt's own prompt: an earlier phone's failed one still on screen does not count.
  let shown: string | null = null
  attempt
    .run((ask) => {
      if (pairAttempt !== attempt) return
      shown = ask.phoneName
      pairing = { stage: ask.here ? 'confirm' : 'code', name: ask.phoneName, code: ask.code, until: ask.until, asked: true }
      changed()
      askForPairing(ask.phoneName)
    })
    .then(
      (result) => {
        if (pairAttempt === attempt) finishPairing(result)
      },
      (error: unknown) => {
        if (pairAttempt !== attempt || shown === null) return
        const message = error instanceof Error ? error.message : 'Pairing failed'
        pairing = message === 'Cancelled' ? null : { stage: 'failed', name: shown, message, asked: true }
        changed()
        usage.track({ event: 'pairing_failed', reason: pairFailReason(message) })
      },
    )
    .finally(() => {
      if (pairAttempt === attempt) pairAttempt = null
    })
}

/** Brings CalmOS forward to ask about a pairing the phone started, with a notification in case it cannot take the focus. */
function askForPairing(phoneName: string) {
  const win = mainWindow
  if (win && !win.isDestroyed() && win.isVisible() && !win.isMinimized() && win.isFocused()) return
  showMain()
  showNotice(`${phoneName} wants to pair`, 'Check the code in CalmOS, then pair.', () => showMain())
}

/** How often a phone whose Pair a computer page is closed is dialed again, and for how long. */
const NOT_OPEN_RETRY_MS = 3000
const NOT_OPEN_GIVE_UP_MS = 5 * 60_000
let notOpenRetry: ReturnType<typeof setTimeout> | undefined

/**
 * Pairs a found phone, or a typed address as `addr:host[:port]`. When the
 * phone's Pair a computer page is closed, the failure says so and the same
 * phone is dialed again quietly ([since] the first try) until the page opens
 * and the code shows, someone cancels, or a few minutes pass.
 */
async function pairWith(candidateKey: string, since?: number): Promise<boolean> {
  clearTimeout(notOpenRetry)
  const quiet = since !== undefined
  if (!local) return false
  const typed = candidateKey.startsWith(ADDRESS_KEY) ? addressTarget(candidateKey.slice(ADDRESS_KEY.length)) : null
  const candidate = typed ? { name: typed.host, host: typed.host, port: typed.port } : candidatesNow().find((c) => c.key === candidateKey)
  if (!candidate) {
    if (quiet && pairing?.stage === 'failed' && pairing.waiting) {
      pairing = { ...pairing, waiting: undefined }
      changed()
    }
    return false
  }
  pairAttempt?.cancel()
  const attempt = new PairingAttempt(local, {
    name: candidate.name,
    host: candidate.host,
    port: candidate.port,
    // A typed Tailscale address counts too: its name is looked up on the tailnet.
    tailscaleName: ('tailscaleName' in candidate ? candidate.tailscaleName : undefined) ?? tailnetNameOf(candidate.host, discovery.tailnetPhones()),
    fallbackHost: 'tailscaleHost' in candidate ? candidate.tailscaleHost : undefined,
    // A phone on the relay account pairs over the relay, wherever it is: it asks there, with no page to open first.
    // A quiet try waits for that page after the relay failed and the phone was dialed directly, so it dials directly again.
    relayKey: !quiet && 'relayKey' in candidate && relayAuth?.access() ? candidate.relayKey : undefined,
  })
  pairAttempt = attempt
  if (!quiet) {
    pairing = { stage: 'connecting', name: candidate.name }
    changed()
    usage.track({ event: 'pairing_started' })
  }
  try {
    const result = await attempt.run(({ code, phoneName, until, here }) => {
      // Asked here over the relay: the phone asked to pair at the same moment, so the person confirms on this computer.
      pairing = here ? { stage: 'confirm', name: phoneName, code, until, asked: true } : { stage: 'code', name: phoneName, code, until }
      changed()
    })
    finishPairing(result)
  } catch (error) {
    if (pairAttempt !== attempt) return true
    const message = error instanceof Error ? error.message : 'Pairing failed'
    const started = since ?? Date.now()
    const waiting = message === PAIRING_NOT_OPEN && Date.now() - started < NOT_OPEN_GIVE_UP_MS
    // Still closed on a quiet try: the failure already says so.
    const same = quiet && waiting && pairing?.stage === 'failed' && pairing.waiting === true
    if (!same) {
      pairing = message === 'Cancelled' ? null : { stage: 'failed', name: candidate.name, message, retry: candidateKey, waiting: waiting || undefined }
      changed()
      if (!quiet) usage.track({ event: 'pairing_failed', reason: pairFailReason(message) })
    }
    if (waiting) {
      notOpenRetry = setTimeout(() => {
        if (pairing?.stage === 'failed' && pairing.waiting && pairing.retry === candidateKey) void pairWith(candidateKey, started)
      }, NOT_OPEN_RETRY_MS)
    }
  } finally {
    if (pairAttempt === attempt) pairAttempt = null
  }
  return true
}

// ---- actions -------------------------------------------------------------

/** Requests that are one thing done by the person, as usage features. */
const REQUEST_FEATURES: Partial<Record<RequestType, UsageFeature>> = {
  'assistant.ask': 'assistant_ask',
  'chats.send': 'chat_send',
  'screen.start': 'screen_mirror',
  'notif.reply': 'notif_reply',
  'notif.action': 'notif_action',
  'sms.send': 'sms_send',
  'mms.send': 'sms_send',
  'call.dial': 'call_dial',
  'call.answer': 'call_answer',
  'call.decline': 'call_decline',
  'photos.get': 'photo_get',
  'files.get': 'file_get',
  'app.open': 'app_open',
  'find.ring': 'find_phone',
}

/** The window an action came from, as a usage source. */
function sourceOf(event: IpcMainInvokeEvent): UsageSource {
  const win = sendFromWindow(event)
  if (!win) return 'main'
  if (win === barWindow) return 'bar'
  if (win === callWindow) return 'call'
  if (win === mirrorWindow) return 'mirror'
  if (camera.owns(win)) return 'camera'
  return win === mainWindow ? 'main' : 'banner'
}

/** Pairing errors are our own sentences (link.ts); this turns them into a reason id. */
function pairFailReason(message: string): PairFailReason {
  if (message === 'Cancelled') return 'cancelled'
  if (message === PAIRING_NOT_OPEN) return 'not_open'
  if (message.includes('cancelled on the phone')) return 'declined'
  if (message.includes('timed out')) return 'timeout'
  if (message.includes('closed the connection')) return 'closed'
  if (message.includes('reach') || /ECONN|EHOST|ENET|ETIMEDOUT|timed out/.test(message)) return 'unreachable'
  return 'other'
}

/** How long a drag waits for a photo or file that is still coming from the phone. */
const DRAG_WAIT_MS = 1500

const requestTimeout = (t: string) =>
  t === 'assistant.ask' || t === 'chats.send' || t === 'mms.send' || t === 'files.delete' || t === 'files.trashEmpty' || t === 'files.usage' ? 120_000 : t === 'files.move' || t === 'files.restore' ? 600_000 : t === 'screen.start' ? 90_000 : t === 'files.list' ? 60_000 : 20_000

/** The item fetched to disk from the focused phone, or null when it is away or the fetch failed. */
async function fetchItem(item: PhoneItem, options?: Parameters<ItemCache['fetch']>[2]): Promise<string | null> {
  const cached = items.get(item)
  if (cached) return cached
  const link = focused()
  return link?.peer ? items.fetch(link.peer, item, { ...options, phone: link.phone.id }) : null
}

/** Why something from the phone did not come, for the pill. */
const whyNot = () => (focused()?.peer ? 'The phone could not send it' : 'The phone is away')

/** Every item on disk, one after the other, with [run] following along. Null when one did not come or it was stopped. */
async function gather(run: WorkRun, list: PhoneItem[]): Promise<string[] | null> {
  // Phone files say their size; photos only once they start, so there each counts the same.
  const sized = list.every((item) => item.kind === 'file')
  const files: string[] = []
  if (sized) list.forEach((item, i) => run.part(i, 0, item.kind === 'file' ? item.size : 0))
  for (const [i, item] of list.entries()) {
    const progress = (done: number, size: number) => (sized ? run.part(i, done, size) : run.progress((i + done / Math.max(1, size)) / list.length))
    const file = await fetchItem(item, { progress, signal: run.signal })
    if (!file) {
      run.end({ ok: false, reason: whyNot() })
      return null
    }
    // A folder said its size only as it came.
    if (item.kind === 'file' && !item.dir) run.part(i, item.size, item.size)
    else if (!sized) run.progress((i + 1) / list.length)
    files.push(file)
  }
  return run.signal.aborted ? null : files
}

/** 0 for one that is gone or can't be read. */
function sizeOf(path: string): number {
  try {
    return statSync(path).size
  } catch {
    return 0
  }
}

/** What is at [path] on this computer, called [name]; null for nothing. */
function namedAt(path: string, name = basename(path)): Named | null {
  try {
    const stat = statSync(path)
    return { name, dir: stat.isDirectory(), size: stat.isDirectory() ? 0 : stat.size, modified: stat.mtimeMs }
  } catch {
    return null
  }
}

const toTrash = (path: string) => shell.trashItem(path)

/** Follows what replaces something, for the pill: [note] is there once one could not. */
function replacing(paths: string[] = []): Replacing & { note: () => string | undefined } {
  const kept: string[] = []
  return {
    paths: new Set(paths),
    kept: (name) => void kept.push(name),
    note: () => (kept.length ? (kept.length === 1 ? 'next to the old one, which could not be replaced' : `${kept.length} are next to the old ones, which could not be replaced`) : undefined),
  }
}

const namesOf = (list: { name: string }[]) => list.map((item) => item.name)

async function serveItem(request: Request): Promise<Response> {
  const item = itemFromUrl(request.url)
  if (!item) return new Response('Not there', { status: 404 })
  const video = item.kind === 'video' || (item.kind === 'file' && previewOf(item.name) === 'video')
  // An older phone sends a file only whole, so its video plays once all of it is here.
  if (video && (item.kind === 'video' || sendsParts() || (await fetchItem(item)))) return serveParts(item, request.headers.get('range'))
  const file = video ? null : await fetchItem(item)
  if (!file) return new Response('Not there', { status: 404 })
  return net.fetch(pathToFileURL(file).toString())
}

/** Whether the phone in focus sends parts of its files, so its videos play straight off it, as those in Photos do. */
const sendsParts = () => !!focused()?.peer?.remoteFeatures.has('filesRange')

/** Asks [phoneId] for parts of [item], over whatever route it is on by then. */
const partsOf =
  (item: PhoneItem, phoneId: string): AskPart =>
  async (offset, length) => {
    const peer = links.get(phoneId)?.peer
    if (!peer) throw new Error('The phone is away')
    const part = (await (item.kind === 'file'
      ? peer.request('files.get', { path: item.path, offset, length }, { timeoutMs: 20_000 })
      : peer.request('photos.get', { photoId: item.id, offset, length }, { timeoutMs: 20_000 }))) as unknown as MediaPart
    let taken = false
    return {
      ...part,
      take(sink) {
        taken = true
        peer.acceptStream(part.stream, { data: (chunk) => sink.data(new Uint8Array(chunk)), end: (ok) => sink.end(ok) })
      },
      cancel: () => (taken ? peer.cancelIncoming(part.stream) : peer.send({ t: 'stream.cancel', stream: part.stream })),
    }
  }

/** One range of a video: from the cache once it is all here, else straight from the phone. */
async function serveParts(item: PhoneItem, header: string | null): Promise<Response> {
  const range = parseRange(header)
  if (!range) return new Response(null, { status: 416 })
  const pastEnd = (size: number) => new Response(null, { status: 416, headers: { 'content-range': `bytes */${size}` } })
  const cached = items.get(item)
  if (cached) {
    const size = statSync(cached).size
    if (range.first >= size) return pastEnd(size)
    const last = Math.min(range.last ?? size - 1, size - 1)
    const body = Readable.toWeb(createReadStream(cached, { start: range.first, end: last })) as ReadableStream<Uint8Array>
    return new Response(body, { status: 206, headers: partialHeaders(range.first, last, size, mimeOf(cached)) })
  }
  const phoneId = focused()?.phone.id
  if (!phoneId) return new Response(null, { status: 404 })
  // The hover prefetch would only take bandwidth from the player now.
  items.stopAhead(item)
  const file = streamed.get(`${phoneId}:${itemKey(item)}`, () => partsOf(item, phoneId))
  try {
    const part = await file.read(range.first, range.last)
    if (!part) return pastEnd(file.size)
    return new Response(part.body, { status: 206, headers: partialHeaders(range.first, part.last, file.size, file.mime || mimeOf(item.name)) })
  } catch {
    return new Response(null, { status: 404 })
  }
}

const appIcons = new Map<string, string | null>()
/** An app's icon for the Open with menu, macOS only. */
async function appIconUrl(appPath: string): Promise<string | null> {
  if (process.platform !== 'darwin') return null
  if (!appIcons.has(appPath)) {
    // getFileIcon gives the generic bundle icon here; the Quick Look thumbnail of an .app is its own icon.
    const icon = await nativeImage.createThumbnailFromPath(appPath, { width: 36, height: 36 }).catch(() => null)
    appIcons.set(appPath, icon && !icon.isEmpty() ? icon.toDataURL() : null)
  }
  return appIcons.get(appPath) ?? null
}

const escapeXml = (text: string) => text.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')

/** A native clipboard format written as is. */
const rawFormat = (name: string) => `electron application/osclipboard;format="${name}"`

/** Files on the clipboard the way Finder and Linux file managers paste them. */
async function copyFiles(files: string[]): Promise<boolean> {
  if (process.platform === 'darwin') {
    const list = files.map((f) => `<string>${escapeXml(f)}</string>`).join('')
    const plist = `<?xml version="1.0" encoding="UTF-8"?><!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd"><plist version="1.0"><array>${list}</array></plist>`
    await clipboard.write([new ClipboardItem({ [rawFormat('NSFilenamesPboardType')]: new Blob([plist]) })])
    return true
  }
  if (process.platform === 'linux') {
    const urls = files.map((f) => pathToFileURL(f).toString())
    await clipboard.write([
      new ClipboardItem({
        [rawFormat('text/uri-list')]: new Blob([urls.join('\r\n')]),
        [rawFormat('x-special/gnome-copied-files')]: new Blob([`copy\n${urls.join('\n')}`]),
      }),
    ])
    return true
  }
  return false
}

/** Files another app put on the clipboard (Copy in Finder), as paths. */
async function clipboardFiles(): Promise<string[]> {
  const text = async (format: string) => {
    for (const item of await clipboard.read()) {
      const type = item.types.find((t) => t === rawFormat(format) || t === format)
      const blob = type ? await item.getType(type).catch(() => null) : null
      if (blob instanceof Blob) return blob.text()
    }
    return ''
  }
  try {
    const found = process.platform === 'darwin' ? pathsInPlist(await text('NSFilenamesPboardType')) : pathsInUriList(await text('text/uri-list'))
    return found.filter((path) => existsSync(path))
  } catch {
    return []
  }
}

const mirrorFrame = new MirrorFrame({
  push,
  notice: (title, body, onClick, openLabel) => showNotice(title, body, onClick, 'answer', openLabel),
  quitting: () => quitting,
  soundChoice: (on) => mirrorChanged({ t: 'soundChoice', on }),
  // Settings > Phone screen shows the same choices.
  prefsChanged: (prefs) => push({ type: 'mirrorPrefs', prefs }),
})
const mirrorSound = new MirrorSound(push)
/** Whether the share's link is watched as live: not while its picture is paused (shared/mirrorpause.ts). */
const mirrorLive = new MirrorLiveWatch<Peer>()
const mirrorResume = new MirrorResume(() => push({ type: 'videoStop' }, mirrorWindow))
const mirrorRecording = new MirrorRecording((title, body, onClick, openLabel) => showNotice(title, body, onClick, 'answer', openLabel))

const camera = new PhoneCamera({
  peer: () => focused()?.peer ?? null,
  transfers,
  notice: (title, body, onClick, openLabel) => showNotice(title, body, onClick, 'answer', openLabel),
  copyFiles,
  used,
})

function sendFromWindow(event: IpcMainInvokeEvent) {
  return BrowserWindow.fromWebContents(event.sender)
}

/** Settings lives in the main window: only it changes the save folder or the phone screen's choices from outside that window. */
const fromMain = (event: IpcMainInvokeEvent) => {
  const win = sendFromWindow(event)
  return win !== null && win === mainWindow
}

const fromMirror = (event: IpcMainInvokeEvent) => {
  const win = sendFromWindow(event)
  return win !== null && win === mirrorWindow
}

/** One request from a window; its deltas and steps go back to that window under [tag]. */
async function requestFor<K extends RequestType>(
  event: IpcMainInvokeEvent,
  t: K,
  params: RequestParams<K>,
  tag?: string,
): Promise<RequestOutcome<K>> {
  if (t.startsWith('control.') || t.startsWith('launcher.') || t === 'screen.set' || t === 'screen.key' || t === 'screen.audio.set') return controlRequest(event, t, params)
  const link = focused()
  let peer = link?.peer
  if (!link || !peer) return { ok: false, code: 'failed', msg: 'Phone is not connected' }
  const feature = REQUEST_FEATURES[t]
  if (feature) used(feature, sourceOf(event))
  // A share holds its session where it is: one over Tailscale with the phone on this Wi-Fi moves there first, briefly.
  if (t === 'screen.start') {
    await link.preferLan(localAddresses())
    peer = link.peer
    if (!peer) return { ok: false, code: 'failed', msg: 'Phone is not connected' }
  }
  // Until the phone answers, the person may be looking at Android's share prompt: no route change ends it.
  if (t === 'screen.start') {
    screenAsking.add(peer)
    earlyBars.wait(peer)
    mirrorLive.asking(peer)
  }
  if (t === 'screen.start') params = relayStart(params as RequestParams<'screen.start'>, link.relayed) as RequestParams<K>
  try {
    const reply = await peer.request(t, params, {
      timeoutMs: requestTimeout(t),
      onProgress: tag ? (message) => pushProgress(message, tag, sendFromWindow(event)) : undefined,
    })
    const { t: _t, re: _re, ...data } = reply
    // Unpaired while it was asked: the window gets its answer, and nothing of the phone comes back to the disk.
    const paired = links.get(link.phone.id) === link
    if (paired) {
      diskCache.keepAnswer(link.phone.id, t, params, data)
      barMirror.answer(link.phone.id, t, params, data)
    }
    if (t === 'screen.start' && typeof data.stream === 'number') {
      // Live first: a stream that already ended replays its end in takeMirrorStream and leaves Home stopped.
      mirrorChanged({ t: 'live', control: data.control === true, phoneId: link.phone.id })
      takeMirrorStream(link, peer, data.stream, sendFromWindow(event))
    }
    if (t === 'sync.upsert' || t === 'sync.delete') void refreshSync(link, (params as { kind: SyncKind }).kind)
    if (paired && t === 'sync.list' && Array.isArray(data.items)) {
      const kind = (params as { kind: SyncKind }).kind
      syncCache[link.phone.id] = { ...syncCache[link.phone.id], [kind]: { items: data.items as SyncItem[], at: Date.now() } }
      syncCacheFile.later()
      changed()
    }
    return { ok: true, data: data as never }
  } catch (error) {
    const code = error instanceof PeerError ? error.code : 'failed'
    usage.track({ event: 'error', kind: 'request_failed', code, request: t })
    if (error instanceof PeerError) return { ok: false, code: error.code, msg: error.message }
    return { ok: false, code: 'failed', msg: 'Something went wrong' }
  } finally {
    // After mirrorStream is set, so the session never looks free between the two.
    if (t === 'screen.start') {
      screenAsking.delete(peer)
      earlyBars.done(peer)
    }
  }
}

/** A share over a relayed Tailscale path starts at a lower bit rate under the same ceiling (newer phones; older ones ignore it). */
function relayStart(params: RequestParams<'screen.start'>, relayed: boolean): RequestParams<'screen.start'> {
  const start = startBitrate(params?.bitrate, relayed)
  return start === null ? params : { ...params, startBitrate: start }
}

/**
 * Takes the phone screen's video on [peer] for [win], and watches that link
 * closely while it runs, so a drop is noticed within seconds.
 */
function takeMirrorStream(link: PhoneLink, peer: Peer, stream: number, win: BrowserWindow | null) {
  mirrorStream = stream
  mirrorPeer = peer
  mirrorLive.started()
  peer.live = mirrorLive.live(peer)
  // A status bar that came with the reply, or before it, shows now.
  const early = earlyBars.take(peer)
  if (early && mirrorWindow) push({ type: 'statusBar', state: early }, mirrorWindow)
  peer.acceptStream(
    stream,
    {
      data: (chunk) => push({ type: 'video', chunk: new Uint8Array(chunk) }, win),
      end: () => {
        peer.live = false
        // A dropped link whose share the phone holds says so itself (mirrorDropped), not as the end.
        if (peer.closed && peer === mirrorPeer && mirrorWindow === win && canResume(link.live.features)) return
        push({ type: 'videoStop' }, win)
        if (win === mirrorWindow) mirrorChanged({ t: 'stopped' })
      },
    },
    { ackEvery: LIVE_ACK_EVERY },
  )
}

/** The share's link is watched as live while its picture runs, and as any other link while it is paused. */
function watchMirrorLive() {
  if (mirrorPeer && mirrorStream !== null) mirrorPeer.live = mirrorLive.live(mirrorPeer)
}

/** The session carrying the phone's screen closed: the share waits to be taken back, when the phone can, or is over. */
function mirrorDropped(link: PhoneLink) {
  const stream = mirrorStream
  mirrorSound.drop()
  mirrorStream = null
  mirrorPeer = null
  const win = mirrorWindow
  if (stream === null || !win || win.isDestroyed()) return
  if (mirrorResume.dropped(link.phone.id, stream, link.live.features)) push({ type: 'mirrorReconnecting' }, win)
  // A delay held from the dropped share must not show once it is taken back.
  delayGate.clear()
  mirrorChanged({ t: 'stopped' })
}

/** A phone said hello: a share of its screen whose connection dropped a moment ago is taken back on the new session. */
async function resumeMirror(link: PhoneLink) {
  const peer = link.peer
  const stream = peer ? mirrorResume.take(link.phone.id, link.live.features) : null
  if (!peer || stream === null) return
  const win = mirrorWindow
  earlyBars.wait(peer)
  mirrorLive.asking(peer)
  try {
    const { t: _t, re: _re, ...data } = await peer.request('screen.resume', { stream }, { timeoutMs: 10_000 })
    if (typeof data.stream !== 'number') throw new PeerError('failed', 'No stream')
    if (!win || win.isDestroyed() || win !== mirrorWindow || !mirrorResume.waiting) {
      // The window closed, or gave up, meanwhile: the share ends on the phone too.
      peer.send({ t: 'screen.stop' })
      return
    }
    mirrorResume.cancel()
    // Live first, as in screen.start: an end replayed by takeMirrorStream then leaves Home stopped.
    mirrorChanged({ t: 'live', control: data.control === true, phoneId: link.phone.id })
    takeMirrorStream(link, peer, data.stream, win)
    push({ type: 'mirrorResumed', started: data as unknown as ScreenStarted }, win)
  } catch {
    // The new session dropped too: the next hello asks again while time is left. Otherwise the share is over.
    if (peer.closed && mirrorResume.waiting) return mirrorResume.retry()
    if (!mirrorResume.waiting) return
    mirrorResume.cancel()
    push({ type: 'videoStop' }, win)
  } finally {
    earlyBars.done(peer)
  }
}

/**
 * Input for the phone, the home screen pages it opens (launcher.*), and
 * changes to its share (screen.set), only from the mirror window and only to
 * the phone whose screen it shows, never to whichever phone was seen last.
 */
async function controlRequest<K extends RequestType>(event: IpcMainInvokeEvent, t: K, params: RequestParams<K>): Promise<RequestOutcome<K>> {
  const peer = mirrorPeer
  const win = sendFromWindow(event)
  if (!peer || !win || win !== mirrorWindow) return { ok: false, code: 'denied', msg: "Show the phone's screen here first" }
  if (t === 'control.stop') mirrorChanged({ t: 'control', on: false })
  const feature = REQUEST_FEATURES[t]
  if (feature) used(feature, sourceOf(event))
  try {
    const reply = await peer.request(t, params, { timeoutMs: requestTimeout(t) })
    const { t: _t, re: _re, ...data } = reply
    if (t === 'control.resume' && peer === mirrorPeer) mirrorChanged({ t: 'control', on: data.control === true })
    if (t === 'screen.set' && peer === mirrorPeer) {
      mirrorLive.setReply(data)
      watchMirrorLive()
    }
    return { ok: true, data: data as never }
  } catch (error) {
    const code = error instanceof PeerError ? error.code : 'failed'
    usage.track({ event: 'error', kind: 'request_failed', code, request: t })
    if (error instanceof PeerError) return { ok: false, code: error.code, msg: error.message }
    return { ok: false, code: 'failed', msg: 'Something went wrong' }
  }
}

function pushProgress(message: Wire, tag: string, win: BrowserWindow | null) {
  if (message.t === 'assistant.delta' && typeof message.text === 'string') {
    push({ type: 'delta', tag, text: message.text, bubble: message.bubble === true || undefined }, win)
  } else if (message.t === 'chats.step' && typeof message.stepId === 'string') {
    const { t: _t, re: _re, stepId, ...step } = message
    push({ type: 'step', tag, stepId, step: step as unknown as ChatStep }, win)
  }
}

/** The phone screen in front: opened (the phone asks to share), or brought back if it is already there. */
function showMirror() {
  if (process.platform === 'darwin') app.focus({ steal: true })
  if (mirrorWindow && !mirrorWindow.isDestroyed()) mirrorDo('front')
  else openMirrorWindow()
}

/** macOS: the files selected in Finder, through AppleScript; empty when none, or when the person did not allow it. */
function finderSelection(): Promise<string[]> {
  if (process.platform !== 'darwin') return Promise.resolve([])
  const script = [
    'tell application "Finder" to set picked to selection as alias list',
    'set out to ""',
    'repeat with f in picked',
    'set out to out & POSIX path of f & linefeed',
    'end repeat',
    'return out',
  ]
  return new Promise((resolve) => {
    execFile('osascript', script.flatMap((line) => ['-e', line]), { timeout: 5000 }, (error, stdout) => {
      resolve(error ? [] : String(stdout).split('\n').map((l) => l.trim()).filter(Boolean))
    })
  })
}

/** What the bar's actions run on (main/barrun.ts): the tray's and shortcuts' own helpers. */
function barDeps(event: IpcMainInvokeEvent): BarRunDeps {
  return {
    phone: () => {
      const link = focused()
      return link ? { id: link.phone.id, name: link.phone.name, connected: !!link.peer, features: link.live.features, notifications: link.live.notifications } : null
    },
    request: (t, params) => requestFor(event, t, params),
    async direct(t, params) {
      const peer = focused()?.peer
      if (!peer) return { ok: false, code: 'failed', msg: 'Phone is not connected' }
      try {
        const { t: _t, re: _re, ...data } = await peer.request(t, params, { timeoutMs: requestTimeout(t) })
        return { ok: true, data: data as never }
      } catch (error) {
        return { ok: false, code: error instanceof PeerError ? error.code : 'failed', msg: error instanceof PeerError ? error.message : 'Something went wrong' }
      }
    },
    ringing: (on) => barMirror.setRinging(on),
    dndOn,
    toggleDnd,
    setRinger,
    cameraShot: (mode) => camera.shot(mode, 'bar'),
    showMirror,
    showMain: (view, then) => {
      if (process.platform === 'darwin') app.focus({ steal: true })
      showMain(view, then)
    },
    sendClipboard: () => sendClipboardToPhone('bar'),
    finderSelection,
    sendPaths: (paths) => {
      used('send_files', 'bar')
      queueSendPaths(paths)
    },
    copyCode: () => copyLastCode('bar'),
    async savePhoto(photo) {
      const item: PhoneItem = { kind: 'photo', id: photo.id, name: photo.name }
      const file = await fetchItem(item)
      if (!file) return false
      used('photo_get', 'bar')
      const saved = await transfers.saveCopy(file, file.split(/[\\/]/).pop() ?? photo.name)
      const image = nativeImage.createFromPath(file)
      if (!image.isEmpty()) await clipboard.write([new ClipboardItem({ 'image/png': new Blob([new Uint8Array(image.toPNG())], { type: 'image/png' }) })])
      showSaved('Photo saved and copied', `In ${saveFolderNow().label}`, saved)
      return true
    },
    readClipboard: async () => clipboard.readText(),
    sendLink: (url) => {
      used('send_text', 'bar')
      sendTextTo(focused()?.peer ?? null, url)
    },
    copy: (text) => writeClipboard(text),
    async openNotif(phoneId, key) {
      const link = links.get(phoneId)
      if (!link) return false
      used('notif_open_phone', 'bar')
      return openNotif(link, key, 'phone', (view) => showMain(view))
    },
    used: (what) => used(what, 'bar'),
    dialed: (number, name) => {
      const id = focused()?.phone.id
      if (id) rememberCall(id, { number, name })
    },
    async downloadPhoneFile(entry) {
      const peer = focused()?.peer
      if (!peer) return null
      used('file_get', 'bar')
      return downloadEntry(peer, entry, transfers)
    },
    async openFile(path, reveal) {
      // Only kinds that cannot run code open straight away; the rest, and folders, show in their folder.
      if (reveal || !safeToOpen(path) || (await shell.openPath(path)) !== '') shell.showItemInFolder(path)
    },
  }
}

const actions = (event: IpcMainInvokeEvent): Actions => ({
  request: (t, params, tag) => requestFor(event, t, params, tag),
  async dial(number, name) {
    const outcome = await requestFor(event, 'call.dial', { number })
    const id = focused()?.phone.id
    if (outcome.ok && id) rememberCall(id, { number, name })
    return outcome
  },
  async event(t, fields) {
    const link = focused()
    link?.peer?.send({ t, ...fields })
    if (t === 'notif.dismiss' && link) {
      link.live.notifications = link.live.notifications.filter((n) => n.key !== fields.key)
      closeShown(fields.key)
      changed()
    }
  },
  async replySend(raw) {
    const send = cleanHeldSend(raw)
    if (!send) return { ok: false, code: 'failed', msg: 'Something went wrong' }
    const link = focused()
    if (!link) return { ok: false, code: 'failed', msg: NOT_CONNECTED }
    const outcome = await requestFor(event, send.t, send.params)
    if (outcome.ok) return { ok: true, held: false }
    if (!neverSent(outcome.code, outcome.msg)) return outcome
    hold(link, send)
    return { ok: true, held: true }
  },
  async heldDrop(id) {
    const dropped = outbox.drop(String(id))
    if (dropped) changed()
    return dropped
  },
  async tryNow() {
    for (const link of links.values()) link.kick()
    changed()
  },
  async relaySignIn() {
    await relayAuth?.signIn()
  },
  async relayCancel() {
    relayAuth?.cancel()
  },
  async relaySignOut() {
    relayAuth?.signOut()
  },
  async pair(candidateKey) {
    return pairWith(candidateKey)
  },
  async pairCancel() {
    clearTimeout(notOpenRetry)
    pairAttempt?.cancel()
    pairAttempt = null
    qrPairing.cancel()
    pairing = null
    changed()
  },
  async qrStart() {
    return qrPairing.start()
  },
  async qrStop() {
    qrPairing.stop()
  },
  async qrConfirm() {
    if (pairing?.stage !== 'confirm') return
    // The phone that asked over the relay, or the one that scanned the QR code.
    if (!pairAttempt?.approve() && !qrPairing.confirm()) return
    pairing = { stage: 'connecting', name: pairing.name, asked: pairing.asked }
    changed()
  },
  async unpair(phoneId) {
    removePhone(phoneId)
  },
  async refreshCandidates() {
    await discovery.refresh('pairing')
    changed()
  },
  async setSettings(raw) {
    // Shortcuts change only through setShortcut, which checks them first.
    // Muted apps change only through muteBanners.
    // The save folder changes only through chooseSaveFolder, so a page can never point saved files somewhere it picked.
    const { shortcut: _shortcut, shortcuts: _shortcuts, bannerMuted: _muted, saveFolder: _folder, ...patch } = cleanSettingsPatch(raw, defaultSettings())
    const before = settings
    settings = { ...settings, ...patch }
    settingsStore.save(settings)
    if (patch.startAtLogin !== undefined) setStartAtLogin(settings.startAtLogin)
    if (patch.clipboardSync !== undefined && patch.clipboardSync !== before.clipboardSync) {
      for (const link of links.values()) link.sayHello()
    }
    if (patch.extensionToken) deep.dropExtensionClients()
    if (patch.hideDockInBackground !== undefined && process.platform === 'darwin') {
      if (patch.hideDockInBackground) dockToBackground()
      else void app.dock?.show()
    }
    if (patch.look !== undefined && patch.look !== before.look && process.platform === 'darwin') lookChanged()
    if (patch.sendToMenus !== undefined && patch.sendToMenus !== before.sendToMenus) setSendMenus(settings.sendToMenus)
    if (patch.barContacts !== undefined && patch.barContacts !== (before.barContacts !== false)) {
      if (patch.barContacts) for (const link of links.values()) void refreshContacts(link)
      else {
        barMirror.dropContacts()
        void diskCache.dropKind('contacts.list', phones.map((p) => p.id))
      }
    }
    history.settingsChanged(patch)
    if (patch.notifHistory !== undefined && patch.notifHistory !== before.notifHistory) {
      for (const link of links.values()) if (link.live.features.includes('notifHistory')) takeNotifLog(link)
    }
    deep.settingsChanged()
    nearby.poke()
    if (patch.agentsOn !== undefined && patch.agentsOn !== before.agentsOn) applyAgentServer()
    // Turned on with the phone already connected: it plays now, not only from the next connect.
    if (patch.headsetAuto === true && !before.headsetAuto && !phoneHeadset.active) {
      const link = [focused(), ...links.values()].find((l) => !!l && phoneHeadset.canStart(l))
      if (link) autoStartHeadset(link, true)
    }
    changed()
  },
  async agentAdd(name, app) {
    if (!fromMain(event)) return null
    const { agent, token } = makeAgent(name, Date.now(), isAgentAppId(app) ? app : undefined)
    settings = { ...settings, agents: [...settings.agents, agent] }
    settingsStore.save(settings)
    changed()
    return { id: agent.id, name: agent.name, token }
  },
  async agentRemove(id, fromApp) {
    if (!fromMain(event) || typeof id !== 'string') return
    const agent = settings.agents.find((a) => a.id === id)
    if (!agent) return
    settings = { ...settings, agents: settings.agents.filter((a) => a.id !== id) }
    settingsStore.save(settings)
    void agentServer.forget(id)
    changed()
    // Only the settings CalmOS itself wrote, and only when no other key of ours is in them now.
    if (fromApp === true && agent.app && agent.installed && !settings.agents.some((a) => a.app === agent.app && a.installed)) {
      await uninstallAgentApp(agent.app, realDeps())
    }
  },
  async agentApps() {
    if (!fromMain(event)) return []
    return listAgentApps()
  },
  async agentInstall(app, token) {
    if (!fromMain(event) || !isAgentAppId(app) || typeof token !== 'string') return { ok: false, message: 'Install works only from Settings' }
    // Only a key CalmOS made goes into an agent's settings.
    const agent = agentForToken(settings.agents, token)
    if (!agent) return { ok: false, message: 'That key was removed. Make a new key, then install again.' }
    const outcome = await installAgentApp(app, token, mcpUrl(), realDeps())
    if (!outcome.ok) return outcome
    // The agent's settings now hold this key, so older keys made for it lead nowhere: they stop working.
    const replaced = settings.agents.filter((a) => a.id !== agent.id && a.app === app && a.installed)
    settings = {
      ...settings,
      agents: settings.agents.filter((a) => !replaced.includes(a)).map((a) => (a.id === agent.id ? { ...a, app, installed: true as const } : a)),
    }
    settingsStore.save(settings)
    for (const old of replaced) void agentServer.forget(old.id)
    changed()
    return replaced.length > 0 ? { ok: true, message: `${outcome.message} Its old key no longer works.` } : outcome
  },
  async agentUninstall(app) {
    if (!fromMain(event) || !isAgentAppId(app)) return { ok: false, message: 'Remove works only from Settings' }
    const outcome = await uninstallAgentApp(app, realDeps())
    if (outcome.ok) {
      // Keys made for it are useless once it's gone from its settings: they stop working too.
      const gone = settings.agents.filter((a) => a.app === app && a.installed)
      if (gone.length > 0) {
        settings = { ...settings, agents: settings.agents.filter((a) => !gone.includes(a)) }
        settingsStore.save(settings)
        for (const old of gone) void agentServer.forget(old.id)
        changed()
      }
    }
    return outcome
  },
  async unlockSetup(password) {
    if (!fromMain(event)) return { ok: false, message: 'Set it up from Settings' }
    const outcome = await phoneUnlock.setup(password)
    changed()
    return outcome
  },
  async unlockForget() {
    if (!fromMain(event)) return
    await phoneUnlock.forget()
    changed()
  },
  async sudoInstall() {
    if (!fromMain(event)) return { ok: false, message: 'Set it up from Settings' }
    const outcome = await phoneUnlock.sudoInstall()
    changed()
    return outcome
  },
  async sudoUninstall() {
    if (!fromMain(event)) return { ok: false, message: 'Turn it off from Settings' }
    const outcome = await phoneUnlock.sudoUninstall()
    changed()
    return outcome
  },
  async authInstall() {
    if (!fromMain(event)) return { ok: false, message: 'Set it up from Settings' }
    const outcome = await phoneUnlock.authInstall()
    changed()
    return outcome
  },
  async authUninstall() {
    if (!fromMain(event)) return { ok: false, message: 'Turn it off from Settings' }
    const outcome = await phoneUnlock.authUninstall()
    changed()
    return outcome
  },
  async setShortcut(id, raw) {
    if (!isShortcutId(id) || typeof raw !== 'string') return { ok: false, reason: 'This shortcut does not work here' }
    const accelerator = raw.trim()
    const outcome = await shortcutRegistry.set(id, accelerator, ownShortcuts())
    if (!outcome.ok) return outcome
    settings = id === 'ask' ? { ...settings, shortcut: accelerator } : { ...settings, shortcuts: { ...settings.shortcuts, [id]: accelerator } }
    settingsStore.save(settings)
    used('shortcut_changed', sourceOf(event))
    changed()
    return outcome
  },
  async resetShortcut(id) {
    if (!isShortcutId(id)) return { ok: false, reason: 'This shortcut does not work here' }
    const accelerator = defaultShortcut(id, osName)
    const outcome = await shortcutRegistry.set(id, accelerator, ownShortcuts())
    if (!outcome.ok) return outcome
    if (id === 'ask') settings = { ...settings, shortcut: accelerator }
    else {
      // Back to never chosen, so it follows the default from now on.
      const { [id]: _chosen, ...rest } = settings.shortcuts
      settings = { ...settings, shortcuts: rest }
    }
    settingsStore.save(settings)
    used('shortcut_changed', sourceOf(event))
    changed()
    return outcome
  },
  async shortcutRecording(on) {
    shortcutRegistry.pause(on === true)
    changed()
  },
  async setBarShortcut(id, raw, rawRow) {
    if (typeof id !== 'string' || !keyable(id) || typeof raw !== 'string') return { ok: false, reason: 'This shortcut does not work here' }
    const accelerator = raw.trim()
    const before = barMirror.keys.find((k) => k.id === id)
    if (!accelerator) {
      await shortcutRegistry.set({ bar: id }, '', ownShortcuts())
      barMirror.setKeys(withoutBarKey(barMirror.keys, id))
      changed()
      return { ok: true }
    }
    const row = rawRow === undefined ? null : cleanBarKey({ ...(rawRow as object), id, accelerator }, cleanBarAction)
    const key = row ?? (before ? { ...before, accelerator } : null)
    if (!key) return { ok: false, reason: 'This row can’t have a shortcut' }
    const list = withBarKey(barMirror.keys, key)
    if (!list) return { ok: false, reason: `Up to ${MAX_BAR_KEYS} rows can have a shortcut` }
    const outcome = await shortcutRegistry.set({ bar: id }, accelerator, ownShortcuts())
    if (!outcome.ok) return outcome
    barMirror.setKeys(list)
    used('shortcut_changed', sourceOf(event))
    changed()
    return outcome
  },
  async sendFiles(paths) {
    const link = focused()
    const peer = link?.peer
    if (!peer || !paths.length) return
    used('send_files', sourceOf(event))
    const run = work.start('send', paths.map((path) => basename(path)), link.phone.name)
    const stop = new SignalStop(peer, run.signal)
    let sent = 0
    paths.forEach((path, i) => run.part(i, 0, sizeOf(path)))
    for (const [i, path] of paths.entries()) {
      if (stop.stopped) break
      if (await transfers.send(peer, path, stop, (done, size) => run.part(i, done, size)).catch(() => false)) sent++
    }
    run.end({ ok: sent === paths.length, failed: paths.length - sent, reason: 'Try again from Home' })
  },
  async mirrorDragShot(png) {
    if (!fromMirror(event)) return false
    return shotDrags.drag(event.sender, png, appIcon)
  },
  async mirrorSendFiles(paths) {
    if (!fromMirror(event)) return { sent: 0, failed: 0, skipped: 0, reason: 'Not from the phone screen window.' }
    // The phone whose screen shows; before or after a share, the one the window names.
    const peer = mirrorPeer ?? focused()?.peer
    const link = [...links.values()].find((l) => l.peer && l.peer === peer)
    used('send_files', sourceOf(event))
    const run = peer ? new DropRun(peer, changed) : undefined
    if (run) dropRuns.add(run)
    try {
      // An APK goes in as a test app when the phone has Dev Mode for this computer, as dev_install does it.
      const result = await sendDropped(peer, link?.live.features, paths, transfers, run, link ? { phone: agentPhone(link), features: () => link.live.features } : undefined)
      const notice = doneNotice(result, link?.live.name)
      if (notice) showNotice(notice.title, notice.body)
      return result
    } finally {
      if (run) {
        dropRuns.delete(run)
        changed()
      }
    }
  },
  async mirrorCancelDrop() {
    if (!fromMirror(event)) return
    for (const run of dropRuns) run.cancel()
  },
  async sendText(text) {
    used('send_text', sourceOf(event))
    return sendTextTo(focused()?.peer ?? null, text)
  },
  async openDownload(path) {
    shell.showItemInFolder(path)
  },
  async retryTransfer(id) {
    const peer = focused()?.peer
    if (!peer) return
    used('send_files', sourceOf(event))
    await transfers.retry(peer, id).catch(() => false)
  },
  async itemPrefetch(item) {
    return (await fetchItem(item, { ahead: true })) !== null
  },
  async itemDrag(list) {
    // The hover prefetch is usually done by now; the pointer is still down, so a short wait still drags.
    const wait = new Promise<null>((resolve) => setTimeout(() => resolve(null), DRAG_WAIT_MS))
    const found = await Promise.all(list.map((item) => items.get(item) ?? Promise.race([fetchItem(item, { ahead: true }), wait])))
    const files = found.filter((f): f is string => !!f)
    if (files.length < list.length) {
      // Too late for this drag: the pill says how far it is, and when to drag again.
      const run = work.start('drag', namesOf(list))
      void gather(run, list).then((all) => all && run.end({ ok: true }))
      return false
    }
    const icon = nativeImage.createFromPath(files[0]).resize({ width: 96 })
    event.sender.startDrag({ file: files[0], files, icon: icon.isEmpty() ? nativeImage.createFromPath(appIcon).resize({ width: 64 }) : icon })
    return true
  },
  async canDragOut() {
    return dragNative() !== null
  },
  async filesDragOut(entries, mark) {
    const drag = dragNative()
    const win = sendFromWindow(event)
    const peer = focused()?.peer
    if (!drag || !win || !peer || !entries.length) return null
    const shared = lanes()
    const drop = new DropWork(entries, {
      start: (names, to) => {
        used('file_get', sourceOf(event))
        return work.start('download', names, to)
      },
      save: (entry, target, run, part) => saveEntry(peer, entry, target, transfers, { lanes: shared, run, part, exact: true }),
      why: whyNot,
    })
    return new Promise((resolve) => {
      const began = drag.start(
        win.getNativeWindowHandle(),
        entries.map((e) => ({ name: segment(e.name), dir: e.dir })),
        webCustomData({ [mark]: String(entries.length) }),
        (index, path, token) => void drop.write(index, path).then((ok) => drag.done(token, ok)),
        (operation, inside) => resolve(dragEnd(operation, inside)),
      )
      if (!began) resolve(null)
    })
  },
  async itemSave(item, replace) {
    const peer = focused()?.peer
    const run = work.start('save', [item.name], saveFolderNow().label)
    // A video not fetched yet goes straight to the save folder, with its progress on Home.
    if (item.kind === 'video' && !items.get(item) && peer) {
      const offer = await peer.request('photos.get', { photoId: item.id }, { timeoutMs: 20_000 }).catch(() => null)
      const saved = offer ? await transfers.receive(peer, offer as unknown as FileOffer, run) : null
      run.end(saved ? { ok: true, path: saved } : { ok: false, reason: whyNot() })
      return saved !== null
    }
    const file = (await gather(run, [item]))?.[0]
    if (!file) return false
    try {
      run.end({ ok: true, path: await transfers.saveCopy(file, basename(file), replace ? toTrash : undefined) })
      return true
    } catch {
      run.end({ ok: false, reason: `Could not write to ${saveFolderNow().label}` })
      return false
    }
  },
  async itemCopyImage(item) {
    const run = work.start('copy', [item.name])
    const file = (await gather(run, [item]))?.[0]
    if (!file) return false
    const image = nativeImage.createFromPath(file)
    if (image.isEmpty()) {
      run.end({ ok: false, reason: 'This computer can’t read that picture' })
      return false
    }
    const ok = await clipboard.write([new ClipboardItem({ 'image/png': new Blob([new Uint8Array(image.toPNG())], { type: 'image/png' }) })]).then(
      () => true,
      () => false,
    )
    run.end({ ok })
    return ok
  },
  async itemOpen(item) {
    const run = work.start('open', [item.name])
    const file = (await gather(run, [item]))?.[0]
    if (!file) return false
    const ok = (await shell.openPath(file)) === ''
    run.end({ ok, reason: 'No app opened it' })
    return ok
  },
  async itemApps(item) {
    const apps = await appsFor(item.name, (item.kind === 'file' && item.mime) || mimeOf(item.name))
    return Promise.all(apps.map(async (a) => ({ ...a, icon: await appIconUrl(a.id) })))
  },
  async itemOpenWith(item, appId) {
    let chosen = appId
    if (!chosen && process.platform === 'darwin') {
      const win = sendFromWindow(event)
      const options = { defaultPath: '/Applications', buttonLabel: 'Open', filters: [{ name: 'Apps', extensions: ['app'] }] }
      const picked = win ? await dialog.showOpenDialog(win, options) : await dialog.showOpenDialog(options)
      chosen = picked.filePaths[0] ?? null
      if (!chosen) return true
    }
    const run = work.start('open', [item.name])
    const file = (await gather(run, [item]))?.[0]
    if (!file) return false
    const ok = chosen ? await openWith(file, chosen) : process.platform === 'win32' ? await windowsOpenAs(file) : false
    run.end({ ok, reason: 'That app did not open it' })
    return ok
  },
  async itemCopyFiles(list) {
    if (!list.length) return false
    const run = work.start('copy', namesOf(list))
    const files = await gather(run, list)
    if (!files) return false
    const ok = await copyFiles(files).catch(() => false)
    run.end({ ok })
    return ok
  },
  async itemsReady(list) {
    const run = work.start('drag', namesOf(list))
    const ok = (await gather(run, list)) !== null
    if (ok) run.end({ ok })
    return ok
  },
  async itemsAt(paths) {
    const phone = focused()?.phone.id
    return paths.map((path) => (phone ? items.itemAt(path, phone) : null))
  },
  async stopWork(id) {
    work.stop(id)
  },
  async showWork(id) {
    const path = work.list.find((w) => w.id === id)?.path
    if (path) shell.showItemInFolder(path)
    work.dismiss(id)
  },
  async clipboardFiles() {
    return clipboardFiles()
  },
  async itemText(item) {
    const limit = 256 * 1024
    const phoneId = focused()?.phone.id
    // Only its start is shown, so of a long one only that comes over.
    if (item.kind === 'file' && item.size > limit && phoneId && sendsParts() && !items.get(item)) {
      items.stopAhead(item)
      const start = await firstPart(partsOf(item, phoneId), limit).catch(() => null)
      return start && { text: start.toString('utf8'), cut: true }
    }
    const file = await fetchItem(item)
    if (!file) return null
    const bytes = await readFile(file)
    return { text: bytes.subarray(0, limit).toString('utf8'), cut: bytes.length > limit }
  },
  async savedNames(names) {
    const { dir } = saveFolderNow()
    return names.flatMap((name) => namedAt(join(dir, segment(name)), name) ?? [])
  },
  async localFiles(paths) {
    return paths.flatMap((path) => {
      const file = namedAt(path)
      return file ? [{ ...file, path }] : []
    })
  },
  async filesDownload(entries, replace) {
    const peer = focused()?.peer
    if (!peer) return 0
    used('file_get', sourceOf(event))
    const run = work.start('download', namesOf(entries), saveFolderNow().label)
    const swap = replacing(replace)
    const saved = await downloadAll(peer, entries, transfers, run, { ...swap, toTrash }).catch(() => [])
    const failed = entries.length - saved.length
    run.end({ ok: !failed, failed, reason: whyNot(), note: swap.note(), path: saved[0] })
    return saved.length
  },
  async filesUpload(folder, paths, label, replace) {
    const peer = focused()?.peer
    if (!peer || !paths.length) return 0
    used('file_put', sourceOf(event))
    const run = work.start('upload', paths.map((path) => basename(path)), label)
    const swap = replacing(replace)
    const sent = await uploadPaths(peer, folder, paths, transfers, run, swap).catch(() => 0)
    run.end({ ok: sent === paths.length, failed: paths.length - sent, reason: focused()?.peer ? 'The phone did not take it' : 'The phone is away', note: swap.note() })
    return sent
  },
  async chatSend({ chatId, text, paths }, tag) {
    const peer = focused()?.peer
    if (!peer) return { ok: false, code: 'failed', msg: 'Phone is not connected' }
    let files: (ChatUpload & { path: string })[]
    try {
      files = paths.map((path) => ({
        path,
        stream: peer.allocStream(),
        name: basename(path),
        size: statSync(path).size,
        mime: MIME[extname(path).toLowerCase()] ?? 'application/octet-stream',
      }))
    } catch {
      return { ok: false, code: 'failed', msg: "Couldn't open one of the files" }
    }
    // The request goes out first; the phone takes the streams it names.
    const reply = requestFor(event, 'chats.send', { chatId, text, attachments: files.map(({ path: _path, ...upload }) => upload) }, tag)
    for (const file of files) void peer.sendStream(file.stream, createReadStream(file.path, { highWaterMark: 240_000 })).catch(() => false)
    return reply
  },
  async chatOpenFile(attachmentId, name) {
    const peer = focused()?.peer
    // One folder per attachment keeps the file's own name.
    const dir = join(app.getPath('temp'), 'CalmOS chats', attachmentId.replace(/[^A-Za-z0-9.-]/g, '_'))
    const target = join(dir, basename(name).replace(/[\\/:*?"<>|\x00-\x1f]/g, '_') || attachmentId)
    if (!existsSync(target)) {
      if (!peer) return false
      const offer = await requestFor(event, 'chats.file', { attachmentId })
      if (!offer.ok) return false
      mkdirSync(dir, { recursive: true })
      if (!(await receiveTo(peer, { ...offer.data, name }, target, () => {}))) return false
    }
    // Only types that cannot run code open directly; anything else shows in its folder.
    if (!safeToOpen(target)) {
      shell.showItemInFolder(target)
      return true
    }
    return (await shell.openPath(target)) === ''
  },
  async mmsSend({ addresses, body, paths }) {
    const peer = focused()?.peer
    if (!peer) return { ok: false, code: 'failed', msg: 'Phone is not connected' }
    let files: (MmsUpload & { path: string })[]
    try {
      files = paths.map((path) => ({
        path,
        stream: peer.allocStream(),
        name: basename(path),
        size: statSync(path).size,
        mime: MIME[extname(path).toLowerCase()] ?? 'application/octet-stream',
      }))
    } catch {
      return { ok: false, code: 'failed', msg: "Couldn't open one of the files" }
    }
    // The request goes out first; the phone takes the streams it names.
    const params = { addresses, ...(body ? { body } : {}), ...(files.length ? { attachments: files.map(({ path: _path, ...upload }) => upload) } : {}) }
    const reply = requestFor(event, 'mms.send', params)
    for (const file of files) void peer.sendStream(file.stream, createReadStream(file.path, { highWaterMark: 240_000 })).catch(() => false)
    return reply
  },
  async smsOpenPart(partId, name) {
    if (!isPartId(partId)) return false
    const peer = focused()?.peer
    const dir = join(app.getPath('temp'), 'CalmOS texts', partId)
    const target = join(dir, partFileName(name, partId))
    if (!existsSync(target)) {
      if (!peer) return false
      const offer = await requestFor(event, 'sms.part', { partId })
      if (!offer.ok) return false
      mkdirSync(dir, { recursive: true })
      if (!(await receiveTo(peer, { ...offer.data, name }, target, () => {}))) return false
    }
    // A stranger can name what they text: only pictures, sound, video and a few plain kinds open; the rest shows in its folder.
    if (!isOpenablePart(target)) {
      shell.showItemInFolder(target)
      return true
    }
    return (await shell.openPath(target)) === ''
  },
  async openMirror() {
    openMirrorWindow()
  },
  async mirrorHome(what) {
    if (!fromMirror(event)) mirrorDo(what)
  },
  async mirrorDelay(ms) {
    if (fromMirror(event)) delayGate.offer(cleanDelay(ms))
  },
  async openCamera() {
    camera.open()
  },
  cameraShot: (mode) => camera.shot(mode, sourceOf(event)),
  cameraLive: (params) => camera.start(params, sourceOf(event)),
  virtualCameraStatus: () => camera.status(),
  virtualCamera: (on) => camera.setVirtual(on),
  phoneMicStatus: () => phoneMic.status(),
  phoneMicInstall: (install) => (install ? phoneMic.install() : phoneMic.uninstall()),
  phoneMicToggle: (on) => phoneMic.ask(focused(), on),
  phoneHeadsetStatus: () => phoneHeadset.status(settings.headsetAuto, focused()),
  phoneHeadsetInstall: (install) => (install ? phoneHeadset.install() : phoneHeadset.uninstall()),
  phoneHeadsetToggle: (on) => phoneHeadset.toggle(focused(), on),
  async openBar() {
    used('ask_bar', sourceOf(event))
    toggleBar()
  },
  async hideBar() {
    barWindow?.hide()
  },
  async resizeBar(height) {
    if (!barWindow) return
    const [width] = barWindow.getSize()
    barWindow.setSize(width, Math.max(56, Math.min(680, Math.round(height))))
  },
  async barData() {
    return barMirror.data()
  },
  async barRun(raw) {
    const action = cleanBarAction(raw)
    if (!action) return { ok: false, msg: 'That does not work here', stay: true }
    return runBarAction(action, barDeps(event))
  },
  async barRemember(change) {
    // Only shapes the memory takes; anything else leaves it as it was.
    if (!change || typeof change !== 'object' || typeof (change as { t?: unknown }).t !== 'string') return
    const c = change as { t: string; id?: unknown; prefix?: unknown; on?: unknown }
    if (c.t === 'clear') {
      // Clear bar history takes the rows' keys too.
      const own = ownShortcuts()
      for (const key of barMirror.keys) await shortcutRegistry.set({ bar: key.id }, '', own)
      barMirror.setKeys([])
      barMirror.remember({ t: 'clear' })
      return changed()
    }
    if (typeof c.id !== 'string' || c.id.length > 400) return
    if (c.t === 'pick' && typeof c.prefix === 'string') return barMirror.remember({ t: 'pick', id: c.id, prefix: c.prefix.slice(0, 64), at: Date.now() })
    if (c.t === 'pin' && typeof c.on === 'boolean') return barMirror.remember({ t: 'pin', id: c.id, on: c.on })
    if (c.t === 'hide') return barMirror.remember({ t: 'hide', id: c.id })
  },
  async barTimes(samples) {
    barTimes.add(samples)
  },
  async barStats() {
    return barTimes.text()
  },
  async agentStats() {
    return agentTimes.text()
  },
  async linkStats() {
    // Only the phone the windows show, so the block matches the mirror's own numbers above it.
    return focused()?.connects.text() ?? ''
  },
  async openMain(view) {
    barWindow?.hide()
    showMain(view)
  },
  async testNotice() {
    // A card like a phone notification's, with the time and corner from Settings, rather than a one-line notice.
    if (!banners.supported) {
      showNotice('Test notification', 'Notifications from your phone show like this.', showNotifications)
      return
    }
    banners.show(
      {
        id: `test:${Date.now()}`,
        title: 'Test notification',
        body: 'Notifications from your phone show like this.',
        time: Date.now(),
        icon: null,
        life: bannerLife(settings.bannerKeepS),
        bottom: settings.bannerCorner === 'bottom',
      },
      { open: showNotifications },
    )
  },
  async muteBanners(pkg, appName, on) {
    if (typeof pkg !== 'string' || !pkg || typeof appName !== 'string') return
    muteApp(pkg, appName, on === true)
  },
  async bannerMenu(id) {
    if (typeof id !== 'string') return
    const from = banners.appOf(id)
    if (!from) return
    banners.popup(
      Menu.buildFromTemplate([
        { label: `Stop banners from ${from.name || 'this app'} on this computer`, click: () => muteApp(from.pkg, from.name, true) },
      ]),
    )
  },
  async notifImage(phoneId, key, imageId) {
    // The Pictures from notifications switch holds here too, whatever a window asks.
    if (settings.notifPictures === false) return null
    const link = links.get(phoneId)
    return link ? notifImage(link, key, imageId) : null
  },
  async notifOpen(phoneId, key, where) {
    const link = links.get(phoneId)
    if (!link || (where !== 'phone' && where !== 'app' && where !== 'link')) return false
    used(where === 'phone' ? 'notif_open_phone' : 'notif_open_here', sourceOf(event))
    return openNotif(link, key, where, (view) => {
      if (process.platform === 'darwin') app.focus({ steal: true })
      showMain(view)
    })
  },
  async textBack(address, name) {
    if (!canTextBack(focused()?.phone.unshared)) return
    used('text_back', 'call')
    showMain('messages', { type: 'compose', address, name })
  },
  async openExternal(url) {
    if (/^https?:\/\//i.test(url)) await shell.openExternal(url)
  },
  async openLocalNetworkSettings() {
    // A fixed system address, never one from the page.
    if (process.platform === 'darwin') await shell.openExternal('x-apple.systempreferences:com.apple.preference.security?Privacy_LocalNetwork')
  },
  async openExtensionFolder() {
    // Packaged builds ship the extension as an extra resource next to the app.
    const dir = app.isPackaged ? join(process.resourcesPath, 'extension') : join(app.getAppPath(), 'extension')
    await shell.openPath(dir)
  },
  async desktopTime(days) {
    return tracker.days(days)
  },
  async desktopApps() {
    // Never suggest closing CalmOS itself (Electron in development).
    const self = new Set([app.getName(), 'CalmOS', 'CalmOS Dev', 'Electron'].map((n) => n.toLowerCase()))
    return tracker.knownApps().filter((name) => !self.has(name.toLowerCase()))
  },
  callAudioStatus,
  callAudioSetup,
  async cachedAnswers() {
    return diskCache.allAnswers(phones.map((p) => p.id))
  },
  async cacheSize() {
    return diskCache.size()
  },
  async cacheClear() {
    used('cache_clear', sourceOf(event))
    diskCache.clear()
    barMirror.clearAnswers()
    iconCache.clear()
    await session.defaultSession.clearCache()
  },
  async closeWindow() {
    sendFromWindow(event)?.close()
  },
  async mirrorSound(on) {
    if (!fromMirror(event) || typeof on !== 'boolean') return
    mirrorFrame.setSound(on)
  },
  async mirrorHideProtectionHint() {
    if (!fromMirror(event)) return
    mirrorFrame.hideProtectionHint()
  },
  async mirrorPrefs() {
    return mirrorFrame.choices
  },
  async mirrorSetPrefs(patch) {
    if (!fromMain(event)) return mirrorFrame.choices
    return mirrorFrame.setChoices(patch)
  },
  async chooseSaveFolder() {
    if (!fromMain(event)) return false
    const win = sendFromWindow(event)
    const options: Electron.OpenDialogOptions = {
      title: 'Save to',
      buttonLabel: 'Choose',
      defaultPath: saveFolderNow().dir,
      properties: ['openDirectory', 'createDirectory'],
    }
    const picked = win ? await dialog.showOpenDialog(win, options) : await dialog.showOpenDialog(options)
    const dir = picked.canceled ? undefined : picked.filePaths[0]
    if (!dir) return false
    settings = { ...settings, saveFolder: dir }
    setChosenSaveFolder(dir)
    settingsStore.save(settings)
    changed()
    return true
  },
  async resetSaveFolder() {
    if (!fromMain(event)) return
    settings = { ...settings, saveFolder: '' }
    setChosenSaveFolder('')
    settingsStore.save(settings)
    changed()
  },
  async showSaveFolder() {
    if (!fromMain(event)) return
    void shell.openPath(saveFolder().dir)
  },
  async updateCheck() {
    if (fromMain(event)) runUpdateItem()
  },
  async aboutDo(what) {
    if (!fromMain(event)) return
    if (what === 'whatsNew') appMenuActions.whatsNew()
    else if (what === 'diagnostics') appMenuActions.copyDiagnostics()
  },
  async mirrorLayout(frame, turn) {
    if (!fromMirror(event)) return
    const size = frame && Number.isFinite(frame.width) && Number.isFinite(frame.height) ? { width: frame.width, height: frame.height } : null
    mirrorFrame.setFrame(size, turn === 90 || turn === 180 || turn === 270 ? turn : 0)
  },
  async mirrorMenu(state, at) {
    if (!fromMirror(event)) return
    mirrorFrame.menu(
      {
        live: state?.live === true,
        control: state?.control === true,
        turned: state?.turned === true,
        sound: state?.sound === true,
        mute: state?.mute === true,
        muteUnsupported: state?.muteUnsupported === true,
        recording: state?.recording === true,
        tests: state?.tests === true,
        takeControl: state?.takeControl === true,
        advanced: state?.advanced === true,
        phone: readLauncherMenu(state?.phone),
      },
      at,
    )
  },
  async mirrorOnTop() {
    if (fromMirror(event)) mirrorFrame.toggleOnTop()
  },
  async mirrorShot(png, copy) {
    if (!fromMirror(event)) return false
    return mirrorFrame.shot(png, copy === true)
  },
  async mirrorRecord(ext) {
    const ok = fromMirror(event) && mirrorRecording.begin(ext)
    if (ok) mirrorChanged({ t: 'recording', since: Date.now() })
    return ok
  },
  async mirrorRecordChunk(bytes) {
    return fromMirror(event) && mirrorRecording.chunk(bytes)
  },
  async mirrorRecordEnd(keep, tell) {
    if (!fromMirror(event)) return null
    mirrorChanged({ t: 'recording', since: null })
    return mirrorRecording.end(keep === true, tell === true)
  },
  async mirrorRecordShow() {
    if (fromMirror(event)) mirrorRecording.show()
  },
  async controlTouch(phase, path) {
    // Like controlRequest: only from the phone screen window, only to the phone it shows. Sent at once, in order behind the press.
    const peer = mirrorPeer
    if (!peer || !fromMirror(event)) return
    const message = touchEvent(phase, path)
    if (message) peer.send(message)
  },
  async controlPinch(phase, path) {
    // As controlTouch, for the two fingers of a pinch.
    const peer = mirrorPeer
    if (!peer || !fromMirror(event)) return
    const message = pinchEvent(phase, path)
    if (message) peer.send(message)
  },
  banner: (id, what) => {
    if (what.type !== 'close') used(`banner_${what.type}`, 'banner')
    return banners.do(id, what)
  },
  async track(feature) {
    // From a renderer: only ids from the fixed list get through.
    if (isFeature(feature)) used(feature, sourceOf(event))
  },
  async bannerHeight(height) {
    banners.setHeight(height)
  },
  async bannerFocus(on) {
    banners.focus(on)
  },
  async bannerMouse(on) {
    banners.mouse(on)
  },
  ...history.actions,
})

ipcMain.handle('action', (event, name: unknown, args: unknown) => {
  if (!fromOwnWindow(event)) throw new Error('Not allowed from this page')
  const all = actions(event)
  if (typeof name !== 'string' || !Object.hasOwn(all, name)) throw new Error(`Unknown action ${String(name)}`)
  const handler = all[name as keyof Actions] as (...a: unknown[]) => Promise<unknown>
  return handler(...(Array.isArray(args) ? args : []))
})
ipcMain.on('snapshot', (event) => {
  if (!fromOwnWindow(event)) {
    event.returnValue = null
    return
  }
  const snap = snapshot()
  const win = BrowserWindow.fromWebContents(event.sender)
  if (win) fanout.read(win, snap)
  event.returnValue = snap
})

// ---- phone screen window --------------------------------------------------

function openMirrorWindow() {
  if (mirrorWindow && !mirrorWindow.isDestroyed()) {
    if (mirrorWindow.isMinimized()) mirrorWindow.restore()
    mirrorWindow.show()
    mirrorWindow.focus()
    return
  }
  mirrorWindow = mirrorFrame.open()
  // The window asks the focused phone for its screen (requestFor), so that phone owns it.
  mirrorChanged({ t: 'open', phoneId: focused()?.phone.id ?? null, soundChoice: mirrorFrame.choices.sound })
  // The tray's screen item says Hide or Bring to front by where the window is.
  mirrorWindow.on('focus', mirrorFocusChanged)
  mirrorWindow.on('blur', mirrorFocusChanged)
  mirrorWindow.on('hide', mirrorFocusChanged)
  mirrorWindow.on('minimize', mirrorFocusChanged)
  mirrorWindow.on('closed', () => {
    // The phone that shares, so its share and control end with the window.
    const owner = mirrorSummary.phoneId === null ? undefined : links.get(mirrorSummary.phoneId)
    const peer = mirrorPeer ?? (owner ? owner.peer : focused()?.peer)
    mirrorSound.drop()
    mirrorResume.cancel()
    if (mirrorPeer) mirrorPeer.live = false
    if (mirrorStream !== null) peer?.cancelIncoming(mirrorStream)
    peer?.send({ t: 'screen.stop' })
    mirrorStream = null
    mirrorPeer = null
    mirrorWindow = null
    // A recording the page could not end in time is kept up to its last part.
    mirrorRecording.end(true, true)
    delayGate.clear()
    mirrorChanged({ t: 'closed' })
  })
}

/** Home's phone card and the tray acting on the phone screen window. */
function mirrorDo(what: MirrorHomeDo) {
  const win = mirrorWindow
  if (!win || win.isDestroyed()) return
  switch (what) {
    case 'front':
      if (win.isMinimized()) win.restore()
      win.show()
      win.focus()
      return
    case 'stop':
      win.close()
      return
    case 'sound':
      // The saved choice, as the window's speaker button: playback can be off while the choice is on.
      mirrorFrame.setSound(!mirrorFrame.choices.sound)
      return
    case 'record':
      push({ type: 'mirrorDo', what: 'record' }, win)
      return
    case 'control':
      push({ type: 'mirrorDo', what: 'stop' }, win)
      return
  }
}

/** Show phone screen: opens the window, hides it when it is in front, or brings it back. */
function toggleMirror() {
  const win = mirrorWindow
  if (win && !win.isDestroyed()) {
    if (win.isVisible() && !win.isMinimized() && win.isFocused()) {
      win.hide()
      return
    }
    if (process.platform === 'darwin') app.focus({ steal: true })
    mirrorDo('front')
    return
  }
  if (!focused()?.peer) return phoneAway()
  if (process.platform === 'darwin') app.focus({ steal: true })
  openMirrorWindow()
}

// ---- quick actions: the tray and the global shortcuts ----------------------

/** Do not disturb from the tray or its shortcut. Not kept across restarts. */
let dndHere = false
/** When this computer last asked the phone to change Do not disturb. */
let dndAskedAt = 0

/** The tray flips a checkbox or radio item as it is clicked; this puts it back when the change failed. */
function refreshTray() {
  lastTrayKey = ''
  changed()
}

/** Said when a shortcut needs the phone and it is away. */
function phoneAway() {
  showNotice('Your phone is not connected', 'Try again once it is back.')
}

/** Text to the phone: a web address opens there, anything else lands on its clipboard. */
function sendTextTo(peer: Peer | null, text: string): 'link' | 'clip' {
  const trimmed = text.trim()
  if (/^https?:\/\/\S+$/i.test(trimmed)) {
    peer?.send({ t: 'link.open', url: trimmed })
    return 'link'
  }
  peer?.send({ t: 'clip.set', text })
  return 'clip'
}

async function sendClipboardToPhone(source: UsageSource) {
  const link = focused()
  const peer = link?.peer
  if (!link || !peer) return phoneAway()
  const text = await clipboard.readText()
  if (!text.trim()) {
    showNotice('Nothing to send', 'The clipboard has no text.')
    return
  }
  used('send_text', source)
  const sent = sendTextTo(peer, text)
  if (sent === 'link') showNotice(`Opened on ${link.phone.name}`, text.trim().slice(0, 120))
  else showNotice(`Copied to ${link.phone.name}`, 'Paste it on your phone.')
}

function findPhone(source: UsageSource) {
  const peer = focused()?.peer
  if (!peer) return phoneAway()
  used('find_phone', source)
  void peer
    .request('find.ring', { on: true })
    .then(() => barMirror.setRinging(true))
    .catch(() => showNotice('Your phone did not ring', 'The phone did not respond.'))
}

/** The newest sign-in code from the phone, while it is fresh. */
function freshCode(): Otp | null {
  const otp = focused()?.live.otp
  return otp && Date.now() - otp.time < CODE_FRESH_MS ? otp : null
}

function copyLastCode(source: UsageSource) {
  const otp = freshCode()
  if (!otp) {
    showNotice('No recent code', 'Codes from the last 10 minutes can be copied.')
    return
  }
  used('otp_copy', source)
  writeClipboard(otp.code)
  showNotice(`${otp.code} copied`, `Code from ${otp.appName}`)
  clearCodeLater(otp.code)
}

/** Do not disturb as the tray shows it: the phone's while it is connected, else this computer's own. */
function dndOn(): boolean {
  const link = focused()
  return link?.peer && link.live.device ? link.live.device.dnd : dndHere
}

/**
 * Do not disturb on or off on the phone and here together. CalmOS can't set
 * the computer's own Do not disturb, so here it holds back CalmOS's banners.
 */
async function toggleDnd() {
  const link = focused()
  const peer = link?.peer
  const on = !dndOn()
  dndHere = on
  changed()
  if (!link || !peer || !link.live.features.includes('device')) {
    showNotice(on ? 'Do not disturb is on here' : 'Do not disturb is off here', 'Your phone is not connected, so only this computer changed.')
    return
  }
  dndAskedAt = Date.now()
  try {
    await peer.request('dnd.set', { on })
  } catch (error) {
    dndHere = !on
    refreshTray()
    if (error instanceof PeerError && error.code === 'denied') {
      if (link.live.features.includes('launcher')) void peer.request('launcher.open', { screen: 'dnd_access' }).catch(() => {})
      showNotice('Allow Do not disturb on your phone', 'CalmOS needs Do not disturb access there. Then try again.')
    } else {
      showNotice('Do not disturb did not change', error instanceof PeerError && error.message ? error.message : 'The phone did not respond.')
    }
  }
}

async function setRinger(mode: Ringer) {
  const peer = focused()?.peer
  if (!peer) return phoneAway()
  try {
    await peer.request('ringer.set', { mode })
  } catch (error) {
    refreshTray()
    showNotice('Ringer did not change', error instanceof PeerError && error.message ? error.message : 'The phone did not respond.')
  }
}

/** A photo from the phone camera, on this computer's clipboard and in the save folder. */
async function takePhoto(source: UsageSource) {
  const outcome = await camera.shot('photo', source)
  if (!outcome.ok) showNotice('No photo', outcome.msg)
}

/** Opens Notifications on one of them; with [reply], its reply field too. */
function focusNotification(key: string, reply = false) {
  if (process.platform === 'darwin') app.focus({ steal: true })
  showMain('notifications', { type: 'notifFocus', key, ...(reply ? { reply } : {}) })
}

/**
 * Reply to the latest notification: the newest banner that takes a reply
 * opens its reply field, focused. With none on screen, the newest
 * notification that takes one opens on the Notifications page instead.
 */
function replyToLatest() {
  const id = banners.latestReplyable()
  if (id) {
    if (process.platform === 'darwin') app.focus({ steal: true })
    banners.startReply(id)
    return
  }
  const notifs = [...(focused()?.live.notifications ?? [])].sort((a, b) => b.time - a.time)
  const latest = notifs.find((n) => n.canReply) ?? notifs[0]
  if (!latest) {
    if (process.platform === 'darwin') app.focus({ steal: true })
    return showMain('notifications')
  }
  focusNotification(latest.key, latest.canReply)
}

/** Pause notifications for an hour from its shortcut, or resume them while paused. */
function togglePause() {
  const now = Date.now()
  if (bannersPausedUntil > now) {
    setPause(0)
    showNotice('Notifications back on', 'Banners from your phone show here again.')
    return
  }
  used('banners_pause', 'shortcut')
  const until = pauseEnd('hour', now)
  setPause(until)
  showNotice(`Notifications paused until ${untilLabel(until, now, systemClock())}`, 'Press the shortcut again to resume.')
}

/** Record phone screen from its shortcut: starts or stops a recording while the phone screen shows. */
function recordFromShortcut() {
  if (!mirrorWindow || mirrorWindow.isDestroyed() || !mirrorSummary.live) {
    showNotice('Nothing to record', 'Show the phone screen first, then record it.')
    return
  }
  mirrorDo('record')
}

function openFromShortcut() {
  if (process.platform === 'darwin') app.focus({ steal: true })
  showMain()
}

const shortcutRegistry = new ShortcutRegistry(
  {
    ask: barFromShortcut,
    showScreen: () => toggleMirror(),
    findPhone: () => findPhone('shortcut'),
    sendClipboard: () => void sendClipboardToPhone('shortcut'),
    dnd: () => void toggleDnd(),
    copyCode: () => copyLastCode('shortcut'),
    open: openFromShortcut,
    photo: () => void takePhoto('shortcut'),
    pause: togglePause,
    deep: () => startDeep(DEEP_LENGTHS[0], 'shortcut'),
    reply: replyToLatest,
    record: recordFromShortcut,
  },
  { list: () => barMirror.keys, run: (id) => void runBarKey(id) },
)

/** Every CalmOS action's shortcut as set now, for the clash check. */
function ownShortcuts(): Record<ShortcutId, string> {
  return Object.fromEntries(SHORTCUT_IDS.map((id) => [id, configuredShortcut(settings, id, osName)])) as Record<ShortcutId, string>
}

/**
 * A bar row's key was pressed: the row runs as the bar would run it, without
 * the bar, as it is made from the phone's data now (Do not disturb turns off
 * when it is on). A row that types into the bar opens the bar with its words.
 * What came of it shows as a notice, as the tray's actions do.
 */
async function runBarKey(id: string) {
  const key = barMirror.keys.find((k) => k.id === id)
  if (!key) return
  const row = findBarRow(barMirror.data(), id)
  const what = keyPress(key, row ? { action: row.data.run?.action ?? null, fill: row.fill, local: row.data.local } : null)
  if ('open' in what) return openBarWith(what.open)
  const win = warmBar()
  // The bar window stands in as the sender, so usage counts it as the bar.
  const outcome = await runBarAction(what.run, barDeps({ sender: win.webContents } as IpcMainInvokeEvent))
  if (!outcome.ok) showNotice(row?.title ?? key.title, outcome.msg ?? 'That did not work')
  else if (outcome.msg) showNotice(row?.title ?? key.title, outcome.msg)
}

/** Shows the bar with [text] typed, as when a row's key needs it. */
function openBarWith(text: string) {
  const win = warmBar()
  if (!barReady) {
    barShowWhenReady = true
    win.webContents.once('did-finish-load', () => push({ type: 'barFill', text }, win))
    return
  }
  if (!win.isVisible()) toggleBar()
  push({ type: 'barFill', text }, win)
}

/** Registers every shortcut, as at launch. A default the person never chose is checked first. */
async function applyShortcuts() {
  await shortcutRegistry.applyAll(
    (id) => configuredShortcut(settings, id, osName),
    (id) => isDefaultShortcut(settings, id),
  )
  changed()
}

// ---- tray ----------------------------------------------------------------

function trayImage() {
  if (process.platform === 'darwin') {
    const image = nativeImage.createFromPath(trayIconMac)
    image.addRepresentation({ scaleFactor: 2, buffer: nativeImage.createFromPath(trayIconMac2x).toPNG() })
    image.setTemplateImage(true)
    return image
  }
  return nativeImage.createFromPath(trayIconOther)
}

let lastTrayKey = ''
/** Copy last code shows in the tray this long after the code came. */
const CODE_FRESH_MS = 10 * 60_000
/** Pause notifications from the tray, kept across restarts in pause.json. */
let bannersPausedUntil = savedPause(readJson<{ until?: number }>('pause.json', {}).until, Date.now())
let trayRefresh: ReturnType<typeof setTimeout> | undefined
/** The last state the tray was built from, to rebuild it when only the phone screen window moved. */
let lastTraySnap: Snapshot | null = null

function setPause(until: number) {
  bannersPausedUntil = until
  try {
    writeJson('pause.json', { until })
  } catch {
    // Still paused for this run.
  }
  changed()
}

let trayClock: ((ms: number) => string) | null = null
/** Times as this computer shows them: its own locale, and its 24-hour choice on a Mac. */
function systemClock(): (ms: number) => string {
  if (!trayClock) {
    const force24 = process.platform === 'darwin' && systemPreferences.getUserDefault('AppleICUForce24HourTime', 'boolean') === true
    trayClock = clockFormat(safeLocale(app.getSystemLocale()), force24)
  }
  return trayClock
}

/** The tray's update item: check now, what a check is doing, or restart into a ready version. */
function runUpdateItem() {
  const item = updateMenuLabel(updates?.state, updates ? updateReady : null)
  if (item.action === 'restart') return updates?.restart()
  if (updates) void updates.checkNow()
  else showNotice('Check for updates', updatesUnavailableReason() ?? 'This copy of CalmOS does not update itself.')
}

/** A menu item's shortcut, shown beside it; the registry has already registered it. */
function trayAccelerator(id: ShortcutId): Pick<MenuItemConstructorOptions, 'accelerator' | 'registerAccelerator'> {
  const accelerator = shortcutRegistry.registered(id)
  return accelerator ? { accelerator, registerAccelerator: false } : {}
}

/** "Messages: Sam, see you at 3", cut to fit a menu. */
function notifMenuLabel(notif: Notif): string {
  const words = (notif.title || notif.text || '').replace(/\s+/g, ' ').trim()
  const label = words ? `${notif.appName}: ${words}` : notif.appName
  const cut = label.length > 40 ? `${label.slice(0, 39).trimEnd()}…` : label
  // Windows and Linux read & as a menu access key.
  return process.platform === 'darwin' ? cut : cut.replace(/&/g, '&&')
}

function startDeep(minutes: DeepLength, source: UsageSource) {
  const link = focused()
  const peer = link?.peer
  if (!link || !peer) return phoneAway()
  if (link.live.deep?.active) {
    if (source === 'shortcut') showNotice('Deep mode is already on', link.live.deep.endsAt ? `Until ${untilLabel(link.live.deep.endsAt, Date.now(), systemClock())}.` : `On ${link.phone.name}.`)
    return
  }
  used('deep_start', source)
  void peer.request('deep.start', { minutes }).then(
    () => {
      // A shortcut has nothing else to show that it worked.
      if (source === 'shortcut') showNotice(`Deep mode on for ${minutes} min`, `Until ${untilLabel(Date.now() + minutes * 60_000, Date.now(), systemClock())}.`)
    },
    (error) => {
      showNotice('Deep mode did not start', error instanceof PeerError && error.message ? error.message : 'The phone did not respond.')
    },
  )
}

function endDeep() {
  const peer = focused()?.peer
  if (!peer) return phoneAway()
  void peer.request('deep.end', {}).catch((error) => {
    showNotice('Deep mode did not end', error instanceof PeerError && error.message ? error.message : 'The phone did not respond.')
  })
}

function runTrayAction(action: TrayAction, ringer: Ringer | null) {
  switch (action.kind) {
    case 'open':
      return showMain()
    case 'pair':
      // Home asks to pair while no phone is paired.
      return showMain('home')
    case 'settings':
      return showMain('settings')
    case 'update':
      return runUpdateItem()
    case 'quit':
      return app.quit()
    case 'ask':
      used('ask_bar', 'tray')
      return toggleBar()
    case 'copyCode':
      return copyLastCode('tray')
    case 'screen':
      return toggleMirror()
    case 'screenStop':
      return mirrorDo('stop')
    case 'record':
      return mirrorDo('record')
    case 'ringer':
      if (ringer !== action.mode) void setRinger(action.mode)
      return
    case 'dnd':
      return void toggleDnd()
    case 'deepStart':
      return startDeep(action.minutes, 'tray')
    case 'deepEnd':
      return endDeep()
    case 'pause':
      used('banners_pause', 'tray')
      return setPause(pauseEnd(action.length, Date.now()))
    case 'resume':
      return setPause(0)
    case 'sendClipboard':
      return void sendClipboardToPhone('tray')
    case 'photo':
      return void takePhoto('tray')
    case 'findPhone':
      return findPhone('tray')
    case 'mic':
      return void phoneMic.ask(focused(), !phoneMic.active).then((outcome) => {
        if (outcome.error) showNotice('Phone mic', outcome.error)
        else if (outcome.pending) showNotice('Phone mic', 'Tap the notification on your phone to turn the mic on')
      })
    case 'headset':
      return void phoneHeadset.toggle(focused(), !phoneHeadset.active).then((outcome) => {
        if (outcome.error) showNotice('Phone headset', outcome.error)
      })
    case 'notification':
      return focusNotification(action.key)
    case 'choosePhone':
      return choosePhone(action.id)
  }
}

function toElectron(item: TrayItem, ringer: Ringer | null): MenuItemConstructorOptions {
  if (item.type === 'separator') return { type: 'separator' }
  const action = item.action
  return {
    label: item.label,
    ...(item.type ? { type: item.type } : {}),
    ...(item.checked !== undefined ? { checked: item.checked } : {}),
    ...(item.enabled === false ? { enabled: false } : {}),
    ...(item.shortcut ? trayAccelerator(item.shortcut) : {}),
    ...(item.submenu ? { submenu: item.submenu.map((sub) => toElectron(sub, ringer)) } : {}),
    ...(action ? { click: () => runTrayAction(action, ringer) } : {}),
  }
}

/** Whether the phone screen window is in front, as Show phone screen decides it. */
function mirrorInFront(): boolean {
  const win = mirrorWindow
  return !!win && !win.isDestroyed() && win.isVisible() && !win.isMinimized() && win.isFocused()
}

/** The phone screen window gained or lost focus, or hid: its tray item says Hide or Bring to front. */
function mirrorFocusChanged() {
  if (lastTraySnap) updateTray(lastTraySnap)
  applyMenu()
}

/** The tray follows every change; a menu that fails to build is logged, never fatal to the app. */
function updateTray(snap: Snapshot) {
  try {
    buildTray(snap)
  } catch (error) {
    console.error('tray update failed:', error)
  }
}

function buildTray(snap: Snapshot) {
  if (!tray) return
  lastTraySnap = snap
  const phone = snap.phone
  const now = Date.now()
  const code = phone?.otp && now - phone.otp.time < CODE_FRESH_MS ? phone.otp.code : null
  const connected = !!phone?.connected
  const has = (feature: Feature) => connected && !!phone?.features.includes(feature)
  const deepEndsAt = phone?.deep?.active ? (phone.deep.endsAt ?? null) : null
  const ringer = has('device') ? (phone?.device?.ringer ?? null) : null
  const recent = [...(phone?.notifications ?? [])].sort((a, b) => b.time - a.time).slice(0, 5)
  const paused = bannersPausedUntil > now ? bannersPausedUntil : 0
  // The code, the pause and deep mode run out on their own; rebuild the menu when they do.
  clearTimeout(trayRefresh)
  const ends = [code && phone?.otp ? phone.otp.time + CODE_FRESH_MS : 0, paused, deepEndsAt ?? 0].filter((t) => t > now)
  if (ends.length) trayRefresh = setTimeout(changed, Math.min(Math.min(...ends) - now + 50, 2 ** 31 - 1))
  const updateItem = updateMenuLabel(updates?.state, updates ? updateReady : null)
  const state: TrayState = {
    phone: phone
      ? {
          name: phone.name,
          connected,
          battery: phone.device?.battery ?? null,
          path: phone.path ?? null,
          device: has('device'),
          deep: has('deep'),
          camera: has('camera'),
          mic: has('mic') && phoneMicSupported(),
          micOn: phoneMic.active,
          headset: has('headset') && phoneHeadsetSupported(),
          headsetOn: phoneHeadset.active,
          ringer,
          deepActive: !!phone.deep?.active,
          deepEndsAt,
          code,
          recent: recent.map((notif) => ({ key: notif.key, label: notifMenuLabel(notif) })),
        }
      : null,
    phones: phoneChoices(snap.phones, phone?.id ?? null),
    dnd: dndOn(),
    pausedUntil: paused,
    mirror: { open: snap.mirror.open, live: snap.mirror.live, recording: snap.mirror.recordingSince !== null, front: mirrorInFront() },
    update: { label: updateItem.label, enabled: updateItem.enabled },
    now,
    clock: systemClock(),
  }
  const items = trayMenu(state)
  const key = JSON.stringify([items, SHORTCUT_IDS.map((id) => shortcutRegistry.registered(id) ?? '')])
  if (key === lastTrayKey) return
  lastTrayKey = key
  tray.setToolTip(`CalmOS: ${trayStatus(state.phone)}`)
  tray.setContextMenu(Menu.buildFromTemplate(items.map((item) => toElectron(item, ringer))))
}

// ---- lifecycle -----------------------------------------------------------

/** When the computer last woke; a phone that dropped while it slept is not news. */
let lastResume = 0

/** This computer's own addresses, loopback left out. */
function localAddresses(): string[] {
  return Object.values(networkInterfaces())
    .flat()
    .filter((i) => i && !i.internal)
    .map((i) => i!.address)
}

/** This computer's own addresses, watched for a change of network (main/netwatch.ts). */
let netWatch: NetWatch | null = null
/** Runs only while a move to a better route waits for a share, recording or live camera to end. */
let holdTimer: ReturnType<typeof setInterval> | null = null

/** A move was held back: look every second for its session to stop being busy, until none waits. */
function watchHeld() {
  if (holdTimer) return
  holdTimer = setInterval(() => {
    let addresses: string[] | null = null
    let waiting = false
    for (const link of links.values()) {
      if (!link.routeHeld) continue
      link.releaseHeld((addresses ??= localAddresses()))
      if (link.routeHeld) waiting = true
    }
    if (!waiting && holdTimer) {
      clearInterval(holdTimer)
      holdTimer = null
    }
  }, 1000)
}

function watchNetwork() {
  const signature = () =>
    JSON.stringify(
      Object.values(networkInterfaces())
        .flat()
        .filter((i) => i && !i.internal)
        .map((i) => i?.address),
    )
  // Acts once new addresses held for a second, so a blip while the Wi-Fi reconnects drops nothing.
  netWatch = new NetWatch(signature, () => {
    const addresses = localAddresses()
    // The account connection went out over the old network: a new one, so the phone can be called again.
    relayAccount?.kick()
    // Find the phone on the new network first, then move sessions to the better route.
    void discovery.refresh().then(() => {
      for (const link of links.values()) void link.reroute(localAddresses(), true)
    })
    for (const link of links.values()) {
      link.kick()
      void link.reroute(addresses, true)
    }
  })
  // Before the change holds: a session over an address that went is found dead within a second, and moves.
  netWatch.onStir = () => {
    for (const link of links.values()) link.peer?.probe()
  }
  netWatch.start()
  powerMonitor.on('resume', () => {
    lastResume = Date.now()
    netWatch?.burst()
    relayAccount?.kick()
    void discovery.refresh()
    for (const link of links.values()) link.kick()
  })
  powerMonitor.on('unlock-screen', () => netWatch?.burst())
}

// A file manager's Send to phone starts CalmOS again with the files: send them, leave the window be.
app.on('second-instance', (_event, argv, workingDirectory) => {
  if (!queueSendArgs(argv, workingDirectory)) showMain()
})
app.on('activate', () => showMain())
app.on('before-quit', () => {
  quitting = true
})
app.on('window-all-closed', () => {
  // Keep running in the tray.
})
app.on('will-quit', () => {
  // Puts the Mac's own output back before CalmOS goes.
  phoneHeadset.stop(true)
  void usageSink?.shutdown()
  tracker.stop()
  deep.stop()
  void agentServer.stop()
  discovery.stop()
  items.clear()
  shotDrags.clear()
  diskCache.flush()
  syncCacheFile.flush()
  barFile.flush()
  rates.stop()
  history.flush()
  netWatch?.stop()
  relayAccount?.stop()
  if (holdTimer) clearInterval(holdTimer)
  if (clipTimer) clearInterval(clipTimer)
  for (const link of links.values()) link.stop()
})

void app.whenReady().then(async () => {
  settings = settingsStore.load()
  settings = {
    ...settings,
    bannerMuted: cleanMuted(settings.bannerMuted),
    saveFolder: typeof settings.saveFolder === 'string' ? settings.saveFolder : '',
    agentsOn: settings.agentsOn === true,
    agents: cleanAgents(settings.agents),
    unlockWithPhone: settings.unlockWithPhone === true,
    unlockAskFirst: settings.unlockAskFirst === true,
    sudoWithPhone: settings.sudoWithPhone === true,
    adminPromptsWithPhone: settings.adminPromptsWithPhone === true,
  }
  setChosenSaveFolder(settings.saveFolder)
  history.start()
  const key = loadIdentity()
  if (key) local = { key, name: desktopName(), platform, version: app.getVersion(), features: desktopFeatures }
  else notes.keys = keyUnavailableReason()
  if (local) {
    const auth = new RelayAuth(dataPath('relay.bin'), (accountChanged) => {
      if (accountChanged) {
        relayAccount?.kick()
        for (const link of links.values()) link.relayChanged()
      }
      changed()
    })
    const account = new RelayAccount({
      access: () => auth.access(),
      key: local.key.publicKey.toString('hex'),
      name: local.name,
      platform: local.platform,
      role: 'computer',
      onDevices: () => {
        for (const link of links.values()) link.accountChanged()
        changed()
      },
      onPair: phoneAsksToPair,
      onRefused: () => auth.refused(),
    })
    relayAuth = auth
    relayAccount = account
    local.relay = {
      access: () => auth.access(),
      refused: () => auth.refused(),
      device: (key) => account.device(key),
      call: (to, region, pair) => account.call(to, region, pair),
    }
    account.start()
  }
  if (local) local.features = () => nearby.features(desktopFeatures())
  nearby.start(desktopFeatures)
  phoneMic.cleanup()
  phoneHeadset.cleanup()
  phoneUnlock.start()
  removeOldSecrets()
  usage.tick()
  setInterval(() => usage.tick(), 60 * 60 * 1000)
  if (!key) usage.track({ event: 'error', kind: 'no_keyring' })
  phones = phonesStore.load()
  if (process.platform === 'darwin') app.dock?.setIcon(appIcon)
  applyMenu()
  notes.activity = activityNote()
  notes.tray = await trayNote()
  notes.shortcut = shortcutNote()
  void applyShortcuts()

  protocol.handle(ITEM_SCHEME, serveItem)
  protocol.handle(IMAGE_SCHEME, serveImage)
  discovery.links = () => [...links.values()].map((l) => ({ id: l.phone.id, name: l.phone.name, host: l.sessionHost }))
  discovery.onChange = () => {
    changed()
    // A phone that turned up: dial it now if it is away, or move it to this Wi-Fi if its session runs over Tailscale.
    const addresses = localAddresses()
    for (const link of links.values()) {
      link.discovered()
      void link.reroute(addresses)
    }
  }
  discovery.start()
  if (local) for (const phone of phones) addLink(phone).start()
  // The bar searches the phone's apps and chats as kept from the last run, before the phone is back.
  void diskCache.allAnswers(phones.map((p) => p.id)).then((answers) => barMirror.seed(answers), () => {})
  transfers.onChange = changed
  work.onChange = changed
  // In another app by now, waiting to paste: the pill is out of sight, so a banner says it is ready.
  work.onEnd = (ended) => {
    const notice = mainWindow?.isFocused() ? null : workNotice(ended)
    if (!notice) return
    if (ended.path) showSaved(notice.title, notice.body, ended.path)
    else showNotice(notice.title, notice.body)
  }
  tracker.onSample = (front) => deep.check(front)
  tracker.start()
  deep.startExtensionServer()
  applyAgentServer()
  startSendTo({
    phone: (files) => {
      const able = (l: PhoneLink | null) => !!l?.peer && (!files || l.live.features.includes('files'))
      const link = [focused(), ...links.values()].find(able)
      return link?.peer ? { name: link.phone.name, peer: link.peer } : null
    },
    transfers,
    notice: (title, body) => showNotice(title, body),
    used: (feature) => used(feature, 'menu'),
  })
  queueSendArgs(process.argv, process.cwd())
  setSendMenus(settings.sendToMenus)
  startClipboardWatch()
  watchNetwork()
  if (liquidOn(settings)) plainGlass.start()
  setInterval(() => {
    for (const link of links.values()) link.touch()
  }, 30_000)
  nativeTheme.on('updated', changed)

  tray = new Tray(trayImage())
  tray.on('click', () => {
    if (process.platform !== 'darwin') showMain()
  })
  // macOS: files dropped on the menu bar icon go to the phone, as from Finder's Send to phone.
  tray.on('drop-files', (_event, files) => queueSendPaths(files))
  if (startHidden) {
    if (process.platform === 'darwin') app.dock?.hide()
  } else if (!launchedToSend()) {
    showMain()
  }
  changed()
  // The bar is made once the app has settled, so the shortcut only shows it.
  setTimeout(warmBar, 1500)
  updates = startUpdates({
    onReady: (version, byItself) => {
      const first = updateReady == null
      updateReady = version
      changed()
      const notice = readyNotice(version, byItself)
      if (first) showNotice(notice.title, notice.body, () => updates?.restart(), 'news')
    },
    busy: () =>
      transfers.list.some((t) => t.state === 'running') ||
      work.running ||
      BrowserWindow.getAllWindows().some((w) => !w.isDestroyed() && w.isVisible() && (w === mirrorWindow || w === callWindow || camera.owns(w))),
    onChange: changed,
    notice: (title, body, onClick) => showNotice(title, body, onClick),
  })
  welcomeUpdate()
})

/**
 * Once per version, after CalmOS updated itself: "Updated to 0.1.58 · See what's new", opening that
 * version's notes (UP-2). It waits until someone is at the computer and nothing holds CalmOS's news,
 * so an update installed while away is still told.
 */
function welcomeUpdate() {
  const current = app.getVersion()
  const seen = readJson<{ version?: string }>('version.json', {}).version ?? null
  const version = updatedTo(seen, current)
  const mark = () => writeJson('version.json', { version: current })
  if (seen !== current && !version) mark()
  if (!version) return
  const tryShow = () => {
    let away = false
    try {
      away = powerMonitor.getSystemIdleTime() > 60 || powerMonitor.getSystemIdleState(60) === 'locked'
    } catch {}
    if (away || quietHere()) return false
    mark()
    showNotice(`Updated to ${version}`, "See what's new", () => void shell.openExternal(releaseNotesUrl(version)), 'news')
    return true
  }
  setTimeout(() => {
    if (tryShow()) return
    const timer = setInterval(() => tryShow() && clearInterval(timer), 30_000)
  }, 5_000)
}
