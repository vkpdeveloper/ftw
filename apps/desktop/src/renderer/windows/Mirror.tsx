import {
  ArrowLeft01Icon,
  Cancel01Icon,
  DashboardSquare01Icon,
  Home01Icon,
  MinusSignIcon,
  Moon02Icon,
  MoreHorizontalIcon,
  Notification03Icon,
  PlusSignIcon,
  Search01Icon,
  Settings02Icon,
  SlidersHorizontalIcon,
  SquareIcon,
  SquareLock02Icon,
  Task01Icon,
  UserSwitchIcon,
  ViewOffIcon,
  ViewOffSlashIcon,
  VolumeHighIcon,
  VolumeMute02Icon,
  WifiDisconnected02Icon,
} from '@hugeicons/core-free-icons'
import { type CSSProperties, type HTMLAttributes, type MouseEvent, type RefObject, useEffect, useLayoutEffect, useRef, useState } from 'react'
import type { MirrorDo } from '../../shared/bridge'
import { MUTE_FEATURE, soundChip } from '../../shared/mirroraudio'
import { usePhoneSound } from '../lib/phonesound'
import { dragHandleRect, titleBeside } from '../../shared/mirrordrop'
import { DragHandle, DropOverlay, screenPng, SENDING_ROOM, SendingNote, useFileDrop, useShotDrag } from './MirrorDrop'
import {
  antennaBands,
  chromeFor,
  chromeLayout,
  continuousRadius,
  DEFAULT_MIRROR_PREFS,
  earpiece,
  fitScreen,
  frameLayout,
  lowLatencyNote,
  nextTurn,
  parseScreenSet,
  punchHole,
  sideKeys,
  streamTarget,
  turnedSize,
  worthAsking,
  type MirrorPrefs,
  type Rect,
  type SideKey,
  type SideKeyAction,
  type Size,
  type StreamTarget,
  type Turn,
} from '../../shared/mirrorframe'
import {
  frameShows,
  hasMore,
  isLauncherScreen,
  launcherMenuState,
  moreMenu,
  morePlacement,
  parseLauncherCaps,
  parseVolume,
  pillButtons,
  pillTip,
  volumeShare,
  type LauncherCaps,
  type LauncherTarget,
  type MoreMenu,
  type MoreScreen,
  type PillButton,
  type PillId,
  type Volume,
} from '../../shared/launcher'
import type { ControlNav, InputOp, ScreenStarted } from '../../shared/protocol'
import { DELAY_WIDTH, DELAY_WIDTH_RELAYED, delayChipText, DelayMeter, delayPlace, delayReadout, NO_DELAY, type DelayPress, type DelayStats } from '../../shared/delay'
import { diagnosticsRows, diagnosticsText, MirrorDiagnostics, NO_DIAGNOSTICS, parseScreenStats, routeLine, type DiagnosticsRow } from '../../shared/diagnostics'
import { CONNECT_HINT_MS, CONNECTING, hiddenNote, mirrorCover, offersTryAgain, offersUnlock, shownNote, tryAgainLabel, UNLOCK_LABEL, UNLOCK_LINE, WAKE_FEATURE, type HiddenNote, type MirrorStage, type VeilIcon } from '../../shared/screenstate'
import { advancedHeld, advancedKey, keyboardHelp, mirrorShortcut, type KeyHelpSection } from '../../shared/mirrormenu'
import { AccessUnitAssembler, avcCodecString, KeyFrameAsker, parameterSets, sameBytes } from '../../shared/video'
import { lowDelayAnnexB } from '../../shared/lowdelay'
import { mirrorAwake, mirrorHidden, PAUSE_AFTER_MS, shouldPauseMirror } from '../../shared/mirrorpause'
import { calm, request, RequestError, useHasFeature, usePush, useSnapshotPart } from '../lib/calm'
import { useInteractive } from '../lib/interactive'
import { changedTests, startTests, testSwitches } from '../../shared/mirrortests'
import { flatPath, framePoint, holdDelay, screenPoint, TouchOrder, TouchStream, unturnPath, WheelDrag, WheelGather, wheelMoves, wheelPixels, wheelSwipe, type TouchPoint, type WheelBatch } from '../lib/control'
import { InputBatch, legacySteps, repeats, typingKey } from '../lib/typing'
import { Icon } from '../ui/kit'
import { Tooltip, TooltipContent, TooltipProvider, TooltipTrigger } from '../ui/Tooltip'
import { KeyFieldView, useKeyField } from './KeyField'
import { TouchMark } from './touchmark'
import { PINCH_OLD_PHONE, usePinch } from './usepinch'
import './mirror.css'
import { RecordBadge, SavedNote, useRecording } from './recording'
import { usePictureRead } from './MirrorHold'
import { MirrorStatusBar } from './MirrorStatusBar'
import { parsePhoneBar, type PhoneBar } from '../../shared/statusbar'
import { PROTECTION_FEATURE, PROTECTION_LINE, PROTECTION_TITLE, phoneProtection, ProtectionHint, type PhoneProtection } from '../../shared/shareprotection'

// One window, one capture: StrictMode's second effect run must not ask the phone twice.
let starting: ReturnType<typeof request<'screen.start'>> | null = null
/** The stream last asked of the phone, so a resize asks again only for a real change. */
let asked: StreamTarget | null = null
/** Whether the low-latency encoder test mode was last asked of the phone. */
let encoderAsked = false
/** Whether the phone was last told the person is controlling it from here (interactive targets). */
let interactiveAsked = false
/** The other test switches as last asked of the phone (shared/mirrortests.ts). */
let testsAsked = testSwitches(DEFAULT_MIRROR_PREFS)

/** When the phone was last asked to share, and how long its first picture took to be drawn after (Copy stats). */
let askedAt = 0
let firstPictureMs: number | null = null

/** Asks the phone to share its screen, at a size that fits the window as it opens. */
function askToShare(): Promise<ScreenStarted> {
  askedAt = performance.now()
  firstPictureMs = null
  const target = streamTarget(fitScreen({ width: window.innerWidth, height: window.innerHeight }, UPRIGHT, chromeFor(true)), window.devicePixelRatio || 1)
  asked = target
  // Older phones read only maxSize; newer ones also turn the stream with the phone and take the bit rate.
  return calm
    .invoke('mirrorPrefs')
    .catch(() => DEFAULT_MIRROR_PREFS)
    .then((saved) => {
      encoderAsked = saved.lowLatency
      testsAsked = testSwitches(saved)
      return request('screen.start', {
        maxSize: target.maxSize,
        bitrate: target.bitrate,
        rotate: true,
        ...(saved.lowLatency ? { lowLatency: true } : {}),
        ...startTests(saved),
      })
    })
}

const MAC = navigator.platform.toLowerCase().includes('mac')

/** Until the phone says, a common phone shape. */
const UPRIGHT: Size = { width: 1080, height: 2400 }

/** The pill's icons; which buttons show, and what each does, is shared/launcher.ts. */
const PILL_ICON: Record<PillId, typeof Home01Icon> = {
  back: ArrowLeft01Icon,
  home: Home01Icon,
  recents: SquareIcon,
  notifications: Notification03Icon,
  quick_settings: DashboardSquare01Icon,
  apps: DashboardSquare01Icon,
  more: SlidersHorizontalIcon,
}

const MORE_ICON: Record<MoreScreen['screen'], typeof Home01Icon> = {
  search: Search01Icon,
  tasks: Task01Icon,
  settings: Settings02Icon,
}

/** The More menu's width, before the window narrows it. */
const MORE_WIDTH = 236

const VEIL_ICON: Record<VeilIcon, typeof Home01Icon> = {
  off: Moon02Icon,
  lock: SquareLock02Icon,
  hidden: ViewOffSlashIcon,
  stopped: ViewOffIcon,
  reconnecting: WifiDisconnected02Icon,
}

/** A continuous corner's radius for each px of a round one's; the page uses it where the system draws continuous corners. */
const SQUIRCLE_K = continuousRadius(1)

/** How long the connecting screen takes to fade into the picture, in ms; mirror.css fades it. */
const CONNECT_FADE_MS = 260

/** How often the last picture is kept, small, for the veil to blur when the phone stops showing it. */
const STILL_EVERY = 800
/** The kept picture's long side, in px: blurred, it needs no more. */
const STILL_LONG = 96

/**
 * The phone's screen in a phone: H.264 access units from the phone, decoded
 * with WebCodecs, drawn inside a frame the window is made of. When the phone
 * allows it (Control from computers), clicks, drags, the wheel and the
 * keyboard on the screen drive the phone too, and the frame shows that it
 * does, with a way to stop, outside the screen.
 */
export function Mirror() {
  const canvas = useRef<HTMLCanvasElement>(null)
  const screenEl = useRef<HTMLDivElement>(null)
  const deviceEl = useRef<HTMLDivElement>(null)
  const [stage, setStage] = useState<MirrorStage>({ kind: 'asking' })
  const [control, setControl] = useState(false)
  /** Control as the page last set it, read by events that arrive before the next render. */
  const controlNow = useRef(false)
  controlNow.current = control
  /** Control was stopped from here, not on the phone: a phone that lists controlResume gives it back on Take control. */
  const [stoppedHere, setStoppedHere] = useState(false)
  const canResume = useHasFeature('controlResume')
  /** The Keyboard and mouse card, from the menu. */
  const [keysOpen, setKeysOpen] = useState(false)
  /** Option (Mac) or Shift held now, for a menu the system opens on the frame (Windows and Linux). */
  const advancedDown = useRef(false)
  /** What the phone says while its screen can't be shown (off, app lock, one app out of sight); [shownNote] decides if it shows. */
  const [phoneNote, setPhoneNote] = useState<HiddenNote | null>(null)
  /** True once the first picture is drawn: the connecting screen gives way to it then. */
  const [pictured, setPictured] = useState(false)
  const drawn = useRef(false)
  /** Frames drawn so far, so the status bar check reads the picture only when it changed. */
  const frames = useRef(0)
  const [frame, setFrame] = useState<Size | null>(null)
  const [turn, setTurn] = useState<Turn>(0)
  const [prefs, setPrefs] = useState<MirrorPrefs>(DEFAULT_MIRROR_PREFS)
  /** The saved choices are in: Phone sound waits for them, so a sound turned off never starts. */
  const [prefsRead, setPrefsRead] = useState(false)
  const win = useWindowSize()
  const ratio = usePixelRatio()
  const pointerNear = usePointerNear()
  const focused = useWindowFocus()
  const [leaving, setLeaving] = useState(false)
  // Slices only: the snapshot changes many times a second during a transfer, and none of that is this window's.
  const phoneName = useSnapshotPart((s) => s.phone?.name)
  const phoneProfile = useSnapshotPart((s) => s.phone?.profile ?? null)
  const phoneDevice = useSnapshotPart((s) => s.phone?.device ?? null)
  const launcher = useHasFeature('launcher')
  const hasDevice = useHasFeature('device')
  const hasProfiles = useHasFeature('profiles')
  const soundOffered = useHasFeature('mirror.audio')
  /** The phone goes quiet while its sound plays here (mirror.audio.mute). */
  const muteOffered = useHasFeature(MUTE_FEATURE)
  /** The phone takes the keyboard's text, keys and shortcuts in one message (control.input). */
  const typing = useHasFeature('typing')
  /** The phone's launcher.caps: its home screen pages that open now. Null until it answers. */
  const [caps, setCaps] = useState<LauncherCaps | null>(null)
  const [moreOpen, setMoreOpen] = useState(false)
  const still = useRef<HTMLCanvasElement>(null)
  /** Two small copies of the picture, the older one kept for the veil, as the newest may already be the phone going dark. */
  const stills = useRef<{ older: HTMLCanvasElement; newer: HTMLCanvasElement; count: number } | null>(null)
  const [hasStill, setHasStill] = useState(false)
  const decoder = useRef<VideoDecoder | null>(null)
  const assembler = useRef(new AccessUnitAssembler())
  const config = useRef<Uint8Array | null>(null)
  const waitingForKey = useRef(true)
  /** Key frames go in with an SPS that says no frame waits to be reordered; off if a decoder fails on it before its first frame. */
  const lowDelay = useRef(true)
  /** Newer phones send a key frame when asked; older ones are waited for. */
  const keys = useRef<KeyFrameAsker | null>(null)
  /** False once the phone said it does not know screen.set (an older phone). */
  const canSet = useRef(true)
  /** Newer phones move a finger as the pointer moves (control.touch); older ones replay each touch once the button comes up. */
  const canTouch = useRef(false)
  /** Newer phones switch the low-latency encoder test mode on and off during a share (lowLatency in the screen.start reply). */
  const canEncoder = useRef(false)
  /** False once the phone left `paused` out of its screen.set reply: it can't pause the picture. */
  const canPause = useRef(true)
  /** The phone was asked to pause the picture, and has not been asked to go on yet. */
  const pausedAsked = useRef(false)
  /** Which way the next change of shape turns: set by a manual turn; the phone's own turn guesses. */
  const turnFrom = useRef<number | null>(null)
  const [note, say] = useNote()
  /** Times clicks while the delay readout shows; null, and nothing timed, while it doesn't. */
  const meter = useRef<DelayMeter | null>(null)
  const [delay, setDelay] = useState<DelayStats>(NO_DELAY)
  /** Over Tailscale through a relay server, noted beside the delay. */
  const relayed = useSnapshotPart((s) => s.phone?.relayed === true)
  /** How the session runs, for the diagnostics panel. */
  const route = useSnapshotPart((s) => routeLine(s.phone?.path, s.phone ?? {}))
  /** The numbers behind the readout, for its panel and Copy delay stats; null while the readout doesn't show. */
  const diag = useRef<MirrorDiagnostics | null>(null)
  const [diagOpen, setDiagOpen] = useState(false)
  const [diagShot, setDiagShot] = useState(NO_DIAGNOSTICS)

  const live = stage.kind === 'live'
  // A recording keeps going through a short reconnect; it holds the last picture meanwhile.
  const recording = useRecording(canvas, live || stage.kind === 'reconnecting', turn, say)
  const chrome = chromeFor(prefs.framed)
  const shown = turnedSize(frame ?? UPRIGHT, turn)
  const layout = frameLayout(win, shown, chrome)
  const { device, screen, bezel, rail, radius, landscape } = layout
  // One small read of the picture, at most twice a second, serves both checks below.
  const read = usePictureRead(canvas, frames, live && pictured)
  // A picture gone fully black shows the last good one for a while; the phone's one_app note waits for black too.
  const picture = read.picture
  const hidden = shownNote(phoneNote, picture)
  const cover = mirrorCover(stage, hidden, pictured)
  const veil = cover?.kind === 'note' ? cover.note : null
  // Unlock over a screen that is off: the phone turns its screen on and brings up its own unlock step (screen.wake).
  const canWake = useHasFeature(WAKE_FEATURE)
  const unlockShown = offersUnlock(veil, stage, canWake)
  const unlocking = useRef(false)
  const connecting = cover?.kind === 'connecting'
  // A blank top where the phone's status bar should be gets one drawn over it: upright and live only.
  const topOn = live && pictured && !veil && turn === 0 && !landscape
  read.wantTop.current = topOn
  const topStrip = { blank: topOn && read.top.blank, look: read.top.look }
  /** What the phone's own status bar shows, from phones that send it during the share (mirror.statusBar). */
  const [phoneBar, setPhoneBar] = useState<PhoneBar | null>(null)
  // A note that points to the phone's Developer options switch when notifications black out the picture (shared/shareprotection.ts).
  const protectionListed = useHasFeature(PROTECTION_FEATURE)
  const listedNow = useRef(protectionListed)
  listedNow.current = protectionListed
  /** What the phone said in its share reply; null until it answers. */
  const [protection, setProtection] = useState<PhoneProtection | null>(null)
  /** The kept picture stood in for a black one at least once in this share. */
  const [heldOnce, setHeldOnce] = useState(false)
  const [hintClosed, setHintClosed] = useState(false)
  const protectionHint = useRef(new ProtectionHint())
  useEffect(() => {
    if (live && picture.held) setHeldOnce(true)
  }, [live, picture.held])
  const showProtection =
    protection !== null &&
    protectionHint.current.next({ phone: protection, heldOnce, closed: hintClosed, neverAgain: !prefs.protectionHint }, live && pictured && prefsRead && !veil)
  const hint = useLater(cover?.kind === 'connecting' && cover.asking, CONNECT_HINT_MS)
  // Drag and drop: files dropped on the window go to the phone; the handle beside Options drags
  // the screen out as a PNG, never while a note covers it, as what the note hides stays hidden.
  // The screen itself never drags out.
  const shot = useShotDrag(() => takePng(), live && !veil, say)
  const drop = useFileDrop(say, shot.out)

  // What the home screen can open now; a profile can hide Notifications or Tasks, so again when it changes.
  const profileId = phoneProfile?.id
  const loadCaps = () => {
    request('launcher.caps', {}).then(
      (reply) => setCaps(parseLauncherCaps(reply)),
      () => {},
    )
  }
  useEffect(() => {
    if (!live || !launcher) return setCaps(null)
    loadCaps()
  }, [live, launcher, profileId])

  const more = moreMenu({
    launcher: live && launcher,
    caps,
    device: hasDevice ? phoneDevice : null,
    profile: hasProfiles ? phoneProfile : null,
  })
  const pill = live ? pillButtons({ control, launcher, caps, more: hasMore(more) }) : []
  const phoneSound = usePhoneSound({
    live,
    offered: soundOffered,
    muteOffered,
    ready: prefsRead,
    on: prefs.sound,
    mutePhone: prefs.mutePhone,
    level: prefs.soundLevel,
    say,
  })

  const noteFrame = (width: number, height: number) => {
    setFrame((now) => (now && now.width === width && now.height === height ? now : { width, height }))
  }

  useEffect(() => {
    document.title = 'Phone screen'
    calm.invoke('mirrorPrefs').then(
      (saved) => {
        setPrefs(saved)
        setPrefsRead(true)
      },
      () => setPrefsRead(true),
    )
  }, [])

  /** Counts the asks to share: only the newest one's answer counts, and none once the window closed. */
  const askCount = useRef(0)
  /** An ask to share waits on the phone: Try again does nothing meanwhile. */
  const askWaits = useRef(false)
  const follow = (share: Promise<ScreenStarted>) => {
    const mine = ++askCount.current
    askWaits.current = true
    share
      .then((started) => {
        if (mine !== askCount.current) return
        askWaits.current = false
        begin(started)
        const encoderNote = lowLatencyNote(encoderAsked, started)
        if (encoderNote) say(encoderNote, true)
      })
      .catch((e: unknown) => {
        if (mine !== askCount.current) return
        askWaits.current = false
        setStage({ kind: 'ended', reason: e instanceof RequestError && e.code === 'denied' ? 'denied' : 'failed' })
      })
  }

  useEffect(() => {
    starting ??= askToShare()
    follow(starting)
    return () => {
      askCount.current++
      decoder.current?.close()
    }
  }, [])

  /** Turns the phone's screen on and brings up its own unlock step; the picture comes back once the phone shows its screen. */
  const unlock = () => {
    if (unlocking.current) return
    unlocking.current = true
    request('screen.wake', {})
      .catch((error: unknown) => say(error instanceof RequestError ? error.message : "The phone didn't turn its screen on."))
      .finally(() => {
        unlocking.current = false
      })
  }

  /** Asks the phone again after it said no or could not share, from a clean start as the window opens. */
  const tryAgain = () => {
    if (!offersTryAgain(stage) || askWaits.current) return
    // A phone that is off or locked can't show its share prompt; turn it on first, and the prompt follows.
    if (canWake) request('screen.wake', {}).catch(() => undefined)
    assembler.current = new AccessUnitAssembler()
    if (decoder.current && decoder.current.state !== 'closed') decoder.current.close()
    decoder.current = null
    config.current = null
    waitingForKey.current = true
    lowDelay.current = true
    keys.current = null
    canSet.current = true
    canPause.current = true
    pausedAsked.current = false
    drawn.current = false
    stills.current = null
    protectionHint.current.reset()
    setPictured(false)
    setHasStill(false)
    setPhoneNote(null)
    setPhoneBar(null)
    setProtection(null)
    setHeldOnce(false)
    setHintClosed(false)
    setControl(false)
    setStoppedHere(false)
    setStage({ kind: 'asking' })
    starting = askToShare()
    follow(starting)
  }

  // The window takes the phone's shape: upright, turned, or turned by hand.
  useEffect(() => {
    void calm.invoke('mirrorLayout', frame, turn)
  }, [frame?.width, frame?.height, turn])

  // A sharp stream for the window as it is now, and no more: again after a resize, a move to another display, or a turn.
  useEffect(() => {
    if (!live || !canSet.current) return
    const target = streamTarget(screen, ratio)
    if (!worthAsking(asked, target)) return
    const timer = setTimeout(() => {
      asked = target
      request('screen.set', { maxSize: target.maxSize, bitrate: target.bitrate }).then(understood, unsupported)
    }, 500)
    return () => clearTimeout(timer)
  }, [live, screen.width, screen.height, ratio])

  // While the person works the phone from here, a phone that can keeps less video waiting; back when idle or away.
  const canInteractive = useHasFeature('interactiveVideo')
  const interacting = useInteractive(screenEl, live && control && canInteractive)
  useEffect(() => {
    if (!live || !canInteractive || !canSet.current || interacting === interactiveAsked) return
    interactiveAsked = interacting
    request('screen.set', { interactive: interacting }).then(understood, unsupported)
  }, [live, canInteractive, interacting])

  // Out of sight, the phone stops sending the picture, unless it is being recorded; its sound plays on.
  const [windowShown, setWindowShown] = useState(true)
  const [pageVisibility, setPageVisibility] = useState(document.visibilityState)
  useEffect(() => {
    const changed = () => setPageVisibility(document.visibilityState)
    document.addEventListener('visibilitychange', changed)
    return () => document.removeEventListener('visibilitychange', changed)
  }, [])
  const pause = shouldPauseMirror({ live, hidden: mirrorHidden(windowShown, pageVisibility), recording: recording.on })

  // Keep the phone awake while this computer controls it, when chosen; out of sight it may sleep, after the same short wait as the pause.
  const awake = mirrorAwake(prefs.awake, pause)
  useEffect(() => {
    if (!live || !control || !canSet.current) return
    const ask = () => request('screen.set', { awake }).then(understood, unsupported)
    if (awake || !prefs.awake) {
      ask()
      return
    }
    const timer = setTimeout(ask, PAUSE_AFTER_MS)
    return () => clearTimeout(timer)
  }, [live, control, awake, prefs.awake])

  useEffect(() => {
    if (!live) {
      pausedAsked.current = false
      return
    }
    if (!canSet.current || !canPause.current) return
    if (!pause) {
      if (!pausedAsked.current) return
      pausedAsked.current = false
      request('screen.set', { paused: false }).then(understood, unsupported)
      return
    }
    const timer = setTimeout(() => {
      pausedAsked.current = true
      request('screen.set', { paused: true }).then((reply) => {
        // An older phone leaves `paused` out and keeps sending: not asked again.
        if (reply.paused !== true) {
          canPause.current = false
          pausedAsked.current = false
        }
        understood(reply)
      }, unsupported)
    }, PAUSE_AFTER_MS)
    return () => clearTimeout(timer)
  }, [live, pause])

  // The delay readout times clicks only while it shows.
  const timing = live && prefs.delay
  useEffect(() => {
    if (!timing) return
    const d = new MirrorDiagnostics()
    diag.current = d
    meter.current = new DelayMeter(
      setDelay,
      undefined,
      (total, idle) => d.clicks.add(total, idle),
      (link, awake) => d.links.add(link, awake),
    )
    // Any input marks the window busy, so the next click after a rest is a first tap after idle.
    const input = (e: Event) => meter.current?.input(e.timeStamp)
    window.addEventListener('keydown', input, true)
    window.addEventListener('wheel', input, { capture: true, passive: true })
    // After the screen's own handler, which times a press itself.
    window.addEventListener('pointerdown', input)
    return () => {
      window.removeEventListener('keydown', input, true)
      window.removeEventListener('wheel', input, true)
      window.removeEventListener('pointerdown', input)
      meter.current = null
      diag.current = null
      setDelay(NO_DELAY)
      setDiagOpen(false)
      setDiagShot(NO_DIAGNOSTICS)
    }
  }, [timing])

  // Home's phone card shows the delay too; main lets it through at most once a second.
  const delayMs = timing ? delay.total : null
  useEffect(() => void calm.invoke('mirrorDelay', delayMs), [delayMs])

  // A newer phone sends its encoder's numbers while the readout shows; an older one leaves `stats` out of the reply.
  useEffect(() => {
    if (!timing) return
    if (!canSet.current) return diag.current?.phoneSupport(false)
    request('screen.set', { stats: true }).then(
      (reply) => diag.current?.phoneSupport(reply.stats === true),
      unsupported,
    )
    return () => void request('screen.set', { stats: false }).catch(() => {})
  }, [timing])

  // The panel's numbers, once a second while it is open.
  useEffect(() => {
    if (!diagOpen) return
    const read = () => diag.current && setDiagShot(diag.current.snapshot(performance.now()))
    read()
    const timer = setInterval(read, 1000)
    return () => clearInterval(timer)
  }, [diagOpen])

  /** The panel's numbers as plain text, for pasting. */
  const copyStats = () => {
    const d = diag.current
    if (!d) return say('Turn on Show delay to time the mirror first.')
    const now = d.snapshot(performance.now())
    const first = firstPictureMs === null ? '' : `\nFirst picture after asking: ${Math.round(firstPictureMs)} ms (counts any OK on the phone)`
    const text = diagnosticsText(diagnosticsRows(now, delay, route), now.phone.support) + first
    // The Search or ask bar's own timings follow, when it has been used (shared/bartiming.ts), then the AI agents' phone calls
    // (main/mcp/timings.ts) and how long the link took to come up (shared/linktiming.ts).
    const block = (name: 'barStats' | 'agentStats' | 'linkStats') => calm.invoke(name).catch(() => '')
    Promise.all([block('barStats'), block('agentStats'), block('linkStats')])
      .then((blocks) => navigator.clipboard.writeText([text, ...blocks.filter(Boolean)].join('\n\n')))
      .then(
      () => say('Delay stats copied'),
      () => say('The stats could not be copied'),
    )
  }

  // The low-latency encoder test mode, switched from the menu during a share: the phone restarts its encoder.
  useEffect(() => {
    if (!live || prefs.lowLatency === encoderAsked) return
    encoderAsked = prefs.lowLatency
    if (!canEncoder.current || !canSet.current) {
      // An older phone: the note says why nothing changes.
      const why = lowLatencyNote(prefs.lowLatency, null)
      if (why) say(why, true)
      return
    }
    request('screen.set', { lowLatency: prefs.lowLatency }).then(understood, unsupported)
  }, [live, prefs.lowLatency])

  // The other test switches, from the menu during a share; only a phone that lists mirrorTests offers them.
  const canTests = useHasFeature('mirrorTests')
  useEffect(() => {
    if (!live || !prefsRead) return
    const change = changedTests(testsAsked, prefs)
    if (!change) return
    testsAsked = testSwitches(prefs)
    if (!canTests || !canSet.current) return
    request('screen.set', change).then(understood, unsupported)
  }, [live, prefsRead, prefs.frameRate60, prefs.threadBoost, prefs.thermal])

  // A small copy of the picture now and then while it shows, for the veil to blur. A black picture is not kept, and an unchanged one is not copied again.
  const veiled = veil !== null
  useEffect(() => {
    if (!live || veiled) return
    let seen = -1
    const timer = setInterval(() => {
      const el = canvas.current
      if (!el || el.width < 2 || el.height < 2 || picture.blackNow.current || frames.current === seen) return
      seen = frames.current
      const pair = (stills.current ??= { older: document.createElement('canvas'), newer: document.createElement('canvas'), count: 0 })
      const k = STILL_LONG / Math.max(el.width, el.height)
      // The newer copy becomes the older; the older one, free now, takes the picture.
      const next = pair.older
      pair.older = pair.newer
      pair.newer = next
      next.width = Math.max(1, Math.round(el.width * k))
      next.height = Math.max(1, Math.round(el.height * k))
      next.getContext('2d')?.drawImage(el, 0, 0, next.width, next.height)
      pair.count++
    }, STILL_EVERY)
    return () => clearInterval(timer)
  }, [live, veiled])

  // As the veil comes up it takes the kept picture, once; blurring a still costs nothing per frame.
  useLayoutEffect(() => {
    if (!veiled) return
    const pair = stills.current
    const from = pair && pair.count > 0 ? (pair.count > 1 ? pair.older : pair.newer) : null
    const el = still.current
    if (!el || !from) return setHasStill(false)
    el.width = from.width
    el.height = from.height
    el.getContext('2d')?.drawImage(from, 0, 0)
    setHasStill(true)
  }, [veiled])

  /** The phone's answer to screen.start, or to screen.resume after a drop: the stream it sends and what it offers. */
  function begin(started: ScreenStarted) {
    const el = canvas.current
    // Setting a size clears the canvas, even the same size: a first frame drawn already stays.
    if (el && (el.width !== started.width || el.height !== started.height)) {
      el.width = started.width
      el.height = started.height
    }
    noteFrame(started.width, started.height)
    // A taken-back share that says nothing keeps what the phone said before.
    setProtection((was) => phoneProtection(started.protection, listedNow.current, was))
    keys.current =
      started.keyFrames === true
        ? new KeyFrameAsker(() => {
            diag.current?.askedKey()
            void request('screen.key', {}).catch(() => {})
          })
        : null
    canTouch.current = started.touch === true
    canEncoder.current = typeof started.lowLatency === 'boolean'
    setStage({ kind: 'live' })
    setControl(started.control === true)
    // A share taken back after a drop keeps Take control if control was stopped from here.
    if (started.control === true) setStoppedHere(false)
  }

  function unsupported(e: unknown) {
    if (e instanceof RequestError && e.code === 'unsupported') canSet.current = false
  }

  /** A phone whose screen.set reply has no frame size is not one to keep asking. */
  function understood(reply: unknown) {
    if (!parseScreenSet(reply)) canSet.current = false
  }

  // The frame turns into its new shape, the way the phone turned.
  useLayoutEffect(() => {
    const was = deviceEl.current?.dataset.landscape
    if (deviceEl.current) deviceEl.current.dataset.landscape = String(landscape)
    if (was === undefined || was === String(landscape)) return
    const from = turnFrom.current ?? (landscape ? 90 : -90)
    turnFrom.current = null
    const el = deviceEl.current
    if (!el || window.matchMedia('(prefers-reduced-motion: reduce)').matches) return
    const k = Math.min(device.width, device.height) / Math.max(device.width, device.height)
    el.animate([{ transform: `rotate(${from}deg) scale(${k})` }, { transform: 'none' }], { duration: 420, easing: 'cubic-bezier(0.2, 0.8, 0.2, 1)' })
  }, [landscape])

  const ensureDecoder = (codec: string) => {
    if (decoder.current && decoder.current.state !== 'closed') return decoder.current
    const ctx = canvas.current?.getContext('2d', { desynchronized: true, alpha: false })
    let shown = false
    const d = new VideoDecoder({
      output: (picture) => {
        shown = true
        const el = canvas.current
        if (el && ctx) {
          if (el.width !== picture.displayWidth || el.height !== picture.displayHeight) {
            el.width = picture.displayWidth
            el.height = picture.displayHeight
            noteFrame(picture.displayWidth, picture.displayHeight)
          }
          ctx.drawImage(picture, 0, 0)
          frames.current++
          const at = performance.now()
          meter.current?.drawn(picture.timestamp, at)
          diag.current?.decoded(at)
          recording.frame(el)
          if (!drawn.current) {
            drawn.current = true
            setPictured(true)
            if (firstPictureMs === null) firstPictureMs = at - askedAt
          }
        }
        picture.close()
      },
      error: () => {
        // Failed before showing anything: go on with the phone's own SPS, untouched.
        if (!shown) lowDelay.current = false
        // A broken frame: drop the decoder and start again from a key frame.
        decoder.current = null
        waitingForKey.current = true
        keys.current?.ask()
      },
    })
    // No description: the stream is Annex-B, with SPS/PPS sent in band before key frames.
    d.configure({ codec, optimizeForLatency: true })
    decoder.current = d
    return d
  }

  const stopControl = () => {
    controlNow.current = false
    setControl(false)
    setStoppedHere(true)
    request('control.stop', {}).catch((e: unknown) => {
      if (e instanceof RequestError && e.code === 'unsupported') say('Control is off here. Tap the pill on the phone to clear it there too.')
    })
  }

  /** Control back after it was stopped from here, for the same share: the phone names this computer in its notification again. */
  const takeControl = () => {
    if (!live || control || !stoppedHere || !canResume) return
    request('control.resume', {}).then(
      (reply) => {
        if (reply.control !== true) return say('The phone shares its screen view only right now.')
        setStoppedHere(false)
        setControl(true)
      },
      (e: unknown) => {
        // Stopped on the phone, or control turned off there: only a new share brings it back.
        if (e instanceof RequestError && e.code === 'denied') setStoppedHere(false)
        failed(e)
      },
    )
  }

  /** The picture as shown, as PNG bytes; null until it is live. */
  const takePng = () => (stage.kind === 'live' ? screenPng(canvas.current, turn) : Promise.resolve(null))

  const shoot = async (copy: boolean) => {
    if (!canvas.current || stage.kind !== 'live') return
    const png = await takePng()
    const ok = png ? await calm.invoke('mirrorShot', png, copy) : false
    if (!ok) say(copy ? 'The screenshot could not be copied.' : 'The screenshot could not be saved.')
  }
  const shootRef = useRef(shoot)
  shootRef.current = shoot

  const openMenu = (at?: { x: number; y: number }, held = advancedDown.current) => {
    setMoreOpen(false)
    const offered = live && launcher ? launcherMenuState(pill, more) : undefined
    void calm.invoke(
      'mirrorMenu',
      {
        live,
        control,
        turned: turn !== 0,
        sound: live && soundOffered,
        mute: muteOffered,
        muteUnsupported: phoneSound.mute === 'unsupported',
        recording: recording.on,
        phone: offered,
        tests: canTests,
        takeControl: live && !control && stoppedHere && canResume,
        advanced: held,
      },
      at,
    )
  }

  /** What the phone said when it could not do something, or a plain line. */
  const failed = (e: unknown) => say(e instanceof RequestError && e.message ? e.message : 'The phone could not do that')

  const openScreen = (screen: LauncherTarget) => {
    setMoreOpen(false)
    request('launcher.open', { screen }).then(
      () => {
        if (screen === 'dnd_access') say('Allow Do not disturb on the phone, then try again.')
      },
      failed,
    )
  }

  const toggleDnd = () => {
    const dnd = more.dnd
    if (!dnd) return
    if (!dnd.allowed) return openScreen('dnd_access')
    request('dnd.set', { on: !dnd.on }).catch(failed)
  }

  const switchProfile = (id: string) => {
    if (!more.profile?.profiles.some((p) => p.id === id) || more.profile.id === id) return
    request('profile.set', { profileId: id }).catch(failed)
  }

  const pressPill = (button: PillButton) => {
    const run = button.run
    if (run.kind === 'nav') return controls.nav(run.action)
    if (run.kind === 'open') return openScreen(run.screen)
    if (!moreOpen) loadCaps()
    setMoreOpen((open) => !open)
  }

  const run = (what: MirrorDo) => {
    switch (what) {
      case 'rotate':
        turnFrom.current = -90
        setTurn((t) => nextTurn(t))
        return
      case 'unrotate':
        turnFrom.current = 90
        setTurn(0)
        return
      case 'save':
      case 'copy':
        void shoot(what === 'copy')
        return
      case 'stats':
        copyStats()
        return
      case 'stop':
        stopControl()
        return
      case 'take':
        takeControl()
        return
      case 'keys':
        setMoreOpen(false)
        setKeysOpen(true)
        return
      case 'menu':
        openMenu()
        return
      case 'leave':
        setLeaving(true)
        return
      case 'dnd':
        toggleDnd()
        return
    }
    if (what.startsWith('open:')) {
      const screen = what.slice('open:'.length)
      if (isLauncherScreen(screen)) openScreen(screen)
    } else if (what.startsWith('profile:')) {
      switchProfile(what.slice('profile:'.length))
    }
  }

  usePush((event) => {
    if (event.type === 'mirrorPrefs') return setPrefs(event.prefs)
    if (event.type === 'mirrorShown') return setWindowShown(event.shown)
    if (event.type === 'mirrorDo') return run(event.what)
    if (event.type === 'videoStop') {
      setStage({ kind: 'ended', reason: 'stopped' })
      setControl(false)
      setStoppedHere(false)
      setPhoneNote(null)
      setPhoneBar(null)
      return
    }
    // The connection dropped: no input goes out, and the picture waits under a note until the share is taken back.
    if (event.type === 'mirrorReconnecting') {
      setStage({ kind: 'reconnecting' })
      setControl(false)
      setPhoneNote(null)
      return
    }
    // Taken back on a new stream: it starts with new parameter sets and a key frame, so the decoder starts afresh.
    if (event.type === 'mirrorResumed') {
      assembler.current = new AccessUnitAssembler()
      if (decoder.current && decoder.current.state !== 'closed') decoder.current.close()
      decoder.current = null
      config.current = null
      waitingForKey.current = true
      begin(event.started)
      return
    }
    if (event.type === 'screenState') {
      setPhoneNote(hiddenNote(event))
      return
    }
    if (event.type === 'controlState') {
      // Stopped on the phone while this computer controlled it: that holds until a new share.
      if (!event.on && controlNow.current) setStoppedHere(false)
      setControl(event.on)
      return
    }
    if (event.type === 'statusBar') {
      setPhoneBar((previous) => parsePhoneBar(event.state, previous))
      return
    }
    if (event.type === 'screenStats') {
      const stats = parseScreenStats(event.stats)
      if (stats) diag.current?.phoneStats(stats, performance.now())
      return
    }
    if (event.type !== 'video') return
    diag.current?.received(event.chunk.byteLength, performance.now())
    for (const unit of assembler.current.push(event.chunk)) {
      if (unit.config) {
        const sets = parameterSets(unit.data)
        // New parameter sets: the phone turned or changed size. A fresh decoder takes the new shape.
        if (sets && config.current && !sameBytes(sets, config.current)) {
          if (decoder.current && decoder.current.state !== 'closed') decoder.current.close()
          decoder.current = null
          waitingForKey.current = true
        }
        config.current = sets ?? config.current
        if (!unit.key) continue
      }
      if (!config.current) continue
      if (waitingForKey.current && !unit.key) {
        diag.current?.skip()
        keys.current?.ask()
        continue
      }
      const codec = avcCodecString(config.current)
      if (!codec) continue
      const d = ensureDecoder(codec)
      // Behind: skip to a key frame instead of building latency; a skipped delta would smear the picture until then.
      if (d.decodeQueueSize > 6 && !unit.key) {
        diag.current?.skip()
        waitingForKey.current = true
        keys.current?.ask()
        continue
      }
      let data = unit.data
      if (unit.key && !unit.config) {
        data = new Uint8Array(config.current.length + unit.data.length)
        data.set(config.current)
        data.set(unit.data, config.current.length)
      }
      if (unit.key && lowDelay.current) data = lowDelayAnnexB(data)
      waitingForKey.current = false
      if (meter.current) meter.current.arrived(unit.ptsUs, performance.now())
      d.decode(new EncodedVideoChunk({ type: unit.key ? 'key' : 'delta', timestamp: unit.ptsUs, data }))
      diag.current?.queued(d.decodeQueueSize, performance.now())
    }
  })

  // The window's shortcuts, in both modes (shared/mirrormenu.ts): save and copy a screenshot, rotate, Always on top.
  const runRef = useRef(run)
  runRef.current = run
  const liveNow = useRef(live)
  liveNow.current = live
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      const shortcut = mirrorShortcut(e, MAC)
      if (!shortcut) return
      e.preventDefault()
      if (e.repeat) return
      if (shortcut === 'save' || shortcut === 'copy') void shootRef.current(shortcut === 'copy')
      else if (shortcut === 'rotate') {
        if (liveNow.current) runRef.current('rotate')
      } else void calm.invoke('mirrorOnTop')
    }
    // Option or Shift, followed for a menu the system opens on the frame; let go when the window loses focus.
    const held = (e: KeyboardEvent) => {
      if (e.key === advancedKey(MAC)) advancedDown.current = e.type === 'keydown'
    }
    const letGo = () => {
      advancedDown.current = false
    }
    window.addEventListener('keydown', onKey)
    window.addEventListener('keydown', held, true)
    window.addEventListener('keyup', held, true)
    window.addEventListener('blur', letGo)
    return () => {
      window.removeEventListener('keydown', onKey)
      window.removeEventListener('keydown', held, true)
      window.removeEventListener('keyup', held, true)
      window.removeEventListener('blur', letGo)
    }
  }, [])

  const canPinch = useHasFeature('pinch')
  const controls = useControl(screenEl, turn, live && control, () => setControl(false), say, canTouch, meter, typing, canPinch)

  const quarter = turn === 90 || turn === 270
  const canvasBox = { width: quarter ? screen.height : screen.width, height: quarter ? screen.width : screen.height }
  const canvasStyle: CSSProperties = {
    width: canvasBox.width,
    height: canvasBox.height,
    left: (screen.width - canvasBox.width) / 2,
    top: (screen.height - canvasBox.height) / 2,
    transform: turn ? `rotate(${turn}deg)` : undefined,
  }
  const hole = punchHole(screen, landscape)
  const noteTop = landscape ? 10 : hole.y + hole.height + 10
  // Notes sit under the copying card while one shows.
  const notesTop = drop.progress ? noteTop + SENDING_ROOM : noteTop
  const ui = chromeLayout(win, layout, chrome, MAC, Math.max(1, pill.length))
  const handleBox = dragHandleRect(ui.options, MAC)
  const besideHandle = live ? titleBeside(ui.title, handleBox) : ui.title
  // The speaker button goes past the drag handle, toward the middle.
  const soundShown = live && soundOffered
  const chips = soundChip(handleBox, besideHandle, MAC)
  const titleBox = soundShown ? chips.title : besideHandle
  // Connecting looks like the phone's own screen, so the controls wait for the pointer; once the share is over they stay.
  const shows = frameShows({
    pointerNear,
    ended: stage.kind === 'ended',
    moreOpen,
    moreButton: live && pill.some((b) => b.run.kind === 'more'),
  })
  const showUi = shows.controls
  const moreShown = shows.more
  const morePlace = morePlacement(win, ui.nav.y, ui.nav.x + ui.nav.width, MORE_WIDTH)
  const chipPlace = delayPlace(win, ui.nav, relayed ? DELAY_WIDTH_RELAYED : DELAY_WIDTH)
  const name = phoneName?.trim() || 'Phone screen'

  const pressKey =
    live && control
      ? (action: SideKeyAction, held: boolean) =>
          controls.nav(action, {
            held,
            done: action === 'lock' ? () => say('Phone locked. Unlock it on the phone to control it again.') : undefined,
          })
      : null

  return (
    <TooltipProvider delayDuration={400}>
      <div
        className="mf"
        data-show={showUi}
        data-focused={focused}
        data-leaving={leaving}
        style={{ '--mf-sq': SQUIRCLE_K } as CSSProperties}
        onContextMenu={(e) => {
          e.preventDefault()
          openMenu({ x: e.clientX, y: e.clientY }, advancedHeld(e, MAC))
        }}
        {...drop.zone}
      >
        <div className="mf-stage" style={{ transformOrigin: `${device.x + device.width / 2}px ${device.y + device.height / 2}px` }}>
          <div data-frame-ui className="mf-top">
            <div className="mf-fade absolute" style={box(ui.close)}>
              <FrameButton label="Stop showing phone screen" icon={Cancel01Icon} size={ui.close.width} side="bottom" onClick={() => void calm.invoke('closeWindow')} />
            </div>
            <div className="mf-fade absolute" style={box(ui.options)}>
              <FrameButton
                label="Options"
                icon={MoreHorizontalIcon}
                size={ui.options.width}
                side="bottom"
                onClick={(e) => {
                  const r = e.currentTarget.getBoundingClientRect()
                  openMenu({ x: r.left, y: r.bottom + 6 }, advancedHeld(e, MAC))
                }}
              />
            </div>
            {soundShown ? (
              <div className="mf-fade absolute" style={box(chips.sound)}>
                <FrameButton
                  label={prefs.sound ? 'Stop playing phone audio here' : 'Play phone audio here'}
                  icon={prefs.sound ? VolumeHighIcon : VolumeMute02Icon}
                  size={chips.sound.width}
                  side="bottom"
                  onClick={() => void calm.invoke('mirrorSound', !prefs.sound)}
                />
              </div>
            ) : null}
            {live ? (
              <div className="mf-fade absolute" style={box(handleBox)}>
                <DragHandle
                  size={handleBox.width}
                  props={shot.handle}
                  onClick={() => {
                    if (shot.wasClick()) void shoot(false)
                  }}
                />
              </div>
            ) : null}
            <div className="absolute flex items-center justify-center gap-1.5" style={box(titleBox)}>
              {recording.on ? <RecordBadge elapsed={recording.elapsed} onStop={recording.toggle} /> : null}
              {live && control ? (
                <ControlPill narrow={recording.on || titleBox.width < 150} onStop={stopControl} />
              ) : recording.on ? null : (
                <div className="mf-fade mf-title">
                  <span className="mf-name">{name}</span>
                  {live && stoppedHere && canResume ? (
                    <Tooltip>
                      <TooltipTrigger asChild>
                        <button type="button" className="mf-take" onClick={takeControl}>
                          Take control
                        </button>
                      </TooltipTrigger>
                      <TooltipContent side="bottom">Tap and type on the phone from here again</TooltipContent>
                    </Tooltip>
                  ) : live ? (
                    <span className="mf-quiet">View only</span>
                  ) : null}
                </div>
              )}
            </div>
          </div>

          <div
            ref={deviceEl}
            className="mf-phone"
            data-framed={prefs.framed}
            style={
              {
                left: device.x,
                top: device.y,
                width: device.width,
                height: device.height,
                '--mf-r': `${radius + bezel}px`,
                '--mf-rail': `${rail}px`,
              } as CSSProperties
            }
          >
            <div className="mf-shadow" aria-hidden />
            {prefs.framed ? <PhoneBody device={device} bezel={bezel} rail={rail} landscape={landscape} press={pressKey} /> : null}
            <div
              ref={screenEl}
              className={`mf-screen ${live && control ? 'cursor-pointer touch-none' : ''}`}
              style={
                {
                  left: screen.x,
                  top: screen.y,
                  width: screen.width,
                  height: screen.height,
                  '--mf-r': `${radius}px`,
                  '--mf-s': `${Math.min(screen.width, screen.height)}px`,
                } as CSSProperties
              }
              {...controls.screen}
              draggable={false}
              onDragStart={(e) => e.preventDefault()}
            >
              <canvas ref={canvas} className={live && !veil ? '' : 'invisible'} style={canvasStyle} draggable={false} />
              <canvas ref={picture.hold} className="mf-hold" data-on={live && !veil && picture.held} style={canvasStyle} draggable={false} aria-hidden />
              {topStrip.blank ? <MirrorStatusBar screen={screen} hole={hole} look={topStrip.look} phone={phoneBar} /> : null}
              <Connecting shown={connecting} name={phoneName?.trim() || CONNECTING.anyPhone} hint={hint} />
              {veil ? (
                <div className="mf-veil" role="status" aria-live="polite">
                  <Silk still />
                  <canvas ref={still} className="mf-still" draggable={false} data-has={hasStill} style={{ ...canvasStyle, transform: `${turn ? `rotate(${turn}deg) ` : ''}scale(1.18)` }} />
                  <div className="mf-veil-note">
                    <span className="mf-veil-icon" aria-hidden>
                      <Icon icon={VEIL_ICON[veil.icon]} size={20} strokeWidth={1.6} />
                    </span>
                    <p className="mf-veil-title">{veil.title}</p>
                    {unlockShown ? <p className="mf-veil-line">{UNLOCK_LINE}</p> : veil.line ? <p className="mf-veil-line">{veil.line}</p> : null}
                    {offersTryAgain(stage) ? <TryAgainButton label={tryAgainLabel(stage)} onPress={tryAgain} /> : null}
                    {unlockShown ? <TryAgainButton label={UNLOCK_LABEL} onPress={unlock} /> : null}
                  </div>
                </div>
              ) : null}
              {live && control ? <KeyFieldView field={controls.keys} /> : null}
              {prefs.framed ? <div className="mf-hole" style={box(hole)} /> : null}
              {prefs.framed ? <div className="mf-glare" /> : null}
              {recording.saved && !note ? <SavedNote folder={recording.saved} top={notesTop} onShow={recording.show} /> : null}
              {note ? (
                <div className="mf-note" style={{ top: notesTop }}>
                  {note}
                </div>
              ) : null}
              {showProtection ? (
                <ProtectionNote
                  onClose={() => setHintClosed(true)}
                  onNever={() => {
                    setHintClosed(true)
                    void calm.invoke('mirrorHideProtectionHint')
                  }}
                />
              ) : null}
              <SendingNote progress={drop.progress} top={noteTop} onCancel={drop.cancel} />
              <DropOverlay verdict={drop.over} />
            </div>
          </div>

          {pill.length > 0 ? (
            <div data-frame-ui className="mf-fade mf-bottom mf-bar mf-nav absolute" role="toolbar" aria-label="Phone buttons" style={box(ui.nav)}>
              {pill.map((b) => (
                <Tooltip key={b.id}>
                  <TooltipTrigger asChild>
                    <button
                      type="button"
                      aria-label={b.label}
                      data-more-toggle={b.run.kind === 'more' ? true : undefined}
                      aria-haspopup={b.run.kind === 'more' ? 'dialog' : undefined}
                      aria-expanded={b.run.kind === 'more' ? moreShown : undefined}
                      data-open={b.run.kind === 'more' && moreShown ? true : undefined}
                      style={{ width: ui.navButton, height: ui.navButton }}
                      onClick={() => pressPill(b)}
                    >
                      <Icon icon={PILL_ICON[b.id]} size={Math.round(ui.navButton * 0.55)} strokeWidth={1.8} />
                    </button>
                  </TooltipTrigger>
                  <TooltipContent side="top">{pillTip(b)}</TooltipContent>
                </Tooltip>
              ))}
            </div>
          ) : null}
          {timing ? (
            <DelayChip
              text={delayChipText(delay, relayed)}
              lines={delayReadout(delay, control, relayed).lines}
              place={chipPlace}
              open={diagOpen}
              onToggle={() => setDiagOpen((open) => !open)}
            />
          ) : null}
          {timing && diagOpen ? (
            <DiagnosticsPanel
              rows={diagnosticsRows(diagShot, delay, route)}
              place={morePlacement(win, chipPlace.y, chipPlace.x + chipPlace.width, DIAG_WIDTH)}
              onCopy={copyStats}
              onClose={() => setDiagOpen(false)}
            />
          ) : null}
          {moreShown ? (
            <MorePanel
              menu={more}
              place={morePlace}
              onOpen={openScreen}
              onDnd={toggleDnd}
              onProfile={switchProfile}
              onClose={() => setMoreOpen(false)}
              onError={failed}
            />
          ) : null}
          {keysOpen ? <KeysCard sections={keyboardHelp(MAC, canPinch)} win={win} onClose={() => setKeysOpen(false)} /> : null}
        </div>
      </div>
    </TooltipProvider>
  )
}

/**
 * Controlling, outside the screen, at all times: a red dot while the
 * window's controls are hidden, the full pill with the way to stop while
 * they show or have the keyboard.
 */
function ControlPill({ narrow, onStop }: { narrow: boolean; onStop: () => void }) {
  return (
    <div className="mf-control" role="status" aria-live="polite">
      <span className="mf-control-dot" aria-hidden title="Controlling" />
      <div className="mf-fade mf-live" data-narrow={narrow}>
        <span className="mf-dot" aria-hidden />
        {narrow ? null : <span>Controlling</span>}
        <Tooltip>
          <TooltipTrigger asChild>
            <button type="button" className="mf-stop" onClick={onStop}>
              Stop
            </button>
          </TooltipTrigger>
          <TooltipContent side="bottom">Stop controlling the phone</TooltipContent>
        </Tooltip>
      </div>
    </div>
  )
}

/** The delay readout: Fast, OK or Slow, with the numbers and what they are made of on hover; a click opens the panel. */
function DelayChip({ text, lines, place, open, onToggle }: { text: string; lines: string[]; place: Rect; open: boolean; onToggle: () => void }) {
  return (
    <Tooltip>
      <TooltipTrigger asChild>
        <button
          type="button"
          data-frame-ui
          className="mf-fade mf-bottom mf-delay absolute"
          aria-label={`${text}. ${lines.join('. ')}`}
          aria-expanded={open}
          data-open={open || undefined}
          style={box(place)}
          onClick={onToggle}
        >
          {text}
        </button>
      </TooltipTrigger>
      <TooltipContent side="top">
        {lines.map((line) => (
          <div key={line}>{line}</div>
        ))}
        <div>{open ? 'Click to close the details.' : 'Click for the details.'}</div>
      </TooltipContent>
    </Tooltip>
  )
}

const DIAG_WIDTH = 300

const KEYS_WIDTH = 300

/** Keyboard and mouse: the window's keys and what control does, in the middle of the window. Escape or Close puts it away. */
function KeysCard({ sections, win, onClose }: { sections: KeyHelpSection[]; win: { width: number; height: number }; onClose: () => void }) {
  const close = useRef<HTMLButtonElement>(null)
  useEffect(() => {
    close.current?.focus()
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Escape') return
      e.preventDefault()
      e.stopPropagation()
      onClose()
    }
    window.addEventListener('keydown', onKey, true)
    return () => window.removeEventListener('keydown', onKey, true)
  }, [])
  const width = Math.min(KEYS_WIDTH, win.width - 24)
  return (
    <div
      data-frame-ui
      className="mf-diag mf-keys"
      role="dialog"
      aria-label="Keyboard and mouse"
      style={{ left: Math.round((win.width - width) / 2), top: 52, width, maxHeight: Math.max(120, win.height - 104) }}
    >
      {sections.map((section) => (
        <section key={section.title}>
          <h2 className="mf-keys-title">{section.title}</h2>
          <dl>
            {section.rows.map((r) => (
              <div key={r.keys + r.does} className="mf-diag-row">
                <dt>{r.keys}</dt>
                <dd>{r.does}</dd>
              </div>
            ))}
          </dl>
        </section>
      ))}
      <div className="mf-diag-actions">
        <button ref={close} type="button" onClick={onClose}>
          Close
        </button>
      </div>
    </div>
  )
}

/** The numbers behind the readout, above it, with a way to copy them. It stays while the pointer is on the screen. */
function DiagnosticsPanel({
  rows,
  place,
  onCopy,
  onClose,
}: {
  rows: DiagnosticsRow[]
  place: { x: number; bottom: number; width: number; maxHeight: number }
  onCopy: () => void
  onClose: () => void
}) {
  return (
    <div
      data-frame-ui
      className="mf-diag"
      role="dialog"
      aria-label="Delay details"
      style={{ left: place.x, bottom: place.bottom, width: place.width, maxHeight: place.maxHeight }}
    >
      <dl>
        {rows.map((r) => (
          <div key={r.label} className="mf-diag-row">
            <dt>{r.label}</dt>
            <dd>{r.value}</dd>
          </div>
        ))}
      </dl>
      <div className="mf-diag-actions">
        <button type="button" onClick={onCopy}>
          Copy stats
        </button>
        <button type="button" onClick={onClose}>
          Close
        </button>
      </div>
    </div>
  )
}

/**
 * The screen while the phone connects: a dark silk drifting slowly behind
 * the phone's name, as calm as the phone's own lock screen. It fades out as
 * the first picture comes in, and goes once it has.
 */
function Connecting({ shown, name, hint }: { shown: boolean; name: string; hint: boolean }) {
  const [here, setHere] = useState(shown)
  useEffect(() => {
    if (shown) return setHere(true)
    const timer = setTimeout(() => setHere(false), CONNECT_FADE_MS)
    return () => clearTimeout(timer)
  }, [shown])
  if (!here) return null
  return (
    <div className="mf-connect" data-gone={!shown} role="status" aria-live="polite">
      <Silk />
      <div className="mf-connect-text">
        <p className="mf-connect-lead">{CONNECTING.lead}</p>
        <p className="mf-connect-name">{name}</p>
        <p className="mf-connect-hint" data-show={hint} aria-hidden={!hint}>
          {CONNECTING.hint}
        </p>
      </div>
    </div>
  )
}

/**
 * Deep indigo silk with soft folds of light: a few large gradient layers,
 * each drifting on its own slow loop. Only their transforms move, so it
 * costs the compositor and nothing else. [still] holds it, as behind a note.
 */
function Silk({ still = false }: { still?: boolean }) {
  return (
    <div className="mf-silk" data-still={still} aria-hidden>
      <i className="mf-silk-glow" />
      <i className="mf-silk-fold" />
      <i className="mf-silk-fold2" />
      <i className="mf-silk-sheen" />
    </div>
  )
}

function FrameButton({
  label,
  icon,
  size,
  side,
  onClick,
}: {
  label: string
  icon: typeof Home01Icon
  size: number
  side: 'top' | 'bottom'
  onClick: (e: MouseEvent<HTMLButtonElement>) => void
}) {
  return (
    <Tooltip>
      <TooltipTrigger asChild>
        <button type="button" aria-label={label} className="mf-chip" style={{ width: size, height: size }} onClick={onClick}>
          <Icon icon={icon} size={Math.round(size * 0.52)} strokeWidth={1.8} />
        </button>
      </TooltipTrigger>
      <TooltipContent side={side}>{label}</TooltipContent>
    </Tooltip>
  )
}

/** Over a share the phone turned down or could not start: asks it again. Its presses stay on it and never reach the phone. */
function TryAgainButton({ label, onPress }: { label: string; onPress: () => void }) {
  const keep = (e: { stopPropagation: () => void }) => e.stopPropagation()
  return (
    <button
      type="button"
      className="mf-protect-button mf-veil-button"
      data-main
      onClick={onPress}
      onPointerDown={keep}
      onPointerMove={keep}
      onPointerUp={keep}
    >
      {label}
    </button>
  )
}

/**
 * The note that points to the phone's screen share protections switch, at
 * the foot of the screen. Its presses stay on it and never reach the phone.
 */
function ProtectionNote({ onClose, onNever }: { onClose: () => void; onNever: () => void }) {
  const keep = (e: { stopPropagation: () => void }) => e.stopPropagation()
  return (
    <div
      className="mf-protect"
      role="status"
      aria-live="polite"
      draggable={false}
      onDragStart={(e) => e.preventDefault()}
      onPointerDown={keep}
      onPointerMove={keep}
      onPointerUp={keep}
      onWheel={keep}
    >
      <p className="mf-protect-title">{PROTECTION_TITLE}</p>
      <p className="mf-protect-line">{PROTECTION_LINE}</p>
      <div className="mf-protect-actions">
        <button type="button" className="mf-protect-button" onClick={onNever}>
          Don't show again
        </button>
        <button type="button" className="mf-protect-button" data-main onClick={onClose}>
          Got it
        </button>
      </div>
    </div>
  )
}

/**
 * More, above the phone buttons: the home screen's Search, Tasks and
 * Settings, Do not disturb, the profile, and the media volume. Only what the
 * phone offers this computer shows. Escape or a click elsewhere closes it.
 */
function MorePanel({
  menu,
  place,
  onOpen,
  onDnd,
  onProfile,
  onClose,
  onError,
}: {
  menu: MoreMenu
  place: { x: number; bottom: number; width: number; maxHeight: number }
  onOpen: (screen: LauncherTarget) => void
  onDnd: () => void
  onProfile: (id: string) => void
  onClose: () => void
  onError: (e: unknown) => void
}) {
  const panel = useRef<HTMLDivElement>(null)
  const [volume, setVolume] = useState<Volume | null>(null)
  const closeRef = useRef(onClose)
  closeRef.current = onClose

  // The volume as it is now, read each time the menu opens.
  useEffect(() => {
    if (!menu.volume) return
    let alive = true
    request('device.volume', {}).then(
      (reply) => {
        if (alive) setVolume(parseVolume(reply))
      },
      () => {},
    )
    return () => {
      alive = false
    }
  }, [menu.volume])

  useEffect(() => {
    const onDown = (e: PointerEvent) => {
      const target = e.target instanceof Element ? e.target : null
      if (target && (panel.current?.contains(target) || target.closest('[data-more-toggle]'))) return
      closeRef.current()
    }
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Escape') return
      e.preventDefault()
      e.stopPropagation()
      closeRef.current()
    }
    window.addEventListener('pointerdown', onDown, true)
    window.addEventListener('keydown', onKey, true)
    return () => {
      window.removeEventListener('pointerdown', onDown, true)
      window.removeEventListener('keydown', onKey, true)
    }
  }, [])

  const changeVolume = (params: { step?: -1 | 1; level?: number }) => {
    request('device.volume', params).then((reply) => setVolume(parseVolume(reply)), onError)
  }

  const dnd = menu.dnd
  const profile = menu.profile
  return (
    <div
      ref={panel}
      data-frame-ui
      className="mf-more"
      role="dialog"
      aria-label="More for the phone"
      style={{ left: place.x, bottom: place.bottom, width: place.width, maxHeight: place.maxHeight }}
    >
      {menu.screens.length ? (
        <div className="mf-more-pages">
          {menu.screens.map((s) => (
            <Tooltip key={s.screen}>
              <TooltipTrigger asChild>
                <button type="button" className="mf-more-page" onClick={() => onOpen(s.screen)}>
                  <Icon icon={MORE_ICON[s.screen]} size={18} strokeWidth={1.8} />
                  <span>{s.label}</span>
                </button>
              </TooltipTrigger>
              <TooltipContent side="top">{s.tip}</TooltipContent>
            </Tooltip>
          ))}
        </div>
      ) : null}
      {dnd ? (
        <div className="mf-more-row">
          <span className="mf-more-icon" aria-hidden>
            <Icon icon={Moon02Icon} size={16} strokeWidth={1.8} />
          </span>
          <span className="mf-more-label">
            Do not disturb
            {dnd.allowed ? null : <span className="mf-more-sub">{dnd.reason}</span>}
          </span>
          {dnd.allowed ? (
            <button type="button" role="switch" aria-checked={dnd.on} aria-label="Do not disturb" className="mf-switch" data-on={dnd.on} onClick={onDnd}>
              <i />
            </button>
          ) : (
            <Tooltip>
              <TooltipTrigger asChild>
                <button type="button" className="mf-more-link" onClick={onDnd}>
                  Allow
                </button>
              </TooltipTrigger>
              <TooltipContent side="top">Open Do not disturb access on the phone</TooltipContent>
            </Tooltip>
          )}
        </div>
      ) : null}
      {profile ? (
        <div className="mf-more-row mf-more-wrap" role="group" aria-label="Profile">
          <span className="mf-more-icon" aria-hidden>
            <Icon icon={UserSwitchIcon} size={16} strokeWidth={1.8} />
          </span>
          <div className="mf-more-profiles">
            {profile.profiles.map((p) => (
              <button key={p.id} type="button" className="mf-more-profile" aria-pressed={p.id === profile.id} onClick={() => onProfile(p.id)}>
                {p.name}
              </button>
            ))}
          </div>
        </div>
      ) : null}
      {menu.volume && volume ? <VolumeRow volume={volume} onChange={changeVolume} /> : null}
    </div>
  )
}

/** The media volume: a step down, the level (click or arrow keys to set it), a step up. */
function VolumeRow({ volume, onChange }: { volume: Volume; onChange: (params: { step?: -1 | 1; level?: number }) => void }) {
  const share = volumeShare(volume)
  return (
    <div className="mf-more-row mf-more-volume">
      <span className="mf-more-icon" aria-hidden>
        <Icon icon={VolumeHighIcon} size={16} strokeWidth={1.8} />
      </span>
      <Tooltip>
        <TooltipTrigger asChild>
          <button type="button" className="mf-more-step" aria-label="Volume down" disabled={volume.level <= volume.min} onClick={() => onChange({ step: -1 })}>
            <Icon icon={MinusSignIcon} size={14} strokeWidth={2} />
          </button>
        </TooltipTrigger>
        <TooltipContent side="top">Volume down</TooltipContent>
      </Tooltip>
      <div
        className="mf-volume"
        role="slider"
        tabIndex={0}
        aria-label="Media volume"
        aria-valuemin={volume.min}
        aria-valuemax={volume.max}
        aria-valuenow={volume.level}
        onClick={(e) => {
          const r = e.currentTarget.getBoundingClientRect()
          const at = r.width > 0 ? (e.clientX - r.left) / r.width : 0
          onChange({ level: Math.round(volume.min + Math.min(1, Math.max(0, at)) * (volume.max - volume.min)) })
        }}
        onKeyDown={(e) => {
          if (e.key === 'ArrowRight' || e.key === 'ArrowUp') onChange({ step: 1 })
          else if (e.key === 'ArrowLeft' || e.key === 'ArrowDown') onChange({ step: -1 })
          else return
          e.preventDefault()
        }}
      >
        <i style={{ width: `${Math.round(share * 100)}%` }} />
      </div>
      <Tooltip>
        <TooltipTrigger asChild>
          <button type="button" className="mf-more-step" aria-label="Volume up" disabled={volume.level >= volume.max} onClick={() => onChange({ step: 1 })}>
            <Icon icon={PlusSignIcon} size={14} strokeWidth={2} />
          </button>
        </TooltipTrigger>
        <TooltipContent side="top">Volume up</TooltipContent>
      </Tooltip>
    </div>
  )
}

const box = (r: Rect): CSSProperties => ({ left: r.x, top: r.y, width: r.width, height: r.height })

/**
 * The phone around the screen, drawn in layers that never touch the picture:
 * the side keys standing a little out of the rail, the rail and the black
 * glass, hairline antenna bands, and the earpiece. Seen from the front and lit
 * from above, so the light stays put when the phone turns.
 */
function PhoneBody({
  device,
  bezel,
  rail,
  landscape,
  press,
}: {
  device: Size
  bezel: number
  rail: number
  landscape: boolean
  press: ((action: SideKeyAction, held: boolean) => void) | null
}) {
  const keys = sideKeys(device, bezel, landscape)
  const slit = earpiece(device, bezel, rail, landscape)
  return (
    <>
      {keys.map((k) => (press ? <KeyButton key={k.action} k={k} press={press} /> : <div key={k.action} className="mf-key" data-side={k.side} style={keyStyle(k)} aria-hidden />))}
      <div className="mf-body" aria-hidden />
      {antennaBands(device, rail, landscape).map((b, i) => (
        <div key={i} className="mf-band" aria-hidden style={box(b)} />
      ))}
      {keys.map((k) => (
        <div key={k.action} className="mf-cut" data-side={k.side} aria-hidden style={box(k.cut)} />
      ))}
      {slit ? <div className="mf-slit" aria-hidden style={box(slit)} /> : null}
    </>
  )
}

const keyStyle = (k: SideKey): CSSProperties => ({ ...box(k.rect), ['--mf-out' as string]: `${k.out}px` }) as CSSProperties

/**
 * A side key that works: it sinks into the rail while held and springs back
 * on release. The button is the key and some room beyond the edge, so a key
 * a few pixels proud is still easy to hit. Volume repeats while held, like the phone's own key; lock goes
 * once. Mouse, Enter or Space, and assistive clicks.
 */
function KeyButton({ k, press }: { k: SideKey; press: (action: SideKeyAction, held: boolean) => void }) {
  const [down, setDown] = useState(false)
  const timer = useRef<ReturnType<typeof setTimeout> | undefined>(undefined)
  const pressRef = useRef(press)
  pressRef.current = press

  const stop = () => {
    clearTimeout(timer.current)
    timer.current = undefined
    setDown(false)
  }
  const start = () => {
    clearTimeout(timer.current)
    setDown(true)
    pressRef.current(k.action, false)
    if (k.action === 'lock') return
    const step = (repeats: number) => {
      const wait = holdDelay(repeats)
      if (wait === null) return
      timer.current = setTimeout(() => {
        pressRef.current(k.action, true)
        step(repeats + 1)
      }, wait)
    }
    step(0)
  }

  // A release the window never sees, like the pointer leaving it, ends the hold.
  useEffect(() => {
    if (!down) return
    window.addEventListener('blur', stop)
    return () => window.removeEventListener('blur', stop)
  }, [down])
  useEffect(() => () => clearTimeout(timer.current), [])

  const activates = (key: string) => key === 'Enter' || key === ' '
  return (
    <Tooltip>
      <TooltipTrigger asChild>
        <button
          type="button"
          data-frame-ui
          className="mf-keyhit"
          data-side={k.side}
          data-pressed={down}
          style={box(k.hit)}
          aria-label={k.label}
          // Keeps the keyboard with the phone's screen after a click.
          onMouseDown={(e) => e.preventDefault()}
          onPointerDown={(e) => {
            if (e.button !== 0) return
            e.currentTarget.setPointerCapture(e.pointerId)
            start()
          }}
          onPointerUp={stop}
          onPointerCancel={stop}
          onLostPointerCapture={stop}
          onKeyDown={(e) => {
            if (!activates(e.key)) return
            e.preventDefault()
            if (!e.repeat && !down) start()
          }}
          onKeyUp={(e) => {
            if (!activates(e.key)) return
            e.preventDefault()
            stop()
          }}
          onBlur={stop}
          // Mouse and keys are handled above; a click with no pointer or key behind it comes from assistive tech.
          onClick={(e) => {
            if (e.detail !== 0 || down) return
            press(k.action, false)
          }}
        >
          <span className="mf-key" data-side={k.side} style={keyStyle({ ...k, rect: { ...k.rect, x: k.rect.x - k.hit.x, y: k.rect.y - k.hit.y } })} />
        </button>
      </TooltipTrigger>
      <TooltipContent side={k.side === 'right' ? 'left' : 'bottom'}>{k.label}</TooltipContent>
    </Tooltip>
  )
}

/** True once [on] has held for [ms]; false again as soon as it does not. */
function useLater(on: boolean, ms: number): boolean {
  const [later, setLater] = useState(false)
  useEffect(() => {
    setLater(false)
    if (!on) return
    const timer = setTimeout(() => setLater(true), ms)
    return () => clearTimeout(timer)
  }, [on, ms])
  return later
}

function useWindowSize(): Size {
  const [size, setSize] = useState<Size>(() => ({ width: window.innerWidth, height: window.innerHeight }))
  useEffect(() => {
    const onResize = () => setSize({ width: window.innerWidth, height: window.innerHeight })
    window.addEventListener('resize', onResize)
    return () => window.removeEventListener('resize', onResize)
  }, [])
  return size
}

/** Device pixels per CSS px, which changes when the window moves to another display. */
function usePixelRatio(): number {
  const [ratio, setRatio] = useState(() => window.devicePixelRatio || 1)
  useEffect(() => {
    const query = window.matchMedia(`(resolution: ${ratio}dppx)`)
    const onChange = () => setRatio(window.devicePixelRatio || 1)
    query.addEventListener('change', onChange)
    return () => query.removeEventListener('change', onChange)
  }, [ratio])
  return ratio
}

/**
 * True while the pointer is over the window and moved lately, or rests on one
 * of the window's own controls; the controls show then. Resting on the
 * screen hides them after [ms], so they never sit over what is watched.
 */
function usePointerNear(ms = 2500): boolean {
  const [near, setNear] = useState(false)
  useEffect(() => {
    let timer: ReturnType<typeof setTimeout> | undefined
    let onUi = false
    const wake = (e: PointerEvent) => {
      onUi = e.target instanceof Element && e.target.closest('[data-frame-ui]') !== null
      setNear(true)
      clearTimeout(timer)
      timer = setTimeout(() => {
        if (!onUi) setNear(false)
      }, ms)
    }
    const leave = () => {
      clearTimeout(timer)
      onUi = false
      setNear(false)
    }
    window.addEventListener('pointermove', wake)
    window.addEventListener('pointerdown', wake)
    document.documentElement.addEventListener('mouseleave', leave)
    return () => {
      clearTimeout(timer)
      window.removeEventListener('pointermove', wake)
      window.removeEventListener('pointerdown', wake)
      document.documentElement.removeEventListener('mouseleave', leave)
    }
  }, [ms])
  return near
}

/** Whether this window has the keyboard: the phone looks a touch quieter when it doesn't. */
function useWindowFocus(): boolean {
  const [focused, setFocused] = useState(() => document.hasFocus())
  useEffect(() => {
    const on = () => setFocused(true)
    const off = () => setFocused(false)
    window.addEventListener('focus', on)
    window.addEventListener('blur', off)
    return () => {
      window.removeEventListener('focus', on)
      window.removeEventListener('blur', off)
    }
  }, [])
  return focused
}

/** A short line on the screen that goes after a few seconds. [once] says each line only once per window. */
function useNote(): [string | null, (text: string, once?: boolean) => void] {
  const [note, setNote] = useState<string | null>(null)
  const timer = useRef<ReturnType<typeof setTimeout> | null>(null)
  const told = useRef(new Set<string>())
  const say = (text: string, once = false) => {
    if (once && told.current.has(text)) return
    told.current.add(text)
    setNote(text)
    if (timer.current) clearTimeout(timer.current)
    timer.current = setTimeout(() => setNote(null), 4000)
  }
  return [note, say]
}

/**
 * Mouse, wheel and keyboard on the screen, sent to the phone in order. On
 * newer phones a touch goes as it happens: the finger goes down with the
 * button, follows the pointer and lifts with it ([canTouch]). Older phones
 * get the touch when the button comes up, with its timing, so a long press
 * or a press-and-drag replays as one. A dot shows the press at once.
 * Right click is back, middle click home. A trackpad pinch, or Alt (Option)
 * and drag, pinches on phones that take it ([canPinch], usePinch).
 * Points are on the phone's frame, with a manual [turn] undone. While a frame
 * button has the keyboard, keys stay with it; F6 moves there, Escape back.
 */
function useControl(
  screenEl: RefObject<HTMLDivElement | null>,
  turn: Turn,
  on: boolean,
  onLost: () => void,
  say: (text: string, once?: boolean) => void,
  canTouch: RefObject<boolean>,
  meter: RefObject<DelayMeter | null>,
  typing: boolean,
  canPinch = false,
) {
  const chain = useRef<Promise<unknown>>(Promise.resolve())
  /** Requests in [chain] not answered yet that a press must not overtake (all but wheel swipes, which a press may cut short). */
  const waiting = useRef(0)
  const touch = useRef<{ start: number; points: TouchPoint[]; id: number; live: boolean } | null>(null)
  const shownTurn = useRef(turn)
  shownTurn.current = turn

  const failed = (e: unknown) => {
    if (!(e instanceof RequestError)) return
    if (e.code === 'denied') {
      onLost()
      say('The phone stopped control. The screen is view only now.')
    } else say(e.message, true)
  }

  /** Requests go one after another, so a tap never overtakes the text before it. */
  const send = (run: () => Promise<unknown>, overtakable = false) => {
    if (!overtakable) waiting.current++
    chain.current = chain.current
      .then(run)
      .catch(failed)
      .finally(() => {
        if (!overtakable) waiting.current--
      })
  }

  // A touch as it happens: its press waits for earlier input to be answered, its moves and release go straight after it.
  const order = useRef<TouchOrder | null>(null)
  order.current ??= new TouchOrder(
    () => waiting.current > 0,
    (go) => send(async () => go()),
  )
  /** The press about to go out, timed for the delay readout. */
  const pressing = useRef<DelayPress | null>(null)
  const finger = useRef<TouchStream | null>(null)
  finger.current ??= new TouchStream((phase, path) => {
    const timed = phase === 'down' ? pressing.current : null
    if (phase === 'down') pressing.current = null
    order.current?.push(phase, () => {
      if (phase !== 'down') return void calm.invoke('controlTouch', phase, path).catch(() => {})
      const m = timed ? meter.current : null
      if (timed && m) m.sent(timed, performance.now())
      request('control.touch', timed && m ? { phase, path, time: true } : { phase, path }).then(
        (reply) => {
          if (timed && m) m.answered(timed, performance.now(), reply.ptsUs)
        },
        (e: unknown) => {
          if (timed && m) m.failed(timed)
          // A phone that turns out not to hold a finger gets whole touches again.
          if (e instanceof RequestError && e.code === 'unsupported') canTouch.current = false
          failed(e)
        },
      )
    })
  })
  // On those phones the wheel drags the same finger, on the screen as shown, turned back onto the phone's frame.
  const wheelFinger = useRef<WheelDrag | null>(null)
  wheelFinger.current ??= new WheelDrag({
    down: (p) => finger.current?.down(unturnPath([p], shownTurn.current)[0]),
    move: (points) => finger.current?.move(unturnPath(points, shownTurn.current)),
    up: (p) => finger.current?.up(p && unturnPath([p], shownTurn.current)[0]),
    cancel: () => finger.current?.cancel(),
  })
  useEffect(
    () => () => {
      wheelFinger.current?.cancel()
      finger.current?.cancel()
    },
    [],
  )
  useEffect(() => {
    if (on) return
    touch.current = null
    wheelFinger.current?.cancel()
    finger.current?.cancel()
  }, [on])

  const pinching = usePinch({
    screenEl,
    turn,
    on,
    canPinch,
    touching: () => touch.current !== null,
    // The wheel's held finger lifts: the pinch takes its place on the phone.
    starting: () => wheelFinger.current?.cancel(),
    order,
    failed,
    say,
  })
  const pinch = pinching.pinch

  const mark = useRef<TouchMark | null>(null)
  useEffect(() => {
    const el = screenEl.current
    if (!on || !el) return
    const m = new TouchMark(el)
    mark.current = m
    return () => {
      m.remove()
      if (mark.current === m) mark.current = null
    }
  }, [on])

  const typingNow = useRef(typing)
  typingNow.current = typing

  /** What was typed, in one request to a phone that lists typing, else in the older requests one at a time. */
  const deliverInput = async (ops: InputOp[]) => {
    if (ops.length === 0) return
    if (typingNow.current) return void (await request('control.input', { ops }))
    for (const step of legacySteps(ops)) {
      if (step.t === 'control.text') await request('control.text', { text: step.text })
      else await request('control.key', { key: step.key })
    }
  }

  // Typing gathers for a frame, and while a message is on its way, then goes as one.
  const batch = useRef<InputBatch | null>(null)
  batch.current ??= new InputBatch((take) => send(() => deliverInput(take())))
  const keys = useKeyField(on, batch)
  useEffect(() => {
    if (!on) batch.current?.clear()
  }, [on])

  /** What was typed goes ahead of what comes next (a tap, a phone button). */
  const flushText = () => batch.current?.now()

  /** Phone presses in flight, so a held key waits for the phone instead of piling up steps. */
  const navBusy = useRef(0)

  const nav = (action: ControlNav, opts: { held?: boolean; done?: () => void } = {}) => {
    if (!on) return
    if (opts.held && navBusy.current > 0) return
    flushText()
    keys.reset()
    navBusy.current++
    send(() =>
      request('control.nav', { action })
        .then(() => opts.done?.())
        .finally(() => {
          navBusy.current--
        }),
    )
  }

  useEffect(() => {
    if (!on) return
    const onKey = (e: KeyboardEvent) => {
      // A key the input method takes: what it makes comes through the field once composed.
      if (e.isComposing || e.keyCode === 229) return
      const target = e.target instanceof Element ? e.target : null
      if (target?.closest('[data-frame-ui]')) {
        if (e.key === 'Escape') {
          e.preventDefault()
          if (document.activeElement instanceof HTMLElement) document.activeElement.blur()
        }
        return
      }
      if (e.key === 'F6') {
        e.preventDefault()
        document.querySelector<HTMLElement>('[data-frame-ui] button')?.focus()
        return
      }
      const inField = target !== null && target === keys.el.current
      const action = typingKey(e, MAC)
      if (!action) {
        // The computer's own shortcut may move the field's cursor; the field starts again so it stays in step with the phone.
        if (inField && (e.ctrlKey || e.metaKey) && !MODIFIERS.has(e.key)) keys.reset()
        return
      }
      // A held key repeats on the phone at the computer's own rate; a shortcut done once doesn't.
      if (e.repeat && !repeats(action)) return e.preventDefault()
      // The paste event brings the computer's clipboard.
      if (action.kind === 'paste') return
      if (action.kind === 'text') {
        // The field takes it, so an input method can still change it; its input event sends it.
        if (inField) return
        e.preventDefault()
        batch.current?.text(action.text)
        keys.focus()
        return
      }
      e.preventDefault()
      keys.reset()
      if (action.kind === 'key') return batch.current?.key(action.op)
      flushText()
      send(() => request('control.nav', { action: action.action }))
    }
    const onPaste = (e: ClipboardEvent) => {
      const text = e.clipboardData?.getData('text/plain')
      if (!text) return
      e.preventDefault()
      keys.reset()
      batch.current?.text(text)
    }
    window.addEventListener('keydown', onKey)
    window.addEventListener('paste', onPaste)
    return () => {
      window.removeEventListener('keydown', onKey)
      window.removeEventListener('paste', onPaste)
    }
  }, [on])

  /** One wheel swipe; resolves once the phone has played it, so the next never cuts it off. */
  const swipe = (batch: WheelBatch) => {
    const el = screenEl.current
    if (!el) return Promise.resolve()
    // The wheel moves the picture as shown; the swipe is turned back onto the phone's frame after.
    const path = flatPath(unturnPath(wheelSwipe(batch.at, batch.dx, batch.dy, el.getBoundingClientRect()), shownTurn.current))
    return new Promise<void>((resolve) => send(() => request('control.gesture', { path, wait: true }).finally(resolve), true))
  }
  const swipeRef = useRef(swipe)
  swipeRef.current = swipe
  const wheel = useRef<WheelGather | null>(null)
  wheel.current ??= new WheelGather(
    (batch) => swipeRef.current(batch),
    undefined,
    (batch) => {
      const el = screenEl.current
      return el ? wheelMoves(batch, el.getBoundingClientRect()) : false
    },
  )
  useEffect(() => () => wheel.current?.clear(), [])

  const pointAt = (e: { clientX: number; clientY: number }) => {
    const el = screenEl.current
    return el ? screenPoint(e.clientX, e.clientY, el.getBoundingClientRect(), turn) : null
  }

  /** Shows the press at once, where the pointer is on the screen as shown. */
  const markAt = (e: { clientX: number; clientY: number }, down: boolean) => {
    const el = screenEl.current
    if (!el || !mark.current) return
    const r = el.getBoundingClientRect()
    if (down) mark.current.down(e.clientX - r.left, e.clientY - r.top)
    else mark.current.move(e.clientX - r.left, e.clientY - r.top)
  }

  const handlers: HTMLAttributes<HTMLDivElement> = !on
    ? {}
    : {
        onPointerDown: (e) => {
          const at = pointAt(e)
          if (!at) return
          if (e.button === 2) return nav('back')
          if (e.button === 1) return nav('home')
          if (e.button !== 0) return
          e.currentTarget.setPointerCapture(e.pointerId)
          flushText()
          keys.reset()
          wheel.current?.clear()
          wheelFinger.current?.cancel()
          // Alt (Option) and drag: the mouse's pinch, around the screen's centre.
          if (e.altKey) {
            if (pinching.ready()) pinch.current?.dragStart(e)
            else say(PINCH_OLD_PHONE, true)
            return
          }
          pinch.current?.end()
          markAt(e, true)
          const live = canTouch.current === true
          touch.current = { start: e.timeStamp, points: [{ ...at, t: 0 }], id: e.pointerId, live }
          if (live) {
            pressing.current = meter.current?.press(e.timeStamp) ?? null
            finger.current?.down({ ...at, t: 0 })
          }
        },
        onPointerMove: (e) => {
          if (pinch.current?.dragMove(e)) return
          const current = touch.current
          if (!current || current.id !== e.pointerId) return
          markAt(e, false)
          if (current.live) {
            // Every point the pointer passed since the last frame, with its own time, in one part.
            const passed = e.nativeEvent.getCoalescedEvents?.() ?? []
            const points: TouchPoint[] = []
            for (const p of passed.length ? passed : [e.nativeEvent]) {
              const at = pointAt(p)
              if (at) points.push({ ...at, t: p.timeStamp - current.start })
            }
            finger.current?.move(points)
            return
          }
          const at = pointAt(e)
          if (!at) return
          const t = e.timeStamp - current.start
          const last = current.points[current.points.length - 1]
          if (t - last.t < 8) return
          current.points.push({ ...at, t })
        },
        onPointerUp: (e) => {
          if (pinch.current?.dragEnd(e)) return
          const current = touch.current
          if (!current || current.id !== e.pointerId) return
          touch.current = null
          mark.current?.up()
          const at = pointAt(e)
          if (current.live) return finger.current?.up(at ? { ...at, t: e.timeStamp - current.start } : undefined)
          if (at) current.points.push({ ...at, t: e.timeStamp - current.start })
          const path = flatPath(current.points)
          send(() => request('control.gesture', { path }))
        },
        onPointerCancel: () => {
          touch.current = null
          mark.current?.up()
          finger.current?.cancel()
          pinch.current?.cancel()
        },
        // Right click is back on the phone here, not the window's menu.
        onContextMenu: (e) => {
          e.preventDefault()
          e.stopPropagation()
        },
        onWheel: (e) => {
          const el = screenEl.current
          // A finger already down takes no swipe across it; ctrl and the wheel are a pinch (usePinch).
          if (!el || touch.current || e.ctrlKey || pinch.current?.active) return
          const box = el.getBoundingClientRect()
          const at = framePoint(e.clientX, e.clientY, box)
          const { dx, dy } = wheelPixels(e, box, MAC)
          // A phone that holds a finger gets one drag that follows the wheel; others get swipes.
          if (canTouch.current) return wheelFinger.current?.add(dx / box.width, dy / box.height, at, e.timeStamp)
          wheelFinger.current?.cancel()
          wheel.current?.add(dx, dy, at)
        },
      }

  return { screen: handlers, nav, keys }
}

/** Keys that only hold a modifier down. */
const MODIFIERS = new Set(['Shift', 'Control', 'Alt', 'AltGraph', 'Meta', 'CapsLock', 'Fn'])
