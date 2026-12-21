// What the MCP tools need of the phone link, and how they talk to it. No Electron: main/index.ts passes the real link in.

/** The focused phone as the tools see it. */
export interface PhonePort {
  /** One value per connection: a new connection means a new agent session on the phone. */
  session: object
  /** The paired phone's id; the name stands in where there is none. */
  id?: string
  name: string
  connected: boolean
  /** How it is connected now or was last: Wi-Fi, Tailscale, USB or the relay. */
  path?: 'lan' | 'tailscale' | 'usb' | 'relay' | null
  /** What the phone's hello listed for this computer. */
  features: readonly string[]
  /** One request, answered with the reply's fields; rejects with an error that has the phone's `code` and message. */
  request(t: string, params: Record<string, unknown>, timeoutMs: number): Promise<Record<string, unknown>>
  /** One message with no answer, such as notif.dismiss or clip.set. */
  send(t: string, fields: Record<string, unknown>): void
  /**
   * Offers a file from this computer as a stream ([t] with its stream number and [fields]); true once all of it went.
   * [watch] hears the stream's number (so it can be cancelled) and the bytes sent so far.
   */
  sendFile?(t: string, fields: Record<string, unknown>, path: string, watch?: { onStream?(stream: number): void; onProgress?(sent: number): void }): Promise<boolean>
  /** This computer's adb and the phone's serial, while the phone is on the USB cable with debugging allowed (Dev Mode). */
  cable?(): { bin: string; serial: string } | null
}

export const phoneId = (phone: PhonePort) => phone.id ?? phone.name

const PATHS = { lan: 'Wi-Fi', tailscale: 'Tailscale', usb: 'USB', relay: 'the relay' } as const

/** One phone as list_phones and the "which phone" answer show it. */
export function phoneLine(phone: PhonePort, picked: boolean): string {
  const how = phone.connected ? `connected${phone.path ? ` over ${PATHS[phone.path]}` : ''}` : 'not connected'
  const agents = phone.connected && !phone.features.includes('agent') ? ', AI agents off' : ''
  return `- ${phone.name} (${how}${agents})${picked ? ', in use' : ''}`
}

/** Which phone a call goes to: the one asked for, else the one this agent used, else the only one connected. */
export type PhonePick = { phone: PhonePort } | { fail: string }

export function pickPhone(phones: readonly PhonePort[], asked: string, last: string | undefined): PhonePick {
  const want = asked.trim().toLowerCase()
  if (want) {
    const exact = phones.filter((p) => phoneId(p).toLowerCase() === want || p.name.toLowerCase() === want)
    const loose = exact.length ? exact : phones.filter((p) => p.name.toLowerCase().includes(want))
    if (loose.length === 1) return { phone: loose[0] }
    const list = phones.map((p) => phoneLine(p, false)).join('\n')
    if (!loose.length) return { fail: phones.length ? `No phone called "${asked.trim()}". Phones on this computer:\n${list}` : `${NOT_CONNECTED}.` }
    return { fail: `More than one phone matches "${asked.trim()}". Use its full name:\n${list}` }
  }
  if (last) {
    const kept = phones.find((p) => phoneId(p) === last)
    if (kept) return { phone: kept }
  }
  const connected = phones.filter((p) => p.connected)
  if (connected.length === 1) return { phone: connected[0] }
  if (connected.length > 1) {
    return {
      fail: `${connected.length} phones are connected to CalmOS on this computer. Ask the person which one to use, then call again with device set to its name:\n${connected.map((p) => phoneLine(p, false)).join('\n')}`,
    }
  }
  if (phones.length === 1) return { phone: phones[0] }
  return { fail: `${NOT_CONNECTED}. Ask the person to open CalmOS on the phone and check it shows as connected on this computer.` }
}

/** agent.start's answer. */
export interface StartInfo {
  w: number
  h: number
  sdk: number
  typing: boolean
  screenshot: boolean
  /** Android's version name ("16"), the maker and model, and the build; empty on phones that don't say. */
  release: string
  /** The security patch date ("2026-11-01"); empty on phones that don't say. */
  patch: string
  maker: string
  model: string
  build: string
  /** What this phone's agent requests also take (LinkAgent.ACTS): "into" (type into a field found by its words), "was" (an element found again by its words once the screen changed), "fresh" (open an app anew), "timers" (agent.timers reads a clock app's notifications). */
  acts: string[]
}

/** Timeouts by request: approvals on the phone wait up to 60 s; several steps may each settle or wait, and one may need an approval. */
export function timeoutFor(t: string): number {
  if (t === 'agent.batch') return 240_000
  if (t === 'agent.act' || t === 'agent.open' || t === 'agent.ask' || t === 'agent.start') return 75_000
  if (t === 'agent.screen' || t === 'agent.screenshot') return 15_000
  // The phone holds agent.wait up to 25 s (AgentWait.MAX_MS).
  if (t === 'agent.wait') return 35_000
  // The phone answers once its pointer has drawn the marks: up to about 30 s for 12.
  if (t === 'agent.draw') return 45_000
  // The phone plays a pointer test's motions for up to about 60 s.
  if (t === 'agent.pointer_test') return 90_000
  if (t === 'dev.result') return 30_000
  if (t === 'dev.shell') return 70_000
  // A switch reads and sets through the lane, and Restore may put back several, one command at a time.
  if (t === 'dev.switch') return 150_000
  // Opening an app on the test display waits for it to start (up to 30 s on the phone).
  if (t === 'dev.display') return 50_000
  // Showing a background run's app on the person's screen waits for it to move there (up to 30 s on the phone).
  if (t === 'agent.hidden') return 50_000
  return 20_000
}

export const NOT_CONNECTED = "Your phone isn't connected to CalmOS on this computer"
export const NO_SESSION = 'No agent session'
/** How the phone's answer starts when it ended this agent's background run (BackgroundRules.GONE). */
export const BACKGROUND_GONE = "This agent's background run has ended"
/** What agent.start's acts list says when the phone has background runs (BackgroundRules.ACT). */
export const BACKGROUND_ACT = 'hidden'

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
  const t = (v: unknown) => (typeof v === 'string' ? v.replace(/\s+/g, ' ').trim().slice(0, 100) : '')
  return {
    w: n(data.w),
    h: n(data.h),
    sdk: n(data.sdk),
    typing: data.typing === true,
    screenshot: data.screenshot !== false,
    release: t(data.release),
    patch: t(data.patch),
    maker: t(data.maker),
    model: t(data.model),
    build: t(data.build),
    acts: Array.isArray(data.acts) ? data.acts.filter((a): a is string => typeof a === 'string').slice(0, 20) : [],
  }
}

/** The start of the phone's answer when a step is the person's to do (LinkAgent.PERSON_STEP). */
export const PERSON_STEP = 'This step is for the person to do on the phone'

/** More texts and replies than this in BURST_MS wait for the person's OK, as on the phone. */
export const BURST = 20
export const BURST_MS = 60_000

/** Whether text holds a payment card number: 13 to 19 digits, maybe split by spaces or dashes, that pass the Luhn check. */
export function hasCardNumber(text: string): boolean {
  for (const match of text.matchAll(/(?<!\d)\d(?:[ -]?\d){12,18}(?!\d)/g)) {
    const digits = match[0].replace(/\D/g, '')
    if (/^(\d)\1+$/.test(digits)) continue
    let sum = 0
    for (let i = 0; i < digits.length; i++) {
      let d = Number(digits[digits.length - 1 - i])
      if (i % 2 === 1) {
        d *= 2
        if (d > 9) d -= 9
      }
      sum += d
    }
    if (sum % 10 === 0) return true
  }
  return false
}

/**
 * What to tell an agent after the phone said no or failed: the phone's own
 * words, then what to do next where that is clear.
 */
export function explainFailure(failure: PhoneFailure): string {
  const { code, message } = failure
  const words = message.replace(/[.\s]+$/, '')
  const next = (() => {
    if (message.startsWith(PERSON_STEP)) return 'It wasn\'t done, and the phone is showing the person what to do. Tell them in one line what\'s left for them, then call wait_for with until "person": it returns once they have done it, and you go on. Don\'t look for another way to do it.'
    if (/not allowed on the phone/i.test(message)) return "The person said no or didn't answer within a minute. Don't try it again unless they ask, and don't look for another way to do it."
    if (/payment and banking/i.test(message)) return 'These apps stay off-limits to agents. Tell the person if the task needs one; they can do that part themselves.'
    if (/locked on the phone/i.test(message)) return 'App lock keeps this app off-limits. Tell the person if the task needs it.'
    if (/unlock the phone/i.test(message)) return 'Ask the person to unlock their phone, then try again.'
    if (/screen first/i.test(message)) return "Ask the person to turn on their phone's screen, then try again."
    if (/stopped on the phone/i.test(message)) return "The person stopped you. Steps before the Stop may have happened. Stop this task here: don't retry it or look for another way, and tell the person in one line where you stopped. When they ask you to go on, read the screen first and carry on from there; your next call starts again on its own, without asking them."
    if (/control from computers/i.test(message)) return 'Ask the person to turn it on in Settings > Computers on the phone.'
    if (/tap a text field first/i.test(message)) return "Pass element: the text field's number from the latest screen."
    if (/no element matches/i.test(message)) return 'Use an element number from the latest screen, or scroll if it may be further down.'
    if (/did not answer|didn't answer/i.test(message)) return "The phone didn't answer in time. It may be busy or the connection dropped. Try again in a moment."
    if (/not connected/i.test(message)) return 'Ask the person to check the phone is connected in CalmOS on this computer.'
    if (/turned off for this computer/i.test(message)) return 'Ask the person to turn it on for this computer in Settings > Computers on the phone.'
    if (code === 'not_found') return 'It may have gone or changed. Read it again and use what is there now.'
    return ''
  })()
  return next ? `${words}. ${next}` : `${words}.`
}
