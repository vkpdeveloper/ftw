// What the MCP tools need of the phone link, and how they talk to it. No Electron: main/index.ts passes the real link in.

/** The focused phone as the tools see it. */
export interface PhonePort {
  /** One value per connection: a new connection means a new agent session on the phone. */
  session: object
  name: string
  connected: boolean
  /** What the phone's hello listed for this computer. */
  features: readonly string[]
  /** One request, answered with the reply's fields; rejects with an error that has the phone's `code` and message. */
  request(t: string, params: Record<string, unknown>, timeoutMs: number): Promise<Record<string, unknown>>
  /** One message with no answer, such as notif.dismiss or clip.set. */
  send(t: string, fields: Record<string, unknown>): void
}

/** agent.start's answer. */
export interface StartInfo {
  w: number
  h: number
  sdk: number
  typing: boolean
  screenshot: boolean
}

/** Timeouts by request: approvals on the phone wait up to 60 s. */
export function timeoutFor(t: string): number {
  if (t === 'agent.act' || t === 'agent.open' || t === 'agent.ask' || t === 'agent.start') return 75_000
  if (t === 'agent.screen' || t === 'agent.screenshot') return 15_000
  return 20_000
}

export const NOT_CONNECTED = "Your phone isn't connected to CalmOS on this computer"
export const NO_SESSION = 'No agent session'

/** A request's failure as the phone said it. */
export interface PhoneFailure {
  code: string
  message: string
}

export function failureOf(error: unknown): PhoneFailure {
  if (typeof error === 'object' && error !== null) {
    const { code, message } = error as { code?: unknown; message?: unknown }
    return { code: typeof code === 'string' ? code : 'failed', message: typeof message === 'string' && message ? message : 'Something went wrong on the phone' }
  }
  return { code: 'failed', message: 'Something went wrong on the phone' }
}

export function parseStart(data: Record<string, unknown>): StartInfo {
  const n = (v: unknown) => (typeof v === 'number' && Number.isFinite(v) ? v : 0)
  return { w: n(data.w), h: n(data.h), sdk: n(data.sdk), typing: data.typing === true, screenshot: data.screenshot !== false }
}

/**
 * What to tell an agent after the phone said no or failed: the phone's own
 * words, then what to do next where that is clear.
 */
export function explainFailure(failure: PhoneFailure): string {
  const { code, message } = failure
  const words = message.replace(/[.\s]+$/, '')
  const next = (() => {
    if (/not allowed on the phone/i.test(message)) return "The person said no or didn't answer within a minute. Don't try it again unless they ask, and don't look for another way to do it."
    if (/payment and banking/i.test(message)) return 'These apps stay off-limits to agents. Tell the person if the task needs one; they can do that part themselves.'
    if (/locked on the phone/i.test(message)) return 'App lock keeps this app off-limits. Tell the person if the task needs it.'
    if (/unlock the phone/i.test(message)) return 'Ask the person to unlock their phone, then try again.'
    if (/screen first/i.test(message)) return "Ask the person to turn on their phone's screen, then try again."
    if (/stopped on the phone/i.test(message)) return 'The person stopped agents from the phone. Only they can let you back in; tell them.'
    if (/control from computers/i.test(message)) return 'Ask the person to turn it on in Settings > Computers on the phone.'
    if (/passwords are yours/i.test(message)) return 'Ask the person to type the password on the phone themselves.'
    if (/no element matches/i.test(message)) return 'Read the screen again and use an element number, or scroll if it may be further down.'
    if (/did not answer|didn't answer/i.test(message)) return "The phone didn't answer in time. It may be busy or the connection dropped. Try again in a moment."
    if (/not connected/i.test(message)) return 'Ask the person to check the phone is connected in CalmOS on this computer.'
    if (/turned off for this computer/i.test(message)) return 'Ask the person to turn it on for this computer in Settings > Computers on the phone.'
    if (code === 'not_found') return 'It may have gone or changed. Read it again and use what is there now.'
    return ''
  })()
  return next ? `${words}. ${next}` : `${words}.`
}
