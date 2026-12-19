// The step film's pictures, drawn in a hidden window: each screenshot scaled into one frame size with its step's
// caption under it, made a JPEG by the window's canvas, then put in a MOV movie as they are (mcp/devmov.ts).
// Nothing is recorded in real time, so a film of 100 steps takes a few seconds, not 100.

import { readFile, writeFile } from 'node:fs/promises'
import { BrowserWindow } from 'electron'
import { type FilmFrame, type FilmMaker, filmLayout, imageSize } from './mcp/devfilm'
import { jpegMov } from './mcp/devmov'

/** A film taking longer than this is given up for the flip-book. */
const FILM_MS = 60_000

/** Runs in the hidden window: draws one picture and its caption, and answers the frame as base64 JPEG. */
const DRAW = `
window.__film = async (src, title, text, L) => {
  let c = window.__canvas
  if (!c) {
    c = window.__canvas = document.createElement('canvas')
    c.width = L.width
    c.height = L.height
  }
  const g = c.getContext('2d', { alpha: false })
  g.fillStyle = '#111'
  g.fillRect(0, 0, L.width, L.height)
  const img = new Image()
  img.src = src
  await img.decode()
  const k = Math.min(L.picW / img.naturalWidth, L.picH / img.naturalHeight)
  const w = img.naturalWidth * k, h = img.naturalHeight * k
  g.imageSmoothingEnabled = true
  g.imageSmoothingQuality = 'high'
  g.drawImage(img, (L.width - w) / 2, (L.picH - h) / 2, w, h)
  const fit = (s, max) => {
    if (g.measureText(s).width <= max) return s
    while (s.length > 1 && g.measureText(s + '…').width > max) s = s.slice(0, -1)
    return s + '…'
  }
  const lines = (s, max, n) => {
    const words = s.split(' '), out = []
    let line = ''
    for (const word of words) {
      const next = line ? line + ' ' + word : word
      if (g.measureText(next).width <= max || !line) line = next
      else { out.push(line); line = word }
    }
    if (line) out.push(line)
    if (out.length > n) { out.length = n; out[n - 1] = fit(out[n - 1] + ' …', max) }
    return out.map((l) => fit(l, max))
  }
  const pad = 14, max = L.width - pad * 2
  g.textBaseline = 'top'
  g.fillStyle = '#9a9a9a'
  g.font = '500 13px system-ui, sans-serif'
  g.fillText(fit(title, max), pad, L.picH + 9)
  g.fillStyle = '#f2f2f2'
  g.font = '600 15px system-ui, sans-serif'
  lines(text, max, 2).forEach((l, i) => g.fillText(l, pad, L.picH + 29 + i * 20))
  const blob = await new Promise((done) => c.toBlob(done, 'image/jpeg', 0.85))
  const url = await new Promise((done) => { const r = new FileReader(); r.onload = () => done(r.result); r.readAsDataURL(blob) })
  return String(url).slice(String(url).indexOf(',') + 1)
}
true
`

const mime = (bytes: Uint8Array) => (bytes[0] === 0x89 && bytes[1] === 0x50 ? 'image/png' : 'image/jpeg')

/** Makes film.mov at [out] from [frames]; null when there's nothing it could draw. */
export const makeFilm: FilmMaker = async (frames: FilmFrame[], out: string) => {
  if (!frames.length) return null
  const first = imageSize(new Uint8Array(await readFile((frames[0] as FilmFrame).path)))
  const layout = filmLayout(first?.width ?? 0, first?.height ?? 0)
  const win = new BrowserWindow({
    show: false,
    width: 320,
    height: 240,
    webPreferences: { sandbox: true, contextIsolation: true, nodeIntegration: false, backgroundThrottling: false, javascript: true },
  })
  let timer: ReturnType<typeof setTimeout> | undefined
  try {
    const work = (async () => {
      await win.loadURL('data:text/html;charset=utf-8,<!DOCTYPE html><meta charset="utf-8"><title>Film</title>')
      await win.webContents.executeJavaScript(DRAW)
      const pictures: { jpeg: Uint8Array; ms: number }[] = []
      for (const frame of frames) {
        if (win.isDestroyed()) return null
        const bytes = new Uint8Array(await readFile(frame.path))
        const src = `data:${mime(bytes)};base64,${Buffer.from(bytes).toString('base64')}`
        const b64 = await win.webContents.executeJavaScript(`window.__film(${JSON.stringify(src)}, ${JSON.stringify(frame.title)}, ${JSON.stringify(frame.text)}, ${JSON.stringify(layout)})`)
        if (typeof b64 !== 'string' || !b64) return null
        pictures.push({ jpeg: new Uint8Array(Buffer.from(b64, 'base64')), ms: frame.ms })
      }
      await writeFile(out, jpegMov(pictures, layout.width, layout.height))
      return out
    })()
    // A film given up on still settles after its window goes; nothing waits on it then.
    work.catch(() => {})
    const late = new Promise<null>((done) => {
      timer = setTimeout(() => done(null), FILM_MS)
    })
    return await Promise.race([work, late])
  } finally {
    if (timer) clearTimeout(timer)
    if (!win.isDestroyed()) win.destroy()
  }
}
