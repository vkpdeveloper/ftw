/**
 * Sign-in codes never go into the notification history readable.
 *
 * CalmOS treats a one-time code as something that lives for minutes: the
 * phone keeps the last one for ten minutes and never the message, this
 * computer copies it and wipes it from the clipboard again, and the tray
 * offers it for ten minutes. A history kept for a year must not turn those
 * codes into a list anyone at the computer can search, so before a
 * notification is kept, every code in it is replaced with dots and the entry
 * is marked: the message stays findable ("Your bank code"), the code does not.
 *
 * Two rules, both on this computer:
 * - codes the phone just sent as `otp` (it found them in an SMS) are hidden
 *   wherever they show, in any notification, for ten minutes;
 * - a text that announces a code ("OTP", "verification code", "<#>", "is your
 *   code", Hindi forms) has the code-like tokens near that cue hidden, the way
 *   the phone's OtpParser finds them, leaving amounts and account endings be.
 */

export const CODE_MASK = '••••••'

/** How long a code from the phone is looked for in new notifications, as the phone keeps it. */
export const CODE_FRESH_MS = 10 * 60_000

const STRONG_CUES = [
  /\bO\.?T\.?P\.?s?\b/gi,
  /\bone[\s-]*time[\s-]*(?:password|passcode|pass\s+code|pin|code)\b/gi,
  /\b(?:verification|verify|security|secret|login|log[\s-]?in|sign[\s-]?in|auth|authentication|authori[sz]ation|confirmation|activation|access|2fa|two[\s-]?factor)\s+(?:code|pin)\b/gi,
  /\bpass\s*code\b|\btemporary\s+password\b/gi,
  /\b(?:login|log\s*in|sign\s*in|secret)\s+pin\b/gi,
  /\b(?:use|enter)\s+(?:the\s+)?(?:code\s+)?\S+\s+to\s+(?:verify|log|sign|confirm|complete|continue|reset)/gi,
  /<#>/g,
  /ओटीपी|ओ\.टी\.पी|वन\s*टाइम\s*पासवर्ड|सत्यापन\s*कोड|गुप्त\s*कोड|पासकोड/g,
]
const WEAK_CUES = [/\bcodes?\b/gi, /कोड/g]
const STRONG_REACH = 120
const WEAK_REACH = 40

/** Words before "code" that make it something other than a sign-in code. */
const NOT_A_CODE_WORDS =
  /\b(?:promo|coupon|referral|refer|discount|voucher|gift|offer|reward|cashback|booking|tracking|order|product|item|postal|zip|area|std|country|ifsc|swift|branch|qr|bar|error|status|reason|response|plan|scheme|dress|hsn|invite)\b[^.]{0,20}$/i

/**
 * A code token: "482913", "482-913", "482 913", "G-482913", or a 4 to 8
 * character capital-letter-and-digit code with at least two digits.
 */
const CANDIDATE =
  /(?<![\p{L}\p{N}.,/*#₹$+@_-])(?<!\d[- ])(?:[A-Z]{1,3}-)?(?:\d{3,4}[- ]\d{3,4}|\d{4,8}|(?=[A-Z\d]*\d[A-Z\d]*\d)(?=[A-Z\d]*[A-Z])[A-Z\d]{4,8})(?![\p{L}\p{N}_@]|[.,:/]\d|[- ]\d)/gu

/** Words right before a number that make it an amount, an account, a reference or a phone number. */
const NOT_A_CODE_BEFORE =
  /(?:\b(?:rs|inr|usd|eur|gbp|amt|amount|bal|balance|avl|limit|emi|a\/c|ac|acct|account|card|ending(?:\s+(?:with|in))?|ends(?:\s+(?:with|in))?|no|number|ref|reference|txn|utr|rrn|order|id|awb|tracking|pnr|call|dial|helpline|care|toll[\s-]?free|ph|phone|mob|mobile|whatsapp|flight|train|seat|room|flat|x{2,})|[*₹$#])[\s.:#-]*$/i

const NOT_A_CODE_AFTER = /^\s*(?:rs\b|inr\b|rupees|\/-|mins?\b|minutes|hrs?\b|hours?\b|secs?\b|seconds|days?\b|months?\b|years?\b|kms?\b|kg\b|gb\b|mb\b|%|points|pts\b|am\b|pm\b)/i

interface Cue {
  start: number
  end: number
  reach: number
}

function cuesIn(text: string): Cue[] {
  const cues: Cue[] = []
  for (const re of STRONG_CUES) {
    for (const m of text.matchAll(re)) {
      const before = text.slice(0, m.index)
      const after = text.slice(m.index + m[0].length)
      // "No OTP needed" announces no code.
      if (/\b(?:no|without)\s+$/i.test(before) || /^[\s-]*(?:not\s+(?:required|needed)|free\b|less\b)/i.test(after)) continue
      cues.push({ start: m.index, end: m.index + m[0].length, reach: STRONG_REACH })
    }
  }
  for (const re of WEAK_CUES) {
    for (const m of text.matchAll(re)) {
      if (NOT_A_CODE_WORDS.test(text.slice(Math.max(0, m.index - 30), m.index))) continue
      cues.push({ start: m.index, end: m.index + m[0].length, reach: WEAK_REACH })
    }
  }
  return cues
}

/** Where the code-like tokens near a cue sit in [text], as [start, end) pairs. */
function codeSpans(text: string): [number, number][] {
  const cues = cuesIn(text)
  if (!cues.length) return []
  const spans: [number, number][] = []
  for (const m of text.matchAll(CANDIDATE)) {
    const start = m.index
    const end = start + m[0].length
    const near = cues.some((cue) => (end <= cue.start ? cue.start - end : start >= cue.end ? start - cue.end : 0) <= cue.reach)
    if (!near) continue
    if (NOT_A_CODE_BEFORE.test(text.slice(Math.max(0, start - 24), start))) continue
    if (NOT_A_CODE_AFTER.test(text.slice(end))) continue
    // A year after a month ("Dec 2026") is a date.
    if (/^(?:19|20)\d\d$/.test(m[0]) && /\b(?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\.?\s*,?\s*(?:\d{1,2}\s*,?\s*)?$/i.test(text.slice(0, start))) continue
    spans.push([start, end])
  }
  return spans
}

const escape = (s: string) => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')

/** "482913" is also written "482 913" or "482-913"; all three are hidden. */
function knownPattern(codes: readonly string[]): RegExp | null {
  const forms = new Set<string>()
  for (const code of codes) {
    const plain = code.replace(/[\s-]/g, '')
    if (plain.length < 3) continue
    forms.add(escape(code))
    forms.add(plain.split('').map(escape).join('[\\s-]?'))
  }
  if (!forms.size) return null
  return new RegExp(`(?<![\\p{L}\\p{N}])(?:${[...forms].join('|')})(?![\\p{L}\\p{N}])`, 'gu')
}

/**
 * [text] with every sign-in code in it replaced by [CODE_MASK]: the [known]
 * codes the phone just sent, and code-like tokens near a word that announces
 * a code. [hid] says whether anything was hidden.
 */
export function hideCodes(text: string, known: readonly string[] = []): { text: string; hid: boolean } {
  if (!text) return { text, hid: false }
  let out = text
  let hid = false
  const pattern = knownPattern(known)
  if (pattern) {
    const next = out.replace(pattern, CODE_MASK)
    if (next !== out) hid = true
    out = next
  }
  const spans = codeSpans(out)
  if (spans.length) {
    hid = true
    for (let i = spans.length - 1; i >= 0; i--) out = out.slice(0, spans[i][0]) + CODE_MASK + out.slice(spans[i][1])
  }
  return { text: out, hid }
}

/** Codes the phone sent lately, kept in memory only and forgotten after [CODE_FRESH_MS]. */
export class RecentCodes {
  private codes: { code: string; at: number }[] = []

  add(code: string, now = Date.now()) {
    if (typeof code !== 'string' || !code.trim()) return
    this.codes = [...this.live(now).filter((c) => c.code !== code), { code, at: now }]
  }

  list(now = Date.now()): string[] {
    return this.live(now).map((c) => c.code)
  }

  private live(now: number) {
    this.codes = this.codes.filter((c) => now - c.at < CODE_FRESH_MS)
    return this.codes
  }
}
