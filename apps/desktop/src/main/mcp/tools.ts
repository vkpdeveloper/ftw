// The MCP tools: their definitions for tools/list, and each call turned into phone requests. No Electron.
import { parseApps, resolveApp, type PhoneApp } from './apps'
import { explainFailure, failureOf, NO_SESSION, NOT_CONNECTED, parseStart, timeoutFor, type PhonePort, type StartInfo } from './phone'
import { checkArgs, type ObjectSchema, type PropSchema } from './schema'
import { findNodes, nodeLabel, nodeLine, parseScreen, renderScreen, screenHas, type AgentScreen, type ScreenNode } from './screen'

export type ToolContent = { type: 'text'; text: string } | { type: 'image'; data: string; mimeType: string }
export interface ToolResult {
  content: ToolContent[]
  isError?: boolean
}

export interface ToolAnnotations {
  title: string
  readOnlyHint: boolean
  destructiveHint: boolean
  idempotentHint: boolean
  openWorldHint: boolean
}

/** A tool as tools/list gives it. */
export interface ToolInfo {
  name: string
  title: string
  description: string
  inputSchema: ObjectSchema
  annotations: ToolAnnotations
}

/** What the tools remember for one agent between calls. */
export interface AgentState {
  /** The last agent.start, on which connection, and its answer. */
  started?: { session: object; at: number; info: StartInfo }
  /** The snapshot element numbers refer to, and its elements. */
  snap?: number
  nodes?: Map<number, ScreenNode>
  /** The screen's size as last read, in pixels. */
  size?: { w: number; h: number }
  /** What the elements said, to notice a scroll that changed nothing. */
  look?: string
  /** The last screenshot: its size and how many screen pixels one of its pixels is. */
  shot?: { w: number; h: number; scale: number }
  apps?: { session: object; at: number; list: PhoneApp[] }
}

export interface ToolDeps {
  phone: () => PhonePort | null
  /** This computer's name, as the phone lists it under Settings > Computers. */
  computerName: () => string
  now?: () => number
  sleep?: (ms: number) => Promise<void>
}

/** A tool call that can't go on; its message goes to the agent as the tool's error. */
export class ToolFail extends Error {}

/** agent.start is sent again after this long, or on a new connection. */
export const START_EVERY_MS = 60_000
const APPS_FRESH_MS = 120_000
/** How often wait reads the screen. */
const WAIT_STEP_MS = 400

const quoted = (text: string) => JSON.stringify(text)
const short = (text: string, max: number) => {
  const chars = [...text.replace(/\s+/g, ' ').trim()]
  return chars.length > max ? `${chars.slice(0, max - 1).join('')}…` : chars.join('')
}
const curly = (text: string) => `“${text}”`

function ago(time: number, now: number): string {
  const minutes = Math.round((now - time) / 60_000)
  if (minutes < 1) return 'just now'
  if (minutes < 60) return `${minutes} min ago`
  const hours = Math.round(minutes / 60)
  if (hours < 24) return `${hours} h ago`
  const days = Math.round(hours / 24)
  return days === 1 ? 'yesterday' : `${days} days ago`
}

/** A time as this computer's clock shows it: 2026-12-13 14:05. */
function when(time: number): string {
  const d = new Date(time)
  const p = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}

function bytes(n: number): string {
  if (n < 1024) return `${n} B`
  const units = ['KB', 'MB', 'GB', 'TB']
  let value = n / 1024
  let unit = 0
  while (value >= 1024 && unit < units.length - 1) {
    value /= 1024
    unit++
  }
  return `${value >= 10 ? Math.round(value) : value.toFixed(1)} ${units[unit]}`
}

const list = (value: unknown): Record<string, unknown>[] => (Array.isArray(value) ? value.filter((v): v is Record<string, unknown> => typeof v === 'object' && v !== null) : [])
const s = (value: unknown): string => (typeof value === 'string' ? value : typeof value === 'number' ? String(value) : '')
const n = (value: unknown): number => (typeof value === 'number' && Number.isFinite(value) ? value : 0)

// ---- what each feature needs on the phone ---------------------------------

interface Need {
  what: string
  /** The switch under Settings > Computers > (this computer). */
  setting: string
  fullOnly?: boolean
  /** A switch elsewhere that it needs too. */
  also?: string
}

const NEEDS: Record<string, Need> = {
  notifications: { what: 'Notifications', setting: 'Notifications' },
  sms: { what: 'Text messages', setting: 'Text messages', fullOnly: true },
  calls: { what: 'Calls and contacts', setting: 'Calls and contacts' },
  calllog: { what: 'Call history', setting: 'Calls and contacts', fullOnly: true, also: 'Settings > Computers > Call history' },
  phonefiles: { what: 'Phone files', setting: 'Phone files', fullOnly: true },
  filesSearch: { what: 'Searching phone files', setting: 'Phone files', fullOnly: true },
  photos: { what: 'Photos and videos', setting: 'Photos and videos' },
  media: { what: 'Music control', setting: 'Music' },
  device: { what: 'Battery, ringer and Do not disturb', setting: 'Battery, ringer, volume and Find my phone' },
  launcher: { what: 'Volume control', setting: 'Open apps' },
  apps: { what: 'The app list', setting: 'Open apps' },
  clipboard: { what: 'The clipboard', setting: 'Clipboard' },
  links: { what: 'Opening links', setting: 'Send files and links' },
}

export function missingFeature(feature: string, computer: string): string {
  const need = NEEDS[feature]
  if (!need) return `The phone doesn't offer ${feature} to this computer.`
  const verb = need.what.endsWith('s') && !need.what.startsWith('The') && !need.what.startsWith('Searching') ? 'are' : 'is'
  const also = need.also ? ` and ${need.also}` : ''
  const full = need.fullOnly ? " If it isn't listed there, it needs the full build of CalmOS on the phone." : ''
  return `${need.what} ${verb} off for this computer. On the phone, turn on Settings > Computers > ${computer} > ${need.setting}${also}.${full}`
}

export function agentsOff(phoneName: string, computer: string): string {
  return `Agents can't use ${phoneName} yet. On the phone, turn on Settings > Computers > ${computer} > AI agents. If that switch isn't there, this phone's CalmOS build can't be controlled by agents: install the full build from the releases page.`
}

// ---- schemas ----------------------------------------------------------------

const P = {
  element: { type: 'integer', minimum: 0, description: 'Element number from the last read_screen (or the screen an action returned). Best way to pick a target.' },
  text: { type: 'string', minLength: 1, maxLength: 300, description: 'Visible text, description or id to find on screen (case doesn’t matter; exact matches and tappable elements win). Use when you have no element number.' },
  x: { type: 'number', minimum: 0, description: 'X in screen pixels, as the @x,y in read_screen. Give with y.' },
  y: { type: 'number', minimum: 0, description: 'Y in screen pixels. Give with x.' },
  coords: { type: 'string', enum: ['screen', 'screenshot'], default: 'screen', description: 'What x and y are measured in: "screen" pixels (default, as read_screen shows) or the last "screenshot"’s own pixels.' },
  settle: { type: 'boolean', default: true, description: 'Wait for the screen to settle and return it (default true). Set false only for quick repeated gestures.' },
} satisfies Record<string, PropSchema>

const schema = (properties: Record<string, PropSchema>, required: string[] = []): ObjectSchema => ({ type: 'object', properties, ...(required.length ? { required } : {}), additionalProperties: false })

const targetProps = { element: P.element, text: P.text, x: P.x, y: P.y, coords: P.coords, settle: P.settle }

// ---- the tools --------------------------------------------------------------

interface Tool extends ToolInfo {
  /** The phone feature it needs besides `agent`. */
  needs?: string
  run(turn: Turn, args: Record<string, unknown>): Promise<string | ToolResult>
}

type Kind = 'read' | 'act' | 'send'

function tool(name: string, title: string, kind: Kind, description: string, inputSchema: ObjectSchema, run: Tool['run'], needs?: string): Tool {
  return {
    name,
    title,
    description,
    inputSchema,
    annotations: { title, readOnlyHint: kind === 'read', destructiveHint: kind === 'send', idempotentHint: kind === 'read', openWorldHint: kind === 'send' },
    run,
    needs,
  }
}

const TOOLS: Tool[] = [
  // Screen loop.
  tool(
    'read_screen',
    'Read the phone screen',
    'read',
    'Lists what is on the phone screen now, one element per line: [number] Kind "text" desc=… hint=… id=… @x,y (its center in screen pixels) then flags (click, long, edit, scroll, checked/unchecked, selected, focused, disabled, password). Indentation shows nesting; scroll containers show box=left,top,right,bottom. The header names the app and says when the keyboard is open. Call this first, then act by element number. Every action tool already returns the new screen, so you rarely need to call this twice in a row.',
    schema({ all: { type: 'boolean', default: false, description: 'Also list layout containers that have no text and take no action. Rarely needed.' } }),
    async (turn, args) => turn.screenText(await turn.readScreen(args.all === true)),
  ),
  tool(
    'tap',
    'Tap',
    'act',
    'Taps an element and returns the screen once it settles. Give element (best), or text to find one, or x and y. Taps that send, post, buy or pay wait for the person to allow them on the phone, which can take up to a minute.',
    schema(targetProps),
    (turn, args) => turn.touch('tap', 'Tapped', args),
  ),
  tool(
    'long_press',
    'Long press',
    'act',
    'Presses and holds an element (for menus, selecting text, moving icons) and returns the settled screen. Same targets as tap.',
    schema(targetProps),
    (turn, args) => turn.touch('long_press', 'Long pressed', args),
  ),
  tool(
    'type_text',
    'Type text',
    'act',
    'Types into a text field and returns the settled screen. Without element it types into the focused field; with element it focuses that field first. Replaces what is there unless replace is false. submit presses Enter or the keyboard’s action (search, send, go) after typing; a submit that sends a message waits for the person’s OK on the phone. Password fields are refused: the person types those.',
    schema(
      {
        text: { type: 'string', maxLength: 4000, description: 'The text to type.' },
        element: { ...P.element, description: 'The field’s element number. Leave out to use the focused field.' },
        replace: { type: 'boolean', default: true, description: 'Replace the field’s text (default true). False adds to the end.' },
        submit: { type: 'boolean', default: false, description: 'Press Enter or the keyboard’s action key after typing.' },
        settle: P.settle,
      },
      ['text'],
    ),
    (turn, args) => turn.type(args),
  ),
  tool(
    'clear_text',
    'Clear a text field',
    'act',
    'Empties a text field (the focused one, or element) and returns the settled screen.',
    schema({ element: { ...P.element, description: 'The field’s element number. Leave out to use the focused field.' }, settle: P.settle }),
    (turn, args) => turn.act('clear', turn.target(args, false), {}, args, (label) => `Cleared ${label ?? 'the focused field'}`),
  ),
  tool(
    'scroll',
    'Scroll',
    'act',
    'Scrolls a list or page and returns the settled screen. direction "down" reveals what is further down (like swiping up with a finger). Without element it scrolls the biggest scrollable area on screen. When the returned screen says nothing changed, you reached the end.',
    schema(
      {
        direction: { type: 'string', enum: ['down', 'up', 'left', 'right'], description: 'Which way to move through the content: down shows more below.' },
        element: { ...P.element, description: 'Something inside the list to scroll (its nearest scrollable container is used). Leave out for the main list.' },
        amount: { type: 'string', enum: ['page', 'half'], default: 'page', description: 'How far: a page (default) or half a page.' },
        settle: P.settle,
      },
      ['direction'],
    ),
    (turn, args) => turn.scroll(args),
  ),
  tool(
    'swipe',
    'Swipe',
    'act',
    'Drags one finger from x1,y1 to x2,y2 and returns the settled screen. For sliders, pull to refresh, carousels, games and anything scroll can’t do. Coordinates are screen pixels unless coords is "screenshot".',
    schema(
      {
        x1: { type: 'number', minimum: 0, description: 'Start x.' },
        y1: { type: 'number', minimum: 0, description: 'Start y.' },
        x2: { type: 'number', minimum: 0, description: 'End x.' },
        y2: { type: 'number', minimum: 0, description: 'End y.' },
        duration_ms: { type: 'integer', minimum: 50, maximum: 5000, default: 300, description: 'How long the swipe takes (default 300). Slower moves less like a fling.' },
        coords: P.coords,
        settle: P.settle,
      },
      ['x1', 'y1', 'x2', 'y2'],
    ),
    (turn, args) => turn.swipe(args),
  ),
  tool(
    'press_key',
    'Press a key',
    'act',
    'Presses a keyboard key in the focused field and returns the settled screen. enter may wait for the person’s OK on the phone when it would send something.',
    schema(
      { key: { type: 'string', enum: ['enter', 'backspace', 'delete', 'tab', 'left', 'right', 'up', 'down', 'home', 'end', 'select_all', 'copy', 'cut'], description: 'The key.' }, settle: P.settle },
      ['key'],
    ),
    (turn, args) => turn.act('key', null, { key: args.key }, args, () => `Pressed ${s(args.key)}`),
  ),
  tool(
    'navigate',
    'Back, home and more',
    'act',
    'Presses a system button and returns the settled screen: back, home, recents (recent apps), notifications (pulls down the shade) or quick_settings.',
    schema({ action: { type: 'string', enum: ['back', 'home', 'recents', 'notifications', 'quick_settings'], description: 'The button.' }, settle: P.settle }, ['action']),
    (turn, args) => turn.act('nav', null, { nav: args.action }, args, () => `Pressed ${s(args.action).replace('_', ' ')}`),
  ),
  tool(
    'open_app',
    'Open an app',
    'act',
    'Opens an app by its name ("Settings", "Maps") or package name and returns its screen once it settles. Faster and surer than finding its icon. If several apps match, the error lists them: call again with the package name.',
    schema({ app: { type: 'string', minLength: 1, maxLength: 200, description: 'The app’s name or package name.' }, settle: P.settle }, ['app']),
    (turn, args) => turn.openApp(s(args.app), args.settle !== false),
  ),
  tool(
    'wait',
    'Wait',
    'read',
    'Waits for something to load and returns the screen. With until_text it checks about every 0.4 s and returns as soon as that text shows, else when ms runs out.',
    schema({
      ms: { type: 'integer', minimum: 100, maximum: 10000, default: 1000, description: 'How long to wait at most, in ms (default 1000).' },
      until_text: { type: 'string', minLength: 1, maxLength: 300, description: 'Text to wait for, matched like find.' },
    }),
    (turn, args) => turn.wait(typeof args.ms === 'number' ? args.ms : 1000, typeof args.until_text === 'string' ? args.until_text : null),
  ),
  tool(
    'find',
    'Find on screen',
    'read',
    'Reads the screen and lists only the elements whose text, description, hint or id holds the words (case doesn’t matter), best matches first. Their numbers work with tap and the other actions.',
    schema({ text: { type: 'string', minLength: 1, maxLength: 300, description: 'What to look for.' } }, ['text']),
    (turn, args) => turn.find(s(args.text)),
  ),
  tool(
    'screenshot',
    'Screenshot',
    'read',
    'A picture of the phone screen as JPEG. Use it when read_screen says little or doesn’t match what should be there: games, maps, canvases, pictures, video, some web pages. To tap what you see, use tap with coords "screenshot" and the picture’s own pixels. Needs Android 11 or newer.',
    schema({ max_size: { type: 'integer', minimum: 320, maximum: 2400, default: 1280, description: 'Longest side of the picture in pixels (default 1280). Smaller is faster.' } }),
    (turn, args) => turn.screenshot(typeof args.max_size === 'number' ? args.max_size : 1280),
  ),

  // The phone as a whole.
  tool('phone_status', 'Phone status', 'read', 'The phone’s name, battery, ringer and Do not disturb, its Android version, and which tools work with it now and how to turn on the rest.', schema({}), (turn) => turn.status()),
  tool(
    'list_apps',
    'List apps',
    'read',
    'Every app on the phone that can be opened, as name (package), sorted by name.',
    schema({ query: { type: 'string', maxLength: 100, description: 'Only apps whose name or package holds this.' } }),
    async (turn, args) => {
      const apps = await turn.apps(true)
      const want = s(args.query).toLowerCase()
      const shown = want ? apps.filter((a) => a.label.toLowerCase().includes(want) || a.pkg.toLowerCase().includes(want)) : apps
      if (!shown.length) return want ? `No app matches "${s(args.query)}".` : 'No apps.'
      return [`${shown.length} app${shown.length === 1 ? '' : 's'}:`, ...shown.map((a) => `${a.label} (${a.pkg})`)].join('\n')
    },
    'apps',
  ),

  // Notifications.
  tool(
    'list_notifications',
    'List notifications',
    'read',
    'The notifications on the phone now, newest first, with their key (for the other notification tools), app, title, text, and whether they take a reply or have action buttons.',
    schema({}),
    async (turn) => turn.notificationsText(await turn.notifications()),
    'notifications',
  ),
  tool(
    'open_notification',
    'Open a notification',
    'act',
    'Opens a notification on the phone as a tap in the shade would. Call read_screen after to see what opened.',
    schema({ key: { type: 'string', minLength: 1, description: 'The notification’s key from list_notifications.' } }, ['key']),
    async (turn, args) => {
      await turn.request('notif.open', { key: s(args.key) })
      return 'Opened it on the phone. Call read_screen to see what opened.'
    },
    'notifications',
  ),
  tool(
    'dismiss_notification',
    'Dismiss a notification',
    'act',
    'Clears a notification from the phone.',
    schema({ key: { type: 'string', minLength: 1, description: 'The notification’s key from list_notifications.' } }, ['key']),
    async (turn, args) => {
      turn.send('notif.dismiss', { key: s(args.key) })
      return 'Dismissed.'
    },
    'notifications',
  ),
  tool(
    'reply_notification',
    'Reply to a notification',
    'send',
    'Sends a reply from a notification that takes one (a message from a chat app, say). The person allows it on the phone first, which can take up to a minute.',
    schema({ key: { type: 'string', minLength: 1, description: 'The notification’s key from list_notifications.' }, text: { type: 'string', minLength: 1, maxLength: 4000, description: 'The reply.' } }, ['key', 'text']),
    async (turn, args) => {
      const notif = await turn.notification(s(args.key))
      if (notif.canReply !== true) throw new ToolFail("That notification doesn't take a reply. Open it with open_notification and reply in its app.")
      await turn.ask(`reply to ${curly(short(s(notif.title) || s(notif.appName), 60))} in ${s(notif.appName) || 'an app'}`, s(args.text))
      await turn.request('notif.reply', { key: s(notif.key), text: s(args.text) })
      return 'Reply sent.'
    },
    'notifications',
  ),
  tool(
    'notification_action',
    'Press a notification button',
    'send',
    'Presses one of a notification’s buttons, such as Mark as read or Archive. The person allows it on the phone first.',
    schema(
      { key: { type: 'string', minLength: 1, description: 'The notification’s key from list_notifications.' }, action_id: { type: 'string', minLength: 1, description: 'The button’s id from list_notifications.' } },
      ['key', 'action_id'],
    ),
    async (turn, args) => {
      const notif = await turn.notification(s(args.key))
      const action = list(notif.actions).find((a) => s(a.id) === s(args.action_id))
      if (!action) throw new ToolFail(`That notification has no button "${s(args.action_id)}". Call list_notifications to see its buttons.`)
      await turn.ask(`press ${curly(short(s(action.title), 40))} on a ${s(notif.appName) || 'phone'} notification`, short([s(notif.title), s(notif.text)].filter(Boolean).join(': '), 300))
      await turn.request('notif.action', { key: s(notif.key), actionId: s(action.id) })
      return `Pressed ${curly(s(action.title))}.`
    },
    'notifications',
  ),

  // Texts.
  tool(
    'list_text_threads',
    'List text conversations',
    'read',
    'Text message (SMS) conversations, newest first, with thread_id, who, when and the last message.',
    schema({ limit: { type: 'integer', minimum: 1, maximum: 200, default: 30, description: 'How many (default 30).' } }),
    async (turn, args) => {
      const data = await turn.request('sms.threads', { limit: typeof args.limit === 'number' ? args.limit : 30 })
      const threads = list(data.threads)
      if (!threads.length) return 'No text conversations.'
      const now = turn.now()
      return threads
        .map((t) => {
          const who = s(t.name) ? `${s(t.name)} (${s(t.address)})` : s(t.address)
          return `thread_id=${s(t.threadId)} · ${who} · ${ago(n(t.time), now)}${t.unread === true ? ' · unread' : ''}\n  ${quoted(short(s(t.snippet), 200))}`
        })
        .join('\n')
    },
    'sms',
  ),
  tool(
    'read_text_thread',
    'Read a text conversation',
    'read',
    'The messages in one text conversation, oldest to newest.',
    schema({ thread_id: { type: 'string', minLength: 1, description: 'From list_text_threads.' }, limit: { type: 'integer', minimum: 1, maximum: 500, default: 30, description: 'How many of the newest messages (default 30).' } }, ['thread_id']),
    async (turn, args) => {
      const data = await turn.request('sms.messages', { threadId: s(args.thread_id), limit: typeof args.limit === 'number' ? args.limit : 30 })
      const messages = list(data.messages).sort((a, b) => n(a.time) - n(b.time))
      if (!messages.length) return 'No messages in that conversation.'
      return messages
        .map((m) => {
          const who = m.out === true ? 'Me' : s(m.name) || s(m.address)
          const parts = list(m.parts).length ? ` [${list(m.parts).length} attachment${list(m.parts).length === 1 ? '' : 's'}]` : ''
          return `${when(n(m.time))} ${who}: ${s(m.body)}${parts}`
        })
        .join('\n')
    },
    'sms',
  ),
  tool(
    'send_text',
    'Send a text',
    'send',
    'Sends a text message (SMS) from the phone. The person allows it on the phone first, which can take up to a minute.',
    schema({ to: { type: 'string', minLength: 1, maxLength: 60, description: 'Phone number to send to.' }, body: { type: 'string', minLength: 1, maxLength: 2000, description: 'The message.' } }, ['to', 'body']),
    async (turn, args) => {
      await turn.ask(`send a text to ${s(args.to)}`, s(args.body))
      await turn.request('sms.send', { address: s(args.to), body: s(args.body) })
      return `Text sent to ${s(args.to)}.`
    },
    'sms',
  ),

  // Calls and contacts.
  tool(
    'call',
    'Call a number',
    'send',
    'Starts a phone call from the phone. The person allows it on the phone first.',
    schema({ number: { type: 'string', minLength: 1, maxLength: 60, description: 'The number to call.' } }, ['number']),
    async (turn, args) => {
      await turn.ask(`call ${s(args.number)}`)
      await turn.request('call.dial', { number: s(args.number) })
      return `Calling ${s(args.number)}.`
    },
    'calls',
  ),
  tool('answer_call', 'Answer the call', 'act', 'Answers the phone’s ringing call.', schema({}), async (turn) => {
    await turn.request('call.answer', {})
    return 'Answered.'
  }, 'calls'),
  tool('decline_call', 'Decline the call', 'act', 'Declines the ringing call, or hangs up the one under way.', schema({}), async (turn) => {
    await turn.request('call.decline', {})
    return 'Declined.'
  }, 'calls'),
  tool(
    'call_log',
    'Call history',
    'read',
    'Recent calls, newest first: in, out, missed and more, with who, when and how long.',
    schema({ limit: { type: 'integer', minimum: 1, maximum: 200, default: 30, description: 'How many (default 30).' } }),
    async (turn, args) => {
      const data = await turn.request('calllog.list', { limit: typeof args.limit === 'number' ? args.limit : 30 })
      const calls = list(data.calls)
      if (!calls.length) return 'No calls.'
      return calls
        .map((c) => {
          const who = c.hidden === true ? 'private number' : s(c.name) ? `${s(c.name)} (${s(c.number)})` : s(c.number)
          const secs = Math.round(n(c.duration) / 1000)
          const length = secs ? ` · ${secs >= 60 ? `${Math.floor(secs / 60)} min ${secs % 60} s` : `${secs} s`}` : ''
          return `${s(c.type) || 'call'} · ${who} · ${when(n(c.time))}${length}${c.video === true ? ' · video' : ''}`
        })
        .join('\n')
    },
    'calllog',
  ),
  tool(
    'search_contacts',
    'Search contacts',
    'read',
    'Contacts whose name or number holds the words, with their numbers.',
    schema({ query: { type: 'string', minLength: 1, maxLength: 100, description: 'A name or part of a number.' } }, ['query']),
    async (turn, args) => {
      const data = await turn.request('contacts.search', { q: s(args.query) })
      const contacts = list(data.contacts)
      if (!contacts.length) return `No contact matches "${s(args.query)}".`
      return contacts.map((c) => `${s(c.name)}: ${(Array.isArray(c.numbers) ? c.numbers.map(s) : []).join(', ')}`).join('\n')
    },
    'calls',
  ),

  // Files and photos.
  tool(
    'list_files',
    'List phone files',
    'read',
    'Lists a folder in the phone’s shared storage. Without path it lists the storage roots (internal storage, SD card).',
    schema({ path: { type: 'string', maxLength: 1000, description: 'An absolute folder path on the phone, from an earlier answer.' } }),
    async (turn, args) => {
      if (!s(args.path)) {
        const roots = list((await turn.request('files.roots', {})).roots)
        return roots.length ? roots.map((r) => `${s(r.path)} · ${s(r.name)} · ${bytes(n(r.free))} free of ${bytes(n(r.total))}`).join('\n') : 'No storage found.'
      }
      const data = await turn.request('files.list', { path: s(args.path) }, 60_000)
      const entries = list(data.entries)
      return [`${s(data.path) || s(args.path)}: ${entries.length} item${entries.length === 1 ? '' : 's'}`, ...entries.map(entryLine)].join('\n')
    },
    'phonefiles',
  ),
  tool(
    'search_files',
    'Search phone files',
    'read',
    'Finds files in the phone’s shared storage by name.',
    schema({ query: { type: 'string', minLength: 1, maxLength: 200, description: 'Part of the file name.' }, limit: { type: 'integer', minimum: 1, maximum: 500, default: 50, description: 'How many at most (default 50).' } }, ['query']),
    async (turn, args) => {
      const data = await turn.request('files.search', { q: s(args.query), limit: typeof args.limit === 'number' ? args.limit : 50 }, 60_000)
      const entries = list(data.entries)
      if (!entries.length) return `No file matches "${s(args.query)}".`
      return [...entries.map(entryLine), ...(data.truncated === true ? ['(more match; search with more of the name)'] : [])].join('\n')
    },
    'filesSearch',
  ),
  tool(
    'recent_photos',
    'Recent photos',
    'read',
    'The newest photos and videos on the phone, with photo_id (for get_photo), name, date and size.',
    schema({ limit: { type: 'integer', minimum: 1, maximum: 100, default: 20, description: 'How many (default 20).' } }),
    async (turn, args) => {
      const photos = list((await turn.request('photos.recent', { limit: typeof args.limit === 'number' ? args.limit : 20 })).photos)
      if (!photos.length) return 'No photos.'
      return photos
        .map((p) => {
          const video = s(p.kind) === 'video' ? ` · video ${Math.round(n(p.duration) / 1000)} s` : ''
          return `photo_id=${s(p.id)} · ${s(p.name)} · ${when(n(p.time))} · ${n(p.width)}×${n(p.height)} · ${bytes(n(p.size))}${video}`
        })
        .join('\n')
    },
    'photos',
  ),
  tool(
    'get_photo',
    'Look at a photo',
    'read',
    'A small preview (256 px) of a photo or a video’s first frame, as JPEG.',
    schema({ photo_id: { type: 'string', minLength: 1, description: 'From recent_photos.' } }, ['photo_id']),
    async (turn, args) => {
      const data = await turn.request('photos.thumb', { photoId: s(args.photo_id) })
      if (!s(data.data)) throw new ToolFail('The phone sent no picture for that photo.')
      return { content: [{ type: 'image', data: s(data.data), mimeType: 'image/jpeg' }, { type: 'text', text: `Preview of photo ${s(args.photo_id)}.` }] }
    },
    'photos',
  ),

  // Small controls.
  tool(
    'media_control',
    'Music control',
    'act',
    'Controls what is playing on the phone.',
    schema({ action: { type: 'string', enum: ['play', 'pause', 'next', 'prev', 'volume_up', 'volume_down'], description: 'What to do.' } }, ['action']),
    async (turn, args) => {
      await turn.request('media.control', { action: s(args.action) })
      return 'Done.'
    },
    'media',
  ),
  tool(
    'set_volume',
    'Set the volume',
    'act',
    'Sets the phone’s media volume to a level, or steps it up or down. The answer gives the level and its range (often 0 to 15).',
    schema({ level: { type: 'integer', minimum: 0, maximum: 100, description: 'The level on the phone’s own scale.' }, step: { type: 'integer', minimum: -1, maximum: 1, description: '1 for one step up, -1 for one step down.' } }),
    async (turn, args) => {
      const step = typeof args.step === 'number' ? args.step : 0
      if (typeof args.level !== 'number' && step === 0) throw new ToolFail('Give level, or step 1 or -1.')
      const data = await turn.request('device.volume', typeof args.level === 'number' ? { level: args.level } : { step })
      return `Volume ${n(data.level)} (from ${n(data.min)} to ${n(data.max)}).`
    },
    'launcher',
  ),
  tool(
    'set_dnd',
    'Do not disturb',
    'act',
    'Turns Do not disturb on or off on the phone.',
    schema({ on: { type: 'boolean', description: 'true for on.' } }, ['on']),
    async (turn, args) => {
      await turn.request('dnd.set', { on: args.on === true })
      return `Do not disturb is ${args.on === true ? 'on' : 'off'}.`
    },
    'device',
  ),
  tool(
    'ring_phone',
    'Ring the phone',
    'act',
    'Rings the phone loudly so the person can find it, or stops it.',
    schema({ on: { type: 'boolean', description: 'true to ring, false to stop.' } }, ['on']),
    async (turn, args) => {
      await turn.request('find.ring', { on: args.on === true })
      return args.on === true ? 'Ringing.' : 'Stopped ringing.'
    },
    'device',
  ),
  tool(
    'set_clipboard',
    'Set the phone clipboard',
    'act',
    'Puts text on the phone’s clipboard, ready to paste.',
    schema({ text: { type: 'string', minLength: 1, maxLength: 100000, description: 'The text.' } }, ['text']),
    async (turn, args) => {
      turn.send('clip.set', { text: s(args.text) })
      return 'On the phone’s clipboard.'
    },
    'clipboard',
  ),
  tool(
    'open_link',
    'Open a link',
    'act',
    'Opens a web link on the phone, in its browser or the app that handles it. http and https only.',
    schema({ url: { type: 'string', minLength: 1, maxLength: 4000, description: 'The http or https link.' } }, ['url']),
    async (turn, args) => {
      let url: URL
      try {
        url = new URL(s(args.url))
      } catch {
        throw new ToolFail('That is not a link. Give a full http or https address.')
      }
      if (url.protocol !== 'http:' && url.protocol !== 'https:') throw new ToolFail('Only http and https links can be opened.')
      turn.send('link.open', { url: url.toString() })
      return 'Opened on the phone. Call read_screen to see it.'
    },
    'links',
  ),
]

function entryLine(e: Record<string, unknown>): string {
  if (e.dir === true) return `${s(e.path)}/`
  return `${s(e.path)} · ${bytes(n(e.size))} · ${when(n(e.modified))}`
}

const BY_NAME = new Map(TOOLS.map((t) => [t.name, t]))

/** Every tool, as tools/list gives them. */
export const toolList = (): ToolInfo[] => TOOLS.map(({ name, title, description, inputSchema, annotations }) => ({ name, title, description, inputSchema, annotations }))
export const hasTool = (name: string) => BY_NAME.has(name)

// ---- one call ---------------------------------------------------------------

/** One tool call for one agent: its phone, its memory and the helpers the tools use. */
export class Turn {
  constructor(
    private readonly phone: PhonePort,
    private readonly state: AgentState,
    private readonly agentName: string,
    private readonly deps: ToolDeps,
  ) {}

  now = () => (this.deps.now ?? Date.now)()
  private sleep = (ms: number) => (this.deps.sleep ?? ((t: number) => new Promise<void>((done) => setTimeout(done, t))))(ms)

  /** A plain request; a failure becomes the tool's error. */
  async request(t: string, params: Record<string, unknown>, timeoutMs = timeoutFor(t)): Promise<Record<string, unknown>> {
    try {
      return await this.phone.request(t, params, timeoutMs)
    } catch (error) {
      throw new ToolFail(explainFailure(failureOf(error)))
    }
  }

  send(t: string, fields: Record<string, unknown>) {
    this.phone.send(t, fields)
  }

  /** agent.start, unless one went on this connection in the last minute. */
  async start(force = false): Promise<StartInfo> {
    const started = this.state.started
    if (!force && started && started.session === this.phone.session && this.now() - started.at < START_EVERY_MS) return started.info
    const data = await this.request('agent.start', { agent: this.agentName })
    const info = parseStart(data)
    this.state.started = { session: this.phone.session, at: this.now(), info }
    return info
  }

  /** An agent.* request; when the phone has no session for it, one agent.start and one try more. */
  async agent(t: string, params: Record<string, unknown>): Promise<Record<string, unknown>> {
    const go = () => this.phone.request(t, { ...params, agent: this.agentName }, timeoutFor(t))
    try {
      return await go()
    } catch (error) {
      const failure = failureOf(error)
      if (failure.message !== NO_SESSION) throw new ToolFail(explainFailure(failure))
      this.state.started = undefined
      await this.start(true)
      try {
        return await go()
      } catch (again) {
        throw new ToolFail(explainFailure(failureOf(again)))
      }
    }
  }

  /** The person's OK on the phone for something that isn't a screen action; refused unless they allow it. */
  async ask(action: string, detail?: string) {
    const data = await this.agent('agent.ask', { action: short(action, 120), ...(detail ? { detail: short(detail, 300) } : {}) })
    if (data.allowed !== true) throw new ToolFail(explainFailure({ code: 'denied', message: 'Not allowed on the phone' }))
  }

  // ---- the screen ----

  private remember(screen: AgentScreen) {
    this.state.snap = screen.snap
    this.state.nodes = new Map(screen.nodes.map((node) => [node.i, node]))
    if (screen.w && screen.h) this.state.size = { w: screen.w, h: screen.h }
    this.state.look = screen.pkg + '\n' + screen.nodes.map((node) => `${node.text ?? ''}|${node.desc ?? ''}|${node.b.join(',')}`).join('\n')
  }

  private forget() {
    this.state.snap = undefined
    this.state.nodes = undefined
    this.state.look = undefined
  }

  async readScreen(all = false): Promise<AgentScreen> {
    const screen = parseScreen(await this.agent('agent.screen', all ? { all: true } : {}))
    if (!screen) throw new ToolFail('The phone sent a screen this version of CalmOS cannot read. Update CalmOS on the phone and on this computer.')
    this.remember(screen)
    return screen
  }

  screenText(screen: AgentScreen): string {
    return renderScreen(screen)
  }

  /** Coordinates in screen pixels, from the agent's x and y. */
  private point(x: number, y: number, coords: unknown): [number, number] {
    let px = x
    let py = y
    if (coords === 'screenshot') {
      const shot = this.state.shot
      if (!shot) throw new ToolFail('coords "screenshot" needs a screenshot first. Call screenshot, or give x and y in screen pixels.')
      px = x * shot.scale
      py = y * shot.scale
    }
    px = Math.round(px)
    py = Math.round(py)
    const size = this.state.size
    if (size && (px >= size.w || py >= size.h)) throw new ToolFail(`${px},${py} is off the screen, which is ${size.w}×${size.h} pixels.${coords === 'screenshot' ? '' : ' If you measured on a screenshot, pass coords "screenshot".'}`)
    return [px, py]
  }

  /** What to act on, as act's target fields and words for the answer; null when nothing was given and [optional]. */
  target(args: Record<string, unknown>, coordinates = true): { params: Record<string, unknown>; label: string } | null {
    const hasElement = typeof args.element === 'number'
    const hasText = typeof args.text === 'string' && coordinates
    const hasX = typeof args.x === 'number'
    const hasY = typeof args.y === 'number'
    if (hasX !== hasY) throw new ToolFail('Give both x and y, or use element instead.')
    if ([hasElement, hasText, hasX].filter(Boolean).length > 1) throw new ToolFail('Give one target: element, text, or x and y.')
    if (hasElement) {
      const i = args.element as number
      if (this.state.snap === undefined) throw new ToolFail('Element numbers come from read_screen. Call read_screen first, then use a number from it.')
      const node = this.state.nodes?.get(i)
      if (this.state.nodes && !node) throw new ToolFail(`There is no element [${i}] on the last screen read. Use a number from the latest screen, or call read_screen again.`)
      return { params: { i, snap: this.state.snap }, label: node ? nodeLabel(node) : `[${i}]` }
    }
    if (hasText) return { params: { text: args.text }, label: `the element matching ${quoted(args.text as string)}` }
    if (hasX) {
      const [x, y] = this.point(args.x as number, args.y as number, args.coords)
      return { params: { x, y }, label: `${x},${y}` }
    }
    return null
  }

  /** One agent.act, answered with what was done and the settled screen. */
  async act(
    action: string,
    target: { params: Record<string, unknown>; label: string } | null,
    extra: Record<string, unknown>,
    args: Record<string, unknown>,
    say: (label: string | null) => string,
    after?: (before: string | undefined) => string | null,
  ): Promise<string> {
    const settle = args.settle !== false
    const before = this.state.look
    const reply = await this.agent('agent.act', { action, ...(target?.params ?? {}), ...extra, settle })
    return this.afterAct(say(target?.label ?? null), reply, settle, after ? () => after(before) : undefined)
  }

  private afterAct(done: string, reply: Record<string, unknown>, settle: boolean, note?: () => string | null): string {
    const lines = [`${done}.`]
    if (typeof reply.blocked === 'string' && reply.blocked) {
      this.forget()
      lines.push('', `${reply.blocked.replace(/[.\s]+$/, '')}. The screen now shows an app agents can't use. Use navigate with back or home to leave it, or tell the person.`)
      return lines.join('\n')
    }
    const screen = reply.screen === undefined || reply.screen === null ? null : parseScreen(reply.screen)
    if (screen) {
      this.remember(screen)
      const extra = note?.()
      if (extra) lines[0] += ` ${extra}`
      lines.push('', renderScreen(screen))
    } else if (!settle) {
      lines.push('The screen was not read. Call read_screen before using element numbers again.')
    } else {
      lines.push('Call read_screen to see the screen now.')
    }
    return lines.join('\n')
  }

  async touch(action: 'tap' | 'long_press', verb: string, args: Record<string, unknown>): Promise<string> {
    const target = this.target(args)
    if (!target) throw new ToolFail(`Say what to ${action === 'tap' ? 'tap' : 'press'}: element (a number from read_screen), text, or x and y.`)
    return this.act(action, target, {}, args, (label) => `${verb} ${label}`)
  }

  async type(args: Record<string, unknown>): Promise<string> {
    const target = this.target({ element: args.element }, false)
    const text = s(args.text)
    const replace = args.replace !== false
    const submit = args.submit === true
    return this.act('type', target, { text, replace, submit }, args, (label) => {
      const into = label ? ` into ${label}` : ''
      return `${replace ? 'Typed' : 'Added'} ${quoted(short(text, 80))}${into}${submit ? ' and pressed Enter' : ''}`
    })
  }

  async scroll(args: Record<string, unknown>): Promise<string> {
    const target = this.target({ element: args.element }, false)
    const direction = s(args.direction)
    return this.act(
      'scroll',
      target,
      { direction, amount: args.amount === 'half' ? 'half' : 'page' },
      args,
      (label) => `Scrolled ${direction}${label ? ` in ${label}` : ''}`,
      (before) => (before !== undefined && before === this.state.look ? 'Nothing changed: this is probably the end in that direction.' : null),
    )
  }

  async swipe(args: Record<string, unknown>): Promise<string> {
    const [x1, y1] = this.point(args.x1 as number, args.y1 as number, args.coords)
    const [x2, y2] = this.point(args.x2 as number, args.y2 as number, args.coords)
    const ms = typeof args.duration_ms === 'number' ? args.duration_ms : 300
    return this.act('swipe', null, { x1, y1, x2, y2, ms }, args, () => `Swiped from ${x1},${y1} to ${x2},${y2}`)
  }

  async apps(fresh = false): Promise<PhoneApp[]> {
    const kept = this.state.apps
    if (!fresh && kept && kept.session === this.phone.session && this.now() - kept.at < APPS_FRESH_MS) return kept.list
    const apps = parseApps((await this.request('apps.list', {})).apps)
    this.state.apps = { session: this.phone.session, at: this.now(), list: apps }
    return apps
  }

  async openApp(query: string, settle: boolean): Promise<string> {
    let app: PhoneApp
    if (this.phone.features.includes('apps')) {
      let match = resolveApp(await this.apps(), query)
      // Installed since the list was read: ask once more.
      if (!match.ok && this.state.apps && this.now() - this.state.apps.at > 2_000) match = resolveApp(await this.apps(true), query)
      if (!match.ok) throw new ToolFail(match.error)
      app = match.app
    } else if (/^[a-z][\w]*(\.[\w]+)+$/i.test(query.trim())) {
      app = { pkg: query.trim(), label: query.trim() }
    } else {
      throw new ToolFail(`${missingFeature('apps', this.deps.computerName())} Or call open_app with the app's package name.`)
    }
    const reply = await this.agent('agent.open', { pkg: app.pkg, settle })
    return this.afterAct(`Opened ${app.label} (${app.pkg})`, reply, settle)
  }

  async wait(ms: number, until: string | null): Promise<string> {
    const start = this.now()
    if (!until) {
      await this.sleep(ms)
      return `Waited ${ms} ms.\n\n${renderScreen(await this.readScreen())}`
    }
    for (;;) {
      const screen = await this.readScreen()
      const waited = this.now() - start
      if (screenHas(screen, until)) return `${quoted(until)} is on screen${waited >= 50 ? ` after ${Math.round(waited)} ms` : ''}.\n\n${renderScreen(screen)}`
      if (waited + WAIT_STEP_MS > ms) return `${quoted(until)} did not show within ${ms} ms.\n\n${renderScreen(screen)}`
      await this.sleep(WAIT_STEP_MS)
    }
  }

  async find(query: string): Promise<string> {
    const screen = await this.readScreen()
    const found = findNodes(screen.nodes, query)
    const app = screen.app || screen.pkg
    if (!found.length)
      return `Nothing on screen${app ? ` in ${app}` : ''} matches ${quoted(query)}. It may be further down (scroll), behind a menu, or drawn as a picture (screenshot).`
    return [`${found.length === 1 ? '1 element matches' : `${found.length} elements match`} ${quoted(query)}${app ? ` in ${app}` : ''}:`, ...found.map(nodeLine)].join('\n')
  }

  async screenshot(maxSize: number): Promise<ToolResult> {
    const info = await this.start()
    if (!info.screenshot) throw new ToolFail('Screenshots need Android 11 or newer on the phone. Use read_screen instead.')
    const data = await this.agent('agent.screenshot', { maxSize, quality: 70 })
    const image = s(data.data)
    if (!image) throw new ToolFail('The phone sent no picture. Try again, or use read_screen.')
    const w = n(data.w)
    const h = n(data.h)
    const known = this.state.size ?? (info.w && info.h ? { w: info.w, h: info.h } : null)
    const lines = [`Screenshot, ${w}×${h} pixels.`]
    if (known && w && h) {
      const long = Math.max(known.w, known.h)
      const shortSide = Math.min(known.w, known.h)
      const real = w >= h ? { w: long, h: shortSide } : { w: shortSide, h: long }
      const scale = real.w / w
      this.state.shot = { w, h, scale }
      this.state.size = real
      lines[0] = `Screenshot, ${w}×${h} pixels, of the ${real.w}×${real.h} screen.`
      if (Math.abs(scale - 1) > 0.001) lines.push(`To act on what you see here, pass its position with coords "screenshot", or multiply by ${Number(scale.toFixed(4))} for screen pixels.`)
    } else {
      this.state.shot = undefined
    }
    return { content: [{ type: 'image', data: image, mimeType: s(data.mime) || 'image/jpeg' }, { type: 'text', text: lines.join(' ') }] }
  }

  // ---- the rest ----

  async notifications(): Promise<Record<string, unknown>[]> {
    return list((await this.request('notif.list', {})).items).sort((a, b) => n(b.time) - n(a.time))
  }

  async notification(key: string): Promise<Record<string, unknown>> {
    const found = (await this.notifications()).find((item) => s(item.key) === key)
    if (!found) throw new ToolFail('No notification has that key now. Call list_notifications for the current ones.')
    return found
  }

  notificationsText(items: Record<string, unknown>[]): string {
    if (!items.length) return 'No notifications.'
    const now = this.now()
    return items
      .map((item) => {
        const head = `key=${s(item.key)} · ${s(item.appName) || s(item.pkg)} · ${ago(n(item.time), now)}${item.canReply === true ? ' · can reply' : ''}`
        const lines = [head]
        const title = s(item.title)
        const text = s(item.text)
        if (title || text) lines.push(`  ${[title, text].filter(Boolean).map((t) => short(t, 300)).join(': ')}`)
        for (const m of list(item.messages).slice(-3)) lines.push(`  ${s(m.sender) || '?'}: ${short(s(m.text), 200)}`)
        const actions = list(item.actions)
        if (actions.length) lines.push(`  buttons: ${actions.map((a) => `${s(a.id)} ${quoted(s(a.title))}`).join(', ')}`)
        return lines.join('\n')
      })
      .join('\n')
  }

  async status(): Promise<string> {
    const info = await this.start()
    const lines = [`Phone: ${this.phone.name}, connected.`]
    if (this.phone.features.includes('device')) {
      try {
        const d = await this.phone.request('device.status', {}, timeoutFor('device.status'))
        lines.push(`Battery ${n(d.battery)}%${d.charging === true ? ', charging' : ''}. Ringer ${s(d.ringer) || 'unknown'}. Do not disturb ${d.dnd === true ? 'on' : 'off'}.`)
      } catch {}
    }
    const screen = this.state.size ?? (info.w && info.h ? { w: info.w, h: info.h } : null)
    lines.push(
      `Screen control: on${info.sdk ? `, Android API ${info.sdk}` : ''}${screen ? `, ${screen.w}×${screen.h}` : ''}; screenshots ${info.screenshot ? 'yes' : 'no (needs Android 11)'}.`,
    )
    const computer = this.deps.computerName()
    const groups: [string, string][] = [
      ['notifications', 'notifications'],
      ['sms', 'texts'],
      ['calls', 'calls and contacts'],
      ['calllog', 'call history'],
      ['phonefiles', 'files'],
      ['photos', 'photos'],
      ['media', 'music'],
      ['device', 'Do not disturb and ringing'],
      ['launcher', 'volume'],
      ['apps', 'app list'],
      ['clipboard', 'clipboard'],
      ['links', 'links'],
    ]
    const on = groups.filter(([f]) => this.phone.features.includes(f))
    const off = groups.filter(([f]) => !this.phone.features.includes(f))
    if (on.length) lines.push(`Also works: ${on.map(([, label]) => label).join(', ')}.`)
    if (off.length) lines.push('Off for this computer:', ...off.map(([f]) => `- ${missingFeature(f, computer)}`))
    return lines.join('\n')
  }
}

/**
 * Runs one tools/call for one agent. Phone failures and bad arguments come
 * back as the tool's error, for the agent to read and correct.
 */
export async function callTool(name: string, rawArgs: unknown, agent: { name: string; state: AgentState }, deps: ToolDeps): Promise<ToolResult> {
  const fail = (text: string): ToolResult => ({ content: [{ type: 'text', text }], isError: true })
  const tool = BY_NAME.get(name)
  if (!tool) return fail(`There is no tool "${name}".`)
  const checked = checkArgs(tool.inputSchema, rawArgs)
  if (!checked.ok) return fail(checked.error)
  const phone = deps.phone()
  if (!phone || !phone.connected) return fail(`${NOT_CONNECTED}. Ask the person to open CalmOS on the phone and check it shows as connected on this computer.`)
  if (!phone.features.includes('agent')) return fail(agentsOff(phone.name, deps.computerName()))
  if (tool.needs && !phone.features.includes(tool.needs)) return fail(missingFeature(tool.needs, deps.computerName()))
  const turn = new Turn(phone, agent.state, agent.name, deps)
  try {
    await turn.start()
    const out = await tool.run(turn, checked.args)
    return typeof out === 'string' ? { content: [{ type: 'text', text: out }] } : out
  } catch (error) {
    if (error instanceof ToolFail) return fail(error.message)
    return fail(explainFailure(failureOf(error)))
  }
}

/** Tells the phone this agent is done, when it has a session on the connection that is up now. */
export async function endAgent(agent: { name: string; state: AgentState }, phone: PhonePort | null): Promise<void> {
  const started = agent.state.started
  agent.state.started = undefined
  if (!started || !phone?.connected || started.session !== phone.session) return
  try {
    await phone.request('agent.end', { agent: agent.name }, timeoutFor('agent.end'))
  } catch {}
}
