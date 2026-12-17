// The phone bench: battery and speed on the real phone and Mac in one run,
// compared with 0.1.80 (bench/baseline-0.1.80.json) and, if given, an earlier
// run of this bench. Run it on the Mac, with CalmOS open and the phone linked.
//
//   bun bench/phone-bench.ts [--label v0.0.172] [--minutes 5]
//       [--phases idle,agent,mirror] [--no-ab] [--serial 192.168.1.20:37011]
//       [--compare bench-results/phone-….json] [--stats copied-stats.txt] [--out bench-results]
//   bun bench/phone-bench.ts --compare-only before.json after.json
//
// Phases, each --minutes long (default 5), in this order:
//   idle    the phone linked, screen off, nothing running. Starts before any
//           agent call, so no agent session holds the screen.
//   agent   the MCP script below, round after round, as an agent would drive the
//           phone. Run twice, Show pointer on and off (the bench asks you to flip
//           it in CalmOS Settings > Labs in between), unless --no-ab. Gives the MCP
//           speed numbers and what the pointer costs.
//   mirror  you use the phone from the phone screen window, with Show delay on,
//           then press Copy stats: the bench reads click to picture, round trip,
//           drops, first picture, connect times and the Bar from the clipboard.
//
// The MCP key is pasted when the bench asks, or read from CALMOS_TOKEN; never
// on the command line, where other users of the Mac could see it with ps.
//
// Battery comes from adb over Wi-Fi (wireless debugging), so the phone is off
// the charger and any build can be measured the same way: the whole phone's
// drain from the fuel gauge, CalmOS's own energy from batterystats, and its
// CPU time from ps. Without adb the bench still runs the speed parts.
//
// The MCP script only reads, opens Settings > About phone and Calculator, taps
// 7 and 8 there, takes a screenshot and goes home: nothing is sent or changed.
// Nothing here touches the network settings of the Mac or the phone.
import { spawnSync } from 'node:child_process'
import { homedir } from 'node:os'
import { join } from 'node:path'
import { createInterface } from 'node:readline/promises'
import {
  compareTable,
  drainBetween,
  mcpMetrics,
  parseAppCpu,
  parseAppMah,
  parseBattery,
  parseCopyStats,
  parseUid,
  phaseMetrics,
  uidName,
  type BatteryReading,
  type Metrics,
  type PhaseDrain,
  type RunFile,
} from './phonestats'

const PKG = 'com.vkpdeveloper.ftw'
const MCP_URL = 'http://127.0.0.1:47813/mcp'
const BASELINE = join(import.meta.dir, 'baseline-0.1.80.json')
/** An agent session ends this long after its last call (main/mcp/server.ts AGENT_IDLE_MS), and the phone lets its screen go 45 s after. */
const AGENT_IDLE_MS = 60_000

const args = process.argv.slice(2)
const option = (name: string, fallback = '') => {
  const i = args.indexOf(`--${name}`)
  return i >= 0 && args[i + 1] ? args[i + 1] : fallback
}
const flag = (name: string) => args.includes(`--${name}`)

const readRun = async (path: string): Promise<RunFile> => (await Bun.file(path).json()) as RunFile

if (flag('compare-only')) {
  const i = args.indexOf('--compare-only')
  const [a, b] = [args[i + 1], args[i + 2]]
  if (!a || !b) fail('Give two run files: --compare-only before.json after.json')
  console.log(compareTable(await readRun(a), await readRun(b)))
  process.exit(0)
}

const MINUTES = Number(option('minutes', '5'))
const PHASES = option('phases', 'idle,agent,mirror').split(',').map((p) => p.trim())
const AB = !flag('no-ab')
const LABEL = option('label', 'now')
const OUT = option('out', 'bench-results')
const STATS_FILE = option('stats')
const COMPARE = option('compare')
// The key never goes on the command line, where other users of the Mac could read it with ps.
if (flag('token')) fail('Leave the key off the command line: set CALMOS_TOKEN, or run without it and paste the key when the bench asks.')
let TOKEN = process.env.CALMOS_TOKEN ?? ''
if (!Number.isFinite(MINUTES) || MINUTES <= 0) fail('--minutes must be a number above 0')

function fail(message: string): never {
  console.error(message)
  process.exit(1)
}

// ---- asking the person -----------------------------------------------------------

const ui = createInterface({ input: process.stdin, output: process.stdout })
async function ask(text: string): Promise<string> {
  return (await ui.question(`\n> ${text}\n  Press Enter when done (or type skip): `)).trim().toLowerCase()
}
const sleep = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms))

let stopping = false
const interrupt = () => {
  if (stopping) process.exit(130)
  stopping = true
  console.log('\nStopping after this step; the numbers so far are saved. Ctrl-C again quits at once.')
}
process.on('SIGINT', interrupt)
ui.on('SIGINT', interrupt)

/** Waits [ms], printing what is left each minute; ends early on Ctrl-C. */
async function countdown(ms: number, what: string) {
  const end = Date.now() + ms
  let lastShown = -1
  while (!stopping && Date.now() < end) {
    const left = Math.ceil((end - Date.now()) / 60_000)
    if (left !== lastShown) {
      process.stdout.write(`  ${what}: ${left} min left\n`)
      lastShown = left
    }
    await sleep(Math.min(1000, end - Date.now()))
  }
}

// ---- adb ---------------------------------------------------------------------------

function findAdb(): string | null {
  const candidates = [
    process.env.ADB,
    'adb',
    join(homedir(), 'Library/Android/sdk/platform-tools/adb'),
    '/opt/homebrew/bin/adb',
    '/usr/local/bin/adb',
  ].filter((c): c is string => !!c)
  for (const bin of candidates) {
    const r = spawnSync(bin, ['version'], { encoding: 'utf8' })
    if (r.status === 0) return bin
  }
  return null
}

class Adb {
  constructor(
    private readonly bin: string,
    readonly serial: string,
  ) {}

  shell(command: string, timeoutMs = 30_000): string {
    const r = spawnSync(this.bin, ['-s', this.serial, 'shell', command], { encoding: 'utf8', timeout: timeoutMs, maxBuffer: 64 * 1024 * 1024 })
    if (r.status !== 0) throw new Error(`adb shell ${command.split(' ')[0]}: ${(r.stderr || r.stdout || 'failed').trim()}`)
    return r.stdout
  }

  static pick(bin: string, wanted: string): Adb | null {
    const r = spawnSync(bin, ['devices'], { encoding: 'utf8' })
    const devices = (r.stdout ?? '')
      .split('\n')
      .slice(1)
      .map((line) => line.trim().split(/\s+/))
      .filter((parts) => parts[1] === 'device')
      .map((parts) => parts[0])
    if (wanted) return devices.includes(wanted) ? new Adb(bin, wanted) : null
    // Wireless debugging first: on a cable the phone charges, and drain can't be read.
    const wireless = devices.filter((d) => d.includes(':') || d.includes('._adb-tls-connect'))
    const chosen = wireless[0] ?? devices[0]
    return chosen ? new Adb(bin, chosen) : null
  }
}

let adb: Adb | null = null
let uid: number | null = null

function reading(): BatteryReading | null {
  if (!adb) return null
  try {
    const battery = parseBattery(adb.shell('dumpsys battery'))
    let appMah: number | null = null
    if (uid !== null) {
      // Only the lines needed: the whole dump runs to megabytes.
      appMah = parseAppMah(adb.shell(`dumpsys batterystats | grep -E '(UID|Uid) ${uidName(uid)}:' || true`, 60_000), uid)
    }
    const cpu = parseAppCpu(adb.shell('ps -A -o TIME+,NAME'), PKG)
    return { at: Date.now(), battery, appMah, appCpu: cpu?.seconds ?? null }
  } catch (error) {
    console.log(`  Couldn't read the battery: ${(error as Error).message}`)
    return null
  }
}

// ---- MCP ---------------------------------------------------------------------------

let rpcId = 0
interface CallResult {
  tool: string
  ms: number
  ok: boolean
  text: string
  first?: boolean
}

async function rpc(method: string, params: unknown, timeoutMs = 90_000): Promise<{ result?: Record<string, unknown>; error?: { message: string } }> {
  const res = await fetch(MCP_URL, {
    method: 'POST',
    headers: { 'content-type': 'application/json', accept: 'application/json, text/event-stream', authorization: `Bearer ${TOKEN}` },
    body: JSON.stringify({ jsonrpc: '2.0', id: ++rpcId, method, params }),
    signal: AbortSignal.timeout(timeoutMs),
  })
  if (res.status === 401 || res.status === 403) fail('The MCP server turned the token away. Make a key in CalmOS Settings > AI agents and paste it when the bench asks (or set CALMOS_TOKEN).')
  return (await res.json()) as { result?: Record<string, unknown>; error?: { message: string } }
}

const calls: CallResult[] = []
let sessionUntil = 0

async function callTool(tool: string, toolArgs: Record<string, unknown>): Promise<CallResult> {
  const first = Date.now() > sessionUntil
  const start = performance.now()
  let ok = false
  let text = ''
  try {
    const reply = await rpc('tools/call', { name: tool, arguments: toolArgs })
    const content = (reply.result?.content ?? []) as { type: string; text?: string }[]
    text = reply.error?.message ?? content.filter((c) => c.type === 'text').map((c) => c.text ?? '').join('\n')
    ok = !reply.error && reply.result?.isError !== true
  } catch (error) {
    text = (error as Error).message
  }
  const result: CallResult = { tool, ms: performance.now() - start, ok, text, ...(first ? { first: true } : {}) }
  sessionUntil = Date.now() + AGENT_IDLE_MS - 5_000
  calls.push(result)
  return result
}

/** One round of what an agent does: read, open by intent, scroll, find, open an app, a batch of taps, a screenshot. */
const ROUND: { tool: string; args: Record<string, unknown> }[] = [
  { tool: 'navigate', args: { action: 'home' } },
  { tool: 'read_screen', args: {} },
  { tool: 'read_screen', args: { text_only: true } },
  { tool: 'open_settings', args: { page: 'about' } },
  { tool: 'scroll', args: { direction: 'down' } },
  { tool: 'find', args: { text: 'Android' } },
  { tool: 'navigate', args: { action: 'back' } },
  { tool: 'open_app', args: { app: 'calculator', fresh: true } },
  { tool: 'do_steps', args: { steps: [{ tool: 'tap', text: '7' }, { tool: 'tap', text: '8' }, { tool: 'read_screen', text_only: true }] } },
  { tool: 'screenshot', args: { max_size: 1024 } },
  { tool: 'navigate', args: { action: 'home' } },
  { tool: 'phone_status', args: {} },
]

/** Whether Show pointer is on, from test_pointer's park motion (it only moves the pointer to its corner); null if the phone can't say. */
async function pointerOn(): Promise<boolean | null> {
  const r = await callTool('test_pointer', { motions: ['park'] })
  if (/Show pointer is off/i.test(r.text)) return false
  if (/Played on the phone|Didn't play/i.test(r.text)) return true
  return null
}

// ---- the run -----------------------------------------------------------------------

const metrics: Metrics = {}
const notes: string[] = []
const drains: Record<string, PhaseDrain> = {}
let route: string | null = null
let phoneBuild = ''
let macBuild = ''

/** Runs [body] as one phase, with a battery reading before and after it. */
async function phase(phase: string, body: () => Promise<{ calls?: number[]; rounds?: number[] } | void>) {
  if (stopping) return
  console.log(`\n== ${phase}`)
  const before = reading()
  const speed = (await body()) ?? {}
  const after = reading()
  const drain = before && after ? drainBetween(before, after) : null
  if (drain) {
    drains[phase] = drain
    for (const note of drain.notes) notes.push(`${phase}: ${note}`)
    const f = (v: number | null, unit: string) => (v === null ? '—' : `${v.toFixed(v >= 10 ? 0 : 2)} ${unit}`)
    console.log(`  phone ${f(drain.phoneMa, 'mA')}, CalmOS ${f(drain.appMah, 'mAh/h')}, CalmOS CPU ${f(drain.appCpu, 's/min')} over ${drain.minutes.toFixed(1)} min`)
  }
  Object.assign(metrics, phaseMetrics(phase, drain, speed))
}

async function main() {
  if (!TOKEN) {
    TOKEN = (
      await ui.question(
        '\n> The bench drives the phone through the CalmOS MCP server. In CalmOS on the Mac open Settings > AI agents, add a key named "Bench", copy it, and paste it here: ',
      )
    ).trim()
    if (!TOKEN) fail('No key, so nothing to run.')
  }
  const init = await rpc('initialize', { protocolVersion: '2025-06-18', capabilities: {}, clientInfo: { name: 'phone-bench', version: '1' } }).catch(() =>
    fail(`No MCP server at ${MCP_URL}. Open CalmOS on this Mac, and turn on AI agents in its Settings.`),
  )
  macBuild = String((init.result?.serverInfo as { version?: string } | undefined)?.version ?? '')

  const bin = findAdb()
  adb = bin ? Adb.pick(bin, option('serial')) : null
  if (adb) {
    try {
      uid = parseUid(adb.shell(`pm list packages -U ${PKG}`), PKG)
      phoneBuild = /versionName=(\S+)/.exec(adb.shell(`dumpsys package ${PKG} | grep versionName`))?.[1] ?? ''
    } catch (error) {
      console.log(`adb answered but couldn't read CalmOS: ${(error as Error).message}`)
    }
    const state = reading()
    console.log(`Battery over adb (${adb.serial}): ${state ? `${state.battery.level ?? '?'}%, ${state.battery.chargeUah === null ? 'no fuel gauge' : 'fuel gauge read'}` : 'not readable'}`)
    if (state?.battery.plugged) notes.push('The phone was on power at the start: battery numbers are not real. Unplug it and use wireless debugging.')
    if (state?.battery.plugged) console.log('  The phone is on power: unplug it, or the battery numbers mean nothing.')
  } else {
    console.log(
      'No phone on adb, so no battery numbers this run (speed still runs). For battery: on the phone, Settings > Developer options > Wireless debugging > Pair device with pairing code, then on the Mac `adb pair IP:PORT CODE` and `adb connect IP:PORT`, and run this again.',
    )
    notes.push('No adb: battery not measured.')
  }
  console.log(`Mac ${macBuild || '?'}, phone ${phoneBuild || '?'}; ${MINUTES} min a phase: ${PHASES.join(', ')}${PHASES.includes('agent') && AB ? ' (agent twice, pointer on and off)' : ''}.`)

  if (PHASES.includes('idle')) {
    await phase('idle', async () => {
      if (adb) {
        try {
          adb.shell('input keyevent KEYCODE_SLEEP')
        } catch {}
      }
      console.log('  Leave the phone alone with its screen off.')
      await countdown(MINUTES * 60_000, 'idle')
    })
  }

  if (PHASES.includes('agent') && !stopping) {
    const answer = await ask('Agent part: unlock the phone and leave it on its home screen. The bench drives it for a few minutes.')
    if (answer !== 'skip') {
      const states: (boolean | null)[] = []
      const allRounds: number[] = []
      const runs = AB ? 2 : 1
      for (let k = 0; k < runs && !stopping; k++) {
        if (k === 1) {
          const now = states[0]
          const flip = now === null ? 'the other way' : now ? 'off' : 'on'
          if ((await ask(`Turn Show pointer ${flip} in CalmOS Settings > Labs on the phone, then go back to its home screen.`)) === 'skip') break
        }
        const on = await pointerOn()
        states.push(on)
        if (k === 1 && on !== null && on === states[0]) notes.push('Show pointer was the same in both agent phases, so they do not compare the pointer.')
        const name = on === null ? `agent-${k + 1}` : `agent-pointer-${on ? 'on' : 'off'}`
        await phase(name, async () => {
          const end = Date.now() + MINUTES * 60_000
          const rounds: number[] = []
          const from = calls.length
          let failed = 0
          let skipped = 0
          while (!stopping && Date.now() < end) {
            const start = performance.now()
            let whole = true
            for (const step of ROUND) {
              const r = await callTool(step.tool, step.args)
              if (!r.ok) {
                failed++
                whole = false
                if (failed <= 5) console.log(`  ${step.tool} failed: ${r.text.split('\n')[0].slice(0, 160)}`)
              }
              if (stopping) {
                whole = false
                break
              }
            }
            const ms = performance.now() - start
            // A round with a failed call, or cut short, would read as fast: only whole rounds count.
            if (whole) rounds.push(ms)
            else skipped++
            process.stdout.write(`  round ${rounds.length + skipped}: ${(ms / 1000).toFixed(1)} s${whole ? '' : ', not counted'}\n`)
          }
          if (failed) notes.push(`${name}: ${failed} calls failed and ${skipped} rounds were not counted; failed calls are left out of the speed numbers`)
          allRounds.push(...rounds)
          return { calls: calls.slice(from).filter((c) => !c.first && c.ok).map((c) => c.ms), rounds }
        })
      }
      Object.assign(metrics, mcpMetrics(calls, allRounds))
    }
  }

  // --stats only says where Copy stats come from: the mirror phase and its battery reading still run.
  let copied = STATS_FILE ? await Bun.file(STATS_FILE).text() : ''
  if (PHASES.includes('mirror') && !stopping) {
    const answer = await ask(
      'Mirror part: on the Mac open the phone screen window and turn on Show delay in its menu. Wait for the picture, then press Enter. ' +
        `For the next ${MINUTES} min use the phone from the window: tap, scroll, open apps, type; leave it still for 10 s now and then.`,
    )
    if (answer !== 'skip') {
      await phase('mirror', async () => countdown(MINUTES * 60_000, 'mirror'))
      if (!copied && (await ask('Click the delay readout on the window and press Copy stats.')) !== 'skip') copied = readClipboard()
    }
  }
  if (copied) {
    const stats = parseCopyStats(copied)
    route = stats.route
    Object.assign(metrics, stats.metrics)
    if (!Object.keys(stats.metrics).length) notes.push('Copy stats had no numbers the bench knows (was Show delay on?).')
  } else if (PHASES.includes('mirror')) notes.push('No Copy stats: mirror, link and Bar numbers not measured.')

  await finish()
}

function readClipboard(): string {
  for (const [bin, a] of [['pbpaste', []], ['wl-paste', []], ['xclip', ['-o', '-selection', 'clipboard']]] as const) {
    const r = spawnSync(bin, [...a], { encoding: 'utf8' })
    if (r.status === 0 && r.stdout.includes('Phone screen stats')) return r.stdout
  }
  console.log('  The clipboard holds no Copy stats. Save them to a file and pass --stats file.txt next time.')
  return ''
}

async function finish() {
  ui.close()
  const run: RunFile = {
    label: LABEL,
    at: new Date().toISOString(),
    build: [macBuild && `Mac ${macBuild}`, phoneBuild && `phone ${phoneBuild}`].filter(Boolean).join(', '),
    route,
    metrics,
    notes,
  }
  const file = join(OUT, `phone-${LABEL.replace(/[^A-Za-z0-9._-]/g, '_')}-${run.at!.replace(/[:.]/g, '-')}.json`)
  await Bun.write(file, JSON.stringify({ ...run, drains, calls: calls.map(({ text: _text, ...c }) => c) }, null, 2))
  console.log(`\nSaved ${file}`)
  if (await Bun.file(BASELINE).exists()) {
    const base = await readRun(BASELINE)
    console.log(`\n### Against ${base.label} (${base.source})\n`)
    console.log(compareTable(base, run))
    for (const note of base.notes ?? []) console.log(`- ${note}`)
  }
  if (COMPARE) {
    const earlier = await readRun(COMPARE)
    console.log(`\n### Against ${earlier.label} (${earlier.at ?? COMPARE})\n`)
    console.log(compareTable(earlier, run))
  }
  if (notes.length) console.log(`\nNotes:\n${notes.map((n) => `- ${n}`).join('\n')}`)
  console.log('\nPaste the tables above, or the saved file, into the chat.')
}

await main()
