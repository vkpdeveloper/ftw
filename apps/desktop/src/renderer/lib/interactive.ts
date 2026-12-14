import { useEffect, useState, type RefObject } from 'react'
import { InteractiveWatch, INTERACTIVE_IDLE_MS } from '../../shared/interactive'

/**
 * True while [enabled] and the person works the phone from [el]: the pointer
 * on it and pressed, dragged or scrolled (or a key typed) in the last [idleMs]
 * ([InteractiveWatch]).
 */
export function useInteractive(el: RefObject<HTMLElement | null>, enabled: boolean, idleMs = INTERACTIVE_IDLE_MS): boolean {
  const [on, setOn] = useState(false)
  useEffect(() => {
    const node = el.current
    if (!enabled || !node) return setOn(false)
    const watch = new InteractiveWatch(idleMs)
    let timer: ReturnType<typeof setTimeout> | undefined
    const check = () => {
      clearTimeout(timer)
      timer = undefined
      const now = performance.now()
      setOn(watch.on(now))
      const due = watch.dueIn(now)
      if (due !== null) timer = setTimeout(check, due + 1)
    }
    // Input keeps it on: only a change needs a check, the timer looks again when it may end.
    const pointer = () => {
      watch.pointer(performance.now())
      if (timer === undefined) check()
    }
    // A move with a button held is a drag on the phone; a bare move sends it nothing.
    const move = (e: PointerEvent) => {
      if (e.buttons !== 0) pointer()
      else watch.hover()
    }
    const key = () => {
      watch.key(performance.now())
      if (timer === undefined) check()
    }
    const leave = () => {
      watch.leave()
      check()
    }
    node.addEventListener('pointermove', move)
    node.addEventListener('pointerdown', pointer)
    node.addEventListener('pointerup', pointer)
    node.addEventListener('wheel', pointer, { passive: true })
    node.addEventListener('pointerleave', leave)
    window.addEventListener('keydown', key)
    window.addEventListener('blur', leave)
    return () => {
      clearTimeout(timer)
      node.removeEventListener('pointermove', move)
      node.removeEventListener('pointerdown', pointer)
      node.removeEventListener('pointerup', pointer)
      node.removeEventListener('wheel', pointer)
      node.removeEventListener('pointerleave', leave)
      window.removeEventListener('keydown', key)
      window.removeEventListener('blur', leave)
      setOn(false)
    }
  }, [el, enabled, idleMs])
  return on
}
