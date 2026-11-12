import type { BrowserWindow } from 'electron'
import type { Settings } from '../shared/bridge'

/**
 * macOS Liquid glass behind a window. electron-liquid-glass puts AppKit's
 * NSGlassEffectView (macOS 26 and later; the older blur before that) under
 * the page, so a page drawn with see-through colours sits on real glass.
 * Electron has no API for it yet. The view cannot be taken off again, so a
 * window that leaves Liquid glass is made again instead (see lookChanged).
 */
interface LiquidGlass {
  addView(handle: Buffer, options?: { cornerRadius?: number; tintColor?: string }): number
}

let addon: LiquidGlass | null | undefined

function load(): LiquidGlass | null {
  if (addon !== undefined) return addon
  addon = null
  if (process.platform !== 'darwin') return addon
  try {
    // Optional and macOS only, so it is required at run time and never bundled.
    const mod = require('electron-liquid-glass') as { default?: LiquidGlass } & LiquidGlass
    addon = mod.default ?? mod
  } catch (error) {
    console.warn('liquid glass unavailable', error)
  }
  return addon
}

export const liquidOn = (settings: Settings) => process.platform === 'darwin' && settings.look === 'liquid'

/** Corner radius of a macOS 26 window with a toolbar-height title bar, which the page rounds to as well. */
export const WINDOW_RADIUS = 16

/** Puts the glass under [win]'s page. The window must be transparent. */
export function addGlass(win: BrowserWindow, cornerRadius: number) {
  load()?.addView(win.getNativeWindowHandle(), { cornerRadius })
}
