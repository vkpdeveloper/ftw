import { type RefObject, useEffect, useRef, useState } from 'react'
import { blackSample, CLEAR_PICTURE, FrameHold, isBlack, type PictureState } from '../../shared/blackframe'
import { SAMPLE_EVERY } from '../../shared/statusbar'

/** The kept picture and what the window knows of the live one. */
export interface PictureHold extends PictureState {
  /** The canvas the kept picture goes in, shown over the live one while [held]. */
  hold: RefObject<HTMLCanvasElement | null>
  /** The same as [held] and [black], set as each reading is made, for code that runs on timers. */
  holding: RefObject<boolean>
  blackNow: RefObject<boolean>
}

/**
 * Whether the picture in [canvas] has gone fully black, and the last good
 * picture to show over it while it stays so. While [on], a small copy of the
 * whole picture is read a few times a second, and only when a new frame came
 * in since the last read ([frames] counts them), as the status bar check
 * does. The picture shrinks on the GPU and only the small copy is read back.
 * While the picture is good it is copied, full size, into [hold] about once a
 * second: a copy on the GPU, never a read. Nothing runs on the draw path.
 */
export function usePictureHold(canvas: RefObject<HTMLCanvasElement | null>, frames: RefObject<number>, on: boolean): PictureHold {
  const hold = useRef<HTMLCanvasElement>(null)
  const holding = useRef(false)
  const blackNow = useRef(false)
  const [state, setState] = useState<PictureState>(CLEAR_PICTURE)
  useEffect(() => {
    if (!on) {
      setState(CLEAR_PICTURE)
      return
    }
    const keeper = new FrameHold()
    const small = document.createElement('canvas')
    // Left on the GPU, so the shrinking happens there and a read brings back only the small copy.
    const ctx = small.getContext('2d', { willReadFrequently: false })
    let seen = -1
    let black = false
    const timer = setInterval(() => {
      const el = canvas.current
      if (!el || !ctx || el.width < 2 || el.height < 2) return
      const count = frames.current ?? 0
      if (count !== seen) {
        seen = count
        const sample = blackSample({ width: el.width, height: el.height })
        if (small.width !== sample.width || small.height !== sample.height) {
          small.width = sample.width
          small.height = sample.height
        }
        // Smoothed as it shrinks, so thin text on a dark screen still shows as more than black.
        ctx.imageSmoothingEnabled = true
        ctx.imageSmoothingQuality = 'high'
        ctx.drawImage(el, 0, 0, sample.width, sample.height)
        black = isBlack(ctx.getImageData(0, 0, sample.width, sample.height).data, sample.width, sample.height)
      }
      const step = keeper.push(black, { width: el.width, height: el.height }, performance.now())
      if (step.keep) {
        const out = hold.current
        const outCtx = out?.getContext('2d', { alpha: false })
        if (out && outCtx) {
          if (out.width !== el.width || out.height !== el.height) {
            out.width = el.width
            out.height = el.height
          }
          // The frame just read, so the kept picture is never a black one.
          outCtx.drawImage(el, 0, 0)
        } else {
          keeper.drop()
        }
      }
      holding.current = step.hold
      blackNow.current = black
      setState((was) => (was.black === black && was.held === step.hold ? was : { black, held: step.hold }))
    }, SAMPLE_EVERY)
    return () => {
      clearInterval(timer)
      holding.current = false
      blackNow.current = false
    }
  }, [on])
  return { ...state, hold, holding, blackNow }
}
