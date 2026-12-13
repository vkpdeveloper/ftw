import type { BrowserWindow, Menu } from 'electron'
import type { BannerDisplay } from '../shared/banners'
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
  /** The phone app it came from, so its menu can stop that app's banners. */
  app?: { pkg: string; name: string }
}

/**
 * Phone notifications and CalmOS's own notices as cards in the top or bottom
 * right corner, on the display with the pointer or the main display ([place]), in one window of their own. The window shows without focus,
 * sizes itself to the cards and lets clicks through around them, so it
 * covers nothing else.
 */
export class Banners {
  /** Wayland lets no window place itself, so banners there stay with the system's notifications. */
  readonly supported = !isWayland()
  private win: BrowserWindow | null = null
  private ready = false
  private queue: PushEvent[] = []
  /** Oldest first: a banner shown again moves to the end. */
  private handlers = new Map<string, BannerHandlers>()
  /** Banners whose notification takes a typed reply. */
  private replyable = new Set<string>()
  private idleTimer: ReturnType<typeof setTimeout> | null = null

  constructor(private readonly place: () => { bottom: boolean; display: BannerDisplay }) {}

  show(banner: Banner, handlers: BannerHandlers = {}) {
    this.handlers.delete(banner.id)
    this.handlers.set(banner.id, handlers)
    if (banner.phone?.canReply && handlers.reply) this.replyable.add(banner.id)
    else this.replyable.delete(banner.id)
    this.send({ type: 'banner', banner })
  }

  remove(id: string) {
    this.replyable.delete(id)
    if (this.handlers.delete(id)) this.send({ type: 'bannerGone', id })
  }

  /** The newest banner on screen that takes a reply, or null. */
  latestReplyable(): string | null {
    const win = this.win
    if (!win || win.isDestroyed() || !win.isVisible()) return null
    let latest: string | null = null
    for (const id of this.handlers.keys()) if (this.replyable.has(id)) latest = id
    return latest
  }

  /** Opens [id]'s reply field and gives it the keyboard; the window asks for focus as a click on Reply does. */
  startReply(id: string) {
    this.send({ type: 'bannerReply', id })
  }

  /** The phone app a banner came from, if it came from one. */
  appOf(id: string): { pkg: string; name: string } | undefined {
    return this.handlers.get(id)?.app
  }

  /** Takes away every banner from [pkg], such as once its banners are stopped. */
  removeApp(pkg: string) {
    for (const [id, handlers] of this.handlers) if (handlers.app?.pkg === pkg) this.remove(id)
  }

  /** A right-click menu over the banners. */
  popup(menu: Menu) {
    const win = this.win
    if (!win || win.isDestroyed() || !win.isVisible()) return
    menu.popup({ window: win })
  }

  async do(id: string, what: BannerDo): Promise<boolean> {
    const handlers = this.handlers.get(id)
    switch (what.type) {
      case 'open':
        this.handlers.delete(id)
        this.replyable.delete(id)
        handlers?.open?.()
        return true
      case 'close':
        this.handlers.delete(id)
        this.replyable.delete(id)
        return true
      case 'action':
        return (await handlers?.action?.(what.actionId)) ?? false
      case 'reply':
        return (await handlers?.reply?.(what.text)) ?? false
    }
  }

  /** The window follows its cards: placed on its display when it appears, hidden when empty. */
  setHeight(height: number) {
    const win = this.win
    if (!win || win.isDestroyed()) return
    if (height <= 0) {
      this.focus(false)
      this.mouse(false)
      win.hide()
      this.idleTimer ??= setTimeout(() => {
        this.idleTimer = null
        if (!win.isDestroyed() && !win.isVisible()) win.destroy()
      }, IDLE_CLOSE_MS)
      return
    }
    const showing = win.isVisible()
    const { bottom, display } = this.place()
    placeBanners(win, height, bottom, display)
    if (!showing) win.showInactive()
  }

  /**
   * Clicks outside the cards go through to the apps below. Linux gets no
   * pointer moves while ignoring the mouse, so the window there always takes it.
   */
  mouse(on: boolean) {
    const win = this.win
    if (!win || win.isDestroyed() || process.platform === 'linux') return
    win.setIgnoreMouseEvents(!on, { forward: true })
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
      this.mouse(false)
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
