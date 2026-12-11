import type { DeviceStatus, Notif } from '../shared/protocol'

type Dnd = Pick<DeviceStatus, 'dnd' | 'dndSync' | 'dndShow'>

/**
 * The phone's Do not disturb has put this computer on Do not disturb too:
 * Sync Do not disturb is on, as it always was for older phones. Nothing from
 * the phone gets a banner then; the Notifications page still lists it all.
 */
export function quietWithPhone(device: Dnd | null | undefined): boolean {
  return !!device?.dnd && device.dndSync !== false
}

/**
 * Whether the phone's Do not disturb keeps [notif]'s banner back. With sync
 * off, Show during Do not disturb lets every one through; without it, what
 * the phone's Do not disturb silenced stays quiet here too, and only what it
 * let through gets a banner.
 */
export function heldByPhoneDnd(device: Dnd | null | undefined, notif: Pick<Notif, 'dndSilenced'>): boolean {
  if (!device?.dnd) return false
  if (quietWithPhone(device)) return true
  if (device.dndShow) return false
  return notif.dndSilenced !== false
}
