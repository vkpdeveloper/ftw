import { BrowserWindow, nativeTheme, screen, shell } from 'electron'
import { join } from 'node:path'
import type { CalmBridge } from '../shared/bridge'
import { addGlass, WINDOW_RADIUS } from './glass'
import { corner, restorable, type Rect } from './placement'

/** Windows shows notifications bottom right, so banners and the call card go there too. */
const bottomCorner = process.platform === 'win32'
import { readJson, writeJson } from './store'

type Kind = CalmBridge['windowKind']

export const BAR_WIDTH = 660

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
type Placed = 'main' | 'mirror'

/** Where [name] was last left, if that screen is still connected. */
function savedPlace(name: Placed): Rect | undefined {
  const saved = readJson<Partial<Record<Placed, Rect>>>(PLACES_FILE, {})[name]
  return restorable(saved, screen.getAllDisplays().map((d) => d.workArea))
}

/** Saves the window's place a moment after it stops moving or resizing. */
function rememberPlace(win: BrowserWindow, name: Placed) {
  let timer: ReturnType<typeof setTimeout> | undefined
  const save = () => {
    clearTimeout(timer)
    timer = setTimeout(() => {
      if (win.isDestroyed() || win.isMinimized() || win.isFullScreen()) return
      writeJson(PLACES_FILE, { ...readJson(PLACES_FILE, {}), [name]: win.getNormalBounds() })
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

export function createBarWindow(): BrowserWindow {
  const mac = process.platform === 'darwin'
  const win = new BrowserWindow({
    width: BAR_WIDTH,
    height: 76,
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
    hasShadow: false,
    ...(mac ? { type: 'panel' as const } : {}),
    webPreferences: webPreferences('bar'),
  })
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

export function createCallWindow(): BrowserWindow {
  const win = new BrowserWindow({
    width: 380,
    height: 128,
    show: false,
    frame: false,
    transparent: true,
    resizable: false,
    skipTaskbar: true,
    alwaysOnTop: true,
    focusable: true,
    hasShadow: false,
    ...(process.platform === 'darwin' ? { type: 'panel' as const } : {}),
    webPreferences: webPreferences('call'),
  })
  win.setVisibleOnAllWorkspaces(true, { visibleOnFullScreen: true })
  const { x, y } = corner(screen.getPrimaryDisplay().workArea, 380, 128, bottomCorner, 16)
  win.setPosition(x, y)
  load(win)
  return win
}

export function createMirrorWindow(): BrowserWindow {
  const win = new BrowserWindow({
    width: 420,
    height: 860,
    ...savedPlace('mirror'),
    minWidth: 200,
    minHeight: 300,
    title: 'Phone screen',
    backgroundColor: '#000000',
    autoHideMenuBar: true,
    show: false,
    webPreferences: webPreferences('mirror'),
  })
  keepLinksOutside(win)
  rememberPlace(win, 'mirror')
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
 * The corner of the display the pointer is on when the window appears, and of
 * the display it is already on after that. Never taller than the screen; the
 * stack caps its cards to fit.
 */
export function placeBanners(win: BrowserWindow, height: number) {
  const area = (win.isVisible() ? screen.getDisplayMatching(win.getBounds()) : screen.getDisplayNearestPoint(screen.getCursorScreenPoint())).workArea
  const fit = Math.max(1, Math.min(area.height, Math.round(height)))
  win.setBounds({ ...corner(area, BANNER_WIDTH, fit, bottomCorner), width: BANNER_WIDTH, height: fit })
}
