import { useRef, useState } from 'react'
import type { ChatStep } from '../../shared/protocol'
import { RequestError, usePush } from './calm'

/** What a running answer has shown so far, in order: persona bubbles and the steps between them. */
export type LiveItem = { kind: 'text'; text: string } | { kind: 'step'; stepId: string; step: ChatStep }

/** Runs one streaming assistant request at a time and collects its deltas and steps. */
export function useAssistantStream() {
  const [items, setItems] = useState<LiveItem[]>([])
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const tag = useRef<string | null>(null)

  usePush((event) => {
    if ((event.type !== 'delta' && event.type !== 'step') || event.tag !== tag.current) return
    setItems((current) => {
      if (event.type === 'step') {
        const at = current.findIndex((item) => item.kind === 'step' && item.stepId === event.stepId)
        const item: LiveItem = { kind: 'step', stepId: event.stepId, step: event.step }
        return at < 0 ? [...current, item] : current.map((old, i) => (i === at ? item : old))
      }
      const last = current.at(-1)
      if (event.bubble || last?.kind !== 'text') return [...current, { kind: 'text', text: event.text }]
      return [...current.slice(0, -1), { kind: 'text', text: last.text + event.text }]
    })
  })

  /** `start` sends the request with the tag that main uses to push its deltas back. */
  async function run<R>(start: (tag: string) => Promise<R>): Promise<R | null> {
    const mine = `${Date.now()}-${Math.random().toString(36).slice(2)}`
    tag.current = mine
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
