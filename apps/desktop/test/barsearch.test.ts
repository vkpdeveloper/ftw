import { describe, expect, test } from 'bun:test'
import { LatestAsk, mergeBelow, type Timers } from '../src/shared/barsearch'

/** Timers the test moves by hand. */
function clock() {
  let now = 0
  let next = 1
  const waiting = new Map<number, { at: number; run: () => void }>()
  const timers: Timers = {
    set: (run, ms) => {
      const id = next++
      waiting.set(id, { at: now + ms, run })
      return id
    },
    clear: (id) => void waiting.delete(id as number),
  }
  const advance = (ms: number) => {
    now += ms
    for (const [id, t] of [...waiting].sort((a, b) => a[1].at - b[1].at)) {
      if (t.at > now) continue
      waiting.delete(id)
      t.run()
    }
  }
  return { timers, advance, pending: () => waiting.size }
}

/** An ask whose answers the test sends, in any order. */
function phone() {
  const asked: { q: string; answer: (rows: string[]) => void }[] = []
  const ask = (q: string) => new Promise<string[]>((resolve) => asked.push({ q, answer: resolve }))
  return { asked, ask }
}

const flush = () => new Promise((resolve) => setTimeout(resolve, 0))

describe('phone file search while typing', () => {
  test('nothing under two characters, and only after a 120 ms pause', () => {
    const c = clock()
    const p = phone()
    const search = new LatestAsk({ minChars: 2, waitMs: 120, ask: p.ask, land: () => {}, timers: c.timers })
    search.type('i')
    c.advance(500)
    expect(p.asked).toHaveLength(0)
    search.type('in')
    c.advance(100)
    search.type('inv')
    c.advance(100)
    search.type('invo')
    c.advance(119)
    expect(p.asked).toHaveLength(0)
    c.advance(1)
    expect(p.asked.map((a) => a.q)).toEqual(['invo'])
  })

  test('an older answer that comes late is dropped', async () => {
    const c = clock()
    const p = phone()
    const landed: [string, string[]][] = []
    const search = new LatestAsk({ minChars: 2, waitMs: 120, ask: p.ask, land: (text, rows) => void landed.push([text, rows]), timers: c.timers })
    search.type('inv')
    c.advance(120)
    search.type('invoice ')
    c.advance(120)
    expect(p.asked.map((a) => a.q)).toEqual(['inv', 'invoice'])
    p.asked[1].answer(['invoice.pdf'])
    p.asked[0].answer(['inventory.xlsx', 'invoice.pdf'])
    await flush()
    // Landed under the text as typed, so the bar shows it only while that text is in the field.
    expect(landed).toEqual([['invoice ', ['invoice.pdf']]])
  })

  test('cancelled (the bar hid, or the phone went away): nothing lands', async () => {
    const c = clock()
    const p = phone()
    const landed: string[] = []
    const search = new LatestAsk({ minChars: 2, waitMs: 120, ask: p.ask, land: (text) => void landed.push(text), timers: c.timers })
    search.type('tax')
    c.advance(120)
    search.type('taxes')
    search.cancel()
    expect(c.pending()).toBe(0)
    p.asked[0].answer(['tax.pdf'])
    await flush()
    expect(landed).toEqual([])
  })

  test('a failed ask lands nothing and breaks nothing', async () => {
    const c = clock()
    const landed: string[] = []
    let n = 0
    const search = new LatestAsk({
      minChars: 2,
      waitMs: 120,
      ask: async (q) => {
        if (n++ === 0) throw new Error('unsupported')
        return [q]
      },
      land: (text) => void landed.push(text),
      timers: c.timers,
    })
    search.type('ab')
    c.advance(120)
    await flush()
    search.type('abc')
    c.advance(120)
    await flush()
    expect(landed).toEqual(['abc'])
  })

  test('rows that land go below the ones shown, each once', () => {
    const shown = [{ id: 'a' }, { id: 'b' }]
    expect(mergeBelow(shown, [{ id: 'b' }, { id: 'c' }, { id: 'c' }])).toEqual([{ id: 'a' }, { id: 'b' }, { id: 'c' }])
    expect(mergeBelow(shown, [])).toBe(shown)
  })
})
