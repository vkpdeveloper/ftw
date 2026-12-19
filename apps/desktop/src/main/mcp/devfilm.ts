// A run's step film: the screenshots its steps carried, one after another, each captioned with its step, so a person
// can watch what the agent did. On this computer it is film.mov (JPEG pictures drawn with their captions in a
// hidden window, see main/devfilmmaker.ts); where that can't be made, film.html, a flip-book of the same pictures.

import { existsSync } from 'node:fs'
import { basename, join } from 'node:path'
import { jpegSize } from './devmov'
import type { DevReport, DevStep } from './devrun'

/** What dev_start's record asks for: nothing, the step film, or a video of the screen (for now the step film too). */
export type RecordMode = 'off' | 'steps' | 'video'
export const RECORD_MODES: RecordMode[] = ['off', 'steps', 'video']

/** How long each picture shows. */
export const FILM_FRAME_MS = 1_000
/** The last picture stays a little longer, so the film doesn't end on a blink. */
export const FILM_LAST_MS = 2_000
/** The most pictures one film takes; a longer run keeps its first and last and an even spread between. */
export const MAX_FILM_FRAMES = 300

export interface FilmFrame {
  /** The screenshot, an absolute path. */
  path: string
  /** The same, relative to the run folder. */
  shot: string
  /** "Step 3 of 12 · 0:07". */
  title: string
  /** What the step did: "tap {"text":"Sign in"} (failed)". */
  text: string
  ms: number
}

/** A maker of the real film: draws [frames] with their captions and writes a movie to [out]; its path, or null. */
export type FilmMaker = (frames: FilmFrame[], out: string) => Promise<string | null>

const clock = (ms: number) => {
  const s = Math.max(0, Math.floor(ms / 1000))
  return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`
}

/** A step's arguments in a line: the words a person looks for first, else the JSON, cut. */
function argsText(args: Record<string, unknown>): string {
  const keys = Object.keys(args)
  if (!keys.length) return ''
  const words = ['text', 'app', 'what', 'name', 'query', 'url'].map((k) => args[k]).find((v) => typeof v === 'string' && v)
  const json = JSON.stringify(args)
  const line = typeof words === 'string' ? `"${words}"` : json
  return line.length > 90 ? `${line.slice(0, 89)}…` : line
}

/** The caption under a step's picture. */
export function stepCaption(step: DevStep, index: number, total: number, startedAt: number): { title: string; text: string } {
  const args = argsText(step.args)
  return {
    title: `Step ${index + 1} of ${total} · ${clock(step.at - startedAt)}`,
    text: `${step.tool}${args ? ` ${args}` : ''}${step.ok ? '' : ' (failed)'}`,
  }
}

/** [items] cut to at most [max], keeping the first and the last and an even spread between. */
export function spread<T>(items: T[], max: number): T[] {
  if (items.length <= max) return items
  if (max <= 1) return items.slice(-1)
  const out: T[] = []
  for (let i = 0; i < max; i++) out.push(items[Math.round((i * (items.length - 1)) / (max - 1))] as T)
  return out
}

/**
 * The film's pictures, in the order the steps happened: every screenshot each step carried, with that step's caption.
 * Screenshots no longer on disk are left out. [exists] is for tests.
 */
export function filmFrames(report: DevReport, dir: string, exists: (path: string) => boolean = existsSync): FilmFrame[] {
  const startedAt = Date.parse(report.startedAt)
  const total = report.steps.length
  const frames: FilmFrame[] = []
  report.steps.forEach((step, i) => {
    const caption = stepCaption(step, i, total, startedAt)
    for (const shot of step.shots) {
      const path = join(dir, shot)
      if (exists(path)) frames.push({ path, shot, ...caption, ms: FILM_FRAME_MS })
    }
  })
  const kept = spread(frames, MAX_FILM_FRAMES)
  return kept.map((f, i) => (i === kept.length - 1 ? { ...f, ms: FILM_LAST_MS } : f))
}

/** Whether the run gets a film: asked for with record, or a failed run, and only with screenshots to show. */
export function wantsFilm(record: RecordMode, verdict: DevReport['verdict'], frames: number): boolean {
  if (!frames) return false
  return record !== 'off' || verdict === 'fail'
}

/** A picture's size from its header, PNG or JPEG; null for anything else. */
export function imageSize(bytes: Uint8Array): { width: number; height: number } | null {
  const png = [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]
  if (bytes.length >= 24 && png.every((b, i) => bytes[i] === b)) {
    const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength)
    return { width: view.getUint32(16), height: view.getUint32(20) }
  }
  return jpegSize(bytes)
}

/** The film's long side at most, in px, as the phone's own recordings. */
export const FILM_LONG_MAX = 720
/** The film is never narrower than this, so its captions have room; a narrow screen gets bars at its sides. */
export const FILM_MIN_WIDTH = 540
/** The caption band under the picture. */
export const FILM_BAND = 76

export interface FilmLayout {
  width: number
  height: number
  /** Where the screen's picture goes: the top of the frame, centred, [picW]×[picH]. */
  picW: number
  picH: number
  band: number
}

/** The film's frame for screenshots of [w]×[h]: the picture scaled to 720 on its long side at most, the caption band under it, every side even. */
export function filmLayout(w: number, h: number): FilmLayout {
  const even = (n: number) => Math.max(2, Math.round(n / 2) * 2)
  const sw = w > 0 ? w : 1080
  const sh = h > 0 ? h : 2400
  const k = Math.min(1, FILM_LONG_MAX / Math.max(sw, sh))
  const picW = even(sw * k)
  const picH = even(sh * k)
  return { width: Math.max(picW, FILM_MIN_WIDTH), height: picH + FILM_BAND, picW, picH, band: FILM_BAND }
}

const escape = (s: string) => s.replace(/[&<>"']/g, (c) => `&#${c.charCodeAt(0)};`)

/** film.html: the pictures as a flip-book, beside their screenshots: plays by itself, arrows and space to step. */
export function flipBook(frames: FilmFrame[], heading: string): string {
  const data = JSON.stringify(frames.map((f) => ({ src: f.shot, title: f.title, text: f.text, ms: f.ms }))).replace(/</g, '\\u003c')
  return `<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<title>${escape(heading)}</title>
<style>
  html, body { margin: 0; height: 100%; background: #111; color: #eee; font: 15px system-ui, sans-serif; }
  body { display: flex; flex-direction: column; align-items: center; }
  h1 { font-size: 15px; font-weight: 600; margin: 12px 16px 8px; }
  #pic { flex: 1; min-height: 0; max-width: 96vw; object-fit: contain; }
  #cap { padding: 10px 16px 4px; text-align: center; max-width: 720px; }
  #title { color: #aaa; font-size: 13px; }
  #bar { padding: 6px 16px 14px; color: #888; font-size: 13px; }
  button { background: #2a2a2a; color: #eee; border: 0; border-radius: 6px; padding: 5px 12px; margin: 0 4px; font: inherit; cursor: pointer; }
</style>
</head>
<body>
<h1>${escape(heading)}</h1>
<img id="pic" alt="">
<div id="cap"><div id="title"></div><div id="text"></div></div>
<div id="bar"><button id="prev">Previous</button><button id="play">Pause</button><button id="next">Next</button> <span id="count"></span></div>
<script>
const frames = ${data};
let i = 0, playing = true, timer = 0;
const $ = (id) => document.getElementById(id);
function show() {
  const f = frames[i];
  $('pic').src = f.src;
  $('title').textContent = f.title;
  $('text').textContent = f.text;
  $('count').textContent = (i + 1) + ' / ' + frames.length + '  ·  arrows step, space plays';
  $('play').textContent = playing ? 'Pause' : 'Play';
  clearTimeout(timer);
  if (playing) timer = setTimeout(() => { if (i < frames.length - 1) { i++; show(); } else { playing = false; show(); } }, f.ms);
}
function go(d) { i = Math.max(0, Math.min(frames.length - 1, i + d)); show(); }
function toggle() { if (!playing && i === frames.length - 1) i = 0; playing = !playing; show(); }
$('prev').onclick = () => { playing = false; go(-1); };
$('next').onclick = () => { playing = false; go(1); };
$('play').onclick = toggle;
addEventListener('keydown', (e) => {
  if (e.key === 'ArrowLeft') { playing = false; go(-1); }
  else if (e.key === 'ArrowRight') { playing = false; go(1); }
  else if (e.key === ' ') { e.preventDefault(); toggle(); }
  else if (e.key === 'Home') { playing = false; i = 0; show(); }
  else if (e.key === 'End') { playing = false; i = frames.length - 1; show(); }
});
show();
</script>
</body>
</html>
`
}

export interface FilmResult {
  /** The film's path, relative to the run folder, or nothing when none was made. */
  file?: string
  /** Its full path. */
  path?: string
  frames: number
  /** What the answer says about it, when something is worth saying. */
  note?: string
}

/**
 * Writes the run's film when it gets one: film.mov through [maker], else film.html. A film that can't be made never
 * fails the run's finish; the note says why.
 */
export async function writeFilm(
  report: DevReport,
  dir: string,
  record: RecordMode,
  write: (path: string, data: string | Buffer) => void,
  maker?: FilmMaker,
  exists?: (path: string) => boolean,
): Promise<FilmResult> {
  const frames = filmFrames(report, dir, exists)
  const asked = record !== 'off'
  if (!wantsFilm(record, report.verdict, frames.length)) {
    return { frames: 0, ...(asked ? { note: 'No film: the run took no screenshots.' } : {}) }
  }
  if (maker) {
    try {
      const made = await maker(frames, join(dir, 'film.mov'))
      if (made) return { file: basename(made), path: made, frames: frames.length }
    } catch {}
  }
  const path = join(dir, 'film.html')
  try {
    write(path, flipBook(frames, `${report.package}: ${report.verdict.toUpperCase()}, run ${report.run}`))
    return { file: 'film.html', path, frames: frames.length, ...(maker ? { note: "The video film couldn't be made on this computer, so the film is a flip-book that opens in a browser." } : {}) }
  } catch (error) {
    return { frames: 0, note: `The film couldn't be saved: ${error instanceof Error ? error.message : String(error)}` }
  }
}
