import { BrowserWindow, clipboard, ClipboardItem, Menu, nativeTheme, screen, shell, type MenuItemConstructorOptions } from 'electron'
import { writeFile } from 'node:fs/promises'
import type { MirrorDo, MirrorMenuState, PushEvent } from '../shared/bridge'
import {
  chromeExtra,
  chromeFor,
  centeredBounds,
  deviceShape,
  fitScreen,
  MIN_SHARE,
  MIRROR_SIZES,
  nearestSize,
  readMirrorPrefs,
  screenForShare,
  shotName,
  screenForSize,
  shareForScreen,
  SIZE_SHARE,
  turnedSize,
  windowFor,
  type MirrorPrefs,
  type MirrorSize,
  type Size,
  type Turn,
} from '../shared/mirrorframe'
import { MENU_LABEL } from '../shared/launcher'
import { MUTE_HELP, MUTE_LABEL, MUTE_UNSUPPORTED, SOUND_LEVELS } from '../shared/mirroraudio'
import { MIRROR_ACCELERATORS, showsAdvanced } from '../shared/mirrormenu'
import { MIRROR_TESTS } from '../shared/mirrortests'
import { freePath } from './files'
import { mirrorFloat, onAllDesktops } from './mirrorfloat'
import { saveFolder } from './savefolder'
import { readJson, writeJson } from './store'
import { createMirrorWindow, mirrorBackdrop, mirrorSeeThrough, setMirrorDesktops } from './windows'

const FILE = 'mirror.json'

/** Until the phone says, a common phone shape. */
const UNKNOWN_FRAME: Size = { width: 1080, height: 2400 }

const SIZE_LABEL: Record<MirrorSize, string> = { small: 'Small', medium: 'Medium', large: 'Large' }

/** A screenshot from the page is a PNG of at most this many bytes. */
const MAX_SHOT = 64 * 1024 * 1024
const PNG = [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]

export interface MirrorHost {
  push: (event: PushEvent, win: BrowserWindow | null) => void
  notice: (title: string, body: string, onClick?: () => void, openLabel?: string) => void
  /** True once the app is quitting: windows close at once then, or the quit would wait on them. */
  quitting: () => boolean
  /** The saved Phone sound choice changed, from the speaker button, the menu or Home. */
  soundChoice?: (on: boolean) => void
  /** The choices changed, from anywhere: Settings > Phone screen shows them too. */
  prefsChanged?: (prefs: MirrorPrefs) => void
}

/** The choices Settings > Phone screen can change; the rest stay with the window's own menu. */
const SETTINGS_CHOICES = ['size', 'onTop', 'allDesktops', 'framed', 'awake', 'sound', 'mutePhone'] as const

/** How long the page has to fade the phone out before the window closes: short enough not to feel slow. */
const LEAVE_MS = 150

/**
 * The phone screen window around the page's frame: its size (small, medium,
 * large, or what it was resized to by hand), always on top, turning with the
 * phone, its menu and screenshots. Choices are kept in mirror.json.
 */
export class MirrorFrame {
  win: BrowserWindow | null = null
  private saved: MirrorPrefs | null = null
  private frame: Size = UNKNOWN_FRAME
  private turn: Turn = 0
  /** Resize and move events before this time are the frame's own, not the person's. */
  private oursUntil = 0
  private settle: ReturnType<typeof setTimeout> | undefined
  private settleMove: ReturnType<typeof setTimeout> | undefined
  private displayId: number | null = null

  constructor(private host: MirrorHost) {}

  /** Read on first use, once the app knows where its files are. */
  private get prefs(): MirrorPrefs {
    this.saved ??= readMirrorPrefs(readJson<Record<string, unknown>>(FILE, {}))
    return this.saved
  }

  private set prefs(next: MirrorPrefs) {
    this.saved = next
  }

  /** The window, made at the size its choices give on the display it opens on. */
  open(): BrowserWindow {
    const display = screen.getDisplayNearestPoint(screen.getCursorScreenPoint())
    const chrome = chromeFor(this.prefs.framed)
    const size = windowFor(screenForShare(this.prefs.share, this.shown(), display.workArea, chrome, display.scaleFactor), chrome)
    const win = createMirrorWindow(size, () => this.prefs.onTop, this.prefs.allDesktops)
    this.win = win
    this.frame = UNKNOWN_FRAME
    this.turn = 0
    this.layout(false)
    // The phone fades out before the window goes, however it is closed; never when the app quits.
    let leaving = false
    win.on('close', (event) => {
      if (leaving || this.host.quitting() || !win.isVisible() || win.isMinimized()) return
      leaving = true
      event.preventDefault()
      this.host.push({ type: 'mirrorDo', what: 'leave' }, win)
      setTimeout(() => {
        if (!win.isDestroyed()) win.close()
      }, LEAVE_MS)
    })
    win.on('resize', () => this.resized())
    win.on('move', () => this.moved())
    // Out of sight: the page asks the phone to pause the picture (shared/mirrorpause.ts).
    const shown = () => {
      if (!win.isDestroyed()) this.host.push({ type: 'mirrorShown', shown: win.isVisible() && !win.isMinimized() }, win)
    }
    win.on('minimize', shown)
    win.on('restore', shown)
    win.on('hide', shown)
    win.on('show', shown)
    // Windows and Linux: a right click on the frame, which the system takes as its title bar.
    win.on('system-context-menu', (event) => {
      event.preventDefault()
      this.host.push({ type: 'mirrorDo', what: 'menu' }, win)
    })
    const theme = () => {
      if (!win.isDestroyed() && !mirrorSeeThrough()) win.setBackgroundColor(mirrorBackdrop(nativeTheme.shouldUseDarkColors))
    }
    nativeTheme.on('updated', theme)
    win.on('closed', () => {
      nativeTheme.off('updated', theme)
      clearTimeout(this.settle)
      clearTimeout(this.settleMove)
      if (this.win === win) this.win = null
    })
    return win
  }

  get choices(): MirrorPrefs {
    return { ...this.prefs }
  }

  /** The phone's frame size from the stream, and the manual turn; lays the window out again when either changes. */
  setFrame(frame: Size | null, turn: Turn) {
    const next = frame && frame.width > 0 && frame.height > 0 ? { width: Math.round(frame.width), height: Math.round(frame.height) } : this.frame
    const before = this.shown()
    this.frame = next
    this.turn = turn
    const after = this.shown()
    // A sharper or softer stream of the same screen keeps the window as it is.
    if (Math.abs(before.width / before.height - after.width / after.height) < 0.005) return
    this.layout(before.width > before.height !== after.width > after.height)
  }

  /**
   * The options menu, at [at] in the page or under the pointer. Advanced (the
   * delay readout and the test switches) shows only with Option (Mac) or Shift
   * held as it opens, or while something in it is on.
   */
  menu(state: MirrorMenuState, at?: { x: number; y: number }) {
    const win = this.win
    if (!win || win.isDestroyed()) return
    const p = this.prefs
    const run = (what: MirrorDo) => () => this.host.push({ type: 'mirrorDo', what }, win)
    const shown = (accelerator: string) => ({ accelerator, registerAccelerator: false })
    const set = (patch: Partial<MirrorPrefs>) => this.set(patch)
    const control: MenuItemConstructorOptions[] = state.control
      ? [{ label: 'Stop controlling', click: run('stop') }]
      : state.takeControl && state.live
        ? [{ label: 'Take control', click: run('take') }]
        : []
    const template: MenuItemConstructorOptions[] = [
      { label: 'Always on top', type: 'checkbox', checked: p.onTop, ...shown(MIRROR_ACCELERATORS.onTop), click: () => set({ onTop: !p.onTop }) },
      ...(mirrorFloat(process.platform).allDesktops
        ? [{ label: 'Show on all desktops', type: 'checkbox' as const, checked: p.allDesktops, click: () => set({ allDesktops: !p.allDesktops }) }]
        : []),
      {
        label: 'Size',
        submenu: MIRROR_SIZES.map(
          (size): MenuItemConstructorOptions => ({ label: SIZE_LABEL[size], type: 'checkbox', checked: p.size === size, click: () => set({ size, share: SIZE_SHARE[size] }) }),
        ),
      },
      { label: 'Rotate', enabled: state.live, ...shown(MIRROR_ACCELERATORS.rotate), click: run('rotate') },
      ...(state.turned ? [{ label: 'Undo rotation', click: run('unrotate') }] : []),
      { label: 'Show frame', type: 'checkbox', checked: p.framed, click: () => set({ framed: !p.framed }) },
      { type: 'separator' },
      ...control,
      { label: 'Keep phone awake while controlling', type: 'checkbox', checked: p.awake, enabled: state.control, click: () => set({ awake: !p.awake }) },
      ...soundItems(state, p, set),
      ...phoneItems(state, run),
      { type: 'separator' },
      { label: 'Save screenshot', enabled: state.live, ...shown(MIRROR_ACCELERATORS.save), click: run('save') },
      { label: 'Copy screenshot', enabled: state.live, ...shown(MIRROR_ACCELERATORS.copy), click: run('copy') },
      {
        label: state.recording ? 'Stop recording' : 'Record video',
        enabled: state.live || state.recording === true,
        ...shown(MIRROR_ACCELERATORS.record),
        click: run('record'),
      },
      { type: 'separator' },
      ...(showsAdvanced(state.advanced === true, p) ? [{ label: 'Advanced', submenu: advancedItems(state, p, set, run) }] : []),
      { label: 'Keyboard and mouse…', click: run('keys') },
      { label: 'Stop showing phone screen', click: () => win.close() },
    ]
    const point = at && Number.isFinite(at.x) && Number.isFinite(at.y) ? { x: Math.round(at.x), y: Math.round(at.y) } : {}
    Menu.buildFromTemplate(template).popup({ window: win, ...point })
  }

  /** Always on top turned over, from its shortcut. */
  toggleOnTop() {
    this.set({ onTop: !this.prefs.onTop })
  }

  /** Saves [png] to the save folder (Settings > This computer > Save to) or copies it. False when it is not a PNG. */
  async shot(png: unknown, copy: boolean): Promise<boolean> {
    if (!(png instanceof Uint8Array) || png.length < PNG.length || png.length > MAX_SHOT) return false
    if (PNG.some((byte, i) => png[i] !== byte)) return false
    const bytes = Buffer.from(png.buffer, png.byteOffset, png.byteLength)
    if (copy) {
      try {
        await clipboard.write([new ClipboardItem({ 'image/png': new Blob([new Uint8Array(bytes)], { type: 'image/png' }) })])
      } catch {
        return false
      }
      this.host.notice('Screenshot copied', 'Paste it anywhere.')
      return true
    }
    const { dir, label } = saveFolder()
    const path = freePath(dir, shotName(new Date()))
    try {
      await writeFile(path, bytes)
    } catch {
      return false
    }
    this.host.notice('Screenshot saved', `In ${label}`, () => shell.showItemInFolder(path), 'Show')
    return true
  }

  /**
   * From Settings > Phone screen: the everyday choices only, checked as a saved
   * file is. A size sets its share of the screen as the menu's Size does.
   */
  setChoices(raw: unknown): MirrorPrefs {
    const given = raw && typeof raw === 'object' ? (raw as Record<string, unknown>) : {}
    const patch: Record<string, unknown> = {}
    for (const key of SETTINGS_CHOICES) if (key in given) patch[key] = given[key]
    if (typeof patch.size === 'string' && (MIRROR_SIZES as readonly string[]).includes(patch.size)) patch.share = SIZE_SHARE[patch.size as MirrorSize]
    else delete patch.size
    this.set(patch as Partial<MirrorPrefs>)
    return this.choices
  }

  /** Phone sound on or off, from the window's speaker button. */
  setSound(on: boolean) {
    this.set({ sound: on })
  }

  /** Don't show again, from the note about the phone's screen share protections. */
  hideProtectionHint() {
    this.set({ protectionHint: false })
  }

  private set(patch: Partial<MirrorPrefs>) {
    const before = this.prefs
    this.prefs = readMirrorPrefs({ ...before, ...patch })
    writeJson(FILE, this.prefs)
    if (before.sound !== this.prefs.sound) this.host.soundChoice?.(this.prefs.sound)
    this.host.prefsChanged?.(this.choices)
    const win = this.win
    if (!win || win.isDestroyed()) return
    const float = mirrorFloat(process.platform)
    if (before.onTop !== this.prefs.onTop) win.setAlwaysOnTop(this.prefs.onTop, float.onTopLevel)
    if (before.allDesktops !== this.prefs.allDesktops && float.allDesktops) setMirrorDesktops(win, onAllDesktops(float, this.prefs.allDesktops))
    this.host.push({ type: 'mirrorPrefs', prefs: this.choices }, win)
    if (before.share !== this.prefs.share || before.framed !== this.prefs.framed) this.layout(true)
  }

  private shown(): Size {
    return turnedSize(this.frame, this.turn)
  }

  /** Sizes the window for the choices, the phone's shape and the display it is on, around its middle. */
  private layout(animate: boolean) {
    const win = this.win
    if (!win || win.isDestroyed()) return
    const bounds = win.getBounds()
    const display = screen.getDisplayMatching(bounds)
    this.displayId = display.id
    const chrome = chromeFor(this.prefs.framed)
    const shown = this.shown()
    const screenSize = screenForShare(this.prefs.share, shown, display.workArea, chrome, display.scaleFactor)
    const next = centeredBounds(bounds, windowFor(screenSize, chrome), display.workArea)
    const smallest = windowFor(screenForShare(MIN_SHARE, shown, display.workArea, chrome, display.scaleFactor), chrome)
    this.oursUntil = Date.now() + (animate ? 600 : 250)
    win.setMinimumSize(Math.min(smallest.width, next.width), Math.min(smallest.height, next.height))
    // The phone keeps its shape, border and all; the strips round it do not.
    const phone = deviceShape(shown, chrome)
    win.setAspectRatio(phone.width / phone.height, chromeExtra(chrome))
    win.setBounds(next, animate && process.platform === 'darwin')
  }

  /** A resize by the person: once it settles, snap to a size when close, else keep it as custom. */
  private resized() {
    if (Date.now() < this.oursUntil) return
    clearTimeout(this.settle)
    this.settle = setTimeout(() => {
      const win = this.win
      if (!win || win.isDestroyed()) return
      const [width, height] = win.getContentSize()
      const display = screen.getDisplayMatching(win.getBounds())
      const area = display.workArea
      const chrome = chromeFor(this.prefs.framed)
      const shown = this.shown()
      const now = fitScreen({ width, height }, shown, chrome)
      const sizes = Object.fromEntries(MIRROR_SIZES.map((size) => [size, screenForSize(size, shown, area, chrome, display.scaleFactor)])) as Record<MirrorSize, Size>
      const near = nearestSize(now, sizes)
      const patch: Partial<MirrorPrefs> = near ? { size: near, share: SIZE_SHARE[near] } : { size: 'custom', share: shareForScreen(now, area, chrome) }
      this.prefs = readMirrorPrefs({ ...this.prefs, ...patch })
      writeJson(FILE, this.prefs)
      this.host.push({ type: 'mirrorPrefs', prefs: this.choices }, win)
      this.host.prefsChanged?.(this.choices)
      this.layout(false)
    }, 350)
  }

  /** Moved to another display: the sizes are that display's now. */
  private moved() {
    if (Date.now() < this.oursUntil) return
    clearTimeout(this.settleMove)
    this.settleMove = setTimeout(() => {
      const win = this.win
      if (!win || win.isDestroyed()) return
      if (screen.getDisplayMatching(win.getBounds()).id !== this.displayId) this.layout(false)
    }, 350)
  }
}

/**
 * The phone's own pages, Do not disturb and profiles, as the page offers them
 * under the phone: a Phone submenu, or nothing for an older phone.
 */
function phoneItems(state: MirrorMenuState, run: (what: MirrorDo) => () => void): MenuItemConstructorOptions[] {
  const phone = state.phone
  if (!state.live || !phone) return []
  const items: MenuItemConstructorOptions[] = phone.screens.map((screen) => ({ label: MENU_LABEL[screen], click: run(`open:${screen}`) }))
  const toggles: MenuItemConstructorOptions[] = []
  if (phone.dnd) {
    toggles.push(
      phone.dnd.allowed
        ? { label: 'Do not disturb', type: 'checkbox', checked: phone.dnd.on, click: run('dnd') }
        : { label: 'Allow Do not disturb on the phone', click: run('dnd') },
    )
  }
  if (phone.profiles) {
    toggles.push({
      label: 'Profile',
      submenu: phone.profiles.map((p) => ({ label: p.name, type: 'radio', checked: p.active, click: run(`profile:${p.id}`) })),
    })
  }
  const submenu = [...items, ...(items.length && toggles.length ? [{ type: 'separator' as const }] : []), ...toggles]
  return submenu.length ? [{ type: 'separator' }, { label: 'Phone', submenu }] : []
}

/**
 * Advanced: the delay readout, its stats, and the test switches (the
 * low-latency encoder, and the others only for a phone that lists
 * mirrorTests, shared/mirrortests.ts).
 */
function advancedItems(
  state: MirrorMenuState,
  p: MirrorPrefs,
  set: (patch: Partial<MirrorPrefs>) => void,
  run: (what: MirrorDo) => () => void,
): MenuItemConstructorOptions[] {
  const tests: MenuItemConstructorOptions[] = state.tests
    ? MIRROR_TESTS.map(({ key, label }) => ({ label, type: 'checkbox', checked: p[key], click: () => set({ [key]: !p[key] }) }))
    : []
  return [
    { label: 'Show delay', type: 'checkbox', checked: p.delay, click: () => set({ delay: !p.delay }) },
    { label: 'Copy delay stats', enabled: p.delay && state.live, click: run('stats') },
    { type: 'separator' },
    { label: 'Low-latency encoder (test)', type: 'checkbox', checked: p.lowLatency, click: () => set({ lowLatency: !p.lowLatency }) },
    ...tests,
  ]
}

/** Playing the phone's audio here and its volume, for a phone that can send its sound. */
function soundItems(state: MirrorMenuState, p: MirrorPrefs, set: (patch: Partial<MirrorPrefs>) => void): MenuItemConstructorOptions[] {
  if (!state.sound) return []
  // Only phones that can go quiet offer it; the line under it shows on macOS.
  const help = state.muteUnsupported ? MUTE_UNSUPPORTED : MUTE_HELP
  const mute: MenuItemConstructorOptions[] = state.mute
    ? [{ label: MUTE_LABEL, sublabel: help, toolTip: help, type: 'checkbox', checked: p.mutePhone, enabled: p.sound, click: () => set({ mutePhone: !p.mutePhone }) }]
    : []
  return [
    { type: 'separator' },
    { label: 'Play phone audio here', type: 'checkbox', checked: p.sound, click: () => set({ sound: !p.sound }) },
    ...mute,
    {
      label: 'Volume here',
      enabled: p.sound,
      submenu: SOUND_LEVELS.map(
        (level): MenuItemConstructorOptions => ({
          label: `${Math.round(level * 100)}%`,
          type: 'radio',
          checked: Math.abs(p.soundLevel - level) < 0.01,
          click: () => set({ soundLevel: level }),
        }),
      ),
    },
  ]
}
