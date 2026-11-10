import { useRef, useState } from 'react'
import { RequestError, usePush } from './calm'

/** Runs one streaming assistant request at a time and collects its appended deltas. */
export function useAssistantStream() {
  const [text, setText] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const tag = useRef<string | null>(null)
  const collected = useRef('')

  usePush((event) => {
    if (event.type !== 'delta' || event.tag !== tag.current) return
    collected.current += event.text
    setText(collected.current)
  })

  /** `start` sends the request with the tag that main uses to push its deltas back. */
  async function run<R extends { text?: string }>(start: (tag: string) => Promise<R>): Promise<R | null> {
    const mine = `${Date.now()}-${Math.random().toString(36).slice(2)}`
    tag.current = mine
    collected.current = ''
    setText('')
    setError(null)
    setBusy(true)
    try {
      const result = await start(mine)
      // The final reply may carry the full text; prefer it over the deltas when present.
      const full = result.text || collected.current
      if (tag.current === mine) setText(full)
      return { ...result, text: full }
    } catch (e) {
      if (tag.current === mine) {
        setError(
          e instanceof RequestError && e.code === 'denied'
            ? 'Sign in to the assistant on the phone first'
            : e instanceof RequestError && e.code === 'busy'
              ? 'The phone is still answering, try again in a moment'
              : e instanceof RequestError
                ? e.message
                : 'The phone did not respond',
        )
      }
      return null
    } finally {
      if (tag.current === mine) setBusy(false)
    }
  }

  const reset = () => {
    tag.current = null
    setText('')
    setError(null)
    setBusy(false)
  }

  return { text, busy, error, run, reset }
}
