// How long a phone video takes to show its first picture, and to go on after a
// jump, in the built app: Electron's own player, the real link code, and the
// fake phone behind the simulated networks of netsim.ts.
//
//   bunx electron-vite build && bun bench/video-bench.ts --videos <dir of .mp4> [--profiles wifi,tailscale]
//     [--kinds files,photos] [--runs 5] [--app out/main/index.js] [--json out.json]
//
// Every run opens another copy (a link) of a video, so nothing is warm. While
// a video plays, a small request goes every 200 ms: how long it takes is what
// a tap on the phone's screen would wait. Linux without a display: xvfb-run,
// and CALMOS_APP_ARGS=--no-sandbox as root; pairing needs a keyring, as always.
import { spawn } from 'node:child_process'
import { mkdirSync, mkdtempSync, readdirSync, rmSync, statSync, symlinkSync, writeFileSync } from 'node:fs'
import { createRequire } from 'node:module'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { _electron, type ElectronApplication, type Page } from 'playwright-core'
import { itemUrl } from '../src/shared/items'
import { PROFILES, startProxy, type Proxy } from './netsim'

const args = process.argv.slice(2)
const option = (name: string, fallback: string) => {
  const i = args.indexOf(`--${name}`)
  return i >= 0 && args[i + 1] ? args[i + 1] : fallback
}
const root = join(import.meta.dir, '..')
const VIDEOS = resolve(option('videos', '.'))
const RUNS = Number(option('runs', '5'))
const KINDS = option('kinds', 'files,photos').split(',')
const JUMPS = [0.5, 0.2, 0.8]
const PORT = Number(option('port', '47931'))
const sleep = (ms: number) => new Promise((done) => setTimeout(done, ms))
const median = (list: number[]) => [...list].sort((a, b) => a - b)[Math.floor(list.length / 2)] ?? Number.NaN
const worst = (list: number[]) => [...list].sort((a, b) => a - b)[Math.floor(list.length * 0.95)] ?? Number.NaN

/** In the page: plays [url], then jumps, and answers the ms until the first picture of each. A string, as this file has no DOM types. */
const play = (url: string, jumps: number[], hold: number) => `(async () => {
  const video = document.createElement('video')
  video.muted = true
  video.style.cssText = 'position:fixed;inset:0;width:640px;height:360px;z-index:999'
  document.body.append(video)
  const failed = new Promise((_, no) => video.addEventListener('error', () => no(new Error(video.error?.message || 'error'))))
  const shown = (from) => new Promise((yes) => {
    const look = (now, frame) => frame.mediaTime >= from - 0.05 ? yes(performance.now()) : video.requestVideoFrameCallback(look)
    video.requestVideoFrameCallback(look)
  })
  const late = (ms) => new Promise((_, no) => setTimeout(() => no(new Error('nothing after ' + ms + ' ms')), ms))
  const waits = []
  let asking = true
  let start
  try {
    const began = performance.now()
    video.src = ${JSON.stringify(url)}
    void video.play().catch(() => {})
    start = (await Promise.race([shown(0), failed, late(45000)])) - began
    const asks = (async () => {
      while (asking) {
        const at = performance.now()
        await window.calm.invoke('request', 'device.status', {})
        waits.push(performance.now() - at)
        await new Promise((r) => setTimeout(r, 200))
      }
    })()
    await new Promise((r) => setTimeout(r, ${hold}))
    const jumped = []
    for (const to of ${JSON.stringify(jumps)}) {
      const target = Math.min(Math.floor(video.duration * to) + 0.5, video.duration * 0.9)
      const at = performance.now()
      video.currentTime = target
      jumped.push((await Promise.race([shown(target), failed, late(45000)])) - at)
      await new Promise((r) => setTimeout(r, ${hold}))
    }
    asking = false
    await asks
    return { start, jumps: jumped, waits }
  } catch (error) {
    asking = false
    return { start, error: String(error?.message ?? error) }
  } finally {
    video.removeAttribute('src')
    video.load()
    video.remove()
  }
})()`

interface Result { profile: string; kind: string; video: string; start: number; jump: number; jumpWorst: number; tap: number; tapWorst: number; startMB: number; error?: string }

async function pair(page: Page, says: () => string) {
  await page.waitForLoadState('domcontentloaded')
  await page.setViewportSize({ width: 1080, height: 740 })
  page.setDefaultTimeout(12_000)
  const found = page.getByText('Fake Pixel', { exact: true }).first()
  await found.waitFor()
  for (let i = 0; !says().includes('connected:'); i++) {
    if (i === 40) {
      await page.screenshot({ path: join(tmpdir(), 'video-bench.png') })
      throw new Error('the phone never paired')
    }
    // A slow network can drop the first try.
    if (i % 10 === 0) await found.click({ timeout: 1000 }).catch(() => {})
    await sleep(500)
  }
  await sleep(2500)
}

async function bench(profileName: string, port: number): Promise<Result[]> {
  const profile = PROFILES[profileName]
  if (!profile) throw new Error(`no network called ${profileName}`)
  const scratch = mkdtempSync(join(tmpdir(), 'calmos-video-'))
  // One link per run: another path and id, so another video to the app.
  const names = readdirSync(VIDEOS).filter((name) => name.endsWith('.mp4'))
  const storage = join(scratch, 'storage')
  mkdirSync(storage)
  const copy = (name: string, run: number) => `${name.slice(0, -4)}-${run}.mp4`
  for (const name of names) for (let run = 0; run < RUNS; run++) symlinkSync(join(VIDEOS, name), join(storage, copy(name, run)))

  const phone = spawn('bun', ['scripts/fake-phone.ts', '--port', String(port), '--host', '127.0.0.1', '--dir', join(scratch, 'phone'), '--name', 'Fake Pixel', '--storage', storage, '--videos', storage], { cwd: root, stdio: ['pipe', 'pipe', 'inherit'] })
  let said = ''
  phone.stdout.on('data', (d: Buffer) => (said += d))
  let gone = false
  let proxy: Proxy | null = null
  let app: ElectronApplication | null = null
  const results: Result[] = []
  try {
    phone.on('exit', () => (gone = true))
    while (!said.includes('listening on')) {
      if (gone) throw new Error('the fake phone did not start')
      await sleep(100)
    }
    const link = (proxy = await startProxy(port, profile))
    app = await _electron.launch({
      executablePath: createRequire(import.meta.url)('electron') as string,
      args: [resolve(option('app', join(root, 'out/main/index.js'))), ...(process.env.CALMOS_APP_ARGS?.split(' ') ?? [])],
      env: { ...process.env, CALMOS_USER_DATA: join(scratch, 'desktop'), CALMOS_EXTRA_PHONES: `Fake Pixel@127.0.0.1:${link.port}` } as Record<string, string>,
    })
    const page = await app.firstWindow()
    await pair(page, () => said)
    for (const kind of KINDS) {
      for (const name of names) {
        const starts: number[] = []
        const jumps: number[] = []
        const waits: number[] = []
        const sent: number[] = []
        let error: string | undefined
        for (let run = 0; run < RUNS && !error; run++) {
          const file = copy(name, run)
          const { size, mtimeMs } = statSync(join(storage, file))
          const url = kind === 'photos'
            ? itemUrl({ kind: 'video', id: `video:${file}`, name: file })
            : itemUrl({ kind: 'file', path: `/storage/emulated/0/${file}`, name: file, dir: false, size, modified: Math.round(mtimeMs) })
          const before = link.bytes().down
          const got = (await page.evaluate(play(url, JUMPS, 1500))) as { start?: number; jumps: number[]; waits: number[]; error?: string }
          sent.push((link.bytes().down - before) / 1e6)
          if (got.start !== undefined) starts.push(got.start)
          if (got.error) error = got.error
          else {
            jumps.push(...got.jumps)
            waits.push(...got.waits)
          }
          await sleep(600)
        }
        const r = { profile: profileName, kind, video: name, start: median(starts), jump: median(jumps), jumpWorst: Math.max(...jumps), tap: median(waits), tapWorst: worst(waits), startMB: median(sent), error }
        results.push(r)
        console.log(`${profileName.padEnd(10)} ${kind.padEnd(7)} ${name.padEnd(10)} ${error ? `start ${starts.length ? `${median(starts).toFixed(0)} ms` : 'never'}, then ${error}` : `start ${r.start.toFixed(0)} ms, jump ${r.jump.toFixed(0)} ms (worst ${r.jumpWorst.toFixed(0)}), a tap meanwhile ${r.tap.toFixed(0)} ms (95%: ${r.tapWorst.toFixed(0)}), ${r.startMB.toFixed(0)} MB sent`}`)
      }
    }
  } finally {
    await app?.close().catch(() => {})
    phone.kill()
    await proxy?.close()
    rmSync(scratch, { recursive: true, force: true })
  }
  return results
}

const all = await Promise.all(option('profiles', 'wifi,tailscale').split(',').map((name, i) => bench(name, PORT + i)))
const json = option('json', '')
if (json) writeFileSync(json, JSON.stringify(all.flat(), null, 2))
process.exit(0)
