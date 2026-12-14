import { describe, expect, test } from 'bun:test'
import { EventEmitter } from 'node:events'
import { mkdirSync, mkdtempSync, symlinkSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { PassThrough, Writable } from 'node:stream'
import { ffmpegArgs, findLoopbacks, frameSize, LOOPBACK_LABEL, LoopbackFeed, pickLoopback, queueLimit, rotationFilter } from '../src/main/vcam'

/** A /sys/class/video4linux with one real camera and two loopback ones. */
function fakeSys() {
  const root = mkdtempSync(join(tmpdir(), 'v4l-'))
  const add = (entry: string, under: string, name: string) => {
    const real = join(root, 'devices', under, 'video4linux', entry)
    mkdirSync(real, { recursive: true })
    writeFileSync(join(real, 'name'), `${name}\n`)
    mkdirSync(join(root, 'class'), { recursive: true })
    // A junction on Windows needs no admin rights; Linux ignores the type.
    symlinkSync(real, join(root, 'class', entry), 'junction')
  }
  add('video0', 'pci0000/usb1', 'Integrated Camera')
  add('video12', 'virtual', 'Other loopback')
  add('video10', 'virtual', LOOPBACK_LABEL)
  return join(root, 'class')
}

describe('loopback devices', () => {
  test('only virtual devices count, in number order', () => {
    expect(findLoopbacks(fakeSys(), '/dev')).toEqual([
      { path: '/dev/video10', name: LOOPBACK_LABEL },
      { path: '/dev/video12', name: 'Other loopback' },
    ])
  })

  test('a missing video4linux means none', () => {
    expect(findLoopbacks('/nowhere/at/all')).toEqual([])
  })

  test("CalmOS's own device wins, then any other", () => {
    expect(pickLoopback([{ path: '/dev/video3', name: 'OBS Virtual Camera' }, { path: '/dev/video10', name: LOOPBACK_LABEL }])?.path).toBe('/dev/video10')
    expect(pickLoopback([{ path: '/dev/video3', name: 'OBS Virtual Camera' }])?.path).toBe('/dev/video3')
    expect(pickLoopback([])).toBeNull()
  })
})

describe('ffmpeg', () => {
  test('the output is always landscape and even', () => {
    expect(frameSize(720, 1280)).toEqual({ width: 1280, height: 720 })
    expect(frameSize(1280, 720)).toEqual({ width: 1280, height: 720 })
    expect(frameSize(961, 541)).toEqual({ width: 962, height: 542 })
  })

  test('rotation filters turn the picture clockwise', () => {
    expect(rotationFilter(0)).toBeNull()
    expect(rotationFilter(90)).toBe('transpose=clock')
    expect(rotationFilter(180)).toBe('hflip,vflip')
    expect(rotationFilter(270)).toBe('transpose=cclock')
    expect(rotationFilter(-90)).toBe('transpose=cclock')
    expect(rotationFilter(360)).toBeNull()
  })

  test('arguments read H.264 from stdin and letterbox into the size', () => {
    const args = ffmpegArgs('/dev/video10', 90, { width: 1280, height: 720 })
    expect(args.slice(args.indexOf('-i'), args.indexOf('-i') + 2)).toEqual(['-i', 'pipe:0'])
    expect(args[args.indexOf('-vf') + 1]).toBe('transpose=clock,scale=1280:720:force_original_aspect_ratio=decrease,pad=1280:720:(ow-iw)/2:(oh-ih)/2,format=yuv420p')
    expect(args.slice(-3)).toEqual(['-f', 'v4l2', '/dev/video10'])
  })
})

/** A stand-in for ffmpeg that keeps what it was given. */
function fakeRun() {
  const runs: { args: string[]; input: Buffer[]; killed: boolean; proc: EventEmitter }[] = []
  const run = ((_cmd: string, args: string[]) => {
    const proc = new EventEmitter() as EventEmitter & { stdin: PassThrough; stderr: PassThrough; kill: () => void }
    const entry = { args, input: [] as Buffer[], killed: false, proc }
    proc.stdin = new PassThrough()
    proc.stderr = new PassThrough()
    proc.stdin.on('data', (chunk: Buffer) => entry.input.push(chunk))
    proc.kill = () => {
      entry.killed = true
    }
    runs.push(entry)
    return proc
  }) as never
  return { run, runs }
}

const SPS_PPS = new Uint8Array([0, 0, 0, 1, 0x67, 0x42, 0xc0, 0x1f, 0, 0, 0, 1, 0x68, 0xce, 0x3c, 0x80])
const KEY = new Uint8Array([0, 0, 0, 1, 0x65, 0x88, 0x84])
const DELTA = new Uint8Array([0, 0, 0, 1, 0x41, 0x9a])
const unit = (data: Uint8Array, key: boolean, config = false) => ({ data, key, config, ptsUs: 0 })

describe('feed', () => {
  test('starts on the first key frame with the parameter sets in front', async () => {
    const { run, runs } = fakeRun()
    const feed = new LoopbackFeed('/dev/video10', { width: 1280, height: 720 }, () => {}, 'v4l2', run)
    feed.push(unit(DELTA, false))
    expect(runs.length).toBe(0)
    feed.push(unit(SPS_PPS, false, true))
    expect(runs.length).toBe(0)
    feed.push(unit(KEY, true))
    feed.push(unit(DELTA, false))
    await Bun.sleep(5)
    expect(runs.length).toBe(1)
    expect(Buffer.concat(runs[0].input)).toEqual(Buffer.concat([SPS_PPS, KEY, DELTA]))
  })

  test('turning the phone starts ffmpeg again at the next key frame, with the new filter', async () => {
    const { run, runs } = fakeRun()
    const feed = new LoopbackFeed('/dev/video10', { width: 1280, height: 720 }, () => {}, 'v4l2', run)
    feed.push(unit(SPS_PPS, false, true))
    feed.push(unit(KEY, true))
    feed.setRotation(90)
    expect(runs[0].killed).toBe(true)
    feed.push(unit(DELTA, false))
    expect(runs.length).toBe(1)
    feed.push(unit(KEY, true))
    expect(runs.length).toBe(2)
    expect(runs[1].args[runs[1].args.indexOf('-vf') + 1].startsWith('transpose=clock,')).toBe(true)
  })

  test('waiting for a key frame asks the phone for one, at most once a second', () => {
    const { run, runs } = fakeRun()
    const feed = new LoopbackFeed('/dev/video10', { width: 1280, height: 720 }, () => {}, 'v4l2', run)
    let now = 10_000
    let asks = 0
    feed.now = () => now
    feed.onKeyWanted = () => asks++
    feed.push(unit(SPS_PPS, false, true))
    expect(asks).toBe(0)
    feed.push(unit(DELTA, false))
    feed.push(unit(DELTA, false))
    expect(asks).toBe(1)
    now += 1000
    feed.push(unit(DELTA, false))
    expect(asks).toBe(2)
    feed.push(unit(KEY, true))
    feed.push(unit(DELTA, false))
    now += 5000
    feed.push(unit(DELTA, false))
    // Running and fed: nothing to ask for.
    expect(asks).toBe(2)
    // Turned: ffmpeg starts again at the next key frame, which is asked for.
    feed.setRotation(90)
    feed.push(unit(DELTA, false))
    expect(asks).toBe(3)
    expect(runs.length).toBe(1)
  })

  test('ffmpeg quitting on its own is reported, a stop is not', () => {
    const { run, runs } = fakeRun()
    const failures: string[] = []
    const feed = new LoopbackFeed('/dev/video10', { width: 1280, height: 720 }, (m) => failures.push(m), 'v4l2', run)
    feed.push(unit(SPS_PPS, false, true))
    feed.push(unit(KEY, true))
    runs[0].proc.emit('error', Object.assign(new Error('spawn ffmpeg ENOENT'), { code: 'ENOENT' }))
    expect(failures).toEqual(['ffmpeg is not installed.'])
    feed.push(unit(KEY, true))
    feed.stop()
    runs[1].proc.emit('exit', 0)
    expect(failures.length).toBe(1)
  })

  test('a slow ffmpeg gets a quarter megabyte or two key frames queued, then frames skip to the next key frame', () => {
    expect(queueLimit(0)).toBe(256 * 1024)
    expect(queueLimit(200_000)).toBe(400_000)
    const stdin = new Writable({ highWaterMark: 64 * 1024 * 1024, write: () => {} })
    const run = (() => {
      const proc = new EventEmitter() as EventEmitter & { stdin: Writable; stderr: PassThrough; kill: () => void }
      proc.stdin = stdin
      proc.stderr = new PassThrough()
      proc.kill = () => {}
      return proc
    }) as never
    const feed = new LoopbackFeed('/dev/video10', { width: 1280, height: 720 }, () => {}, 'v4l2', run)
    const big = new Uint8Array(100_000)
    feed.push(unit(SPS_PPS, false, true))
    feed.push(unit(KEY, true))
    const start = stdin.writableLength
    for (let i = 0; i < 3; i++) feed.push(unit(big, false))
    expect(stdin.writableLength).toBe(start + 300_000)
    feed.push(unit(big, false))
    feed.push(unit(DELTA, false))
    expect(stdin.writableLength).toBe(start + 300_000)
    feed.push(unit(KEY, true))
    expect(stdin.writableLength).toBe(start + 300_000 + SPS_PPS.length + KEY.length)
  })
})

