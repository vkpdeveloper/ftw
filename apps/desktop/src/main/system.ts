import { app, globalShortcut } from 'electron'
import { execFile } from 'node:child_process'
import { mkdirSync, rmSync, writeFileSync } from 'node:fs'
import { homedir } from 'node:os'
import { join } from 'node:path'

export const isWayland = () => process.platform === 'linux' && process.env.XDG_SESSION_TYPE === 'wayland'

/** Must run before app ready: lets global shortcuts go through the desktop portal on Wayland. */
export function enableWaylandShortcuts() {
  if (isWayland()) app.commandLine.appendSwitch('enable-features', 'GlobalShortcutsPortal')
}

const autostartFile = () =>
  join(process.env.XDG_CONFIG_HOME ?? join(homedir(), '.config'), 'autostart', 'calmos.desktop')

export function setStartAtLogin(on: boolean) {
  if (process.platform !== 'linux') {
    app.setLoginItemSettings({ openAtLogin: on, args: ['--hidden'] })
    return
  }
  if (!on) {
    rmSync(autostartFile(), { force: true })
    return
  }
  const exec = process.env.APPIMAGE ?? process.execPath
  mkdirSync(join(autostartFile(), '..'), { recursive: true })
  writeFileSync(
    autostartFile(),
    `[Desktop Entry]\nType=Application\nName=CalmOS\nExec="${exec}" --hidden\nX-GNOME-Autostart-enabled=true\n`,
  )
}

/** GNOME shows no tray icons without an extension. Returns a note, or undefined when the tray is fine. */
export function trayNote(): Promise<string | undefined> {
  if (process.platform !== 'linux' || !/gnome/i.test(process.env.XDG_CURRENT_DESKTOP ?? '')) {
    return Promise.resolve(undefined)
  }
  return new Promise((resolve) => {
    execFile('gnome-extensions', ['list', '--enabled'], { timeout: 3000 }, (error, stdout) => {
      if (!error && /appindicator/i.test(stdout)) return resolve(undefined)
      resolve('GNOME hides tray icons. Turn on the AppIndicator extension to see CalmOS in the top bar.')
    })
  })
}

/** Registers the assistant shortcut. Returns a plain note when something needs the person's attention. */
export function registerShortcut(accelerator: string, onPress: () => void): string | undefined {
  globalShortcut.unregisterAll()
  let ok = false
  try {
    ok = globalShortcut.register(accelerator, onPress)
  } catch {
    ok = false
  }
  if (!ok) return 'Could not use this shortcut. Another app may already use it.'
  if (isWayland()) return 'Your desktop asks you to confirm the shortcut once. If nothing happened, check its keyboard settings.'
  return undefined
}
