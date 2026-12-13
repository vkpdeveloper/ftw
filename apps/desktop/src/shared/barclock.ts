// Alarms and timers typed into the bar ("alarm 7am", "wake me at 6:45",
// "alarm in 45 min", "timer 1h30 for pasta"), parsed on the computer so the
// row says exactly what the phone's Clock app will get before Enter. Pure,
// so the bar and the tests share it.

import { safeLocale } from './locale'
import type { ClockSet } from './protocol'

export interface ClockParse {
  set: ClockSet
  /** "Alarm at 7:00 AM: gym", "Timer 10 min". */
  title: string
  detail?: string
}

export interface ClockOptions {
  /** 12-hour clock with AM and PM; else 24-hour. */
  hour12: boolean
  /** For an alarm in some minutes: when it rings, on this computer's clock. */
  now: number
}

/** What clock.set takes (docs/companion-protocol.md). */
export const CLOCK_LIMITS = { inMinutes: 1440, seconds: 86_400, label: 120 } as const

const ALARM = /^(?:set\s+(?:an?\s+)?)?alarm(?:\s+(?:at|for))?\s+(.+)$/
const WAKE = /^wake\s+me(?:\s+up)?(?:\s+at)?\s+(.+)$/
const TIMER = /^(?:(?:set|start)\s+(?:an?\s+)?)?timer(?:\s+(?:for|of))?\s+(.+)$/
/** "10 min timer", "10 min timer for tea". */
const TIMER_AFTER = /^(.+?)\s+timer(\s.*)?$/

/** What may follow the time or the length: nothing, "for" being typed, or "for <label>". */
function labelOf(rest: string): string | undefined | null {
  const tail = rest.trim()
  if (!tail || /^(?:f|fo|for)$/.test(tail)) return undefined
  const m = /^for\s+(.+)$/.exec(tail)
  if (!m) return null
  return m[1].trim().slice(0, CLOCK_LIMITS.label) || undefined
}

/** A time of day at the start of [text]: "7am", "6:45", "7.30 pm", "0730", "noon"; with what is left. */
export function readTime(text: string): { hour: number; minute: number; rest: string } | null {
  const word = /^(noon|midday|midnight)\b(.*)$/.exec(text)
  if (word) return { hour: word[1] === 'midnight' ? 0 : 12, minute: 0, rest: word[2] }
  const m = /^(\d{1,4})(?:[:.](\d{2}))?\s*(a\.?m\.?|p\.?m\.?|a|p)?(?=\s|$)(.*)$/.exec(text)
  if (!m) return null
  let digits = m[1]
  let minuteText = m[2]
  if (digits.length > 2) {
    // "730", "0730": hours and minutes without the colon.
    if (minuteText !== undefined) return null
    minuteText = digits.slice(-2)
    digits = digits.slice(0, -2)
  }
  let hour = Number(digits)
  const minute = minuteText === undefined ? 0 : Number(minuteText)
  if (minute > 59) return null
  const half = m[3]?.[0]
  if (half) {
    if (hour < 1 || hour > 12) return null
    if (half === 'a') hour = hour === 12 ? 0 : hour
    else hour = hour === 12 ? 12 : hour + 12
  } else if (hour > 23) {
    return null
  }
  return { hour, minute, rest: m[4] }
}

const UNITS: Record<string, number> = { h: 3600, m: 60, s: 1 }

function unitOf(word: string | undefined): number | undefined {
  if (!word) return undefined
  if (/^(?:h|hr|hrs|hour|hours)$/.test(word)) return UNITS.h
  if (/^(?:m|min|mins|minute|minutes)$/.test(word)) return UNITS.m
  if (/^(?:s|sec|secs|second|seconds)$/.test(word)) return UNITS.s
  return undefined
}

/**
 * A length of time at the start of [text], in seconds: "10 min", "1h30",
 * "1 hour 30 minutes", "90s", "1.5 h", "an hour", "half an hour"; a bare
 * number is minutes. With what is left.
 */
export function readDuration(text: string): { seconds: number; rest: string } | null {
  const phrase = /^(half an hour|an hour|a minute)\b(.*)$/.exec(text)
  if (phrase) return { seconds: phrase[1] === 'half an hour' ? 1800 : phrase[1] === 'an hour' ? 3600 : 60, rest: phrase[2] }
  let rest = text
  let total = 0
  let parts = 0
  let last: number | undefined
  for (;;) {
    const number = /^\s*(?:and\s+)?(\d+(?:\.\d+)?)/.exec(rest)
    if (!number) break
    let after = rest.slice(number[0].length)
    const word = /^\s*([a-z]+)(?=[\s\d]|$)/.exec(after)
    let unit = unitOf(word?.[1])
    if (unit !== undefined) {
      after = after.slice(word![0].length)
    } else {
      // A number with no unit ends where a word or the text does ("10 for tea").
      if (!/^(?:\s|$)/.test(after)) break
      // "1h30": a number after hours is minutes, after minutes seconds; alone it is minutes.
      unit = last === UNITS.h ? UNITS.m : last === UNITS.m ? UNITS.s : parts ? undefined : UNITS.m
    }
    if (unit === undefined || (last !== undefined && unit >= last)) break
    total += Number(number[1]) * unit
    rest = after
    parts++
    last = unit
  }
  if (!parts) return null
  return { seconds: Math.round(total), rest }
}

/** "7:00 AM" or "07:00". */
export function clockText(hour: number, minute: number, hour12: boolean): string {
  const mm = String(minute).padStart(2, '0')
  if (!hour12) return `${String(hour).padStart(2, '0')}:${mm}`
  return `${hour % 12 || 12}:${mm} ${hour < 12 ? 'AM' : 'PM'}`
}

/** "1 h 30 min", "45 s", "2 min 5 s". */
export function lengthText(seconds: number): string {
  const h = Math.floor(seconds / 3600)
  const m = Math.floor((seconds % 3600) / 60)
  const s = seconds % 60
  return [h && `${h} h`, m && `${m} min`, s && `${s} s`].filter(Boolean).join(' ') || '0 s'
}

const withLabel = (title: string, label?: string) => (label ? `${title}: ${label}` : title)

function alarmIn(seconds: number, label: string | undefined, options: ClockOptions): ClockParse | null {
  const inMinutes = Math.max(1, Math.round(seconds / 60))
  if (seconds <= 0 || inMinutes > CLOCK_LIMITS.inMinutes) return null
  const rings = new Date(options.now + inMinutes * 60_000)
  return {
    set: { kind: 'alarm', inMinutes, ...(label ? { label } : {}) },
    title: withLabel(`Alarm in ${lengthText(inMinutes * 60)}`, label),
    detail: `Rings at ${clockText(rings.getHours(), rings.getMinutes(), options.hour12)}`,
  }
}

function alarmAt(rest: string, options: ClockOptions): ClockParse | null {
  const relative = /^in\s+(.+)$/.exec(rest)
  if (relative) {
    const length = readDuration(relative[1])
    if (!length) return null
    const label = labelOf(length.rest)
    return label === null ? null : alarmIn(length.seconds, label, options)
  }
  const time = readTime(rest)
  if (!time) return null
  const label = labelOf(time.rest)
  if (label === null) return null
  return {
    set: { kind: 'alarm', hour: time.hour, minute: time.minute, ...(label ? { label } : {}) },
    title: withLabel(`Alarm at ${clockText(time.hour, time.minute, options.hour12)}`, label),
    detail: "In the phone's Clock app",
  }
}

function timer(seconds: number, label: string | undefined): ClockParse | null {
  if (seconds < 1 || seconds > CLOCK_LIMITS.seconds) return null
  return {
    set: { kind: 'timer', seconds, ...(label ? { label } : {}) },
    title: withLabel(`Timer ${lengthText(seconds)}`, label),
    detail: "In the phone's Clock app",
  }
}

/** The alarm or timer [text] asks for, or null when it isn't one the phone can take. */
export function parseClock(text: string, options: ClockOptions): ClockParse | null {
  const said = text.trim().toLowerCase().replace(/\s+/g, ' ')
  if (said.length > 200) return null
  const alarm = ALARM.exec(said) ?? WAKE.exec(said)
  if (alarm) return alarmAt(alarm[1], options)
  const asked = TIMER.exec(said)
  if (asked) {
    const length = readDuration(asked[1])
    if (!length) return null
    const label = labelOf(length.rest)
    return label === null ? null : timer(length.seconds, label)
  }
  const after = TIMER_AFTER.exec(said)
  if (after) {
    const length = readDuration(after[1])
    if (!length || length.rest.trim()) return null
    const label = labelOf(after[2] ?? '')
    return label === null ? null : timer(length.seconds, label)
  }
  return null
}

/** Whether this computer's clock shows AM and PM, for the rows. */
export function usesHour12(locale?: string): boolean {
  try {
    const cycle = new Intl.DateTimeFormat(safeLocale(locale), { hour: 'numeric' }).resolvedOptions().hourCycle
    return cycle === 'h11' || cycle === 'h12'
  } catch {
    return true
  }
}
