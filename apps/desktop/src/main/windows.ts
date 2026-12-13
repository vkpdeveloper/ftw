import { BrowserWindow, nativeTheme, screen, shell } from 'electron'
import { join } from 'node:path'
import type { BannerDisplay } from '../shared/banners'
import type { CalmBridge } from '../shared/bridge'
import { addGlass, WINDOW_RADIUS } from './glass'
import { dropsAfterSettle, mirrorFloat, onAllDesktops } from './mirrorfloat'
import { corner, inCorner, isCorner, nearestCorner, placeFor, restorable, screensKey, withPlace, type Corner, type Rect } from './placement'

/** Windows shows notifications bottom right, so banners and the call card go there too. */
const bottomCorner = process.platform === 'win32'
import { readJson, writeJson } from './store'

type Kind = CalmBridge['windowKind']

function load(win: BrowserWindow) {
  const devUrl = process.env.ELECTRON_RENDERER_URL
  if (devUrl) void win.loadURL(devUrl)
  else void win.loadFile(join(__dirname, '../renderer/index.html'))
}

function webPreferences(kind: Kind): Electron.WebPreferences {
  return {
    preload: join(__dirname, '../preload/index.js'),
    contextIsolation: true,
    nodeIntegration: false,
    sandbox: true,
    spellcheck: kind === 'main' || kind === 'bar',
    additionalArguments: [`--calmos-window=${kind}`],
  }
}

function keepLinksOutside(win: BrowserWindow) {
  win.webContents.setWindowOpenHandler(({ url }) => {
    if (/^https?:/.test(url)) void shell.openExternal(url)
    return { action: 'deny' }
  })
  win.webContents.on('will-navigate', (event, url) => {
    if (!url.startsWith(process.env.ELECTRON_RENDERER_URL ?? 'file:')) event.preventDefault()
  })
}

const PLACES_FILE = 'window.json'
type Placed = 'main' | 'mirror' | 'camera'
/** The phone screen's places, one for each set of displays it was used with (placement.ts). */
const MIRROR_PLACES = 'mirrorByScreens'

/** The displays connected now, as placement.ts keys them. */
const displaysNow = () => screensKey(screen.getAllDisplays().map((d) => d.bounds))

/** Where [name] was last left, if that screen is still connected; the phone screen goes where it was last left with these displays. */
function savedPlace(name: Placed): Rect | undefined {
  const saved = readJson<Record<string, unknown>>(PLACES_FILE, {})
  const areas = screen.getAllDisplays().map((d) => d.workArea)
  const last = saved[name] as Rect | undefined
  if (name === 'mirror') return placeFor(saved[MIRROR_PLACES], displaysNow(), last, areas)
  return restorable(last, areas)
}

/** Saves the window's place a moment after it stops moving or resizing; the phone screen's also for the displays connected now. */
function rememberPlace(win: BrowserWindow, name: Placed) {
  let timer: ReturnType<typeof setTimeout> | undefined
  const save = () => {
    clearTimeout(timer)
    timer = setTimeout(() => {
      if (win.isDestroyed() || win.isMinimized() || win.isFullScreen()) return
      const saved = readJson<Record<string, unknown>>(PLACES_FILE, {})
      const place = win.getNormalBounds()
      const byScreens = name === 'mirror' ? { [MIRROR_PLACES]: withPlace(saved[MIRROR_PLACES], displaysNow(), place) } : {}
      writeJson(PLACES_FILE, { ...saved, [name]: place, ...byScreens })
    }, 500)
  }
  win.on('move', save)
  win.on('resize', save)
}

/**
 * [liquid] (macOS only) makes the window see-through with Liquid glass under
 * the page. [place] keeps the bounds of a window made again for a new look.
 */
export function createMainWindow(showOnReady: boolean, liquid = false, place?: Rect): BrowserWindow {
  const mac = process.platform === 'darwin'
  const win = new BrowserWindow({
    width: 1080,
    height: 740,
    ...(place ?? savedPlace('main')),
    minWidth: 720,
    minHeight: 520,
    show: false,
    title: 'CalmOS',
    ...(liquid ? { transparent: true, backgroundColor: '#00000000' } : { backgroundColor: nativeTheme.shouldUseDarkColors ? '#000000' : '#ffffff' }),
    autoHideMenuBar: true,
    ...(mac ? { titleBarStyle: 'hiddenInset' as const, trafficLightPosition: { x: 18, y: 20 } } : {}),
    webPreferences: webPreferences('main'),
  })
  if (liquid) addGlass(win, WINDOW_RADIUS)
  keepLinksOutside(win)
  rememberPlace(win, 'main')
  if (showOnReady) win.once('ready-to-show', () => win.show())
  load(win)
  return win
}

/** The bar's card, and the radius its Liquid glass is cut to. Paper's window has room around it for the page-drawn shadow. */
const BAR_CARD = { width: 636, height: 56, radius: 26 }
const BAR_PAPER = { width: 660, height: 76 }

/**
 * [liquid] (macOS only) shrinks the window to the card, so the native glass,
 * which fills the whole window, is exactly the card. macOS draws the shadow.
 */
export function createBarWindow(liquid = false): BrowserWindow {
  const mac = process.platform === 'darwin'
  const { width, height } = liquid ? BAR_CARD : BAR_PAPER
  const win = new BrowserWindow({
    width,
    height,
    show: false,
    frame: false,
    transparent: true,
    resizable: false,
    movable: false,
    minimizable: false,
    maximizable: false,
    fullscreenable: false,
    skipTaskbar: true,
    alwaysOnTop: true,
    hasShadow: liquid,
    ...(mac ? { type: 'panel' as const } : {}),
    webPreferences: webPreferences('bar'),
  })
  if (liquid) addGlass(win, BAR_CARD.radius)
  win.setVisibleOnAllWorkspaces(true, { visibleOnFullScreen: true })
  keepLinksOutside(win)
  load(win)
  return win
}

export function placeBar(win: BrowserWindow) {
  const display = screen.getDisplayNearestPoint(screen.getCursorScreenPoint())
  const { x, y, width, height } = display.workArea
  const [w] = win.getSize()
  win.setPosition(Math.round(x + (width - w) / 2), Math.round(y + height * 0.2))
}

/** The call card, and the radius its Liquid glass is cut to. Paper's window has room around it, 8 px at the top and sides. */
const CALL_CARD = { width: 364, height: 128, radius: 24 }
const CALL_PAPER = { width: 380, height: 148 }

/** Like the bar, [liquid] makes the window the card itself, in the same spot on screen. */
export function createCallWindow(liquid = false): BrowserWindow {
  const { width, height } = liquid ? CALL_CARD : CALL_PAPER
  const win = new BrowserWindow({
    width,
    height,
    show: false,
    frame: false,
    transparent: true,
    resizable: false,
    skipTaskbar: true,
    alwaysOnTop: true,
    focusable: true,
    hasShadow: liquid,
    ...(process.platform === 'darwin' ? { type: 'panel' as const } : {}),
    webPreferences: webPreferences('call'),
  })
  if (liquid) addGlass(win, CALL_CARD.radius)
  win.setVisibleOnAllWorkspaces(true, { visibleOnFullScreen: true })
  placeCall(win, liquid)
  // Dragged somewhere: the next ring opens in the corner it was dragged nearest.
  let timer: ReturnType<typeof setTimeout> | undefined
  win.on('move', () => {
    clearTimeout(timer)
    timer = setTimeout(() => {
      if (win.isDestroyed() || !win.isVisible()) return
      const bounds = win.getBounds()
      const which = nearestCorner(bounds, screen.getDisplayMatching(bounds).workArea)
      const saved = readJson<Record<string, unknown>>(PLACES_FILE, {})
      if (saved[CALL_CORNER] !== which) writeJson(PLACES_FILE, { ...saved, [CALL_CORNER]: which })
    }, 500)
  })
  load(win)
  return win
}

/** Where the call card was last dragged to, by corner. */
const CALL_CORNER = 'callCorner'

/** The call card opens on the display with the pointer, as banners do, in the corner it was last dragged to. */
export function placeCall(win: BrowserWindow, liquid = false) {
  const saved = readJson<Record<string, unknown>>(PLACES_FILE, {})[CALL_CORNER]
  const which: Corner = isCorner(saved) ? saved : bottomCorner ? 'bottom-right' : 'top-right'
  const area = screen.getDisplayNearestPoint(screen.getCursorScreenPoint()).workArea
  const [width, height] = win.getSize()
  const { x, y } = inCorner(area, width, height, which, liquid ? 24 : 16)
  win.setPosition(x, y)
}

/**
 * Linux draws a see-through window only with a compositor, which X11 may not
 * run, so there the mirror window is opaque, painted with [mirrorBackdrop].
 * Wayland always composites.
 */
export const mirrorSeeThrough = () => process.platform !== 'linux' || process.env.XDG_SESSION_TYPE === 'wayland'

export const mirrorBackdrop = (dark: boolean) => (dark ? '#161618' : '#ececee')

/**
 * The phone screen: no system frame, see-through around the phone the page
 * draws, and its own shadow. It opens where it was left, at [size], until
 * the frame lays it out (mirrorwin.ts). On macOS it floats outside tiling
 * window managers (mirrorfloat.ts), on every desktop while [allDesktops].
 * [onTopNow] is Always on top as it is at the time: read when the window
 * opens and again once it settles.
 */
export function createMirrorWindow(size: { width: number; height: number }, onTopNow: () => boolean, allDesktops: boolean): BrowserWindow {
  const float = mirrorFloat(process.platform)
  const above = float.opensAbove || onTopNow()
  const seeThrough = mirrorSeeThrough()
  const win = new BrowserWindow({
    ...savedPlace('mirror'),
    width: size.width,
    height: size.height,
    minWidth: 160,
    minHeight: 240,
    title: 'Phone screen',
    frame: false,
    transparent: seeThrough,
    backgroundColor: seeThrough ? '#00000000' : mirrorBackdrop(nativeTheme.shouldUseDarkColors),
    hasShadow: !seeThrough,
    maximizable: false,
    fullscreenable: false,
    alwaysOnTop: above,
    autoHideMenuBar: true,
    show: false,
    webPreferences: webPreferences('mirror'),
  })
  // Above the normal level before it is ever shown, so tiling window managers float it from their first look.
  if (above) win.setAlwaysOnTop(true, float.onTopLevel)
  // Keeps the full-screen behaviour not being fullscreenable gives it, and leaves the Dock icon alone.
  if (onAllDesktops(float, allDesktops)) setMirrorDesktops(win, true)
  keepLinksOutside(win)
  // A trackpad pinch here is a pinch on the phone (Mirror.tsx), never a zoom of the window's own page.
  void win.webContents.setVisualZoomLevelLimits(1, 1)
  rememberPlace(win, 'mirror')
  win.once('ready-to-show', () => {
    win.show()
    if (!float.opensAbove) return
    // Then the level Always on top gives it, as it is by then: the menu can change it meanwhile.
    const timer = setTimeout(() => {
      if (!win.isDestroyed() && dropsAfterSettle(float, onTopNow())) win.setAlwaysOnTop(false)
    }, float.settleMs)
    win.once('closed', () => clearTimeout(timer))
  })
  load(win)
  return win
}

/** The phone screen on every desktop or only its own; keeps the full-screen behaviour and leaves the Dock icon alone. */
export function setMirrorDesktops(win: BrowserWindow, all: boolean) {
  win.setVisibleOnAllWorkspaces(all, { visibleOnFullScreen: all, skipTransformProcessType: true })
}

/** The phone camera, landscape like the picture meeting apps get. */
export function createCameraWindow(): BrowserWindow {
  const win = new BrowserWindow({
    width: 800,
    height: 520,
    ...savedPlace('camera'),
    minWidth: 360,
    minHeight: 260,
    title: 'Phone camera',
    backgroundColor: '#000000',
    autoHideMenuBar: true,
    show: false,
    webPreferences: webPreferences('camera'),
  })
  keepLinksOutside(win)
  rememberPlace(win, 'camera')
  win.once('ready-to-show', () => win.show())
  load(win)
  return win
}

/** Room around the cards for their shadow. */
export const BANNER_WIDTH = 400

/**
 * The corner window for banners. It never takes focus on its own; main makes
 * it focusable only while a reply is typed. Linux keeps it focusable, as an
 * unfocusable window there drops out of the window manager, and marks it a
 * notification so the window manager does not treat it as an app window.
 */
export function createBannerWindow(): BrowserWindow {
  const mac = process.platform === 'darwin'
  const win = new BrowserWindow({
    width: BANNER_WIDTH,
    height: 120,
    show: false,
    frame: false,
    transparent: true,
    resizable: false,
    movable: false,
    minimizable: false,
    maximizable: false,
    fullscreenable: false,
    skipTaskbar: true,
    alwaysOnTop: true,
    focusable: process.platform === 'linux',
    acceptFirstMouse: true,
    hasShadow: false,
    ...(mac ? { type: 'panel' as const } : process.platform === 'linux' ? { type: 'notification' as const } : {}),
    // Cards arrive while the window is hidden; throttled frames would leave them stuck mid-slide.
    webPreferences: { ...webPreferences('banner'), backgroundThrottling: false },
  })
  win.setAlwaysOnTop(true, 'pop-up-menu')
  win.setVisibleOnAllWorkspaces(true, { visibleOnFullScreen: true })
  keepLinksOutside(win)
  load(win)
  return win
}

/**
 * The top or bottom right corner of a display. With [display] pointer: the
 * display the pointer is on when the window appears, and the display it is
 * already on after that. With main: always the main display. Never taller
 * than the screen; the stack caps its cards to fit.
 */
export function placeBanners(win: BrowserWindow, height: number, bottom: boolean, display: BannerDisplay = 'pointer') {
  const area = (
    display === 'main'
      ? screen.getPrimaryDisplay()
      : win.isVisible()
        ? screen.getDisplayMatching(win.getBounds())
        : screen.getDisplayNearestPoint(screen.getCursorScreenPoint())
  ).workArea
  const fit = Math.max(1, Math.min(area.height, Math.round(height)))
  win.setBounds({ ...corner(area, BANNER_WIDTH, fit, bottom), width: BANNER_WIDTH, height: fit })
}
