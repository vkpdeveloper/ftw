/**
 * Runs at most [limit] tasks at once; the rest wait their turn in the order
 * they were given. A task that throws frees its place and rejects its own
 * promise only.
 */
export function limiter(limit: number): <T>(task: () => Promise<T>) => Promise<T> {
  let running = 0
  const waiting: (() => void)[] = []
  return async <T>(task: () => Promise<T>): Promise<T> => {
    if (running >= limit) await new Promise<void>((resolve) => waiting.push(resolve))
    else running++
    try {
      return await task()
    } finally {
      // A waiting task takes this place over, so running stays the same.
      const wake = waiting.shift()
      if (wake) wake()
      else running--
    }
  }
}

export async function limitedBatch<T, R>(items: readonly T[], limit: number, task: (item: T, index: number) => Promise<R>): Promise<R[]> {
  const results = new Array<R>(items.length)
  let next = 0
  await Promise.all(Array.from({ length: Math.min(limit, items.length) }, async () => {
    while (next < items.length) {
      const i = next++
      results[i] = await task(items[i], i)
    }
  }))
  return results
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
