import { BrowserWindow, nativeTheme, screen, shell } from 'electron'
import { join } from 'node:path'
import type { CalmBridge } from '../shared/bridge'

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

export function createMainWindow(showOnReady: boolean): BrowserWindow {
  const mac = process.platform === 'darwin'
  const win = new BrowserWindow({
    width: 1080,
    height: 740,
    minWidth: 720,
    minHeight: 520,
    show: false,
    title: 'CalmOS',
    backgroundColor: nativeTheme.shouldUseDarkColors ? '#000000' : '#ffffff',
    autoHideMenuBar: true,
    ...(mac ? { titleBarStyle: 'hiddenInset' as const, trafficLightPosition: { x: 18, y: 20 } } : {}),
    webPreferences: webPreferences('main'),
  })
  keepLinksOutside(win)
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
  const { x, y, width } = screen.getPrimaryDisplay().workArea
  win.setPosition(x + width - 380 - 16, y + 16)
  load(win)
  return win
}

export function createMirrorWindow(): BrowserWindow {
  const win = new BrowserWindow({
    width: 420,
    height: 860,
    minWidth: 200,
    minHeight: 300,
    title: 'Phone screen',
    backgroundColor: '#000000',
    autoHideMenuBar: true,
    show: false,
    webPreferences: webPreferences('mirror'),
  })
  keepLinksOutside(win)
  win.once('ready-to-show', () => win.show())
  load(win)
  return win
}
