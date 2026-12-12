import { useEffect, useRef, type RefObject } from 'react'
import type { Turn } from '../../shared/mirrorframe'
import { request, RequestError, calm } from '../lib/calm'
import type { TouchOrder } from '../lib/control'
import { PinchControl } from './pinchcontrol'

/** Said once to someone pinching a phone that can't take a pinch yet. */
export const PINCH_OLD_PHONE = 'Pinching needs a newer version of the app on the phone.'

/**
 * Pinch on the phone's screen while the computer controls it ([on]): a
 * trackpad pinch (wheel events with ctrl held) and, through the returned
 * [PinchControl], Alt and drag. Only to phones whose hello lists `pinch`
 * ([canPinch]); with any other, ctrl and the wheel do nothing but say so
 * once. Either way the window's own page never zooms. Parts go in [order],
 * behind earlier input, the way a touch's do.
 */
export function usePinch(opts: {
  screenEl: RefObject<HTMLDivElement | null>
  turn: Turn
  on: boolean
  canPinch: boolean
  /** A one-finger touch is down: no pinch starts across it. */
  touching: () => boolean
  /** A pinch is starting from the wheel: lets go of anything it takes the place of. */
  starting?: () => void
  order: RefObject<TouchOrder | null>
  failed: (e: unknown) => void
  say: (text: string, once?: boolean) => void
}): { pinch: RefObject<PinchControl | null>; ready: () => boolean } {
  const { screenEl, on } = opts
  const latest = useRef(opts)
  latest.current = opts
  /** Off once the phone said it can't pinch after all. */
  const refused = useRef(false)
  /** The phone takes a pinch now: it lists `pinch` and has not refused one. */
  const ready = () => latest.current.canPinch && !refused.current

  const pinch = useRef<PinchControl | null>(null)
  pinch.current ??= new PinchControl(
    () => screenEl.current,
    () => latest.current.turn,
    (phase, path) =>
      latest.current.order.current?.push(phase, () => {
        if (phase !== 'down') return void calm.invoke('controlPinch', phase, path).catch(() => {})
        request('control.pinch', { phase, path }).catch((e: unknown) => {
          if (e instanceof RequestError && e.code === 'unsupported') refused.current = true
          latest.current.failed(e)
        })
      }),
  )

  // Two dots while control is on; the fingers lift when it ends.
  useEffect(() => {
    const p = pinch.current
    if (!on || !p) return
    p.show(screenEl.current)
    return () => {
      p.cancel()
      p.show(null)
    }
  }, [on])

  // React's wheel listener is passive, and a passive one can't keep ctrl and the wheel (a trackpad pinch) from zooming the page.
  useEffect(() => {
    const onWheel = (e: WheelEvent) => {
      if (!e.ctrlKey) return
      e.preventDefault()
      const { on, touching, say } = latest.current
      const el = screenEl.current
      if (!on || !el || !(e.target instanceof Node) || !el.contains(e.target) || touching()) return
      if (!ready()) return say(PINCH_OLD_PHONE, true)
      latest.current.starting?.()
      pinch.current?.wheelAt(e)
    }
    window.addEventListener('wheel', onWheel, { passive: false })
    return () => window.removeEventListener('wheel', onWheel)
  }, [])

  return { pinch, ready }
}
