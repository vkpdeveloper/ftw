import type { BrowserWindow } from 'electron'
import type { Peer } from '../core/peer'
import type { PushEvent } from '../shared/bridge'
import { AUDIO_ACK_EVERY, parseAudioState } from '../shared/mirroraudio'

/**
 * The phone's sound for the phone screen window: takes the stream each
 * `screen.audio` names and passes its chunks, and what the phone says about
 * the sound, to the window. One stream at a time, from the phone whose
 * screen the window shows.
 */
export class MirrorSound {
  private stream: number | null = null
  private peer: Peer | null = null

  constructor(private readonly push: (event: PushEvent, win: BrowserWindow | null) => void) {}

  /** The phone's `screen.audio`, for the share [win] shows. Call while handling it, so the stream is taken before its chunks. */
  onEvent(peer: Peer, message: unknown, win: BrowserWindow | null) {
    const state = parseAudioState(message)
    if (!state) return
    this.drop()
    if (state.on && state.stream !== undefined && win && !win.isDestroyed()) {
      const stream = state.stream
      this.stream = stream
      this.peer = peer
      peer.acceptStream(
        stream,
        {
          data: (chunk) => this.push({ type: 'audio', chunk: new Uint8Array(chunk) }, win),
          end: () => {
            if (this.stream === stream) this.stream = null
          },
        },
        { ackEvery: AUDIO_ACK_EVERY },
      )
    }
    const { stream: _stream, ...rest } = state
    this.push({ type: 'audioState', ...rest }, win)
  }

  /** The share ended or the window closed: lets go of the stream, telling the phone when it still runs. */
  drop() {
    const { stream, peer } = this
    this.stream = null
    this.peer = null
    if (stream !== null) peer?.cancelIncoming(stream)
  }
}
