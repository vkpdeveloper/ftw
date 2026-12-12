import {
  ArrowLeft01Icon,
  Cancel01Icon,
  DashboardSquare01Icon,
  Home01Icon,
  MoreHorizontalIcon,
  Notification03Icon,
  SquareIcon,
} from '@hugeicons/core-free-icons'
import { type CSSProperties, type HTMLAttributes, type MouseEvent, type RefObject, useEffect, useLayoutEffect, useRef, useState } from 'react'
import type { MirrorDo } from '../../shared/bridge'
import {
  BAND,
  chromeFor,
  DEFAULT_MIRROR_PREFS,
  fitScreen,
  nextTurn,
  parseScreenSet,
  screenRadius,
  streamTarget,
  turnedSize,
  worthAsking,
  type MirrorPrefs,
  type Size,
  type StreamTarget,
  type Turn,
} from '../../shared/mirrorframe'
import type { ControlNav } from '../../shared/protocol'
import { AccessUnitAssembler, avcCodecString, parameterSets, sameBytes } from '../../shared/video'
import { calm, request, RequestError, usePush } from '../lib/calm'
import { flatPath, framePoint, keyAction, screenPoint, unturnPath, wheelSwipe, type TouchPoint } from '../lib/control'
import { Icon } from '../ui/kit'
import { Tooltip, TooltipContent, TooltipProvider, TooltipTrigger } from '../ui/Tooltip'
import './mirror.css'

// One window, one capture: StrictMode's second effect run must not ask the phone twice.
let starting: ReturnType<typeof request<'screen.start'>> | null = null
/** The stream last asked of the phone, so a resize asks again only for a real change. */
let asked: StreamTarget | null = null

type Stage = { kind: 'asking' } | { kind: 'live' } | { kind: 'ended'; message: string }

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
  const [stage, setStage] = useState<Stage>({ kind: 'asking' })
  const [control, setControl] = useState(false)
  const [frame, setFrame] = useState<Size | null>(null)
  const [turn, setTurn] = useState<Turn>(0)
  const [prefs, setPrefs] = useState<MirrorPrefs>(DEFAULT_MIRROR_PREFS)
  const win = useWindowSize()
  const ratio = usePixelRatio()
  const pointerNear = usePointerNear()
  const decoder = useRef<VideoDecoder | null>(null)
  const assembler = useRef(new AccessUnitAssembler())
  const config = useRef<Uint8Array | null>(null)
  const waitingForKey = useRef(true)
  /** False once the phone said it does not know screen.set (an older phone). */
  const canSet = useRef(true)
  /** Which way the next change of shape turns: set by a manual turn; the phone's own turn guesses. */
  const turnFrom = useRef<number | null>(null)
  const [note, say] = useNote()

  const live = stage.kind === 'live'
  const chrome = chromeFor(prefs.framed)
  const shown = turnedSize(frame ?? UPRIGHT, turn)
  const screen = fitScreen(win, shown, chrome)
  const device = { width: screen.width + 2 * chrome.bezel, height: screen.height + 2 * chrome.bezel }
  const left = Math.round((win.width - device.width) / 2)
  const top = Math.round(chrome.top + Math.max(0, win.height - chrome.top - chrome.bottom - device.height) / 2)
  const radius = screenRadius(screen)
  const landscape = shown.width > shown.height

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
        setStage({ kind: 'live' })
        setControl(started.control === true)
      })
      .catch((e: unknown) => {
        if (!alive) return
        setStage({
          kind: 'ended',
          message: e instanceof RequestError && e.code === 'denied' ? 'The phone said no. Allow screen sharing on the phone to watch it here.' : 'The phone could not share its screen.',
        })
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
    const ctx = canvas.current?.getContext('2d')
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
        }
        picture.close()
      },
      error: () => {
        // A broken frame: drop the decoder and wait for the next key frame.
        decoder.current = null
        waitingForKey.current = true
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
    }
  }

  usePush((event) => {
    if (event.type === 'mirrorPrefs') return setPrefs(event.prefs)
    if (event.type === 'mirrorDo') return run(event.what)
    if (event.type === 'videoStop') {
      setStage({ kind: 'ended', message: 'Sharing stopped on the phone.' })
      setControl(false)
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
      if (waitingForKey.current && !unit.key) continue
      const codec = avcCodecString(config.current)
      if (!codec) continue
      const d = ensureDecoder(codec)
      let data = unit.data
      if (unit.key && !unit.config) {
        data = new Uint8Array(config.current.length + unit.data.length)
        data.set(config.current)
        data.set(unit.data, config.current.length)
      }
      waitingForKey.current = false
      // Drop frames when the decoder falls behind instead of building latency.
      if (d.decodeQueueSize > 6 && !unit.key) continue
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

  const controls = useControl(screenEl, turn, live && control, () => setControl(false), say)

  const quarter = turn === 90 || turn === 270
  const canvasBox = { width: quarter ? screen.height : screen.width, height: quarter ? screen.width : screen.height }
  const canvasStyle: CSSProperties = {
    width: canvasBox.width,
    height: canvasBox.height,
    left: (screen.width - canvasBox.width) / 2,
    top: (screen.height - canvasBox.height) / 2,
    transform: turn ? `rotate(${turn}deg)` : undefined,
  }
  const short = Math.min(screen.width, screen.height)
  const hole = Math.max(6, Math.round(short * 0.034))
  const holeAt = Math.round(short * 0.035)
  const holeStyle: CSSProperties = landscape
    ? { width: hole, height: hole, left: holeAt, top: (screen.height - hole) / 2 }
    : { width: hole, height: hole, top: holeAt, left: (screen.width - hole) / 2 }

  // Close sits where the system puts it: top left on macOS, top right elsewhere.
  const chip = 28
  const chipTop = Math.round((chrome.top - chip) / 2)
  const startX = left
  const endX = left + device.width - chip
  const pillRoom = device.width - 2 * chip - 16
  const navButton = Math.max(24, Math.min(32, Math.floor((win.width - 24) / NAV.length) - 4))
  const navTop = Math.round(top + device.height + (chrome.bottom - (navButton + 6)) / 2)

  return (
    <TooltipProvider delayDuration={400}>
      <div
        className="mf"
        data-show={pointerNear || !live}
        onContextMenu={(e) => {
          e.preventDefault()
          openMenu({ x: e.clientX, y: e.clientY })
        }}
      >
        <div data-frame-ui>
          <div className="mf-fade absolute" style={{ left: MAC ? startX : endX, top: chipTop }}>
            <FrameButton label="Close" icon={Cancel01Icon} size={chip} side="bottom" onClick={() => void calm.invoke('closeWindow')} />
          </div>
          <div className="mf-fade absolute" style={{ left: MAC ? endX : startX, top: chipTop }}>
            <FrameButton
              label="Options"
              icon={MoreHorizontalIcon}
              size={chip}
              side="bottom"
              onClick={(e) => {
                const r = e.currentTarget.getBoundingClientRect()
                openMenu({ x: r.left, y: r.bottom + 6 })
              }}
            />
          </div>
          <div className="absolute flex justify-center" style={{ left: startX + chip + 8, width: Math.max(0, pillRoom), top: chipTop, height: chip }}>
            {live && control ? (
              <div className="mf-live" data-narrow={pillRoom < 150} role="status" aria-live="polite">
                <span className="mf-dot" aria-hidden />
                {pillRoom >= 150 ? <span>Controlling</span> : null}
                <Tooltip>
                  <TooltipTrigger asChild>
                    <button type="button" className="mf-stop" onClick={stopControl}>
                      Stop
                    </button>
                  </TooltipTrigger>
                  <TooltipContent side="bottom">Stop controlling the phone</TooltipContent>
                </Tooltip>
              </div>
            ) : live ? (
              <span className="mf-fade mf-quiet self-center">View only</span>
            ) : null}
          </div>
        </div>

        <div
          ref={deviceEl}
          className="mf-device"
          data-framed={prefs.framed}
          style={{ left, top, width: device.width, height: device.height, borderRadius: radius + chrome.bezel, ['--mf-band' as string]: `${BAND}px` } as CSSProperties}
        >
          {prefs.framed ? <SideKeys device={device} landscape={landscape} onNav={live && control ? controls.nav : null} /> : null}
          <div
            ref={screenEl}
            className={`mf-screen ${live && control ? 'cursor-pointer touch-none' : ''}`}
            style={{ left: chrome.bezel, top: chrome.bezel, width: screen.width, height: screen.height, borderRadius: radius }}
            {...controls.screen}
          >
            <canvas ref={canvas} className={live ? '' : 'opacity-0'} style={canvasStyle} />
            {prefs.framed ? <div className="mf-hole" style={holeStyle} /> : null}
            {stage.kind !== 'live' ? <div className="mf-say">{stage.kind === 'asking' ? 'Allow screen sharing on the phone' : stage.message}</div> : null}
            {note ? (
              <div className="mf-note" style={{ top: landscape ? 10 : holeAt + hole + 10 }}>
                {note}
              </div>
            ) : null}
          </div>
        </div>

        {live && control ? (
          <div data-frame-ui className="absolute inset-x-0 flex justify-center" style={{ top: navTop }}>
            <div className="mf-fade mf-bar mf-nav" role="toolbar" aria-label="Phone buttons">
              {NAV.map((b) => (
                <Tooltip key={b.action}>
                  <TooltipTrigger asChild>
                    <button type="button" aria-label={b.label} style={{ width: navButton, height: navButton }} onClick={() => controls.nav(b.action)}>
                      <Icon icon={b.icon} size={Math.round(navButton * 0.55)} strokeWidth={1.8} />
                    </button>
                  </TooltipTrigger>
                  <TooltipContent side="top">{b.label}</TooltipContent>
                </Tooltip>
              ))}
            </div>
          </div>
        ) : null}
      </div>
    </TooltipProvider>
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

/**
 * Volume keys and the power key on the phone's edge: the right edge upright,
 * the top edge turned. While this computer controls the phone, the volume
 * keys work; the power key is only drawn.
 */
function SideKeys({ device, landscape, onNav }: { device: Size; landscape: boolean; onNav: ((action: ControlNav) => void) | null }) {
  const along = landscape ? device.width : device.height
  const keys: { from: number; to: number; action?: ControlNav; label?: string }[] = [
    { from: 0.2, to: 0.265, action: 'volume_up', label: 'Volume up' },
    { from: 0.269, to: 0.334, action: 'volume_down', label: 'Volume down' },
    { from: 0.39, to: 0.45 },
  ]
  const depth = 3
  return (
    <>
      {keys.map((k, i) => {
        const start = Math.round(along * k.from)
        const length = Math.round(along * (k.to - k.from))
        const style: CSSProperties = landscape
          ? { left: start, top: -depth + 0.5, width: length, height: depth }
          : { left: device.width - 0.5, top: start, width: depth, height: length }
        const side = landscape ? 'top' : 'right'
        if (!onNav || !k.action) return <div key={i} className="mf-key" data-side={side} style={style} aria-hidden />
        const action = k.action
        return (
          <Tooltip key={i}>
            <TooltipTrigger asChild>
              <button type="button" className="mf-key" data-side={side} style={style} aria-label={k.label} onClick={() => onNav(action)} />
            </TooltipTrigger>
            <TooltipContent side={landscape ? 'top' : 'right'}>{k.label}</TooltipContent>
          </Tooltip>
        )
      })}
    </>
  )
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

/** True while the pointer moved over the window lately; the frame's buttons show then. */
function usePointerNear(ms = 2000): boolean {
  const [near, setNear] = useState(false)
  useEffect(() => {
    let timer: ReturnType<typeof setTimeout> | undefined
    const wake = () => {
      setNear(true)
      clearTimeout(timer)
      timer = setTimeout(() => setNear(false), ms)
    }
    const leave = () => {
      clearTimeout(timer)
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
 * Mouse, wheel and keyboard on the screen, sent to the phone in order. A
 * touch is sent when the button comes up, with its timing, so a long press
 * or a press-and-drag replays as one. Right click is back, middle click home.
 * Points are on the phone's frame, with a manual [turn] undone. While a frame
 * button has the keyboard, keys stay with it; F6 moves there, Escape back.
 */
function useControl(screenEl: RefObject<HTMLDivElement | null>, turn: Turn, on: boolean, onLost: () => void, say: (text: string, once?: boolean) => void) {
  const chain = useRef<Promise<unknown>>(Promise.resolve())
  const touch = useRef<{ start: number; points: TouchPoint[]; id: number } | null>(null)
  const typed = useRef('')
  const typeTimer = useRef<ReturnType<typeof setTimeout> | null>(null)
  const wheel = useRef<{ dx: number; dy: number; at: { x: number; y: number }; timer: ReturnType<typeof setTimeout> } | null>(null)

  /** Requests go one after another, so a tap never overtakes the text before it. */
  const send = (run: () => Promise<unknown>) => {
    chain.current = chain.current.then(run).catch((e: unknown) => {
      if (!(e instanceof RequestError)) return
      if (e.code === 'denied') {
        onLost()
        say('The phone stopped control. The screen is view only now.')
      } else say(e.message, true)
    })
  }

  const flushText = () => {
    if (typeTimer.current) clearTimeout(typeTimer.current)
    typeTimer.current = null
    const text = typed.current
    typed.current = ''
    if (text) send(() => request('control.text', { text }))
  }

  const nav = (action: ControlNav) => {
    if (!on) return
    flushText()
    send(() => request('control.nav', { action }))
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

  const pointAt = (e: { clientX: number; clientY: number }) => {
    const el = screenEl.current
    return el ? screenPoint(e.clientX, e.clientY, el.getBoundingClientRect(), turn) : null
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
          touch.current = { start: performance.now(), points: [{ ...at, t: 0 }], id: e.pointerId }
        },
        onPointerMove: (e) => {
          const current = touch.current
          if (!current || current.id !== e.pointerId) return
          const at = pointAt(e)
          if (!at) return
          const t = performance.now() - current.start
          const last = current.points[current.points.length - 1]
          if (t - last.t < 8) return
          current.points.push({ ...at, t })
        },
        onPointerUp: (e) => {
          const current = touch.current
          if (!current || current.id !== e.pointerId) return
          touch.current = null
          const at = pointAt(e)
          if (at) current.points.push({ ...at, t: performance.now() - current.start })
          const path = flatPath(current.points)
          send(() => request('control.gesture', { path }))
        },
        onPointerCancel: () => {
          touch.current = null
        },
        // Right click is back on the phone here, not the window's menu.
        onContextMenu: (e) => {
          e.preventDefault()
          e.stopPropagation()
        },
        onWheel: (e) => {
          const el = screenEl.current
          if (!el) return
          const rect = el.getBoundingClientRect()
          // The wheel moves the picture as shown; the swipe is turned back onto the phone's frame after.
          const at = framePoint(e.clientX, e.clientY, rect)
          // A line-mode wheel (some mice on Linux) counts lines, not pixels.
          const scale = e.deltaMode === 1 ? 40 : 1
          const pending = wheel.current
          if (pending) {
            pending.dx += e.deltaX * scale
            pending.dy += e.deltaY * scale
            return
          }
          const shownTurn = turn
          wheel.current = {
            dx: e.deltaX * scale,
            dy: e.deltaY * scale,
            at,
            timer: setTimeout(() => {
              const done = wheel.current
              wheel.current = null
              if (!done || (done.dx === 0 && done.dy === 0)) return
              const path = flatPath(unturnPath(wheelSwipe(done.at, done.dx, done.dy, rect), shownTurn))
              send(() => request('control.gesture', { path }))
            }, 90),
          }
        },
      }

  return { screen: handlers, nav }
}
