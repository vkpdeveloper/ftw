// What else on this computer already holds a key combination: macOS system
// shortcuts (com.apple.symbolichotkeys), the person's skhd config and a few
// reserved ones per system. Pure: main/shortcuts.ts reads the files.

import type { OsName } from '../shared/bridge'
import { normalizeAccelerator, unsafeShortcut, type BarShortcut, type Holder, type ShortcutId, type ShortcutOwner } from '../shared/shortcuts'

/** macOS virtual key codes (kVK_*, US layout) as Electron key names. */
export const MAC_KEYCODES: Record<number, string> = {
  0: 'A', 1: 'S', 2: 'D', 3: 'F', 4: 'H', 5: 'G', 6: 'Z', 7: 'X', 8: 'C', 9: 'V',
  11: 'B', 12: 'Q', 13: 'W', 14: 'E', 15: 'R', 16: 'Y', 17: 'T',
  18: '1', 19: '2', 20: '3', 21: '4', 22: '6', 23: '5', 24: '=', 25: '9', 26: '7', 27: '-', 28: '8', 29: '0',
  30: ']', 31: 'O', 32: 'U', 33: '[', 34: 'I', 35: 'P', 36: 'Return', 37: 'L', 38: 'J', 39: "'", 40: 'K',
  41: ';', 42: '\\', 43: ',', 44: '/', 45: 'N', 46: 'M', 47: '.', 48: 'Tab', 49: 'Space', 50: '`',
  51: 'Backspace', 53: 'Escape',
  64: 'F17', 65: 'numdec', 67: 'nummult', 69: 'numadd', 72: 'VolumeUp', 73: 'VolumeDown', 74: 'VolumeMute',
  75: 'numdiv', 76: 'Enter', 78: 'numsub', 79: 'F18', 80: 'F19',
  82: 'num0', 83: 'num1', 84: 'num2', 85: 'num3', 86: 'num4', 87: 'num5', 88: 'num6', 89: 'num7', 90: 'F20', 91: 'num8', 92: 'num9',
  96: 'F5', 97: 'F6', 98: 'F7', 99: 'F3', 100: 'F8', 101: 'F9', 103: 'F11', 105: 'F13', 106: 'F16', 107: 'F14',
  109: 'F10', 111: 'F12', 113: 'F15', 114: 'Insert', 115: 'Home', 116: 'PageUp', 117: 'Delete', 118: 'F4',
  119: 'End', 120: 'F2', 121: 'PageDown', 122: 'F1', 123: 'Left', 124: 'Right', 125: 'Down', 126: 'Up',
}

const SHIFT = 0x20000
const CONTROL = 0x40000
const OPTION = 0x80000
const COMMAND = 0x100000

/**
 * A symbolic hotkey's (character, key code, modifier mask) as an Electron
 * accelerator. The function key flag (0x800000) is ignored. Null when the
 * key can't be named.
 */
export function macAccelerator(ascii: number, keycode: number, mask: number): string | null {
  let key: string | undefined = MAC_KEYCODES[keycode]
  if (!key && ascii > 32 && ascii < 127) key = String.fromCharCode(ascii).toUpperCase()
  if (!key) return null
  const mods: string[] = []
  if (mask & COMMAND) mods.push('Command')
  if (mask & CONTROL) mods.push('Control')
  if (mask & OPTION) mods.push('Alt')
  if (mask & SHIFT) mods.push('Shift')
  return [...mods, key].join('+')
}

// ---- property lists -----------------------------------------------------

const ENTITIES: Record<string, string> = { lt: '<', gt: '>', amp: '&', quot: '"', apos: "'" }
const decodeText = (text: string) =>
  text.replace(/&(#x[0-9a-f]+|#\d+|\w+);/gi, (whole, name: string) => {
    if (name[0] === '#') return String.fromCodePoint(name[1] === 'x' || name[1] === 'X' ? parseInt(name.slice(2), 16) : parseInt(name.slice(1), 10))
    return ENTITIES[name] ?? whole
  })

/**
 * Reads an XML property list, as `defaults export` writes it: dicts, arrays,
 * strings, numbers and booleans. Data and dates come back as their text.
 * Throws on anything it can't follow.
 */
export function parsePlistXml(xml: string): unknown {
  const body = xml.replace(/<\?[\s\S]*?\?>/g, '').replace(/<!--[\s\S]*?-->/g, '').replace(/<!DOCTYPE[\s\S]*?>/gi, '')
  const tokens = body.matchAll(/<(\/?)([A-Za-z]+)[^>]*?(\/?)>|([^<]+)/g)
  type Frame = { kind: 'dict'; value: Record<string, unknown>; key: string | null } | { kind: 'array'; value: unknown[] } | { kind: 'text'; tag: string; text: string }
  const stack: Frame[] = []
  let root: unknown = undefined
  const put = (value: unknown) => {
    const top = stack[stack.length - 1]
    if (!top) {
      root = value
      return
    }
    if (top.kind === 'array') top.value.push(value)
    else if (top.kind === 'dict') {
      if (top.key === null) throw new Error('A value without a key')
      Object.defineProperty(top.value, top.key, { value, enumerable: true, writable: true, configurable: true })
      top.key = null
    } else throw new Error('A value inside text')
  }
  const scalar = (tag: string, text: string): unknown => {
    switch (tag) {
      case 'integer':
      case 'real':
        return Number(text.trim())
      case 'true':
        return true
      case 'false':
        return false
      default:
        return decodeText(text)
    }
  }
  for (const [, close, tag, selfClose, text] of tokens) {
    const top = stack[stack.length - 1]
    if (text !== undefined) {
      if (top?.kind === 'text') top.text += text
      else if (text.trim()) throw new Error('Stray text')
      continue
    }
    if (tag === 'plist') continue
    if (close) {
      if (!top) throw new Error(`Unexpected </${tag}>`)
      stack.pop()
      if (top.kind === 'text') {
        if (top.tag !== tag) throw new Error(`Unexpected </${tag}>`)
        if (tag === 'key') {
          const dict = stack[stack.length - 1]
          if (dict?.kind !== 'dict') throw new Error('A key outside a dict')
          dict.key = decodeText(top.text)
        } else put(scalar(tag, top.text))
      } else {
        if (top.kind !== tag) throw new Error(`Unexpected </${tag}>`)
        put(top.value)
      }
      continue
    }
    if (selfClose) {
      if (tag === 'dict') put({})
      else if (tag === 'array') put([])
      else if (tag === 'key') throw new Error('An empty key')
      else put(scalar(tag, ''))
      continue
    }
    if (top?.kind === 'text') throw new Error(`<${tag}> inside <${top.tag}>`)
    if (tag === 'dict') stack.push({ kind: 'dict', value: {}, key: null })
    else if (tag === 'array') stack.push({ kind: 'array', value: [] })
    else stack.push({ kind: 'text', tag, text: '' })
  }
  if (stack.length) throw new Error('The list ends early')
  return root
}

// ---- macOS system shortcuts --------------------------------------------

/** What macOS calls each symbolic hotkey, as far as known. */
export const SYSTEM_NAMES: Record<number, string> = {
  7: 'Move focus to the menu bar',
  8: 'Move focus to the Dock',
  9: 'Move focus to the active or next window',
  10: 'Move focus to the window toolbar',
  11: 'Move focus to the floating window',
  12: 'Turn keyboard access on or off',
  13: 'Change the way Tab moves focus',
  15: 'Turn zoom on or off',
  17: 'Zoom in',
  19: 'Zoom out',
  21: 'Invert colors',
  23: 'Turn image smoothing on or off',
  25: 'Increase contrast',
  26: 'Decrease contrast',
  27: 'Move focus to the next window',
  28: 'Save picture of screen as a file',
  29: 'Copy picture of screen to the clipboard',
  30: 'Save picture of selected area as a file',
  31: 'Copy picture of selected area to the clipboard',
  32: 'Mission Control',
  33: 'Application windows',
  34: 'Mission Control',
  35: 'Application windows',
  36: 'Show Desktop',
  37: 'Show Desktop',
  52: 'Turn Dock hiding on or off',
  57: 'Move focus to status menus',
  59: 'Turn VoiceOver on or off',
  60: 'Select the previous input source',
  61: 'Select next source in Input menu',
  64: 'Spotlight search',
  65: 'Finder search window',
  79: 'Move left a space',
  80: 'Move left a space',
  81: 'Move right a space',
  82: 'Move right a space',
  98: 'Show Help menu',
  160: 'Show Launchpad',
  162: 'Show Accessibility controls',
  163: 'Show Notification Center',
  175: 'Turn Do Not Disturb on or off',
  184: 'Screenshot and recording options',
  222: 'Turn Stage Manager on or off',
}
for (let n = 1; n <= 16; n++) SYSTEM_NAMES[117 + n] = `Switch to Desktop ${n}`

/**
 * Shortcuts macOS has switched on out of the box, as (character, key code,
 * mask). They count while the person's list doesn't mention them; once it
 * does, its entry decides.
 */
export const SYSTEM_DEFAULTS: Record<number, [number, number, number]> = {
  7: [65535, 120, 0x840000],
  8: [65535, 99, 0x840000],
  9: [65535, 118, 0x840000],
  10: [65535, 96, 0x840000],
  11: [65535, 97, 0x840000],
  12: [65535, 122, 0x840000],
  13: [65535, 98, 0x840000],
  27: [96, 50, COMMAND],
  28: [51, 20, COMMAND | SHIFT],
  29: [51, 20, COMMAND | SHIFT | CONTROL],
  30: [52, 21, COMMAND | SHIFT],
  31: [52, 21, COMMAND | SHIFT | CONTROL],
  32: [65535, 126, 0x840000],
  33: [65535, 125, 0x840000],
  36: [65535, 103, 0x800000],
  52: [100, 2, COMMAND | OPTION],
  57: [65535, 100, 0x840000],
  59: [65535, 96, 0x900000],
  60: [32, 49, CONTROL],
  61: [32, 49, CONTROL | OPTION],
  64: [32, 49, COMMAND],
  65: [32, 49, COMMAND | OPTION],
  79: [65535, 123, 0x840000],
  81: [65535, 124, 0x840000],
  98: [47, 44, COMMAND | SHIFT],
  162: [65535, 96, 0x980000],
  184: [53, 23, COMMAND | SHIFT],
}

export interface SystemShortcut {
  accelerator: string
  name: string
}

const isOn = (value: unknown) => value === true || value === 1

/**
 * The system shortcuts switched on, from the parsed com.apple.symbolichotkeys
 * list (null when it couldn't be read: the defaults then).
 */
export function systemShortcuts(plist: unknown): SystemShortcut[] {
  const raw = (plist as { AppleSymbolicHotKeys?: unknown } | null)?.AppleSymbolicHotKeys
  const entries = raw && typeof raw === 'object' && !Array.isArray(raw) ? (raw as Record<string, unknown>) : {}
  const ids = new Set([...Object.keys(entries), ...Object.keys(SYSTEM_DEFAULTS)])
  const found: SystemShortcut[] = []
  for (const id of ids) {
    const n = Number(id)
    if (!Number.isInteger(n)) continue
    const entry = Object.hasOwn(entries, id) ? (entries[id] as { enabled?: unknown; value?: { parameters?: unknown; type?: unknown } } | null) : undefined
    let params: unknown = SYSTEM_DEFAULTS[n]
    if (entry !== undefined) {
      if (!entry || !isOn(entry.enabled)) continue
      if (entry.value?.type !== undefined && entry.value.type !== 'standard') continue
      if (entry.value?.parameters !== undefined) params = entry.value.parameters
    }
    if (!Array.isArray(params) || params.length < 3 || !params.every((p) => typeof p === 'number')) continue
    const [ascii, keycode, mask] = params as number[]
    const accelerator = macAccelerator(ascii, keycode, mask)
    if (accelerator) found.push({ accelerator, name: SYSTEM_NAMES[n] ?? 'A macOS system shortcut' })
  }
  return found
}

// ---- skhd -----------------------------------------------------------------

export interface SkhdBinding {
  accelerator: string
  line: number
  /** Set when it works only in a mode other than the default one. */
  mode?: string
}

const SKHD_MODS: Record<string, string[]> = {
  cmd: ['Command'], lcmd: ['Command'], rcmd: ['Command'],
  alt: ['Alt'], lalt: ['Alt'], ralt: ['Alt'],
  ctrl: ['Control'], lctrl: ['Control'], rctrl: ['Control'],
  shift: ['Shift'], lshift: ['Shift'], rshift: ['Shift'],
  hyper: ['Command', 'Alt', 'Control', 'Shift'],
  meh: ['Alt', 'Control', 'Shift'],
  fn: [],
}

const SKHD_KEYS: Record<string, string> = {
  return: 'Return', tab: 'Tab', space: 'Space', backspace: 'Backspace', escape: 'Escape', delete: 'Delete',
  home: 'Home', end: 'End', pageup: 'PageUp', pagedown: 'PageDown', insert: 'Insert',
  left: 'Left', right: 'Right', up: 'Up', down: 'Down',
  sound_up: 'VolumeUp', sound_down: 'VolumeDown', mute: 'VolumeMute',
}

function skhdKey(token: string): string | null {
  const lower = token.toLowerCase()
  if (/^0x[0-9a-f]+$/.test(lower)) return MAC_KEYCODES[parseInt(lower, 16)] ?? null
  if (/^[a-z0-9]$/.test(lower)) return lower.toUpperCase()
  if (/^f([1-9]|1\d|20)$/.test(lower)) return lower.toUpperCase()
  return SKHD_KEYS[lower] ?? null
}

/** `[mode, ... <] [mods -] key` up to what follows it: `:`, `[`, `;`, `~`, `->` or the end. */
const BINDING = /^(?:([A-Za-z_][\w]*(?:\s*,\s*[A-Za-z_][\w]*)*)\s*<\s*)?(?:([a-z]+(?:\s*\+\s*[a-z]+)*)\s*-\s*)?(0x[0-9a-fA-F]+|[A-Za-z0-9_]+)\s*(->\s*)?(:|\[|;|~|$)/i

/**
 * The key bindings in an skhd config, best effort: comments, `.load`,
 * `.blacklist` and `::mode` lines, a command's continued lines and the inside
 * of an app list are skipped.
 */
export function parseSkhd(text: string): SkhdBinding[] {
  const found: SkhdBinding[] = []
  const lines = text.split(/\r?\n/)
  let continued = false
  let inList = false
  for (let i = 0; i < lines.length; i++) {
    const line = lines[i].trim()
    if (continued) {
      continued = line.endsWith('\\')
      continue
    }
    if (inList) {
      if (line.startsWith(']') || /\]\s*$/.test(line)) inList = false
      continue
    }
    if (!line || line.startsWith('#')) continue
    continued = line.endsWith('\\')
    if (line.startsWith('.') || line.startsWith('::')) {
      if (line.startsWith('.blacklist') && line.includes('[') && !line.includes(']')) inList = true
      continue
    }
    const match = BINDING.exec(line)
    if (!match) continue
    const [whole, modes, mods, key, , after] = match
    if (after === '[' && !line.slice(whole.length).includes(']')) inList = true
    const name = skhdKey(key)
    if (!name) continue
    const parts: string[] = []
    let known = true
    for (const mod of mods ? mods.split('+').map((m) => m.trim().toLowerCase()) : []) {
      const add = SKHD_MODS[mod]
      if (!add) known = false
      else for (const m of add) if (!parts.includes(m)) parts.push(m)
    }
    if (!known) continue
    const modeList = modes ? modes.split(',').map((m) => m.trim()) : []
    const mode = modeList.length && !modeList.includes('default') ? modeList.join(', ') : undefined
    found.push({ accelerator: [...parts, name].join('+'), line: i + 1, ...(mode ? { mode } : {}) })
  }
  return found
}

// ---- reserved ones --------------------------------------------------------

/** Shortcuts each system keeps for itself that no list on disk names. Small on purpose. */
export const RESERVED: Record<OsName, SystemShortcut[]> = {
  darwin: [
    { accelerator: 'Command+Tab', name: 'The app switcher' },
    { accelerator: 'Command+Shift+Tab', name: 'The app switcher' },
    { accelerator: 'Command+Q', name: 'Quit in every app' },
    { accelerator: 'Command+H', name: 'Hide in every app' },
    { accelerator: 'Command+M', name: 'Minimize in every app' },
    { accelerator: 'Command+W', name: 'Close window in every app' },
    { accelerator: 'Command+Alt+Escape', name: 'Force quit' },
    { accelerator: 'Command+Control+Q', name: 'Lock screen' },
    { accelerator: 'Command+Shift+Q', name: 'Log out' },
    { accelerator: 'Command+Control+Space', name: 'Emoji and symbols' },
  ],
  win32: [
    { accelerator: 'Super+L', name: 'Lock screen' },
    { accelerator: 'Super+D', name: 'Show desktop' },
    { accelerator: 'Super+E', name: 'File Explorer' },
    { accelerator: 'Super+R', name: 'The Run box' },
    { accelerator: 'Super+Tab', name: 'Task view' },
    { accelerator: 'Alt+Tab', name: 'The app switcher' },
    { accelerator: 'Control+Alt+Delete', name: 'The security screen' },
    { accelerator: 'Super+Shift+S', name: 'Screen snip' },
    { accelerator: 'Alt+F4', name: 'Close window in every app' },
    { accelerator: 'Control+Shift+Escape', name: 'Task Manager' },
    { accelerator: 'Super+V', name: 'Clipboard history' },
    { accelerator: 'Super+.', name: 'The emoji panel' },
  ],
  linux: [
    { accelerator: 'Alt+Tab', name: 'The app switcher' },
    { accelerator: 'Control+Alt+T', name: 'Open a terminal' },
    { accelerator: 'Control+Alt+Delete', name: 'Log out' },
    { accelerator: 'Alt+F2', name: 'Run a command' },
    { accelerator: 'Alt+F4', name: 'Close window in every app' },
    { accelerator: 'Super+L', name: 'Lock screen' },
  ],
}

// ---- who holds it ---------------------------------------------------------

export interface ClashInputs {
  os: OsName
  /** Every CalmOS shortcut as set now; '' for off. */
  own: Partial<Record<ShortcutId, string>>
  /** Keys given to rows from the bar. */
  bar?: readonly BarShortcut[]
  /** macOS system shortcuts switched on. */
  system: SystemShortcut[]
  /** Bindings from each skhd config, with the path to show. */
  skhd: { path: string; bindings: SkhdBinding[] }[]
}

/**
 * Who already holds [accelerator], so [owner] can't take it: an unsafe combo,
 * another CalmOS action, a row's key from the bar, a system shortcut, a reserved one or the skhd
 * config. Null when none does; the register test comes after.
 */
export function findHolder(owner: ShortcutOwner, accelerator: string, inputs: ClashInputs): Holder | null {
  const { os } = inputs
  const wanted = normalizeAccelerator(accelerator, os)
  if (!wanted) return { kind: 'unreadable' }
  if (unsafeShortcut(accelerator, os)) return { kind: 'unsafe' }
  const same = (other: string) => !!other && normalizeAccelerator(other, os) === wanted
  for (const [other, value] of Object.entries(inputs.own) as [ShortcutId, string | undefined][]) {
    if (other !== owner && value && same(value)) return { kind: 'calmos', id: other }
  }
  const row = typeof owner === 'object' ? owner.bar : null
  const pinned = inputs.bar?.find((b) => b.id !== row && same(b.accelerator))
  if (pinned) return { kind: 'bar', title: pinned.title }
  const system = [...(os === 'darwin' ? inputs.system : []), ...RESERVED[os]].find((s) => same(s.accelerator))
  if (system) return { kind: 'system', name: system.name }
  for (const file of inputs.skhd) {
    const binding = file.bindings.find((b) => same(b.accelerator))
    if (binding) return { kind: 'skhd', path: file.path, line: binding.line, ...(binding.mode ? { mode: binding.mode } : {}) }
  }
  return null
}
