import { app } from 'electron'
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

/** Wayland asks the person to confirm global shortcuts once; Settings says so. */
export function shortcutNote(): string | undefined {
  return isWayland() ? 'Your desktop asks you to confirm each shortcut once. If nothing happened, check its keyboard settings.' : undefined
}
