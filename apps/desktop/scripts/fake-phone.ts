// A protocol-complete fake phone for building and testing the desktop app
// without Android. It listens on 47811, advertises _calmos._tcp, pairs, and
// answers every request with sample data.
//
//   bun scripts/fake-phone.ts [--port 47811] [--name "Fake Pixel"] [--manual] [--no-link-app] [--light]
//
// --manual        wait for `pair` / `no` on stdin instead of pairing by itself
// --no-link-app   behave as if the CalmOS Link app is missing (texts are unsupported)
// --light         send a light appearance
// Type `help` once it runs for the event commands.
import { spawn, spawnSync, type ChildProcess } from 'node:child_process'
import { createHash, randomBytes, randomUUID } from 'node:crypto'
import { existsSync, mkdirSync, readFileSync, writeFileSync, createWriteStream } from 'node:fs'
import { createServer, type Socket } from 'node:net'
import { homedir, tmpdir } from 'node:os'
import { join } from 'node:path'
import { createInterface } from 'node:readline'
import { Bonjour } from 'bonjour-service'
import { respond } from '../src/core/channel'
import { fingerprint, generateKeyPair, keyPairFromPrivate, pairingCode, type KeyPair } from '../src/core/noise'
import { Peer, type Wire } from '../src/core/peer'
import { FEATURES, type ChatAttachment, type ChatMessage, type ChatUpload, type Notif, type SmsMessage, type SmsThread, type SyncItem, type SyncKind } from '../src/shared/protocol'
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
const LINK_APP = !flag('no-link-app')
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
let deep: { active: boolean; goal?: string; endsAt?: number } = { active: false }
let deepTimer: ReturnType<typeof setTimeout> | null = null
const profiles = [
  { id: 'personal', name: 'Personal' },
  { id: 'work', name: 'Work' },
]
let profileId = 'personal'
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

const sync: Record<SyncKind, SyncItem[]> = {
  tasks: [
    { id: 'k1', text: 'Send the invoice', done: false, createdAt: minutes(300), completedAt: null, order: 0, time: '11:00', date: today() },
    { id: 'k2', text: 'Book train tickets', done: false, createdAt: minutes(200), completedAt: null, order: 1, date: today() },
    { id: 'k3', text: 'Water the plants', done: true, createdAt: minutes(500), completedAt: minutes(30), order: 2, date: today() },
  ],
  spends: [
    { id: 's1', amount: 450, currency: 'INR', category: 'Food', merchant: 'Blue Tokai', remark: 'Coffee', day: today(), time: minutes(95) },
    { id: 's2', amount: 1299, currency: 'INR', category: 'Shopping', merchant: 'Amazon', remark: '', day: today(), time: minutes(240) },
    { id: 's3', amount: 220, currency: 'INR', category: 'Travel', merchant: 'Uber', remark: 'Ride home', day: new Date(now - 86_400_000).toISOString().slice(0, 10), time: minutes(60 * 20) },
  ],
  habits: [
    { id: 'h1', name: 'Read 20 pages', startDate: '2026-10-01', enabled: true, order: 0, daysOfWeek: [1, 2, 3, 4, 5, 6, 7], doneToday: false, canTapToday: true, doneDays: 28, elapsedDays: 40 },
    { id: 'h2', name: 'Walk', startDate: '2026-10-10', enabled: true, order: 1, daysOfWeek: [1, 2, 3, 4, 5, 6, 7], doneToday: true, canTapToday: true, doneDays: 25, elapsedDays: 31 },
  ],
  notes: [
    { id: 'o1', text: 'Wi-Fi at the studio: calm-guest', updated: minutes(60 * 30) },
    { id: 'o2', text: 'Gift ideas: a plant, a good pen, the blue notebook', updated: minutes(60 * 3) },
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
const PHOTOS = Array.from({ length: 18 }, (_, i) => ({ id: `p${i + 1}`, name: `IMG_2026110${(i % 9) + 1}_${1000 + i}.jpg`, time: minutes(i * 170 + 8), width: 1600, height: 1200 }))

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

// ---- connections -----------------------------------------------------------

let pairingOpen = true
let pendingPair: { peer: Peer; desktop: Desktop; code: string } | null = null
const sessions = new Set<Peer>()
let screen: { peer: Peer; stream: number; ffmpeg: ChildProcess | null; timer: ReturnType<typeof setInterval> | null } | null = null

const broadcast = (message: Wire) => {
  for (const peer of sessions) peer.send(message)
}

function features(): string[] {
  return FEATURES.filter((f) => f !== 'sms' || LINK_APP)
}

function startSession(peer: Peer, desktop: Desktop) {
  sessions.add(peer)
  log(`connected: ${desktop.name}`)
  peer.send({ t: 'hello', v: 1, app: '0.0.70-fake', features: features() })
  peer.send({ t: 'appearance', ...appearance })
  peer.send({ t: 'device.status', ...device })
  if (media) peer.send(media)
  peer.send({ t: 'deep.state', ...deep })
  peer.send({ t: 'profile.state', id: profileId, name: profiles.find((p) => p.id === profileId)!.name, profiles })
  if (call.state !== 'idle') peer.send({ t: 'call.state', ...call })
  peer.onClose = () => {
    sessions.delete(peer)
    if (screen?.peer === peer) stopScreen()
    log(`disconnected: ${desktop.name}`)
  }
  peer.onMessage = (message) => {
    try {
      handle(peer, desktop, message)
    } catch (error) {
      log('handler failed', message.t, error)
      if (typeof message.id === 'number') peer.replyError(message.id, 'failed', 'The fake phone hit an error')
    }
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
      if (m.t === 'hello') startSession(peer, desktop)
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
    if (m.t === 'hello' && pendingPair === null && paired.some((d) => d.publicKey === desktop.publicKey)) startSession(peer, desktop)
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
  const ok = (data: object = {}) => id !== null && peer.reply(id, data)
  const err = (code: string, msg: string) => id !== null && peer.replyError(id, code, msg)
  const str = (key: string) => (typeof m[key] === 'string' ? (m[key] as string) : '')

  switch (m.t) {
    case 'hello':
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
      if (!LINK_APP) return err('unsupported', 'Texts need the CalmOS Link app')
      return ok({ threads: [...threads].sort((a, b) => b.time - a.time).slice(0, Number(m.limit) || 50) })
    case 'sms.messages':
      if (!LINK_APP) return err('unsupported', 'Texts need the CalmOS Link app')
      return ok({ messages: messages.filter((x) => x.threadId === str('threadId')) })
    case 'sms.send': {
      if (!LINK_APP) return err('unsupported', 'Texts need the CalmOS Link app')
      const address = str('address')
      let thread = threads.find((t) => t.address === address)
      if (!thread) {
        thread = { threadId: `t${threads.length + 1}`, address, snippet: '', time: Date.now(), unread: false }
        threads.push(thread)
      }
      const message: SmsMessage = { id: randomUUID(), threadId: thread.threadId, address, body: str('body'), time: Date.now(), out: true }
      messages.push(message)
      thread.snippet = message.body
      thread.time = message.time
      log(`sms to ${address}: ${message.body}`)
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
    case 'photos.recent':
      return ok({ photos: PHOTOS.filter((p) => !m.before || p.time < Number(m.before)).slice(0, Number(m.limit) || 60).map((p) => ({ ...p, added: p.time, size: 400_000 + Number(p.id.slice(1)) * 12_345 })) })
    case 'photos.thumb':
      return ok({ data: readFileSync(photoFile(str('photoId'), true).path).toString('base64') })
    case 'photos.get': {
      const photo = PHOTOS.find((p) => p.id === str('photoId'))
      if (!photo) return err('not_found', 'No such photo')
      const file = photoFile(photo.id, false)
      const bytes = readFileSync(file.path)
      const stream = peer.allocStream()
      ok({ stream, name: photo.name.replace(/\.jpg$/, hasFfmpeg ? '.jpg' : '.png'), size: bytes.length, mime: file.mime })
      void peer.sendStream(stream, [bytes])
      return
    }
    case 'device.status':
      return ok(device)
    case 'ringer.set':
      setDevice({ ringer: m.mode as typeof device.ringer })
      return ok()
    case 'dnd.set':
      setDevice({ dnd: m.on === true })
      return ok()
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
    const fresh: Record<SyncKind, () => SyncItem> = {
      tasks: () => ({ id: randomUUID(), text: String(item.text ?? ''), done: false, createdAt: Date.now(), completedAt: null, order: sync.tasks.length, date: today() }),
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
  screen = { peer, stream, ffmpeg, timer: null }
  // Let the phone "ask" for consent first, like Android does.
  setTimeout(() => {
    if (screen?.stream !== stream) return
    peer.reply(id, { stream, width, height, codec: 'avc' })
    log(`screen started ${width}x${height}`)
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
  otp                  send a one-time code
  call | callend       ring, or end the call
  sms [text]           a new text from Mom
  clip <text>          set the computer's clipboard
  link <url>           open a link on the computer
  file                 send a 2 MB file to the computer
  deep on|off          start or end deep mode
  battery <n>          set the battery level
  theme dark|light     change appearance
  ink <#hex>           change the ink colour
  font <id>            change the font
  stopscreen           stop sharing from the phone side
  unpair               forget every computer`

let counter = 10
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
    case 'notif': {
      const notif: Notif = { key: `n${++counter}`, pkg: 'org.telegram.messenger', appName: 'Telegram', title: 'Riya', text: text || 'Sent you a photo', time: Date.now(), canReply: true, actions: [{ id: 'read', title: 'Mark as read' }], silent: false }
      notifications.unshift(notif)
      return broadcast({ t: 'notif.posted', ...notif })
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

server.listen(PORT, () => {
  log(`${NAME} listening on ${PORT}, id ${ID}, ${paired.length} paired computer(s)${LINK_APP ? '' : ', no Link app'}`)
  log(`video test picture: ${hasFfmpeg ? 'ffmpeg found' : 'ffmpeg missing, screen sharing replies unsupported'}`)
  log('type `help` for commands')
})
const bonjour = new Bonjour({}, (error: Error) => log('mdns:', error.message))
bonjour.publish({ name: `${NAME} ${ID.slice(0, 4)}`, type: 'calmos', protocol: 'tcp', port: PORT, txt: { id: ID, name: NAME } })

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
