// A protocol-complete fake phone for building and testing the desktop app
// without Android. It listens on 47811, advertises _calmos._tcp, pairs, and
// answers every request with sample data.
//
//   bun scripts/fake-phone.ts [--port 47811] [--name "Fake Pixel"] [--manual] [--play] [--light]
//
// --manual        wait for `pair` / `no` on stdin instead of pairing by itself
// --play          behave like CalmOS's Play build: no texts, call history or phone files
// --light         send a light appearance
// --delay <ms>    answer requests this much later, like a phone on Wi-Fi
// --slow <ms>     wait this long before each 240 KB of a file, so progress can be seen
// --photos <n>    how many recent photos the phone has (18)
// --videos <dir>  the .mp4 files of this folder as the videos in Photos
// --host <address> listen on this address only, and don't advertise it
// --storage <dir> this folder as the phone's shared storage
// --log-requests  print every request the desktop sends
// Type `help` once it runs for the event commands.
import { spawn, spawnSync, type ChildProcess } from 'node:child_process'
import { createHash, randomBytes, randomUUID } from 'node:crypto'
import { copyFileSync, createReadStream, createWriteStream, existsSync, mkdirSync, readdirSync, readFileSync, renameSync, rmSync, statSync, writeFileSync } from 'node:fs'
import { createServer, type Socket } from 'node:net'
import { homedir, tmpdir } from 'node:os'
import { basename, extname, join, posix, resolve } from 'node:path'
import { createInterface } from 'node:readline'
import { Bonjour } from 'bonjour-service'
import { respond } from '../src/core/channel'
import { fingerprint, generateKeyPair, keyPairFromPrivate, pairingCode, type KeyPair } from '../src/core/noise'
import { Peer, type Wire } from '../src/core/peer'
import { FEATURES, type ChatAttachment, type ChatMessage, type ChatUpload, type LiveUpdate, type LoggedNotif, type Notif, type PhoneEntry, type SmsMessage, type SmsThread, type SyncItem, type SyncKind } from '../src/shared/protocol'
import { FLAG_CONFIG, FLAG_KEY, nalUnits, packAccessUnit } from '../src/shared/video'
import { png, type Rgba } from './png'

// ---- options ---------------------------------------------------------------

const args = process.argv.slice(2)
const flag = (name: string) => args.includes(`--${name}`)
const option = (name: string, fallback: string) => {
  const i = args.indexOf(`--${name}`)
  return i >= 0 && args[i + 1] ? args[i + 1] : fallback
}
const PORT = Number(option('port', '47811'))
const NAME = option('name', 'Fake Pixel')
const MANUAL = flag('manual')
const PLAY = flag('play')
/** Features left out of hello, by comma: how an older CalmOS looks. */
const WITHOUT = option('without', '').split(',')
/** What CalmOS's Play build leaves out. */
const FULL_ONLY = ['sms', 'mms', 'readSync', 'calllog', 'phonefiles', 'filesSearch', 'filesManager', 'filesReplace', 'filesRange']
const DELAY = Number(option('delay', '0'))
const SLOW = Number(option('slow', '0'))
const PHOTO_COUNT = Number(option('photos', '18'))
/** Only this address: the way in is then a proxy in front of it (bench/video-bench.ts). */
const HOST = option('host', '')
const VIDEOS_FROM = option('videos', '')
const LOG_REQUESTS = flag('log-requests')
const DIR = option('dir', join(homedir(), '.calmos-fake-phone'))
mkdirSync(join(DIR, 'received'), { recursive: true })

const log = (...parts: unknown[]) => console.log(`[${new Date().toLocaleTimeString()}]`, ...parts)

// ---- identity and paired desktops -----------------------------------------

function loadKey(): KeyPair {
  const file = join(DIR, 'key.hex')
  if (existsSync(file)) return keyPairFromPrivate(Buffer.from(readFileSync(file, 'utf8').trim(), 'hex'))
  const key = generateKeyPair()
  writeFileSync(file, key.privateKey.toString('hex'), { mode: 0o600 })
  return key
}
const KEY = loadKey()
const ID = fingerprint(KEY.publicKey)

type Desktop = { publicKey: string; name: string; platform: string }
const pairedFile = join(DIR, 'paired.json')
let paired: Desktop[] = existsSync(pairedFile) ? (JSON.parse(readFileSync(pairedFile, 'utf8')) as Desktop[]) : []
const savePaired = () => writeFileSync(pairedFile, JSON.stringify(paired, null, 2))

// ---- sample state ----------------------------------------------------------

const now = Date.now()
const minutes = (n: number) => now - n * 60_000
const today = () => new Date().toISOString().slice(0, 10)

let appearance = { theme: flag('light') ? 'light' : 'dark', ink: flag('light') ? '#1d1f21' : '#d5dde2', font: 'system' }
let device = { battery: 76, charging: false, ringer: 'normal' as 'normal' | 'vibrate' | 'silent', dnd: false }
let media: Wire | null = {
  t: 'media.state',
  playing: true,
  title: 'Weightless',
  artist: 'Marconi Union',
  appName: 'Spotify',
  pkg: 'com.spotify.music',
  position: 61_000,
  duration: 480_000,
  art: null,
}
let liveUpdates: LiveUpdate[] = []
const ORDER_STAGES = ['Preparing your order', 'On the way, 12 min', 'Arriving in 2 min']
let orderStage = -1
let deep: { active: boolean; goal?: string; endsAt?: number } = { active: false }
let deepTimer: ReturnType<typeof setTimeout> | null = null
const profiles = [
  { id: 'personal', name: 'Personal' },
  { id: 'work', name: 'Work' },
]
let profileId = 'personal'
/** The fake phone's media volume, for device.volume. */
let volume = 7
const VOLUME_MAX = 15
let call: { state: 'ringing' | 'active' | 'idle'; number?: string; name?: string } = { state: 'idle' }

const APPS = [
  ['com.whatsapp', 'WhatsApp'],
  ['com.google.android.gm', 'Gmail'],
  ['com.spotify.music', 'Spotify'],
  ['com.google.android.apps.maps', 'Maps'],
  ['com.android.chrome', 'Chrome'],
  ['com.google.android.calendar', 'Calendar'],
  ['in.swiggy.android', 'Swiggy'],
  ['com.ubercab', 'Uber'],
  ['org.telegram.messenger', 'Telegram'],
  ['com.google.android.youtube', 'YouTube'],
  ['com.google.android.apps.photos', 'Photos'],
  ['com.slack', 'Slack'],
].map(([pkg, label]) => ({ pkg, label }))

const notifications: Notif[] = [
  {
    key: 'n1',
    pkg: 'com.whatsapp',
    appName: 'WhatsApp',
    title: 'Ananya',
    text: 'Are we still on for dinner?',
    time: minutes(3),
    canReply: true,
    actions: [{ id: 'read', title: 'Mark as read' }],
    messages: [
      { sender: 'Ananya', text: 'Hey!', time: minutes(5) },
      { sender: 'Ananya', text: 'Are we still on for dinner?', time: minutes(3) },
    ],
    silent: false,
  },
  { key: 'n2', pkg: 'com.google.android.gm', appName: 'Gmail', title: 'Your order has shipped', text: 'Arriving Thursday. Track your package.', time: minutes(22), canReply: false, actions: [{ id: 'archive', title: 'Archive' }], silent: false },
  { key: 'n3', pkg: 'com.google.android.calendar', appName: 'Calendar', title: 'Design review', text: 'In 30 min, Room 4', time: minutes(40), canReply: false, actions: [], silent: true },
  { key: 'n4', pkg: 'com.slack', appName: 'Slack', title: '#launch', text: 'Rahul: build is green, shipping at 5', time: minutes(70), canReply: true, actions: [], silent: false },
]

const threads: SmsThread[] = [
  { threadId: 't1', address: '+919800000001', name: 'Mom', snippet: 'Call me when you are free', time: minutes(12), unread: true },
  { threadId: 't2', address: 'AX-HDFCBK', snippet: 'Rs 450.00 spent on your card at Blue Tokai', time: minutes(95), unread: false },
  { threadId: 't3', address: '+919800000002', name: 'Rahul', snippet: 'See you at 7', time: minutes(60 * 26), unread: false },
]
const messages: SmsMessage[] = [
  { id: 'm1', threadId: 't1', address: '+919800000001', body: 'Did you eat?', time: minutes(60), out: false },
  { id: 'm2', threadId: 't1', address: '+919800000001', body: 'Yes, just now', time: minutes(55), out: true },
  { id: 'm3', threadId: 't1', address: '+919800000001', body: 'Call me when you are free', time: minutes(12), out: false },
  { id: 'm4', threadId: 't2', address: 'AX-HDFCBK', body: 'Rs 450.00 spent on your card at Blue Tokai', time: minutes(95), out: false },
  { id: 'm5', threadId: 't3', address: '+919800000002', body: 'Dinner tomorrow?', time: minutes(60 * 27), out: true },
  { id: 'm6', threadId: 't3', address: '+919800000002', body: 'See you at 7', time: minutes(60 * 26), out: false },
]

const contacts = [
  { name: 'Ananya Rao', numbers: ['+91 98000 00011'] },
  { name: 'Mom', numbers: ['+91 98000 00001'] },
  { name: 'Rahul Mehta', numbers: ['+91 98000 00002', '+91 22 4000 0002'] },
  { name: 'Riya', numbers: ['+91 98000 00013'] },
]

/** ISO day [n] days from today, in local time like the phone's task days. */
const dayFrom = (n: number) => {
  const d = new Date(now + n * 86_400_000)
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`
}
const task = (id: string, text: string, day: number, order: number, extra: Partial<SyncItem> = {}): SyncItem => ({
  id, text, done: false, createdAt: minutes(300 - order), completedAt: null, order, rolledFrom: null, rolledTo: null, date: dayFrom(day), ...extra,
})
const spend = (id: string, amount: number, category: string, merchant: string, remark: string, day: number, hour = 13): SyncItem => ({
  id, amount, currency: 'INR', category, merchant, remark, day: dayFrom(-day), time: now - day * 86_400_000 - (13 - hour) * 3_600_000,
})
/** Phone weekdays: Monday = 1 … Sunday = 7. */
const isoWeekday = ((new Date(now).getDay() + 6) % 7) + 1

const sync: Record<SyncKind, SyncItem[]> = {
  tasks: [
    task('k1', 'Send the invoice', 0, 0, { time: '11:00' }),
    task('k2', 'Book train tickets', 0, 1),
    task('k3', 'Water the plants', 0, 2, { done: true, completedAt: minutes(30) }),
    task('k4', 'Reply to the landlord about the lease renewal and ask whether the parking spot is still included', 0, 3),
    task('k5', 'Pick up dry cleaning', 0, 4, { done: true, completedAt: minutes(90) }),
    task('k6', 'Call mom', 1, 0, { time: '21:00' }),
    task('k7', 'Dentist', 3, 0, { time: '16:00' }),
    task('k8', 'Pay credit card bill', 3, 1),
    task('k9', 'Plan the weekend trip', 6, 0),
  ],
  spends: [
    spend('s1', 450, 'Food', 'Blue Tokai', 'Coffee', 0, 9),
    spend('s2', 1299, 'Shopping', 'Amazon', '', 0, 12),
    spend('s3', 220, 'Travel', 'Uber', 'Ride home', 1, 20),
    spend('s4', 860, 'Food', 'Swiggy', 'Dinner', 2, 21),
    spend('s5', 2400, 'Bills', 'Airtel', 'Broadband', 4),
    spend('s6', 180, 'Travel', 'Namma Metro', '', 6, 9),
    spend('s7', 3200, 'Groceries', 'BigBasket', '', 8),
    spend('s8', 540, 'Food', 'Blue Tokai', '', 9, 10),
    spend('s9', 1500, 'Health', 'Apollo Pharmacy', '', 12),
    spend('s10', 999, 'Shopping', '', 'Gift', 15),
    spend('s11', 7600, 'Bills', 'BESCOM', 'Electricity', 18),
    spend('s12', 650, 'Food', 'Swiggy', '', 22, 20),
    spend('s13', 300, 'Travel', 'Uber', '', 27),
  ],
  habits: [
    { id: 'h1', name: 'Read 20 pages', startDate: '2026-10-01', enabled: true, order: 0, daysOfWeek: [1, 2, 3, 4, 5, 6, 7], doneToday: false, canTapToday: true, doneDays: 28, elapsedDays: 40 },
    { id: 'h2', name: 'Walk', startDate: '2026-10-10', enabled: true, order: 1, daysOfWeek: [1, 2, 3, 4, 5, 6, 7], doneToday: true, canTapToday: false, doneDays: 25, elapsedDays: 31 },
    { id: 'h3', name: 'No phone after 10', startDate: '2026-10-20', enabled: true, order: 2, daysOfWeek: [isoWeekday], doneToday: false, canTapToday: true, doneDays: 3, elapsedDays: 3 },
    { id: 'h4', name: 'Stretch', startDate: '2026-10-05', enabled: true, order: 3, daysOfWeek: [1, 2, 3, 4, 5].filter((d) => d !== isoWeekday), doneToday: false, canTapToday: false, doneDays: 12, elapsedDays: 18 },
    { id: 'h5', name: 'Journal', startDate: '2026-09-01', enabled: false, order: 4, daysOfWeek: [1, 2, 3, 4, 5, 6, 7], doneToday: false, canTapToday: false, doneDays: 9, elapsedDays: 30 },
  ],
  notes: [
    { id: '2026-11-08-201500.md', text: 'Wi-Fi at the studio: calm-guest', updated: minutes(60 * 30) },
    { id: '2026-11-10-091000.md', text: 'Gift ideas: a plant, a good pen, the blue notebook', updated: minutes(60 * 3) },
    { id: '2026-11-05-180000.md', text: 'Books to read\n- The Overstory\n- Piranesi\n- Four Thousand Weeks', updated: minutes(60 * 24 * 5) },
  ],
}

const BOT = 'Ponshi'
const PACKING = Buffer.from('# Packing\n\n- rain jacket\n- walking shoes\n- a good book\n')
/** Bytes of photos and files in chats, by attachment id; photos without bytes use a generated picture. */
const chatFiles = new Map<string, Buffer>([['a2.md', PACKING]])

const chats: { id: string; title: string; updated: number; messages: ChatMessage[] }[] = [
  { id: 'c1', title: 'Weekend trip ideas', updated: minutes(60 * 5), messages: [
    { role: 'user', text: 'Ideas for a quiet weekend near Bangalore? This is the view I liked last time.', time: minutes(60 * 5 + 0.15), attachments: [
      { id: 'a1.jpg', kind: 'image', name: 'IMG_2041.jpg', mime: 'image/jpeg', size: 412_000, w: 1600, h: 1200 },
      { id: 'a2.md', kind: 'file', name: 'packing.md', mime: 'text/markdown', size: PACKING.length },
    ] },
    { role: 'step', kind: 'thought', label: 'Picking calm places', detail: 'Short drives, little crowd, cool weather.', state: 'done', time: minutes(60 * 5 + 0.12) },
    { role: 'step', kind: 'tool', label: 'Checked the web', state: 'done', time: minutes(60 * 5 + 0.05) },
    { role: 'assistant', text: 'ooh that view is lovely. three easy picks:', time: minutes(60 * 5) },
    { role: 'assistant', text: '- **Coorg** for coffee estates and slow mornings\n- **Kabini** for a river stay and a safari\n- **Chikmagalur** for short hikes and cool air', time: minutes(60 * 5), sources: ['https://www.karnatakatourism.org/'] },
  ] },
  { id: 'c2', title: 'Pasta for two', updated: minutes(60 * 30), messages: [
    { role: 'user', text: 'Simple pasta for two with what is in the fridge: spinach, garlic, cheese', time: minutes(60 * 30 + 1) },
    { role: 'assistant', text: 'Boil 200 g pasta. Soften 3 cloves of garlic in olive oil, wilt the spinach, toss in the pasta with a splash of its water and the cheese. Pepper and done.', time: minutes(60 * 30) },
  ] },
]

// ---- generated images ------------------------------------------------------

const hasFfmpeg = spawnSync('ffmpeg', ['-version'], { stdio: 'ignore' }).status === 0
const PHOTO_DIR = join(tmpdir(), 'calmos-fake-photos')
mkdirSync(PHOTO_DIR, { recursive: true })
/** How long after sms.send the sent text shows up in threads and messages. */
const SMS_STORE_MS = 1500
const PHOTOS = Array.from({ length: PHOTO_COUNT }, (_, i) => ({ id: `p${i + 1}`, name: `IMG_2026110${(i % 9) + 1}_${1000 + i}.jpg`, time: minutes(i * 170 + 8), width: 1600, height: 1200 }))

function photoFile(id: string, thumb: boolean): { path: string; mime: string } {
  const i = Number(id.slice(1))
  const path = join(PHOTO_DIR, `${id}${thumb ? '-t' : ''}.${hasFfmpeg ? 'jpg' : 'png'}`)
  if (!existsSync(path)) {
    if (hasFfmpeg) {
      const size = thumb ? '256x192' : '1600x1200'
      spawnSync('ffmpeg', ['-v', 'error', '-f', 'lavfi', '-i', `gradients=s=${size}:seed=${i * 7}:n=3:duration=1`, '-frames:v', '1', '-q:v', '3', '-y', path])
    } else {
      const size = thumb ? 192 : 512
      const hue = (i * 47) % 360
      writeFileSync(path, png(size, (x, y) => hsl(hue + (x / size) * 40, 0.45, 0.35 + (y / size) * 0.3)))
    }
  }
  return { path, mime: hasFfmpeg ? 'image/jpeg' : 'image/png' }
}

/** Sample videos, one of each shape, with a tone so sound can be checked. Only with ffmpeg. */
const VIDEOS = VIDEOS_FROM
  ? readdirSync(VIDEOS_FROM)
      .filter((name) => name.endsWith('.mp4'))
      .map((name, i) => ({ id: `video:${name}`, name, time: minutes(95 + i), width: 1920, height: 1080, seconds: 600 }))
  : hasFfmpeg
  ? [
      { id: 'video:1', name: 'VID_20261113_0915.mp4', time: minutes(95), width: 1280, height: 720, seconds: 12 },
      { id: 'video:2', name: 'VID_20261112_1840.mp4', time: minutes(400), width: 720, height: 1280, seconds: 7 },
      { id: 'video:3', name: 'VID_20261111_0730.mp4', time: minutes(1100), width: 720, height: 720, seconds: 65 },
    ]
  : []

function videoFile(id: string, thumb: boolean): string | null {
  const video = VIDEOS.find((v) => v.id === id)
  if (!video) return null
  const n = id.slice('video:'.length)
  if (VIDEOS_FROM) return thumb ? null : join(VIDEOS_FROM, n)
  const path = join(PHOTO_DIR, `v${n}${thumb ? '-t.jpg' : '.mp4'}`)
  if (existsSync(path)) return path
  const size = `${video.width}x${video.height}`
  const source = ['-f', 'lavfi', '-i', `testsrc2=s=${size}:r=30:d=${video.seconds}`]
  if (thumb) spawnSync('ffmpeg', ['-v', 'error', ...source, '-frames:v', '1', '-vf', 'scale=256:256:force_original_aspect_ratio=decrease', '-q:v', '4', '-y', path])
  else {
    spawnSync('ffmpeg', [
      '-v', 'error', ...source, '-f', 'lavfi', '-i', `sine=frequency=440:duration=${video.seconds}`,
      '-c:v', 'libx264', '-pix_fmt', 'yuv420p', '-c:a', 'aac', '-shortest', '-movflags', '+faststart', '-y', path,
    ])
  }
  return existsSync(path) ? path : null
}

// Made once and kept in tmp, so the first photos.recent does not wait on ffmpeg.
for (const video of VIDEOS) {
  videoFile(video.id, false)
  videoFile(video.id, true)
}

function hsl(h: number, s: number, l: number): Rgba {
  const a = s * Math.min(l, 1 - l)
  const f = (n: number) => {
    const k = (n + h / 30) % 12
    return Math.round(255 * (l - a * Math.max(-1, Math.min(k - 3, 9 - k, 1))))
  }
  return [f(0), f(8), f(4), 255]
}

const iconCache = new Map<string, string>()
function appIcon(pkg: string): string {
  const cached = iconCache.get(pkg)
  if (cached) return cached
  const hue = [...createHash('md5').update(pkg).digest()].reduce((a, b) => a + b, 0) % 360
  const size = 96
  const data = png(size, (x, y) => {
    const dx = Math.abs(x - size / 2) / (size / 2 - 4)
    const dy = Math.abs(y - size / 2) / (size / 2 - 4)
    if (dx ** 4 + dy ** 4 > 1) return [0, 0, 0, 0]
    const inner = Math.hypot(x - size / 2, y - size / 2) < size * 0.2
    return inner ? [255, 255, 255, 235] : hsl(hue, 0.5, 0.45)
  }).toString('base64')
  iconCache.set(pkg, data)
  return data
}

// ---- phone files -----------------------------------------------------------

// A real folder in tmp shown to the computer as the phone's shared storage.
// `files off` turns Phone files off the way the phone's switch does.
const PHONE_ROOT = '/storage/emulated/0'
const STORAGE_DIR = resolve(option('storage', join(tmpdir(), 'calmos-fake-storage')))
const FILES_FEATURES = ['phonefiles', 'filesSearch', 'filesManager', 'filesReplace', 'filesRange']
let filesOn = true

/** A file's bytes, at the pace --slow asks for. */
async function* paced(path: string, range: { start?: number; end?: number } = {}) {
  for await (const chunk of createReadStream(path, { ...range, highWaterMark: 240_000 })) {
    if (SLOW) await new Promise((resolve) => setTimeout(resolve, SLOW))
    yield chunk as Buffer
  }
}

/** A tiny one-page PDF, so the computer's preview has something to show. */
function samplePdf(): string {
  const objects = [
    '<< /Type /Catalog /Pages 2 0 R >>',
    '<< /Type /Pages /Kids [3 0 R] /Count 1 >>',
    '<< /Type /Page /Parent 2 0 R /MediaBox [0 0 420 300] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>',
    '<< /Length 58 >>\nstream\nBT /F1 24 Tf 40 220 Td (Fake phone PDF) Tj ET\nendstream',
    '<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>',
  ]
  let out = '%PDF-1.4\n'
  const offsets = objects.map((body, i) => {
    const at = out.length
    out += `${i + 1} 0 obj\n${body}\nendobj\n`
    return at
  })
  const xref = out.length
  out += `xref\n0 ${objects.length + 1}\n0000000000 65535 f \n${offsets.map((o) => `${String(o).padStart(10, '0')} 00000 n \n`).join('')}`
  return `${out}trailer\n<< /Size ${objects.length + 1} /Root 1 0 R >>\nstartxref\n${xref}\n%%EOF\n`
}

function seedStorage() {
  if (existsSync(STORAGE_DIR)) return
  for (const folder of ['Download', 'DCIM/Camera', 'Documents', 'Pictures/Screenshots', 'Music', 'Android/data']) mkdirSync(join(STORAGE_DIR, folder), { recursive: true })
  writeFileSync(join(STORAGE_DIR, 'Download', 'notes.txt'), 'Groceries\n- milk\n- bread\n- coffee\n')
  writeFileSync(join(STORAGE_DIR, 'Download', 'trip.csv'), 'day,place,cost\n1,Goa,4200\n2,Gokarna,3100\n')
  writeFileSync(join(STORAGE_DIR, 'Download', 'archive.bin'), randomBytes(6 * 1024 * 1024))
  writeFileSync(join(STORAGE_DIR, 'Documents', 'ticket.pdf'), samplePdf())
  writeFileSync(join(STORAGE_DIR, 'Documents', 'readme.md'), '# Fake phone\n\nFiles here live in a tmp folder on this computer.\n')
  writeFileSync(join(STORAGE_DIR, '.nomedia'), '')
  for (const photo of PHOTOS.slice(0, 8)) {
    const file = photoFile(photo.id, false)
    copyFileSync(file.path, join(STORAGE_DIR, 'DCIM/Camera', photo.name.replace(/\.jpg$/, extname(file.path))))
  }
}
seedStorage()

const MIMES: Record<string, string> = { '.jpg': 'image/jpeg', '.png': 'image/png', '.pdf': 'application/pdf', '.txt': 'text/plain', '.md': 'text/markdown', '.csv': 'text/csv', '.mp4': 'video/mp4' }

/** The folder behind a phone path, or null for anything outside shared storage. */
function storagePath(path: string): string | null {
  if (!path.startsWith('/') || path.includes('\0')) return null
  const clean = posix.normalize(path).replace(/(.)\/$/, '$1')
  if (clean !== PHONE_ROOT && !clean.startsWith(`${PHONE_ROOT}/`)) return null
  return join(STORAGE_DIR, clean.slice(PHONE_ROOT.length))
}

/** A single file or folder name the phone would accept. */
const validName = (name: string) => {
  const trimmed = name.trim()
  return trimmed && trimmed !== '.' && trimmed !== '..' && !/[/\0]/.test(trimmed) ? trimmed : null
}

function phoneEntry(path: string): PhoneEntry {
  const clean = posix.normalize(path).replace(/(.)\/$/, '$1')
  const stat = statSync(storagePath(clean)!)
  const mime = MIMES[extname(clean).toLowerCase()]
  return { name: basename(clean), path: clean, dir: stat.isDirectory(), size: stat.isDirectory() ? 0 : stat.size, modified: Math.round(stat.mtimeMs), ...(mime ? { mime } : {}) }
}

/** "name.ext", then "name (1).ext", in a phone folder. */
function freeName(folder: string, name: string): string {
  const ext = extname(name)
  const stem = name.slice(0, name.length - ext.length)
  let candidate = name
  for (let i = 1; existsSync(join(storagePath(folder)!, candidate)); i++) candidate = `${stem} (${i})${ext}`
  return candidate
}

const TRASH_DIR = join(tmpdir(), 'calmos-fake-trash')
let trashed: (PhoneEntry & { id: string; deleted: number })[] = []

/** Bytes of a file, or of everything in a folder. */
const bytesIn = (path: string): number => {
  const stat = statSync(path)
  return stat.isDirectory() ? readdirSync(path).reduce((n, name) => n + bytesIn(join(path, name)), 0) : stat.size
}

/** Everything in the storage, folders too when [dirs], hidden names only when [hidden]. */
function allFiles(dirs: boolean, hidden = false, folder = PHONE_ROOT): PhoneEntry[] {
  return readdirSync(storagePath(folder)!).flatMap((name) => {
    if (!hidden && name.startsWith('.')) return []
    const entry = phoneEntry(`${folder}/${name}`)
    return entry.dir ? [...(dirs ? [entry] : []), ...allFiles(dirs, hidden, entry.path)] : [entry]
  })
}

function toTrash(path: string) {
  const id = `${Date.now()}-${randomBytes(4).toString('hex')}`
  const entry = phoneEntry(path)
  mkdirSync(join(TRASH_DIR, id), { recursive: true })
  renameSync(storagePath(path)!, join(TRASH_DIR, id, entry.name))
  const item = { ...entry, id, deleted: Date.now() }
  trashed.unshift(item)
  return item
}

function handleFiles(peer: Peer, m: Wire, ok: (data?: object) => unknown, err: (code: string, msg: string) => unknown) {
  if (PLAY) return err('unsupported', "This version of CalmOS can't share phone files")
  if (!filesOn) return err('denied', 'Phone files is off on the phone')
  const str = (key: string) => (typeof m[key] === 'string' ? (m[key] as string) : '')
  const target = storagePath(str('path'))
  if (m.t === 'files.roots') return ok({ roots: [{ path: PHONE_ROOT, name: 'Internal storage', free: 41_200_000_000, total: 128_000_000_000 }] })
  if (m.t === 'files.search') {
    const words = str('q').toLowerCase().split(/\s+/).filter(Boolean)
    const hits = words.length ? allFiles(true).filter((e) => words.every((w) => e.name.toLowerCase().includes(w))) : []
    const limit = Number(m.limit) || 30
    return ok({ entries: hits.slice(0, limit), ...(hits.length > limit ? { truncated: true } : {}) })
  }
  if (m.t === 'files.recent') {
    const newest = allFiles(false).sort((a, b) => b.modified - a.modified)
    return ok({ entries: newest.slice(0, Number(m.limit) || 100).map((e) => ({ ...e, added: e.modified })) })
  }
  if (m.t === 'files.replace') {
    const name = validName(str('name'))
    if (!target || !existsSync(target)) return err('not_found', 'That is gone')
    if (!name) return err('failed', 'That name will not work')
    const dest = `${posix.dirname(str('path'))}/${name}`
    if (existsSync(storagePath(dest)!)) toTrash(dest)
    renameSync(target, storagePath(dest)!)
    return ok({ entry: phoneEntry(dest) })
  }
  if (m.t === 'files.trash' || m.t === 'files.move') {
    const paths = Array.isArray(m.paths) ? m.paths.map(String) : []
    const locals = paths.map(storagePath)
    if (!paths.length || locals.some((p) => !p || p === STORAGE_DIR)) return err('denied', 'Only files inside shared storage')
    if (locals.some((p) => !existsSync(p!))) return err('not_found', 'That is gone')
    if (m.t === 'files.trash') {
      return ok({ items: paths.map(toTrash), failed: 0 })
    }
    const to = storagePath(str('to'))
    if (!to || !existsSync(to)) return err('not_found', 'That is not a folder')
    if (paths.some((p) => str('to') === p || str('to').startsWith(`${p}/`))) return err('failed', "A folder can't go inside itself")
    const entries = paths.map((path, i) => {
      if (posix.dirname(path) === str('to')) return phoneEntry(path)
      const dest = `${str('to')}/${freeName(str('to'), basename(path))}`
      renameSync(locals[i]!, storagePath(dest)!)
      return phoneEntry(dest)
    })
    return ok({ entries, failed: 0 })
  }
  if (m.t === 'files.trashed') return ok({ items: trashed })
  if (m.t === 'files.restore' || m.t === 'files.trashEmpty') {
    const ids = Array.isArray(m.ids) ? m.ids.map(String) : null
    const items = trashed.filter((t) => !ids || ids.includes(t.id))
    const gone = (item: (typeof items)[number]) => (trashed = trashed.filter((t) => t !== item))
    if (m.t === 'files.trashEmpty') {
      for (const item of items) {
        rmSync(join(TRASH_DIR, item.id), { recursive: true, force: true })
        gone(item)
      }
      return ok({ deleted: items.length })
    }
    const entries = items.flatMap((item) => {
      try {
        const folder = posix.dirname(item.path)
        mkdirSync(storagePath(folder)!, { recursive: true })
        const dest = `${folder}/${freeName(folder, item.name)}`
        renameSync(join(TRASH_DIR, item.id, item.name), storagePath(dest)!)
        gone(item)
        return [phoneEntry(dest)]
      } catch {
        return []
      }
    })
    const asked = ids?.length ?? items.length
    if (asked && !entries.length) return err('failed', 'Could not put that back')
    return ok({ entries, failed: asked - entries.length })
  }
  if (m.t === 'files.delete') {
    const paths = Array.isArray(m.paths) ? m.paths.map(String) : []
    const locals = paths.map(storagePath)
    if (!paths.length || locals.some((p) => !p || p === STORAGE_DIR)) return err('denied', 'Only files inside shared storage')
    if (locals.some((p) => !existsSync(p!))) return err('not_found', 'That is gone')
    for (const p of locals) rmSync(p!, { recursive: true, force: true })
    return ok({ deleted: paths.length })
  }
  if (!target) return err('denied', 'Only files inside shared storage')
  if (!existsSync(target)) return err('not_found', 'That is gone')
  const isDir = statSync(target).isDirectory()
  switch (m.t) {
    case 'files.list': {
      if (!isDir) return err('failed', 'That is not a folder')
      const folder = phoneEntry(str('path')).path
      const entries = readdirSync(target)
        .map((name) => phoneEntry(`${folder}/${name}`))
        .sort((a, b) => a.name.toLowerCase().localeCompare(b.name.toLowerCase()))
      return ok({ path: folder, entries })
    }
    case 'files.stat':
      return ok({ entry: phoneEntry(str('path')) })
    case 'files.thumb': {
      if (/\.mp4$/i.test(target)) {
        const frame = spawnSync('ffmpeg', ['-v', 'error', '-i', target, '-frames:v', '1', '-vf', 'scale=320:320:force_original_aspect_ratio=decrease', '-f', 'mjpeg', '-'])
        return frame.stdout?.length ? ok({ data: frame.stdout.toString('base64') }) : err('not_found', 'No picture for that file')
      }
      if (!/\.(jpg|png)$/i.test(target)) return err('not_found', 'No picture for that file')
      return ok({ data: readFileSync(target).toString('base64') })
    }
    case 'files.usage': {
      const folder = phoneEntry(str('path')).path
      const files = allFiles(false, true).filter((e) => e.path.startsWith(`${folder}/`))
      const items = readdirSync(target).map((name) => {
        const entry = phoneEntry(`${folder}/${name}`)
        const under = files.filter((e) => e.path === entry.path || e.path.startsWith(`${entry.path}/`))
        return { ...entry, size: under.reduce((n, e) => n + e.size, 0), files: under.length }
      })
      const bySize = <T extends { size: number }>(list: T[]) => list.sort((a, b) => b.size - a.size)
      return ok({ path: folder, total: items.reduce((n, i) => n + i.size, 0), items: bySize(items), biggest: bySize(files).slice(0, 60), trash: trashed.reduce((n, t) => n + bytesIn(join(TRASH_DIR, t.id)), 0) })
    }
    case 'files.get': {
      if (isDir) return err('failed', 'That is a folder')
      const entry = phoneEntry(str('path'))
      const { size } = entry
      const ranged = m.offset !== undefined || m.length !== undefined
      const offset = Number(m.offset) || 0
      if (ranged && offset >= size) return err('failed', 'Past the end')
      const length = Number(m.length) > 0 ? Math.min(Number(m.length), size - offset) : size - offset
      const stream = peer.allocStream()
      ok({ stream, name: entry.name, size, mime: entry.mime ?? 'application/octet-stream', modified: entry.modified, ...(ranged ? { offset, length } : {}) })
      if (ranged) log(`file ${entry.name} bytes ${offset}+${length} of ${size}`)
      void peer.sendStream(stream, paced(target, ranged ? { start: offset, end: offset + length - 1 } : {}))
      return
    }
    case 'files.mkdir':
    case 'files.rename': {
      const name = validName(str('name'))
      if (!name) return err('failed', 'That name will not work')
      const folder = m.t === 'files.mkdir' ? phoneEntry(str('path')).path : posix.dirname(phoneEntry(str('path')).path)
      const dest = `${folder}/${name}`
      const local = storagePath(dest)!
      const caseOnly = m.t === 'files.rename' && dest.toLowerCase() === phoneEntry(str('path')).path.toLowerCase()
      if (existsSync(local) && !caseOnly) return err('busy', `${name} is already there`)
      if (m.t === 'files.mkdir') mkdirSync(local)
      else renameSync(target, local)
      return ok({ entry: phoneEntry(dest) })
    }
    case 'files.put': {
      const stream = Number(m.stream)
      const name = validName(str('name'))
      const refuse = (code: string, msg: string) => {
        err(code, msg)
        peer.send({ t: 'stream.cancel', stream })
      }
      if (!isDir) return refuse('failed', 'That is not a folder')
      if (!name) return refuse('failed', 'That name will not work')
      const folder = phoneEntry(str('path')).path
      const dest = `${folder}/${freeName(folder, name)}`
      const local = storagePath(dest)!
      const out = createWriteStream(`${local}.part`)
      log(`receiving ${dest} (${m.size} bytes)`)
      peer.acceptStream(stream, {
        data: (chunk) => out.write(chunk),
        end: (fine) =>
          out.end(() => {
            if (!fine) {
              rmSync(`${local}.part`, { force: true })
              return err('failed', 'The file did not arrive whole')
            }
            renameSync(`${local}.part`, local)
            ok({ entry: phoneEntry(dest) })
          }),
      })
      return
    }
  }
}

// ---- connections -----------------------------------------------------------

let pairingOpen = true
let pendingPair: { peer: Peer; desktop: Desktop; code: string } | null = null
const sessions = new Set<Peer>()
let screen: { peer: Peer; stream: number; width: number; height: number; ffmpeg: ChildProcess | null; timer: ReturnType<typeof setInterval> | null } | null = null

const broadcast = (message: Wire) => {
  for (const peer of sessions) peer.send(message)
}

/** Threads read on the phone, to desktops that list readSync. */
function smsReadOnPhone(threadIds: string[]) {
  for (const peer of sessions) if (desktopFeatures.get(peer)?.includes('readSync')) peer.send({ t: 'sms.read', threadIds })
}

/** What each connected desktop listed in its last hello. */
const desktopFeatures = new WeakMap<Peer, string[]>()
const noteFeatures = (peer: Peer, hello: Wire) => desktopFeatures.set(peer, Array.isArray(hello.features) ? hello.features.map(String) : [])

function features(): string[] {
  return FEATURES.filter((f) => !WITHOUT.includes(f) && !(PLAY && FULL_ONLY.includes(f)) && (!FILES_FEATURES.includes(f) || filesOn))
}

function startSession(peer: Peer, desktop: Desktop) {
  sessions.add(peer)
  log(`connected: ${desktop.name}`)
  peer.send({ t: 'hello', v: 1, app: '0.0.70-fake', features: features() })
  peer.send({ t: 'appearance', ...appearance })
  peer.send({ t: 'device.status', ...device })
  if (media) peer.send(media)
  peer.send({ t: 'live.state', items: liveUpdates })
  peer.send({ t: 'deep.state', ...deep })
  peer.send({ t: 'profile.state', id: profileId, name: profiles.find((p) => p.id === profileId)!.name, profiles })
  if (call.state !== 'idle') peer.send({ t: 'call.state', ...call })
  peer.onClose = () => {
    sessions.delete(peer)
    if (screen?.peer === peer) stopScreen()
    log(`disconnected: ${desktop.name}`)
  }
  const answer = (message: Wire) => {
    try {
      handle(peer, desktop, message)
    } catch (error) {
      log('handler failed', message.t, error)
      if (typeof message.id === 'number') peer.replyError(message.id, 'failed', 'The fake phone hit an error')
    }
  }
  peer.onMessage = (message) => {
    if (DELAY > 0 && typeof message.id === 'number') setTimeout(() => answer(message), DELAY)
    else answer(message)
  }
}

const server = createServer((socket: Socket) => void accept(socket))
async function accept(socket: Socket) {
  socket.on('error', () => {})
  let result
  try {
    result = await respond(socket, KEY, Buffer.from(JSON.stringify({ name: NAME, platform: 'android', pairing: pairingOpen })))
  } catch (error) {
    log('handshake failed:', error instanceof Error ? error.message : error)
    socket.destroy()
    return
  }
  const { channel, initiatorPayload } = result
  const hello = JSON.parse(initiatorPayload.toString()) as { name: string; platform: string; mode: 'pair' | 'connect' }
  const desktop: Desktop = { publicKey: channel.result.remoteStatic.toString('hex'), name: hello.name, platform: hello.platform }
  const peer = new Peer(channel, 'phone')

  if (hello.mode === 'connect') {
    if (!paired.some((d) => d.publicKey === desktop.publicKey)) {
      log(`refused ${desktop.name}: not paired`)
      peer.close()
      return
    }
    // The desktop says hello first; answer once it does.
    peer.onMessage = (m) => {
      if (m.t !== 'hello') return
      noteFeatures(peer, m)
      startSession(peer, desktop)
    }
    return
  }

  if (!pairingOpen) {
    peer.close()
    return
  }
  const code = pairingCode(channel.result.handshakeHash)
  pendingPair = { peer, desktop, code }
  log(`pair request from ${desktop.name} (${desktop.platform}), code ${code}`)
  peer.onClose = () => {
    if (pendingPair?.peer === peer) pendingPair = null
  }
  peer.onMessage = (m) => {
    if (m.t === 'pair.no') {
      log('the desktop cancelled pairing')
      pendingPair = null
      peer.close()
    }
    if (m.t === 'hello' && pendingPair === null && paired.some((d) => d.publicKey === desktop.publicKey)) {
      noteFeatures(peer, m)
      startSession(peer, desktop)
    }
  }
  if (MANUAL) log('type `pair` to accept or `no` to refuse')
  else setTimeout(() => acceptPair(), 1800)
}

function acceptPair() {
  if (!pendingPair) return
  const { peer, desktop } = pendingPair
  pendingPair = null
  paired = [desktop, ...paired.filter((d) => d.publicKey !== desktop.publicKey)]
  savePaired()
  peer.send({ t: 'pair.ok', phoneName: NAME })
  log(`paired with ${desktop.name}`)
}

// ---- requests --------------------------------------------------------------

function handle(peer: Peer, desktop: Desktop, m: Wire) {
  const id = typeof m.id === 'number' ? m.id : null
  // Lists go back as `same` or with their `hash` to a computer that lists `same`, as the phone does.
  const ok = (data: object = {}) => id !== null && peer.replyTo(m, data)
  const err = (code: string, msg: string) => id !== null && peer.replyError(id, code, msg)
  const str = (key: string) => (typeof m[key] === 'string' ? (m[key] as string) : '')
  if (LOG_REQUESTS && id !== null) log(`request ${m.t}`)

  switch (m.t) {
    case 'hello':
      noteFeatures(peer, m)
      log(`${desktop.name} clipboard sync ${Array.isArray(m.features) && m.features.includes('clipboard') ? 'on' : 'off'}`)
      return
    case 'pong':
      return
    case 'unpair':
      paired = paired.filter((d) => d.publicKey !== desktop.publicKey)
      savePaired()
      log(`${desktop.name} unpaired`)
      peer.close()
      return
    case 'notif.list':
      return ok({ items: notifications })
    case 'notif.history': {
      if (m.off) {
        notifLog.length = 0
        log('notification history is off there')
        return ok({ log: '', items: [], last: 0 })
      }
      const after = m.log === NOTIF_LOG && typeof m.after === 'number' ? m.after : 0
      const items = notifLog.filter((n) => n.n > after).slice(0, 50)
      return ok({ log: NOTIF_LOG, items, last: items.at(-1)?.n ?? after })
    }
    case 'notif.dismiss': {
      const i = notifications.findIndex((n) => n.key === str('key'))
      if (i >= 0) notifications.splice(i, 1)
      log('dismissed', str('key'))
      return
    }
    case 'notif.reply':
      log(`reply to ${str('key')}: ${str('text')}`)
      return ok()
    case 'notif.action':
      log(`action ${str('actionId')} on ${str('key')}`)
      return ok()
    case 'app.icon':
      return ok({ data: appIcon(str('pkg')) })
    case 'sms.threads':
      if (PLAY) return err('unsupported', "This version of CalmOS can't share text messages")
      return ok({ threads: [...threads].sort((a, b) => b.time - a.time).slice(0, Number(m.limit) || 50) })
    case 'sms.messages':
      if (PLAY) return err('unsupported', "This version of CalmOS can't share text messages")
      return ok({ messages: messages.filter((x) => x.threadId === str('threadId')) })
    case 'sms.read': {
      if (PLAY) return err('unsupported', "This version of CalmOS can't share text messages")
      // Like a texting app whose notification has Mark as read: the thread is read on the phone too.
      const thread = threads.find((t) => t.threadId === str('threadId'))
      if (!thread) return err('not_found', 'That conversation is gone')
      if (thread.unread) {
        thread.unread = false
        setTimeout(() => smsReadOnPhone([thread.threadId]), SMS_STORE_MS)
      }
      log(`read ${thread.threadId} from ${desktop.name}`)
      return ok({ how: 'app' })
    }
    case 'sms.send': {
      if (PLAY) return err('unsupported', "This version of CalmOS can't share text messages")
      const address = str('address')
      const body = str('body')
      const time = Date.now()
      // Like Android: the reply comes at once, and the text is stored a moment later.
      setTimeout(() => {
        let thread = threads.find((t) => t.address === address)
        if (!thread) {
          thread = { threadId: `t${threads.length + 1}`, address, snippet: '', time, unread: false }
          threads.push(thread)
        }
        const message: SmsMessage = { id: randomUUID(), threadId: thread.threadId, address, body, time, out: true }
        messages.push(message)
        thread.snippet = message.body
        thread.time = message.time
        log(`sms to ${address}: ${message.body}`)
      }, SMS_STORE_MS)
      return ok()
    }
    case 'call.answer':
      if (call.state !== 'ringing') return err('not_found', 'No call is ringing')
      setCall({ ...call, state: 'active' })
      return ok()
    case 'call.decline':
      setCall({ state: 'idle' })
      return ok()
    case 'call.dial':
      log(`dialing ${str('number')}`)
      setCall({ state: 'active', number: str('number') })
      return ok()
    case 'contacts.search': {
      const q = str('q').toLowerCase()
      return ok({ contacts: contacts.filter((c) => c.name.toLowerCase().includes(q) || c.numbers.some((n) => n.replace(/\D/g, '').includes(q.replace(/\D/g, '') || '#'))) })
    }
    case 'calllog.list': {
      if (PLAY) return err('unsupported', "This version of CalmOS can't share call history")
      const now = Date.now()
      const calls = [
        { callId: 'c1', number: '+91 98000 00011', name: 'Mom', type: 'missed', time: now - 20 * 60_000, duration: 0, new: true },
        { callId: 'c2', number: '+91 98000 00011', name: 'Mom', type: 'missed', time: now - 25 * 60_000, duration: 0 },
        { callId: 'c3', number: '555 0100', type: 'out', time: now - 3 * 3600_000, duration: 252_000 },
        { callId: 'c4', number: '', hidden: true, type: 'rejected', time: now - 26 * 3600_000, duration: 0 },
        { callId: 'c5', number: '555 0177', name: 'Ben', type: 'in', time: now - 50 * 3600_000, duration: 45_000, video: true },
      ]
      return ok({ calls: calls.slice(0, Number(m.limit) || 100) })
    }
    case 'mms.send': {
      if (PLAY) return err('unsupported', "This version of CalmOS can't share text messages")
      const attachments = Array.isArray(m.attachments) ? m.attachments.length : 0
      log(`mms to ${Array.isArray(m.addresses) ? m.addresses.join(', ') : '?'}: ${str('body')} (${attachments} attachments, not stored)`)
      return ok()
    }
    case 'clip.set':
      log(`clipboard: ${str('text')}`)
      return
    case 'link.open':
      log(`open link: ${str('url')}`)
      return
    case 'file.offer': {
      const stream = Number(m.stream)
      const path = join(DIR, 'received', str('name').replace(/[/\\]/g, '_') || 'file')
      const out = createWriteStream(path)
      log(`receiving ${str('name')} (${m.size} bytes)`)
      peer.acceptStream(stream, {
        data: (chunk) => out.write(chunk),
        end: (fine) => {
          out.end()
          log(fine ? `saved ${path}` : `transfer of ${str('name')} stopped`)
        },
      })
      return
    }
    case 'photos.recent': {
      const photos = PHOTOS.map((p) => ({ ...p, added: p.time, size: 400_000 + Number(p.id.slice(1)) * 12_345 }))
      // Like the phone: videos only for a computer that said it knows them.
      const videos = desktopFeatures.get(peer)?.includes('videos')
        ? VIDEOS.map(({ seconds, ...v }) => ({ ...v, added: v.time, size: statSync(videoFile(v.id, false) ?? '').size, kind: 'video', duration: seconds * 1000, mime: 'video/mp4' }))
        : []
      const list = [...photos, ...videos].sort((a, b) => b.time - a.time)
      return ok({ photos: list.filter((p) => !m.before || p.time < Number(m.before)).slice(0, Number(m.limit) || 60) })
    }
    case 'photos.thumb': {
      const photoId = str('photoId')
      const path = photoId.startsWith('video:') ? videoFile(photoId, true) : photoFile(photoId, true).path
      if (!path) return err('not_found', 'No such video')
      return ok({ data: readFileSync(path).toString('base64') })
    }
    case 'photos.get': {
      if (str('photoId').startsWith('video:')) {
        const video = VIDEOS.find((v) => v.id === str('photoId'))
        const path = videoFile(str('photoId'), false)
        if (!video || !path) return err('not_found', 'That video is gone')
        const size = statSync(path).size
        const offset = Number(m.offset) || 0
        if (offset >= size) return err('failed', 'Past the end')
        const length = Number(m.length) > 0 ? Math.min(Number(m.length), size - offset) : size - offset
        const ranged = m.offset !== undefined || m.length !== undefined
        const stream = peer.allocStream()
        ok({ stream, name: video.name, size, mime: 'video/mp4', ...(ranged ? { offset, length } : {}) })
        log(`video ${video.id} bytes ${offset}+${length} of ${size}`)
        void peer.sendStream(stream, paced(path, { start: offset, end: offset + length - 1 }))
        return
      }
      const photo = PHOTOS.find((p) => p.id === str('photoId'))
      if (!photo) return err('not_found', 'No such photo')
      const file = photoFile(photo.id, false)
      const bytes = readFileSync(file.path)
      const stream = peer.allocStream()
      ok({ stream, name: photo.name.replace(/\.jpg$/, hasFfmpeg ? '.jpg' : '.png'), size: bytes.length, mime: file.mime })
      void peer.sendStream(stream, [bytes])
      return
    }
    case 'files.roots':
    case 'files.list':
    case 'files.stat':
    case 'files.get':
    case 'files.put':
    case 'files.mkdir':
    case 'files.rename':
    case 'files.delete':
    case 'files.search':
    case 'files.move':
    case 'files.thumb':
    case 'files.recent':
    case 'files.usage':
    case 'files.trash':
    case 'files.replace':
    case 'files.trashed':
    case 'files.restore':
    case 'files.trashEmpty':
      return void handleFiles(peer, m, ok, err)
    case 'device.status':
      return ok(device)
    case 'ringer.set':
      setDevice({ ringer: m.mode as typeof device.ringer })
      return ok()
    case 'dnd.set':
      setDevice({ dnd: m.on === true })
      return ok()
    case 'device.volume': {
      const level = typeof m.level === 'number' ? m.level : volume + (m.step === 1 ? 1 : m.step === -1 ? -1 : 0)
      volume = Math.max(0, Math.min(VOLUME_MAX, Math.round(level)))
      log(`media volume ${volume}/${VOLUME_MAX}`)
      return ok({ level: volume, min: 0, max: VOLUME_MAX })
    }
    case 'launcher.caps':
      return ok({ screens: ['notifications', 'apps', 'search', 'tasks', 'settings'], dndAccess: true })
    case 'launcher.open': {
      const screen = str('screen')
      if (!['notifications', 'apps', 'search', 'tasks', 'settings', 'dnd_access'].includes(screen)) return err('unsupported', `This phone can't open ${screen}`)
      log(`open the home screen's ${screen}`)
      return ok()
    }
    case 'find.ring':
      log(m.on ? 'RINGING LOUDLY' : 'stopped ringing')
      return ok()
    case 'media.control':
      mediaControl(str('action'))
      return ok()
    case 'apps.list':
      return ok({ apps: APPS })
    case 'app.open':
      log(`open ${str('pkg')}${m.shortcutId ? ` shortcut ${str('shortcutId')}` : ''}`)
      return ok()
    case 'app.shortcuts':
      return ok({ shortcuts: str('pkg') === 'com.whatsapp' ? [{ id: 'ananya', label: 'Ananya' }, { id: 'camera', label: 'Camera' }] : str('pkg') === 'com.google.android.apps.maps' ? [{ id: 'home', label: 'Home' }, { id: 'work', label: 'Work' }] : [] })
    case 'deep.state':
      return ok(deep)
    case 'deep.start': {
      const length = Number(m.minutes)
      if (![25, 50, 90].includes(length)) return err('failed', 'Pick 25, 50 or 90 minutes')
      setDeep({ active: true, goal: str('goal') || undefined, endsAt: Date.now() + length * 60_000 })
      return ok()
    }
    case 'deep.end':
      setDeep({ active: false })
      return ok()
    case 'profile.set': {
      const profile = profiles.find((p) => p.id === str('profileId'))
      if (!profile) return err('not_found', 'No such profile')
      profileId = profile.id
      broadcast({ t: 'profile.state', id: profile.id, name: profile.name, profiles })
      return ok()
    }
    case 'sync.list': {
      const kind = str('kind') as SyncKind
      if (!sync[kind]) return err('unsupported', 'Unknown list')
      return ok({ items: sync[kind] })
    }
    case 'sync.upsert':
      return syncUpsert(str('kind') as SyncKind, (m.item ?? {}) as Partial<SyncItem>, ok, err)
    case 'sync.delete': {
      const kind = str('kind') as SyncKind
      if (kind === 'spends') return err('unsupported', 'Spends cannot be deleted from the computer')
      if (!sync[kind]) return err('unsupported', 'Unknown list')
      sync[kind] = sync[kind].filter((i) => i.id !== str('itemId'))
      broadcast({ t: 'sync.changed', kind })
      return ok()
    }
    case 'screentime.days':
      return ok({ days: screenTime(Math.min(7, Number(m.days) || 7)) })
    case 'assistant.ask':
      return void assistant(peer, id, str('text') || `choice ${str('choice')}`)
    case 'chats.list':
      return ok({ chats: chats.map(({ id: chatId, title, updated }) => ({ id: chatId, title, updated })), bot: BOT })
    case 'chats.get': {
      const chat = chats.find((c) => c.id === str('chatId'))
      return chat ? ok({ chatId: chat.id, title: chat.title, messages: chat.messages }) : err('not_found', 'No such chat')
    }
    case 'chats.send':
      return void chatTurn(peer, id, str('text'), str('chatId'), receiveUploads(peer, (m.attachments ?? []) as ChatUpload[]))
    case 'chats.thumb': {
      const bytes = chatFiles.get(str('attachmentId'))
      if (bytes && bytes.length < 48_000 && /\.(jpg|png)$/.test(str('attachmentId'))) return ok({ data: bytes.toString('base64') })
      return ok({ data: readFileSync(photoFile('p3', true).path).toString('base64') })
    }
    case 'chats.file': {
      const attachmentId = str('attachmentId')
      const bytes = chatFiles.get(attachmentId) ?? (attachmentId.endsWith('.jpg') ? readFileSync(photoFile('p3', false).path) : null)
      if (!bytes) return err('not_found', 'That file is gone')
      const stream = peer.allocStream()
      ok({ stream, size: bytes.length, mime: attachmentId.endsWith('.md') ? 'text/markdown' : 'image/jpeg' })
      void peer.sendStream(stream, [bytes])
      return
    }
    case 'screen.start':
      return startScreen(peer, id, Number(m.maxSize) || 1280)
    case 'screen.set':
      // The test picture keeps its size; a real phone switches to the size asked for.
      if (!screen || screen.peer !== peer) return err('denied', "Show the phone's screen on this computer first")
      return ok({ width: screen.width, height: screen.height, ...(m.awake !== undefined ? { awake: false } : {}) })
    case 'screen.stop':
      stopScreen()
      return
    default:
      if (id !== null) err('unsupported', `The fake phone does not know ${m.t}`)
      else log('unknown event', m.t)
  }
}

function syncUpsert(kind: SyncKind, item: Partial<SyncItem>, ok: (d?: object) => unknown, err: (c: string, m: string) => unknown) {
  if (!sync[kind]) return err('unsupported', 'Unknown list')
  let saved: SyncItem
  if (!item.id) {
    // Like the phone's TasksRepository: a day holds at most 8 tasks.
    if (kind === 'tasks' && sync.tasks.filter((t) => t.date === (item.date ?? dayFrom(0))).length >= 8) return err('busy', 'That day is full')
    const fresh: Record<SyncKind, () => SyncItem> = {
      tasks: () => {
        const date = typeof item.date === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(item.date) ? item.date : dayFrom(0)
        const time = typeof item.time === 'string' && /^\d{2}:\d{2}$/.test(item.time) ? item.time : undefined
        const order = Math.max(-1, ...sync.tasks.filter((t) => t.date === date).map((t) => Number(t.order))) + 1
        return { id: randomUUID(), text: String(item.text ?? ''), done: false, createdAt: Date.now(), completedAt: null, order, date, ...(time ? { time } : {}) }
      },
      spends: () => ({ id: randomUUID(), amount: Number(item.amount), currency: 'INR', category: String(item.category ?? 'Other'), merchant: '', remark: String(item.note ?? ''), day: today(), time: Date.now() }),
      habits: () => ({ id: randomUUID(), name: String(item.name ?? ''), startDate: today(), enabled: true, order: sync.habits.length, daysOfWeek: [1, 2, 3, 4, 5, 6, 7], doneToday: false, canTapToday: true, doneDays: 0, elapsedDays: 0 }),
      notes: () => ({ id: randomUUID(), text: String(item.text ?? ''), updated: Date.now() }),
    }
    saved = fresh[kind]()
    sync[kind] = [...sync[kind], saved]
  } else {
    const old = sync[kind].find((i) => i.id === item.id)
    if (!old) return err('not_found', 'That item is gone')
    saved = { ...old, ...item, id: old.id }
    if (kind === 'tasks') saved.completedAt = saved.done ? Date.now() : null
    if (kind === 'notes') saved.updated = Date.now()
    if (kind === 'habits' && 'doneToday' in item) saved.canTapToday = !saved.doneToday
    sync[kind] = sync[kind].map((i) => (i.id === old.id ? saved : i))
  }
  ok({ item: saved })
  broadcast({ t: 'sync.changed', kind })
}

function screenTime(days: number) {
  const apps = [
    ['com.whatsapp', 'WhatsApp', 38],
    ['com.google.android.youtube', 'YouTube', 52],
    ['com.android.chrome', 'Chrome', 24],
    ['com.spotify.music', 'Spotify', 12],
    ['com.slack', 'Slack', 18],
  ] as const
  return Array.from({ length: days }, (_, i) => {
    const d = new Date()
    d.setDate(d.getDate() - (days - 1 - i))
    const date = `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`
    const wobble = (n: number) => Math.max(1, Math.round(n * (0.6 + ((d.getDate() * 13 + n) % 9) / 10)))
    return { date, apps: apps.map(([pkg, label, base]) => ({ pkg, label, minutes: wobble(base) })) }
  })
}

const sleep = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms))

async function assistant(peer: Peer, id: number | null, text: string) {
  if (id === null) return
  const lower = text.toLowerCase()
  if (/ride|cab|taxi/.test(lower)) {
    peer.reply(id, { text: 'Which app should book it?', failed: false, choices: [{ id: 'uber', label: 'Uber', detail: 'About 6 min away' }, { id: 'ola', label: 'Ola', detail: 'About 9 min away' }] })
    return
  }
  const answer = lower.startsWith('choice ')
    ? `Done. Booked with ${lower.slice(7) === 'ola' ? 'Ola' : 'Uber'}, the driver is on the way.`
    : lower.includes('name')
      ? `I'm ${BOT}.`
      : lower.includes('weather')
        ? 'Clear skies, **24 degrees** now, a light breeze this evening.'
        : `Here is a short answer about "${text}". This text comes from the fake phone, a word at a time, so streaming can be seen on the computer.`
  await sleep(900)
  for (const word of answer.split(/(?<= )/)) {
    peer.send({ t: 'assistant.delta', re: id, text: word })
    await sleep(45)
  }
  peer.reply(id, { text: answer, failed: false, sources: lower.includes('weather') ? ['https://weather.com/'] : [] })
}

/** Takes the photos and files a chat message announced; resolves with them once their bytes arrive. */
function receiveUploads(peer: Peer, uploads: ChatUpload[]): Promise<ChatAttachment[] | null> {
  return Promise.all(
    uploads.map(
      (upload) =>
        new Promise<ChatAttachment | null>((resolve) => {
          const parts: Buffer[] = []
          peer.acceptStream(upload.stream, {
            data: (chunk) => parts.push(chunk),
            end: (fine) => {
              if (!fine) return resolve(null)
              const image = upload.mime.startsWith('image/')
              const attachmentId = `${randomUUID()}.${image ? 'jpg' : (upload.name.split('.').pop() ?? 'txt')}`
              chatFiles.set(attachmentId, Buffer.concat(parts))
              log(`chat attachment ${upload.name} (${upload.size} bytes)`)
              resolve({ id: attachmentId, kind: image ? 'image' : 'file', name: upload.name, mime: upload.mime, size: upload.size, ...(image ? { w: 1600, h: 1200 } : {}) })
            },
          })
        }),
    ),
  ).then((all) => (all.includes(null) ? null : (all as ChatAttachment[])))
}

/** A chat turn the way the phone streams it: a thought, a tool step, then two persona bubbles. */
async function chatTurn(peer: Peer, id: number | null, text: string, chatId: string, uploads: Promise<ChatAttachment[] | null>) {
  if (id === null) return
  const attachments = await uploads
  if (!attachments) return void peer.replyError(id, 'failed', 'A file didn\'t arrive. Try again.')
  const started = Date.now()
  const step = (stepId: string, fields: object) => peer.send({ t: 'chats.step', re: id, stepId, ...fields })
  await sleep(500)
  step('t1.0', { kind: 'thought', label: 'Reading the question', state: 'active' })
  await sleep(1400)
  step('t1.0', { kind: 'thought', label: 'Reading the question', detail: 'Short answer, then one idea.', state: 'done' })
  step('tool1', { kind: 'tool', label: 'Checking the web…', state: 'active' })
  await sleep(1200)
  step('tool1', { kind: 'tool', label: 'Checked the web', state: 'done' })
  const bubbles = attachments.length
    ? [`got ${attachments.length === 1 ? 'it' : `all ${attachments.length}`}, thanks.`, 'that looks good to me. want me to keep it in mind for the trip?']
    : ['rain changes the plan a bit, honestly for the better.', 'try **Coorg**: misty estates, a warm homestay and long breakfasts. pack a light jacket.']
  for (const bubble of bubbles) {
    let first = true
    for (const word of bubble.split(/(?<= )/)) {
      peer.send({ t: 'assistant.delta', re: id, text: word, ...(first ? { bubble: true } : {}) })
      first = false
      await sleep(45)
    }
  }
  let chat = chats.find((c) => c.id === chatId)
  if (!chat) {
    chat = { id: `c${chats.length + 1}-${randomBytes(2).toString('hex')}`, title: text.slice(0, 40) || 'Photo', updated: Date.now(), messages: [] }
    chats.unshift(chat)
  }
  const now = Date.now()
  const turn: ChatMessage[] = [
    { role: 'user', text, time: started, ...(attachments.length ? { attachments } : {}) },
    { role: 'step', kind: 'thought', label: 'Reading the question', detail: 'Short answer, then one idea.', state: 'done', time: started + 500 },
    { role: 'step', kind: 'tool', label: 'Checked the web', state: 'done', time: started + 1900 },
    ...bubbles.map((bubble) => ({ role: 'assistant' as const, text: bubble, time: now })),
  ]
  chat.messages.push(...turn)
  chat.updated = now
  peer.reply(id, { chatId: chat.id, title: chat.title, text: bubbles.join('\n\n'), messages: turn })
}

// ---- state changes -------------------------------------------------------

function setDevice(patch: Partial<typeof device>) {
  device = { ...device, ...patch }
  broadcast({ t: 'device.status', ...device })
}

function setCall(next: typeof call) {
  call = next
  broadcast({ t: 'call.state', ...call })
  log(`call: ${call.state}${call.name ? ` ${call.name}` : ''}`)
}

function setDeep(next: typeof deep) {
  deep = next
  if (deepTimer) clearTimeout(deepTimer)
  if (deep.active && deep.endsAt) deepTimer = setTimeout(() => setDeep({ active: false }), deep.endsAt - Date.now())
  broadcast({ t: 'deep.state', ...deep })
  log(deep.active ? `deep mode on: ${deep.goal ?? ''}` : 'deep mode off')
}

function mediaControl(action: string) {
  if (!media) return
  if (action === 'play') media = { ...media, playing: true }
  if (action === 'pause') media = { ...media, playing: false }
  if (action === 'next') media = { ...media, title: 'Clair de Lune', artist: 'Debussy', position: 0, duration: 300_000 }
  if (action === 'prev') media = { ...media, title: 'Weightless', artist: 'Marconi Union', position: 0, duration: 480_000 }
  log(`media: ${action}`)
  broadcast(media)
}

// ---- screen ----------------------------------------------------------------

function startScreen(peer: Peer, id: number | null, maxSize: number) {
  if (id === null) return
  if (!hasFfmpeg) return void peer.replyError(id, 'unsupported', 'Install ffmpeg to send a test picture')
  stopScreen()
  const height = Math.min(maxSize, 1280) & ~1
  const width = Math.round((height * 9) / 19.5) & ~1
  const stream = peer.allocStream()
  const ffmpeg = spawn('ffmpeg', [
    '-v', 'error', '-re',
    '-f', 'lavfi', '-i', `testsrc2=size=${width}x${height}:rate=30`,
    '-c:v', 'libx264', '-profile:v', 'baseline', '-preset', 'ultrafast', '-tune', 'zerolatency',
    '-pix_fmt', 'yuv420p', '-x264-params', 'keyint=60:repeat-headers=1',
    '-bsf:v', 'h264_metadata=aud=insert', '-f', 'h264', '-',
  ])
  screen = { peer, stream, width, height, ffmpeg, timer: null }
  // Let the phone "ask" for consent first, like Android does.
  setTimeout(() => {
    if (screen?.stream !== stream) return
    peer.reply(id, { stream, width, height, codec: 'avc' })
    log(`screen started ${width}x${height}`)
    // What a real phone's status bar shows, for a desktop that draws its own (mirror.statusBar).
    if (desktopFeatures.get(peer)?.includes('mirror.statusBar')) {
      peer.send({
        t: 'screen.statusBar',
        h24: false,
        zone: 'Asia/Kolkata',
        offset: 330,
        battery: device.battery,
        charging: device.charging,
        ringer: device.ringer,
        dnd: device.dnd,
        wifi: true,
        wifiLevel: 3,
        cell: 2,
        cellType: '5G',
        data: false,
        noSim: false,
        airplane: false,
        bluetooth: true,
        btConnected: false,
        vpn: false,
        alarm: true,
        apps: [],
      })
    }
  }, 900)
  let buffer = Buffer.alloc(0)
  let frame = 0
  let skipping = false
  ffmpeg.stdout.on('data', (data: Buffer) => {
    buffer = Buffer.concat([buffer, data])
    // Units start at access unit delimiters (NAL type 9); a unit is ready once the next one starts.
    const auds = nalUnits(buffer).filter((n) => n.type === 9)
    if (auds.length < 2) return
    for (let i = 0; i + 1 < auds.length; i++) {
      const unit = buffer.subarray(auds[i].start, auds[i + 1].start)
      const types = nalUnits(unit).map((n) => n.type)
      const key = types.includes(5)
      const flags = (key ? FLAG_KEY : 0) | (types.includes(7) ? FLAG_CONFIG : 0)
      // When the link backs up, drop frames until the next key frame.
      if (peer.channel.pendingBytes > 2 * 1024 * 1024) skipping = true
      if (key) skipping = false
      if (!skipping && screen?.stream === stream) {
        for (const chunk of packAccessUnit(unit, flags, frame * 33_333)) peer.sendRawChunk(stream, Buffer.from(chunk))
      }
      frame++
    }
    buffer = buffer.subarray(auds[auds.length - 1].start)
  })
  ffmpeg.on('exit', () => {
    if (screen?.ffmpeg === ffmpeg) screen.ffmpeg = null
  })
}

function stopScreen() {
  if (!screen) return
  screen.ffmpeg?.kill('SIGKILL')
  if (!screen.peer.closed) screen.peer.send({ t: 'stream.cancel', stream: screen.stream })
  log('screen stopped')
  screen = null
}

// ---- stdin commands --------------------------------------------------------

const HELP = `commands:
  pair | no            accept or refuse a pairing request (with --manual)
  pairing on|off       open or close the pairing screen
  notif [text]         post a notification
  whatsapp [text]      a WhatsApp message that can be replied to
  group <name>: <text> a message in a WhatsApp group whose notification holds them all
  unsend [text]        delete for everyone the group's message with that text (the last one)
  burst [n]            n notifications from different apps in a row (default 5)
  silent               a silent notification, which the computer must not show
  unnotif <key>        remove a notification, as if it was read on the phone
  otp                  send a one-time code
  call | callend       ring, or end the call
  sms [text]           a new text from Mom
  smsread              read every text on the phone (the computer follows)
  photo [n]            n new photos taken just now (1)
  clip <text>          set the computer's clipboard
  link <url>           open a link on the computer
  file                 send a 2 MB file to the computer
  files on|off         turn Phone files on or off (files live in ${STORAGE_DIR})
  order                a Zomato order: each call moves it a stage, then it ends
  upload <n>|done      a Drive upload at n percent, or finished
  deep on|off          start or end deep mode
  battery <n>          set the battery level
  theme dark|light     change appearance
  ink <#hex>           change the ink colour
  font <id>            change the font
  stopscreen           stop sharing from the phone side
  unpair               forget every computer`

/** What each notification said, for a computer's history (notif.history), also while none is connected. */
const NOTIF_LOG = `fake-${now}`
const notifLog: LoggedNotif[] = []
function logNotif(notif: Omit<LoggedNotif, 'n'>) {
  notifLog.push({ ...notif, n: (notifLog.at(-1)?.n ?? 0) + 1 })
  broadcast({ t: 'notif.logged' })
}
notifications.toReversed().forEach(logNotif)

/** A WhatsApp group whose notification holds every unread message, as MessagingStyle does. */
const groupChat: { sender: string; text: string; time: number }[] = []
function postGroup() {
  const last = groupChat[groupChat.length - 1]
  const notif = {
    key: 'group',
    pkg: 'com.whatsapp',
    appName: 'WhatsApp',
    title: 'Goa trip',
    text: last.text,
    time: Date.now(),
    canReply: true,
    actions: [{ id: 'read', title: 'Mark as read' }],
    messages: groupChat.map((m) => ({ ...m })),
    silent: false,
    conversation: { id: 'goa', title: 'Goa trip', group: true },
  } satisfies Notif & Partial<LoggedNotif>
  const i = notifications.findIndex((n) => n.key === notif.key)
  if (i >= 0) notifications.splice(i, 1)
  notifications.unshift(notif)
  log(`group: ${last.sender}: ${last.text}`)
  broadcast({ t: 'notif.posted', ...notif })
  logNotif(notif)
}

let counter = 10
function postNotif(fields: Omit<Notif, 'key' | 'time' | 'silent'> & { silent?: boolean }) {
  const notif: Notif = { key: `n${++counter}`, time: Date.now(), silent: false, ...fields }
  notifications.unshift(notif)
  log(`posted ${notif.key} from ${notif.appName}${notif.silent ? ' (silent)' : ''}`)
  broadcast({ t: 'notif.posted', ...notif })
  logNotif(notif)
}

function setLive(item: LiveUpdate | null, key: string) {
  const rest = liveUpdates.filter((u) => u.key !== key)
  // Like the phone: rides and orders first.
  liveUpdates = item ? (item.trip ? [item, ...rest] : [...rest.filter((u) => u.trip), item, ...rest.filter((u) => !u.trip)]) : rest
  log(`live: ${liveUpdates.map((u) => `${u.appName} ${u.status}`).join(', ') || 'none'}`)
  broadcast({ t: 'live.state', items: liveUpdates })
}

function command(line: string) {
  const [cmd, ...rest] = line.trim().split(' ')
  const text = rest.join(' ')
  switch (cmd) {
    case '':
      return
    case 'help':
      return console.log(HELP)
    case 'pair':
      return acceptPair()
    case 'no':
      pendingPair?.peer.send({ t: 'pair.no' })
      pendingPair?.peer.close()
      pendingPair = null
      return
    case 'pairing':
      pairingOpen = text !== 'off'
      return log(`pairing ${pairingOpen ? 'open' : 'closed'}`)
    case 'notif':
      return postNotif({ pkg: 'org.telegram.messenger', appName: 'Telegram', title: 'Riya', text: text || 'Sent you a photo', canReply: true, actions: [{ id: 'read', title: 'Mark as read' }] })
    case 'whatsapp':
      return postNotif({ pkg: 'com.whatsapp', appName: 'WhatsApp', title: 'Ananya', text: text || 'Leaving now, see you in 10', canReply: true, actions: [{ id: 'read', title: 'Mark as read' }] })
    case 'group': {
      const [, sender, said] = /^([^:]+): (.*)$/.exec(text) ?? [null, 'Ananya', text || 'Tickets are booked']
      groupChat.push({ sender: sender ?? 'Ananya', text: said ?? '', time: Date.now() })
      return postGroup()
    }
    case 'unsend': {
      const message = text ? groupChat.find((g) => g.text.includes(text)) : groupChat[groupChat.length - 1]
      if (!message) return log('no such message')
      message.text = 'This message was deleted'
      return postGroup()
    }
    case 'burst': {
      const samples = [
        { pkg: 'com.whatsapp', appName: 'WhatsApp', title: 'Rahul', text: 'Did you see the build?', canReply: true, actions: [{ id: 'read', title: 'Mark as read' }] },
        { pkg: 'com.google.android.gm', appName: 'Gmail', title: 'Priya Shah', text: 'Notes from today, and the plan for Friday', canReply: false, actions: [{ id: 'archive', title: 'Archive' }] },
        { pkg: 'com.slack', appName: 'Slack', title: '#launch', text: 'Meera: release notes are up', canReply: true, actions: [] },
        { pkg: 'org.telegram.messenger', appName: 'Telegram', title: 'Riya', text: 'Sent you a photo', canReply: true, actions: [] },
        { pkg: 'com.google.android.calendar', appName: 'Calendar', title: 'Standup', text: 'In 5 min', canReply: false, actions: [] },
      ]
      const n = Number(text) || 5
      for (let i = 0; i < n; i++) setTimeout(() => postNotif(samples[i % samples.length]), i * 400)
      return
    }
    case 'silent':
      return postNotif({ pkg: 'com.google.android.calendar', appName: 'Calendar', title: 'Gym', text: 'Tomorrow, 7 am', canReply: false, actions: [], silent: true })
    case 'unnotif': {
      const i = notifications.findIndex((n) => n.key === text)
      if (i >= 0) notifications.splice(i, 1)
      return broadcast({ t: 'notif.removed', key: text })
    }
    case 'order': {
      orderStage = orderStage + 1 < ORDER_STAGES.length ? orderStage + 1 : -1
      const item = { key: 'live-zomato', pkg: 'com.application.zomato', appName: 'Zomato', title: 'Paneer tikka from Haldiram', status: ORDER_STAGES[orderStage], trip: true }
      return setLive(orderStage < 0 ? null : item, item.key)
    }
    case 'upload': {
      const key = 'live-drive'
      if (text === 'done') return setLive(null, key)
      const percent = Math.max(0, Math.min(100, Number(text) || 0))
      return setLive({ key, pkg: 'com.google.android.apps.docs', appName: 'Drive', title: 'Uploading 3 photos', status: '', trip: false, percent }, key)
    }
    case 'otp':
      return broadcast({ t: 'otp', code: String(100000 + Math.floor(Math.random() * 900000)), appName: 'HDFC Bank', time: Date.now() })
    case 'call':
      return setCall({ state: 'ringing', number: '+91 98000 00011', name: 'Ananya Rao' })
    case 'callend':
      return setCall({ state: 'idle' })
    case 'sms': {
      const message: SmsMessage = { id: randomUUID(), threadId: 't1', address: '+919800000001', body: text || 'Are you coming home for dinner?', time: Date.now(), out: false }
      messages.push(message)
      Object.assign(threads[0], { snippet: message.body, time: message.time, unread: true })
      return broadcast({ t: 'sms.new', message })
    }
    case 'smsread': {
      // Reading on the phone: every unread thread is read, and desktops hear which.
      const read = threads.filter((t) => t.unread)
      read.forEach((t) => (t.unread = false))
      log(`read ${read.length} thread${read.length === 1 ? '' : 's'} on the phone`)
      return smsReadOnPhone(read.map((t) => t.threadId))
    }
    case 'photo': {
      const n = Number(text) || 1
      for (let i = 0; i < n; i++) {
        const id = `p${PHOTOS.length + 1}`
        PHOTOS.unshift({ id, name: `IMG_NEW_${PHOTOS.length + 1}.jpg`, time: Date.now(), width: 1600, height: 1200 })
      }
      return log(`${n} new photo${n === 1 ? '' : 's'}, ${PHOTOS.length} in all`)
    }
    case 'clip':
      return broadcast({ t: 'clip.set', text: text || 'Copied on the phone' })
    case 'link':
      return broadcast({ t: 'link.open', url: text || 'https://example.com/' })
    case 'file':
      for (const peer of sessions) {
        const bytes = randomBytes(2 * 1024 * 1024)
        const stream = peer.allocStream()
        peer.send({ t: 'file.offer', stream, name: `phone-file-${counter++}.bin`, size: bytes.length, mime: 'application/octet-stream' })
        void peer.sendStream(stream, [bytes]).then((done) => log(done ? 'file sent' : 'file cancelled'))
      }
      return
    case 'files':
      filesOn = text !== 'off'
      broadcast({ t: 'hello', v: 1, app: '0.0.70-fake', features: features() })
      return log(`phone files ${filesOn ? 'on' : 'off'}`)
    case 'deep':
      return setDeep(text === 'off' ? { active: false } : { active: true, goal: 'Write the launch post', endsAt: Date.now() + 25 * 60_000 })
    case 'battery':
      return setDevice({ battery: Number(text) || 50 })
    case 'theme':
      appearance = { ...appearance, theme: text === 'light' ? 'light' : 'dark', ink: text === 'light' ? '#1d1f21' : '#d5dde2' }
      return broadcast({ t: 'appearance', ...appearance })
    case 'ink':
      appearance = { ...appearance, ink: text }
      return broadcast({ t: 'appearance', ...appearance })
    case 'font':
      appearance = { ...appearance, font: text }
      return broadcast({ t: 'appearance', ...appearance })
    case 'stopscreen':
      if (screen) screen.peer.send({ t: 'screen.stop' })
      return stopScreen()
    case 'unpair':
      broadcast({ t: 'unpair' })
      paired = []
      savePaired()
      return
    default:
      console.log(`unknown command. ${HELP}`)
  }
}

// ---- start -----------------------------------------------------------------

server.listen(PORT, HOST || undefined, () => {
  log(`${NAME} listening on ${PORT}, id ${ID}, ${paired.length} paired computer(s)${PLAY ? ', Play build' : ''}`)
  log(`video test picture: ${hasFfmpeg ? 'ffmpeg found' : 'ffmpeg missing, screen sharing replies unsupported'}`)
  log('type `help` for commands')
})
const bonjour = new Bonjour({}, (error: Error) => log('mdns:', error.message))
if (!HOST) bonjour.publish({ name: `${NAME} ${ID.slice(0, 4)}`, type: 'calmos', protocol: 'tcp', port: PORT, txt: { id: ID, name: NAME } })

setInterval(() => {
  // A slow battery drain so live status updates can be seen.
  if (!device.charging) setDevice({ battery: Math.max(5, device.battery - 1) })
}, 120_000)

createInterface({ input: process.stdin }).on('line', command)

const shutdown = () => {
  stopScreen()
  bonjour.unpublishAll(() => {
    bonjour.destroy()
    process.exit(0)
  })
  setTimeout(() => process.exit(0), 1000)
}
process.on('SIGINT', shutdown)
process.on('SIGTERM', shutdown)
