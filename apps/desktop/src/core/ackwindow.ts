// How much of a file may wait unacknowledged, learned from its acks. To a
// side whose hello lists `fineAck` (it acks every 64 KB), a file keeps about
// two round trips of the link's rate in flight instead of a flat 4 MB, so a
// tap, a reply or an ack queues behind little more than the link itself holds.

/** Both: streams are acked every [FINE_ACK_EVERY], and files going the other way size what they keep in flight from those acks. */
export const FINE_ACK = 'fineAck'
export const FINE_ACK_EVERY = 64 * 1024
export const MIN_WINDOW = 256 * 1024
/** As much as a side that does not list `fineAck` gets. */
export const MAX_WINDOW = 4 * 1024 * 1024
/**
 * The window at the start. A link full at less than this shows its own rate
 * straight away; on a link that drops packets now and then a smaller start
 * would only ever see what the smaller window lets through, and stay small.
 */
export const START_WINDOW = 768 * 1024
/** The start lasts this many round trips after the first ack. */
export const START_ROUND_TRIPS = 3
/** A delivery rate is measured over this many round trips, so acks held up by a loss and then let go together are not taken for speed. */
export const RATE_ROUND_TRIPS = 2
const MIN_RATE_SPAN_MS = 20

/**
 * The send window of one stream: 2 x (fastest delivery rate) x (shortest
 * round trip), within [MIN_WINDOW] and [MAX_WINDOW], or 1 x while something
 * live waits behind the file. A round trip is the time from sending a chunk
 * to the first ack that covers it; a delivery rate is the bytes acked over
 * the last two round trips. Both are the best seen on this stream: a window
 * that holds a link back sees only what it lets through, so a rate measured
 * then must not pull the window down further.
 */
export class AckWindow {
  /** Shortest round trip, ms. */
  minRtt = Infinity
  /** Smoothed round trip, ms. */
  srtt = 0
  /** Fastest delivery rate, bytes per ms; 0 until known. */
  rate = 0
  /** The first few round trips, at [START_WINDOW] or more. */
  starting = true
  private acked = 0
  private firstAckAt = -1
  /** Chunks not yet acked: where each ends in the stream and when it went. */
  private readonly sent: { end: number; at: number }[] = []
  private head = 0
  /** Acks of about the last two round trips, oldest first, after the start as acking 0. */
  private readonly acks: { at: number; acked: number }[] = []

  constructor(private readonly now: () => number = () => performance.now()) {}

  /** A chunk went out; [end] is where it ends in the stream. */
  onSent(end: number) {
    const at = this.now()
    if (!this.acks.length) this.acks.push({ at, acked: 0 })
    this.sent.push({ end, at })
  }

  /** An ack came for [bytes] in total. */
  onAck(bytes: number) {
    if (bytes <= this.acked || !this.acks.length) return
    const at = this.now()
    if (this.firstAckAt < 0) this.firstAckAt = at
    let covered: { end: number; at: number } | null = null
    while (this.head < this.sent.length && this.sent[this.head].end <= bytes) covered = this.sent[this.head++]
    if (this.head > 1024) {
      this.sent.splice(0, this.head)
      this.head = 0
    }
    if (covered) {
      const rtt = Math.max(at - covered.at, 0.1)
      this.minRtt = Math.min(this.minRtt, rtt)
      this.srtt = this.srtt ? this.srtt + (rtt - this.srtt) / 8 : rtt
    }
    this.acked = bytes
    this.acks.push({ at, acked: bytes })
    if (!this.srtt) return
    // From the newest ack at least a span ago.
    const span = Math.max(RATE_ROUND_TRIPS * this.srtt, MIN_RATE_SPAN_MS)
    let from = this.acks.length - 1
    while (from >= 0 && this.acks[from].at > at - span) from--
    if (from < 0) return
    if (from > 64) {
      this.acks.splice(0, from)
      from = 0
    }
    const base = this.acks[from]
    if (at > base.at) this.rate = Math.max(this.rate, (bytes - base.acked) / (at - base.at))
    if (this.starting && at - this.firstAckAt >= START_ROUND_TRIPS * this.srtt) this.starting = false
  }

  /** Bytes that may wait unacknowledged now; [live]: something live waits behind them. */
  limit(live = false): number {
    const bdp = this.rate > 0 && this.minRtt < Infinity ? this.rate * this.minRtt : 0
    if (this.starting || !bdp) return Math.round(Math.min(MAX_WINDOW, Math.max(START_WINDOW, 2 * bdp)))
    return Math.round(Math.min(MAX_WINDOW, Math.max(MIN_WINDOW, (live ? 1 : 2) * bdp)))
  }
}
