import { BrowserWindow, clipboard, ClipboardItem, nativeImage, shell } from 'electron'
import { basename, extname } from 'node:path'
import { LIVE_ACK_EVERY, PeerError, type Peer, type Wire } from '../core/peer'
import type { CameraShotOutcome, PushEvent, RequestOutcome } from '../shared/bridge'
import type { UsageFeature, UsageSource } from '../shared/analytics'
import type { CameraShot, CameraStarted, CameraState, FileOffer, RequestParams } from '../shared/protocol'
import { AccessUnitAssembler } from '../shared/video'
import type { Transfers } from './files'
import { saveFolderNow } from './savefolder'
import { frameSize, LoopbackFeed, loopbackTarget, virtualCameraStatus } from './vcam'
import { createCameraWindow } from './windows'

/** What the camera needs from the rest of the main process. */
export interface CameraHost {
  peer(): Peer | null
  transfers: Transfers
  notice(title: string, body: string, onClick?: () => void, openLabel?: string): void
  copyFiles(files: string[]): Promise<boolean>
  used(feature: UsageFeature, source: UsageSource): void
}

/** The phone waits up to 5 minutes for the person; this leaves room for the file to arrive. */
const SHOT_TIMEOUT_MS = 6 * 60_000
/** The phone asks first, so starting can take a while. */
const START_TIMEOUT_MS = 90_000

interface Live {
  peer: Peer
  stream: number
  size: { width: number; height: number }
  rotation: number
  /** The phone sends a key frame when asked (camera.key); its own come only every few seconds. */
  keyFrames: boolean
}

/**
 * The file a photo or scan is saved as: the phone's name, but always ending in
 * the type the computer asked for, so a capture can only ever land in
 * the save folder as a JPEG or a PDF. Null for any other type.
 */
export function captureFile(mode: 'photo' | 'document', shot: Pick<CameraShot, 'name' | 'mime'>): { name: string; mime: string } | null {
  const ext = shot.mime === 'image/jpeg' ? '.jpg' : shot.mime === 'application/pdf' && mode === 'document' ? '.pdf' : null
  if (!ext) return null
  const raw = basename(typeof shot.name === 'string' ? shot.name : '')
  const stem = raw.slice(0, raw.length - extname(raw).length).replace(/[^\p{L}\p{N} ._-]/gu, '_').replace(/^[.\s]+/, '').slice(0, 80).trim()
  return { name: `${stem || (mode === 'document' ? 'Scan' : 'Photo')}${ext}`, mime: shot.mime }
}

function failure(error: unknown): { ok: false; code: string; msg: string } {
  if (error instanceof PeerError) return { ok: false, code: error.code, msg: error.message }
  return { ok: false, code: 'failed', msg: 'Something went wrong' }
}

/** Photos and scans taken on the phone from here, and the phone as a live camera. */
export class PhoneCamera {
  private win: BrowserWindow | null = null
  private live: Live | null = null
  private assembler = new AccessUnitAssembler()
  private feed: LoopbackFeed | null = null
  /** The person turned on the camera for meeting apps in this window. */
  private virtualOn = false
  /** The phone the last camera.start went to, so a stop reaches it even if another phone is in front now. */
  private asked: Peer | null = null
  /** The phone a camera.start waits on, while it asks there. */
  private starting: Peer | null = null

  constructor(private readonly host: CameraHost) {}

  /** Whether [peer] is starting or streaming the live camera, which a route change would end. */
  busyWith(peer: Peer): boolean {
    return this.live?.peer === peer || this.starting === peer
  }

  owns(win: BrowserWindow | null): boolean {
    return !!win && win === this.win
  }

  open() {
    if (this.win && !this.win.isDestroyed()) {
      this.win.focus()
      return
    }
    const win = createCameraWindow()
    this.win = win
    win.on('closed', () => {
      if (this.win === win) this.win = null
      this.virtualOn = false
      this.end()
    })
  }

  async shot(mode: 'photo' | 'document', source: UsageSource): Promise<CameraShotOutcome> {
    if (mode !== 'photo' && mode !== 'document') return { ok: false, code: 'failed', msg: 'Unknown mode' }
    const peer = this.host.peer()
    if (!peer) return { ok: false, code: 'failed', msg: 'Phone is not connected' }
    this.host.used(mode === 'document' ? 'camera_scan' : 'camera_photo', source)
    let shot: CameraShot
    try {
      const { t: _t, re: _re, ...data } = await peer.request('camera.capture', { mode }, { timeoutMs: SHOT_TIMEOUT_MS })
      shot = data as unknown as CameraShot
    } catch (error) {
      return failure(error)
    }
    if (typeof shot.stream !== 'number') return { ok: false, code: 'failed', msg: 'It did not arrive from the phone' }
    const file = captureFile(mode, shot)
    if (!file) {
      // Taken so the bytes already here are dropped, then stopped.
      peer.acceptStream(shot.stream, { data: () => {}, end: () => {} })
      peer.cancelIncoming(shot.stream)
      return { ok: false, code: 'failed', msg: 'The phone sent something other than a photo or scan' }
    }
    const offer: FileOffer = { stream: shot.stream, name: file.name, size: shot.size, mime: file.mime }
    const path = await this.host.transfers.receive(peer, offer)
    if (!path) return { ok: false, code: 'failed', msg: 'It did not arrive from the phone' }
    let copied: 'image' | 'file' | null = null
    if (file.mime === 'image/jpeg') {
      const image = nativeImage.createFromPath(path)
      if (!image.isEmpty()) {
        await clipboard.write([new ClipboardItem({ 'image/png': new Blob([new Uint8Array(image.toPNG())], { type: 'image/png' }) })])
        copied = 'image'
      }
    } else if (await this.host.copyFiles([path]).catch(() => false)) {
      copied = 'file'
    }
    const what = mode === 'document' ? (shot.pages && shot.pages > 1 ? `${shot.pages}-page scan` : 'Scan') : 'Photo'
    const folder = saveFolderNow().label
    const body = copied === 'image' ? `Paste it anywhere. It is in ${folder} too.` : copied === 'file' ? `In ${folder}, and copied to paste into a folder.` : `In ${folder}`
    this.host.notice(copied === 'image' ? `${what} copied` : `${what} saved`, body, () => shell.showItemInFolder(path), 'Show')
    return { ok: true, name: basename(path), path, copied }
  }

  /** camera.start from the camera window; frames go back to that window. */
  async start(params: RequestParams<'camera.start'>, source: UsageSource): Promise<RequestOutcome<'camera.start'>> {
    const peer = this.host.peer()
    if (!peer) return { ok: false, code: 'failed', msg: 'Phone is not connected' }
    this.host.used('camera_live', source)
    if (this.live) this.end()
    const wanted: RequestParams<'camera.start'> = { facing: params?.facing === 'front' ? 'front' : 'back' }
    if (typeof params?.maxSize === 'number' && Number.isFinite(params.maxSize)) wanted.maxSize = Math.round(params.maxSize)
    this.asked = peer
    let started: CameraStarted
    this.starting = peer
    try {
      const { t: _t, re: _re, ...data } = await peer.request('camera.start', wanted, { timeoutMs: START_TIMEOUT_MS })
      started = data as unknown as CameraStarted
    } catch (error) {
      return failure(error)
    } finally {
      if (this.starting === peer) this.starting = null
    }
    if (!this.win || this.win.isDestroyed()) {
      // The window closed while the phone asked.
      peer.cancelIncoming(started.stream)
      peer.send({ t: 'camera.stop' })
      return { ok: false, code: 'failed', msg: 'The camera window is closed' }
    }
    const live: Live = { peer, stream: started.stream, size: frameSize(started.width, started.height), rotation: started.rotation, keyFrames: started.keyFrames === true }
    this.live = live
    this.assembler = new AccessUnitAssembler()
    peer.acceptStream(
      started.stream,
      {
        data: (chunk) => {
          if (this.live !== live) return
          const bytes = new Uint8Array(chunk)
          this.push({ type: 'video', chunk: bytes })
          // Whole frames are only put together here while meeting apps get them.
          const feed = this.feed
          if (feed) for (const unit of this.assembler.push(bytes)) feed.push(unit)
        },
        end: () => {
          if (this.live !== live) return
          this.live = null
          this.stopFeed()
          this.push({ type: 'videoStop' })
        },
      },
      { ackEvery: LIVE_ACK_EVERY },
    )
    if (this.virtualOn) this.startFeed()
    return { ok: true, data: started }
  }

  /** camera.state and camera.stop from the phone; only the phone whose camera this window shows counts. */
  onMessage(peer: Peer | null, message: Wire) {
    if (!peer || (this.live ? this.live.peer !== peer : this.asked !== peer)) return
    if (message.t === 'camera.state') {
      const state = message as unknown as CameraState
      if (this.live && typeof state.rotation === 'number') {
        this.live.rotation = state.rotation
        this.feed?.setRotation(state.rotation)
      }
      const { t: _t, ...fields } = message
      this.push({ type: 'cameraState', state: fields as unknown as CameraState })
      return
    }
    if (message.t === 'camera.stop') {
      const live = this.live
      this.live = null
      this.stopFeed()
      if (live) live.peer.cancelIncoming(live.stream)
      this.push({ type: 'videoStop' })
    }
  }

  status() {
    return virtualCameraStatus()
  }

  async setVirtual(on: boolean): Promise<{ on: boolean; error?: string }> {
    if (!on) {
      this.virtualOn = false
      this.stopFeed()
      return { on: false }
    }
    const status = await virtualCameraStatus()
    if (!status.ready) return { on: false, error: status.reason ?? 'Set up the loopback camera first.' }
    this.virtualOn = true
    if (this.live && !this.feed) this.startFeed()
    return { on: true }
  }

  private startFeed() {
    const live = this.live
    const target = loopbackTarget()
    if (!live || !target) return
    const feed = new LoopbackFeed(target, live.size, (message) => {
      if (this.feed !== feed) return
      this.feed = null
      this.virtualOn = false
      this.push({ type: 'virtualCamera', on: false, error: message })
    })
    feed.setRotation(live.rotation)
    if (live.keyFrames) feed.onKeyWanted = () => void live.peer.request('camera.key', {}).catch(() => {})
    this.assembler = new AccessUnitAssembler()
    this.feed = feed
  }

  private stopFeed() {
    this.feed?.stop()
    this.feed = null
  }

  /** Stops the live camera, and tells the phone to stop asking or streaming. */
  private end() {
    const live = this.live
    this.live = null
    this.stopFeed()
    if (live) live.peer.cancelIncoming(live.stream)
    const phone = live?.peer ?? this.asked ?? this.host.peer()
    phone?.send({ t: 'camera.stop' })
    this.asked = null
  }

  private push(event: PushEvent) {
    const win = this.win
    if (win && !win.isDestroyed()) win.webContents.send('push', event)
  }
}
