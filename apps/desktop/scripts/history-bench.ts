// Builds a synthetic notification history and times loading and searching it.
//   bun scripts/history-bench.ts [count]
// Nothing here touches the real history; it works in a temp folder. Loading
// and searching run in a second, fresh process, so its memory is the history's.
import { spawnSync } from 'node:child_process'
import { mkdtempSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { NotifHistory } from '../src/main/history'
import { syntheticHistory } from '../test/historyfixture'

if (process.argv[2] === '--load') {
  await measure(process.argv[3])
  process.exit(0)
}

const count = Number(process.argv[2] ?? 200_000)
const dir = mkdtempSync(join(tmpdir(), 'calmos-history-bench-'))
try {
  let t = performance.now()
  const history = new NotifHistory({ dir, delayMs: 10 })
  history.loadSync()
  const { notifs, phones } = syntheticHistory(count)
  let fakeNow = Date.now() - count * 1000
  ;(history as unknown as { now: () => number }).now = () => fakeNow
  for (const [i, notif] of notifs.entries()) {
    fakeNow += 1000
    history.record(phones[i % phones.length], notif)
  }
  console.log(`recorded ${history.count} entries from ${notifs.length} notifications in ${(performance.now() - t).toFixed(0)} ms`)
  t = performance.now()
  await history.compact()
  console.log(`compacted in ${(performance.now() - t).toFixed(0)} ms, ${(history.sizeSync() / 1e6).toFixed(1)} MB on disk`)
  const script = process.argv[1]
  const args = process.execArgv.includes('--expose-gc') ? ['--expose-gc', script, '--load', dir] : [script, '--load', dir]
  spawnSync(process.execPath, args, { stdio: 'inherit' })
} finally {
  rmSync(dir, { recursive: true, force: true })
}

async function measure(dir: string) {
  const gc = (globalThis as { gc?: () => void }).gc ?? (globalThis as { Bun?: { gc(full: boolean): void } }).Bun?.gc.bind(null, true)
  gc?.()
  const before = process.memoryUsage()
  let t = performance.now()
  const fresh = new NotifHistory({ dir })
  // The longest the app waits between two slices of the load.
  let longest = 0
  let last = performance.now()
  const watch = setInterval(() => {
    const now = performance.now()
    longest = Math.max(longest, now - last)
    last = now
  }, 0)
  await fresh.load()
  clearInterval(watch)
  const loadMs = performance.now() - t
  gc?.()
  const after = process.memoryUsage()
  console.log(
    `load: ${loadMs.toFixed(0)} ms for ${fresh.count} entries, longest pause ${longest.toFixed(0)} ms; heap +${((after.heapUsed - before.heapUsed) / 1e6).toFixed(0)} MB, rss +${((after.rss - before.rss) / 1e6).toFixed(0)} MB`,
  )

  const queries: Record<string, string[]> = {
    exact: ['dinner', 'payment', 'delivered', 'meeting', 'priya', 'invoice', 'weekend', 'flight'],
    prefix: ['deli', 'pay', 'meet', 'inv', 'pri', 'week', 'resta', 'fli'],
    typo: ['diner', 'paymnet', 'delivred', 'meetign', 'invocie', 'weeknd', 'restuarant', 'fligth'],
    'two words': ['dinner tonight', 'payment received', 'order delivered', 'meeting tomorrow', 'priya photo', 'flight delayed', 'invoice due', 'weekend plans'],
  }
  const all: number[] = []
  for (const [kind, list] of Object.entries(queries)) {
    const times: number[] = []
    for (let round = 0; round < 5; round++) {
      for (const text of list) {
        const s = performance.now()
        const page = fresh.search({ text, limit: 50 })
        times.push(performance.now() - s)
        if (round === 0 && page.total === 0) console.log(`  no results for "${text}"`)
      }
    }
    all.push(...times)
    console.log(`${kind.padEnd(10)} median ${median(times).toFixed(2)} ms, p95 ${p95(times).toFixed(2)} ms`)
  }
  console.log(`all       median ${median(all).toFixed(2)} ms, p95 ${p95(all).toFixed(2)} ms`)
  const typing = ['d', 'di', 'din', 'dinn', 'dinne', 'dinner']
  console.log(`typing "dinner": ${typing.map((text) => `${text}=${time(() => fresh.search({ text, limit: 50 })).toFixed(1)}`).join(' ')} ms`)
  console.log(`empty search, newest first: ${time(() => fresh.search({ text: '', limit: 50 })).toFixed(2)} ms`)
  console.log(`one app, "dinner": ${time(() => fresh.search({ text: 'dinner', pkg: 'com.example.chat', limit: 50 })).toFixed(2)} ms`)
}

function time(run: () => unknown) {
  const s = performance.now()
  run()
  return performance.now() - s
}
function median(list: number[]) {
  const s = [...list].sort((a, b) => a - b)
  return s[Math.floor(s.length / 2)]
}
function p95(list: number[]) {
  const s = [...list].sort((a, b) => a - b)
  return s[Math.min(s.length - 1, Math.floor(s.length * 0.95))]
}
