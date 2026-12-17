import { describe, expect, test } from 'bun:test'
import { diagnosticsText, inAppShortcuts, MENU_PAGES, menuPages, pageAccelerator } from '../src/shared/appmenu'
import { hiddenViews } from '../src/shared/buildshares'

describe('the View menu', () => {
  test('the nine pages are on 1 to 9 in dock order, Assistant on 0', () => {
    expect(MENU_PAGES.map((p) => `${p.key} ${p.label}`)).toEqual([
      '1 Home',
      '2 Notifications',
      '3 Messages',
      '4 Calls',
      '5 Photos',
      '6 Phone files',
      '7 Apps',
      '8 Lists',
      '9 Screen time',
      '0 Assistant',
    ])
  })

  test('pages a Play build phone cannot fill leave, the rest keep their keys', () => {
    const hidden = hiddenViews(['texts', 'phonefiles'])
    const pages = menuPages(hidden)
    expect(pages.map((p) => p.view)).not.toContain('messages')
    expect(pages.map((p) => p.view)).not.toContain('files')
    expect(pages.find((p) => p.view === 'calls')?.key).toBe('4')
    expect(pages.find((p) => p.view === 'time')?.key).toBe('9')
    expect(menuPages().length).toBe(10)
  })

  test('every page and Settings has a shortcut', () => {
    expect(pageAccelerator('messages')).toBe('CmdOrCtrl+3')
    expect(pageAccelerator('time')).toBe('CmdOrCtrl+9')
    expect(pageAccelerator('chats')).toBe('CmdOrCtrl+0')
    expect(pageAccelerator('settings')).toBe('CmdOrCtrl+,')
  })
})

describe('the In CalmOS list', () => {
  test('follows the menu, leaving out hidden pages', () => {
    const { main, phoneScreen } = inAppShortcuts(['messages'])
    expect(main.map((s) => s.label)).not.toContain('Messages')
    expect(main.find((s) => s.label === 'Assistant')?.accelerator).toBe('CmdOrCtrl+0')
    expect(main.find((s) => s.label === 'Settings')?.accelerator).toBe('CmdOrCtrl+,')
    expect(phoneScreen.find((s) => s.label === 'Save screenshot')?.accelerator).toBe('CmdOrCtrl+S')
  })
})

describe('Copy diagnostics', () => {
  test('lists versions and states in plain lines', () => {
    const text = diagnosticsText({
      version: '1.2.3',
      os: 'darwin',
      osVersion: '15.1',
      arch: 'arm64',
      look: 'liquid',
      phones: [
        { name: 'Nord 6', connected: true, path: 'lan', unshared: [] },
        { name: 'Work phone', connected: false, path: null, unshared: ['texts', 'calllog'] },
      ],
      focused: 'Nord 6',
      features: ['device', 'screen'],
      keychain: 'Phone has no unlock key for this Mac',
      update: 'Check for updates',
      shortcuts: [
        { label: 'Ask your phone', accelerator: 'CommandOrControl+Shift+Space', on: true },
        { label: 'Copy last code', accelerator: 'CommandOrControl+Control+Alt+C', on: false, note: "Couldn't set it." },
        { label: 'Find my phone', accelerator: '', on: false },
      ],
    })
    expect(text).toContain('Login keychain: Phone has no unlock key for this Mac')
    expect(text).toContain('CalmOS 1.2.3\n')
    expect(text).toContain('System: darwin 15.1 (arm64)')
    expect(text).toContain('  Nord 6 (in use): connected over lan')
    expect(text).toContain("  Work phone: away, can't share texts, calllog")
    expect(text).toContain('  Ask your phone: CommandOrControl+Shift+Space\n')
    expect(text).toContain("  Copy last code: CommandOrControl+Control+Alt+C (not working) (Couldn't set it.)")
    expect(text).toContain('  Find my phone: off')
  })
})
