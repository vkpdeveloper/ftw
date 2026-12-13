import type { CallLogEntry } from '../../shared/protocol'
import { dayLabel, durationLabel } from './format'

/** One row in call history: calls in a row with the same number and outcome show once, with a count. */
export interface CallRow {
  key: string
  number: string
  name?: string
  hidden: boolean
  type: CallLogEntry['type']
  video: boolean
  /** The newest call in the row. */
  time: number
  duration: number
  count: number
  /** A missed call in the row that nobody has looked at yet. */
  fresh: boolean
}

export interface CallDay {
  day: string
  rows: CallRow[]
}

const LABELS: Record<CallLogEntry['type'], string> = {
  in: 'Incoming',
  out: 'Outgoing',
  missed: 'Missed',
  rejected: 'Declined',
  blocked: 'Blocked',
  voicemail: 'Voicemail',
}

/** Phones format the same number many ways (+91 98000 00011, 9800000011), so compare the last 10 digits. */
const digits = (number: string) => number.replace(/\D/g, '').slice(-10)

/** "Missed", "Outgoing video, 4:12". A call that was never picked up has no length to show. */
export function callLine(row: Pick<CallRow, 'type' | 'video' | 'duration'>): string {
  const label = row.video ? `${LABELS[row.type]} video` : LABELS[row.type]
  return (row.type === 'in' || row.type === 'out') && row.duration > 0 ? `${label}, ${durationLabel(row.duration)}` : label
}

export const callTitle = (row: Pick<CallRow, 'name' | 'number' | 'hidden'>) =>
  row.name || (row.hidden || !row.number ? 'Private number' : row.number)

/** Missed and declined calls are the ones a person may want to return. */
export const isMissed = (call: Pick<CallLogEntry, 'type'>) => call.type === 'missed' || call.type === 'rejected'

/** Newest first, grouped by day, with back-to-back calls from one number and outcome joined. */
export function groupCalls(calls: CallLogEntry[], now = Date.now()): CallDay[] {
  const days: CallDay[] = []
  const sorted = [...calls].sort((a, b) => b.time - a.time)
  for (const call of sorted) {
    const day = dayLabel(call.time, now)
    let group = days[days.length - 1]
    if (!group || group.day !== day) {
      group = { day, rows: [] }
      days.push(group)
    }
    const last = group.rows[group.rows.length - 1]
    const same =
      last &&
      last.type === call.type &&
      last.video === !!call.video &&
      (last.hidden || !last.number ? !!call.hidden || !call.number : !call.hidden && digits(last.number) === digits(call.number))
    if (same) {
      last.count++
      last.fresh ||= !!call.new
      last.name ||= call.name
      continue
    }
    group.rows.push({
      key: call.callId,
      number: call.number,
      name: call.name,
      hidden: !!call.hidden || !call.number,
      type: call.type,
      video: !!call.video,
      time: call.time,
      duration: call.duration,
      count: 1,
      fresh: !!call.new,
    })
  }
  return days
}

/**
 * The line under the dial field about call history: none while it shows, how to turn it on
 * when it is only off, and why it can't show when the phone's build can't read the call log (Play).
 */
export function callHistoryNote({ hasLog, logShared }: { hasLog: boolean; logShared: boolean }): string | null {
  if (hasLog) return null
  return logShared
    ? 'To see all your calls here, turn on Settings > Computers > Call history on the phone.'
    : "This phone's version of CalmOS can't read the call log, so call history isn't shown here."
}
