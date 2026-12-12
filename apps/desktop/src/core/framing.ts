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
  /** The start of a frame split across reads, header included. */
  private held: Buffer[] = []
  private heldBytes = 0

  push(chunk: Buffer): Buffer[] {
    const frames: Buffer[] = []
    let data = chunk
    if (this.heldBytes) {
      // Just enough of the new read to finish the split frame.
      let need = Infinity
      if (this.heldBytes >= 2) need = 2 + this.held[0].readUInt16BE(0) - this.heldBytes
      else if (data.length) need = 2 + ((this.held[0][0] << 8) | data[0]) - 1
      if (need > data.length) {
        this.hold(data)
        return frames
      }
      const whole = Buffer.concat([...this.held, data.subarray(0, need)])
      this.held = []
      this.heldBytes = 0
      frames.push(whole.subarray(2))
      data = data.subarray(need)
    }
    let offset = 0
    while (data.length - offset >= 2) {
      const end = offset + 2 + data.readUInt16BE(offset)
      if (end > data.length) break
      frames.push(data.subarray(offset + 2, end))
      offset = end
    }
    if (offset < data.length) this.hold(data.subarray(offset))
    return frames
  }

  private hold(part: Buffer) {
    if (!part.length) return
    this.held.push(part)
    this.heldBytes += part.length
    // The header is read from the first part: never leave it split.
    if (this.held.length > 1 && this.held[0].length < 2) this.held = [Buffer.concat(this.held)]
  }
}
