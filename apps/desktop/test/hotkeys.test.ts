import { describe, expect, test } from 'bun:test'
import { findHolder, macAccelerator, parsePlistXml, parseSkhd, RESERVED, systemShortcuts, type ClashInputs } from '../src/main/hotkeys'
import {
  atDefault,
  configuredShortcut,
  defaultShortcut,
  isDefaultShortcut,
  normalizeAccelerator,
  refusal,
  sameShortcut,
  SHORTCUT_IDS,
  unsafeShortcut,
} from '../src/shared/shortcuts'

describe('comparing accelerators', () => {
  test('CommandOrControl is Command on macOS and Control elsewhere', () => {
    expect(sameShortcut('CommandOrControl+Shift+Space', 'Shift+Command+Space', 'darwin')).toBe(true)
    expect(sameShortcut('CmdOrCtrl+Shift+Space', 'Cmd+Shift+space', 'darwin')).toBe(true)
    expect(sameShortcut('CommandOrControl+Shift+Space', 'Control+Shift+Space', 'darwin')).toBe(false)
    expect(sameShortcut('CommandOrControl+Shift+Space', 'Ctrl+Shift+Space', 'win32')).toBe(true)
    expect(sameShortcut('CommandOrControl+Shift+Space', 'Ctrl+Shift+Space', 'linux')).toBe(true)
  })

  test('Option is Alt, and modifier order and case do not matter', () => {
    expect(sameShortcut('Option+Command+P', 'command+alt+p', 'darwin')).toBe(true)
    expect(normalizeAccelerator('Shift+Alt+Control+Command+P', 'darwin')).toBe('cmd+ctrl+alt+shift+p')
    expect(normalizeAccelerator('CommandOrControl+Control+Alt+P', 'darwin')).toBe('cmd+ctrl+alt+p')
    expect(normalizeAccelerator('CommandOrControl+Control+Alt+P', 'linux')).toBe('ctrl+alt+p')
  })

  test('Super is the Windows key off macOS and Command on it', () => {
    expect(normalizeAccelerator('Super+L', 'win32')).toBe('super+l')
    expect(normalizeAccelerator('Meta+L', 'linux')).toBe('super+l')
    expect(sameShortcut('Super+L', 'Command+L', 'darwin')).toBe(true)
    expect(sameShortcut('Super+L', 'Control+L', 'win32')).toBe(false)
  })

  test('key names have one spelling', () => {
    expect(sameShortcut('Ctrl+Return', 'Ctrl+Enter', 'linux')).toBe(true)
    expect(sameShortcut('Ctrl+Esc', 'Ctrl+Escape', 'linux')).toBe(true)
    expect(sameShortcut('Ctrl+Plus', 'Ctrl++', 'linux')).toBe(true)
    expect(normalizeAccelerator('Ctrl++', 'linux')).toBe('ctrl++')
  })

  test('what cannot be read is null', () => {
    expect(normalizeAccelerator('', 'darwin')).toBeNull()
    expect(normalizeAccelerator('Command+', 'darwin')).toBeNull()
    expect(normalizeAccelerator('Hyper+K', 'darwin')).toBeNull()
    expect(normalizeAccelerator('Command+Shift', 'darwin')).toBeNull()
    expect(sameShortcut('', '', 'darwin')).toBe(false)
  })

  test('no modifier, or only Shift, is unsafe; function keys may stand alone', () => {
    expect(unsafeShortcut('K', 'darwin')).toBe(true)
    expect(unsafeShortcut('Shift+K', 'darwin')).toBe(true)
    expect(unsafeShortcut('Shift+5', 'win32')).toBe(true)
    expect(unsafeShortcut('Shift+Space', 'linux')).toBe(true)
    expect(unsafeShortcut('F5', 'darwin')).toBe(false)
    expect(unsafeShortcut('Shift+F12', 'darwin')).toBe(false)
    expect(unsafeShortcut('Alt+K', 'darwin')).toBe(false)
    expect(unsafeShortcut('CommandOrControl+K', 'linux')).toBe(false)
  })
})

const ASK = 'CommandOrControl+Shift+Space'

describe('the shortcuts CalmOS offers', () => {
  test('only Ask, Show phone screen and Copy last code are on by default', () => {
    for (const os of ['darwin', 'win32', 'linux'] as const) {
      const on = SHORTCUT_IDS.filter((id) => defaultShortcut(id, os))
      expect(on).toEqual(['ask', 'showScreen', 'copyCode'])
    }
    expect(defaultShortcut('copyCode', 'darwin')).toBe('CommandOrControl+Control+Alt+C')
    expect(defaultShortcut('copyCode', 'win32')).toBe('CommandOrControl+Alt+Shift+C')
  })

  test('Copy last code on by default leaves a choice the person made alone', () => {
    expect(configuredShortcut({ shortcut: ASK, shortcuts: {} }, 'copyCode', 'darwin')).toBe('CommandOrControl+Control+Alt+C')
    expect(configuredShortcut({ shortcut: ASK, shortcuts: { copyCode: '' } }, 'copyCode', 'darwin')).toBe('')
    expect(configuredShortcut({ shortcut: ASK, shortcuts: { copyCode: 'Alt+K' } }, 'copyCode', 'darwin')).toBe('Alt+K')
  })

  test('the new actions are off until the person sets them', () => {
    for (const id of ['open', 'photo', 'pause', 'deep', 'reply', 'record'] as const) {
      expect(SHORTCUT_IDS).toContain(id)
      for (const os of ['darwin', 'win32', 'linux'] as const) expect(defaultShortcut(id, os)).toBe('')
    }
  })

  test('a shortcut is at its default until changed, however it is spelled', () => {
    expect(atDefault({ shortcut: ASK }, 'ask', 'darwin')).toBe(true)
    expect(atDefault({ shortcut: 'Shift+Command+Space' }, 'ask', 'darwin')).toBe(true)
    expect(atDefault({ shortcut: 'Alt+Space' }, 'ask', 'darwin')).toBe(false)
    expect(atDefault({ shortcut: ASK, shortcuts: {} }, 'showScreen', 'linux')).toBe(true)
    expect(atDefault({ shortcut: ASK, shortcuts: { showScreen: '' } }, 'showScreen', 'linux')).toBe(false)
    expect(atDefault({ shortcut: ASK, shortcuts: { findPhone: '' } }, 'findPhone', 'linux')).toBe(true)
    expect(atDefault({ shortcut: ASK, shortcuts: { findPhone: 'Alt+F' } }, 'findPhone', 'linux')).toBe(false)
  })

  test('a missing extra means its default, an empty one means off', () => {
    const settings = { shortcut: 'Alt+Space', shortcuts: { findPhone: 'Alt+F', dnd: '' } }
    expect(configuredShortcut(settings, 'ask', 'darwin')).toBe('Alt+Space')
    expect(configuredShortcut(settings, 'findPhone', 'darwin')).toBe('Alt+F')
    expect(configuredShortcut(settings, 'dnd', 'darwin')).toBe('')
    expect(configuredShortcut(settings, 'showScreen', 'darwin')).toBe(defaultShortcut('showScreen', 'darwin'))
    expect(configuredShortcut({ shortcut: '' }, 'copyCode', 'linux')).toBe(defaultShortcut('copyCode', 'linux'))
    expect(configuredShortcut({ shortcut: '' }, 'reply', 'linux')).toBe('')
    expect(isDefaultShortcut(settings, 'showScreen')).toBe(true)
    expect(isDefaultShortcut(settings, 'dnd')).toBe(false)
    expect(isDefaultShortcut(settings, 'ask')).toBe(false)
  })

  test('the defaults are clear of the system, the reserved list and each other', () => {
    for (const os of ['darwin', 'win32', 'linux'] as const) {
      const own = { ask: defaultShortcut('ask', os), showScreen: defaultShortcut('showScreen', os), copyCode: defaultShortcut('copyCode', os) }
      const inputs: ClashInputs = { os, own, system: systemShortcuts(null), skhd: [] }
      expect(findHolder('showScreen', defaultShortcut('showScreen', os), inputs)).toBeNull()
      expect(findHolder('ask', defaultShortcut('ask', os), inputs)).toBeNull()
      expect(findHolder('copyCode', defaultShortcut('copyCode', os), inputs)).toBeNull()
    }
  })

  test('a Copy last code default that skhd holds is found, so it stays off', () => {
    const inputs: ClashInputs = {
      os: 'darwin',
      own: { copyCode: defaultShortcut('copyCode', 'darwin') },
      system: systemShortcuts(null),
      skhd: [{ path: '~/.skhdrc', bindings: parseSkhd('ctrl + alt + cmd - c : yabai -m window --toggle float') }],
    }
    expect(findHolder('copyCode', defaultShortcut('copyCode', 'darwin'), inputs)).toEqual({ kind: 'skhd', path: '~/.skhdrc', line: 1 })
  })

  test('refusals read as plain sentences', () => {
    expect(refusal({ kind: 'system', name: 'Spotlight search' }, 'darwin')).toBe('Spotlight search already uses this')
    expect(refusal({ kind: 'calmos', id: 'ask' }, 'darwin')).toBe('Search or ask already uses this')
    expect(refusal({ kind: 'taken' }, 'win32')).toBe('Another app is already using this')
    expect(refusal({ kind: 'skhd', path: '~/.skhdrc', line: 12 }, 'darwin')).toBe('Your skhd config uses this (~/.skhdrc, line 12)')
    expect(refusal({ kind: 'skhd', path: '~/.skhdrc', line: 3, mode: 'resize' }, 'darwin')).toBe('Your skhd config uses this in its resize mode (~/.skhdrc, line 3)')
    expect(refusal({ kind: 'unsafe' }, 'darwin')).toBe('Use Command, Control or Option with it')
    for (const holder of [{ kind: 'unsafe' }, { kind: 'unreadable' }, { kind: 'taken' }] as const) {
      for (const os of ['darwin', 'win32', 'linux'] as const) expect(refusal(holder, os)).not.toContain('\u2014')
    }
  })
})

describe('macOS key codes', () => {
  test('characters, key codes and masks become accelerators', () => {
    expect(macAccelerator(32, 49, 1048576)).toBe('Command+Space')
    expect(macAccelerator(32, 49, 1572864)).toBe('Command+Alt+Space')
    expect(macAccelerator(51, 20, 1441792)).toBe('Command+Control+Shift+3')
    expect(macAccelerator(100, 2, 0x180000)).toBe('Command+Alt+D')
    expect(macAccelerator(65535, 126, 0x840000)).toBe('Control+Up')
    expect(macAccelerator(65535, 103, 0x800000)).toBe('F11')
    expect(macAccelerator(65535, 122, 0x840000)).toBe('Control+F1')
    expect(macAccelerator(96, 50, 0x100000)).toBe('Command+`')
  })

  test('an unknown key code falls back to its character, else nothing', () => {
    expect(macAccelerator(107, 9999, 0x100000)).toBe('Command+K')
    expect(macAccelerator(65535, 9999, 0x100000)).toBeNull()
    expect(macAccelerator(65535, 65535, 0)).toBeNull()
  })
})

const PLIST = `<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
	<key>AppleSymbolicHotKeys</key>
	<dict>
		<key>64</key>
		<dict>
			<key>enabled</key>
			<false/>
			<key>value</key>
			<dict>
				<key>parameters</key>
				<array>
					<integer>32</integer>
					<integer>49</integer>
					<integer>1048576</integer>
				</array>
				<key>type</key>
				<string>standard</string>
			</dict>
		</dict>
		<key>65</key>
		<dict>
			<key>enabled</key>
			<true/>
			<key>value</key>
			<dict>
				<key>parameters</key>
				<array>
					<integer>112</integer>
					<integer>35</integer>
					<integer>1835008</integer>
				</array>
				<key>type</key>
				<string>standard</string>
			</dict>
		</dict>
		<key>118</key>
		<dict>
			<key>enabled</key>
			<integer>1</integer>
			<key>value</key>
			<dict>
				<key>parameters</key>
				<array>
					<integer>65535</integer>
					<integer>18</integer>
					<integer>262144</integer>
				</array>
				<key>type</key>
				<string>standard</string>
			</dict>
		</dict>
		<key>175</key>
		<dict>
			<key>enabled</key>
			<true/>
		</dict>
		<key>999</key>
		<dict>
			<key>enabled</key>
			<true/>
			<key>value</key>
			<dict>
				<key>parameters</key>
				<array>
					<integer>65535</integer>
					<integer>35</integer>
					<integer>1179648</integer>
				</array>
				<key>type</key>
				<string>standard</string>
			</dict>
		</dict>
		<key>28</key>
		<dict><key>enabled</key><false/></dict>
	</dict>
	<key>Note</key>
	<string>a &amp; b &lt;c&gt;</string>
	<key>Empty</key>
	<dict/>
	<key>Ratio</key>
	<real>1.5</real>
</dict>
</plist>
`

describe('property lists', () => {
  test('defaults export output reads back as plain values', () => {
    const plist = parsePlistXml(PLIST) as Record<string, unknown>
    expect(plist.Note).toBe('a & b <c>')
    expect(plist.Empty).toEqual({})
    expect(plist.Ratio).toBe(1.5)
    const keys = plist.AppleSymbolicHotKeys as Record<string, { enabled: unknown; value?: { parameters: number[] } }>
    expect(keys['64'].enabled).toBe(false)
    expect(keys['65'].value?.parameters).toEqual([112, 35, 1835008])
    expect(keys['118'].enabled).toBe(1)
  })

  test('broken lists throw', () => {
    expect(() => parsePlistXml('<plist><dict><key>a</key>')).toThrow()
    expect(() => parsePlistXml('<plist><dict><integer>1</integer></dict></plist>')).toThrow()
    expect(() => parsePlistXml('<plist><array></dict></plist>')).toThrow()
  })

  test('a key named __proto__ stays a plain key', () => {
    const plist = parsePlistXml('<plist><dict><key>__proto__</key><dict><key>polluted</key><true/></dict></dict></plist>') as Record<string, unknown>
    expect(Object.hasOwn(plist, '__proto__')).toBe(true)
    expect(({} as Record<string, unknown>).polluted).toBeUndefined()
  })
})

describe('macOS system shortcuts', () => {
  const found = systemShortcuts(parsePlistXml(PLIST))
  const holder = (accelerator: string) => found.find((s) => sameShortcut(s.accelerator, accelerator, 'darwin'))?.name

  test('entries switched on count, with their own keys', () => {
    expect(holder('Command+Control+Alt+P')).toBe('Finder search window')
    expect(holder('Control+1')).toBe('Switch to Desktop 1')
  })

  test('entries switched off free their keys, defaults included', () => {
    expect(holder('Command+Space')).toBeUndefined()
    expect(holder('Command+Shift+3')).toBeUndefined()
  })

  test('defaults the list does not mention still count', () => {
    expect(holder('Command+Shift+4')).toBe('Save picture of selected area as a file')
    expect(holder('Command+Shift+5')).toBe('Screenshot and recording options')
    expect(holder('Control+Up')).toBe('Mission Control')
    expect(holder('Control+Space')).toBe('Select the previous input source')
    expect(holder('Command+`')).toBe('Move focus to the next window')
  })

  test('on without keys counts for nothing; unknown ids get a plain name', () => {
    expect(found.some((s) => s.name === 'Turn Do Not Disturb on or off')).toBe(false)
    expect(holder('Command+Shift+P')).toBe('A macOS system shortcut')
  })

  test('an unreadable list leaves the defaults', () => {
    const defaults = systemShortcuts(null)
    expect(defaults.find((s) => sameShortcut(s.accelerator, 'Command+Space', 'darwin'))?.name).toBe('Spotlight search')
    expect(systemShortcuts({ AppleSymbolicHotKeys: 'nope' }).length).toBe(defaults.length)
  })
})

const SKHDRC = `# focus window
alt - h : yabai -m window --focus west
alt - 0x2B : yabai -m window --focus recent

shift + alt - l : yabai -m window --swap east
ctrl + alt + cmd - r : launchctl kickstart -k \\
    "gui/\${UID}/homebrew.mxcl.yabai"
hyper - t : open -a Terminal
meh - x : echo meh
lcmd + rshift - return : echo enter
fn - f5 : echo fn
cmd - space -> : echo passthrough
.load "other"
.blacklist [
    "kitty"
    "terminal"
]
:: resize @ : yabai -m config active_window_border_color 0xff24ccaa
resize < escape ; default
default, resize < cmd - 9 : echo nine
ctrl - m [
    "kitty" : echo a
    *       : echo b
]
super - k : echo unknown modifier
cmd - brightness_up : echo unknown key
  # indented comment
shift - x ~
`

describe('skhd', () => {
  const bindings = parseSkhd(SKHDRC)
  const at = (accelerator: string) => bindings.find((b) => sameShortcut(b.accelerator, accelerator, 'darwin'))

  test('bindings come with their line', () => {
    expect(at('Alt+H')?.line).toBe(2)
    expect(at('Alt+,')?.line).toBe(3)
    expect(at('Shift+Alt+L')?.line).toBe(5)
    expect(at('Control+Alt+Command+R')?.line).toBe(6)
  })

  test('hyper, meh and sided modifiers', () => {
    expect(at('Command+Alt+Control+Shift+T')?.line).toBe(8)
    expect(at('Alt+Control+Shift+X')?.line).toBe(9)
    expect(at('Command+Shift+Return')?.line).toBe(10)
  })

  test('fn is left out, passthrough still counts', () => {
    expect(at('F5')?.line).toBe(11)
    expect(at('Command+Space')?.line).toBe(12)
  })

  test('a continued command, .load, .blacklist and mode lines are not bindings', () => {
    expect(bindings.some((b) => b.line === 7)).toBe(false)
    expect(bindings.some((b) => b.line >= 13 && b.line <= 18)).toBe(false)
  })

  test('modes: only-in-a-mode is named, default counts plainly', () => {
    expect(at('Escape')).toEqual({ accelerator: 'Escape', line: 19, mode: 'resize' })
    expect(at('Command+9')).toEqual({ accelerator: 'Command+9', line: 20 })
  })

  test('an app list counts once, its lines are skipped', () => {
    expect(at('Control+M')?.line).toBe(21)
    expect(bindings.some((b) => b.line === 22 || b.line === 23 || b.line === 24)).toBe(false)
  })

  test('unknown modifiers and keys are skipped', () => {
    expect(bindings.some((b) => b.line === 25 || b.line === 26)).toBe(false)
  })

  test('shift alone is still read', () => {
    expect(at('Shift+X')?.line).toBe(28)
  })
})

describe('who holds a shortcut', () => {
  const inputs = (over: Partial<ClashInputs> = {}): ClashInputs => ({
    os: 'darwin',
    own: { ask: 'CommandOrControl+Shift+Space', showScreen: 'CommandOrControl+Control+Alt+P', findPhone: '' },
    system: systemShortcuts(null),
    skhd: [{ path: '~/.config/skhd/skhdrc', bindings: parseSkhd('alt - h : x\nctrl + alt - f : y\n') }],
    ...over,
  })

  test('unsafe and unreadable first', () => {
    expect(findHolder('findPhone', 'Shift+F', inputs())).toEqual({ kind: 'unsafe' })
    expect(findHolder('findPhone', 'Nope+F', inputs())).toEqual({ kind: 'unreadable' })
  })

  test('another CalmOS action, but never itself', () => {
    expect(findHolder('findPhone', 'Shift+Command+Space', inputs())).toEqual({ kind: 'calmos', id: 'ask' })
    expect(findHolder('ask', 'CommandOrControl+Shift+Space', inputs())).toBeNull()
    expect(findHolder('dnd', 'Control+Alt+Command+P', inputs())).toEqual({ kind: 'calmos', id: 'showScreen' })
  })

  test('macOS system shortcuts and reserved ones', () => {
    expect(findHolder('findPhone', 'Command+Space', inputs())).toEqual({ kind: 'system', name: 'Spotlight search' })
    expect(findHolder('findPhone', 'CommandOrControl+Tab', inputs())).toEqual({ kind: 'system', name: 'The app switcher' })
    expect(findHolder('findPhone', 'Command+Control+Q', inputs())).toEqual({ kind: 'system', name: 'Lock screen' })
    expect(findHolder('findPhone', 'Command+Control+Space', inputs())).toEqual({ kind: 'system', name: 'Emoji and symbols' })
  })

  test('the skhd config, by path and line', () => {
    expect(findHolder('findPhone', 'Option+H', inputs())).toEqual({ kind: 'skhd', path: '~/.config/skhd/skhdrc', line: 1 })
    expect(findHolder('findPhone', 'Control+Alt+F', inputs())).toEqual({ kind: 'skhd', path: '~/.config/skhd/skhdrc', line: 2 })
  })

  test('nothing holds a free combination', () => {
    expect(findHolder('findPhone', 'Command+Control+Alt+F', inputs())).toBeNull()
  })

  test('Windows and Linux check CalmOS and their own reserved list, not macOS', () => {
    const win = inputs({ os: 'win32', own: { ask: 'CommandOrControl+Shift+Space' }, skhd: [] })
    expect(findHolder('findPhone', 'Super+L', win)).toEqual({ kind: 'system', name: 'Lock screen' })
    expect(findHolder('findPhone', 'Win+L', win)).toEqual({ kind: 'unreadable' })
    expect(findHolder('findPhone', 'Ctrl+Shift+Esc', win)).toEqual({ kind: 'system', name: 'Task Manager' })
    expect(findHolder('findPhone', 'Ctrl+Shift+Space', win)).toEqual({ kind: 'calmos', id: 'ask' })
    expect(findHolder('findPhone', 'Command+Space', win)).toBeNull()
    const linux = inputs({ os: 'linux', own: {}, skhd: [] })
    expect(findHolder('findPhone', 'CommandOrControl+Alt+T', linux)).toEqual({ kind: 'system', name: 'Open a terminal' })
    expect(findHolder('findPhone', 'Alt+F2', linux)).toEqual({ kind: 'system', name: 'Run a command' })
  })

  test('every reserved accelerator can be read on its system', () => {
    for (const os of ['darwin', 'win32', 'linux'] as const) {
      for (const s of RESERVED[os]) expect(normalizeAccelerator(s.accelerator, os)).not.toBeNull()
    }
  })
})
