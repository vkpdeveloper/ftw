// Opening Settings at one section, from a note elsewhere ("Change in Settings").

import type { View } from '../../shared/bridge'
import type { SettingsSectionId } from '../../shared/settingstree'

let pending: SettingsSectionId | null = null

/** Opens Settings scrolled to [section]. */
export function openSettingsAt(navigate: (view: View) => void, section: SettingsSectionId) {
  pending = section
  navigate('settings')
}

/** The section Settings should scroll to as it opens, once. */
export function takeSettingsSection(): SettingsSectionId | null {
  const section = pending
  pending = null
  return section
}
