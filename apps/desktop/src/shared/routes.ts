/**
 * What CalmOS tried on each route while a phone is away, and the words Home
 * shows for it. The link records how the last dial went on each route; the
 * words also take what this computer knows (is adb here, is Tailscale
 * running). Pure, so the main process and tests share it.
 */
import type { PathKind } from './bridge'

/**
 * How one route went in the last dial:
 * - none: no address to dial on it.
 * - no_answer: dialed, nothing answered.
 * - not_finished: something answered and the handshake did not finish.
 * - other_phone: a different phone answered.
 */
export type RouteResult = 'none' | 'no_answer' | 'not_finished' | 'other_phone'

export interface RouteTry {
  path: PathKind
  result: RouteResult
  /** The phone was seen on this route (mDNS, the tailnet, the cable) when the dial began. */
  seen: boolean
}

/** One dial over every route: when it ended and how each route went. */
export interface DialReport {
  at: number
  tries: RouteTry[]
}

/** What the cable looks like to adb here. */
export type CableState = 'no_adb' | 'none' | 'unauthorized' | 'no_permissions' | 'offline' | 'device'

export interface RouteContext {
  cable: CableState
  /** The Tailscale command answered on this computer. */
  tailscaleHere: boolean
  /** Signed in to the relay here; `other_account` when the phone said it is signed in with another Google account. */
  relay?: RelayHere
  /** A dial is under way now. */
  dialing: boolean
}

export type RelayHere = 'signed_out' | 'signed_in' | 'other_account'

/** Said wherever the phone's relay account is not this computer's (its hello's `relay`). */
export const RELAY_OTHER_ACCOUNT = 'Your phone is signed in to the relay with another Google account'

/** A route as Home lists it while the phone is away. */
export interface RouteStatus {
  path: PathKind
  /** What it found, in plain words. */
  result: string
}

/** The order Home lists them in: the usual route first, the cable last. */
export const ROUTE_ORDER: PathKind[] = ['lan', 'tailscale', 'relay', 'usb']

/** Worse outcomes hide behind better ones: a phone that answered says more than one that did not. */
const RANK: Record<RouteResult, number> = { none: 0, no_answer: 1, not_finished: 2, other_phone: 3 }

/** The most telling outcome of one route's addresses; none with no address. */
export function routeResult(outcomes: readonly Exclude<RouteResult, 'none'>[]): RouteResult {
  return outcomes.reduce<RouteResult>((best, o) => (RANK[o] > RANK[best] ? o : best), 'none')
}

/** The outcome of one address's dial, from the error it ended with. */
export function outcomeOf(stage: 'connect' | 'handshake', error: unknown): Exclude<RouteResult, 'none'> {
  if (stage === 'connect') return 'no_answer'
  const message = error instanceof Error ? error.message : String(error)
  return /different phone/i.test(message) ? 'other_phone' : 'not_finished'
}

function cableWords(state: CableState): string | null {
  if (state === 'no_adb') return 'Needs adb on this computer'
  if (state === 'unauthorized') return 'Allow USB debugging on the phone'
  if (state === 'no_permissions') return 'adb cannot open the phone'
  if (state === 'offline') return 'Plugged in, but adb sees it offline'
  return null
}

/** The words for one route. */
export function routeWords(path: PathKind, tried: RouteTry | undefined, ctx: RouteContext): string {
  if (path === 'usb') {
    // The cable as adb sees it now comes first: an unplugged phone is not "no answer" from the last dial.
    const cable = cableWords(ctx.cable)
    if (cable) return cable
    if (ctx.cable !== 'device') return 'Not plugged in'
    if (tried && tried.result !== 'none') return answered(tried.result, 'Plugged in, no answer')
    return ctx.dialing ? 'Trying now' : 'Plugged in'
  }
  if (path === 'tailscale' && !ctx.tailscaleHere) return 'Tailscale is not running here'
  if (path === 'relay' && ctx.relay !== 'signed_in') return ctx.relay === 'other_account' ? 'Phone uses another account' : 'Not signed in'
  if (ctx.dialing) return 'Trying now'
  if (!tried) return 'Not tried yet'
  // Old addresses and, on a tailnet, other phones are tried too: another device answering there only means this one is not.
  const result = tried.result === 'other_phone' && !tried.seen ? 'no_answer' : tried.result
  if (path === 'tailscale') {
    if (result === 'none' || (result === 'no_answer' && !tried.seen)) return 'Phone offline on Tailscale'
    return answered(result, 'Seen, but no answer')
  }
  // Nothing in the room: the phone is offline, or CalmOS on it is not signed in to the relay.
  if (path === 'relay') return answered(result, 'Phone not on the relay')
  if (result === 'none') return 'Not found on this network'
  return answered(result, tried.seen ? 'Seen, but no answer' : 'Not found on this network')
}

function answered(result: RouteResult, noAnswer: string): string {
  if (result === 'other_phone') return 'A different phone answered'
  if (result === 'not_finished') return 'Answered, but did not finish connecting'
  return noAnswer
}

/** Every route with its words, in [ROUTE_ORDER]. */
export function routeStatuses(report: DialReport | null, ctx: RouteContext): RouteStatus[] {
  return ROUTE_ORDER.map((path) => ({ path, result: routeWords(path, report?.tries.find((t) => t.path === path), ctx) }))
}

/** The report of a dial that found nothing: each route's most telling outcome, from each address tried on it. */
export function dialReport(
  tried: readonly { path: PathKind; outcome?: Exclude<RouteResult, 'none'> }[],
  seen: Partial<Record<PathKind, boolean>>,
  at: number,
): DialReport {
  return {
    at,
    tries: ROUTE_ORDER.map((path) => ({
      path,
      result: routeResult(tried.filter((t) => t.path === path).map((t) => t.outcome ?? 'no_answer')),
      seen: !!seen[path],
    })),
  }
}

export interface HintContext {
  /** The Tailscale command answered on this computer. */
  tailscaleHere: boolean
  /** The phone said it is signed in to the relay with another Google account. */
  relayOtherAccount?: boolean
  /** The phone was reached over Tailscale before, so it is known there. */
  phoneOnTailnet: boolean
}

/**
 * The one thing most worth checking while the phone is away, picked from the
 * last dial; null before anything was tried. The route rows say what each
 * route found; this says what to do about it.
 */
export function thingsToCheck(report: DialReport | null, ctx: HintContext): string | null {
  if (!report) return null
  const tried = (path: PathKind) => report.tries.find((t) => t.path === path)
  if (report.tries.some((t) => t.result === 'not_finished')) {
    return "The phone answered but didn't finish connecting. If this computer was removed on the phone, pair it again."
  }
  if (ctx.relayOtherAccount) return `${RELAY_OTHER_ACCOUNT}. Sign in with the same one on both.`
  const silent = (t: RouteTry | undefined) => !!t && t.seen && (t.result === 'none' || t.result === 'no_answer')
  if (silent(tried('lan'))) return "The phone is on this Wi-Fi but CalmOS isn't answering. Open it on the phone."
  if (ctx.tailscaleHere && silent(tried('tailscale'))) return "The phone is on Tailscale but CalmOS isn't answering. Open it on the phone."
  if (!ctx.tailscaleHere && ctx.phoneOnTailnet) return 'Start Tailscale here to reach the phone away from home.'
  return 'Open CalmOS on the phone once; some phones stop apps in the background. Connect to computers must be on.'
}
