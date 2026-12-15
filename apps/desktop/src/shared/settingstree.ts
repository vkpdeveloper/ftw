/**
 * The sections of Settings, in order, with the words each one holds, so the
 * section list can jump to one and the search field can narrow the page to
 * the sections that hold what was typed.
 */
export type SettingsSectionId =
  | 'phones'
  | 'notifications'
  | 'history'
  | 'phoneScreen'
  | 'shortcuts'
  | 'deep'
  | 'remote'
  | 'mic'
  | 'headset'
  | 'agents'
  | 'computer'
  | 'calls'
  | 'privacy'
  | 'about'

export interface SettingsSection {
  id: SettingsSectionId
  label: string
  /** Row titles and the other words people may look for it by. */
  terms: readonly string[]
}

export const SETTINGS_TREE: readonly SettingsSection[] = [
  { id: 'phones', label: 'Phones', terms: ['Add a phone', 'Pair', 'Unpair', 'USB cable', 'Wi-Fi', 'Tailscale', 'Relay', 'Sign in with Google', 'Connected', 'Away'] },
  {
    id: 'notifications',
    label: 'Notifications',
    terms: [
      'Show banners',
      'Keep on screen',
      'Show in',
      'Corner',
      'Show banners on',
      'Display with the pointer',
      'Main display',
      'Screen',
      'Monitor',
      'Pictures from notifications',
      'Low battery',
      'Fully charged',
      'Muted apps',
      'Unmute',
      'Send a test notification',
      'Alerts',
    ],
  },
  { id: 'history', label: 'Notification history', terms: ['Save notification history', 'Keep for', '30 days', '90 days', '1 year', 'Forever', 'Clear history', 'Delete'] },
  {
    id: 'phoneScreen',
    label: 'Phone screen',
    terms: ['Default size', 'Small', 'Medium', 'Large', 'Always on top', 'Show on all desktops', 'Show frame', 'Keep phone awake while controlling', 'Play phone audio here', 'Mute phone', 'Sound', 'Mirror'],
  },
  { id: 'shortcuts', label: 'Keyboard shortcuts', terms: ['Everywhere', 'In CalmOS', 'Keys', 'Hotkeys', 'Reset', 'Search or ask', 'From the bar', 'Shortcut permission'] },
  { id: 'deep', label: 'Deep mode on this computer', terms: ['Apps to close', 'Sites to block', 'Site blocker', 'Extension', 'Chrome', 'Focus', 'Copy key'] },
  { id: 'remote', label: 'Phone as a remote', terms: ['Let phone control this computer', 'Lock when my phone walks away', 'After', 'Distance', 'Nearby', 'Bluetooth', 'Music', 'Volume', 'Slides'] },
  { id: 'mic', label: 'Phone as a mic', terms: ['Microphone', 'Input device', 'CalmOS Phone Mic', 'Driver', 'Install', 'Hold to talk', 'Meetings', 'Zoom', 'Voice'] },
  { id: 'headset', label: 'Phone as a headset', terms: ['Play sound on the phone', 'Earbuds', 'Speakers', 'Output', 'CalmOS Phone', 'Music', 'Pause for calls', 'Start when the phone connects'] },
  { id: 'agents', label: 'AI agents', terms: ['Let AI agents use your phone', 'Connect an agent', 'Install', 'Remove', 'Agent', 'MCP', 'Token', 'Key', 'Prompt', 'Claude Code', 'Codex', 'OpenCode', 'Antigravity', 'Grok Build', 'Cursor', 'GitHub Copilot', 'Devin Desktop', 'Windsurf', 'Zed', 'Cline', 'Goose', 'Amp', 'Kiro', 'Factory Droid', 'Pi', 'Crush', 'Automation'] },
  {
    id: 'computer',
    label: 'This computer',
    terms: [
      'Open at login',
      'Start',
      'Share clipboard',
      'Copy',
      'Paste',
      'Send to phone',
      'Finder',
      'Right-click',
      'Save to',
      'Folder',
      'Downloads',
      'Screenshots',
      'Recordings',
      'Photos',
      'Scans',
      'Received files',
      'Look',
      'Glass',
      'Solid',
      'Dock',
      'Menu bar icon',
      'Screen time',
    ],
  },
  { id: 'calls', label: 'Calls', terms: ['Call audio', 'Hands-free', 'Bluetooth', 'Headset', 'PipeWire'] },
  { id: 'privacy', label: 'Privacy and storage', terms: ['Share anonymous usage', 'Analytics', 'Cache', 'Clear', 'Disk', 'Storage', 'Search or ask history', 'Search contacts from the bar', 'Contacts'] },
  { id: 'about', label: 'About', terms: ['Version', 'Check for updates', 'Up to date', 'Restart to update', "What's new", 'Computer ID', 'This computer', 'Advanced', 'Copy diagnostics'] },
]

/** Lower case, without accents, curly quotes made straight, so "Whats" finds "What's" and "wifi" finds "Wi-Fi". */
export function foldWords(text: string): string {
  return text
    .normalize('NFKD')
    .replace(/[\u0300-\u036f]/g, '')
    .replace(/[\u2018\u2019']/g, '')
    .replace(/[-\u2010\u2011]/g, '')
    .toLowerCase()
}

/**
 * The sections to show for [query], in order: all of them for an empty
 * query, else those whose name or words hold every word typed. [hidden]
 * leaves out sections that can't work here, such as Calls off Linux.
 */
export function matchSections(query: string, hidden: ReadonlySet<SettingsSectionId> = new Set(), tree: readonly SettingsSection[] = SETTINGS_TREE): SettingsSectionId[] {
  const shown = tree.filter((section) => !hidden.has(section.id))
  const words = foldWords(query).split(/\s+/).filter(Boolean)
  if (!words.length) return shown.map((section) => section.id)
  return shown
    .filter((section) => {
      const haystack = foldWords([section.label, ...section.terms].join(' \u0000 '))
      return words.every((word) => haystack.includes(word))
    })
    .map((section) => section.id)
}

/** The section's name, for the section list. */
export function sectionLabel(id: SettingsSectionId, tree: readonly SettingsSection[] = SETTINGS_TREE): string {
  return tree.find((section) => section.id === id)?.label ?? id
}
