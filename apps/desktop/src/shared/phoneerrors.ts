/**
 * A phone error as people read it: the plain sentence with the fix, and the
 * phone's own words kept for a Details tooltip. Most of the phone's messages
 * already say what to do (app/…/link); the ones that don't, and the ones this
 * computer makes when the phone drops, are put in plain words here.
 */
import { NOT_CONNECTED } from './outbox'

export interface ErrorWords {
  text: string
  /** The raw words, when [text] says something else; for a Details tooltip. */
  detail: string | null
}

/** What the phone says when a computer's own switch for this is off (LinkPermissions.DENIED). */
const ACCESS_OFF = 'Turned off for this computer in Settings > Computers on the phone'

/** The phone's per-computer switches, by the requests they cover, named as the phone names them (LinkPermissions.all). */
const ACCESS: [prefix: string, name: string][] = [
  ['notif.', 'Notifications'],
  ['live.state', 'Notifications'],
  ['otp', 'Sign-in codes'],
  ['sms.', 'Text messages'],
  ['mms.', 'Text messages'],
  ['call.', 'Calls and contacts'],
  ['contacts.', 'Calls and contacts'],
  ['calllog.', 'Calls and contacts'],
  ['clip.', 'Clipboard'],
  ['file.offer', 'Send files and links'],
  ['link.open', 'Send files and links'],
  ['photos.', 'Photos and videos'],
  ['files.', 'Phone files'],
  ['device.', 'Battery, ringer, volume and Find my phone'],
  ['ringer.', 'Battery, ringer, volume and Find my phone'],
  ['dnd.', 'Battery, ringer, volume and Find my phone'],
  ['find.', 'Battery, ringer, volume and Find my phone'],
  ['media.', 'Music'],
  ['apps.', 'Open apps'],
  ['app.open', 'Open apps'],
  ['app.shortcuts', 'Open apps'],
  ['launcher.', 'Open apps'],
  ['deep.', 'Deep mode and profiles'],
  ['profile.', 'Deep mode and profiles'],
  ['sync.', 'Tasks, notes, habits and spends'],
  ['screentime.', 'Screen time'],
  ['assistant.', 'Assistant and chats'],
  ['chats.', 'Assistant and chats'],
  ['screen.', 'Phone screen'],
  ['control.', 'Control the phone'],
  ['camera.', 'Phone camera'],
  ['proximity.', 'Nearby'],
]

/** The phone's switch for request [t], as the phone names it. */
export function accessName(t: string): string | null {
  return ACCESS.find(([prefix]) => t.startsWith(prefix))?.[1] ?? null
}

/** The session ended or timed out with the request on its way: it may have been done. */
const CUT_OFF = new Set(['Phone disconnected', 'The phone stopped answering', 'The phone did not answer'])

/**
 * Plain words for an error [code] and [message] from a request [t] to the
 * phone called [phone]. Unknown words pass through as the phone said them.
 */
export function phoneErrorWords(code: string, message: string, t: string | null, phone: string): ErrorWords {
  const raw = message.trim()
  const plain = (text: string): ErrorWords => ({ text, detail: text === raw ? null : `The phone said: ${raw || code}` })
  if (raw === NOT_CONNECTED) return { text: `${phone} is away. Try again once it's back`, detail: null }
  if (CUT_OFF.has(raw)) return { text: `${phone} stopped answering. Check the phone before trying again`, detail: raw }
  if (code === 'denied') {
    const access = t ? accessName(t) : null
    if (raw === ACCESS_OFF && access) return plain(`Turn on ${access} for this computer in CalmOS on the phone`)
    if (!raw || raw === 'denied' || raw === 'Android said no') return plain('Allow this for CalmOS on the phone first')
  }
  if (code === 'unsupported' && (!raw || raw === 'Not on this phone' || raw === "This phone can't do that")) {
    return plain("This phone can't do that. Updating CalmOS on the phone may help")
  }
  if (code === 'not_found' && (!raw || raw === 'Not found')) return plain("That's no longer on the phone")
  if (!raw || raw === 'Something went wrong') return plain("The phone couldn't do that. Try again")
  return { text: raw, detail: null }
}

/** Why Answer or Decline on the call card did not work, with the fix. */
export function callErrorWords(t: 'call.answer' | 'call.decline', code: string, message: string, phone: string): string {
  const verb = t === 'call.answer' ? 'answer' : 'decline'
  if (code === 'denied') return `Couldn't ${verb}. Allow calls for CalmOS on the phone.`
  if (code === 'not_found') return 'The call already stopped ringing.'
  if (code === 'unsupported' && /^Needs Android \d+$/.test(message.trim())) return `Couldn't ${verb}. This needs Android ${message.trim().split(' ').pop()} or newer on the phone.`
  return `Couldn't ${verb}. ${phoneErrorWords(code, message, t, phone).text}`
}
