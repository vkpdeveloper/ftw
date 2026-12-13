// Sums, percentages, unit and currency conversions and times in other places,
// worked out on this computer as the bar's first row. Pure: the bar calls
// [calculate] on every keystroke, so it never waits on anything.

import { safeLocale } from './locale'

/** One worked-out answer: what the row shows, what Enter copies, and the line under it. */
export interface CalcAnswer {
  title: string
  copy: string
  detail: string
  /** No rates kept yet, or the currency is not in them: the row says so instead of an answer. */
  missing?: boolean
}

/** Central bank reference rates: units of each currency for one euro, and the day they are from. */
export interface Rates {
  /** YYYY-MM-DD, as the bank dates them. */
  date: string
  /** When this computer fetched them. */
  fetched: number
  rates: Record<string, number>
}

// ---- numbers -----------------------------------------------------------------

/** A number as people read it: grouped, at most [digits] significant digits, no trailing zeros. */
export function formatNumber(value: number, locale?: string, digits = 10): string {
  if (!Number.isFinite(value)) return String(value)
  const abs = Math.abs(value)
  if (abs !== 0 && (abs >= 1e15 || abs < 1e-6)) return value.toExponential(6).replace(/\.?0+e/, 'e')
  const rounded = Number(value.toPrecision(digits))
  return new Intl.NumberFormat(safeLocale(locale), { maximumFractionDigits: 10 }).format(rounded)
}

/** The same number for the clipboard: no grouping, a dot for decimals. */
export function plainNumber(value: number): string {
  if (!Number.isFinite(value)) return String(value)
  const abs = Math.abs(value)
  if (abs !== 0 && (abs >= 1e15 || abs < 1e-6)) return value.toExponential(6).replace(/\.?0+e/, 'e')
  return String(Number(value.toPrecision(10)))
}

// ---- arithmetic ----------------------------------------------------------------

type Token = { t: 'num'; v: number } | { t: 'op'; v: string } | { t: 'id'; v: string }

const FUNCS: Record<string, (x: number) => number> = {
  sqrt: Math.sqrt,
  abs: Math.abs,
  round: Math.round,
  floor: Math.floor,
  ceil: Math.ceil,
  ln: Math.log,
  log: Math.log10,
  sin: Math.sin,
  cos: Math.cos,
  tan: Math.tan,
}
const CONSTS: Record<string, number> = { pi: Math.PI, e: Math.E }

function tokenize(text: string): Token[] | null {
  const out: Token[] = []
  let i = 0
  const s = text.replace(/[×✕]/g, '*').replace(/[÷]/g, '/').replace(/−/g, '-')
  while (i < s.length) {
    const c = s[i]
    if (c === ' ') {
      i++
      continue
    }
    const num = /^(\d[\d,_]*(\.\d*)?|\.\d+)(e[+-]?\d+)?/i.exec(s.slice(i))
    if (num) {
      const raw = num[0].replace(/[,_]/g, '')
      // "1,5" is not a number here; commas only group thousands.
      if (/,/.test(num[0]) && !/^\d{1,3}(,\d{3})+(\.\d*)?$/.test(num[0].replace(/e.*/i, ''))) return null
      out.push({ t: 'num', v: Number(raw) })
      i += num[0].length
      continue
    }
    if ('+-*/^%()'.includes(c)) {
      out.push({ t: 'op', v: c })
      i++
      continue
    }
    const id = /^[a-z]+/i.exec(s.slice(i))
    if (id) {
      const word = id[0].toLowerCase()
      out.push(word === 'x' ? { t: 'op', v: '*' } : word === 'mod' ? { t: 'op', v: 'mod' } : { t: 'id', v: word })
      i += id[0].length
      continue
    }
    return null
  }
  return out
}

/**
 * A recursive descent over + - * / ^ mod, unary minus, brackets, postfix %
 * and a few functions. "200 + 10%" is 220, as a calculator has it.
 */
function evaluate(tokens: Token[]): number | null {
  let pos = 0
  const peek = () => tokens[pos]
  const isOp = (v: string) => peek()?.t === 'op' && peek()!.v === v
  type Value = { v: number; pct: boolean }

  function primary(): Value | null {
    const tok = peek()
    if (!tok) return null
    if (tok.t === 'num') {
      pos++
      return { v: tok.v, pct: false }
    }
    if (tok.t === 'op' && tok.v === '(') {
      pos++
      const inner = sum()
      if (!inner || !isOp(')')) return null
      pos++
      return { v: inner.v, pct: false }
    }
    if (tok.t === 'id') {
      if (tok.v in CONSTS) {
        pos++
        return { v: CONSTS[tok.v], pct: false }
      }
      const fn = FUNCS[tok.v]
      if (!fn) return null
      pos++
      const arg = unary()
      return arg ? { v: fn(arg.v), pct: false } : null
    }
    return null
  }
  function postfix(): Value | null {
    const base = primary()
    if (!base) return null
    if (isOp('%')) {
      pos++
      return { v: base.v / 100, pct: true }
    }
    return base
  }
  function power(): Value | null {
    const base = postfix()
    if (!base) return null
    if (isOp('^')) {
      pos++
      const exp = unary()
      return exp ? { v: base.v ** exp.v, pct: false } : null
    }
    return base
  }
  function unary(): Value | null {
    if (isOp('-')) {
      pos++
      const v = unary()
      return v ? { v: -v.v, pct: v.pct } : null
    }
    if (isOp('+')) {
      pos++
      return unary()
    }
    return power()
  }
  function product(): Value | null {
    let left = unary()
    while (left && (isOp('*') || isOp('/') || isOp('mod'))) {
      const op = peek()!.v
      pos++
      const right = unary()
      if (!right) return null
      left = { v: op === '*' ? left.v * right.v : op === '/' ? left.v / right.v : left.v % right.v, pct: false }
    }
    return left
  }
  function sum(): Value | null {
    let left = product()
    while (left && (isOp('+') || isOp('-'))) {
      const op = peek()!.v
      pos++
      const right = product()
      if (!right) return null
      const add = right.pct ? left.v * right.v : right.v
      left = { v: op === '+' ? left.v + add : left.v - add, pct: false }
    }
    return left
  }
  const result = sum()
  if (!result || pos !== tokens.length) return null
  return result.v
}

/** A sum typed into the bar, or null when the text isn't one. A lone number is not a sum. */
export function arithmetic(text: string): number | null {
  const t = text.trim().replace(/=$/, '').trim()
  if (!t || t.length > 200) return null
  // "18% of 2450", "15 percent of 80".
  const of = /^(.+?)\s*(?:%|percent)\s+of\s+(.+)$/i.exec(t)
  if (of) {
    const p = arithmetic(of[1]) ?? numberOf(of[1])
    const base = arithmetic(of[2]) ?? numberOf(of[2])
    return p === null || base === null ? null : (p / 100) * base
  }
  const tokens = tokenize(t)
  if (!tokens || !tokens.length) return null
  const hasWork = tokens.some((tok) => (tok.t === 'op' && tok.v !== '(' && tok.v !== ')') || tok.t === 'id')
  if (!hasWork) return null
  // "-5" alone is a number, not a sum.
  if (tokens.length === 2 && tokens[0].t === 'op' && tokens[0].v === '-' && tokens[1].t === 'num') return null
  const value = evaluate(tokens)
  return value === null || !Number.isFinite(value) ? null : value
}

function numberOf(text: string): number | null {
  const t = text.trim().replace(/,/g, '')
  return /^-?(\d+(\.\d*)?|\.\d+)$/.test(t) ? Number(t) : null
}

// ---- units ---------------------------------------------------------------------

type Dimension = 'length' | 'weight' | 'volume' | 'data' | 'time' | 'temperature' | 'area' | 'speed'

interface Unit {
  dim: Dimension
  /** Size in the dimension's base unit (m, g, l, byte, s, m², m/s). Temperature converts on its own. */
  size: number
  /** How the answer names it. */
  label: string
}

const UNITS = new Map<string, Unit>()
function unit(dim: Dimension, size: number, label: string, ...names: string[]) {
  for (const name of [label, ...names]) UNITS.set(name.toLowerCase(), { dim, size, label })
}
unit('length', 0.001, 'mm', 'millimeter', 'millimeters', 'millimetre', 'millimetres')
unit('length', 0.01, 'cm', 'centimeter', 'centimeters', 'centimetre', 'centimetres')
unit('length', 1, 'm', 'meter', 'meters', 'metre', 'metres')
unit('length', 1000, 'km', 'kilometer', 'kilometers', 'kilometre', 'kilometres', 'kms')
unit('length', 0.0254, 'in', 'inch', 'inches', '"')
unit('length', 0.3048, 'ft', 'foot', 'feet', "'")
unit('length', 0.9144, 'yd', 'yard', 'yards')
unit('length', 1609.344, 'mi', 'mile', 'miles')
unit('length', 1852, 'nmi', 'nautical mile', 'nautical miles')
unit('weight', 0.001, 'mg', 'milligram', 'milligrams')
unit('weight', 1, 'g', 'gram', 'grams', 'gm', 'gms')
unit('weight', 1000, 'kg', 'kilogram', 'kilograms', 'kilo', 'kilos', 'kgs')
unit('weight', 1_000_000, 't', 'tonne', 'tonnes', 'ton', 'tons')
unit('weight', 28.349523125, 'oz', 'ounce', 'ounces')
unit('weight', 453.59237, 'lb', 'lbs', 'pound', 'pounds')
unit('weight', 6350.29318, 'st', 'stone', 'stones')
unit('volume', 0.001, 'ml', 'milliliter', 'milliliters', 'millilitre', 'millilitres')
unit('volume', 1, 'l', 'liter', 'liters', 'litre', 'litres', 'ltr')
unit('volume', 0.00492892159375, 'tsp', 'teaspoon', 'teaspoons')
unit('volume', 0.01478676478125, 'tbsp', 'tablespoon', 'tablespoons')
unit('volume', 0.0295735295625, 'fl oz', 'floz', 'fluid ounce', 'fluid ounces')
unit('volume', 0.2365882365, 'cup', 'cups')
unit('volume', 0.473176473, 'pt', 'pint', 'pints')
unit('volume', 0.946352946, 'qt', 'quart', 'quarts')
unit('volume', 3.785411784, 'gal', 'gallon', 'gallons')
unit('data', 0.125, 'bit', 'bits')
unit('data', 1, 'B', 'byte', 'bytes')
unit('data', 1e3, 'KB', 'kilobyte', 'kilobytes')
unit('data', 1e6, 'MB', 'megabyte', 'megabytes')
unit('data', 1e9, 'GB', 'gigabyte', 'gigabytes', 'gig', 'gigs')
unit('data', 1e12, 'TB', 'terabyte', 'terabytes')
unit('data', 1e15, 'PB', 'petabyte', 'petabytes')
unit('data', 1024, 'KiB', 'kibibyte', 'kibibytes')
unit('data', 1024 ** 2, 'MiB', 'mebibyte', 'mebibytes')
unit('data', 1024 ** 3, 'GiB', 'gibibyte', 'gibibytes')
unit('data', 1024 ** 4, 'TiB', 'tebibyte', 'tebibytes')
unit('time', 0.001, 'ms', 'millisecond', 'milliseconds')
unit('time', 1, 's', 'sec', 'secs', 'second', 'seconds')
unit('time', 60, 'min', 'mins', 'minute', 'minutes')
unit('time', 3600, 'h', 'hr', 'hrs', 'hour', 'hours')
unit('time', 86400, 'days', 'day', 'd')
unit('time', 604800, 'weeks', 'week', 'wk', 'wks')
unit('time', 31_557_600, 'years', 'year', 'yr', 'yrs')
unit('temperature', 1, '°C', 'c', 'celsius', '°c', 'degc', 'centigrade')
unit('temperature', 1, '°F', 'f', 'fahrenheit', '°f', 'degf')
unit('temperature', 1, 'K', 'kelvin', 'kelvins')
unit('area', 1, 'm²', 'sq m', 'sqm', 'm2', 'square meter', 'square meters', 'square metre', 'square metres')
unit('area', 0.09290304, 'sq ft', 'sqft', 'ft2', 'square foot', 'square feet')
unit('area', 1e6, 'km²', 'sq km', 'km2', 'square kilometer', 'square kilometers')
unit('area', 4046.8564224, 'acres', 'acre', 'ac')
unit('area', 10000, 'ha', 'hectare', 'hectares')
unit('speed', 1, 'm/s', 'mps')
unit('speed', 1 / 3.6, 'km/h', 'kmh', 'kph', 'kmph')
unit('speed', 0.44704, 'mph')
unit('speed', 0.514444, 'knots', 'knot', 'kn')

// Data units are written in upper case in answers, but typed any way.
const unitOf = (name: string): Unit | undefined => UNITS.get(name.trim().toLowerCase().replace(/^deg\s*/, '°').replace(/^degrees?\s+/, '°'))

function toKelvin(value: number, label: string): number {
  if (label === '°C') return value + 273.15
  if (label === '°F') return ((value - 32) * 5) / 9 + 273.15
  return value
}
function fromKelvin(value: number, label: string): number {
  if (label === '°C') return value - 273.15
  if (label === '°F') return ((value - 273.15) * 9) / 5 + 32
  return value
}

/** "<amount> <unit> in|to|as <unit>", the amount itself possibly a sum. */
const CONVERSION = /^(.+?)\s*([a-z°'"²/][a-z0-9°²/ ]*?)\s+(?:in|to|as|into|=)\s+([a-z°'"²/][a-z0-9°²/ ]*)$/i

export function convertUnits(text: string, locale?: string): CalcAnswer | null {
  const m = CONVERSION.exec(text.trim())
  if (!m) return null
  const amount = numberOf(m[1]) ?? arithmetic(m[1])
  const from = unitOf(m[2])
  const to = unitOf(m[3])
  if (amount === null || !from || !to || from.dim !== to.dim) return null
  const value = from.dim === 'temperature' ? fromKelvin(toKelvin(amount, from.label), to.label) : (amount * from.size) / to.size
  // Six digits read well (22.2222 °C); Enter copies all ten.
  const shown = `${formatNumber(value, locale, 6)} ${to.label}`
  return { title: shown, copy: plainNumber(value), detail: `${formatNumber(amount, locale)} ${from.label} in ${to.label}` }
}

// ---- currency ----------------------------------------------------------------

/** Names, symbols and words people type for a currency, to its ISO code. */
const CURRENCY_WORDS: Record<string, string> = {
  $: 'USD',
  'us$': 'USD',
  dollar: 'USD',
  dollars: 'USD',
  usd: 'USD',
  '€': 'EUR',
  euro: 'EUR',
  euros: 'EUR',
  '£': 'GBP',
  pound: 'GBP',
  pounds: 'GBP',
  quid: 'GBP',
  '₹': 'INR',
  rs: 'INR',
  'rs.': 'INR',
  rupee: 'INR',
  rupees: 'INR',
  '¥': 'JPY',
  yen: 'JPY',
  yuan: 'CNY',
  rmb: 'CNY',
  '₩': 'KRW',
  won: 'KRW',
  franc: 'CHF',
  francs: 'CHF',
  'a$': 'AUD',
  'c$': 'CAD',
  's$': 'SGD',
  'hk$': 'HKD',
  'r$': 'BRL',
  real: 'BRL',
  reais: 'BRL',
  peso: 'MXN',
  pesos: 'MXN',
  lira: 'TRY',
  zloty: 'PLN',
  rand: 'ZAR',
  krona: 'SEK',
  kronor: 'SEK',
  krone: 'NOK',
  baht: 'THB',
  ringgit: 'MYR',
  rupiah: 'IDR',
  '₱': 'PHP',
  '₺': 'TRY',
  '₪': 'ILS',
  shekel: 'ILS',
  shekels: 'ILS',
  forint: 'HUF',
}

/** The ISO code for what was typed, if it names a currency the rates have (or the euro, their base). */
function currencyOf(word: string, rates: Rates | null): string | null {
  const w = word.trim().toLowerCase()
  if (!w) return null
  const named = CURRENCY_WORDS[w]
  if (named) return named
  const code = w.toUpperCase()
  if (/^[A-Z]{3}$/.test(code) && (code === 'EUR' || (rates && code in rates.rates) || KNOWN_CODES.has(code))) return code
  return null
}

/** Codes the bank publishes, so "100 nzd in inr" reads as currency before any rates are here. */
const KNOWN_CODES = new Set([
  'USD', 'JPY', 'BGN', 'CZK', 'DKK', 'GBP', 'HUF', 'PLN', 'RON', 'SEK', 'CHF', 'ISK', 'NOK', 'TRY', 'AUD', 'BRL', 'CAD', 'CNY',
  'HKD', 'IDR', 'ILS', 'INR', 'KRW', 'MXN', 'MYR', 'NZD', 'PHP', 'SGD', 'THB', 'ZAR', 'EUR',
])

/** "100 usd in inr", "$100 to €", "50 eur", "100 dollars in rupees". */
const MONEY = /^([^\d\s.-]{1,3})?\s*(-?[\d.,]+(?:\s*[-+*/x]\s*[\d.,]+)*)\s*([a-z$€£₹¥₩₱₺₪.]{1,8})?\s+(?:in|to|as|into|=)\s+([a-z$€£₹¥₩₱₺₪.]{1,8})$/i

/** The parts of a currency conversion, before any rates are looked at; null when the text isn't one. */
export function parseMoney(text: string, rates: Rates | null = null): { amount: number; from: string; to: string } | null {
  const m = MONEY.exec(text.trim())
  if (!m) return null
  const fromWord = m[1] ?? m[3]
  if (!fromWord || (m[1] && m[3])) return null
  const from = currencyOf(fromWord, rates)
  const to = currencyOf(m[4], rates)
  const amount = numberOf(m[2]) ?? arithmetic(m[2])
  if (!from || !to || amount === null || from === to) return null
  return { amount, from, to }
}

/** "11 Dec": the rates' own day, short. */
export function ratesDay(date: string, locale?: string): string {
  const [y, mo, d] = date.split('-').map(Number)
  if (!y || !mo || !d) return date
  return new Intl.DateTimeFormat(safeLocale(locale), { day: 'numeric', month: 'short' }).format(new Date(y, mo - 1, d, 12))
}

export function convertCurrency(text: string, rates: Rates | null, locale?: string): CalcAnswer | null {
  const parsed = parseMoney(text, rates)
  if (!parsed) return null
  const { amount, from, to } = parsed
  if (!rates) {
    return { title: 'Currency rates are not here yet', copy: '', detail: 'They download once a day while this computer is online', missing: true }
  }
  const perEuro = (code: string) => (code === 'EUR' ? 1 : rates.rates[code])
  const a = perEuro(from)
  const b = perEuro(to)
  if (!a || !b) return { title: `No rate for ${!a ? from : to}`, copy: '', detail: `Rates from ${ratesDay(rates.date, locale)}`, missing: true }
  const value = (amount / a) * b
  const money = (v: number, code: string) => {
    try {
      return new Intl.NumberFormat(safeLocale(locale), { style: 'currency', currency: code, maximumFractionDigits: v !== 0 && Math.abs(v) < 1 ? 4 : 2 }).format(v)
    } catch {
      return `${formatNumber(v, locale)} ${code}`
    }
  }
  return {
    title: money(value, to),
    copy: plainNumber(Math.round(value * 100) / 100),
    detail: `${money(amount, from)} in ${to}, rate from ${ratesDay(rates.date, locale)}`,
  }
}

/**
 * The European Central Bank's daily reference rates (eurofxref-daily.xml):
 * `<Cube time="2026-12-11">` around `<Cube currency="USD" rate="1.0812"/>`.
 * Null when the text isn't that.
 */
export function parseEcbRates(xml: string, fetched: number): Rates | null {
  const date = /<Cube\s+time=['"](\d{4}-\d{2}-\d{2})['"]/.exec(xml)?.[1]
  if (!date) return null
  const rates: Record<string, number> = {}
  for (const m of xml.matchAll(/<Cube\s+currency=['"]([A-Z]{3})['"]\s+rate=['"]([\d.]+)['"]\s*\/>/g)) {
    const rate = Number(m[2])
    if (Number.isFinite(rate) && rate > 0) rates[m[1]] = rate
  }
  return Object.keys(rates).length >= 5 ? { date, fetched, rates } : null
}

/** Rates read back from disk, or null when they are not rates. */
export function cleanRates(raw: unknown): Rates | null {
  if (!raw || typeof raw !== 'object') return null
  const r = raw as Partial<Rates>
  if (typeof r.date !== 'string' || !Number.isFinite(r.fetched) || !r.rates || typeof r.rates !== 'object') return null
  const rates: Record<string, number> = {}
  for (const [code, v] of Object.entries(r.rates)) if (/^[A-Z]{3}$/.test(code) && typeof v === 'number' && v > 0) rates[code] = v
  return { date: r.date, fetched: r.fetched as number, rates }
}

/** Rates are fetched again once they are this old; the bank publishes once a working day. */
export const RATES_STALE_MS = 20 * 60 * 60_000

// ---- times in other places --------------------------------------------------------

/** Zone abbreviations and places people type that the time zone list doesn't name by city. */
const ZONE_WORDS: Record<string, string> = {
  utc: 'UTC',
  gmt: 'UTC',
  ist: 'Asia/Kolkata',
  india: 'Asia/Kolkata',
  delhi: 'Asia/Kolkata',
  'new delhi': 'Asia/Kolkata',
  mumbai: 'Asia/Kolkata',
  bangalore: 'Asia/Kolkata',
  bengaluru: 'Asia/Kolkata',
  chennai: 'Asia/Kolkata',
  hyderabad: 'Asia/Kolkata',
  pune: 'Asia/Kolkata',
  pst: 'America/Los_Angeles',
  pdt: 'America/Los_Angeles',
  pt: 'America/Los_Angeles',
  'san francisco': 'America/Los_Angeles',
  sf: 'America/Los_Angeles',
  seattle: 'America/Los_Angeles',
  la: 'America/Los_Angeles',
  'los angeles': 'America/Los_Angeles',
  est: 'America/New_York',
  edt: 'America/New_York',
  et: 'America/New_York',
  'new york': 'America/New_York',
  nyc: 'America/New_York',
  boston: 'America/New_York',
  cst: 'America/Chicago',
  cdt: 'America/Chicago',
  ct: 'America/Chicago',
  mst: 'America/Denver',
  mdt: 'America/Denver',
  bst: 'Europe/London',
  uk: 'Europe/London',
  cet: 'Europe/Paris',
  cest: 'Europe/Paris',
  eet: 'Europe/Athens',
  jst: 'Asia/Tokyo',
  japan: 'Asia/Tokyo',
  kst: 'Asia/Seoul',
  sgt: 'Asia/Singapore',
  hkt: 'Asia/Hong_Kong',
  aest: 'Australia/Sydney',
  aedt: 'Australia/Sydney',
  nzst: 'Pacific/Auckland',
  nzdt: 'Pacific/Auckland',
  gst: 'Asia/Dubai',
  china: 'Asia/Shanghai',
  beijing: 'Asia/Shanghai',
  pkt: 'Asia/Karachi',
  wat: 'Africa/Lagos',
  sast: 'Africa/Johannesburg',
  brt: 'America/Sao_Paulo',
}

let cities: Map<string, string> | null = null
/** Every zone's city, "london" to Europe/London, from the system's own list. */
function cityZones(): Map<string, string> {
  if (cities) return cities
  cities = new Map()
  const list = (Intl as unknown as { supportedValuesOf?: (key: string) => string[] }).supportedValuesOf?.('timeZone') ?? []
  for (const zone of list) {
    const city = zone.split('/').pop()?.replace(/_/g, ' ').toLowerCase()
    if (city && !cities.has(city)) cities.set(city, zone)
  }
  return cities
}

/** The zone for a typed place or abbreviation; 'local' for here; null when unknown. */
export function zoneOf(word: string): string | null {
  const w = word.trim().toLowerCase().replace(/\s+/g, ' ')
  if (!w) return null
  if (w === 'here' || w === 'local') return 'local'
  return ZONE_WORDS[w] ?? cityZones().get(w) ?? (/^[a-z]+\/[a-z_]+/i.test(word.trim()) && validZone(word.trim()) ? word.trim() : null)
}

function validZone(zone: string): boolean {
  try {
    new Intl.DateTimeFormat('en-US', { timeZone: zone })
    return true
  } catch {
    return false
  }
}

/** Minutes [zone] is ahead of UTC at [instant]. */
export function zoneOffset(zone: string, instant: number): number {
  const parts = new Intl.DateTimeFormat('en-US', {
    timeZone: zone === 'local' ? undefined : zone,
    hourCycle: 'h23',
    year: 'numeric',
    month: 'numeric',
    day: 'numeric',
    hour: 'numeric',
    minute: 'numeric',
    second: 'numeric',
  }).formatToParts(new Date(instant))
  const get = (type: string) => Number(parts.find((p) => p.type === type)?.value)
  const asUtc = Date.UTC(get('year'), get('month') - 1, get('day'), get('hour') % 24, get('minute'), get('second'))
  return Math.round((asUtc - Math.floor(instant / 1000) * 1000) / 60_000)
}

/** "3pm", "15:30", "9:05 am", "noon", "now"; minutes past midnight, or 'now'. */
function clockOf(text: string): number | 'now' | null {
  const t = text.trim().toLowerCase()
  if (t === 'now' || t === 'time' || t === 'the time' || t === 'time now') return 'now'
  if (t === 'noon' || t === 'midday') return 12 * 60
  if (t === 'midnight') return 0
  const m = /^(\d{1,2})(?::(\d{2}))?\s*(am|pm|a\.m\.|p\.m\.)?$/.exec(t)
  if (!m) return null
  let h = Number(m[1])
  const min = m[2] ? Number(m[2]) : 0
  const half = m[3]?.[0]
  if (min > 59 || h > 24 || (half && (h < 1 || h > 12)) || (!half && !m[2])) return null
  if (half === 'p' && h < 12) h += 12
  if (half === 'a' && h === 12) h = 0
  return (h % 24) * 60 + min
}

/** "3pm ist in london", "15:00 pst to ist", "time in tokyo", "now in new york". */
export function convertTime(text: string, now: number, locale?: string): CalcAnswer | null {
  const t = text.trim()
  let m = /^(?:what(?:'s| is) the )?(?:time|now|current time)\s+(?:in|at)\s+(.+)$/i.exec(t)
  let clock: number | 'now' | null = 'now'
  let fromZone: string | null = 'local'
  let toZone: string | null
  if (m) {
    toZone = zoneOf(m[1])
  } else {
    m = /^(.+?)\s+(?:in|to)\s+(.+)$/i.exec(t)
    if (!m) return null
    toZone = zoneOf(m[2])
    // "3pm ist", "3pm" (here), "now".
    const left = /^(now|noon|midnight|\d{1,2}(?::\d{2})?(?:\s*[ap]\.?m\.?)?)(?:\s+(.*))?$/i.exec(m[1].trim())
    if (!left) return null
    clock = clockOf(left[1])
    fromZone = left[2] ? zoneOf(left[2]) : 'local'
  }
  if (clock === null || !fromZone || !toZone || (toZone === 'local' && fromZone === 'local')) return null
  let instant = now
  if (clock !== 'now') {
    // That wall time today in the starting zone: guess with today's offset, then settle it.
    const offset = zoneOffset(fromZone, now)
    const day = new Date(now + offset * 60_000)
    const wall = Date.UTC(day.getUTCFullYear(), day.getUTCMonth(), day.getUTCDate()) + clock * 60_000
    instant = wall - offset * 60_000
    instant = wall - zoneOffset(fromZone, instant) * 60_000
  }
  const fmt = (zone: string) =>
    new Intl.DateTimeFormat(safeLocale(locale), { timeZone: zone === 'local' ? undefined : zone, hour: 'numeric', minute: '2-digit', weekday: 'short' }).format(new Date(instant))
  const name = (zone: string) => (zone === 'local' ? 'here' : zone === 'UTC' ? 'UTC' : (zone.split('/').pop() ?? zone).replace(/_/g, ' '))
  const shown = fmt(toZone)
  const copy = new Intl.DateTimeFormat(safeLocale(locale), { timeZone: toZone === 'local' ? undefined : toZone, hour: 'numeric', minute: '2-digit' }).format(new Date(instant))
  return { title: `${shown} in ${name(toZone)}`, copy, detail: clock === 'now' ? 'Now' : `${fmt(fromZone)} ${fromZone === 'local' ? 'here' : `in ${name(fromZone)}`}` }
}

// ---- all of it ---------------------------------------------------------------------

/**
 * The answer for [text]: a currency conversion, a unit conversion, a time
 * somewhere else or a sum, in that order; null when it is none of them.
 */
export function calculate(text: string, options: { rates: Rates | null; now: number; locale?: string }): CalcAnswer | null {
  const t = text.trim()
  if (t.length < 2 || t.length > 200 || !/[\d]|time|now|noon|midnight/i.test(t)) return null
  const money = convertCurrency(t, options.rates, options.locale)
  if (money) return money
  const units = convertUnits(t, options.locale)
  if (units) return units
  const time = convertTime(t, options.now, options.locale)
  if (time) return time
  const value = arithmetic(t)
  if (value === null) return null
  const shown = formatNumber(value, options.locale)
  return { title: shown, copy: plainNumber(value), detail: `${t.replace(/\s*=\s*$/, '')} =` }
}
