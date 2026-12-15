// The 10-step phone task from the "before" trace (DeepSeek V4.1 Flash, OnePlus Nord 6, ~12 min, 237 calls),
// run again by a scripted agent through the real MCP server (AgentServer over HTTP, so callTool, the
// planners, the screen rendering and the request mapping are the shipped code) against a simulated phone.
//
//   bun bench/task10.ts [--turn-ms 2300] [--json] [--verbose]
//
// Three scripted agents run the same 10 tasks on a phone each:
//   fast:    the direct tools (open_settings, web_search, directions, search_in_app, set_timer,
//            open_link new_tab, create_note, set_clipboard) and do_steps where it still taps, on a phone
//            left with an old run's state, as in the fourth on-device run.
//   generic: no intent tools: open_app, then do_steps acting by element number (text for what an earlier
//            step brings up), set_value for the timer wheel. What the plain path costs now that tap x,y /
//            type / scroll no longer fail with the request-number bug.
//   flow:    no intent tools either, but one do_steps per task: open_app (fresh where an old run's state
//            would be in the way), then targets by their words (tap text, type_text into), no read between.
//            Its phone starts with an old run's state left in Calculator, YouTube, Settings and Clock.
// Each task's result is checked on the simulated phone afterwards (the timer request carried 300 s, the
// note holds every finding, ...), so the bench can't pass by skipping work. The agent's findings come
// only from what the MCP tools returned (parsed from their text), never from the simulator's state.
//
// TIME. The phone is simulated, so nothing sleeps: each phone request adds MODELLED phone time to a virtual
// clock, which is also the clock the MCP code sees (deps.now), so its 60 s agent.start refresh and 2 min app
// list cache behave as on a real run. The computer's own time (HTTP, JSON-RPC, tools.ts, rendering) is
// measured for real. End to end per task = calls × agent turn + modelled phone time + measured computer time.
//
// THE PHONE-TIME MODEL (ms), per request:
//   link round trip      10    Wi-Fi link RTT, measured for PR #247 (bench/netsim.ts "wifi", bench/mcp-speed.ts)
//   screen read          40    tree walk + JSON of the front window; FakePhone/#247 batch ms.read ≈ 30-40
//   action dispatch      40    node action or gesture; FakePhone/#247 ms.act ≈ 40
//   find by text        +40    a text/desc target does a fresh tree read on the phone (LinkAgent.target)
//   find by element      +5    refresh of the kept node handle (LinkAgent.element)
//   settle, by what the action did (bench/settle-sim.ts rule E, which is AgentSettle.kt, and #247):
//     in-place change   155    settle-sim "Toggle a switch" (a calculator key, a wheel value)
//     nothing changed   250    settle-sim "Tap that changes nothing"
//     typing            175    settle-sim "Type into a field" (no spinner wait while typing, protocol.md §6; submit and Enter settle as what they did)
//     scroll            440    settle-sim "Scroll a list"
//     new screen        530    #247: typical settle measured on the phone
//     app to front     1200    #247: app open settle "often 1-1.5 s" (open, or an intent that opens an app)
//     web content      1500    top of that range: a page or route that loads from the network (search
//                              results, Maps route, a Chrome tab) waits for its spinner (settle rule D)
//   set_value wheel    120/step  protocol.md §4: one scroll step, polled up to ~150 ms for the value to move
//   screenshot          700    #247: screenshot 0.4-1 s
//   agent.start          20    plus RTT; apps.list 150 (PackageManager query, assumed); device.status 10
//   clip.set (a send)     5    one way, nothing waited on
// The "before" side is the agent's own report in trace-before.md (per task time and interactions; the harness
// log has 237 calls over ~720 s); its phone time is estimated as 0.7 s per call (the trace's "well under 1 s").
// The default turn time is that run's 720 s / 237 calls ≈ 3.04 s per call less 0.7 s of phone ≈ 2.3 s.
import { makeAgent } from '../src/main/mcp/auth'
import type { PhonePort } from '../src/main/mcp/phone'
import { AgentServer } from '../src/main/mcp/server'
import { PhoneErr } from '../test/mcpfake'

// ---- options ------------------------------------------------------------------

const argv = process.argv.slice(2)
const option = (name: string): string | undefined => {
  const i = argv.indexOf(`--${name}`)
  if (i < 0) return undefined
  const value = argv[i + 1]
  if (value === undefined || value.startsWith('--')) throw new Error(`--${name} needs a value`)
  return value
}
const BEFORE_TOTAL = { calls: 237, ms: 720_000 }
const BEFORE_PHONE_PER_CALL = 700
const DEFAULT_TURN_MS = Math.round((BEFORE_TOTAL.ms / BEFORE_TOTAL.calls - BEFORE_PHONE_PER_CALL) / 100) * 100
/** The longest --turn-ms taken: ten minutes a turn, so totals stay finite. */
const MAX_TURN_MS = 600_000
const TURN_MS = Number(option('turn-ms') ?? DEFAULT_TURN_MS)
if (!Number.isFinite(TURN_MS) || TURN_MS < 0 || TURN_MS > MAX_TURN_MS) throw new Error(`--turn-ms takes a number of milliseconds from 0 to ${MAX_TURN_MS}`)
const JSON_OUT = argv.includes('--json')
/** Prints every call and the tool's answer to stderr. */
const VERBOSE = argv.includes('--verbose')

// ---- the phone-time model (see the header) ------------------------------------------

const MODEL = {
  rtt: 10,
  read: 40,
  act: 40,
  findText: 40,
  findElement: 5,
  settle: { inplace: 155, none: 250, type: 175, scroll: 440, screen: 530, app: 1200, web: 1500 },
  setStep: 120,
  screenshot: 700,
  start: 20,
  appsList: 150,
  device: 10,
  send: 5,
} as const
type Effect = keyof typeof MODEL.settle

// ---- the "before" run (trace-before.md, the agent's own table) ------------------------

const TASKS = [
  'Settings: Android version',
  'Chrome: tallest building in Japan',
  'Maps: Bengaluru to Mumbai',
  'Calculator: 847 × 293',
  'YouTube: search James Webb',
  'Clock: 5-minute timer',
  'Chrome: three new tabs',
  'Calculator: copy the result',
  'Notes (Notion): record findings',
  'Home screen',
]
/** Task 6 is the harness log's ~150 calls (the agent's table said ~55); the per-task rows sum to 214 calls and ~797 s, the log to 237 and ~720 s. */
const BEFORE = [
  { calls: 5, ms: 60_000 },
  { calls: 3, ms: 20_000 },
  { calls: 11, ms: 90_000 },
  { calls: 10, ms: 15_000 },
  { calls: 3, ms: 15_000 },
  { calls: 150, ms: 390_000 },
  { calls: 4, ms: 10_000 },
  { calls: 2, ms: 15_000 },
  { calls: 25, ms: 180_000 },
  { calls: 1, ms: 2_000 },
]

// ---- the simulated phone ------------------------------------------------------------------

type Box = [number, number, number, number]
/** An element as an app shows it, with what tapping, typing or setting it does. */
interface El {
  cls: string
  text?: string
  desc?: string
  hint?: string
  id?: string
  b: Box
  click?: boolean
  edit?: boolean
  scroll?: boolean
  focus?: boolean
  pick?: boolean
  sel?: boolean
  rng?: [number, number, number]
  kids?: El[]
  tap?: () => Effect
  type?: (text: string, replace: boolean, submit: boolean) => Effect
  set?: (value: string) => { effect: Effect; steps: number; value: string }
  scrollBy?: () => Effect
}
interface Built {
  pkg: string
  app: string
  keyboard: boolean
  nodes: Record<string, unknown>[]
  els: El[]
}

const el = (cls: string, b: Box, props: Partial<El> = {}, kids?: El[]): El => ({ cls, b, ...props, ...(kids ? { kids } : {}) })
const row = (k: number, top = 260, h = 110): Box => [0, top + k * h, 1080, top + (k + 1) * h - 4]
/** A tappable list row whose words are its children, as most apps draw one. */
const listRow = (k: number, title: string, summary: string | undefined, tap?: () => Effect, top = 260): El =>
  el('LinearLayout', row(k, top), { click: !!tap, tap }, [el('TextView', [40, top + k * 110 + 8, 900, top + k * 110 + 54], { text: title }), ...(summary ? [el('TextView', [40, top + k * 110 + 56, 900, top + k * 110 + 100], { text: summary })] : [])])

const PKGS = {
  launcher: 'net.oneplus.launcher',
  settings: 'com.android.settings',
  chrome: 'com.android.chrome',
  maps: 'com.google.android.apps.maps',
  youtube: 'com.google.android.youtube',
  calculator: 'com.oneplus.calculator',
  clock: 'com.oneplus.deskclock',
  notion: 'notion.id',
} as const

/** The apps on the phone: the task's apps, everyday ones, and no Keep or other notes app (Notion is the only one). */
const APPS = [
  { pkg: PKGS.chrome, label: 'Chrome' },
  { pkg: PKGS.maps, label: 'Maps' },
  { pkg: PKGS.youtube, label: 'YouTube' },
  { pkg: PKGS.calculator, label: 'Calculator' },
  { pkg: PKGS.clock, label: 'Clock' },
  { pkg: PKGS.notion, label: 'Notion' },
  { pkg: PKGS.settings, label: 'Settings' },
  { pkg: 'com.whatsapp', label: 'WhatsApp' },
  { pkg: 'com.google.android.gm', label: 'Gmail' },
  { pkg: 'com.google.android.apps.messaging', label: 'Messages' },
  { pkg: 'com.google.android.dialer', label: 'Phone' },
  { pkg: 'com.google.android.contacts', label: 'Contacts' },
  { pkg: 'com.google.android.calendar', label: 'Calendar' },
  { pkg: 'com.google.android.apps.photos', label: 'Photos' },
  { pkg: 'com.oplus.camera', label: 'Camera' },
  { pkg: 'com.android.vending', label: 'Play Store' },
  { pkg: 'com.google.android.apps.nbu.files', label: 'Files by Google' },
  { pkg: 'com.google.android.googlequicksearchbox', label: 'Google' },
  { pkg: 'com.spotify.music', label: 'Spotify' },
  { pkg: 'in.swiggy.android', label: 'Swiggy' },
  { pkg: 'com.oneplus.weather', label: 'Weather' },
  { pkg: 'com.oplus.games', label: 'Games' },
]
const LABEL = new Map(APPS.map((a) => [a.pkg as string, a.label]))
LABEL.set(PKGS.launcher, 'System launcher')

const NTP = 'chrome-native://newtab/'
/** YouTube's results for [query], in order: the first is the top result. */
const ytResults = (query: string) => [`How the ${query} Works`, `${query}: The First Images Explained`, `Inside the ${query} | Full Documentary`, `${query} – latest discoveries`]
/** The note's title, on both paths. */
const NOTE_TITLE = 'Phone task findings'
/** Run 4: Notion's share sheet showed "Loading" for about 3 s, and "Creating…" for about as long after Done. */
const NOTION_LOAD_MS = 2500
const NOTION_SAVE_MS = 2000
/** What Google shows for the searches the task makes (the result the agent should read off the screen). */
const ANSWERS: Record<string, { label: string; answer: string; more: string }> = {
  'tallest building in japan': { label: 'Japan / Tallest building', answer: 'Azabudai Hills Mori JP Tower', more: '325.2 m, 64 floors, Minato, Tokyo' },
}
/** Routes Maps knows: [distance, time]; the phone is in Bengaluru, so "Your location" is a few km off. */
const ROUTES: Record<string, [string, string]> = { 'bengaluru>mumbai': ['986 km', '16 hr 56 min'], 'your location>mumbai': ['984 km', '16 hr 49 min'] }
const routeOf = (from: string, to: string) => ROUTES[`${from.toLowerCase().split(',')[0].trim()}>${to.toLowerCase().split(',')[0].trim()}`]

class SimPhone implements PhonePort {
  session: object = {}
  id = 'nord6'
  name = 'OnePlus Nord 6'
  connected = true
  path: 'lan' = 'lan'
  features = ['agent', 'agentDo', 'agentWait', 'agentHandoff', 'notifications', 'calls', 'apps', 'clipboard', 'links', 'device', 'launcher', 'media', 'photos']
  release = '16'

  /** Modelled phone time spent so far, ms; the bench reads it before and after each call. */
  spent = 0
  /** Every request, in order. */
  log: { t: string; params: Record<string, unknown>; ms: number }[] = []
  sessionUp = false
  front: string = PKGS.launcher
  snap = 0
  /** The screen last sent to the agent: element numbers refer to it (LinkAgent session.reads). */
  sent: { snap: number; nodes: Record<string, unknown>[] } | null = null
  focusKey: string | null = null
  clipboard = ''
  timers: { seconds: number; message?: string; via: 'intent' | 'screen' }[] = []
  intents: Record<string, unknown>[] = []

  settings = { page: 'main' as 'main' | 'about' | 'version', scrolled: false }
  chrome = { tabs: [] as string[], cur: -1, menu: false, omnibox: false, typed: '' }
  maps = { view: 'home' as 'home' | 'search' | 'place' | 'dir' | 'from', typed: '', place: '', route: null as null | { from: string; to: string; mode: string } }
  calc = { expr: '', result: '', done: false }
  yt = { view: 'home' as 'home' | 'search' | 'results', typed: '', query: '' }
  clock = { tab: 'alarm' as 'alarm' | 'timer', h: 0, m: 0, s: 0, running: null as number | null }
  notion = { view: 'home' as 'home' | 'editor' | 'share', title: '', body: '', share: null as null | { text: string; subject: string; stage: 'loading' | 'ready' | 'creating'; at: number }, back: PKGS.launcher as string, pages: [] as { title: string; text: string }[], editing: -1 }

  count = (t: string) => this.log.filter((r) => r.t === t).length

  private cost(ms: number) {
    this.spent += ms
    return ms
  }

  // ---- screens ----

  /** Notion's share sheet as time passes: it loads for NOTION_LOAD_MS, and after Done it saves and closes in NOTION_SAVE_MS. */
  tick() {
    const n = this.notion
    const sh = n.share
    if (n.view !== 'share' || !sh) return
    if (sh.stage === 'loading' && this.spent - sh.at >= NOTION_LOAD_MS) sh.stage = 'ready'
    if (sh.stage === 'creating' && this.spent - sh.at >= NOTION_SAVE_MS) {
      n.pages.push({ title: sh.subject || 'Untitled', text: sh.text })
      n.view = 'home'
      n.share = null
      if (this.front === PKGS.notion) this.front = n.back
    }
  }

  private build(): Built {
    this.tick()
    const top: El[] = []
    let keyboard = false
    const pkg = this.front
    const field = (key: string, b: Box, hint: string, text: string, onType: (t: string, submit: boolean) => Effect, extra: Partial<El> = {}): El => {
      const focused = this.focusKey === key
      if (focused) keyboard = true
      return el('EditText', b, {
        hint,
        text,
        edit: true,
        click: true,
        focus: focused,
        tap: () => {
          this.focusKey = key
          return 'inplace'
        },
        type: (t, replace, submit) => onType(replace ? t : text + t, submit),
        ...extra,
      })
    }
    switch (pkg) {
      case PKGS.launcher: {
        top.push(el('TextView', [60, 120, 600, 260], { text: '12:05' }))
        APPS.slice(0, 7).forEach((a, k) => top.push(el('TextView', [40 + (k % 4) * 250, 1500 + Math.floor(k / 4) * 300, 260 + (k % 4) * 250, 1760 + Math.floor(k / 4) * 300], { text: a.label, click: true, tap: () => this.bringUp(a.pkg) })))
        break
      }
      case PKGS.settings: {
        if (this.settings.page === 'about') {
          top.push(el('ImageButton', [0, 90, 120, 210], { desc: 'Navigate up', click: true, tap: () => ((this.settings.page = 'main'), 'screen') }))
          top.push(el('TextView', [140, 100, 800, 200], { text: 'About device' }))
          // As on the Nord 6 in run 4: the About page shows the OxygenOS version, and the Android version is a tap further, under Version.
          const rows: [string, string][] = [['Device name', 'OnePlus Nord 6'], ['Model', 'CPH2795'], ['Storage', '256 GB'], ['Status', 'Phone number, signal, etc.'], ['Version', 'OxygenOS 16.0.2.400(EX01)']]
          const list = el('RecyclerView', [0, 220, 1080, 2400], { scroll: true }, rows.map(([t, s], k) => listRow(k, t, s, () => (t === 'Version' ? ((this.settings.page = 'version'), 'screen') : 'none'))))
          top.push(list)
        } else if (this.settings.page === 'version') {
          top.push(el('ImageButton', [0, 90, 120, 210], { desc: 'Navigate up', click: true, tap: () => ((this.settings.page = 'about'), 'screen') }))
          top.push(el('TextView', [140, 100, 800, 200], { text: 'Version' }))
          const rows: [string, string][] = [['Android version', this.release], ['Android security update', '1 November 2026'], ['OxygenOS version', '16.0.2.400(EX01)'], ['Baseband version', 'Q_V1_P14']]
          top.push(el('RecyclerView', [0, 220, 1080, 2400], { scroll: true }, rows.map(([t, s], k) => listRow(k, t, s, () => 'none'))))
        } else {
          top.push(el('TextView', [40, 100, 800, 200], { text: 'Settings' }))
          top.push(el('TextView', [40, 220, 1040, 330], { text: 'Search settings', click: true, tap: () => 'screen' }))
          const first = ['Wi-Fi', 'Mobile network', 'Bluetooth', 'Connection & sharing', 'Wallpapers & style', 'Home screen & Lock screen', 'Display & brightness', 'Sounds & vibration', 'Notifications & status bar', 'Password & security', 'Privacy', 'Location', 'Battery', 'Apps']
          const rest = ['Storage', 'Additional settings', 'Digital Wellbeing & parental controls', 'Google', 'Accounts', 'Users', 'System updates', 'About device']
          const shown = this.settings.scrolled ? rest : first
          const list = el(
            'RecyclerView',
            [0, 340, 1080, 2400],
            { scroll: true, scrollBy: () => ((this.settings.scrolled = !this.settings.scrolled), 'scroll') },
            shown.map((t, k) => listRow(k, t, undefined, () => (t === 'About device' ? ((this.settings.page = 'about'), 'screen') : 'screen'), 340)),
          )
          top.push(list)
        }
        break
      }
      case PKGS.chrome: {
        const c = this.chrome
        const url = c.cur >= 0 ? c.tabs[c.cur] : NTP
        const shownUrl = url === NTP ? 'Search or type web address' : url.replace(/^https:\/\/(www\.)?/, '')
        if (c.omnibox) {
          top.push(
            field('chrome.omnibox', [130, 90, 860, 210], 'Search or type web address', c.typed, (t, submit) => {
              c.typed = t
              if (!submit) return 'type'
              c.omnibox = false
              this.focusKey = null
              this.loadInChrome(`https://www.google.com/search?q=${encodeURIComponent(t)}`, false)
              return 'web'
            }, { id: 'url_bar' }),
          )
        } else {
          top.push(el('ImageButton', [0, 90, 120, 210], { desc: 'Home', click: true, tap: () => (this.loadInChrome(NTP, false), 'screen') }))
          top.push(el('TextView', [130, 90, 760, 210], { text: shownUrl, id: 'url_bar', click: true, tap: () => ((c.omnibox = true), (c.typed = ''), (this.focusKey = 'chrome.omnibox'), 'screen') }))
          top.push(el('ImageButton', [780, 90, 900, 210], { desc: `Switch or close tabs, ${Math.max(1, c.tabs.length)} open tabs`, text: String(Math.max(1, c.tabs.length)), click: true, tap: () => 'screen' }))
          top.push(el('ImageButton', [920, 90, 1060, 210], { desc: 'More options', click: true, tap: () => ((c.menu = !c.menu), 'inplace') }))
          if (url === NTP) {
            top.push(el('ImageView', [340, 500, 740, 640], { desc: 'Google' }))
            top.push(el('TextView', [60, 700, 1020, 820], { text: 'Search or type web address', id: 'search_box_text', click: true, tap: () => ((c.omnibox = true), (c.typed = ''), (this.focusKey = 'chrome.omnibox'), 'screen') }))
            top.push(el('TextView', [60, 900, 600, 980], { text: 'Discover' }))
          } else {
            const q = new URL(url).searchParams.get('q')
            const web: El[] = []
            if (q !== null) {
              const known = ANSWERS[q.toLowerCase()]
              web.push(el('EditText', [40, 260, 1040, 360], { text: q, desc: 'Search', click: true }))
              if (known) {
                web.push(el('TextView', [40, 420, 1040, 480], { text: known.label }))
                web.push(el('TextView', [40, 480, 1040, 580], { text: known.answer }))
                web.push(el('TextView', [40, 580, 1040, 640], { text: known.more }))
              }
              ;['Wikipedia', 'Japan Guide', 'CTBUH Skyscraper Center'].forEach((site, k) => web.push(el('TextView', [40, 760 + k * 220, 1040, 960 + k * 220], { text: `${site} › ${q}`, click: true, tap: () => 'web' })))
            } else {
              web.push(el('ImageView', [340, 600, 740, 740], { desc: 'Google' }))
              web.push(el('EditText', [60, 800, 1020, 920], { hint: 'Search', click: true }))
            }
            top.push(el('WebView', [0, 220, 1080, 2400], { scroll: true, scrollBy: () => 'scroll' }, web))
          }
          if (c.menu) {
            const items = ['New tab', 'New Incognito tab', 'History', 'Delete browsing data', 'Downloads', 'Bookmarks', 'Recent tabs', 'Share…', 'Settings']
            top.push(
              el(
                'ListView',
                [520, 90, 1070, 90 + items.length * 120],
                {},
                items.map((t, k) => el('TextView', [520, 100 + k * 120, 1070, 210 + k * 120], { text: t, click: true, tap: () => ((c.menu = false), t === 'New tab' ? (c.tabs.push(NTP), (c.cur = c.tabs.length - 1), 'screen') : 'screen') })),
              ),
            )
          }
        }
        break
      }
      case PKGS.maps: {
        const m = this.maps
        if (m.view === 'home') {
          top.push(el('TextView', [40, 90, 1040, 210], { text: 'Search here', id: 'search_omnibox_text_box', click: true, tap: () => ((m.view = 'search'), (m.typed = ''), (this.focusKey = 'maps.search'), 'screen') }))
          top.push(el('View', [0, 220, 1080, 2000], { desc: 'Map' }))
          top.push(el('Button', [40, 2040, 340, 2140], { text: 'Explore', click: true, tap: () => 'screen' }))
        } else if (m.view === 'search') {
          top.push(field('maps.search', [40, 90, 1040, 210], 'Search here', m.typed, (t, submit) => {
            m.typed = t
            if (!submit) return 'type'
            this.focusKey = null
            m.place = t
            m.view = 'place'
            return 'web'
          }))
        } else if (m.view === 'place') {
          top.push(el('TextView', [40, 90, 1040, 210], { text: m.place, click: true, tap: () => ((m.view = 'search'), (this.focusKey = 'maps.search'), 'screen') }))
          top.push(el('View', [0, 220, 1080, 1300], { desc: 'Map' }))
          top.push(el('TextView', [40, 1320, 1040, 1420], { text: m.place }))
          top.push(el('TextView', [40, 1420, 1040, 1480], { text: 'City in Maharashtra' }))
          top.push(el('Button', [40, 1520, 340, 1620], { text: 'Directions', click: true, tap: () => ((m.route = { from: 'Your location', to: m.place, mode: 'driving' }), (m.view = 'dir'), 'web') }))
          top.push(el('Button', [360, 1520, 620, 1620], { text: 'Start', click: true, tap: () => 'screen' }))
          top.push(el('Button', [640, 1520, 900, 1620], { text: 'Save', click: true, tap: () => 'inplace' }))
        } else if (m.view === 'from') {
          top.push(field('maps.from', [140, 90, 1040, 210], 'Choose start location', m.typed, (t) => ((m.typed = t), 'type')))
          top.push(el('TextView', [140, 220, 1040, 320], { text: m.route?.to ?? '' }))
          if (m.typed.trim()) {
            const base = m.typed.trim().replace(/^./, (ch) => ch.toUpperCase())
            ;[`${base}, Karnataka`, `${base} International Airport (BLR)`, `${base} City Railway Station`].forEach((t, k) =>
              top.push(listRow(k, t, k === 0 ? 'Karnataka, India' : 'Bengaluru, Karnataka', () => ((m.route = { from: t, to: m.route?.to ?? '', mode: 'driving' }), (m.view = 'dir'), (this.focusKey = null), 'web'), 360)),
            )
          }
        } else {
          const r = m.route!
          const found = routeOf(r.from, r.to)
          top.push(el('ImageButton', [0, 90, 120, 210], { desc: 'Navigate up', click: true, tap: () => ((m.view = 'place'), 'screen') }))
          top.push(el('TextView', [140, 90, 1040, 200], { text: r.from, click: true, tap: () => ((m.view = 'from'), (m.typed = ''), (this.focusKey = 'maps.from'), 'screen') }))
          top.push(el('TextView', [140, 210, 1040, 320], { text: r.to, click: true, tap: () => 'screen' }))
          ;['Driving', 'Two-wheeler', 'Transit', 'Walking'].forEach((t, k) => top.push(el('TextView', [40 + k * 250, 340, 280 + k * 250, 420], { desc: `${t} mode`, click: true, sel: k === 0, tap: () => 'web' })))
          top.push(el('View', [0, 440, 1080, 1500], { desc: 'Map' }))
          if (found) {
            top.push(el('TextView', [40, 1540, 700, 1640], { text: found[1] }))
            top.push(el('TextView', [700, 1540, 1040, 1640], { text: `(${found[0]})` }))
            top.push(el('TextView', [40, 1640, 1040, 1700], { text: 'Fastest route now due to traffic conditions' }))
            top.push(el('TextView', [40, 1700, 1040, 1760], { text: 'This route has tolls.' }))
          } else top.push(el('TextView', [40, 1540, 1040, 1640], { text: "Sorry, we couldn't calculate driving directions" }))
          top.push(el('Button', [40, 1800, 340, 1900], { text: 'Start', click: true, tap: () => 'screen' }))
          top.push(el('Button', [360, 1800, 700, 1900], { text: 'Steps & more', click: true, tap: () => 'screen' }))
        }
        break
      }
      case PKGS.calculator: {
        const c = this.calc
        // The OnePlus Calculator's formula is an EditText, and it keeps its sum when the task is cleared (run 4).
        top.push(el('EditText', [40, 300, 1040, 520], c.expr ? { text: c.expr, edit: true, id: 'formula' } : { hint: '0', text: '', edit: true, id: 'formula' }))
        top.push(el('TextView', [40, 540, 1040, 700], { text: c.result, id: 'result' }))
        const keys: [string, string?][] = [['AC', 'clear'], ['⌫', 'backspace'], ['%', 'percent'], ['÷', 'divide'], ['7'], ['8'], ['9'], ['×', 'multiply'], ['4'], ['5'], ['6'], ['−', 'minus'], ['1'], ['2'], ['3'], ['+', 'plus'], ['+/-', 'plus or minus'], ['0'], ['.', 'point'], ['=', 'equals']]
        keys.forEach(([text, desc], k) => {
          const x = (k % 4) * 270
          const y = 1000 + Math.floor(k / 4) * 270
          top.push(el('Button', [x, y, x + 260, y + 260], { text, ...(desc ? { desc } : {}), click: true, tap: () => this.calcKey(text) }))
        })
        break
      }
      case PKGS.youtube: {
        const y = this.yt
        if (y.view === 'search') {
          top.push(el('ImageButton', [0, 90, 120, 210], { desc: 'Navigate up', click: true, tap: () => ((y.view = 'home'), (this.focusKey = null), 'screen') }))
          top.push(field('yt.search', [130, 90, 950, 210], 'Search YouTube', y.typed, (t, submit) => {
            y.typed = t
            if (!submit) return 'type'
            this.focusKey = null
            y.query = t
            y.view = 'results'
            return 'web'
          }))
          ;['james webb', 'james webb telescope images', 'jwst news'].forEach((t, k) => top.push(listRow(k, t, undefined, () => 'web', 260)))
        } else {
          top.push(el('ImageView', [40, 90, 300, 210], { desc: 'YouTube' }))
          top.push(el('ImageButton', [820, 90, 940, 210], { desc: 'Search', click: true, tap: () => ((y.view = 'search'), (y.typed = ''), (this.focusKey = 'yt.search'), 'screen') }))
          top.push(el('ImageButton', [940, 90, 1060, 210], { desc: 'Notifications', click: true, tap: () => 'screen' }))
          if (y.view === 'results') top.push(el('TextView', [130, 220, 900, 320], { text: y.query, click: true, tap: () => ((y.view = 'search'), (this.focusKey = 'yt.search'), 'screen') }))
          const titles = y.view === 'results'
            ? ytResults(y.query)
            : ['Lo-fi beats to study to', 'Bengaluru street food tour', 'India vs Australia highlights', 'Learn Kotlin in 1 hour']
          const channels = ['NASA', 'Veritasium', 'Real Science', 'Space.com']
          const feed = el(
            'RecyclerView',
            [0, 340, 1080, 2250],
            { scroll: true, scrollBy: () => 'scroll' },
            titles.map((t, k) =>
              el('ViewGroup', [0, 340 + k * 470, 1080, 800 + k * 470], { click: true, tap: () => 'web' }, [
                el('TextView', [40, 640 + k * 470, 1040, 720 + k * 470], { text: t }),
                el('TextView', [40, 720 + k * 470, 1040, 790 + k * 470], { text: `${channels[k]} · ${2 + k}.1M views · ${k + 1} years ago` }),
              ]),
            ),
          )
          top.push(feed)
        }
        break
      }
      case PKGS.clock: {
        const c = this.clock
        if (c.tab === 'timer') {
          if (c.running !== null) {
            const left = Math.max(0, c.running - 1)
            top.push(el('TextView', [140, 600, 940, 800], { text: `${String(Math.floor(left / 60)).padStart(2, '0')}:${String(left % 60).padStart(2, '0')}`, id: 'timer_time' }))
            top.push(el('ImageButton', [200, 1700, 440, 1940], { desc: 'Pause', click: true, tap: () => 'inplace' }))
            top.push(el('ImageButton', [640, 1700, 880, 1940], { desc: 'Delete', click: true, tap: () => ((c.running = null), 'screen') }))
          } else {
            const wheel = (label: string, key: 'h' | 'm' | 's', max: number, x: number): El =>
              el('com.coui.appcompat.picker.COUINumberPicker', [x, 600, x + 300, 1100], {
                desc: label,
                text: String(c[key]).padStart(2, '0'),
                scroll: true,
                pick: true,
                rng: [0, max, c[key]],
                set: (value) => {
                  const want = Number(value)
                  if (!Number.isInteger(want) || want < 0 || want > max) throw new PhoneErr('failed', `${label} is at ${c[key]}, could not reach ${value}`)
                  const up = (want - c[key] + max + 1) % (max + 1)
                  const steps = Math.min(up, max + 1 - up)
                  c[key] = want
                  return { effect: 'inplace', steps, value: String(want).padStart(2, '0') }
                },
              })
            top.push(wheel('Hours', 'h', 23, 60), wheel('Minutes', 'm', 59, 390), wheel('Seconds', 's', 59, 720))
            top.push(
              el('ImageButton', [420, 1700, 660, 1940], {
                desc: 'Start',
                click: true,
                tap: () => {
                  const total = c.h * 3600 + c.m * 60 + c.s
                  if (!total) return 'none'
                  c.running = total
                  this.timers.push({ seconds: total, via: 'screen' })
                  return 'screen'
                },
              }),
            )
          }
        } else {
          top.push(el('TextView', [40, 300, 1040, 420], { text: 'Alarm' }))
          top.push(listRow(0, '06:30', 'Mon, Tue, Wed, Thu, Fri', () => 'screen', 460))
          top.push(el('ImageButton', [440, 1900, 640, 2100], { desc: 'Add alarm', click: true, tap: () => 'screen' }))
        }
        ;['Alarm', 'World clock', 'Timer', 'Stopwatch'].forEach((t, k) =>
          top.push(el('TextView', [k * 270, 2200, k * 270 + 260, 2340], { text: t, click: true, tap: () => ((c.tab = t === 'Timer' ? 'timer' : 'alarm'), 'screen') })),
        )
        break
      }
      case PKGS.notion: {
        const n = this.notion
        if (n.view === 'share') {
          const sh = n.share!
          // As in run 4: "Loading" first, then the note with Done; Done shows "Creating…" and then Notion closes.
          if (sh.stage !== 'ready') {
            top.push(el('TextView', [40, 1100, 800, 1200], { text: sh.stage === 'loading' ? 'Loading' : 'Creating…' }))
            break
          }
          top.push(el('TextView', [40, 1100, 800, 1200], { text: 'Save to Notion' }))
          top.push(el('Button', [40, 1220, 400, 1310], { text: 'Cancel', click: true, tap: () => ((n.view = 'home'), (n.share = null), (this.front = n.back), 'app') }))
          top.push(el('Button', [800, 1220, 1040, 1310], { text: 'Done', click: true, tap: () => ((sh.stage = 'creating'), (sh.at = this.spent), 'screen') }))
          top.push(listRow(0, 'Add to', 'Private · Quick Note', () => 'screen', 1330))
          top.push(field('notion.shareTitle', [40, 1460, 1040, 1560], 'Untitled', sh.subject, (t) => ((sh.subject = t), 'type')))
          top.push(field('notion.shareText', [40, 1580, 1040, 2300], 'Add a note', sh.text, (t) => ((sh.text = t), 'type')))
        } else if (n.view === 'editor') {
          const save = () => {
            if (n.editing < 0) {
              n.pages.push({ title: '', text: '' })
              n.editing = n.pages.length - 1
            }
            n.pages[n.editing] = { title: n.title, text: n.body }
          }
          top.push(el('ImageButton', [0, 90, 120, 210], { desc: 'Back', click: true, tap: () => ((n.view = 'home'), (this.focusKey = null), (n.editing = -1), 'screen') }))
          top.push(el('ImageButton', [940, 90, 1060, 210], { desc: 'More', click: true, tap: () => 'inplace' }))
          top.push(field('notion.title', [40, 300, 1040, 420], 'Untitled', n.title, (t) => ((n.title = t), save(), 'type')))
          top.push(field('notion.body', [40, 440, 1040, 2200], 'Tap here to continue…', n.body, (t, submit) => ((n.body = submit ? `${t}\n` : t), save(), 'type')))
        } else {
          top.push(el('TextView', [40, 100, 800, 200], { text: "Mascot's Notion" }))
          top.push(el('ImageButton', [940, 90, 1060, 210], { desc: 'New page', click: true, tap: () => ((n.view = 'editor'), (n.title = ''), (n.body = ''), (n.editing = -1), (this.focusKey = 'notion.title'), 'screen') }))
          top.push(el('TextView', [40, 260, 800, 330], { text: 'Recents' }))
          const pages = n.pages.length ? n.pages.map((p) => p.title || 'Untitled') : ['Reading list', 'Ant Mascot ideas']
          pages.slice(-4).forEach((t, k) => top.push(listRow(k, t, 'Edited just now', () => 'screen', 360)))
        }
        break
      }
    }
    // Flatten in reading order, numbering elements as the phone does.
    const nodes: Record<string, unknown>[] = [{ i: 0, cls: 'FrameLayout', b: [0, 0, 1080, 2400], depth: 0 }]
    const els: El[] = [el('FrameLayout', [0, 0, 1080, 2400])]
    const walk = (e: El, parent: number, depth: number) => {
      const i = nodes.length
      const shown: Record<string, unknown> = { ...e }
      for (const key of ['kids', 'tap', 'type', 'set', 'scrollBy']) delete shown[key]
      nodes.push({ i, ...shown, depth, parent })
      els.push(e)
      for (const kid of e.kids ?? []) walk(kid, i, depth + 1)
    }
    for (const e of top) walk(e, 0, 2)
    return { pkg, app: LABEL.get(pkg) ?? pkg, keyboard, nodes, els }
  }

  /** The screen as sent to the agent: element numbers now refer to it. */
  private screen(): Record<string, unknown> {
    const built = this.build()
    this.snap++
    this.sent = { snap: this.snap, nodes: built.nodes }
    return { pkg: built.pkg, app: built.app, w: 1080, h: 2400, rotation: 0, keyboard: built.keyboard, nodes: built.nodes, snap: this.snap }
  }

  // ---- what the apps do ----

  /**
   * What a run before this one left in the apps, as on the person's phone in the session logs: an old sum
   * in Calculator, old search results in YouTube, the About page in Settings, the timer wheel at 15 min.
   */
  leaveOldState() {
    Object.assign(this.calc, { expr: '12×3', result: '36', done: true })
    Object.assign(this.yt, { view: 'results', query: 'cats' })
    Object.assign(this.settings, { page: 'about', scrolled: true })
    Object.assign(this.clock, { tab: 'timer', m: 15 })
  }

  /** open_app with fresh: the app's task cleared, so it starts at its first screen (LinkApps.open). */
  private restart(pkg: string) {
    if (pkg === PKGS.youtube) Object.assign(this.yt, { view: 'home', typed: '', query: '' })
    if (pkg === PKGS.settings) Object.assign(this.settings, { page: 'main', scrolled: false })
    if (pkg === PKGS.maps) Object.assign(this.maps, { view: 'home', typed: '', place: '', route: null })
    if (pkg === PKGS.clock) Object.assign(this.clock, { tab: 'alarm' })
  }

  private bringUp(pkg: string, fresh = false): Effect {
    if (!LABEL.has(pkg)) throw new PhoneErr('failed', 'That app is not on the phone')
    if (fresh) this.restart(pkg)
    if (pkg !== this.front) this.focusKey = null
    this.front = pkg
    this.chrome.menu = false
    return 'app'
  }

  private loadInChrome(url: string, newTab: boolean) {
    const c = this.chrome
    if (newTab || c.cur < 0) {
      c.tabs.push(url)
      c.cur = c.tabs.length - 1
    } else c.tabs[c.cur] = url
    c.menu = false
    c.omnibox = false
  }

  private calcKey(key: string): Effect {
    const c = this.calc
    const ops: Record<string, string> = { '×': '*', '÷': '/', '−': '-', '+': '+' }
    if (key === 'AC') Object.assign(c, { expr: '', result: '', done: false })
    else if (key === '⌫') c.expr = c.expr.slice(0, -1)
    else if (key === '=') {
      if (!/^[\d.]+([×÷−+][\d.]+)*$/.test(c.expr)) return 'none'
      const value = Function(`return (${c.expr.replace(/[×÷−+]/g, (op) => ops[op])})`)() as number
      c.result = value.toLocaleString('en-US', { maximumFractionDigits: 10 })
      c.done = true
    } else if (/^\d$|^\.$/.test(key)) {
      if (c.done) Object.assign(c, { expr: '', result: '', done: false })
      c.expr += key
    } else if (ops[key]) {
      if (c.done) Object.assign(c, { expr: c.result.replace(/,/g, ''), result: '', done: false })
      c.expr += key
    } else return 'none'
    return 'inplace'
  }

  /** An intent (protocol.md §3): what it opens, and the reply's "to". */
  private intent(m: Record<string, unknown>): { effect: Effect; to: { pkg: string; app: string } } {
    this.intents.push(m)
    const str = (v: unknown) => (typeof v === 'string' ? v : '')
    const kind = str(m.kind)
    const want = str(m.pkg)
    const to = (pkg: string) => ({ pkg, app: LABEL.get(pkg) ?? pkg })
    if (want && !LABEL.has(want)) throw new PhoneErr('failed', 'No app on the phone handles that')
    switch (kind) {
      case 'timer': {
        const seconds = Number(m.seconds)
        if (!Number.isInteger(seconds) || seconds < 1 || seconds > 86400) throw new PhoneErr('failed', 'Bad timer length')
        this.timers.push({ seconds, ...(str(m.message) ? { message: str(m.message) } : {}), via: 'intent' })
        this.clock.running = seconds
        this.clock.tab = 'timer'
        if (m.show === false) return { effect: 'none', to: to(PKGS.clock) }
        this.bringUp(PKGS.clock)
        return { effect: 'app', to: to(PKGS.clock) }
      }
      case 'settings': {
        const page = str(m.page)
        this.settings = { page: page === 'about' ? 'about' : 'main', scrolled: false }
        this.bringUp(PKGS.settings)
        return { effect: 'app', to: to(PKGS.settings) }
      }
      case 'share': {
        if (!want) throw new PhoneErr('failed', 'Say which app')
        if (want !== PKGS.notion) throw new PhoneErr('failed', 'No app on the phone handles that')
        this.notion.back = this.front
        this.notion.view = 'share'
        this.notion.share = { text: str(m.text), subject: str(m.subject), stage: 'loading', at: this.spent }
        this.bringUp(PKGS.notion)
        return { effect: 'app', to: to(PKGS.notion) }
      }
      case 'search': {
        const query = str(m.query)
        if (want === PKGS.youtube) {
          Object.assign(this.yt, { view: 'results', query })
          this.bringUp(PKGS.youtube)
          return { effect: 'web', to: to(PKGS.youtube) }
        }
        this.loadInChrome(`https://www.google.com/search?q=${encodeURIComponent(query)}`, false)
        this.bringUp(PKGS.chrome)
        return { effect: 'web', to: to(PKGS.chrome) }
      }
      case 'view': {
        const raw = str(m.url)
        let url: URL
        try {
          url = new URL(raw)
        } catch {
          throw new PhoneErr('failed', 'Not a link')
        }
        if (!['http:', 'https:', 'geo:'].includes(url.protocol)) throw new PhoneErr('failed', 'Only http, https and geo links')
        const host = url.hostname.replace(/^www\./, '')
        const maps = url.protocol === 'geo:' || (host === 'google.com' && url.pathname.startsWith('/maps'))
        const yt = host === 'youtube.com' || host === 'm.youtube.com'
        const pkg = want || (maps ? PKGS.maps : yt ? PKGS.youtube : PKGS.chrome)
        if (pkg === PKGS.maps && maps) {
          const p = url.searchParams
          if (url.pathname.startsWith('/maps/dir')) {
            this.maps.route = { from: p.get('origin') || 'Your location', to: p.get('destination') ?? '', mode: p.get('travelmode') || 'driving' }
            this.maps.view = 'dir'
          } else {
            this.maps.place = p.get('query') ?? ''
            this.maps.view = 'place'
          }
        } else if (pkg === PKGS.youtube && yt && url.pathname === '/results') {
          Object.assign(this.yt, { view: 'results', query: url.searchParams.get('search_query') ?? '' })
        } else if (pkg === PKGS.chrome) {
          this.loadInChrome(url.toString(), m.new_tab === true)
        } else throw new PhoneErr('failed', 'No app on the phone handles that')
        this.bringUp(pkg)
        return { effect: 'web', to: to(pkg) }
      }
      default:
        throw new PhoneErr('unsupported', `Unknown intent kind ${kind}`)
    }
  }

  // ---- finding what a request points at (LinkAgent.target, AgentTree.find) ----

  /** The element a step means: i+snap from the last screen sent, else text / desc / view_id on a fresh read. */
  private target(m: Record<string, unknown>, built: Built, textIsTarget: boolean, preferEdit = false): { k: number; cost: number } | null {
    if (typeof m.i === 'number') {
      if (!this.sent) throw new PhoneErr('failed', 'Read the screen first')
      if (typeof m.snap === 'number' && m.snap !== this.sent.snap) throw new PhoneErr('failed', 'The screen changed since that read. Read the screen again.')
      const then = this.sent.nodes.find((x) => x.i === m.i)
      if (!then) throw new PhoneErr('failed', `There is no element ${m.i} on the last screen read`)
      const same = (x: Record<string, unknown>) => x.cls === then.cls && JSON.stringify(x.b) === JSON.stringify(then.b)
      const now = built.nodes.find((x) => x.i === m.i)
      if (now && same(now) && (now.text === then.text || then.pick)) return { k: m.i, cost: MODEL.findElement }
      // Moved or rebuilt: found again on a fresh read when exactly one view is it, else by its old words (was).
      const again = built.nodes.filter((x) => same(x) && x.text === then.text && x.desc === then.desc)
      const was = typeof m.was === 'string' ? m.was.trim().toLowerCase() : ''
      const byWords = was ? built.nodes.filter((x) => [x.text, x.desc].some((w) => typeof w === 'string' && w.trim().toLowerCase() === was)) : []
      if (again.length !== 1 && byWords.length === 1) return { k: byWords[0].i as number, cost: MODEL.findElement + MODEL.findText }
      if (again.length !== 1) throw new PhoneErr('failed', 'The screen changed since that read. Read the screen again.')
      return { k: again[0].i as number, cost: MODEL.findElement + MODEL.findText }
    }
    const keys: [string, (e: El) => (string | undefined)[]][] = [
      ...(textIsTarget ? [['text', (e: El) => [e.text, e.desc, e.hint]] as [string, (e: El) => (string | undefined)[]]] : []),
      ['into', (e) => [e.text, e.desc, e.hint]],
      ['desc', (e) => [e.desc]],
      ['view_id', (e) => [e.id]],
    ]
    for (const [key, words] of keys) {
      const q = typeof m[key] === 'string' ? (m[key] as string).trim().toLowerCase() : ''
      if (!q) continue
      const found = built.els
        .map((e, k) => ({ e, k, w: words(e).filter((x): x is string => !!x).map((x) => x.toLowerCase()) }))
        .filter((x) => x.w.some((w) => w.includes(q)))
        .sort((a, b) => Number(b.w.some((w) => w.trim() === q)) - Number(a.w.some((w) => w.trim() === q)) || Number(preferEdit && !!b.e.edit) - Number(preferEdit && !!a.e.edit) || Number(this.pressable(built, b.k) !== null) - Number(this.pressable(built, a.k) !== null) || a.k - b.k)
      if (!found.length) throw new PhoneErr('failed', `No element matches "${(m[key] as string).slice(0, 60)}"`)
      return { k: found[0].k, cost: MODEL.findText }
    }
    if (typeof m.x === 'number' && typeof m.y === 'number') {
      const x = m.x
      const y = m.y
      const hit = built.els.map((e, k) => ({ e, k })).filter(({ e }) => x >= e.b[0] && x < e.b[2] && y >= e.b[1] && y < e.b[3] && e.click).pop()
      return hit ? { k: hit.k, cost: MODEL.findText } : null
    }
    return null
  }

  /** The element a press on [k] lands on: itself when tappable, else its nearest tappable ancestor. */
  private pressable(built: Built, k: number): number | null {
    let at: number | undefined = k
    while (at !== undefined) {
      if (built.els[at].click) return at
      const parent: unknown = built.nodes[at].parent
      at = typeof parent === 'number' && parent !== at ? parent : undefined
    }
    return null
  }

  /** One screen action (agent.act, or a batch step): what it did, its phone time before settling, and how it settles. */
  private action(m: Record<string, unknown>): { how: string; effect: Effect; ms: number; extra?: Record<string, unknown> } {
    const action = typeof m.action === 'string' ? m.action : ''
    if (action === 'intent') {
      const done = this.intent(m)
      return { how: 'intent', effect: done.effect, ms: MODEL.act, extra: { to: done.to } }
    }
    if (action === 'open') {
      const pkg = typeof m.pkg === 'string' ? m.pkg : ''
      return { how: 'app', effect: this.bringUp(pkg, m.fresh === true), ms: MODEL.act }
    }
    if (action === 'nav') {
      if (m.nav === 'home') {
        this.focusKey = null
        this.front = PKGS.launcher
        return { how: 'nav', effect: 'screen', ms: MODEL.act }
      }
      if (m.nav === 'back') {
        this.focusKey = null
        this.front = PKGS.launcher
        return { how: 'nav', effect: 'screen', ms: MODEL.act }
      }
      return { how: 'nav', effect: 'screen', ms: MODEL.act }
    }
    const built = this.build()
    switch (action) {
      case 'tap':
      case 'long_press': {
        const t = this.target(m, built, true)
        if (!t) throw new PhoneErr('failed', 'Say what to tap: an element number, its text, or x and y')
        const at = this.pressable(built, t.k)
        const effect = at === null ? 'none' : (built.els[at].tap?.() ?? 'none')
        return { how: at === null ? 'gesture' : 'node', effect, ms: t.cost + MODEL.act }
      }
      case 'type':
      case 'clear': {
        const t = this.target(m, built, false, true)
        let k = t ? t.k : built.els.findIndex((e) => e.focus && e.edit)
        let cost = t?.cost ?? 5
        if (k < 0) {
          // No field named and none focused: the only one on screen (LinkAgent.onlyField).
          const fields = built.els.flatMap((e, j) => (e.edit ? [j] : []))
          if (fields.length === 1) k = fields[0]
        }
        if (k < 0) throw new PhoneErr('failed', 'Tap a text field first, or say which one to type in')
        let e = built.els[k]
        if (!e.type) {
          // Not a field itself: tapped, then typed where the keyboard went (LinkAgent.field).
          const at = this.pressable(built, k)
          if (at !== null) built.els[at].tap?.()
          const again = this.build()
          const focused = again.els.find((x) => x.focus && x.edit)
          if (!focused?.type) throw new PhoneErr('failed', 'That is not a text field')
          e = focused
          cost += MODEL.act + MODEL.read
        }
        const text = action === 'clear' ? '' : typeof m.text === 'string' ? m.text : ''
        const effect = e.type!(text, m.replace !== false, m.submit === true)
        return { how: 'type', effect: m.submit === true ? effect : 'type', ms: cost + MODEL.act }
      }
      case 'key': {
        const k = built.els.findIndex((e) => e.focus && e.edit)
        if (k < 0) throw new PhoneErr('failed', 'Tap a text field first, or say which one to type in')
        if (m.key === 'enter') return { how: 'key', effect: built.els[k].type!(typeof built.els[k].text === 'string' ? built.els[k].text! : '', true, true), ms: MODEL.act }
        return { how: 'key', effect: 'inplace', ms: MODEL.act }
      }
      case 'scroll': {
        const t = this.target(m, built, false)
        const k = t ? t.k : built.els.findIndex((e) => e.scrollBy)
        if (k < 0 || !built.els[k].scrollBy) throw new PhoneErr('failed', 'Nothing to scroll here')
        return { how: 'scroll', effect: built.els[k].scrollBy!(), ms: (t?.cost ?? MODEL.findText) + MODEL.act }
      }
      case 'swipe':
        return { how: 'gesture', effect: 'none', ms: MODEL.act + (typeof m.ms === 'number' ? m.ms : 300) }
      case 'set': {
        const t = this.target(m, built, true)
        if (!t) throw new PhoneErr('failed', 'Say which control to set')
        const e = built.els[t.k]
        if (!e.set) throw new PhoneErr('failed', 'That is not a picker, slider or field')
        const done = e.set(typeof m.value === 'string' ? m.value : '')
        return { how: 'set', effect: done.effect, ms: t.cost + MODEL.act + done.steps * MODEL.setStep, extra: { value: done.value } }
      }
      default:
        throw new PhoneErr('unsupported', `Unknown action ${action}`)
    }
  }

  // ---- the link ----

  async request(t: string, params: Record<string, unknown>, _timeoutMs: number): Promise<Record<string, unknown>> {
    const entry = { t, params, ms: 0 }
    this.log.push(entry)
    const charge = (ms: number) => (entry.ms += this.cost(ms))
    charge(MODEL.rtt)
    if (t.startsWith('agent.') && t !== 'agent.start' && !this.sessionUp) throw new PhoneErr('failed', 'No agent session')
    switch (t) {
      case 'agent.start':
        charge(MODEL.start)
        this.sessionUp = true
        return { w: 1080, h: 2400, sdk: 36, typing: true, screenshot: true, release: this.release, model: 'CPH2795', maker: 'OnePlus', build: 'CPH2795_16.0.2.400(EX01)', acts: ['into', 'was', 'fresh'] }
      case 'agent.end':
        this.sessionUp = false
        return {}
      case 'agent.screen':
        charge(MODEL.read)
        return { ...this.screen(), ms: { read: MODEL.read } }
      case 'agent.screenshot':
        charge(MODEL.screenshot)
        return { mime: 'image/jpeg', data: 'SlBFRw==', w: 461, h: 1024 }
      case 'agent.open':
      case 'agent.act': {
        const step = t === 'agent.open' ? { action: 'open', pkg: params.pkg, fresh: params.fresh } : params
        const done = this.action(step)
        const settle = params.settle !== false ? MODEL.settle[done.effect] : 0
        charge(done.ms + settle)
        if (params.settle === false) return { done: true, how: done.how, ...done.extra, ms: { act: done.ms } }
        charge(MODEL.read)
        return { done: true, how: done.how, ...done.extra, screen: this.screen(), ms: { act: done.ms, settle, read: MODEL.read } }
      }
      case 'agent.batch': {
        const steps = Array.isArray(params.steps) ? (params.steps as Record<string, unknown>[]) : []
        if (steps.length > 20) throw new PhoneErr('failed', 'At most 20 steps go in one request')
        const results: Record<string, unknown>[] = []
        let act = 0
        let settled = 0
        for (const step of steps) {
          try {
            if (step.action === 'wait') {
              const ms = typeof step.ms === 'number' ? step.ms : 1000
              const until = typeof step.until === 'string' ? step.until.toLowerCase() : ''
              const built = this.build()
              const shown = built.els.some((e) => [e.text, e.desc, e.hint, e.id].some((w) => w?.toLowerCase().includes(until)))
              if (until && !shown) throw new PhoneErr('failed', `"${step.until}" did not show within ${ms} ms`)
              act += until ? MODEL.read : ms
              results.push({ done: true, how: 'wait' })
              continue
            }
            const done = this.action(step)
            act += done.ms
            if (step.settle !== false) settled += MODEL.settle[done.effect]
            results.push({ done: true, how: done.how, ...done.extra })
          } catch (error) {
            if (!(error instanceof PhoneErr)) throw error
            results.push({ error: error.message, code: error.code })
            break
          }
        }
        charge(act + settled + MODEL.read)
        return { steps: results, screen: this.screen(), ms: { act, settle: settled, read: MODEL.read, steps: results.length } }
      }
      case 'agent.ask':
        return { allowed: true }
      case 'agent.wait':
        return { met: true }
      case 'apps.list':
        charge(MODEL.appsList)
        return { apps: APPS }
      case 'device.status':
        charge(MODEL.device)
        return { battery: 64, charging: false, ringer: 'normal', dnd: false }
      default:
        return {}
    }
  }

  send(t: string, fields: Record<string, unknown>) {
    this.log.push({ t, params: fields, ms: this.cost(MODEL.send) })
    if (t === 'clip.set' && typeof fields.text === 'string') this.clipboard = fields.text
  }
}

// ---- the MCP server and the scripted agents ------------------------------------------------

interface TaskRow {
  n: number
  task: string
  calls: number
  phoneMs: number
  computerMs: number
  e2eMs: number
  screenshots: number
  tools: string[]
}

class Run {
  readonly phone = new SimPhone()
  /** Virtual time: modelled phone time plus the agent's turns. */
  clock = Date.UTC(2026, 11, 15, 6, 30)
  calls: { tool: string; computerMs: number; phoneMs: number }[] = []
  private server?: AgentServer
  private url = ''
  private token = ''
  private id = 0

  async start() {
    const agent = makeAgent('Claude Code', 1)
    this.token = agent.token
    this.server = new AgentServer({
      port: 0,
      version: 'bench',
      agents: () => [agent.agent],
      phone: () => this.phone,
      computerName: () => 'Mac',
      used: () => {},
      changed: () => {},
      now: () => this.clock + this.phone.spent,
      // A wait in the MCP code is time the agent waits for the phone, so it counts as phone time.
      sleep: async (ms) => void (this.phone.spent += ms),
    })
    await this.server.start()
    this.url = `http://127.0.0.1:${this.server.port}/mcp`
    await this.rpc('initialize', { protocolVersion: '2025-06-18', capabilities: {}, clientInfo: { name: 'task10', version: '1' } })
  }

  /** Safe after a start that failed part way: stops the listener if it began. */
  stop = async () => {
    await this.server?.stop()
  }

  private async rpc(method: string, params: unknown): Promise<Record<string, unknown>> {
    const res = await fetch(this.url, {
      method: 'POST',
      headers: { 'content-type': 'application/json', accept: 'application/json, text/event-stream', authorization: `Bearer ${this.token}` },
      body: JSON.stringify({ jsonrpc: '2.0', id: ++this.id, method, params }),
    })
    return (await res.json()) as Record<string, unknown>
  }

  /** One tool call, as an agent makes it: a turn of thinking, then the call. Fails the bench on a tool error. */
  async call(tool: string, args: Record<string, unknown> = {}, tolerate = false): Promise<string> {
    this.clock += TURN_MS
    const phoneBefore = this.phone.spent
    const began = performance.now()
    const reply = await this.rpc('tools/call', { name: tool, arguments: args })
    const computerMs = performance.now() - began
    this.calls.push({ tool, computerMs, phoneMs: this.phone.spent - phoneBefore })
    const result = reply.result as { content?: { type: string; text?: string }[]; isError?: boolean } | undefined
    const text = (result?.content ?? []).filter((c) => c.type === 'text').map((c) => c.text ?? '').join('\n')
    if (VERBOSE) console.error(`\n>>> ${tool} ${JSON.stringify(args)}  [phone ${Math.round(this.phone.spent - phoneBefore)} ms]\n${text}`)
    if (!result || (result.isError && !tolerate)) throw new Error(`${tool} ${JSON.stringify(args)} failed:\n${text || JSON.stringify(reply.error)}`)
    return text
  }
}

/** What the agent learned, all read off tool answers. */
interface Findings {
  android?: string
  building?: string
  distance?: string
  duration?: string
  product?: string
  video?: string
  timer?: string
  tabs?: number
  copied?: string
}

// Reading tool answers as an agent would.
const quotedOn = (line: string) => [...line.matchAll(/"([^"]*)"/g)].map((m) => m[1])
const lineAfter = (text: string, has: string) => {
  const lines = text.split('\n')
  const k = lines.findIndex((l) => l.includes(has))
  return k >= 0 ? lines[k + 1] : undefined
}
const must = <T>(value: T | undefined | null, what: string, text: string): T => {
  if (value === undefined || value === null || value === '') throw new Error(`The agent could not read ${what} from:\n${text}`)
  return value
}
/** The calculator's result line: a number with grouping and no other words, not a key. */
const resultOf = (text: string) =>
  text
    .split('\n')
    .filter((l) => !l.includes(' click'))
    .map((l) => quotedOn(l)[0])
    .find((q) => q !== undefined && /^\d{1,3}(,\d{3})+$/.test(q))
const elementOf = (text: string, has: string) => {
  const line = text.split('\n').find((l) => l.includes(has))
  const m = line?.match(/\[(\d+)\]/)
  return m ? Number(m[1]) : undefined
}
const noteOf = (f: Findings) =>
  [
    `Android version: ${f.android}`,
    `Tallest building in Japan: ${f.building}`,
    `Bengaluru to Mumbai by road: ${f.distance}, ${f.duration}`,
    `847 × 293 = ${f.product}`,
    `YouTube "James Webb Space Telescope", top result: ${f.video}`,
    `Timer: ${f.timer} started in Clock`,
    `Chrome: ${f.tabs} new tabs opened`,
    `Copied ${f.copied} to the clipboard`,
  ].join('\n')

interface Task {
  run: (r: Run, f: Findings) => Promise<void>
  /** Null when the phone shows the task was done; else what is wrong. */
  check: (p: SimPhone, f: Findings) => string | null
}

const BLD = ANSWERS['tallest building in japan'].answer
const checks: Task['check'][] = [
  (p, f) => (f.android === p.release ? null : `read Android ${f.android}, phone runs ${p.release}`),
  (p, f) => {
    const url = p.chrome.tabs[p.chrome.cur] ?? ''
    if (p.front !== PKGS.chrome) return 'Chrome is not in front'
    if (new URL(url).searchParams.get('q')?.toLowerCase() !== 'tallest building in japan') return `Chrome shows ${url}`
    return f.building === BLD ? null : `read "${f.building}"`
  },
  (p, f) => {
    const r = p.maps.route
    if (p.front !== PKGS.maps || p.maps.view !== 'dir' || !r) return 'no route on screen in Maps'
    if (!/^bengaluru/i.test(r.from) || !/^mumbai/i.test(r.to) || r.mode !== 'driving') return `route is ${r.from} > ${r.to} by ${r.mode}`
    return f.distance === '986 km' && f.duration === '16 hr 56 min' ? null : `read ${f.distance}, ${f.duration}`
  },
  (p, f) => (p.calc.expr === '847×293' && p.calc.result === (847 * 293).toLocaleString('en-US') && f.product === p.calc.result ? null : `calculator ${p.calc.expr} = ${p.calc.result}, read ${f.product}`),
  (p, f) => (p.front === PKGS.youtube && p.yt.view === 'results' && p.yt.query === 'James Webb Space Telescope' && f.video === ytResults(p.yt.query)[0] ? null : `YouTube ${p.yt.view} "${p.yt.query}", read "${f.video}"`),
  (p) => {
    const last = p.timers[p.timers.length - 1]
    return last?.seconds === 300 && p.clock.running === 300 && p.timers.length === 1 ? null : `timers ${JSON.stringify(p.timers)}`
  },
  (p, f) => (p.front === PKGS.chrome && p.chrome.tabs.length === 4 && f.tabs === 3 ? null : `Chrome has ${p.chrome.tabs.length} tabs (1 before), agent says ${f.tabs}`),
  (p) => (p.clipboard === String(847 * 293) ? null : `clipboard "${p.clipboard}"`),
  (p, f) => {
    const page = p.notion.pages[p.notion.pages.length - 1]
    if (!page) return 'no Notion page saved'
    if (page.title !== NOTE_TITLE) return `note title is "${page.title}"`
    return page.text === noteOf(f) ? null : `note body is "${page.text}"`
  },
  (p) => (p.front === PKGS.launcher ? null : `front is ${p.front}`),
]

/** The fast path: direct tools; do_steps where it still taps. */
const FAST: Task['run'][] = [
  async (r, f) => {
    // As the run-4 agent did: the About page, and a tap on Version when the page doesn't say it.
    let out = await r.call('open_settings', { page: 'about' })
    if (!/Android \d/.test(out)) out = await r.call('tap', { text: 'Version' })
    f.android = must(out.match(/Android (\d+(?:\.\d+)?)/)?.[1] ?? quotedOn(out.split('\n').find((l) => l.includes('"Android version"')) ?? '')[1], 'the Android version', out)
  },
  async (r, f) => {
    const out = await r.call('web_search', { query: 'tallest building in Japan', app: 'Chrome' })
    f.building = must(quotedOn(lineAfter(out, 'Tallest building') ?? '')[0], 'the answer', out)
  },
  async (r, f) => {
    const out = await r.call('directions', { from: 'Bengaluru', to: 'Mumbai' })
    f.distance = must(out.match(/(\d[\d,.]*\s?km)/)?.[1], 'the distance', out)
    f.duration = must(out.match(/(\d+ hr \d+ min)/)?.[1], 'the time', out)
  },
  async (r, f) => {
    const opened = await r.call('open_app', { app: 'Calculator', fresh: true })
    // Old input that survived the fresh open is cleared first, as the hint says.
    const clear = /holds "/.test(opened) ? [{ tool: 'tap', text: 'AC' }] : []
    const out = await r.call('do_steps', { steps: [...clear, ...['8', '4', '7', '×', '2', '9', '3', '='].map((text) => ({ tool: 'tap', text }))] })
    f.product = must(resultOf(out), 'the result', out)
  },
  async (r, f) => {
    const out = await r.call('search_in_app', { app: 'YouTube', query: 'James Webb Space Telescope' })
    f.video = must(out.split('\n').flatMap(quotedOn).find((q) => q.includes('James Webb') && q !== 'James Webb Space Telescope'), 'a video title', out)
  },
  async (r, f) => {
    const out = await r.call('set_timer', { minutes: 5 })
    const minutes = must(out.match(/Started a (\d+) min timer/)?.[1], 'the timer', out)
    f.timer = `${minutes}-minute timer`
  },
  async (r, f) => {
    const out = await r.call('do_steps', { steps: [1, 2, 3].map(() => ({ tool: 'open_link', url: 'https://www.google.com/', app: 'Chrome', new_tab: true })) })
    f.tabs = out.split('\n').filter((l) => /^\d+\. Opened .* in a new tab/.test(l)).length
  },
  async (r, f) => {
    const out = await r.call('open_app', { app: 'Calculator' })
    const result = must(resultOf(out), 'the result', out)
    await r.call('set_clipboard', { text: result.replace(/,/g, '') })
    f.copied = result
  },
  async (r, f) => {
    // As the run-4 agent did: no app named; when the tool finds no notes app, list the apps and name Notion,
    // then wait out "Loading", tap Done and wait out "Creating…" until Notion closes.
    let out = await r.call('create_note', { title: NOTE_TITLE, text: noteOf(f) }, true)
    if (/No notes app/i.test(out)) {
      await r.call('list_apps')
      out = await r.call('create_note', { app: 'Notion', title: NOTE_TITLE, text: noteOf(f) })
    }
    for (let k = 0; k < 6 && !/saved it/.test(out); k++) {
      if (/"(Loading|Creating…)"/.test(out)) out = await r.call('wait', { ms: 3000 })
      else if (/Button "Done"/.test(out)) out = await r.call('tap', { text: 'Done' })
      else break
    }
  },
  async (r) => {
    await r.call('navigate', { action: 'home' })
  },
]

/** The generic path: open the app, then do_steps by element number (text for what a step brings up); no intent tools. */
const GENERIC: Task['run'][] = [
  async (r, f) => {
    await r.call('open_app', { app: 'Settings' })
    const out = await r.call('do_steps', { steps: [{ tool: 'scroll', direction: 'down' }, { tool: 'tap', text: 'About device' }, { tool: 'tap', text: 'Version' }] })
    f.android = must(quotedOn(out.split('\n').find((l) => l.includes('"Android version"')) ?? '')[1], 'the Android version', out)
  },
  async (r, f) => {
    const home = await r.call('open_app', { app: 'Chrome' })
    const box = must(elementOf(home, 'Search or type web address'), 'the search box', home)
    const out = await r.call('do_steps', { steps: [{ tool: 'tap', element: box }, { tool: 'type_text', text: 'tallest building in Japan', submit: true }] })
    f.building = must(quotedOn(lineAfter(out, 'Tallest building') ?? '')[0], 'the answer', out)
  },
  async (r, f) => {
    const home = await r.call('open_app', { app: 'Maps' })
    const box = must(elementOf(home, '"Search here"'), 'the search box', home)
    await r.call('do_steps', { steps: [{ tool: 'tap', element: box }, { tool: 'type_text', text: 'Mumbai', submit: true }, { tool: 'tap', text: 'Directions' }] })
    const out = await r.call('do_steps', { steps: [{ tool: 'tap', text: 'Your location' }, { tool: 'type_text', text: 'Bengaluru' }, { tool: 'tap', text: 'Bengaluru, Karnataka' }] })
    f.distance = must(out.match(/(\d[\d,.]*\s?km)/)?.[1], 'the distance', out)
    f.duration = must(out.match(/(\d+ hr \d+ min)/)?.[1], 'the time', out)
  },
  async (r, f) => {
    const keypad = await r.call('open_app', { app: 'Calculator' })
    const keys = ['8', '4', '7', '×', '2', '9', '3', '='].map((k) => must(elementOf(keypad, `Button "${k}"`), `key ${k}`, keypad))
    const out = await r.call('do_steps', { steps: keys.map((element) => ({ tool: 'tap', element })) })
    f.product = must(resultOf(out), 'the result', out)
  },
  async (r, f) => {
    const home = await r.call('open_app', { app: 'YouTube' })
    const search = must(elementOf(home, 'desc="Search"'), 'the search button', home)
    const out = await r.call('do_steps', { steps: [{ tool: 'tap', element: search }, { tool: 'type_text', text: 'James Webb Space Telescope', submit: true }] })
    f.video = must(out.split('\n').flatMap(quotedOn).find((q) => q.includes('James Webb') && q !== 'James Webb Space Telescope'), 'a video title', out)
  },
  async (r, f) => {
    const clock = await r.call('open_app', { app: 'Clock' })
    const tab = must(elementOf(clock, '"Timer"'), 'the Timer tab', clock)
    const wheels = await r.call('do_steps', { steps: [{ tool: 'tap', element: tab }] })
    const minutes = must(elementOf(wheels, 'desc="Minutes"'), 'the minutes wheel', wheels)
    const out = await r.call('do_steps', { steps: [{ tool: 'set_value', element: minutes, value: '5' }, { tool: 'tap', text: 'Start' }] })
    if (!/04:59|05:00/.test(out)) throw new Error(`The timer did not start:\n${out}`)
    f.timer = '5-minute timer'
  },
  async (r, f) => {
    const page = await r.call('open_app', { app: 'Chrome' })
    const menu = must(elementOf(page, 'desc="More options"'), 'the menu button', page)
    const out = await r.call('do_steps', { steps: [{ tool: 'tap', element: menu }, { tool: 'tap', text: 'New tab' }, { tool: 'tap', text: 'More options' }, { tool: 'tap', text: 'New tab' }, { tool: 'tap', text: 'More options' }, { tool: 'tap', text: 'New tab' }] })
    f.tabs = out.split('\n').filter((l) => /^\d+\. Tapped the element matching "New tab"/.test(l)).length
  },
  async (r, f) => {
    const out = await r.call('open_app', { app: 'Calculator' })
    const result = must(resultOf(out), 'the result', out)
    await r.call('set_clipboard', { text: result.replace(/,/g, '') })
    f.copied = result
  },
  async (r, f) => {
    const home = await r.call('open_app', { app: 'Notion' })
    const add = must(elementOf(home, 'desc="New page"'), 'the New page button', home)
    await r.call('do_steps', { steps: [{ tool: 'tap', element: add }, { tool: 'type_text', text: NOTE_TITLE }, { tool: 'tap', text: 'Tap here to continue' }, { tool: 'type_text', text: noteOf(f) }] })
  },
  async (r) => {
    await r.call('navigate', { action: 'home' })
  },
]

/**
 * The flow path, as the tool descriptions now steer an agent: no intent tools, as generic, but each task one
 * do_steps call that opens the app (fresh where an old run's state would be in the way) and finds what later
 * steps bring up by its words (tap text, type_text into), with no read in between. It runs on a phone left
 * as the session logs found it (leaveOldState); Calculator in task 8 is opened as it was, for its result.
 */
const FLOW: Task['run'][] = [
  async (r, f) => {
    const out = await r.call('do_steps', { steps: [{ tool: 'open_app', app: 'Settings', fresh: true }, { tool: 'scroll', direction: 'down' }, { tool: 'tap', text: 'About device' }, { tool: 'tap', text: 'Version' }] })
    f.android = must(quotedOn(out.split('\n').find((l) => l.includes('"Android version"')) ?? '')[1], 'the Android version', out)
  },
  async (r, f) => {
    const out = await r.call('do_steps', { steps: [{ tool: 'open_app', app: 'Chrome' }, { tool: 'type_text', into: 'Search or type web address', text: 'tallest building in Japan', submit: true }] })
    f.building = must(quotedOn(lineAfter(out, 'Tallest building') ?? '')[0], 'the answer', out)
  },
  async (r, f) => {
    const out = await r.call('do_steps', {
      steps: [
        { tool: 'open_app', app: 'Maps', fresh: true },
        { tool: 'type_text', into: 'Search here', text: 'Mumbai', submit: true },
        { tool: 'tap', text: 'Directions' },
        { tool: 'tap', text: 'Your location' },
        { tool: 'type_text', text: 'Bengaluru' },
        { tool: 'tap', text: 'Bengaluru, Karnataka' },
      ],
    })
    f.distance = must(out.match(/(\d[\d,.]*\s?km)/)?.[1], 'the distance', out)
    f.duration = must(out.match(/(\d+ hr \d+ min)/)?.[1], 'the time', out)
  },
  async (r, f) => {
    const out = await r.call('do_steps', { steps: [{ tool: 'open_app', app: 'Calculator', fresh: true }, ...['8', '4', '7', '×', '2', '9', '3', '='].map((text) => ({ tool: 'tap', text }))] })
    f.product = must(resultOf(out), 'the result', out)
  },
  async (r, f) => {
    const out = await r.call('do_steps', { steps: [{ tool: 'open_app', app: 'YouTube', fresh: true }, { tool: 'tap', text: 'Search' }, { tool: 'type_text', text: 'James Webb Space Telescope', submit: true }] })
    f.video = must(out.split('\n').flatMap(quotedOn).find((q) => q.includes('James Webb') && q !== 'James Webb Space Telescope'), 'a video title', out)
  },
  async (r, f) => {
    const out = await r.call('do_steps', { steps: [{ tool: 'open_app', app: 'Clock', fresh: true }, { tool: 'tap', text: 'Timer' }, { tool: 'set_value', text: 'Minutes', value: '5' }, { tool: 'tap', text: 'Start' }] })
    if (!/04:59|05:00/.test(out)) throw new Error(`The timer did not start:\n${out}`)
    f.timer = '5-minute timer'
  },
  async (r, f) => {
    const out = await r.call('do_steps', { steps: [{ tool: 'open_app', app: 'Chrome' }, ...[1, 2, 3].flatMap(() => [{ tool: 'tap', text: 'More options' }, { tool: 'tap', text: 'New tab' }])] })
    f.tabs = out.split('\n').filter((l) => /^\d+\. Tapped the element matching "New tab"/.test(l)).length
  },
  async (r, f) => {
    const out = await r.call('open_app', { app: 'Calculator' })
    const result = must(resultOf(out), 'the result', out)
    await r.call('set_clipboard', { text: result.replace(/,/g, '') })
    f.copied = result
  },
  async (r, f) => {
    await r.call('do_steps', { steps: [{ tool: 'open_app', app: 'Notion' }, { tool: 'tap', text: 'New page' }, { tool: 'type_text', text: NOTE_TITLE }, { tool: 'tap', text: 'Tap here to continue' }, { tool: 'type_text', text: noteOf(f) }] })
  },
  async (r) => {
    await r.call('navigate', { action: 'home' })
  },
]

async function runVariant(script: Task['run'][], leftover = false): Promise<{ rows: TaskRow[]; phone: SimPhone }> {
  const run = new Run()
  if (leftover) run.phone.leaveOldState()
  const f: Findings = {}
  const rows: TaskRow[] = []
  try {
    await run.start()
    // Chrome starts with one tab open, as on a phone in use.
    run.phone.chrome.tabs.push(NTP)
    run.phone.chrome.cur = 0
    for (const [k, step] of script.entries()) {
      const from = run.calls.length
      const shotsBefore = run.phone.count('agent.screenshot')
      await step(run, f)
      run.phone.tick()
      const wrong = checks[k](run.phone, f)
      if (wrong) throw new Error(`Task ${k + 1} (${TASKS[k]}) was not done: ${wrong}`)
      const mine = run.calls.slice(from)
      const phoneMs = mine.reduce((a, c) => a + c.phoneMs, 0)
      const computerMs = mine.reduce((a, c) => a + c.computerMs, 0)
      rows.push({ n: k + 1, task: TASKS[k], calls: mine.length, phoneMs, computerMs, e2eMs: mine.length * TURN_MS + phoneMs + computerMs, screenshots: run.phone.count('agent.screenshot') - shotsBefore, tools: mine.map((c) => c.tool) })
    }
  } finally {
    await run.stop()
  }
  return { rows, phone: run.phone }
}

// ---- report ---------------------------------------------------------------------------------

const sec = (ms: number) => (ms >= 100_000 ? `${Math.round(ms / 1000)} s` : `${(ms / 1000).toFixed(1)} s`)
const times = (a: number, b: number) => (b > 0 ? `${(a / b).toFixed(1)}×` : '–')
const sum = (rows: TaskRow[], key: 'calls' | 'phoneMs' | 'computerMs' | 'e2eMs' | 'screenshots') => rows.reduce((a, r) => a + r[key], 0)

function table(title: string, rows: TaskRow[]): string {
  const out = [
    `### ${title}`,
    '',
    '| # | Task | Before calls | Before time | After calls | Phone (model) | Computer | After end to end | Faster |',
    '|---|---|---|---|---|---|---|---|---|',
  ]
  for (const r of rows) {
    const b = BEFORE[r.n - 1]
    out.push(`| ${r.n} | ${r.task} | ${b.calls} | ${sec(b.ms)} | ${r.calls} | ${sec(r.phoneMs)} | ${r.computerMs.toFixed(1)} ms | ${sec(r.e2eMs)} | ${times(b.ms, r.e2eMs)} |`)
  }
  const calls = sum(rows, 'calls')
  const phone = sum(rows, 'phoneMs')
  const e2e = sum(rows, 'e2eMs')
  const beforePhone = BEFORE_TOTAL.calls * BEFORE_PHONE_PER_CALL
  out.push(`| | **Total** (before: harness log) | **${BEFORE_TOTAL.calls}** | **${sec(BEFORE_TOTAL.ms)}** | **${calls}** | **${sec(phone)}** | **${sum(rows, 'computerMs').toFixed(1)} ms** | **${sec(e2e)}** | **${times(BEFORE_TOTAL.ms, e2e)}** |`)
  out.push('')
  out.push(`Ratios, before / after: calls ${times(BEFORE_TOTAL.calls, calls)} (${BEFORE_TOTAL.calls} → ${calls}), phone time ${times(beforePhone, phone)} (≈${sec(beforePhone)} est. → ${sec(phone)}), end to end ${times(BEFORE_TOTAL.ms, e2e)} (${sec(BEFORE_TOTAL.ms)} → ${sec(e2e)}). Screenshots: ~10 → ${sum(rows, 'screenshots')}.`)
  return out.join('\n')
}

/** Where the two paths do not do quite the same work on the phone. */
const DIFFERENCES = [
  'Task 7: the fast path opens each new tab on https://www.google.com/ (open_link loads a page, settled as web content); the generic path opens blank New tab pages from Chrome\'s menu.',
]

const fast = await runVariant(FAST, true)
const generic = await runVariant(GENERIC)
const flow = await runVariant(FLOW, true)

const summary = (rows: TaskRow[]) => ({ calls: sum(rows, 'calls'), phoneMs: Math.round(sum(rows, 'phoneMs')), computerMs: Number(sum(rows, 'computerMs').toFixed(2)), e2eMs: Math.round(sum(rows, 'e2eMs')), screenshots: sum(rows, 'screenshots') })
if (JSON_OUT) {
  const rowsOut = (rows: TaskRow[]) => rows.map((r) => ({ ...r, phoneMs: Math.round(r.phoneMs), computerMs: Number(r.computerMs.toFixed(2)), e2eMs: Math.round(r.e2eMs) }))
  console.log(
    JSON.stringify(
      {
        turnMs: TURN_MS,
        model: MODEL,
        before: { tasks: BEFORE.map((b, k) => ({ n: k + 1, task: TASKS[k], ...b })), total: BEFORE_TOTAL, phonePerCallMs: BEFORE_PHONE_PER_CALL },
        fast: { tasks: rowsOut(fast.rows), total: summary(fast.rows) },
        generic: { tasks: rowsOut(generic.rows), total: summary(generic.rows) },
        flow: { tasks: rowsOut(flow.rows), total: summary(flow.rows) },
        differences: DIFFERENCES,
      },
      null,
      2,
    ),
  )
} else {
  console.log(`10-step phone task, before (trace-before.md) and after (this branch's MCP on a simulated OnePlus Nord 6).`)
  console.log(`End to end = calls × ${TURN_MS} ms agent turn + modelled phone time + measured computer time. Every task checked on the phone afterwards.\n`)
  console.log(table('After, direct tools (fast path)', fast.rows))
  console.log('')
  console.log(table('After, generic path (open_app + do_steps by element number, no intent tools)', generic.rows))
  console.log('')
  console.log(table('After, flow path (no intent tools; one do_steps per task by words, fresh opens; phone left with an old run\'s state)', flow.rows))
  console.log('')
  for (const d of DIFFERENCES) console.log(`Not the same work: ${d}`)
  console.log('')
  console.log('Calls per task, fast path:')
  for (const r of fast.rows) console.log(`  ${r.n}. ${r.tools.join(', ')}`)
  console.log('Calls per task, generic path:')
  for (const r of generic.rows) console.log(`  ${r.n}. ${r.tools.join(', ')}`)
  console.log('Calls per task, flow path:')
  for (const r of flow.rows) console.log(`  ${r.n}. ${r.tools.join(', ')}`)
  console.log(`\nBefore per-task rows are the agent's own table (task 6 uses the log's ~150 calls); they sum to ${BEFORE.reduce((a, b) => a + b.calls, 0)} calls and ${sec(BEFORE.reduce((a, b) => a + b.ms, 0))}, the log to ${BEFORE_TOTAL.calls} and ${sec(BEFORE_TOTAL.ms)}. Before phone time is estimated at ${BEFORE_PHONE_PER_CALL} ms a call.`)
  console.log(`Phone requests, fast path: ${fast.phone.log.length} (${[...new Set(fast.phone.log.map((l) => l.t))].map((t) => `${t} ${fast.phone.count(t)}`).join(', ')}).`)
}
