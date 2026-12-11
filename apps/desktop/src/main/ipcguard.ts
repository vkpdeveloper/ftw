import { BrowserWindow, type IpcMainEvent, type IpcMainInvokeEvent } from 'electron'
import { join } from 'node:path'
import { isOwnPage } from './ownpage'

/** The page every window loads, as windows.ts loads it. */
const RENDERER_FILE = join(__dirname, '../renderer/index.html')

/**
 * Whether an IPC message comes from the top frame of one of this app's
 * windows showing this app's own page, never from a frame inside it or a
 * page it navigated to.
 */
export function fromOwnWindow(event: IpcMainEvent | IpcMainInvokeEvent): boolean {
  const frame = event.senderFrame
  if (!frame || frame.parent !== null) return false
  if (!BrowserWindow.fromWebContents(event.sender)) return false
  return isOwnPage(frame.url, process.env.ELECTRON_RENDERER_URL, RENDERER_FILE)
}
