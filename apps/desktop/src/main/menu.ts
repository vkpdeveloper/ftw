import { app, Menu, type MenuItemConstructorOptions } from 'electron'
import { menuPages, SETTINGS_ACCELERATOR } from '../shared/appmenu'
import type { View } from '../shared/bridge'
import type { ShortcutId } from '../shared/shortcuts'
import { DEEP_LENGTHS, type DeepLength } from './traymenu'

/** What the app menu does; index.ts runs each. */
export interface AppMenuActions {
  open(view: View): void
  update(): void
  screen(): void
  findPhone(): void
  sendClipboard(): void
  photo(): void
  deepStart(minutes: DeepLength): void
  deepEnd(): void
  website(): void
  whatsNew(): void
  copyDiagnostics(): void
}

export interface AppMenuState {
  /** Pages the phone's build can't fill; they leave the View menu with their shortcuts. */
  hidden: readonly View[]
  update: { label: string; enabled: boolean }
  /** Show phone screen, Hide or Bring to front, as the tray says it. */
  screen: { label: string; enabled: boolean }
  /** The phone in use is here. */
  connected: boolean
  camera: boolean
  deep: boolean
  deepActive: boolean
  /** The global shortcuts registered now, shown beside their items. */
  shortcuts: Partial<Record<ShortcutId, string>>
}

/** A key the menu shows but leaves to the global shortcut. */
const shown = (accelerator: string | undefined): Pick<MenuItemConstructorOptions, 'accelerator' | 'registerAccelerator'> =>
  accelerator ? { accelerator, registerAccelerator: false } : {}

/**
 * CalmOS, Edit, View, Phone, Window and Help. The View menu lists the pages
 * in dock order on Cmd 1 to 9 and Assistant on Cmd 0; Settings is in the
 * CalmOS menu on Cmd comma. Reload and DevTools only in development. Windows
 * and Linux show the same menus under Alt.
 */
export function setAppMenu(run: AppMenuActions, state: AppMenuState) {
  const mac = process.platform === 'darwin'
  const settings: MenuItemConstructorOptions = { label: 'Settings…', accelerator: SETTINGS_ACCELERATOR, click: () => run.open('settings') }
  const update: MenuItemConstructorOptions = { label: state.update.label, enabled: state.update.enabled, click: () => run.update() }
  const calmos: MenuItemConstructorOptions[] = mac
    ? [{ role: 'about' }, update, { type: 'separator' }, settings, { type: 'separator' }, { role: 'hide' }, { role: 'hideOthers' }, { role: 'unhide' }, { type: 'separator' }, { role: 'quit' }]
    : [{ role: 'about' }, update, { type: 'separator' }, settings, { type: 'separator' }, { role: 'quit' }]
  const view: MenuItemConstructorOptions[] = [
    ...menuPages(state.hidden).map((page): MenuItemConstructorOptions => ({ label: page.label, accelerator: `CmdOrCtrl+${page.key}`, click: () => run.open(page.view) })),
    ...(app.isPackaged ? [] : [{ type: 'separator' } as const, { role: 'reload' } as const, { role: 'toggleDevTools' } as const]),
  ]
  const here = state.connected
  const phone: MenuItemConstructorOptions[] = [
    { label: state.screen.label, enabled: state.screen.enabled, click: () => run.screen(), ...shown(state.shortcuts.showScreen) },
    { label: 'Find my phone', enabled: here, click: () => run.findPhone(), ...shown(state.shortcuts.findPhone) },
    { label: 'Send clipboard', enabled: here, click: () => run.sendClipboard(), ...shown(state.shortcuts.sendClipboard) },
    ...(state.camera ? [{ label: 'Take a photo', enabled: here, click: () => run.photo(), ...shown(state.shortcuts.photo) }] : []),
    ...(state.deep
      ? [
          state.deepActive
            ? { label: 'End deep mode', enabled: here, click: () => run.deepEnd() }
            : {
                label: 'Start deep mode',
                enabled: here,
                submenu: DEEP_LENGTHS.map((minutes, i) => ({ label: `${minutes} min`, click: () => run.deepStart(minutes), ...(i === 0 ? shown(state.shortcuts.deep) : {}) })),
              },
        ]
      : []),
  ]
  const help: MenuItemConstructorOptions[] = [
    { label: 'CalmOS website', click: () => run.website() },
    { label: "What's new", click: () => run.whatsNew() },
    { type: 'separator' },
    { label: 'Copy diagnostics', click: () => run.copyDiagnostics() },
  ]
  const template: MenuItemConstructorOptions[] = [
    { label: mac ? app.name : 'CalmOS', submenu: calmos },
    { role: 'editMenu' },
    { label: 'View', submenu: view },
    { label: 'Phone', submenu: phone },
    { role: 'windowMenu' },
    { label: 'Help', role: 'help', submenu: help },
  ]
  Menu.setApplicationMenu(Menu.buildFromTemplate(template))
}
