import type { RecentCall } from '../shared/bridge'

const KEEP = 8

/** Phones format the same number many ways (+91 98000 00011, 9800000011), so compare the last 10 digits. */
const key = (number: string) => number.replace(/\D/g, '').slice(-10)

/**
 * [list] with [call] on top. A number shows once, at its latest time, and
 * keeps the name it was last seen with when this call has none.
 */
export function addRecent(list: RecentCall[], call: { number: string; name?: string }, time: number): RecentCall[] {
  const before = list.find((c) => key(c.number) === key(call.number))
  const name = call.name || before?.name
  const top: RecentCall = { number: call.number, time, ...(name ? { name } : {}) }
  return [top, ...list.filter((c) => c !== before)].slice(0, KEEP)
}
