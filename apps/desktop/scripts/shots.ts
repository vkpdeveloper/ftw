// Drives the built app against the fake phone: pairs, opens every screen and
// takes screenshots in dark and light at a normal and a small window size.
//
//   bunx electron-vite build && bun scripts/shots.ts [outDir]
//   CALMOS_APP=release/mac-arm64/CalmOS.app/Contents/MacOS/CalmOS bun scripts/shots.ts
//
// CALMOS_SHOTS_LOOK=paper|liquid picks the macOS look (Liquid glass is the
// Mac default). The native glass under the window is not in a page
// screenshot, so CALMOS_SHOTS_BACKDROP=<image> paints that image, blurred,
// behind the see-through page to stand in for the desktop. CALMOS_SHOTS_VIEWS
// (e.g. "home,settings") shoots only those views and skips the extras.
// CALMOS_SHOTS_WINDOWS=1 shoots only the small windows (call card, bar,
// banners) and a context menu, in dark and light.
// CALMOS_SHOTS_PORT moves the fake phone off 47911, to run two at once.
// CALMOS_SHOTS_SIZES (e.g. "1866x1000,1280x720,800x600") shoots the views at
// those window sizes instead of the normal and small ones.
//
// CALMOS_APP runs a packaged build instead of out/. CALMOS_APP_ARGS adds
// Electron flags (e.g. --ozone-platform=headless on a Linux box with no
// display). CALMOS_SHOTS_MDNS=1 makes the app find the fake phone by mDNS
// alone instead of the CALMOS_EXTRA_PHONES shortcut.
//
// Uses throwaway profiles for both sides, so it never touches a real pairing.
import { spawn } from 'node:child_process'
import { mkdirSync, mkdtempSync, readFileSync, writeFileSync } from 'node:fs'
import { createRequire } from 'node:module'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { _electron, type ElectronApplication, type Page } from 'playwright-core'

const out = process.argv[2] ?? join(process.env.TMPDIR ?? tmpdir(), 'calmos-shots')
mkdirSync(out, { recursive: true })
const scratch = mkdtempSync(join(tmpdir(), 'calmos-run-'))
const electronPath = createRequire(import.meta.url)('electron') as string
const root = join(import.meta.dir, '..')
const sleep = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms))
const step = (text: string) => console.log(`- ${text}`)

// Its own port: 47811 on localhost may already be an emulator's adb forward.
const PORT = Number(process.env.CALMOS_SHOTS_PORT ?? 47911)
const phone = spawn('bun', ['scripts/fake-phone.ts', '--port', String(PORT), '--dir', join(scratch, 'phone'), '--name', 'Fake Pixel'], { cwd: root, stdio: ['pipe', 'pipe', 'inherit'] })
let phoneLog = ''
phone.stdout.on('data', (d: Buffer) => {
  phoneLog += d.toString()
  process.stdout.write(`  phone: ${d}`)
})
const say = (line: string) => phone.stdin.write(`${line}\n`)

async function waitForLog(text: string, ms = 20_000) {
  const until = Date.now() + ms
  while (!phoneLog.includes(text)) {
    if (Date.now() > until) throw new Error(`fake phone never said "${text}"`)
    await sleep(100)
  }
}

const backdropFile = process.env.CALMOS_SHOTS_BACKDROP
const backdropUrl = backdropFile ? `data:image/jpeg;base64,${readFileSync(backdropFile).toString('base64')}` : null

/**
 * Paints the stand-in desktop, blurred like the glass would, under the page.
 * [radius] cuts it to a window whose glass is a rounded card (bar, call).
 * [sharp] paints it as is, for a window with no native glass, where the
 * desktop shows through unblurred.
 */
async function backdrop(page: Page, { radius = 0, sharp = false } = {}) {
  if (!backdropUrl) return
  // A string, as this file is checked without the DOM types.
  await page.evaluate(`(async () => {
    const img = new Image()
    img.src = ${JSON.stringify(backdropUrl)}
    await img.decode()
    const canvas = document.createElement('canvas')
    canvas.width = innerWidth
    canvas.height = innerHeight
    const scale = Math.max(canvas.width / img.width, canvas.height / img.height) * 1.15
    const ctx = canvas.getContext('2d')
    ctx.filter = ${sharp ? "'none'" : "'blur(26px) saturate(1.25)'"}
    ctx.drawImage(img, (canvas.width - img.width * scale) / 2, (canvas.height - img.height * scale) / 2, img.width * scale, img.height * scale)
    // Not on body: a body background spreads to the whole canvas, past its corners.
    const el = ${radius ? "document.getElementById('root')" : 'document.documentElement'}
    el.style.background = 'url(' + canvas.toDataURL('image/jpeg', 0.9) + ') center / cover'
    el.style.borderRadius = '${radius}px'
  })()`)
}

const SIZES: (readonly [number, number, string])[] = process.env.CALMOS_SHOTS_SIZES
  ? process.env.CALMOS_SHOTS_SIZES.split(',').map((size) => {
      const [w, h] = size.split('x').map(Number)
      return [w, h, size] as const
    })
  : [
      [1080, 740, 'normal'],
      [720, 520, 'small'],
    ]

const onlyWindows = !!process.env.CALMOS_SHOTS_WINDOWS
const onlyViews = onlyWindows ? [] : process.env.CALMOS_SHOTS_VIEWS?.split(',')

/** The window of [kind] (see CalmBridge.windowKind), once it is open. */
async function windowOf(app: ElectronApplication, kind: string, ms = 10_000): Promise<Page> {
  const until = Date.now() + ms
  while (Date.now() < until) {
    for (const win of app.windows()) {
      const found = await win.evaluate('window.calm?.windowKind').catch(() => null)
      if (found === kind) return win
    }
    await sleep(150)
  }
  throw new Error(`no ${kind} window`)
}

// Tiling window managers (yabai, i3) ignore setContentSize, so the page
// viewport is emulated as well to get exact sizes.
async function mainSize(app: ElectronApplication, page: Page, width: number, height: number) {
  await app.evaluate(({ BrowserWindow }, [w, h]) => {
    const main = BrowserWindow.getAllWindows().sort((a, b) => a.id - b.id)[0]
    main.setContentSize(w, h)
  }, [width, height] as const)
  await page.setViewportSize({ width, height })
  await sleep(450)
  await backdrop(page)
}

async function viewport(page: Page) {
  return String(await page.evaluate('`${innerWidth}x${innerHeight}`'))
}

async function go(page: Page, label: string) {
  await page.getByRole('tab', { name: label, exact: true }).click()
  await page.mouse.move(5, 300)
  await sleep(900)
}

async function shot(page: Page, name: string) {
  await page.screenshot({ path: join(out, `${name}.png`) })
}

/**
 * Opens a video tile, waits until it plays with sound, checks it is drawn at
 * its own shape and shoots it with the controls showing.
 */
async function videoShot(page: Page, id: string, name: string) {
  await page.locator(`[data-photo="${id}"]`).click()
  const video = page.locator('video[data-stage]')
  await video.waitFor({ timeout: 10_000 })
  // A string, as this file is checked without the DOM types.
  const playing = `(() => { const v = document.querySelector('video[data-stage]'); return !!v && !v.paused && v.currentTime > 0.8 })()`
  const until = Date.now() + 15_000
  while (!(await page.evaluate(playing))) {
    if (Date.now() > until) throw new Error(`${id} never started playing`)
    await sleep(200)
  }
  const fit = (await page.evaluate(`(() => {
    const v = document.querySelector('video[data-stage]')
    const box = v.getBoundingClientRect()
    return { w: v.videoWidth, h: v.videoHeight, boxW: box.width, boxH: box.height, audio: v.webkitAudioDecodedByteCount, muted: v.muted, volume: v.volume }
  })()`)) as { w: number; h: number; boxW: number; boxH: number; audio: number; muted: boolean; volume: number }
  const drift = Math.abs(fit.boxW / fit.boxH - fit.w / fit.h) / (fit.w / fit.h)
  step(`${id}: ${fit.w}x${fit.h} drawn ${Math.round(fit.boxW)}x${Math.round(fit.boxH)}, shape off by ${(drift * 100).toFixed(2)}%, audio bytes ${fit.audio}, muted ${fit.muted}`)
  if (drift > 0.01) throw new Error(`${id} is drawn out of shape`)
  if (fit.muted || !fit.audio) throw new Error(`${id} plays without sound`)
  // Two moves: the player shows its controls on movement over it.
  const box = await video.boundingBox()
  if (box) {
    await page.mouse.move(box.x + box.width / 2 - 10, box.y + box.height / 2)
    await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2, { steps: 4 })
  }
  await sleep(700)
  await shot(page, name)
  await page.keyboard.press('Escape')
  await sleep(700)
}

const VIEWS: [string, string][] = [
  ['Home', 'home'],
  ['Notifications', 'notifications'],
  ['Messages', 'messages'],
  ['Calls', 'calls'],
  ['Photos', 'photos'],
  ['Files', 'files'],
  ['Apps', 'apps'],
  ['Lists', 'lists'],
  ['Chats', 'chats'],
  ['Screen time', 'time'],
  ['Settings', 'settings'],
]

/**
 * Shoots a small window from the main process. Playwright waits for a fresh
 * frame, which a still, transparent panel may never send. The bar hides when
 * it loses focus, and on a desktop in use something else may take it, so
 * [reopen] brings a hidden window back as it was before trying again.
 */
async function capture(app: ElectronApplication, kind: string, name: string, reopen?: () => Promise<unknown>) {
  for (let attempt = 0; attempt < 3; attempt++) {
    // capturePage takes the last frame, so a fresh paint needs a moment to land.
    await sleep(300)
    const png = await app.evaluate(async ({ BrowserWindow }, kind) => {
      for (const win of BrowserWindow.getAllWindows()) {
        if ((await win.webContents.executeJavaScript('window.calm.windowKind')) !== kind) continue
        if (!win.isVisible()) return 'hidden'
        const image = await Promise.race([win.webContents.capturePage(), new Promise<null>((resolve) => setTimeout(() => resolve(null), 5000))])
        return image ? image.toPNG().toString('base64') : 'hidden'
      }
      return null
    }, kind)
    if (!png) throw new Error(`no ${kind} window to shoot`)
    if (png !== 'hidden') {
      writeFileSync(join(out, `${name}.png`), Buffer.from(png, 'base64'))
      return
    }
    if (!reopen) break
    await reopen()
    await sleep(700)
  }
  throw new Error(`the ${kind} window stayed hidden`)
}

/** A context menu open on a task, then the call card and the assistant bar, in [theme]. */
async function smallWindows(app: ElectronApplication, page: Page, theme: string) {
  step(`small windows ${theme}`)
  await mainSize(app, page, 1080, 740)
  await go(page, 'Lists')
  const task = `Call the bank ${theme}`
  await page.getByPlaceholder('Type your task').fill(task)
  await page.keyboard.press('Enter')
  await sleep(900)
  await page.getByText(task, { exact: true }).first().click({ button: 'right' })
  await sleep(400)
  await page.getByRole('menuitem', { name: 'Move to tomorrow' }).hover()
  await sleep(400)
  await shot(page, `context-menu-${theme}`)
  await page.keyboard.press('Escape')

  say('call')
  const call = await windowOf(app, 'call')
  await sleep(900)
  await backdrop(call, { radius: 24 })
  await capture(app, 'call', `call-popup-${theme}`)
  await call.getByRole('button', { name: 'Decline' }).click()
  await sleep(500)

  const openBar = () => page.evaluate("window.calm.invoke('openBar')")
  await openBar()
  const bar = await windowOf(app, 'bar')
  await sleep(700)
  await backdrop(bar, { radius: 26 })
  await capture(app, 'bar', `bar-empty-${theme}`, openBar)
  await bar.locator('input').fill('Book a ride home')
  await bar.keyboard.press('Enter')
  await sleep(1500)
  await backdrop(bar, { radius: 26 })
  await capture(app, 'bar', `bar-choices-${theme}`, openBar)
  await bar.getByText('Uber', { exact: true }).click()
  await sleep(4000)
  await backdrop(bar, { radius: 26 })
  await capture(app, 'bar', `bar-answer-${theme}`, openBar)
  await bar.evaluate("window.calm.invoke('hideBar')")
}

/**
 * Banners (always dark): one arriving, one held open by the pointer, a
 * collapsed stack, and the stack fanned out under the pointer. They show on
 * the real screen, so this sends few and clears them at the end.
 */
async function bannerShots(app: ElectronApplication) {
  step('banners')
  say('notif')
  const banners = await windowOf(app, 'banner')
  const snap = async (name: string) => {
    await backdrop(banners, { sharp: true })
    await capture(app, 'banner', `banner-${name}`)
  }
  await sleep(160)
  await snap('entering')
  await sleep(1200)
  await snap('one')
  await banners.getByText('Riya', { exact: true }).first().hover()
  await sleep(800)
  await snap('hover')
  // Off the cards, so the stack can collapse.
  await banners.mouse.move(5, 5)
  say('burst 4')
  await sleep(2600)
  await snap('stack')
  // The window forwards the real pointer's moves too, so a stray one can fold the stack back; point again until it fans out.
  const clearAll = banners.getByRole('button', { name: 'Clear all' })
  for (let attempt = 0; attempt < 5 && !(await clearAll.isVisible()); attempt++) {
    await banners.mouse.move(5, 5)
    await banners.getByText('Riya', { exact: true }).first().hover()
    await sleep(1400)
  }
  await snap('expanded')
  await clearAll.click()
  await sleep(600)
}

let failurePage: Page | null = null

async function run() {
  await waitForLog('listening on')
  if (process.env.CALMOS_SHOTS_LOOK) {
    mkdirSync(join(scratch, 'desktop'), { recursive: true })
    writeFileSync(join(scratch, 'desktop', 'settings.json'), JSON.stringify({ look: process.env.CALMOS_SHOTS_LOOK }))
  }
  const app = await _electron.launch({
    executablePath: process.env.CALMOS_APP ?? electronPath,
    args: [...(process.env.CALMOS_APP ? [] : [join(root, 'out/main/index.js')]), ...(process.env.CALMOS_APP_ARGS?.split(' ') ?? [])],
    env: {
      ...process.env,
      CALMOS_USER_DATA: join(scratch, 'desktop'),
      ...(process.env.CALMOS_SHOTS_MDNS ? {} : { CALMOS_EXTRA_PHONES: `Fake Pixel@127.0.0.1:${PORT}` }),
    } as Record<string, string>,
  })
  const page = await app.firstWindow()
  failurePage = page
  app.process().stdout?.on('data', (d: Buffer) => process.stdout.write(`  app: ${d}`))
  app.process().stderr?.on('data', (d: Buffer) => process.stdout.write(`  app: ${d}`))
  await page.waitForLoadState('domcontentloaded')
  await mainSize(app, page, 1080, 740)
  await page.emulateMedia({ colorScheme: 'dark' })

  step(`viewport ${await viewport(page)}`)
  step('unpaired screens')
  await sleep(800)
  await shot(page, 'unpaired-home-dark')
  await go(page, 'Settings')
  await shot(page, 'unpaired-settings-dark')

  step('pair')
  await page.getByRole('button', { name: 'Add a phone' }).click()
  await page.getByText('Fake Pixel', { exact: true }).first().waitFor({ timeout: 20_000 })
  await sleep(500)
  await shot(page, 'pair-candidates-dark')
  await page.getByText('Fake Pixel', { exact: true }).first().click()
  await page.getByText(/^\d{3} \d{3}$/).waitFor({ timeout: 10_000 })
  await shot(page, 'pair-code-dark')
  const shownCode = (await page.getByText(/^\d{3} \d{3}$/).textContent())?.replace(' ', '')
  await waitForLog('paired with')
  const phoneCode = /code (\d{6})/.exec(phoneLog)?.[1]
  if (shownCode !== phoneCode) throw new Error(`codes differ: desktop ${shownCode}, phone ${phoneCode}`)
  step(`codes match: ${shownCode}`)
  await waitForLog('connected:')
  await sleep(1500)

  // The sign-in code goes in once, at the first dark size, whatever the sizes are called.
  let codeSaid = false
  for (const theme of ['dark', 'light'] as const) {
    say(`theme ${theme}`)
    await sleep(600)
    for (const [width, height, size] of SIZES) {
      await mainSize(app, page, width, height)
      step(`${theme} ${size}: viewport ${await viewport(page)}`)
      for (const [label, name] of VIEWS.filter(([, name]) => !onlyViews || onlyViews.includes(name))) {
        await go(page, label)
        if (name === 'messages') {
          await page.getByText('Mom', { exact: true }).first().click().catch(() => {})
          await sleep(700)
        }
        if (name === 'chats') {
          await page.getByText('Weekend trip ideas').first().click().catch(() => {})
          await sleep(700)
        }
        if (name === 'apps') {
          await page.getByRole('button', { name: 'Maps shortcuts' }).click().catch(() => {})
          await sleep(900)
        }
        await shot(page, `${name}-${theme}-${size}`)
        if (name === 'notifications') {
          // The history, a sign-in code in it hidden, then a search with a typo in it.
          if (theme === 'dark' && !codeSaid) {
            codeSaid = true
            say('notif 482913 is your OTP to sign in. Do not share it.')
            await sleep(900)
          }
          await page.getByRole('button', { name: 'History', exact: true }).click()
          await sleep(800)
          await shot(page, `history-${theme}-${size}`)
          await page.getByPlaceholder(/^Search/).fill('dinr')
          await sleep(700)
          await shot(page, `history-search-${theme}-${size}`)
          await page.getByPlaceholder(/^Search/).fill('')
          await page.getByRole('button', { name: 'Now', exact: true }).click()
          await sleep(400)
        }
        if (name === 'settings') {
          await page.getByText('Notification history', { exact: true }).scrollIntoViewIfNeeded()
          await sleep(500)
          await shot(page, `settings-history-${theme}-${size}`)
          await page.getByText('Phones', { exact: true }).scrollIntoViewIfNeeded()
        }
        if (name === 'apps') await page.getByRole('button', { name: 'Maps shortcuts' }).click().catch(() => {})
        if (name === 'lists') {
          for (const tab of ['Spends', 'Habits', 'Notes', 'Tasks']) {
            await page.getByRole('button', { name: tab, exact: true }).first().click()
            await sleep(700)
            if (tab !== 'Tasks') await shot(page, `lists-${tab.toLowerCase()}-${theme}-${size}`)
          }
        }
        if (name === 'photos') {
          await page.locator('[data-photo]').first().click()
          await sleep(1200)
          await shot(page, `viewer-${theme}-${size}`)
          await page.keyboard.press('Escape')
          await sleep(400)
          await videoShot(page, 'video:1', `viewer-video-landscape-${theme}-${size}`)
          await videoShot(page, 'video:2', `viewer-video-portrait-${theme}-${size}`)
          await videoShot(page, 'video:3', `viewer-video-square-${theme}-${size}`)
          await page.mouse.move(5, 300)
          await page.locator('[data-photo="video:1"]').hover()
          await sleep(500)
          await shot(page, `photos-video-hover-${theme}-${size}`)
          await page.locator('[data-photo="video:1"]').click({ button: 'right' })
          await sleep(400)
          await page.getByRole('menuitem', { name: 'Copy', exact: true }).hover()
          await sleep(300)
          await shot(page, `photos-video-menu-${theme}-${size}`)
          await page.keyboard.press('Escape')
          await sleep(300)
        }
      }
    }
  }

  if (onlyWindows) {
    for (const theme of ['dark', 'light'] as const) {
      say(`theme ${theme}`)
      await sleep(600)
      await smallWindows(app, page, theme)
    }
    await bannerShots(app)
    await app.close()
    return
  }
  if (onlyViews) {
    await app.close()
    return
  }

  step('live events')
  await mainSize(app, page, 1080, 740)
  say('theme dark')
  await go(page, 'Home')
  say('deep on')
  say('otp')
  await sleep(1200)
  await shot(page, 'home-deep-otp-dark')
  await go(page, 'Lists')
  await page.getByPlaceholder('Add a task').fill('Call the bank')
  await page.keyboard.press('Enter')
  await sleep(900)
  await shot(page, 'lists-added-dark')
  await go(page, 'Chats')
  await page.getByRole('button', { name: 'New chat' }).click()
  await page.getByPlaceholder('Message').fill('What is the weather?')
  await page.keyboard.press('Enter')
  await sleep(500)
  await shot(page, 'chats-streaming-dark')
  await sleep(4000)
  await shot(page, 'chats-answered-dark')

  step('call pop-up')
  say('call')
  const call = await app.waitForEvent('window', { timeout: 10_000 })
  await call.waitForLoadState('domcontentloaded')
  await sleep(900)
  await call.screenshot({ path: join(out, 'call-popup-dark.png') })
  await call.getByRole('button', { name: 'Decline' }).click()
  await waitForLog('call: idle')

  step('assistant bar')
  await page.evaluate("window.calm.invoke('openBar')")
  const bar = await app.waitForEvent('window', { timeout: 10_000 })
  await bar.waitForLoadState('domcontentloaded')
  await sleep(700)
  await bar.locator('input').fill('Book a ride home')
  await bar.keyboard.press('Enter')
  await sleep(1500)
  await bar.screenshot({ path: join(out, 'bar-choices-dark.png') })
  await bar.getByText('Uber', { exact: true }).click()
  await sleep(4000)
  await bar.screenshot({ path: join(out, 'bar-answer-dark.png') })

  step('phone screen')
  await page.evaluate("window.calm.invoke('openMirror')")
  const mirror = await app.waitForEvent('window', { timeout: 10_000 })
  await mirror.waitForLoadState('domcontentloaded')
  await sleep(4500)
  await mirror.screenshot({ path: join(out, 'mirror.png') })
  // Counts lit pixels on the mirror canvas (sampled), to prove frames were decoded and drawn.
  const painted = Number(
    await mirror.evaluate(`(() => {
      const canvas = document.querySelector('canvas')
      if (!canvas || !canvas.width) return 0
      const data = canvas.getContext('2d').getImageData(0, 0, canvas.width, canvas.height).data
      let lit = 0
      for (let i = 0; i < data.length; i += 4 * 97) if (data[i] + data[i + 1] + data[i + 2] > 30) lit++
      return lit
    })()`),
  )
  step(`mirror painted pixels sampled: ${painted}`)
  if (!painted) throw new Error('the mirror window drew nothing')

  step('unpair')
  await go(page, 'Settings')
  await page.getByRole('button', { name: 'Unpair' }).first().click()
  await page.getByRole('button', { name: 'Unpair' }).last().click()
  await waitForLog('unpaired')

  await app.close()
}

run()
  .then(() => {
    console.log(`screenshots in ${out}`)
    phone.kill('SIGTERM')
    process.exit(0)
  })
  .catch(async (error: unknown) => {
    console.error(error)
    await failurePage?.screenshot({ path: join(out, 'failure.png') }).catch(() => {})
    phone.kill('SIGTERM')
    process.exit(1)
  })
