// Times the companion's encryption with the code the desktop runs
// (src/core/noise.ts): one transport frame sealed and opened at each size,
// and a whole Noise_XX handshake. Same on every route, the relay included.
//   bun bench/noise-bench.ts
import { randomBytes } from 'node:crypto'
import { PROLOGUE } from '../src/core/channel'
import { CipherState, generateKeyPair, Handshake } from '../src/core/noise'

const SIZES: [string, number, number][] = [
  ['64 B (a tap, a key)', 64, 200_000],
  ['1 KiB (a JSON message)', 1024, 100_000],
  ['16 KiB', 16 * 1024, 20_000],
  ['64 KiB (largest frame: video, files)', 65_535 - 16, 5_000],
]

const us = (ms: number) => (ms * 1000).toFixed(2)

console.log('| Frame | Seal | Open | Seal throughput |')
console.log('|---|---|---|---|')
for (const [label, size, n] of SIZES) {
  const key = randomBytes(32)
  const sender = new CipherState(key)
  const receiver = new CipherState(key)
  const plain = randomBytes(size)
  const frames: Buffer[] = new Array(n)
  // Warm up the cipher and the JIT on a separate pair.
  const warm = new CipherState(randomBytes(32))
  for (let i = 0; i < 2000; i++) warm.encryptFrame(plain)

  let t = performance.now()
  for (let i = 0; i < n; i++) frames[i] = sender.encryptFrame(plain)
  const seal = (performance.now() - t) / n
  t = performance.now()
  for (let i = 0; i < n; i++) receiver.decryptWithAd(Buffer.alloc(0), frames[i]!.subarray(2))
  const open = (performance.now() - t) / n
  const gbps = (size * 8) / (seal / 1000) / 1e9
  console.log(`| ${label} | ${us(seal)} µs | ${us(open)} µs | ${gbps.toFixed(1)} Gbit/s |`)
}

const phone = generateKeyPair()
const computer = generateKeyPair()
const runs = 2000
let t = performance.now()
for (let i = 0; i < runs; i++) {
  const initiator = new Handshake(true, computer, PROLOGUE)
  const responder = new Handshake(false, phone, PROLOGUE)
  responder.readMessage(initiator.writeMessage(Buffer.alloc(0)))
  initiator.readMessage(responder.writeMessage(Buffer.alloc(0)))
  responder.readMessage(initiator.writeMessage(Buffer.alloc(0)))
  initiator.finish()
  responder.finish()
}
const handshake = (performance.now() - t) / runs
console.log(`\nWhole XX handshake, both sides in one process: ${us(handshake)} µs (about ${us(handshake / 2)} µs a side)`)
