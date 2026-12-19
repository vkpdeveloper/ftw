import { describe, expect, test } from 'bun:test'
import { existsSync, mkdtempSync, readFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { FILM_FRAME_MS, FILM_LAST_MS, filmFrames, filmLayout, flipBook, imageSize, MAX_FILM_FRAMES, spread, stepCaption, wantsFilm, writeFilm } from '../src/main/mcp/devfilm'
import { isJpeg, jpegMov, jpegSize } from '../src/main/mcp/devmov'
import { DevRuns, type DevReport, type DevStep } from '../src/main/mcp/devrun'

/** A tiny JPEG header: SOI, an APP0 and a baseline start of frame of [w]×[h], then end of image. */
function fakeJpeg(w: number, h: number, fill = 0): Uint8Array {
  const app0 = [0xff, 0xe0, 0x00, 0x10, 0x4a, 0x46, 0x49, 0x46, 0x00, 0x01, 0x01, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00]
  const sof = [0xff, 0xc0, 0x00, 0x11, 0x08, h >> 8, h & 0xff, w >> 8, w & 0xff, 0x03, 1, 0x22, 0, 2, 0x11, 1, 3, 0x11, 1]
  return Uint8Array.from([0xff, 0xd8, ...app0, ...sof, fill, fill, 0xff, 0xd9])
}

const step = (tool: string, at: number, shots: string[], args: Record<string, unknown> = {}, ok = true): DevStep => ({ at, tool, args, ok, text: '', shots })

function report(steps: DevStep[], verdict: DevReport['verdict'] = 'pass'): DevReport {
  return {
    run: 'r1',
    package: 'com.example.todo',
    goal: '',
    agent: 'Claude Code',
    phone: 'Pixel',
    route: 'Wi-Fi',
    startedAt: new Date(0).toISOString(),
    endedAt: new Date(60_000).toISOString(),
    seconds: 60,
    verdict,
    summary: '',
    checks: { passed: 0, failed: 0 },
    crashes: [],
    events: [],
    steps,
    stepsLeftOut: 0,
    logs: {},
  }
}

/** Box types in order, with where each starts, at one level of [bytes] from [from] to [to]. */
function boxes(bytes: Uint8Array, from = 0, to = bytes.length): { type: string; at: number; size: number }[] {
  const out: { type: string; at: number; size: number }[] = []
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength)
  for (let at = from; at + 8 <= to; ) {
    const size = view.getUint32(at)
    out.push({ type: String.fromCharCode(...bytes.slice(at + 4, at + 8)), at, size })
    at += size
  }
  return out
}

describe('the step film', () => {
  test('one picture per screenshot, in step order, captioned with its step; missing files left out', () => {
    const r = report([
      step('open_app', 1_000, [], { app: 'com.example.todo' }),
      step('screenshot', 4_000, ['shots/0001-screenshot.jpg']),
      step('tap', 7_000, ['shots/0002-tap.jpg', 'shots/0003-tap.jpg'], { text: 'Sign in' }, false),
      step('screenshot', 65_000, ['shots/0004-screenshot.jpg']),
    ])
    const frames = filmFrames(r, '/run', (p) => !p.endsWith('0003-tap.jpg'))
    expect(frames.map((f) => f.shot)).toEqual(['shots/0001-screenshot.jpg', 'shots/0002-tap.jpg', 'shots/0004-screenshot.jpg'])
    expect(frames[0]?.path).toBe(join('/run', 'shots/0001-screenshot.jpg'))
    expect(frames.map((f) => f.title)).toEqual(['Step 2 of 4 · 0:04', 'Step 3 of 4 · 0:07', 'Step 4 of 4 · 1:05'])
    expect(frames[1]?.text).toBe('tap "Sign in" (failed)')
    // One second each, the last a little longer.
    expect(frames.map((f) => f.ms)).toEqual([FILM_FRAME_MS, FILM_FRAME_MS, FILM_LAST_MS])
  })

  test('captions cut long arguments', () => {
    const long = stepCaption(step('swipe', 0, [], { from: [1, 2], to: [3, 4], speed: 'x'.repeat(200) }), 0, 1, 0)
    expect(long.text.length).toBeLessThan(110)
    expect(long.text.endsWith('…')).toBe(true)
    expect(stepCaption(step('back', 0, []), 0, 1, 0).text).toBe('back')
  })

  test('a long run keeps its first and last pictures and an even spread', () => {
    const items = Array.from({ length: 1000 }, (_, i) => i)
    const kept = spread(items, MAX_FILM_FRAMES)
    expect(kept.length).toBe(MAX_FILM_FRAMES)
    expect(kept[0]).toBe(0)
    expect(kept.at(-1)).toBe(999)
    expect([...kept].sort((a, b) => a - b)).toEqual(kept)
    expect(spread([1, 2, 3], 10)).toEqual([1, 2, 3])
  })

  test('is made when asked for or when the run failed, and never without screenshots', () => {
    expect(wantsFilm('off', 'pass', 5)).toBe(false)
    expect(wantsFilm('off', 'blocked', 5)).toBe(false)
    expect(wantsFilm('off', 'fail', 5)).toBe(true)
    expect(wantsFilm('steps', 'pass', 5)).toBe(true)
    expect(wantsFilm('video', 'pass', 5)).toBe(true)
    expect(wantsFilm('steps', 'fail', 0)).toBe(false)
  })

  test('the frame keeps the screen shape, 720 at most on its long side, with room for the caption', () => {
    expect(filmLayout(1080, 2400)).toEqual({ width: 540, height: 720 + 76, picW: 324, picH: 720, band: 76 })
    expect(filmLayout(2400, 1080)).toEqual({ width: 720, height: 324 + 76, picW: 720, picH: 324, band: 76 })
    const small = filmLayout(301, 401)
    expect(small.picW % 2 + small.picH % 2 + small.width % 2 + small.height % 2).toBe(0)
  })

  test('picture sizes are read from PNG and JPEG headers', () => {
    const png = new Uint8Array(24)
    png.set([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a])
    new DataView(png.buffer).setUint32(16, 1080)
    new DataView(png.buffer).setUint32(20, 2400)
    expect(imageSize(png)).toEqual({ width: 1080, height: 2400 })
    expect(imageSize(fakeJpeg(540, 1200))).toEqual({ width: 540, height: 1200 })
    expect(jpegSize(Uint8Array.of(1, 2, 3))).toBeNull()
  })

  test('the flip-book names every picture and plays by itself', () => {
    const html = flipBook([{ path: '/r/shots/a.jpg', shot: 'shots/a.jpg', title: 'Step 1 of 1 · 0:00', text: 'tap "</script>"', ms: 2_000 }], 'com.example.todo: FAIL')
    expect(html).toContain('"src":"shots/a.jpg"')
    expect(html).toContain('ArrowRight')
    // Text from a step can't close the script.
    expect(html).not.toContain('"</script>"')
    expect(html).toContain('<title>com.example.todo: FAIL</title>')
  })

  test('without a movie maker the film is film.html, and report.json names it', async () => {
    const root = mkdtempSync(join(tmpdir(), 'calmos-film-'))
    const runs = new DevRuns(() => root)
    const run = runs.start('a', 'com.example.todo', 'x', 'Pixel', 'Wi-Fi', 0)
    run.record = 'steps'
    run.step('screenshot', {}, { content: [{ type: 'image', data: Buffer.from(fakeJpeg(540, 1200)).toString('base64'), mimeType: 'image/jpeg' }] }, 1_000)
    const r = run.report('pass', 'ok', 2_000, [], {})
    const film = await run.film(r)
    expect(film.file).toBe('film.html')
    expect(film.frames).toBe(1)
    expect(existsSync(join(run.dir, 'film.html'))).toBe(true)
    const saved = run.save(r)
    expect(JSON.parse(readFileSync(saved.json, 'utf8')).film).toBe('film.html')
    expect(readFileSync(saved.md, 'utf8')).toContain('- Film: [film.html](film.html)')
  })

  test("a movie maker's film is used, and one that fails falls back to the flip-book", async () => {
    const root = mkdtempSync(join(tmpdir(), 'calmos-film-'))
    const r = report([step('screenshot', 1_000, ['shots/0001-screenshot.jpg'])], 'fail')
    const written: string[] = []
    const write = (path: string) => void written.push(path)
    const ok = await writeFilm(r, root, 'off', write, async (frames, out) => (frames.length ? out : null), () => true)
    expect(ok).toEqual({ file: 'film.mov', path: join(root, 'film.mov'), frames: 1 })
    const failed = await writeFilm(r, root, 'off', write, async () => {
      throw new Error('no window')
    }, () => true)
    expect(failed.file).toBe('film.html')
    expect(failed.note).toContain('flip-book')
    expect(written).toEqual([join(root, 'film.html')])
    // Asked for, with nothing to show: said so, and nothing written.
    const none = await writeFilm(report([step('tap', 0, [])]), root, 'steps', write, undefined, () => true)
    expect(none).toEqual({ frames: 0, note: 'No film: the run took no screenshots.' })
    expect(await writeFilm(report([step('tap', 0, [])]), root, 'off', write)).toEqual({ frames: 0 })
  })
})

describe('the JPEG movie', () => {
  test('holds each picture as a sample of its own, with its time, after ftyp', () => {
    const a = fakeJpeg(540, 796, 1)
    const b = fakeJpeg(540, 796, 2)
    const mov = jpegMov([{ jpeg: a, ms: 1_000 }, { jpeg: b, ms: 2_000 }], 540, 796)
    const top = boxes(mov)
    expect(top.map((t) => t.type)).toEqual(['ftyp', 'mdat', 'moov'])
    const text = new TextDecoder('latin1').decode(mov)
    expect(text).toContain('Photo - JPEG')
    expect(text).toContain('jpeg')
    // stco points at each JPEG in mdat.
    const view = new DataView(mov.buffer)
    const stco = text.indexOf('stco')
    expect(view.getUint32(stco + 8)).toBe(2)
    const first = view.getUint32(stco + 12)
    const second = view.getUint32(stco + 16)
    expect(isJpeg(mov.slice(first))).toBe(true)
    expect(second - first).toBe(a.length)
    expect([...mov.slice(second, second + b.length)]).toEqual([...b])
    // stts: two runs of one sample, 1 s then 2 s; the movie lasts 3 s.
    const stts = text.indexOf('stts')
    expect([view.getUint32(stts + 8), view.getUint32(stts + 12), view.getUint32(stts + 16), view.getUint32(stts + 20), view.getUint32(stts + 24)]).toEqual([2, 1, 1_000, 1, 2_000])
    const mvhd = text.indexOf('mvhd')
    expect(view.getUint32(mvhd + 16)).toBe(1_000)
    expect(view.getUint32(mvhd + 20)).toBe(3_000)
    // The track says its size.
    const tkhd = text.indexOf('tkhd')
    expect(view.getUint32(tkhd + 80) / 0x10000).toBe(540)
    expect(view.getUint32(tkhd + 84) / 0x10000).toBe(796)
  })

  test('takes JPEGs only, and at least one', () => {
    expect(() => jpegMov([], 2, 2)).toThrow()
    expect(() => jpegMov([{ jpeg: Uint8Array.of(0x89, 0x50, 0x4e, 0x47, 0, 0), ms: 1 }], 2, 2)).toThrow()
  })
})
