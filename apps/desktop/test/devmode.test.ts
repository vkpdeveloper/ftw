import { describe, expect, test } from 'bun:test'
import { existsSync, mkdtempSync, readFileSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { checkCommand, shellLine } from '../src/main/mcp/devpolicy'
import { DevRuns, renderReport, stamp } from '../src/main/mcp/devrun'
import { displayLine, installLine, parseEvents, parseStatus, quote, testDisplayUsable, uninstalled, type CableRun } from '../src/main/mcp/devtools'
import { callTool, devToolNames, hasTool, toolList, toolNeeds, type AgentState, type ToolDeps, type ToolResult } from '../src/main/mcp/tools'
import { FakePhone, PhoneErr } from './mcpfake'

const textOf = (result: ToolResult) => result.content.map((c) => (c.type === 'text' ? c.text : `<image ${c.mimeType}>`)).join('\n')

function setup(extra: Partial<ToolDeps> = {}, id?: string) {
  const phone = new FakePhone()
  phone.features = [...phone.features, 'dev']
  phone.pkg = 'com.example.todo'
  const root = mkdtempSync(join(tmpdir(), 'calmos-runs-'))
  const state: AgentState = {}
  let now = Date.UTC(2026, 11, 16, 21, 30)
  const runs = new DevRuns(() => root)
  const deps: ToolDeps = { phone: () => phone, computerName: () => 'Studio Mac', now: () => now, sleep: async (ms) => void (now += ms), runs, ...extra }
  const agent = { id, name: 'Claude Code', state }
  const call = (name: string, args: unknown = {}) => callTool(name, args, agent, deps)
  phone.handlers['dev.status'] = () => ({ on: true, apps: ['com.example.todo'], shell: { state: 'off' }, silent: true, sdk: 36 })
  phone.handlers['dev.watch'] = (p) => (p.on ? {} : { events: [{ at: now, kind: 'crash', pkg: 'com.example.todo', text: 'Todo keeps stopping' }] })
  return { phone, root, runs, deps, call, tick: (ms: number) => void (now += ms) }
}

const apkDir = mkdtempSync(join(tmpdir(), 'calmos-devapk-'))
const apk = join(apkDir, 'todo-debug.apk')
writeFileSync(apk, Buffer.alloc(4096, 7))

describe('Dev Mode tools', () => {
  test('are listed only while a phone offers Dev Mode, and always callable by name', () => {
    const names = devToolNames()
    expect(names).toEqual(['dev_status', 'dev_install', 'dev_start', 'dev_check', 'dev_finish', 'dev_logs', 'dev_shell', 'dev_reset'])
    expect(toolList().some((t) => names.includes(t.name))).toBe(false)
    expect(toolList(true).filter((t) => names.includes(t.name)).length).toBe(names.length)
    for (const name of names) expect(hasTool(name)).toBe(true)
    expect(toolNeeds()).toContain('dev')
    // Their own weight, apart from the list every agent carries.
    expect(JSON.stringify({ tools: toolList(true) }).length - JSON.stringify({ tools: toolList() }).length).toBeLessThan(6_000)
  })

  test('a phone without Dev Mode gets the switch to turn on', async () => {
    const { phone, call } = setup()
    phone.features = phone.features.filter((f) => f !== 'dev')
    expect(textOf(await call('dev_status'))).toContain('Dev Mode is off for this computer. On the phone, turn on Settings > Computers > Studio Mac > AI agents and Settings > Labs > Dev Mode.')
  })

  test('installs over the link and waits for the phone to say it went in', async () => {
    const { phone, call } = setup()
    let asks = 0
    phone.handlers['dev.result'] = (p) => (++asks < 2 ? { state: 'installing' } : { state: 'installed', how: 'confirmed', pkg: 'com.example.todo', versionName: '1.2', versionCode: 12, token: p.token })
    const result = await call('dev_install', { path: apk })
    expect(result.isError).toBeUndefined()
    expect(phone.files[0]?.t).toBe('dev.install')
    expect(phone.files[0]?.fields).toMatchObject({ name: 'todo-debug.apk', size: 4096, agent: 'Claude Code', grant: false })
    expect(phone.last('dev.result')?.params.token).toBe(phone.files[0]?.fields.token)
    expect(textOf(result)).toBe("Installed com.example.todo 1.2 (12) on Pixel 9 with CalmOS pressing Android's Install button. Next: dev_start with package \"com.example.todo\" to test it.")
  })

  test('an install the person must answer, or one Android refused, is an error with the reason', async () => {
    const { phone, call } = setup()
    phone.handlers['dev.result'] = () => ({ state: 'person', pkg: 'com.example.todo', message: 'Play Protect asked whether to scan the app' })
    expect(textOf(await call('dev_install', { path: apk }))).toContain('needs the person for this install: Play Protect asked whether to scan the app')
    phone.handlers['dev.result'] = () => ({ state: 'failed', pkg: 'com.example.todo', message: 'INSTALL_FAILED_UPDATE_INCOMPATIBLE' })
    const failed = await call('dev_install', { path: apk })
    expect(failed.isError).toBe(true)
    expect(textOf(failed)).toBe("Pixel 9 couldn't install com.example.todo: INSTALL_FAILED_UPDATE_INCOMPATIBLE.")
  })

  test('installs over the USB cable with adb when the phone is on it, CalmOS as installer', async () => {
    const ran: string[][] = []
    const adb: CableRun = async (_bin, args) => (ran.push(args), { ok: true, stdout: 'Performing Streamed Install\nSuccess\n', stderr: '' })
    const { phone, call } = setup({ adb })
    phone.cable = () => ({ bin: '/opt/adb', serial: 'ABC123' })
    phone.handlers['dev.adopt'] = () => ({ pkg: 'com.example.todo', versionName: '1.3', versionCode: 13 })
    const result = await call('dev_install', { path: apk, grant_permissions: true })
    expect(ran[0]).toEqual(['-s', 'ABC123', 'install', '-r', '-t', '-g', '-i', 'com.vkpdeveloper.ftw', apk])
    expect(phone.files).toEqual([])
    expect(textOf(result)).toStartWith('Installed com.example.todo 1.3 (13) on Pixel 9 over the USB cable.')
  })

  test('a run records each call, its screenshots, checks and the crashes the phone saw', async () => {
    const { phone, call, tick } = setup()
    phone.acts = ['fresh']
    const start = await call('dev_start', { package: 'com.example.todo', goal: 'Add a task' })
    expect(textOf(start)).toContain('started for com.example.todo')
    expect(phone.last('dev.watch')?.params).toMatchObject({ pkg: 'com.example.todo', on: true, agent: 'Claude Code', run: expect.any(String) })
    expect(phone.last('agent.open')?.params).toMatchObject({ pkg: 'com.example.todo', fresh: true })
    tick(2_000)
    phone.handlers['agent.screenshot'] = () => ({ data: Buffer.from('jpeg').toString('base64'), w: 540, h: 1200 })
    await call('screenshot')
    await call('dev_check', { what: 'Task shows in the list', passed: true })
    await call('dev_check', { what: 'Counter says 1', passed: false, details: 'It says 0' })
    const done = await call('dev_finish', { verdict: 'fail', summary: 'The counter does not update.' })
    const text = textOf(done)
    expect(text).toStartWith('Run ')
    expect(text).toContain('FAIL. 2 steps')
    expect(text).toContain('checks 1 passed, 1 failed; 1 crashes or freezes')
    expect(text).toContain('- Crash: Todo keeps stopping')
    expect(text).toContain("No USB cable or debugging lane, so the report has no logcat.")
    const md = text.match(/Report: (.+)/)![1]!
    const json = JSON.parse(readFileSync(text.match(/Data: (.+)/)![1]!, 'utf8'))
    expect(json.steps.map((s: { tool: string }) => s.tool)).toEqual(['open_app', 'screenshot'])
    expect(json.steps[1].shots).toEqual(['shots/0001-screenshot.jpg'])
    expect(existsSync(join(md, '..', 'shots/0001-screenshot.jpg'))).toBe(true)
    expect(json.checks).toEqual({ passed: 1, failed: 1 })
    expect(readFileSync(md, 'utf8')).toContain('# com.example.todo: FAIL')
    // The run is over: later calls aren't recorded and a check needs a new run.
    expect(textOf(await call('dev_check', { what: 'x', passed: true }))).toBe('No run under way. Call dev_start first.')
    // A phone that can't draw gets no stamp for its checks.
    expect(phone.types()).not.toContain('agent.draw')
  })

  test('a phone that draws only the first marks gets no stamp', async () => {
    const { phone, call } = setup()
    phone.acts = ['fresh', 'draw']
    await call('dev_start', { package: 'com.example.todo', goal: 'Add a task' })
    expect(textOf(await call('dev_check', { what: 'Task shows', passed: true }))).toStartWith('Recorded PASS')
    expect(phone.types()).not.toContain('agent.draw')
  })

  test("a check stamps a tick or cross on the phone's own screen, and counts when the stamp can't show", async () => {
    const { phone, call } = setup()
    phone.acts = ['fresh', 'draw', 'draw2']
    await call('dev_start', { package: 'com.example.todo', goal: 'Add a task' })
    expect(textOf(await call('dev_check', { what: 'Task shows', passed: true }))).toBe('Recorded PASS: Task shows. 1 passed, 0 failed so far.')
    expect(phone.last('agent.draw')?.params).toEqual({ agent: 'Claude Code', marks: [{ kind: 'tick', id: 'dev-check' }] })
    await call('dev_check', { what: 'Counter says 1', passed: false })
    expect(phone.last('agent.draw')?.params.marks).toEqual([{ kind: 'cross', id: 'dev-check' }])
    phone.handlers['agent.draw'] = () => {
      throw new PhoneErr('failed', 'Show pointer is off on the phone')
    }
    expect(textOf(await call('dev_check', { what: 'Saved', passed: true }))).toBe('Recorded PASS: Saved. 2 passed, 1 failed so far.')
  })

  test('a check on the test display gets no stamp: drawing shows only on the phone\'s own screen', async () => {
    const { phone, call } = setup()
    phone.acts = ['draw', 'draw2']
    phone.handlers['dev.status'] = () => ({ on: true, apps: ['com.example.todo'], shell: { state: 'connected' }, display: { state: 'ready' } })
    phone.handlers['dev.display'] = (p) => (p.op === 'open' ? { id: 4, w: 1080, h: 2400, launched: true, tree: true, shown: true, component: 'com.example.todo/.Main' } : {})
    await call('dev_start', { package: 'com.example.todo', goal: 'Add a task' })
    await call('screenshot')
    expect(textOf(await call('dev_check', { what: 'Task shows', passed: true }))).toStartWith('Recorded PASS')
    expect(phone.types()).not.toContain('agent.draw')
  })

  test('logs and shell need the cable or the debugging lane, and keep to the allowed commands', async () => {
    const { phone, call } = setup()
    expect(textOf(await call('dev_logs', { crash_only: true }))).toContain('need a USB cable from this computer with USB debugging on')
    phone.handlers['dev.status'] = () => ({ apps: ['com.example.todo'], shell: { state: 'connected' } })
    phone.handlers['dev.shell'] = (p) => ({ out: `ran ${(p.argv as string[]).join(' ')}`, code: 0 })
    expect(textOf(await call('dev_logs', { crash_only: true, lines: 50 }))).toBe('ran logcat -d -b crash -v threadtime -t 50')
    expect(textOf(await call('dev_shell', { command: ['dumpsys', 'meminfo', 'com.example.todo'] }))).toBe('ran dumpsys meminfo com.example.todo')
    // Over the cable the computer checks the command itself.
    const ran: string[][] = []
    const cable = setup({ adb: async (_b, args) => (ran.push(args), { ok: true, stdout: 'Success', stderr: '' }) })
    cable.phone.cable = () => ({ bin: 'adb', serial: 'S1' })
    expect(textOf(await cable.call('dev_shell', { command: ['pm', 'clear', 'com.android.chrome'] }))).toContain("com.android.chrome isn't one of Dev Mode's test apps")
    expect(textOf(await cable.call('dev_reset', { package: 'com.example.todo' }))).toBe("Cleared com.example.todo's data: it starts as if just installed.")
    expect(ran.at(-1)).toEqual(['-s', 'S1', 'shell', "'pm'", "'clear'", "'com.example.todo'"])
  })
})

describe('Dev Mode shell policy', () => {
  const tests = new Set(['com.example.todo'])
  const ok = (argv: string[]) => checkCommand(argv, tests).ok

  test('allows test-app commands and reads', () => {
    expect(ok(['pm', 'clear', 'com.example.todo'])).toBe(true)
    expect(ok(['cmd', 'package', 'grant', 'com.example.todo', 'android.permission.CAMERA'])).toBe(true)
    expect(ok(['am', 'start', '-n', 'com.example.todo/.MainActivity'])).toBe(true)
    expect(ok(['am', 'broadcast', '-a', 'x.Y', '-p', 'com.example.todo'])).toBe(true)
    expect(ok(['am', 'force-stop', 'com.example.todo'])).toBe(true)
    expect(ok(['pm', 'list', 'packages'])).toBe(true)
    expect(ok(['settings', 'put', 'global', 'animator_duration_scale', '0'])).toBe(true)
    expect(ok(['settings', 'get', 'secure', 'android_id'])).toBe(true)
    expect(ok(['logcat', '-d', '-b', 'crash', '-t', '100'])).toBe(true)
    expect(ok(['am', 'stack', 'list'])).toBe(true)
    expect(ok(['input', 'tap', '10', '20'])).toBe(false)
    expect(ok(['am', 'stack', 'remove', '12'])).toBe(false)
    expect(ok(['dumpsys', 'battery', 'set', 'level', '5'])).toBe(false)
    expect(ok(['dumpsys', 'batterystats', '--reset'])).toBe(false)
    expect(ok(['monkey', '-p', 'com.example.todo', '-f', '/sdcard/s.txt', '1'])).toBe(false)
    expect(ok(['monkey', '-p', 'com.example.todo', '--port', '1080'])).toBe(false)
    expect(ok(['run-as', 'com.example.todo', 'ls', 'files'])).toBe(true)
    expect(ok(['monkey', '-p', 'com.example.todo', '-v', '500'])).toBe(true)
    expect(ok(['cmd', 'uimode', 'night', 'yes'])).toBe(true)
  })

  test('refuses other apps, settings, streams and anything else', () => {
    expect(ok(['pm', 'clear', 'com.whatsapp'])).toBe(false)
    expect(ok(['pm', 'uninstall', 'com.vkpdeveloper.ftw'])).toBe(false)
    expect(ok(['am', 'start', '-a', 'android.intent.action.VIEW', '-d', 'https://example.com'])).toBe(false)
    expect(ok(['settings', 'put', 'secure', 'enabled_accessibility_services', 'x'])).toBe(false)
    expect(ok(['logcat'])).toBe(false)
    expect(ok(['dumpsys', 'notification'])).toBe(false)
    expect(ok(['rm', '-rf', '/sdcard'])).toBe(false)
    expect(ok(['sh', '-c', 'reboot'])).toBe(false)
    expect(ok(['run-as', 'com.example.todo', 'sh'])).toBe(false)
    expect(ok([])).toBe(false)
  })

  test("a second app can't ride along on a test app's command", () => {
    expect(ok(['am', 'start', '-n', 'com.example.todo/.Main', '-n', 'com.android.settings/.Settings'])).toBe(false)
    expect(ok(['am', 'start', '-n', 'com.example.todo/.Main', '-p', 'com.whatsapp'])).toBe(false)
    expect(ok(['am', 'start', '-n', 'com.example.todo/.Main', 'intent:#Intent;component=com.android.settings/.Settings;end'])).toBe(false)
    expect(ok(['am', 'start', '-n', 'com.example.todo/.Main', '--selector', '-n', 'com.whatsapp/.Main'])).toBe(false)
    expect(ok(['pm', 'suspend', 'com.example.todo', 'com.whatsapp'])).toBe(false)
    expect(ok(['pm', 'grant', 'com.example.todo', 'android.permission.CAMERA', 'com.whatsapp'])).toBe(false)
    expect(ok(['am', 'force-stop', 'com.example.todo', 'com.whatsapp'])).toBe(false)
    expect(ok(['am', 'instrument', '-w', 'com.example.todo/x.Runner', 'com.whatsapp/x.Runner'])).toBe(false)
    expect(ok(['monkey', '-p', 'com.example.todo', '-p', 'com.whatsapp', '100'])).toBe(false)
    expect(ok(['monkey', '-p', 'com.example.todo', '--pkg-whitelist-file', '/sdcard/a.txt', '100'])).toBe(false)
    expect(ok(['run-as', 'com.example.todo', 'find', '.', '-exec', 'sh', '-c', 'rm -rf files', ';'])).toBe(false)
    expect(ok(['pm', 'clear', '--user', '0', 'com.example.todo'])).toBe(true)
    expect(ok(['am', 'instrument', '-w', '-r', '-e', 'class', 'com.example.todo.LoginTest', 'com.example.todo/androidx.test.runner.AndroidJUnitRunner'])).toBe(true)
    expect(ok(['am', 'start', '-W', '-a', 'android.intent.action.VIEW', '-d', 'https://example.com', '-n', 'com.example.todo/.Main', '--es', 'user', 'test'])).toBe(true)
  })

  test('each word goes in single quotes', () => {
    expect(shellLine(['input', 'text', "it's; reboot"])).toBe(`'input' 'text' 'it'\\''s; reboot'`)
    expect(quote('$(x)')).toBe(`'$(x)'`)
  })
})

describe('Dev Mode runs', () => {
  test('parses the phone\'s events and install answers', () => {
    expect(parseEvents([{ at: 5, kind: 'anr', pkg: 'a.b', text: 'Todo isn\'t responding' }, { kind: 'bogus' }, 'x'])).toEqual([{ at: 5, kind: 'anr', pkg: 'a.b', text: "Todo isn't responding" }])
    expect(installLine({ state: 'installing' }, 'P').done).toBe(false)
    expect(installLine({ state: 'installed', how: 'shell', pkg: 'a.b' }, 'P').line).toBe('Installed a.b on P through the debugging lane, with no screen to tap.')
  })

  test('the report lists crashes, checks and steps', () => {
    const runs = new DevRuns(() => '/runs', () => {})
    const run = runs.start('Codex', 'a.b', 'Log in', 'Pixel', 'Wi-Fi', 0)
    run.step('tap', { text: 'Log in' }, { content: [{ type: 'text', text: 'Tapped "Log in".\nScreen...' }] }, 1_000)
    run.event({ at: 2_000, kind: 'check', text: 'Home shows', passed: true })
    const md = renderReport(run.report('pass', 'Login works.', 3_000, [{ at: 2_500, kind: 'anr', text: 'Todo isn\'t responding' }], {}))
    expect(md).toContain('# a.b: PASS')
    expect(md).toContain('- 0:02 Not responding: Todo isn\'t responding')
    expect(md).toContain('- 0:02 PASS: Home shows')
    expect(md).toContain('1. 0:01 tap {"text":"Log in"}: Tapped "Log in".')
    expect(stamp(new Date(2026, 0, 2, 3, 4, 5).getTime())).toBe('2026-01-02_03-04-05')
  })
})

describe('Dev Mode runs and lanes', () => {
  test('two agents with the same name each keep their own run', async () => {
    const { deps, call, runs } = setup({}, 'key-1')
    await call('dev_start', { package: 'com.example.todo', goal: 'One', launch: false })
    const other = { id: 'key-2', name: 'Claude Code', state: {} as AgentState }
    await callTool('dev_start', { package: 'com.example.todo', goal: 'Two', launch: false }, other, deps)
    expect(runs.current('key-1')?.goal).toBe('One')
    expect(runs.current('key-2')?.goal).toBe('Two')
    const done = await call('dev_finish', { verdict: 'pass', summary: 'ok' })
    expect(textOf(done)).toContain('PASS')
    expect(runs.current('key-2')?.goal).toBe('Two')
  })

  test('each run tells the phone its own id, start and finish alike', async () => {
    const { phone, call } = setup()
    await call('dev_start', { package: 'com.example.todo', goal: 'Add', launch: false })
    const run = phone.last('dev.watch')?.params.run
    await call('dev_finish', { verdict: 'pass', summary: 'ok' })
    expect(phone.last('dev.watch')?.params).toMatchObject({ on: false, run })
  })

  test('a paired lane is tried, and shell commands go as the agent so Stop ends them', async () => {
    const { phone, call } = setup()
    phone.handlers['dev.status'] = () => ({ on: true, apps: ['com.example.todo'], shell: { state: 'paired' }, silent: true, sdk: 36 })
    phone.handlers['dev.shell'] = () => ({ out: 'hello', code: 0 })
    const result = await call('dev_shell', { command: ['getprop', 'ro.build.version.sdk'] })
    expect(textOf(result)).toBe('hello')
    expect(phone.last('dev.shell')?.params).toMatchObject({ argv: ['getprop', 'ro.build.version.sdk'], agent: 'Claude Code' })
  })

  test('two starts at once leave one run, and a crash watch the phone handed over survives a failed save', async () => {
    const { phone, runs, call } = setup()
    await Promise.all([
      call('dev_start', { package: 'com.example.todo', goal: 'One', launch: false }),
      call('dev_start', { package: 'com.example.todo', goal: 'Two', launch: false }),
    ])
    expect(runs.current('Claude Code')?.goal).toBe('Two')
    const watchOn = phone.calls.filter((c) => c.t === 'dev.watch' && c.params.on).map((c) => c.params.run)
    expect(new Set(watchOn).size).toBe(2)
    // The first run was closed as blocked before the second began.
    expect(phone.calls.filter((c) => c.t === 'dev.watch' && !c.params.on).map((c) => c.params.run)).toEqual([watchOn[0]])

    const failing = new DevRuns(() => '/nowhere', () => {
      throw new Error('disk full')
    })
    const broken = setup({ runs: failing })
    await broken.call('dev_start', { package: 'com.example.todo', goal: 'Save', launch: false })
    expect(textOf(await broken.call('dev_finish', { verdict: 'pass', summary: 'ok' }))).toContain('disk full')
    // The run is still there, with the phone's crash it was handed, for another try.
    const kept = failing.current('Claude Code')!
    expect(kept.watched?.events.map((e) => e.text)).toEqual(['Todo keeps stopping'])
    expect(kept.logs?.note).toContain('No USB cable or debugging lane')
  })

  test("the phone's cut output is said, and an app uninstalled over the cable is forgotten", async () => {
    const { phone, call } = setup()
    phone.handlers['dev.status'] = () => ({ on: true, apps: ['com.example.todo'], shell: { state: 'connected' }, silent: true, sdk: 36 })
    phone.handlers['dev.shell'] = () => ({ out: 'lots', code: 0, cut: true })
    expect(textOf(await call('dev_shell', { command: ['logcat', '-d'] }))).toBe('lots\n(Output was cut on the phone; narrow the command, such as logcat -t, to see the rest.)')

    const cable = setup({ adb: async () => ({ ok: true, stdout: 'Success', stderr: '' }) })
    cable.phone.cable = () => ({ bin: 'adb', serial: 'S1' })
    cable.phone.handlers['dev.forget'] = () => ({})
    expect(textOf(await cable.call('dev_reset', { package: 'com.example.todo', what: 'uninstall' }))).toBe('Uninstalled com.example.todo.')
    expect(cable.phone.last('dev.forget')?.params).toMatchObject({ pkg: 'com.example.todo', agent: 'Claude Code' })
    expect(uninstalled(['cmd', 'package', 'uninstall', '-k', 'com.example.todo'])).toBe('com.example.todo')
    expect(uninstalled(['pm', 'clear', 'com.example.todo'])).toBeUndefined()
  })
})

describe('Dev Mode test display', () => {
  test('reads the phone\'s word on it, and an older phone has none', () => {
    const st = parseStatus({ on: true, apps: [], shell: { state: 'off' }, display: { state: 'needs_shell', why: 'cable', open: { id: 7, pkg: 'a.b', mine: true } } })
    expect(st.display).toBe('needs_shell')
    expect(st.displayOpen).toEqual({ id: 7, pkg: 'a.b', mine: true })
    expect(testDisplayUsable(st, false)).toBe(false)
    expect(testDisplayUsable(st, true)).toBe(true)
    const old = parseStatus({ on: true, apps: [], shell: { state: 'off' } })
    expect(old.display).toBe('off')
    expect(displayLine(old, true)).toContain('Test display: off.')
  })

  test('dev_status says whether runs can use it', async () => {
    const { phone, call } = setup()
    phone.handlers['dev.status'] = () => ({ on: true, apps: [], shell: { state: 'connected' }, display: { state: 'ready' } })
    expect(textOf(await call('dev_status'))).toContain("Test display: yes, through the phone's debugging lane.")
    phone.handlers['dev.status'] = () => ({ on: true, apps: [], shell: { state: 'off' }, display: { state: 'needs_shell' } })
    expect(textOf(await call('dev_status'))).toContain('Test display: on, but opening apps on it needs the USB cable')
  })

  test('a run opens the app there through the phone\'s lane and closes it at dev_finish', async () => {
    const { phone, call } = setup()
    phone.handlers['dev.status'] = () => ({ on: true, apps: ['com.example.todo'], shell: { state: 'connected' }, display: { state: 'ready' } })
    phone.handlers['dev.shell'] = () => ({ out: '', code: 0 })
    phone.handlers['dev.display'] = (p) => (p.op === 'open' ? { id: 4, w: 1080, h: 2400, launched: true, tree: true, shown: true, component: 'com.example.todo/.Main' } : {})
    const start = textOf(await call('dev_start', { package: 'com.example.todo', goal: 'Add a task' }))
    expect(start).toContain('Opened com.example.todo on the test display (1080×2400)')
    expect(phone.last('dev.display')?.params).toMatchObject({ op: 'open', pkg: 'com.example.todo', launch: true })
    expect(phone.last('agent.open')).toBeUndefined()
    await call('dev_finish', { verdict: 'pass', summary: 'Fine.' })
    expect(phone.last('dev.display')?.params).toMatchObject({ op: 'close' })
  })

  test("only the run's own calls name the test display; other agents and calls after dev_finish use the phone's screen", async () => {
    const { phone, deps, call } = setup()
    phone.handlers['dev.status'] = () => ({ on: true, apps: ['com.example.todo'], shell: { state: 'connected' }, display: { state: 'ready' } })
    phone.handlers['dev.display'] = (p) => (p.op === 'open' ? { id: 4, w: 1080, h: 2400, launched: true, tree: true, shown: true, component: 'com.example.todo/.Main' } : {})
    phone.handlers['agent.screenshot'] = () => ({ data: Buffer.from('jpeg').toString('base64'), w: 540, h: 1200 })
    await call('screenshot')
    expect(phone.last('agent.screenshot')?.params.test_display).toBeUndefined()
    await call('dev_start', { package: 'com.example.todo', goal: 'Add a task' })
    // The phone opens a display only for a computer that names it on its run's calls.
    expect(phone.last('dev.display')?.params).toMatchObject({ op: 'open', targets: true, agent_key: 'Claude Code' })
    await call('screenshot')
    const own = phone.last('agent.screenshot')?.params
    expect(own).toMatchObject({ test_display: 4, agent: 'Claude Code' })
    expect(own?.agent_key).toBe('Claude Code')
    // Another agent on this computer, with no run of its own, keeps to the phone's screen.
    const other = { id: 'other', name: 'Codex', state: {} as AgentState }
    await callTool('screenshot', {}, other, deps)
    expect(phone.last('agent.screenshot')?.params).toMatchObject({ agent: 'Codex' })
    expect(phone.last('agent.screenshot')?.params.test_display).toBeUndefined()
    await call('dev_finish', { verdict: 'pass', summary: 'Fine.' })
    expect(phone.last('dev.display')?.params).toMatchObject({ op: 'close', agent: 'Claude Code', agent_key: own?.agent_key })
    await call('screenshot')
    expect(phone.last('agent.screenshot')?.params.test_display).toBeUndefined()
  })

  test('over the cable the computer opens the app there itself', async () => {
    const ran: string[][] = []
    const { phone, call } = setup({ adb: async (_b, args) => (ran.push(args), { ok: true, stdout: 'Status: ok', stderr: '' }) })
    phone.cable = () => ({ bin: 'adb', serial: 'S1' })
    phone.handlers['dev.status'] = () => ({ on: true, apps: ['com.example.todo'], shell: { state: 'off' }, display: { state: 'needs_shell' } })
    phone.handlers['dev.display'] = (p) =>
      p.op === 'open' ? { id: 9, w: 1080, h: 2400, launched: false, component: 'com.example.todo/.Main' } : p.op === 'check' ? { tree: false, shown: false, drawn: true } : {}
    const start = textOf(await call('dev_start', { package: 'com.example.todo', goal: 'Add', display: 'test' }))
    expect(ran.at(-1)).toEqual(['-s', 'S1', 'shell', 'am', 'start', '--display', '9', '-W', '-S', '-n', 'com.example.todo/.Main'])
    expect(start).toContain('use screenshot, and tap or swipe with x and y')
  })

  test('auto falls back to the phone\'s screen, and an explicit "test" that can\'t be had fails', async () => {
    const { phone, call } = setup()
    phone.acts = ['fresh']
    phone.handlers['dev.status'] = () => ({ on: true, apps: ['com.example.todo'], shell: { state: 'off' }, display: { state: 'needs_shell', why: 'Needs the cable or lane.' } })
    const auto = textOf(await call('dev_start', { package: 'com.example.todo', goal: 'Add' }))
    expect(phone.last('dev.display')).toBeUndefined()
    expect(phone.last('agent.open')?.params).toMatchObject({ pkg: 'com.example.todo' })
    expect(auto).toContain('started for com.example.todo')
    await call('dev_finish', { verdict: 'pass', summary: 'ok' })
    const must = await call('dev_start', { package: 'com.example.todo', goal: 'Add', display: 'test' })
    expect(must.isError).toBe(true)
    expect(textOf(must)).toContain('Needs the cable or lane. Use display "phone"')
  })

  test('an explicit "test" that fails once begun leaves no run, watch or display behind', async () => {
    const { phone, runs, call } = setup()
    phone.handlers['dev.status'] = () => ({ on: true, apps: ['com.example.todo'], shell: { state: 'connected' }, display: { state: 'ready' } })
    phone.handlers['dev.display'] = (p) => {
      if (p.op === 'open') throw new Error('Android would not make it')
      return {}
    }
    const must = await call('dev_start', { package: 'com.example.todo', goal: 'Add', display: 'test' })
    expect(must.isError).toBe(true)
    expect(textOf(must)).toContain("The test display couldn't be used")
    expect(runs.current('Claude Code')).toBeUndefined()
    expect(phone.last('dev.watch')?.params).toMatchObject({ on: false })
    expect(phone.last('dev.display')?.params).toMatchObject({ op: 'close' })
  })
})
