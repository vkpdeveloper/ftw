import { turnedSize, type Size, type Turn } from '../../shared/mirrorframe'
import { fitInside, RECORD_BITRATE, RECORD_FPS, RECORD_SLICE_MS, recordSize, type RecordingType } from '../../shared/recording'

/** Where the recording's parts go, in order; main writes them to disk. */
export interface RecordingSink {
  chunk(bytes: Uint8Array): Promise<boolean>
}

/**
 * A video of the phone's screen picture, not the frame round it. Each decoded
 * picture is drawn, upright as shown, onto a canvas of its own that keeps one
 * size for the whole recording: a sharper or softer stream is scaled to it,
 * and a phone that turns is fitted inside with dark bars. When no picture
 * comes (the screen is off or hidden) the last one simply holds. The canvas
 * is captured and recorded with MediaRecorder; its parts go to [sink] every
 * second, so a long recording never sits in memory.
 *
 * Sound: pass the phone's audio track when starting, and it is recorded with
 * the picture. A recorder can't take a track once it has started, so a track
 * that comes later is for the next recording.
 */
export class ScreenRecorder {
  readonly size: Size
  readonly startedAt = Date.now()
  private canvas = document.createElement('canvas')
  private ctx: CanvasRenderingContext2D
  private recorder: MediaRecorder
  private chain: Promise<unknown> = Promise.resolve()
  private stopped: Promise<void>
  private ok = true

  /** Throws when this computer can't record [type]; the caller says so. */
  constructor(
    shown: Size,
    type: RecordingType,
    private sink: RecordingSink,
    onFail: () => void,
    audio: MediaStreamTrack | null = null,
  ) {
    this.size = recordSize(shown)
    this.canvas.width = this.size.width
    this.canvas.height = this.size.height
    const ctx = this.canvas.getContext('2d', { alpha: false })
    if (!ctx) throw new Error('No canvas')
    this.ctx = ctx
    ctx.fillStyle = '#000'
    ctx.fillRect(0, 0, this.size.width, this.size.height)
    const stream = this.canvas.captureStream(RECORD_FPS)
    if (audio && type.audio && audio.readyState === 'live') stream.addTrack(audio)
    this.recorder = new MediaRecorder(stream, {
      mimeType: type.mime,
      videoBitsPerSecond: RECORD_BITRATE,
      ...(type.audio ? { audioBitsPerSecond: 128_000 } : {}),
    })
    this.recorder.ondataavailable = (e) => {
      const blob = e.data
      if (!blob || blob.size === 0) return
      // Parts go one after another, never two at once, so they land in order.
      this.chain = this.chain.then(async () => {
        if (!this.ok) return
        const sent = await this.sink.chunk(new Uint8Array(await blob.arrayBuffer())).catch(() => false)
        if (!sent && this.ok) {
          this.ok = false
          onFail()
        }
      })
    }
    this.stopped = new Promise((resolve) => {
      this.recorder.onstop = () => resolve()
    })
    this.recorder.onerror = () => {
      if (!this.ok) return
      this.ok = false
      onFail()
    }
    this.recorder.start(RECORD_SLICE_MS)
  }

  /** Every part written so far went to disk. */
  get healthy(): boolean {
    return this.ok
  }

  /** The picture as it is now on [source], turned by [turn] as the window shows it. */
  draw(source: HTMLCanvasElement, turn: Turn) {
    if (source.width < 2 || source.height < 2) return
    const ctx = this.ctx
    const shown = turnedSize({ width: source.width, height: source.height }, turn)
    const to = fitInside(shown, this.size)
    ctx.save()
    if (to.x > 0.5 || to.y > 0.5) {
      ctx.fillStyle = '#000'
      ctx.fillRect(0, 0, this.size.width, this.size.height)
    }
    ctx.imageSmoothingEnabled = true
    ctx.imageSmoothingQuality = 'high'
    ctx.translate(to.x + to.width / 2, to.y + to.height / 2)
    if (turn) ctx.rotate((turn * Math.PI) / 180)
    const quarter = turn === 90 || turn === 270
    const w = quarter ? to.height : to.width
    const h = quarter ? to.width : to.height
    ctx.drawImage(source, -w / 2, -h / 2, w, h)
    ctx.restore()
  }

  /** Stops, and resolves once the last part has gone to the sink. */
  async stop(): Promise<void> {
    if (this.recorder.state !== 'inactive') {
      try {
        this.recorder.stop()
      } catch {}
    }
    // A recorder that broke may never say it stopped; what it gave is kept all the same.
    await Promise.race([this.stopped, new Promise((resolve) => setTimeout(resolve, 3000))])
    // The last part arrives before onstop, so it is in the chain by now.
    await this.chain
    for (const track of this.recorder.stream.getVideoTracks()) track.stop()
  }
}
