import { useEffect, useRef, useState } from 'react'
import { RequestError, usePush } from './calm'
import { applyStreamEvents, batcher, type LiveItem, type StreamEvent } from './streamItems'

export type { LiveItem }

/** Runs [run] on the next animation frame; a hidden window gets no frames, so a timer stands in. */
function nextFrame(run: () => void): () => void {
  const cancel = () => {
    cancelAnimationFrame(frame)
    clearTimeout(timer)
  }
  const fire = () => {
    cancel()
    run()
  }
  const frame = requestAnimationFrame(fire)
  const timer = setTimeout(fire, 250)
  return cancel
}

/** Runs one streaming assistant request at a time and collects its deltas and steps. */
export function useAssistantStream() {
  const [items, setItems] = useState<LiveItem[]>([])
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const tag = useRef<string | null>(null)
  // Deltas come far more often than frames; the answer redraws once per frame.
  const [pending] = useState(() => batcher<StreamEvent>((events) => setItems((current) => applyStreamEvents(current, events)), nextFrame))
  useEffect(() => () => pending.clear(), [pending])

  usePush((event) => {
    if ((event.type !== 'delta' && event.type !== 'step') || event.tag !== tag.current) return
    pending.push(event)
  })

  /** `start` sends the request with the tag that main uses to push its deltas back. */
  async function run<R>(start: (tag: string) => Promise<R>): Promise<R | null> {
    const mine = `${Date.now()}-${Math.random().toString(36).slice(2)}`
    tag.current = mine
    pending.clear()
    setItems([])
    setError(null)
    setBusy(true)
    try {
      return await start(mine)
    } catch (e) {
      if (tag.current === mine) setError(readableError(e))
      return null
    } finally {
      if (tag.current === mine) setBusy(false)
    }
  }

  const reset = () => {
    tag.current = null
    pending.clear()
    setItems([])
    setError(null)
    setBusy(false)
  }

  const text = items
    .filter((item) => item.kind === 'text')
    .map((item) => item.text)
    .join('\n\n')
  return { items, text, busy, error, run, reset }
}

function readableError(e: unknown): string {
  if (!(e instanceof RequestError)) return 'The phone did not respond'
  if (e.code === 'denied') return 'Sign in to the assistant on the phone first'
  if (e.code === 'busy') return 'The phone is still answering, try again in a moment'
  return e.message
}
