/**
 * Runs at most [limit] tasks at once; the rest wait their turn in the order
 * they were given. A task that throws frees its place and rejects its own
 * promise only.
 */
export function limiter(limit: number): <T>(task: () => Promise<T>) => Promise<T> {
  let running = 0
  type Waiter = { wake: () => void; next: Waiter | null }
  let first: Waiter | null = null
  let last: Waiter | null = null
  return async <T>(task: () => Promise<T>): Promise<T> => {
    if (running >= limit) {
      await new Promise<void>((resolve) => {
        const waiter: Waiter = { wake: resolve, next: null }
        if (last) last.next = waiter
        else first = waiter
        last = waiter
      })
    } else running++
    try {
      return await task()
    } finally {
      // A waiting task takes this place over, so running stays the same.
      const next = first
      if (next) {
        first = next.next
        if (!first) last = null
        next.wake()
      } else running--
    }
  }
}

/** One progress figure for many files moving at once: bytes of finished files plus each one in flight. */
export function progressSum(report: (done: number) => void) {
  let settled = 0
  const live = new Map<number, number>()
  return {
    update(file: number, bytes: number) {
      live.set(file, bytes)
      let sum = settled
      for (const b of live.values()) sum += b
      report(sum)
    },
    settle(file: number, size: number) {
      live.delete(file)
      settled += size
    },
    get settled() {
      return settled
    },
  }
}
