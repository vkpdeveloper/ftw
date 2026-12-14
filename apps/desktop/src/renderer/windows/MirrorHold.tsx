import { type MutableRefObject, type RefObject, useEffect, useRef, useState } from 'react'
import { CLEAR_PICTURE, FrameHold, isBlack, type PictureState } from '../../shared/blackframe'
import { cropPixels, READ_EVERY, readArea, sampleLayout } from '../../shared/mirrorsample'
import { BlankStrip, DARK_LOOK, nextLook, readStrip, readTop, type BarLook, type StripReading } from '../../shared/statusbar'

/** The kept picture and what the window knows of the live one. */
export interface PictureHold extends PictureState {
  /** The canvas the kept picture goes in, shown over the live one while [held]. */
  hold: RefObject<HTMLCanvasElement | null>
  /** The same as [held] and [black], set as each reading is made, for code that runs on timers. */
  holding: RefObject<boolean>
  blackNow: RefObject<boolean>
}

/** The top of the picture as the bar needs it: whether the strip is blank, and how the bar drawn there should look. */
export interface TopStrip {
  blank: boolean
  look: BarLook
}

/** What one shared read of the picture tells the window. */
export interface PictureRead {
  picture: PictureHold
  /** Whether the top is a blank strip, from reads made while [wantTop] was set: the window shows a bar only while it still wants one. */
  top: TopStrip
  /** Set by the window as it draws: whether a bar may be drawn over the top now (upright, live, nothing over it). The top is read only while it is set. */
  wantTop: MutableRefObject<boolean>
}

/**
 * One reading of the picture in [canvas], at most twice a second while
 * [on], and only when a new frame came in since the last ([frames] counts
 * them); an unchanged picture counts as the same reading. The picture is
 * shrunk on the GPU into one small canvas, the whole of it for the black
 * check and its top for the status bar check, and only that small copy is
 * read back, once. Nothing runs on the draw path.
 *
 * Black: whether the picture has gone fully black, and the last good one to
 * show over it while it stays so. While the picture is good it is copied,
 * full size, into the hold canvas about once a second, only when a new frame
 * came in since the last copy: a copy on the GPU, never a read.
 *
 * Top: while [wantTop] is set, whether the top is a blank strip where the
 * phone's status bar should be, and the colour of the app just under it.
 * While a kept picture shows over a black one, the strip is not read (nor
 * kept from the black frame that started the hold) and the bar stays as it
 * was over the kept picture; it is read afresh once the hold ends.
 */
export function usePictureRead(canvas: RefObject<HTMLCanvasElement | null>, frames: RefObject<number>, on: boolean): PictureRead {
  const hold = useRef<HTMLCanvasElement>(null)
  const holding = useRef(false)
  const blackNow = useRef(false)
  const wantTop = useRef(false)
  const [state, setState] = useState<PictureState>(CLEAR_PICTURE)
  const [blank, setBlank] = useState(false)
  const [look, setLook] = useState<BarLook>(DARK_LOOK)
  // The look set last. It outlives the effect, so a restart compares new readings with the bar as it is.
  const stored = useRef<BarLook>(DARK_LOOK)
  useEffect(() => {
    if (!on) {
      setState(CLEAR_PICTURE)
      setBlank(false)
      return
    }
    const keeper = new FrameHold()
    let strip = new BlankStrip()
    const small = document.createElement('canvas')
    // Left on the GPU, so the shrinking happens there and a read brings back only the small copy.
    const ctx = small.getContext('2d', { willReadFrequently: false })
    let seen = -1
    let topSeen = -1
    let black = false
    let last: StripReading | null = null
    let topWas = false
    const timer = setInterval(() => {
      const el = canvas.current
      if (!el || !ctx || el.width < 2 || el.height < 2) return
      const top = wantTop.current
      if (!top && topWas) {
        strip = new BlankStrip()
        last = null
        setBlank(false)
      }
      topWas = top
      const count = frames.current ?? 0
      const fresh = count !== seen
      // The top is read with the black check, unless a kept picture covers a black one.
      const readTopNow = top && !holding.current && (count !== topSeen || !last)
      // What this read finds at the top, kept only once it is known that no kept picture covers the frame.
      let reading: StripReading | null = null
      let lookNext: BarLook | null = null
      if (fresh || readTopNow) {
        seen = count
        if (readTopNow) topSeen = count
        const layout = sampleLayout({ width: el.width, height: el.height })
        if (small.width !== layout.size.width || small.height !== layout.size.height) {
          small.width = layout.size.width
          small.height = layout.size.height
        }
        // Smoothed as it shrinks, so thin text on a dark screen and the strokes of a clock still show.
        ctx.imageSmoothingEnabled = true
        ctx.imageSmoothingQuality = 'high'
        const { whole, top: box } = layout
        ctx.drawImage(el, 0, 0, el.width, el.height, whole.x, whole.y, whole.width, whole.height)
        if (readTopNow) ctx.drawImage(el, 0, 0, el.width, box.from, box.x, box.y, box.width, box.height)
        const area = readArea(layout, readTopNow)
        const data = ctx.getImageData(area.x, area.y, area.width, area.height).data
        black = isBlack(cropPixels(data, area, whole), whole.width, whole.height)
        if (readTopNow) {
          const topData = cropPixels(data, area, box)
          reading = readStrip(topData, box.width, box.stripRows)
          // The colour matters only while a bar is drawn, or about to be.
          if (reading.dark) lookNext = nextLook(stored.current, readTop(topData, box.width, box.height, box.stripRows))
        }
      }
      const step = keeper.push(black, { width: el.width, height: el.height }, performance.now(), fresh)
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
      const wasHolding = holding.current
      holding.current = step.hold
      blackNow.current = black
      setState((was) => (was.black === black && was.held === step.hold ? was : { black, held: step.hold }))
      // A black frame that starts a hold leaves the strip and the bar as they were over the kept picture.
      if (!step.hold && wasHolding) {
        // The live picture shows again: its top is read afresh at the next look.
        last = null
      } else if (!step.hold && reading) {
        last = reading
        if (lookNext) {
          stored.current = lookNext
          setLook(lookNext)
        }
      }
      if (top && !step.hold && last) setBlank(strip.push(last))
    }, READ_EVERY)
    return () => {
      clearInterval(timer)
      holding.current = false
      blackNow.current = false
    }
  }, [on])
  return {
    picture: { ...state, hold, holding, blackNow },
    top: { blank, look },
    wantTop,
  }
}
