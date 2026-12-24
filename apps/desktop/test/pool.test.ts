import { expect, test } from 'bun:test'
import { limiter, limitedBatch, progressSum } from '../src/main/pool'

const tick = () => new Promise((resolve) => setTimeout(resolve, 1))

test('never more than the limit at once, started in the order given, results in order', async () => {
  const run = limiter(4)
  let running = 0
  let most = 0
  const started: number[] = []
  const results = await Promise.all(
    Array.from({ length: 20 }, (_, i) =>
      run(async () => {
        started.push(i)
        running++
        most = Math.max(most, running)
        await new Promise((resolve) => setTimeout(resolve, (i * 7) % 5))
        running--
        return i * 2
      }),
    ),
  )
  expect(most).toBe(4)
  expect(started).toEqual(Array.from({ length: 20 }, (_, i) => i))
  expect(results).toEqual(Array.from({ length: 20 }, (_, i) => i * 2))
})

test('a task that fails rejects only itself and frees its place', async () => {
  const run = limiter(1)
  const failed = run(async () => {
    await tick()
    throw new Error('no')
  })
  const after = run(async () => 'still runs')
  await expect(failed).rejects.toThrow('no')
  expect(await after).toBe('still runs')
  expect(await run(async () => 'and again')).toBe('and again')
})

test('a stopped task can stop the ones waiting behind it', async () => {
  const run = limiter(2)
  let stopped = false
  const ran: number[] = []
  const task = (i: number) =>
    run(async () => {
      if (stopped) return false
      ran.push(i)
      if (i === 1) stopped = true
      else await tick()
      return true
    })
  const results = await Promise.all([0, 1, 2, 3, 4].map(task))
  expect(ran).toEqual([0, 1])
  expect(results).toEqual([true, true, false, false, false])
})

test('limited batch creates only four pending jobs and keeps result order', async () => {
  const release = Promise.withResolvers<void>()
  let started = 0
  const items = Array.from({ length: 120 }, (_, i) => i)
  const work = limitedBatch(items, 4, async (item) => {
    started++
    await release.promise
    return item * 2
  })
  expect(started).toBe(4)
  release.resolve()
  expect(await work).toEqual(items.map((i) => i * 2))
})

test('progress adds finished files to the ones in flight and never goes back', () => {
  const seen: number[] = []
  const progress = progressSum((done) => seen.push(done))
  progress.update(0, 10)
  progress.update(1, 5)
  progress.update(0, 30)
  progress.settle(0, 30)
  progress.update(1, 20)
  progress.settle(1, 20)
  progress.update(2, 1)
  expect(seen).toEqual([10, 15, 35, 50, 51])
  expect(progress.settled).toBe(50)
})
