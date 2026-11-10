import { MAX_MESSAGE } from './noise'

/** 2-byte big-endian length, then the Noise message. */
export function encodeFrame(message: Buffer): Buffer {
  if (message.length > MAX_MESSAGE) throw new Error(`frame too long: ${message.length}`)
  const header = Buffer.alloc(2)
  header.writeUInt16BE(message.length)
  return Buffer.concat([header, message])
}

/** Collects TCP bytes and hands out whole frames. */
export class FrameReader {
  private buffer: Buffer = Buffer.alloc(0)

  push(chunk: Buffer): Buffer[] {
    this.buffer = this.buffer.length ? Buffer.concat([this.buffer, chunk]) : chunk
    const frames: Buffer[] = []
    while (this.buffer.length >= 2) {
      const length = this.buffer.readUInt16BE(0)
      if (this.buffer.length < 2 + length) break
      frames.push(Buffer.from(this.buffer.subarray(2, 2 + length)))
      this.buffer = this.buffer.subarray(2 + length)
    }
    return frames
  }
}
