import {
  ArrowLeft01Icon,
  Cancel01Icon,
  DashboardSquare01Icon,
  Home01Icon,
  Moon02Icon,
  MoreHorizontalIcon,
  Notification03Icon,
  SquareIcon,
  SquareLock02Icon,
  ViewOffIcon,
  ViewOffSlashIcon,
} from '@hugeicons/core-free-icons'
import { type CSSProperties, type HTMLAttributes, type MouseEvent, type RefObject, useEffect, useLayoutEffect, useRef, useState } from 'react'
import type { MirrorDo } from '../../shared/bridge'
import {
  antennaBands,
  chromeFor,
  chromeLayout,
  continuousRadius,
  DEFAULT_MIRROR_PREFS,
  earpiece,
  fitScreen,
  frameLayout,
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
import type { ControlNav } from '../../shared/protocol'
import { CONNECT_HINT_MS, CONNECTING, hiddenNote, mirrorCover, type HiddenNote, type MirrorStage, type VeilIcon } from '../../shared/screenstate'
import { AccessUnitAssembler, avcCodecString, KeyFrameAsker, parameterSets, sameBytes } from '../../shared/video'
import { calm, request, RequestError, usePush, useSnapshot } from '../lib/calm'
import { flatPath, framePoint, holdDelay, keyAction, screenPoint, TouchOrder, TouchStream, unturnPath, WheelGather, wheelMoves, wheelSwipe, type TouchPoint, type WheelBatch } from '../lib/control'
import { Icon } from '../ui/kit'
import { Tooltip, TooltipContent, TooltipProvider, TooltipTrigger } from '../ui/Tooltip'
import { TouchMark } from './touchmark'
import './mirror.css'

// One window, one capture: StrictMode's second effect run must not ask the phone twice.
let starting: ReturnType<typeof request<'screen.start'>> | null = null
/** The stream last asked of the phone, so a resize asks again only for a real change. */
let asked: StreamTarget | null = null

const MAC = navigator.platform.toLowerCase().includes('mac')

/** Until the phone says, a common phone shape. */
const UPRIGHT: Size = { width: 1080, height: 2400 }

const NAV: { action: ControlNav; label: string; icon: typeof Home01Icon }[] = [
  { action: 'back', label: 'Back', icon: ArrowLeft01Icon },
  { action: 'home', label: 'Home', icon: Home01Icon },
  { action: 'recents', label: 'Recent apps', icon: SquareIcon },
  { action: 'notifications', label: 'Notifications', icon: Notification03Icon },
  { action: 'quick_settings', label: 'Quick settings', icon: DashboardSquare01Icon },
]

const VEIL_ICON: Record<VeilIcon, typeof Home01Icon> = {
  off: Moon02Icon,
  lock: SquareLock02Icon,
  hidden: ViewOffSlashIcon,
  stopped: ViewOffIcon,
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
  /** What the phone says while its screen can't be shown (off, app lock, one app out of sight). */
  const [hidden, setHidden] = useState<HiddenNote | null>(null)
  /** True once the first picture is drawn: the connecting screen gives way to it then. */
  const [pictured, setPictured] = useState(false)
  const drawn = useRef(false)
  const [frame, setFrame] = useState<Size | null>(null)
  const [turn, setTurn] = useState<Turn>(0)
  const [prefs, setPrefs] = useState<MirrorPrefs>(DEFAULT_MIRROR_PREFS)
  const win = useWindowSize()
  const ratio = usePixelRatio()
  const pointerNear = usePointerNear()
  const focused = useWindowFocus()
  const [leaving, setLeaving] = useState(false)
  const phoneName = useSnapshot().phone?.name
  const still = useRef<HTMLCanvasElement>(null)
  /** Two small copies of the picture, the older one kept for the veil, as the newest may already be the phone going dark. */
  const stills = useRef<{ older: HTMLCanvasElement; newer: HTMLCanvasElement; count: number } | null>(null)
  const [hasStill, setHasStill] = useState(false)
  const decoder = useRef<VideoDecoder | null>(null)
  const assembler = useRef(new AccessUnitAssembler())
  const config = useRef<Uint8Array | null>(null)
  const waitingForKey = useRef(true)
  /** Newer phones send a key frame when asked; older ones are waited for. */
  const keys = useRef<KeyFrameAsker | null>(null)
  /** False once the phone said it does not know screen.set (an older phone). */
  const canSet = useRef(true)
  /** Newer phones move a finger as the pointer moves (control.touch); older ones replay each touch once the button comes up. */
  const canTouch = useRef(false)
  /** Which way the next change of shape turns: set by a manual turn; the phone's own turn guesses. */
  const turnFrom = useRef<number | null>(null)
  const [note, say] = useNote()

  const live = stage.kind === 'live'
  const chrome = chromeFor(prefs.framed)
  const shown = turnedSize(frame ?? UPRIGHT, turn)
  const layout = frameLayout(win, shown, chrome)
  const { device, screen, bezel, rail, radius, landscape } = layout
  const cover = mirrorCover(stage, hidden, pictured)
  const veil = cover?.kind === 'note' ? cover.note : null
  const connecting = cover?.kind === 'connecting'
  const hint = useLater(cover?.kind === 'connecting' && cover.asking, CONNECT_HINT_MS)

  const noteFrame = (width: number, height: number) => {
    setFrame((now) => (now && now.width === width && now.height === height ? now : { width, height }))
  }

  useEffect(() => {
    document.title = 'Phone screen'
    calm.invoke('mirrorPrefs').then(setPrefs, () => {})
  }, [])

  useEffect(() => {
    let alive = true
    if (!starting) {
      const target = streamTarget(fitScreen({ width: window.innerWidth, height: window.innerHeight }, UPRIGHT, chromeFor(true)), window.devicePixelRatio || 1)
      asked = target
      // Older phones read only maxSize; newer ones also turn the stream with the phone and take the bit rate.
      starting = request('screen.start', { maxSize: target.maxSize, bitrate: target.bitrate, rotate: true })
    }
    starting
      .then((started) => {
        if (!alive) return
        const el = canvas.current
        if (el) {
          el.width = started.width
          el.height = started.height
        }
        noteFrame(started.width, started.height)
        if (started.keyFrames === true) keys.current = new KeyFrameAsker(() => void request('screen.key', {}).catch(() => {}))
        canTouch.current = started.touch === true
        setStage({ kind: 'live' })
        setControl(started.control === true)
      })
      .catch((e: unknown) => {
        if (!alive) return
        setStage({ kind: 'ended', reason: e instanceof RequestError && e.code === 'denied' ? 'denied' : 'failed' })
      })
    return () => {
      alive = false
      decoder.current?.close()
    }
  }, [])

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

  // Keep the phone awake while this computer controls it, when chosen.
  useEffect(() => {
    if (!live || !control || !canSet.current) return
    request('screen.set', { awake: prefs.awake }).then(understood, unsupported)
  }, [live, control, prefs.awake])

  // A small copy of the picture now and then while it shows, for the veil to blur.
  useEffect(() => {
    if (!live || hidden) return
    const timer = setInterval(() => {
      const el = canvas.current
      if (!el || el.width < 2 || el.height < 2) return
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
  }, [live, hidden])

  // As the veil comes up it takes the kept picture, once; blurring a still costs nothing per frame.
  const veiled = veil !== null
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
    const d = new VideoDecoder({
      output: (picture) => {
        const el = canvas.current
        if (el && ctx) {
          if (el.width !== picture.displayWidth || el.height !== picture.displayHeight) {
            el.width = picture.displayWidth
            el.height = picture.displayHeight
            noteFrame(picture.displayWidth, picture.displayHeight)
          }
          ctx.drawImage(picture, 0, 0)
          if (!drawn.current) {
            drawn.current = true
            setPictured(true)
          }
        }
        picture.close()
      },
      error: () => {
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
    setControl(false)
    request('control.stop', {}).catch((e: unknown) => {
      if (e instanceof RequestError && e.code === 'unsupported') say('Control is off here. Tap the pill on the phone to clear it there too.')
    })
  }

  const shoot = async (copy: boolean) => {
    const el = canvas.current
    if (!el || stage.kind !== 'live') return
    let source = el
    if (turn !== 0) {
      const out = document.createElement('canvas')
      const quarter = turn === 90 || turn === 270
      out.width = quarter ? el.height : el.width
      out.height = quarter ? el.width : el.height
      const ctx = out.getContext('2d')
      if (!ctx) return
      ctx.translate(out.width / 2, out.height / 2)
      ctx.rotate((turn * Math.PI) / 180)
      ctx.drawImage(el, -el.width / 2, -el.height / 2)
      source = out
    }
    const blob = await new Promise<Blob | null>((resolve) => source.toBlob(resolve, 'image/png'))
    const ok = blob ? await calm.invoke('mirrorShot', new Uint8Array(await blob.arrayBuffer()), copy) : false
    if (!ok) say(copy ? 'The screenshot could not be copied.' : 'The screenshot could not be saved.')
  }
  const shootRef = useRef(shoot)
  shootRef.current = shoot

  const openMenu = (at?: { x: number; y: number }) => {
    void calm.invoke('mirrorMenu', { live, control, turned: turn !== 0 }, at)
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
      case 'stop':
        stopControl()
        return
      case 'menu':
        openMenu()
        return
      case 'leave':
        setLeaving(true)
    }
  }

  usePush((event) => {
    if (event.type === 'mirrorPrefs') return setPrefs(event.prefs)
    if (event.type === 'mirrorDo') return run(event.what)
    if (event.type === 'videoStop') {
      setStage({ kind: 'ended', reason: 'stopped' })
      setControl(false)
      setHidden(null)
      return
    }
    if (event.type === 'screenState') {
      setHidden(hiddenNote(event))
      return
    }
    if (event.type === 'controlState') {
      setControl(event.on)
      return
    }
    if (event.type !== 'video') return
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
        keys.current?.ask()
        continue
      }
      const codec = avcCodecString(config.current)
      if (!codec) continue
      const d = ensureDecoder(codec)
      // Behind: skip to a key frame instead of building latency; a skipped delta would smear the picture until then.
      if (d.decodeQueueSize > 6 && !unit.key) {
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
      waitingForKey.current = false
      d.decode(new EncodedVideoChunk({ type: unit.key ? 'key' : 'delta', timestamp: unit.ptsUs, data }))
    }
  })

  // Cmd or Ctrl+S saves a screenshot, in both modes.
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      const command = MAC ? e.metaKey : e.ctrlKey
      if (command && !e.shiftKey && !e.altKey && e.key.toLowerCase() === 's') {
        e.preventDefault()
        void shootRef.current(false)
      }
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [])

  const controls = useControl(screenEl, turn, live && control, () => setControl(false), say, canTouch)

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
  const ui = chromeLayout(win, layout, chrome, MAC, NAV.length)
  // Connecting looks like the phone's own screen, so the controls wait for the pointer; once the share is over they stay.
  const showUi = pointerNear || stage.kind === 'ended'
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
          openMenu({ x: e.clientX, y: e.clientY })
        }}
      >
        <div className="mf-stage" style={{ transformOrigin: `${device.x + device.width / 2}px ${device.y + device.height / 2}px` }}>
          <div data-frame-ui className="mf-top">
            <div className="mf-fade absolute" style={box(ui.close)}>
              <FrameButton label="Close" icon={Cancel01Icon} size={ui.close.width} side="bottom" onClick={() => void calm.invoke('closeWindow')} />
            </div>
            <div className="mf-fade absolute" style={box(ui.options)}>
              <FrameButton
                label="Options"
                icon={MoreHorizontalIcon}
                size={ui.options.width}
                side="bottom"
                onClick={(e) => {
                  const r = e.currentTarget.getBoundingClientRect()
                  openMenu({ x: r.left, y: r.bottom + 6 })
                }}
              />
            </div>
            <div className="absolute flex items-center justify-center" style={box(ui.title)}>
              {live && control ? (
                <ControlPill narrow={ui.title.width < 150} onStop={stopControl} />
              ) : (
                <div className="mf-fade mf-title">
                  <span className="mf-name">{name}</span>
                  {live ? <span className="mf-quiet">View only</span> : null}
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
            >
              <canvas ref={canvas} className={live && !veil ? '' : 'invisible'} style={canvasStyle} />
              <Connecting shown={connecting} name={phoneName?.trim() || CONNECTING.anyPhone} hint={hint} />
              {veil ? (
                <div className="mf-veil" role="status" aria-live="polite">
                  <Silk still />
                  <canvas ref={still} className="mf-still" data-has={hasStill} style={{ ...canvasStyle, transform: `${turn ? `rotate(${turn}deg) ` : ''}scale(1.18)` }} />
                  <div className="mf-veil-note">
                    <span className="mf-veil-icon" aria-hidden>
                      <Icon icon={VEIL_ICON[veil.icon]} size={20} strokeWidth={1.6} />
                    </span>
                    <p className="mf-veil-title">{veil.title}</p>
                    {veil.line ? <p className="mf-veil-line">{veil.line}</p> : null}
                  </div>
                </div>
              ) : null}
              {prefs.framed ? <div className="mf-hole" style={box(hole)} /> : null}
              {prefs.framed ? <div className="mf-glare" /> : null}
              {note ? (
                <div className="mf-note" style={{ top: noteTop }}>
                  {note}
                </div>
              ) : null}
            </div>
          </div>

          {live && control ? (
            <div data-frame-ui className="mf-fade mf-bottom mf-bar mf-nav absolute" role="toolbar" aria-label="Phone buttons" style={box(ui.nav)}>
              {NAV.map((b) => (
                <Tooltip key={b.action}>
                  <TooltipTrigger asChild>
                    <button type="button" aria-label={b.label} style={{ width: ui.navButton, height: ui.navButton }} onClick={() => controls.nav(b.action)}>
                      <Icon icon={b.icon} size={Math.round(ui.navButton * 0.55)} strokeWidth={1.8} />
                    </button>
                  </TooltipTrigger>
                  <TooltipContent side="top">{b.label}</TooltipContent>
                </Tooltip>
              ))}
            </div>
          ) : null}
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
 * Right click is back, middle click home. Points are on the phone's frame, with a manual [turn] undone. While a frame
 * button has the keyboard, keys stay with it; F6 moves there, Escape back.
 */
function useControl(screenEl: RefObject<HTMLDivElement | null>, turn: Turn, on: boolean, onLost: () => void, say: (text: string, once?: boolean) => void, canTouch: RefObject<boolean>) {
  const chain = useRef<Promise<unknown>>(Promise.resolve())
  /** Requests in [chain] not answered yet that a press must not overtake (all but wheel swipes, which a press may cut short). */
  const waiting = useRef(0)
  const touch = useRef<{ start: number; points: TouchPoint[]; id: number; live: boolean } | null>(null)
  const typed = useRef('')
  const typeTimer = useRef<ReturnType<typeof setTimeout> | null>(null)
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
  const finger = useRef<TouchStream | null>(null)
  finger.current ??= new TouchStream((phase, path) =>
    order.current?.push(phase, () => {
      if (phase !== 'down') return void calm.invoke('controlTouch', phase, path).catch(() => {})
      request('control.touch', { phase, path }).catch((e: unknown) => {
        // A phone that turns out not to hold a finger gets whole touches again.
        if (e instanceof RequestError && e.code === 'unsupported') canTouch.current = false
        failed(e)
      })
    }),
  )
  useEffect(() => () => finger.current?.cancel(), [])
  useEffect(() => {
    if (on) return
    touch.current = null
    finger.current?.cancel()
  }, [on])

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

  const flushText = () => {
    if (typeTimer.current) clearTimeout(typeTimer.current)
    typeTimer.current = null
    const text = typed.current
    typed.current = ''
    if (text) send(() => request('control.text', { text }))
  }

  /** Phone presses in flight, so a held key waits for the phone instead of piling up steps. */
  const navBusy = useRef(0)

  const nav = (action: ControlNav, opts: { held?: boolean; done?: () => void } = {}) => {
    if (!on) return
    if (opts.held && navBusy.current > 0) return
    flushText()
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
    say('Click to tap, drag to swipe, scroll to scroll, and type to type. Right click goes back.', true)
    const onKey = (e: KeyboardEvent) => {
      if (e.isComposing) return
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
      const action = keyAction(e, MAC)
      if (!action || action.kind === 'paste') return
      e.preventDefault()
      if (action.kind === 'text') {
        typed.current += action.text
        // Nothing on its way: the key goes now. Keys typed while one is on its way go together a moment later.
        if (waiting.current === 0) return flushText()
        if (typeTimer.current) clearTimeout(typeTimer.current)
        typeTimer.current = setTimeout(flushText, 40)
        return
      }
      flushText()
      if (action.kind === 'key') send(() => request('control.key', { key: action.key }))
      else send(() => request('control.nav', { action: action.action }))
    }
    const onPaste = (e: ClipboardEvent) => {
      const text = e.clipboardData?.getData('text/plain')
      if (!text) return
      e.preventDefault()
      flushText()
      send(() => request('control.text', { text }))
    }
    window.addEventListener('keydown', onKey)
    window.addEventListener('paste', onPaste)
    return () => {
      window.removeEventListener('keydown', onKey)
      window.removeEventListener('paste', onPaste)
      flushText()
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
          wheel.current?.clear()
          markAt(e, true)
          const live = canTouch.current === true
          touch.current = { start: e.timeStamp, points: [{ ...at, t: 0 }], id: e.pointerId, live }
          if (live) finger.current?.down({ ...at, t: 0 })
        },
        onPointerMove: (e) => {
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
        },
        // Right click is back on the phone here, not the window's menu.
        onContextMenu: (e) => {
          e.preventDefault()
          e.stopPropagation()
        },
        onWheel: (e) => {
          const el = screenEl.current
          // A finger already down takes no swipe across it.
          if (!el || touch.current) return
          const at = framePoint(e.clientX, e.clientY, el.getBoundingClientRect())
          // A line-mode wheel (some mice on Linux) counts lines, not pixels.
          const scale = e.deltaMode === 1 ? 40 : 1
          wheel.current?.add(e.deltaX * scale, e.deltaY * scale, at)
        },
      }

  return { screen: handlers, nav }
}
