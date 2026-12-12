import { describe, expect, mock, test } from 'bun:test'
import { tmpdir } from 'node:os'

mock.module('electron', () => ({ app: { getPath: () => tmpdir() } }))
const { PROGRESS_BYTES, PROGRESS_MS, progressWait, Transfers } = await import('../src/main/files')

const MB = 1024 * 1024

describe('transfer progress', () => {
  test('waits for half a megabyte, then for the tenth of a second', () => {
    expect(progressWait(100, 10 * MB, 0, 0, 5_000)).toBeNull()
    expect(progressWait(PROGRESS_BYTES, 10 * MB, 0, 0, 5_000)).toBe(0)
    expect(progressWait(2 * MB, 10 * MB, MB, 5_000, 5_030)).toBe(PROGRESS_MS - 30)
    expect(progressWait(2 * MB, 10 * MB, MB, 5_000, 5_100)).toBe(0)
  })

  test('the end goes out at once', () => {
    expect(progressWait(10 * MB, 10 * MB, 10 * MB - 1, 5_000, 5_001)).toBe(0)
  })

  test('a fast transfer tells the windows a few times, and ends on the full size', async () => {
    const transfers = new Transfers()
    let told = 0
    transfers.onChange = () => told++
    const size = 200 * MB
    const job = transfers.start('big.bin', size, 'in')
    told = 0
    // Every 256 KB, all at once: the old rule sent 400 updates for this.
    for (let done = 256 * 1024; done < size; done += 256 * 1024) job.progress(done)
    expect(told).toBe(1)
    await new Promise((resolve) => setTimeout(resolve, PROGRESS_MS + 30))
    expect(told).toBe(2)
    expect(transfers.list[0].done).toBe(size - 256 * 1024)
    job.progress(size)
    job.finish(true)
    expect(transfers.list[0]).toMatchObject({ done: size, state: 'done' })
    await new Promise((resolve) => setTimeout(resolve, PROGRESS_MS + 30))
    expect(transfers.list[0].done).toBe(size)
  })

  test('a stop shows how far it got and cancels the pending update', async () => {
    const transfers = new Transfers()
    const job = transfers.start('a.bin', 10 * MB, 'out')
    job.progress(MB)
    job.progress(3 * MB)
    job.finish(false, undefined, 'the phone went away')
    await new Promise((resolve) => setTimeout(resolve, PROGRESS_MS + 30))
    expect(transfers.list[0]).toMatchObject({ done: 3 * MB, state: 'failed', reason: 'the phone went away' })
  })
})
