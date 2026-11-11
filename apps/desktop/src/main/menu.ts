import { app, Menu, type MenuItemConstructorOptions } from 'electron'
import type { View } from '../shared/bridge'

/** The pages on Cmd 1 to 9, in dock order. */
const PAGES: { view: View; label: string }[] = [
  { view: 'home', label: 'Essentials' },
  { view: 'notifications', label: 'Notifications' },
  { view: 'messages', label: 'Messages' },
  { view: 'calls', label: 'Calls' },
  { view: 'photos', label: 'Photos' },
  { view: 'files', label: 'Files' },
  { view: 'apps', label: 'Apps' },
  { view: 'lists', label: 'Lists' },
  { view: 'chats', label: 'Chats' },
]

/**
 * CalmOS, Edit, View and Window. Reload and DevTools only in development.
 * Windows and Linux show the same items under Alt.
 */
export function setAppMenu(open: (view: View) => void) {
  const mac = process.platform === 'darwin'
  const settings: MenuItemConstructorOptions = { label: 'Settings', accelerator: 'CmdOrCtrl+,', click: () => open('settings') }
  const view: MenuItemConstructorOptions[] = [
    ...PAGES.map((page, i): MenuItemConstructorOptions => ({ label: page.label, accelerator: `CmdOrCtrl+${i + 1}`, click: () => open(page.view) })),
    { type: 'separator' },
    settings,
    ...(app.isPackaged ? [] : [{ type: 'separator' } as const, { role: 'reload' } as const, { role: 'toggleDevTools' } as const]),
  ]
  const template: MenuItemConstructorOptions[] = [
    mac
      ? {
          label: app.name,
          submenu: [{ role: 'about' }, { type: 'separator' }, { role: 'hide' }, { role: 'hideOthers' }, { role: 'unhide' }, { type: 'separator' }, { role: 'quit' }],
        }
      : { label: 'CalmOS', submenu: [{ role: 'quit' }] },
    { role: 'editMenu' },
    { label: 'View', submenu: view },
    { role: 'windowMenu' },
  ]
  Menu.setApplicationMenu(Menu.buildFromTemplate(template))
}
