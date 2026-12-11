import { ArrowLeft01Icon, Home01Icon, Notification03Icon, SquareIcon } from '@hugeicons/core-free-icons'
import { type CanvasHTMLAttributes, type RefObject, useEffect, useRef, useState } from 'react'
import type { ControlNav } from '../../shared/protocol'
import { AccessUnitAssembler, avcCodecString, parameterSets } from '../../shared/video'
import { calm, request, RequestError, usePush } from '../lib/calm'
import { flatPath, framePoint, keyAction, wheelSwipe, type TouchPoint } from '../lib/control'
import { Icon } from '../ui/kit'

// One window, one capture: StrictMode's second effect run must not ask the phone twice.
let starting: ReturnType<typeof request<'screen.start'>> | null = null

type Stage = { kind: 'asking' } | { kind: 'live' } | { kind: 'ended'; message: string }

const MAC = navigator.platform.toLowerCase().includes('mac')

/**
 * The phone's screen: H.264 access units from the phone, decoded with
 * WebCodecs. When the phone allows it (Control from computers), clicks,
 * drags, the wheel and the keyboard here drive the phone too.
 */
export function Mirror() {
  const canvas = useRef<HTMLCanvasElement>(null)
  const [stage, setStage] = useState<Stage>({ kind: 'asking' })
  const [control, setControl] = useState(false)
  const decoder = useRef<VideoDecoder | null>(null)
  const assembler = useRef(new AccessUnitAssembler())
  const config = useRef<Uint8Array | null>(null)
  const waitingForKey = useRef(true)

  useEffect(() => {
    document.title = 'Phone screen'
    let alive = true
    starting ??= request('screen.start', { maxSize: 1280 })
    starting
      .then((started) => {
        if (!alive) return
        const el = canvas.current
        if (el) {
          el.width = started.width
          el.height = started.height
        }
        void calm.invoke('resizeMirror', started.width, started.height)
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

  const ensureDecoder = (codec: string) => {
    if (decoder.current && decoder.current.state !== 'closed') return decoder.current
    const ctx = canvas.current?.getContext('2d')
    const d = new VideoDecoder({
      output: (frame) => {
        const el = canvas.current
        if (el && ctx) {
          if (el.width !== frame.displayWidth || el.height !== frame.displayHeight) {
            el.width = frame.displayWidth
            el.height = frame.displayHeight
          }
          ctx.drawImage(frame, 0, 0)
        }
        frame.close()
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

  usePush((event) => {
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
        config.current = parameterSets(unit.data) ?? config.current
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

  const live = stage.kind === 'live'
  const controls = useControl(canvas, live && control, () => setControl(false))

  return (
    <div className="group relative grid h-full place-items-center bg-black">
      <canvas
        ref={canvas}
        className={`max-h-full max-w-full ${live ? '' : 'opacity-0'} ${live && control ? 'cursor-pointer touch-none' : ''}`}
        {...controls.canvas}
      />
      {stage.kind !== 'live' ? (
        <div className="absolute inset-0 grid place-items-center px-8 text-center text-[14.5px] leading-relaxed text-white/70">
          {stage.kind === 'asking' ? 'Allow screen sharing on the phone' : stage.message}
        </div>
      ) : null}
      {live && control ? <NavBar onNav={controls.nav} /> : null}
      {controls.note ? (
        <div className="pointer-events-none absolute left-1/2 top-3 max-w-[90%] -translate-x-1/2 rounded-full bg-black/75 px-3 py-1.5 text-center text-[12.5px] text-white/90">
          {controls.note}
        </div>
      ) : null}
    </div>
  )
}

/** Back, home, recents and notifications, shown while the mouse is over the window. */
function NavBar({ onNav }: { onNav: (action: ControlNav) => void }) {
  const buttons: { action: ControlNav; label: string; icon: typeof Home01Icon }[] = [
    { action: 'back', label: 'Back', icon: ArrowLeft01Icon },
    { action: 'home', label: 'Home', icon: Home01Icon },
    { action: 'recents', label: 'Recent apps', icon: SquareIcon },
    { action: 'notifications', label: 'Notifications', icon: Notification03Icon },
  ]
  return (
    <div className="absolute bottom-3 left-1/2 flex -translate-x-1/2 gap-1 rounded-full bg-black/70 p-1 opacity-0 transition-opacity group-hover:opacity-100">
      {buttons.map((b) => (
        <button
          key={b.action}
          type="button"
          title={b.label}
          aria-label={b.label}
          className="grid h-9 w-9 place-items-center rounded-full text-white/85 hover:bg-white/15"
          onClick={() => onNav(b.action)}
        >
          <Icon icon={b.icon} size={18} />
        </button>
      ))}
    </div>
  )
}

/**
 * Mouse, wheel and keyboard on the mirror, sent to the phone in order. A
 * touch is sent when the button comes up, with its timing, so a long press
 * or a press-and-drag replays as one. Right click is back, middle click home.
 */
function useControl(canvas: RefObject<HTMLCanvasElement | null>, on: boolean, onLost: () => void) {
  const [note, setNote] = useState<string | null>(null)
  const chain = useRef<Promise<unknown>>(Promise.resolve())
  const touch = useRef<{ start: number; points: TouchPoint[]; id: number } | null>(null)
  const typed = useRef('')
  const typeTimer = useRef<ReturnType<typeof setTimeout> | null>(null)
  const wheel = useRef<{ dx: number; dy: number; at: { x: number; y: number }; timer: ReturnType<typeof setTimeout> } | null>(null)
  const noteTimer = useRef<ReturnType<typeof setTimeout> | null>(null)
  const told = useRef(new Set<string>())

  const say = (text: string, once = false) => {
    if (once && told.current.has(text)) return
    told.current.add(text)
    setNote(text)
    if (noteTimer.current) clearTimeout(noteTimer.current)
    noteTimer.current = setTimeout(() => setNote(null), 4000)
  }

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
    const el = canvas.current
    return el ? framePoint(e.clientX, e.clientY, el.getBoundingClientRect()) : null
  }

  const canvasHandlers: CanvasHTMLAttributes<HTMLCanvasElement> = !on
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
        onContextMenu: (e) => e.preventDefault(),
        onWheel: (e) => {
          const el = canvas.current
          const at = pointAt(e)
          if (!el || !at) return
          const rect = el.getBoundingClientRect()
          // A line-mode wheel (some mice on Linux) counts lines, not pixels.
          const scale = e.deltaMode === 1 ? 40 : 1
          const pending = wheel.current
          if (pending) {
            pending.dx += e.deltaX * scale
            pending.dy += e.deltaY * scale
            return
          }
          const next = {
            dx: e.deltaX * scale,
            dy: e.deltaY * scale,
            at,
            timer: setTimeout(() => {
              const done = wheel.current
              wheel.current = null
              if (!done || (done.dx === 0 && done.dy === 0)) return
              const path = flatPath(wheelSwipe(done.at, done.dx, done.dy, rect))
              send(() => request('control.gesture', { path }))
            }, 90),
          }
          wheel.current = next
        },
      }

  return { canvas: canvasHandlers, nav, note }
}
