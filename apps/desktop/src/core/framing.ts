import { MAX_MESSAGE } from './noise'

/** 2-byte big-endian length, then the Noise message. */
export function encodeFrame(message: Buffer): Buffer {
  if (message.length > MAX_MESSAGE) throw new Error(`frame too long: ${message.length}`)
  const header = Buffer.alloc(2)
  header.writeUInt16BE(message.length)
  return Buffer.concat([header, message])
}

/**
 * Collects TCP bytes and hands out whole frames. Frames that sit inside one
 * read are handed out as views of it, with no copy; only a frame split across
 * reads is put together. A socket gives each read its own buffer, so a view
 * stays valid.
 */
export class FrameReader {
  /** A split header or frame, header included. */
  private held: Buffer | null = null
  private heldBytes = 0

  push(chunk: Buffer): Buffer[] {
    const frames: Buffer[] = []
    let offset = 0
    while (offset < chunk.length) {
      if (this.held) {
        const take = Math.min(this.held.length - this.heldBytes, chunk.length - offset)
        chunk.copy(this.held, this.heldBytes, offset, offset + take)
        this.heldBytes += take
        offset += take
        if (this.heldBytes < this.held.length) break
        if (this.held.length === 2) {
          const length = this.held.readUInt16BE(0)
          if (length) {
            const frame = Buffer.allocUnsafe(2 + length)
            this.held.copy(frame, 0)
            this.held = frame
            continue
          }
        }
        frames.push(this.held.subarray(2))
        this.held = null
        this.heldBytes = 0
        continue
      }
      if (chunk.length - offset < 2) {
        this.held = Buffer.allocUnsafe(2)
        this.heldBytes = chunk.copy(this.held, 0, offset)
        break
      }
      const end = offset + 2 + chunk.readUInt16BE(offset)
      if (end > chunk.length) {
        this.held = Buffer.allocUnsafe(end - offset)
        this.heldBytes = chunk.copy(this.held, 0, offset)
        break
      }
      frames.push(chunk.subarray(offset + 2, end))
      offset = end
    }
    return frames
  }
}
