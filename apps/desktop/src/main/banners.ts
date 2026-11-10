import type { BrowserWindow } from 'electron'
import type { Banner, BannerDo, PushEvent } from '../shared/bridge'
import { isWayland } from './system'
import { createBannerWindow, placeBanners } from './windows'

/** A hidden banner window holds a whole renderer; it closes after this long without cards. */
const IDLE_CLOSE_MS = 2 * 60_000

/** What a banner does when used. Action and reply say whether the phone did it. */
export interface BannerHandlers {
  open?: () => void
  action?: (actionId: string) => Promise<boolean>
  reply?: (text: string) => Promise<boolean>
}

/**
 * Phone notifications and CalmOS's own notices as cards in the top right
 * corner, in one window of their own. The window shows without focus and
 * sizes itself to the cards, so it covers nothing else.
 */
export class Banners {
  /** Wayland lets no window place itself, so banners there stay with the system's notifications. */
  readonly supported = !isWayland()
  private win: BrowserWindow | null = null
  private ready = false
  private queue: PushEvent[] = []
  private handlers = new Map<string, BannerHandlers>()
  private idleTimer: ReturnType<typeof setTimeout> | null = null

  show(banner: Banner, handlers: BannerHandlers = {}) {
    this.handlers.set(banner.id, handlers)
    this.send({ type: 'banner', banner })
  }

  remove(id: string) {
    if (this.handlers.delete(id)) this.send({ type: 'bannerGone', id })
  }

  async do(id: string, what: BannerDo): Promise<boolean> {
    const handlers = this.handlers.get(id)
    switch (what.type) {
      case 'open':
        this.handlers.delete(id)
        handlers?.open?.()
        return true
      case 'close':
        this.handlers.delete(id)
        return true
      case 'action':
        return (await handlers?.action?.(what.actionId)) ?? false
      case 'reply':
        return (await handlers?.reply?.(what.text)) ?? false
    }
  }

  /** The window follows its cards: placed on the pointer's display when it appears, hidden when empty. */
  setHeight(height: number) {
    const win = this.win
    if (!win || win.isDestroyed()) return
    if (height <= 0) {
      this.focus(false)
      win.hide()
      this.idleTimer ??= setTimeout(() => {
        this.idleTimer = null
        if (!win.isDestroyed() && !win.isVisible()) win.destroy()
      }, IDLE_CLOSE_MS)
      return
    }
    if (win.isVisible()) win.setBounds({ ...win.getBounds(), height: Math.round(height) })
    else {
      placeBanners(win, height)
      win.showInactive()
    }
  }

  focus(on: boolean) {
    const win = this.win
    if (!win || win.isDestroyed()) return
    if (on) {
      if (process.platform !== 'linux') win.setFocusable(true)
      win.focus()
      return
    }
    if (process.platform === 'linux') return
    win.setFocusable(false)
    // Giving up focus alone leaves the window holding the keyboard; showing it
    // again without focus hands the keyboard back to the app in front.
    if (win.isFocused() && win.isVisible()) {
      win.hide()
      win.showInactive()
    }
  }

  private send(event: PushEvent) {
    if (this.idleTimer) clearTimeout(this.idleTimer)
    this.idleTimer = null
    if (!this.win || this.win.isDestroyed()) {
      const win = createBannerWindow()
      this.win = win
      this.ready = false
      win.webContents.once('did-finish-load', () => {
        this.ready = true
        for (const queued of this.queue.splice(0)) win.webContents.send('push', queued)
      })
    }
    if (this.ready) this.win.webContents.send('push', event)
    else this.queue.push(event)
  }
}
