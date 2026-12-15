// JSON-RPC 2.0 for MCP: initialize, ping, tools/list, tools/call, notifications and batches. Pure: the caller does HTTP.
import type { ToolInfo, ToolResult } from './tools'

export const PROTOCOL_VERSIONS = ['2025-11-25', '2025-06-18', '2025-03-26', '2024-11-05'] as const
export const DEFAULT_PROTOCOL = '2025-06-18'

export const PARSE_ERROR = -32700
export const INVALID_REQUEST = -32600
export const METHOD_NOT_FOUND = -32601
export const INVALID_PARAMS = -32602
export const INTERNAL_ERROR = -32603

/** What the server says about itself at initialize: how to work the phone, for the agent to read first. */
export const INSTRUCTIONS = `CalmOS lets you use the person's Android phone: its screen and apps, plus notifications, texts, calls, contacts, files, photos, music, volume, Do not disturb, the clipboard and links.

Use these tools whenever the person talks about their phone or an Android device, or asks you to test, check, try or do something on a phone, even if they don't say CalmOS. Don't look for adb or an emulator first.

Which phone: with one phone connected, every tool uses it. With several, a tool answers with the list; ask the person which one, then pass its name as device once, and later calls keep using it. list_phones shows them all.

Testing an app you build: build the APK, call install_app with its absolute path, and ask the person to tap Install on the phone. Call wait_for with until "person" until it's installed, then open_app it and drive it with the screen tools below.

Fastest first. A direct tool does in one call what takes many taps, so reach for one before working the screen:
- open_app: by name, package or kind ("notes", "browser", "calculator").
- set_timer and set_alarm: use them, not the Clock app's number wheels. If they say the phone needs an update, the Clock screen is fine.
- web_search: the fastest way to look something up. search_in_app: YouTube, Play Store, Maps or any app. directions: distance and time in Maps.
- open_link (new_tab for a new browser tab), create_note, open_settings (about, wifi, battery…).
- set_value: sets a number wheel, picker, slider or field to a value in one call.
- set_clipboard: to copy text you can read, pass it; no long-press Copy.
- phone_status: Android version, model and battery; don't open Settings for them.

Working the screen, step by step:
1. Call read_screen first. It lists what is on screen, one element per line, like [12] ImageButton desc="Send" click. The number in brackets is how you point at it, and the words at the end say what it does (click, edit, scroll, on or off…). A tappable row shows its words on one line, like [7] "Mom" · "See you at 3" click: tap 7 for that row. value=14 (0..59) and picker mark a wheel, picker or slider: set_value it. Lists show box=left,top,right,bottom in screen pixels, for swipes. Indentation shows what sits inside what.
2. Act on elements by number: tap {element: 12}, type_text {element: 5, text: "…"}, scroll {direction: "down"}. Every action, direct tools included, waits for the screen to settle and usually returns the new screen, so go on from that answer: skip read_screen when the action's answer already includes the updated screen. When only a few elements changed, the answer lists just those (~ changed, - gone) and every other element keeps its number and line. Numbers hold for the latest screen you got.
3. Prefer element numbers. Use text to find a target when you know its words but have no number. Use x and y only for things the list doesn't show.
4. screenshot is slow and costly. Use it only when the list is thin or doesn't match what should be there (games, maps, canvases, pictures, video), never to read text, numbers or pickers. Tap what you see with coords "screenshot" and the picture's own pixels.
5. do_steps runs several steps in one call, in order, each settled before the next, and returns a line per step and the final screen. Batch whatever you can predict, like opening a chat, tapping its box, typing and sending: {steps: [{tool: "open_app", app: "WhatsApp"}, {tool: "tap", text: "Mom"}, {tool: "tap", text: "Message"}, {tool: "type_text", text: "On my way"}, {tool: "tap", text: "Send"}]}. Steps can be screen actions, swipe, set_value and the direct tools. Element numbers in steps are from the screen you last got; for what an earlier step brings up, use text. It stops at the first step that fails or is the person's, with the same rules as single calls. When you can't predict the next screen, go one step at a time.
6. navigate presses back, home, recents, notifications or quick settings. wait gives a page time to load; pass until_text to return as soon as something shows. find lists only the elements that hold some words.
7. tap with long: true presses and holds. type_text with empty text clears a field. To reach content further down, scroll and read the answer. When a scroll changes nothing, you are at the end.
8. Typing: type_text fills the element you give, or the focused field, and submit presses the keyboard's action key. Check the returned screen to see it worked.

Auto mode: what the person asked you for just happens, so go ahead and do it, sending messages and posting included. A few steps stay the person's:
- Installing or removing apps, paying or buying, typing card numbers, PINs, CVVs or passwords, and security, lock screen, accessibility, account and permission settings. The phone doesn't do these. You get "This step is for the person to do on the phone" and the person gets a notification. Tell them what's left, then call wait_for with until "person" and keep calling it while it says "Still waiting"; once it ends, read the screen and go on with the task. Never look for another way round.
- Anything else only the person can do, such as typing a code sent to them by text or email, signing in or a CAPTCHA: call hand_off with a short instruction, then wait_for with until "person". If it says they cancelled, ask them how to go on.
- Sending more than 20 messages in a minute waits for the person's OK on the phone. If they don't allow it, stop.
- Payment and banking apps are off-limits: reading, screenshots and actions there are refused. Apps behind App lock are too.
- Password fields are never shown.
- If the phone's screen is off or it is locked, call unlock_phone. If it stays locked, ask the person to unlock it.
- The person can stop you at any time from the notification on the phone.

For notifications, texts, calls, contacts, files, photos, music, volume, Do not disturb, the clipboard and links, the dedicated tools are faster and surer than doing the same on screen, so use them when they fit. phone_status says what works now and how to turn on the rest.`

export interface RpcHandlers {
  version: string
  listTools(): ToolInfo[]
  hasTool(name: string): boolean
  callTool(name: string, args: unknown): Promise<ToolResult>
}

type Id = string | number | null
type Response = { jsonrpc: '2.0'; id: Id; result: unknown } | { jsonrpc: '2.0'; id: Id; error: { code: number; message: string } }

/** What to answer over HTTP: a JSON body, or 202 Accepted with none (notifications only). */
export type RpcReply = { status: 200 | 400; body: unknown } | { status: 202 }

const error = (id: Id, code: number, message: string): Response => ({ jsonrpc: '2.0', id, error: { code, message } })
const isObject = (value: unknown): value is Record<string, unknown> => typeof value === 'object' && value !== null && !Array.isArray(value)

/** The answer to one message, or null when it gets none (a notification, or a response from the client). */
export async function handleMessage(message: unknown, h: RpcHandlers): Promise<Response | null> {
  if (!isObject(message)) return error(null, INVALID_REQUEST, 'Invalid request')
  const hasId = Object.hasOwn(message, 'id')
  const id = message.id
  const validId = typeof id === 'string' || (typeof id === 'number' && Number.isFinite(id))
  if (typeof message.method !== 'string') {
    // A response to something the server asked: it never asks, so there is nothing to do.
    if (hasId && (Object.hasOwn(message, 'result') || Object.hasOwn(message, 'error'))) return null
    return error(validId ? (id as Id) : null, INVALID_REQUEST, 'Invalid request')
  }
  if (message.jsonrpc !== '2.0') return hasId ? error(validId ? (id as Id) : null, INVALID_REQUEST, 'jsonrpc must be "2.0"') : null
  if (!hasId) return null
  if (!validId) return error(null, INVALID_REQUEST, 'id must be a string or a number')
  const reqId = id as string | number
  const params = message.params
  if (params !== undefined && !isObject(params)) return error(reqId, INVALID_PARAMS, 'params must be an object')
  const p = (params ?? {}) as Record<string, unknown>
  try {
    switch (message.method) {
      case 'initialize': {
        const asked = typeof p.protocolVersion === 'string' ? p.protocolVersion : ''
        const protocolVersion = (PROTOCOL_VERSIONS as readonly string[]).includes(asked) ? asked : DEFAULT_PROTOCOL
        return {
          jsonrpc: '2.0',
          id: reqId,
          result: {
            protocolVersion,
            capabilities: { tools: { listChanged: false } },
            serverInfo: { name: 'calmos', title: 'CalmOS', version: h.version },
            instructions: INSTRUCTIONS,
          },
        }
      }
      case 'ping':
        return { jsonrpc: '2.0', id: reqId, result: {} }
      case 'tools/list':
        return { jsonrpc: '2.0', id: reqId, result: { tools: h.listTools() } }
      case 'tools/call': {
        if (typeof p.name !== 'string') return error(reqId, INVALID_PARAMS, 'params.name must be the tool name')
        if (!h.hasTool(p.name)) return error(reqId, INVALID_PARAMS, `Unknown tool: ${p.name}`)
        return { jsonrpc: '2.0', id: reqId, result: await h.callTool(p.name, p.arguments) }
      }
      default:
        return error(reqId, METHOD_NOT_FOUND, `Method not found: ${message.method}`)
    }
  } catch {
    return error(reqId, INTERNAL_ERROR, 'Internal error')
  }
}

/** A POST body: one message or a batch, answered in order. */
export async function handleBody(text: string, h: RpcHandlers): Promise<RpcReply> {
  let parsed: unknown
  try {
    parsed = JSON.parse(text)
  } catch {
    return { status: 400, body: error(null, PARSE_ERROR, 'Parse error') }
  }
  if (Array.isArray(parsed)) {
    if (!parsed.length) return { status: 400, body: error(null, INVALID_REQUEST, 'Empty batch') }
    const out: Response[] = []
    // One after another: actions in a batch act on the screen in the order sent.
    for (const message of parsed) {
      const reply = await handleMessage(message, h)
      if (reply) out.push(reply)
    }
    return out.length ? { status: 200, body: out } : { status: 202 }
  }
  const reply = await handleMessage(parsed, h)
  return reply ? { status: 200, body: reply } : { status: 202 }
}
