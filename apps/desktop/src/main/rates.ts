import { net } from 'electron'
import { cleanRates, parseEcbRates, RATES_STALE_MS, type Rates } from '../shared/barcalc'
import { readJson, writeJson } from './store'

/**
 * The European Central Bank's euro reference rates: free, no key, published
 * once a working day. Asked at most once a day, kept on disk with their date
 * and used offline from then on. Nothing typed into the bar is ever sent.
 */
const SOURCE = 'https://www.ecb.europa.eu/stats/eurofxref/eurofxref-daily.xml'
const FILE = 'rates.json'
/** How often to look whether the rates are due; a failed fetch is tried again at the next look. */
const CHECK_MS = 3 * 60 * 60_000
/** The first look waits until the app has settled after launch. */
const FIRST_CHECK_MS = 20_000

export function startRates(changed: () => void) {
  let rates = cleanRates(readJson<unknown>(FILE, null))
  let fetching = false

  const check = async () => {
    if (fetching || (rates && Date.now() - rates.fetched < RATES_STALE_MS)) return
    fetching = true
    try {
      const response = await net.fetch(SOURCE, { signal: AbortSignal.timeout(15_000), cache: 'no-store' })
      if (!response.ok) return
      const fresh = parseEcbRates(await response.text(), Date.now())
      if (!fresh) return
      rates = fresh
      try {
        writeJson(FILE, fresh)
      } catch {
        // Used for this run; fetched again next launch.
      }
      changed()
    } catch {
      // Offline: the kept rates stay in use, and the next look tries again.
    } finally {
      fetching = false
    }
  }

  const first = setTimeout(() => void check(), FIRST_CHECK_MS)
  const timer = setInterval(() => void check(), CHECK_MS)
  return {
    get rates(): Rates | null {
      return rates
    },
    stop() {
      clearTimeout(first)
      clearInterval(timer)
    },
  }
}
