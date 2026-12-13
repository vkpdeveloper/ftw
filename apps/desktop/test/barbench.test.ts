import { expect, test } from 'bun:test'
import { barProviders, barQueryProviders, emptyBarData, type BarData } from '../src/shared/bar'
import { emptyMemory, Palette } from '../src/shared/palette'
import type { Feature } from '../src/shared/protocol'

// The speed budget: a keystroke ranks 5,000 rows in well under a frame.
const BUDGET_MS = 8
const NOW = Date.UTC(2026, 11, 13, 12)

const FIRST = 'Aabha Anna Arjun Bela Chetan Divya Esha Farhan Gauri Harsh Isha Jay Kavya Lalit Meera Mom Nikhil Om Priya Rahul Sana Tara Uday Vikram Zoya'.split(' ')
const LAST = 'Shah Rao Iyer Khan Gupta Mehta Nair Das Sen Bose Pillai Reddy Joshi Kapoor Malhotra Verma Singh Patel Menon Kulkarni'.split(' ')
const WORDS = 'apple bank call dinner email family garden holiday invoice journal kitchen lunch meeting notes office party quarter receipt school travel umbrella visit weekend yoga zoom budget doctor flight grocery hotel insurance laptop mortgage parcel recipe salary ticket'.split(' ')

function words(seed: number, count: number) {
  let x = seed
  const out: string[] = []
  for (let i = 0; i < count; i++) {
    x = (x * 1103515245 + 12345) % 2147483648
    out.push(WORDS[x % WORDS.length] + (x % 7 === 0 ? String(x % 100) : ''))
  }
  return out.join(' ')
}

function bigData(): BarData {
  const features: Feature[] = ['device', 'launcher', 'deep', 'camera', 'media', 'profiles', 'screen', 'files', 'links', 'otp', 'photos', 'screentime', 'notifications', 'apps', 'sync', 'assistant', 'chats', 'calls', 'contacts', 'system', 'clock', 'glance']
  const apps = Array.from({ length: 600 }, (_, i) => ({ pkg: `com.vendor${i}.app${i}`, label: i % 3 ? `${words(i, 1)} ${['Pro', 'Lite', 'Go', 'Plus'][i % 4]}` : `App${i} ${words(i + 7, 1)}` }))
  apps.push({ pkg: 'com.whatsapp', label: 'WhatsApp' }, { pkg: 'com.instagram.android', label: 'Instagram' })
  return {
    ...emptyBarData('darwin'),
    phone: { id: 'p1', name: 'Nord', connected: true, path: 'lan', relayed: false, features, lastSeen: NOW, nextTry: null },
    device: { battery: 80, charging: false, ringer: 'normal', dnd: false },
    apps,
    tasks: Array.from({ length: 1700 }, (_, i) => ({ id: `t${i}`, text: words(i * 3 + 1, 5), done: false })),
    notes: Array.from({ length: 2400 }, (_, i) => ({ id: `n${i}`, text: `${words(i * 5 + 2, 4)}\n${words(i * 5 + 3, 30)}` })),
    habits: Array.from({ length: 20 }, (_, i) => ({ id: `h${i}`, name: words(i, 1), doneToday: false })),
    chats: Array.from({ length: 280 }, (_, i) => ({ id: `c${i}`, title: words(i * 11 + 5, 4), updated: NOW - i })),
    // A big address book: 1,500 people, a few starred and often called.
    contacts: Array.from({ length: 1500 }, (_, i) => ({
      id: `k${i}`,
      name: `${FIRST[i % FIRST.length]} ${LAST[(i * 7) % LAST.length]}${i >= FIRST.length * LAST.length ? ` ${i}` : ''}`,
      numbers: [`+91 98${String(450_00000 + i * 37).padStart(8, '0')}`],
      starred: i % 50 === 0,
      ...(i % 9 === 0 ? { times: i % 40 } : {}),
    })),
    glance: { nextAlarm: NOW + 8 * 3600_000, steps: 4210, at: NOW },
  }
}

// What one person types, key by key, with typos and sums.
const SESSION = ['w', 'wh', 'wha', 'what', 'whats', 'i', 'in', 'ins', 'inst', 'instg', 'instgr', 'm', 'me', 'mee', 'meet', 'meeting', 'meeting n', 'meeting no', 'meeting notes',
  'r', 're', 'rec', 'reci', 'recip', 'recipe', 'gro', 'grocr', 'grocery', 'flihgt', 'insurnce', 'd', 'dn', 'dnd', 'deep 25', '18% of 2450', '5 km in mi', 'spent 250 on lunch', 'add task call bank tomorrow',
  'b', 'ba', 'ban', 'bank', 'bank rec', 'bank receipt', 'zzzzqx', 'sett', 'settings', 'yog', 'yoga', 'p', 'pa', 'par', 'parc', 'parcel',
  'c', 'ca', 'cal', 'call', 'call m', 'call me', 'call mee', 'call meera', 'call meera iy', 'pri', 'priya', 'priya sh', 'alarm 7', 'alarm 7am', 'alarm 7am for gym', 'timer 10 min', 'torch on', 'wifi', 'lock', 'steps']

test(`a query over 5,000 rows averages under ${BUDGET_MS} ms`, () => {
  const data = bigData()
  const palette = new Palette(
    barProviders(() => data, () => NOW),
    barQueryProviders(() => data, () => NOW, { parseTask: (text) => ({ text }), today: () => '2026-12-13', locale: 'en-US' }),
  )
  const built = performance.now()
  palette.rebuild()
  const buildMs = performance.now() - built
  expect(palette.index.size).toBeGreaterThanOrEqual(5000)

  const ctx = { memory: emptyMemory(), now: NOW, phoneHere: true, limit: 30 }
  // Warm the JIT once, then time fresh indexes so no typed term is cached from before.
  for (const text of SESSION) palette.query(text, ctx)
  const times: number[] = []
  for (let round = 0; round < 5; round++) {
    palette.rebuild()
    for (const text of SESSION) {
      const start = performance.now()
      palette.query(text, ctx)
      times.push(performance.now() - start)
    }
  }
  times.sort((a, b) => a - b)
  const average = times.reduce((a, b) => a + b, 0) / times.length
  const p95 = times[Math.floor(times.length * 0.95)]
  const worst = times[times.length - 1]
  console.log(`bar benchmark: ${palette.index.size} rows, build ${buildMs.toFixed(1)} ms, query average ${average.toFixed(2)} ms, p95 ${p95.toFixed(2)} ms, worst ${worst.toFixed(2)} ms over ${times.length} queries`)
  expect(palette.query('whats', ctx)[0].entry.id).toBe('app:com.whatsapp')
  expect(average).toBeLessThan(BUDGET_MS)
})
