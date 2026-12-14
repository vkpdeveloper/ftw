// Pairing and picking a phone: the pure parts the main process, the
// renderer and tests share.

import type { OsName } from './bridge'

/** How long "Looking for phones" may find nothing before the checklist shows. */
export const PAIR_HELP_AFTER_MS = 20_000

/** How often the pairing page asks for a fresh look (main/discovery.ts sweeps and reads the tailnet no faster). */
export const PAIRING_REFRESH_MS = 15_000

/** Whether the "Not finding your phone?" checklist is due: nothing found since [since] for long enough. */
export function pairHelpDue(since: number, now: number, found: number): boolean {
  return found === 0 && now - since >= PAIR_HELP_AFTER_MS
}

/** One line of the checklist; `localNetwork` offers the button that opens that system page. */
export interface PairCheck {
  title: string
  sub?: string
  action?: 'localNetwork'
}

/** What to check when no phone shows up. The Local Network line is for macOS only. */
export function pairChecklist(os: OsName, usbNote?: string): PairCheck[] {
  const checks: PairCheck[] = [
    { title: 'Both on the same Wi-Fi, or both on Tailscale' },
    { title: 'Pair a computer is open in CalmOS on the phone', sub: 'It stays open for two minutes' },
  ]
  if (os === 'darwin') {
    checks.push({
      title: 'CalmOS is allowed to find devices on your network',
      sub: 'System Settings > Privacy & Security > Local Network',
      action: 'localNetwork',
    })
  }
  checks.push({ title: 'Or plug the phone in with a USB cable', sub: usbNote })
  return checks
}

/** Where a paired phone stands, enough to pick one. */
export interface PhoneSeen {
  id: string
  connected: boolean
  lastSeen: number | null
}

/**
 * The phone everything acts on: the one the person chose while it is still
 * paired, else the connected one seen last, else the one seen last.
 */
export function focusedPhoneId(phones: readonly PhoneSeen[], chosen: string | undefined): string | null {
  if (chosen && phones.some((p) => p.id === chosen)) return chosen
  const connected = phones.filter((p) => p.connected)
  const pool = connected.length ? connected : phones
  return [...pool].sort((a, b) => (b.lastSeen ?? 0) - (a.lastSeen ?? 0))[0]?.id ?? null
}

/** One phone in a "Phone" menu. */
export interface PhoneChoice {
  id: string
  label: string
  checked: boolean
}

/** The "Phone" menu's rows, only when there is more than one phone to choose from. */
export function phoneChoices(phones: readonly { id: string; name: string; connected: boolean }[], focused: string | null): PhoneChoice[] {
  if (phones.length < 2) return []
  return phones.map((p) => ({ id: p.id, label: p.connected ? p.name : `${p.name}, away`, checked: p.id === focused }))
}
