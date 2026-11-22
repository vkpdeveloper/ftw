// Task days and typed task lines, ported from the phone's TaskDay, TaskWhen and
// TaskLineParser so a line typed here lands on the same day it would there.

/** Task days turn at 04:00, like the phone's, so a late night still counts as today. */
const ROLLOVER_HOUR = 4

const pad = (n: number) => String(n).padStart(2, '0')
const isoOf = (d: Date) => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`

function noon(iso: string): Date {
  const [y, m, d] = iso.split('-').map(Number)
  return new Date(y, m - 1, d, 12)
}

export const taskDay = {
  today(now = Date.now()): string {
    return isoOf(new Date(now - ROLLOVER_HOUR * 3_600_000))
  },
  isValid: (date: unknown): date is string => typeof date === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(date),
  addDays(date: string, n: number): string {
    const d = noon(date)
    d.setDate(d.getDate() + n)
    return isoOf(d)
  },
  daysBetween: (from: string, to: string) => Math.round((noon(to).getTime() - noon(from).getTime()) / 86_400_000),
  /** Monday = 1 … Sunday = 7. */
  weekday: (iso: string) => ((noon(iso).getDay() + 6) % 7) + 1,
}

const short = (d: Date, part: 'weekday' | 'month', style: 'short' | 'long' = 'short') =>
  new Intl.DateTimeFormat(undefined, { [part]: style }).format(d)

/** The phone's own wording for days and times: "Tomorrow, 9 pm", "Sun 8 Nov". */
export const taskWhen = {
  day(date: string, today = taskDay.today()): string {
    const ahead = taskDay.daysBetween(today, date)
    if (ahead === 0) return 'Today'
    if (ahead === 1) return 'Tomorrow'
    const d = noon(date)
    const year = date.slice(0, 4) === today.slice(0, 4) ? '' : ` ${d.getFullYear()}`
    return `${short(d, 'weekday')} ${d.getDate()} ${short(d, 'month')}${year}`
  },
  time(time: string, is24Hour = uses24Hour()): string {
    if (is24Hour) return time
    const [hour, minute] = [Number(time.slice(0, 2)), time.slice(3)]
    const suffix = hour < 12 ? 'am' : 'pm'
    const h = hour % 12 || 12
    return minute === '00' ? `${h} ${suffix}` : `${h}:${minute} ${suffix}`
  },
  /** "tomorrow, 9 pm" or "Sun 8 Nov", for toasts. */
  where(date: string, time?: string, today = taskDay.today()): string {
    const day = taskWhen.day(date, today)
    const near = taskDay.daysBetween(today, date) <= 1
    return [near ? day.toLowerCase() : day, time ? taskWhen.time(time) : undefined].filter(Boolean).join(', ')
  },
  /** "Wednesday, 5 Nov", the line over today's tasks. */
  heading(date: string): string {
    const d = noon(date)
    return `${short(d, 'weekday', 'long')}, ${d.getDate()} ${short(d, 'month')}`
  },
}

export function uses24Hour(): boolean {
  const cycle = new Intl.DateTimeFormat(undefined, { hour: 'numeric' }).resolvedOptions().hourCycle
  return cycle === 'h23' || cycle === 'h24'
}

/** Whether this computer writes 8/11 as 8 November. */
export function dayFirstLocale(): boolean {
  const parts = new Intl.DateTimeFormat(undefined, { day: 'numeric', month: 'numeric' }).formatToParts(new Date(2020, 11, 31))
  return parts.findIndex((p) => p.type === 'day') < parts.findIndex((p) => p.type === 'month')
}

/** A typed task with any day or time phrase taken out. [date] is the task day, [time] "HH:mm". */
export interface TaskLine {
  text: string
  date?: string
  time?: string
}

/** Inclusive, like the phone's IntRange. */
type Span = { first: number; last: number }
type Clock = [hour: number, minute: number]

const spanOf = (m: RegExpMatchArray): Span => ({ first: m.index!, last: m.index! + m[0].length - 1 })
const g = (m: RegExpMatchArray, i: number) => m[i] ?? ''

/**
 * Reads "tomorrow 9pm", "in 3 days", "next friday", "8th november" and the
 * like out of a typed task, with fixed rules and no AI. The first day phrase
 * and the first time phrase win; anything else stays in the text.
 */
export function parseTaskLine(raw: string, now = Date.now(), dayFirst = dayFirstLocale()): TaskLine {
  const plain: TaskLine = { text: raw.trim() }
  if (!raw.trim()) return plain
  const lower = raw.toLowerCase()
  // Lowercasing must keep every index pointing into `raw`.
  if (lower.length !== raw.length) return plain
  const today = taskDay.today(now)

  const day = findDay(lower, today, dayFirst)
  const time = findTime(lower, day?.span)
  const part = !time && day ? partAfter(lower, day.span.last + 1) : null
  if (!day && !time) return plain

  let clock = time?.clock ?? part?.clock
  let date: string
  if (day) {
    date = day.date
    // A bare hour on a named day: 1 to 6 is afternoon, 7 to 11 morning.
    if (time?.ambiguous && clock && clock[0] >= 1 && clock[0] <= 6) clock = [clock[0] + 12, clock[1]]
  } else {
    const next = nextOccurrence(clock!, time!.ambiguous, now)
    date = next.date
    clock = next.clock
  }
  const hhmm = clock ? `${pad(clock[0])}:${pad(clock[1])}` : undefined
  const spans = [day?.span, time?.span, part?.span].filter((s): s is Span => !!s).sort((a, b) => a.first - b.first)
  const text = strip(raw, spans)
  // "tomorrow" on its own is a task about tomorrow, not an empty task.
  if (!text) return plain
  return { text, date, time: hhmm }
}

// ---- Days

type DayMatch = { span: Span; date: string }

function findDay(lower: string, today: string, dayFirst: boolean): DayMatch | null {
  const found: DayMatch[] = []
  const add = (m: RegExpMatchArray, date: string | null) => {
    if (date) found.push({ span: spanOf(m), date })
  }
  const all = (re: RegExp) => lower.matchAll(re)
  const wd = taskDay.weekday(today)

  for (const m of all(DAY_AFTER)) add(m, taskDay.addDays(today, 2))
  for (const m of all(TODAY)) add(m, today)
  for (const m of all(TOMORROW)) add(m, taskDay.addDays(today, 1))
  for (const m of all(IN_N)) {
    const n = count(g(m, 1))
    if (n === undefined) continue
    add(m, taskDay.addDays(today, g(m, 2).startsWith('week') ? n * 7 : n))
  }
  for (const m of all(NEXT_WEEK)) add(m, taskDay.addDays(today, 8 - wd))
  for (const m of all(WEEKEND)) add(m, wd >= 6 ? today : taskDay.addDays(today, 6 - wd))
  for (const m of all(NEXT_WEEKDAY)) {
    const target = weekdayIndex(g(m, 1))
    if (target === undefined) continue
    add(m, taskDay.addDays(taskDay.addDays(today, 8 - wd), target - 1))
  }
  for (const m of all(WEEKDAY)) {
    const word = g(m, 2)
    const target = weekdayIndex(word)
    if (target === undefined) continue
    // Short forms ("sat", "sun", "wed") are ordinary words too, so they only
    // count after "on"/"this"/"by" or at the end of the line.
    const prefixed = g(m, 1) !== ''
    const atEnd = lower.slice(m.index! + m[0].length).trim() === ''
    if (!FULL_WEEKDAYS.has(word) && !prefixed && !atEnd) continue
    const ahead = (target - wd + 7) % 7
    add(m, taskDay.addDays(today, ahead === 0 ? 7 : ahead))
  }
  for (const m of all(DAY_MONTH)) add(m, calendarDate(g(m, 1), monthIndex(g(m, 2)), g(m, 3), today))
  for (const m of all(MONTH_DAY)) add(m, calendarDate(g(m, 2), monthIndex(g(m, 1)), g(m, 3), today))
  for (const m of all(NUMERIC)) {
    const [d, mo] = dayFirst ? [g(m, 1), g(m, 2)] : [g(m, 2), g(m, 1)]
    add(m, calendarDate(d, Number(mo), g(m, 3), today))
  }

  // Earliest phrase wins; at the same spot the longer reading does
  // ("day after tomorrow" over "tomorrow", "next friday" over "friday").
  return earliest(found)
}

function earliest<T extends { span: Span }>(found: T[]): T | null {
  return found.reduce<T | null>((best, m) => {
    if (!best) return m
    if (m.span.first !== best.span.first) return m.span.first < best.span.first ? m : best
    return m.span.last > best.span.last ? m : best
  }, null)
}

/** Without a year, a date already past means next year; with one, a past date isn't a day at all. */
function calendarDate(dayText: string, month: number | undefined, yearText: string, today: string): string | null {
  const day = Number(dayText)
  if (!Number.isInteger(day) || month === undefined || month < 1 || month > 12 || day < 1 || day > 31) return null
  const thisYear = Number(today.slice(0, 4))
  const year = !yearText ? thisYear : yearText.length === 2 ? 2000 + Number(yearText) : Number(yearText)
  const iso = isoOrNull(year, month, day)
  if (!iso) return null
  if (iso >= today) return iso
  if (yearText) return null
  return isoOrNull(year + 1, month, day)
}

function isoOrNull(year: number, month: number, day: number): string | null {
  const d = new Date(year, month - 1, day, 12)
  return d.getFullYear() === year && d.getMonth() === month - 1 && d.getDate() === day ? isoOf(d) : null
}

// ---- Times

type TimeMatch = { span: Span; clock: Clock; ambiguous: boolean }

function findTime(lower: string, daySpan?: Span): TimeMatch | null {
  const found: TimeMatch[] = []
  const add = (m: RegExpMatchArray, hour: number, minute: number, ambiguous: boolean) => {
    if (hour < 0 || hour > 23 || minute < 0 || minute > 59) return
    const span = spanOf(m)
    if (daySpan && span.first <= daySpan.last && daySpan.first <= span.last) return
    found.push({ span, clock: [hour, minute], ambiguous })
  }
  for (const m of lower.matchAll(MERIDIEM)) {
    const h = Number(g(m, 1))
    if (h < 1 || h > 12) continue
    const pm = g(m, 3).startsWith('p')
    add(m, (h % 12) + (pm ? 12 : 0), Number(g(m, 2) || '0'), false)
  }
  for (const m of lower.matchAll(COLON)) {
    const text = g(m, 1)
    const h = Number(text)
    // "21:00" and "09:00" say which half of the day; "9:30" doesn't.
    add(m, h, Number(g(m, 2)), h >= 1 && h <= 12 && !text.startsWith('0'))
  }
  for (const m of lower.matchAll(AT_HOUR)) add(m, Number(g(m, 1)), 0, true)
  for (const m of lower.matchAll(NOON)) add(m, 12, 0, false)
  for (const m of lower.matchAll(PART)) add(m, partHour(g(m, 1)), 0, false)
  return earliest(found)
}

/** "tomorrow morning": a part of the day right after the day phrase. */
function partAfter(lower: string, from: number): TimeMatch | null {
  const m = lower.slice(from).match(PART_AFTER_DAY)
  if (!m) return null
  const lead = m[0].length - m[0].trimStart().length
  return { span: { first: from + lead, last: from + m[0].length - 1 }, clock: [partHour(g(m, 1)), 0], ambiguous: false }
}

/**
 * The task day for a time typed with no day: today if it's still ahead,
 * otherwise tomorrow. An hour with no am/pm is whichever of its two readings
 * comes next ("at 9" after 9 am is 9 pm).
 */
function nextOccurrence([hour, minute]: Clock, ambiguous: boolean, now: number): { date: string; clock: Clock } {
  const hours = ambiguous && hour < 12 ? [hour, hour + 12] : [hour]
  for (const dayOffset of [0, 1]) {
    for (const h of hours) {
      const at = new Date(now)
      at.setDate(at.getDate() + dayOffset)
      at.setHours(h, minute, 0, 0)
      if (at.getTime() > now) return { date: taskDay.today(at.getTime()), clock: [h, minute] }
    }
  }
  return { date: taskDay.addDays(taskDay.today(now), 1), clock: [hour, minute] }
}

// ---- Text

/** The line without the matched phrases or the little words left dangling. */
function strip(raw: string, spans: Span[]): string {
  const chunks: string[] = []
  let at = 0
  for (const span of spans) {
    if (span.first > at) {
      let chunk = raw.slice(at, span.first).replace(BEFORE_SPAN, '')
      if (at > 0) chunk = chunk.replace(AFTER_SPAN, '')
      chunks.push(chunk)
    }
    at = Math.max(at, span.last + 1)
  }
  if (at < raw.length) chunks.push(raw.slice(at).replace(AFTER_SPAN, ''))
  return chunks.join(' ').replace(/\s+/g, ' ').trim()
}

// ---- Words

const NUMBER_WORDS: Record<string, number> = { a: 1, an: 1, one: 1, two: 2, three: 3, four: 4, five: 5, six: 6, seven: 7, eight: 8, nine: 9, ten: 10 }
const WEEKDAY_PREFIXES = ['mon', 'tue', 'wed', 'thu', 'fri', 'sat', 'sun']
const FULL_WEEKDAYS = new Set(['monday', 'tuesday', 'wednesday', 'thursday', 'friday', 'saturday', 'sunday'])
const MONTH_PREFIXES = ['jan', 'feb', 'mar', 'apr', 'may', 'jun', 'jul', 'aug', 'sep', 'oct', 'nov', 'dec']

const prefixIndex = (list: string[], word: string) => {
  const i = list.findIndex((p) => word.startsWith(p))
  return i >= 0 ? i + 1 : undefined
}
const weekdayIndex = (word: string) => prefixIndex(WEEKDAY_PREFIXES, word)
const monthIndex = (word: string) => prefixIndex(MONTH_PREFIXES, word)
const count = (word: string) => (/^\d+$/.test(word) ? Number(word) : NUMBER_WORDS[word])
const partHour = (word: string) => (word === 'morning' ? 9 : word === 'afternoon' ? 14 : 18)

const WEEKDAY_WORD = 'monday|tuesday|wednesday|thursday|friday|saturday|sunday|tues|thurs|thur|mon|tue|wed|thu|fri|sat|sun'
const MONTH_WORD = 'january|february|march|april|june|july|august|september|october|november|december|jan|feb|mar|apr|may|jun|jul|aug|sept|sep|oct|nov|dec'
const ON = '(?:(?:on|by) )?'
/** A year after a date, but not an hour ("8 nov 10:30", "8 nov 10 pm"). */
const YEAR = '(?:,? (\\d{4}|\\d{2})(?![:.\\d]| ?[ap]\\.?m\\b))?'

const DAY_AFTER = new RegExp(`\\b${ON}(?:the )?day after (?:tomorrow|tmrw|tmr)\\b`, 'g')
const TODAY = /\b(?:today|tonight)\b(?!['’])/g
const TOMORROW = new RegExp(`\\b${ON}(?:tomorrow|tmrw|tmr|tmw)\\b(?!['’])`, 'g')
const IN_N = /\bin (\d{1,3}|an?|one|two|three|four|five|six|seven|eight|nine|ten) (days?|weeks?)\b/g
const NEXT_WEEK = /\bnext week\b/g
const WEEKEND = /\b(?:this |on the |at the )?weekend\b/g
const NEXT_WEEKDAY = new RegExp(`\\b${ON}next (${WEEKDAY_WORD})\\b`, 'g')
const WEEKDAY = new RegExp(`\\b((?:on|this|by) )?(${WEEKDAY_WORD})\\b`, 'g')
const DAY_MONTH = new RegExp(`\\b${ON}(?:the )?(\\d{1,2})(?:st|nd|rd|th)? (?:of )?(${MONTH_WORD})\\b${YEAR}`, 'g')
const MONTH_DAY = new RegExp(`\\b${ON}(${MONTH_WORD}) (\\d{1,2})(?:st|nd|rd|th)?\\b${YEAR}`, 'g')
const NUMERIC = new RegExp(`\\b${ON}(\\d{1,2})/(\\d{1,2})(?:/(\\d{4}|\\d{2}))?\\b`, 'g')

const AT = '(?:(?:at|by|@) ?)?'
const MERIDIEM = new RegExp(`(?<![\\w:/])${AT}(\\d{1,2})(?:[:.](\\d{2}))? ?([ap])\\.?m\\b\\.?`, 'g')
const COLON = new RegExp(`(?<![\\w:/])${AT}(\\d{1,2}):(\\d{2})\\b(?! ?[ap]\\.?m\\b)`, 'g')
const AT_HOUR = /(?:\bat|@) ?(\d{1,2})\b(?![:/.]\d| ?(?:[ap]\.?m\b|days?|weeks?|%))/g
const NOON = /\b(?:at )?(?:noon|midday)\b/g
const PART = /\b(?:in the|this) (morning|afternoon|evening)\b/g
const PART_AFTER_DAY = /^\s+(?:in the )?(morning|afternoon|evening)\b/

/** Commas or a lone "on"/"at"/"by" left just before a removed phrase. */
const BEFORE_SPAN = /(?:\s+(?:on|at|by))?[\s,;:\-]*$/i
const AFTER_SPAN = /^[\s,;:\-]+/
