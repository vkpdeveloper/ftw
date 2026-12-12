import type { PushEvent } from '../../shared/bridge'
import type { ChatStep } from '../../shared/protocol'

/** What a running answer has shown so far, in order: persona bubbles and the steps between them. */
export type LiveItem = { kind: 'text'; text: string } | { kind: 'step'; stepId: string; step: ChatStep }

export type StreamEvent = Extract<PushEvent, { type: 'delta' | 'step' }>

/** [current] with [events] applied in order. */
export function applyStreamEvents(current: LiveItem[], events: StreamEvent[]): LiveItem[] {
  let items = current
  for (const event of events) {
    if (event.type === 'step') {
      const at = items.findIndex((item) => item.kind === 'step' && item.stepId === event.stepId)
      const item: LiveItem = { kind: 'step', stepId: event.stepId, step: event.step }
      items = at < 0 ? [...items, item] : items.map((old, i) => (i === at ? item : old))
      continue
    }
    const last = items.at(-1)
    if (event.bubble || last?.kind !== 'text') items = [...items, { kind: 'text', text: event.text }]
    else items = [...items.slice(0, -1), { kind: 'text', text: last.text + event.text }]
  }
  return items
}

/** Collects items and hands them to [flush] together, once per [schedule]: run soon, give back a cancel. */
export function batcher<T>(flush: (batch: T[]) => void, schedule: (run: () => void) => () => void) {
  let queue: T[] = []
  let cancel: (() => void) | null = null
  const run = () => {
    cancel = null
    const batch = queue
    queue = []
    if (batch.length) flush(batch)
  }
  return {
    push(item: T) {
      queue.push(item)
      cancel ??= schedule(run)
    },
    clear() {
      queue = []
      cancel?.()
      cancel = null
    },
  }
}
