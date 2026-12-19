import { describe, expect, test } from 'bun:test'
import { existsSync, mkdtempSync, readFileSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { checkCommand, shellLine } from '../src/main/mcp/devpolicy'
import { DevRuns, renderReport, stamp } from '../src/main/mcp/devrun'
import { appText, crashesOf, isSwitchCommand, parseA11yIssues, USE_SWITCH, displayLine, installLine, logsLine, parseEvents, parseStatus, quote, testDisplayUsable, uninstalled, versionText, type CableRun } from '../src/main/mcp/devtools'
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
    expect(names).toEqual(['dev_status', 'dev_install', 'dev_start', 'dev_check', 'dev_finish', 'dev_logs', 'dev_shell', 'dev_switch', 'check_accessibility', 'dev_reset'])
    expect(toolList().some((t) => names.includes(t.name))).toBe(false)
    expect(toolList(true).filter((t) => names.includes(t.name)).length).toBe(names.length)
    for (const name of names) expect(hasTool(name)).toBe(true)
    expect(toolNeeds()).toContain('dev')
    // Their own weight, apart from the list every agent carries (dev_switch took it past 6,000, check_accessibility past 7,200, dev_start's record past 7,800).
    expect(JSON.stringify({ tools: toolList(true) }).length - JSON.stringify({ tools: toolList() }).length).toBeLessThan(8_000)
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
    // An agent's install is never marked as the person's (only an APK dropped on the phone screen window is).
    expect(phone.files[0]?.fields.person).toBeUndefined()
    expect(phone.last('dev.result')?.params.token).toBe(phone.files[0]?.fields.token)
    expect(textOf(result)).toBe("Installed com.example.todo 1.2 (12) on Pixel 9 with CalmOS pressing Android's Install button. Next: dev_start with package \"com.example.todo\" to test it. If the phone's own \"Installed\" screen shows up later (some phones open one), close it and carry on.")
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
    expect(phone.last('dev.adopt')?.params).toMatchObject({ agent: 'Claude Code' })
    expect(phone.last('dev.adopt')?.params.person).toBeUndefined()
  })

  test("dev_install's failures read as before: adb's last line, and an APK the phone didn't take", async () => {
    const cable = setup({ adb: async () => ({ ok: false, stdout: 'Performing Streamed Install', stderr: 'adb: failed to install x: Failure [INSTALL_FAILED_VERSION_DOWNGRADE]' }) })
    cable.phone.cable = () => ({ bin: 'adb', serial: 'S1' })
    const failed = await cable.call('dev_install', { path: apk })
    expect(failed.isError).toBe(true)
    expect(textOf(failed)).toBe("adb couldn't install todo-debug.apk: adb: failed to install x: Failure [INSTALL_FAILED_VERSION_DOWNGRADE].")
    const { phone, call } = setup()
    phone.acceptFiles = false
    const refused = await call('dev_install', { path: apk })
    expect(textOf(refused)).toBe("Pixel 9 didn't take todo-debug.apk. Check that Dev Mode is on in Settings > Labs on the phone and that it stayed connected, then try again.")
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
    expect(text).toContain('No USB cable or debugging lane in this run, so the report has no logcat; the phone still watched for crashes and freezes.')
    expect(text).not.toContain('Turn on')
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
    const none = textOf(await call('dev_logs', { crash_only: true }))
    expect(none).toContain('neither is in this session. Carry on without it: dev_install, test runs and crash watching all work')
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

describe('Dev Mode without the cable or lane', () => {
  test('dev_status says installs are ready with nothing to ask, and what is left out is a note', async () => {
    const { call } = setup()
    const text = textOf(await call('dev_status'))
    const lines = text.split('\n')
    expect(lines[1]).toStartWith('Installs: ready over this connection (')
    expect(lines[1]).toContain('if Android still wants the person to allow installs from CalmOS, dev_install says so.')
    expect(lines[2]).toStartWith('Logs and shell: none in this session (no USB cable; debugging lane off).')
    expect(text).toContain("Test without them and say what wasn't covered in dev_finish's summary.")
    expect(lines[2]).not.toContain('person can turn')
  })

  test('the lane connected: logs and shell work through it', () => {
    expect(logsLine(undefined, 'connected', '')).toContain('through the debugging lane, so dev_logs, dev_shell')
    expect(logsLine('S1', 'off', '')).toContain('over the USB cable (adb S1)')
  })
})

describe('Dev Mode crash log', () => {
  const buffer = [
    '--------- beginning of crash',
    '12-10 08:00:01.000     1     1 F libc    : Fatal signal 6 (SIGABRT) in tid 1 (init), pid 1 (init)',
    '12-17 01:40:00.100  4321  4321 E AndroidRuntime: FATAL EXCEPTION: main',
    '12-17 01:40:00.100  4321  4321 E AndroidRuntime: Process: com.example.todo, PID: 4321',
    '12-17 01:40:00.100  4321  4321 E AndroidRuntime: java.lang.IllegalStateException: boom',
    '12-17 01:41:00.100  5555  5555 E AndroidRuntime: Process: com.example.todo.helper, PID: 5555',
  ].join('\n')

  test("keeps only the app's own crash entries", () => {
    const mine = crashesOf(buffer, 'com.example.todo')
    expect(mine.split('\n')).toHaveLength(3)
    expect(mine).toContain('IllegalStateException: boom')
    expect(mine).not.toContain('init')
    expect(mine).not.toContain('helper')
    expect(crashesOf(buffer, 'com.other.app')).toBe('')
    // A later process that reuses the pid is another entry; regex characters in a name are plain text.
    const reused = `${buffer}\n12-17 02:00:00.000  4321  4321 E AndroidRuntime: FATAL EXCEPTION: main\n12-17 02:00:00.000  4321  4321 E AndroidRuntime: Process: com.other.app, PID: 4321`
    expect(crashesOf(reused, 'com.example.todo')).not.toContain('com.other.app')
    expect(crashesOf(buffer, '([^~]+)+~')).toBe('')
    // Two crashes in a row from the same pid are separate entries, Java or native.
    const twice = [
      '12-17 03:00:00.000  7777  7777 E AndroidRuntime: FATAL EXCEPTION: main',
      '12-17 03:00:00.000  7777  7777 E AndroidRuntime: Process: com.example.todo, PID: 7777',
      '12-17 04:00:00.000  7777  7777 F libc    : Fatal signal 11 (SIGSEGV), code 1 in tid 7777 (other)',
      '12-17 04:00:00.000  7777  7777 E AndroidRuntime: FATAL EXCEPTION: main',
      '12-17 04:00:00.000  7777  7777 E AndroidRuntime: Process: com.other.app, PID: 7777',
    ].join('\n')
    expect(crashesOf(twice, 'com.example.todo').split('\n')).toHaveLength(2)
    // Another process's line in the middle of a crash keeps the rest of its stack; the words inside a message start nothing.
    const split = [
      '12-17 05:00:00.000  8888  8888 E AndroidRuntime: FATAL EXCEPTION: main',
      '12-17 05:00:00.000  8888  8888 E AndroidRuntime: Process: com.example.todo, PID: 8888',
      '12-17 05:00:00.000  9999  9999 F libc    : Fatal signal 6 (SIGABRT) in tid 9999 (other)',
      '12-17 05:00:00.001  8888  8888 E AndroidRuntime: java.lang.IllegalStateException: FATAL EXCEPTION in worker',
      '12-17 05:00:00.001  8888  8888 E AndroidRuntime: \tat com.example.todo.Main.run(Main.kt:9)',
    ].join('\n')
    const kept = crashesOf(split, 'com.example.todo')
    expect(kept.split('\n')).toHaveLength(4)
    expect(kept).toContain('Main.kt:9')
    expect(kept).not.toContain('SIGABRT')
  })

  test("dev_logs crash_only with a package leaves other processes' crashes out", async () => {
    const { phone, call } = setup()
    phone.handlers['dev.status'] = () => ({ apps: ['com.example.todo'], shell: { state: 'connected' } })
    phone.handlers['dev.shell'] = () => ({ out: buffer, code: 0 })
    const text = textOf(await call('dev_logs', { crash_only: true, package: 'com.example.todo' }))
    expect(text).toContain('IllegalStateException: boom')
    expect(text).not.toContain('SIGABRT')
    phone.handlers['dev.shell'] = () => ({ out: buffer.split('\n').slice(0, 2).join('\n'), code: 0 })
    expect(textOf(await call('dev_logs', { crash_only: true, package: 'com.example.todo' }))).toBe('No crash of com.example.todo in the crash log. Crashes of other processes there were left out.')
    // A scan cut short by the lane is read again with the lines asked for, and an empty result says it was partial.
    const asked: string[] = []
    phone.handlers['dev.shell'] = (p) => {
      const n = (p.argv as string[]).at(-1)!
      asked.push(n)
      return n === '2000' ? { out: 'x', code: 0, cut: true } : { out: buffer.split('\n').slice(0, 2).join('\n'), code: 0, cut: true }
    }
    expect(textOf(await call('dev_logs', { crash_only: true, package: 'com.example.todo', lines: 300 }))).toContain("part of it wasn't searched")
    expect(asked).toEqual(['2000', '300'])
    // A whole retry after a cut scan still says the search was partial: the lines between the two weren't read.
    phone.handlers['dev.shell'] = (p) => ((p.argv as string[]).at(-1) === '2000' ? { out: 'x', code: 0, cut: true } : { out: buffer.split('\n').slice(0, 2).join('\n'), code: 0 })
    expect(textOf(await call('dev_logs', { crash_only: true, package: 'com.example.todo', lines: 300 }))).toContain("part of it wasn't searched")
    // A crash found in the long scan is kept when the shorter one finds none; a failed read says so.
    phone.handlers['dev.shell'] = (p) => ((p.argv as string[]).at(-1) === '2000' ? { out: buffer, code: 0, cut: true } : { out: buffer.split('\n').slice(0, 2).join('\n'), code: 0 })
    expect(textOf(await call('dev_logs', { crash_only: true, package: 'com.example.todo', lines: 300 }))).toContain('IllegalStateException: boom')
    phone.handlers['dev.shell'] = () => ({ out: 'logcat: read failed', code: 1 })
    expect(textOf(await call('dev_logs', { crash_only: true, package: 'com.example.todo' }))).toBe("Couldn't read the crash log (exit 1): logcat: read failed")
    phone.handlers['dev.shell'] = () => ({ out: '', code: 2 })
    expect(textOf(await call('dev_logs', { crash_only: true, package: 'com.example.todo' }))).toBe("Couldn't read the crash log (exit 2).")
    // A failed shorter read is reported, after what the long scan found.
    phone.handlers['dev.shell'] = (p) => ((p.argv as string[]).at(-1) === '2000' ? { out: buffer, code: 0, cut: true } : { out: 'gone', code: 1 })
    const both = textOf(await call('dev_logs', { crash_only: true, package: 'com.example.todo', lines: 300 }))
    expect(both).toContain('IllegalStateException: boom')
    expect(both).toContain("Couldn't read the crash log (exit 1): gone")
    phone.handlers['dev.shell'] = (p) => ((p.argv as string[]).at(-1) === '2000' ? { out: 'x', code: 0, cut: true } : { out: '', code: 1 })
    expect(textOf(await call('dev_logs', { crash_only: true, package: 'com.example.todo', lines: 300 }))).toBe("Couldn't read the crash log (exit 1). Its newest lines may be missing.")
    expect(textOf(await call('dev_logs', { crash_only: true, package: 'not a package' }))).toContain('Give the package name')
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

  test('the shared cases in docs/dev-policy-vectors.json hold, as on the phone', () => {
    const vectors = JSON.parse(readFileSync(join(import.meta.dir, '../../../docs/dev-policy-vectors.json'), 'utf8')) as { tests: string[]; allow: string[][]; refuse: string[][] }
    const apps = new Set(vectors.tests)
    expect(vectors.allow.length).toBeGreaterThan(0)
    expect(vectors.refuse.length).toBeGreaterThan(0)
    for (const argv of vectors.allow) expect([argv, checkCommand(argv, apps)]).toEqual([argv, { ok: true }])
    for (const argv of vectors.refuse) expect([argv, checkCommand(argv, apps).ok]).toEqual([argv, false])
  })

  test('each word goes in single quotes', () => {
    expect(shellLine(['input', 'text', "it's; reboot"])).toBe(`'input' 'text' 'it'\\''s; reboot'`)
    expect(quote('$(x)')).toBe(`'$(x)'`)
  })
})

describe('Dev Mode runs', () => {
  test('parses the phone\'s events and install answers', () => {
    expect(parseEvents([{ at: 5, kind: 'anr', pkg: 'a.b', text: 'Todo isn\'t responding' }, { kind: 'bogus' }, 'x'])).toEqual([{ at: 5, kind: 'anr', pkg: 'a.b', text: "Todo isn't responding" }])
    expect(parseEvents([{ at: 6, kind: 'phone', pkg: 'a.b', text: 'Chrome opened on the phone' }])).toEqual([{ at: 6, kind: 'phone', pkg: 'a.b', text: 'Chrome opened on the phone' }])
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

describe('Dev Mode test switches', () => {
  /** A phone that keeps its switches the way DevSwitches does: before values, and Restore by key. */
  function switchPhone() {
    const t = setup()
    t.phone.features = [...t.phone.features, 'devSwitches']
    const kept: Record<string, { before: string; now: string }> = {}
    t.phone.handlers['dev.switch'] = (p) => {
      if (p.restore) {
        const keys = Array.isArray(p.keys) ? (p.keys as string[]) : p.setting ? [String(p.setting)] : Object.keys(kept)
        const changed: Record<string, { before: string; now: string }> = {}
        for (const key of keys) {
          const k = kept[key]
          if (!k) continue
          changed[key] = { before: k.before, now: k.before }
          delete kept[key]
        }
        const names = Object.keys(changed)
        return { changed, left: [], failed: [], laneGone: false, text: names.length ? `Put back: ${names.join(', ')}.` : 'Nothing to put back.' }
      }
      const key = p.setting === 'app_locale' ? `app_locale:${p.pkg}` : String(p.setting)
      const now = String(p.value) === 'dark' ? 'yes' : String(p.value)
      kept[key] = { before: kept[key]?.before ?? (key === 'dark' ? 'no' : ''), now }
      return { changed: { [key]: kept[key] }, ...(key === 'layout_bounds' ? { note: 'Restart the app to see bounds.' } : {}) }
    }
    return { ...t, kept }
  }

  test("a switch set in a run is recorded, and dev_finish puts back what that run changed", async () => {
    const { phone, call, kept } = switchPhone()
    await call('dev_start', { package: 'com.example.todo', goal: 'Dark mode', launch: false })
    const set = textOf(await call('dev_switch', { setting: 'dark', value: 'dark' }))
    expect(set).toBe('Set on Pixel 9: dark yes (was no). This changes the whole phone, not just the test app. dev_finish puts it back unless keep_switches is true.')
    expect(phone.last('dev.switch')?.params).toMatchObject({ setting: 'dark', value: 'dark', agent: 'Claude Code' })
    // app_locale is the run's own app unless another test app is named.
    await call('dev_switch', { setting: 'app_locale', value: 'hi' })
    expect(phone.last('dev.switch')?.params).toMatchObject({ setting: 'app_locale', pkg: 'com.example.todo' })
    const done = textOf(await call('dev_finish', { verdict: 'pass', summary: 'Dark mode reads well.' }))
    expect(phone.last('dev.switch')?.params).toMatchObject({ restore: true, keys: ['dark', 'app_locale:com.example.todo'] })
    expect(done).toContain('Test switches: Put back: dark, app_locale:com.example.todo.')
    expect(kept).toEqual({})
    const json = JSON.parse(readFileSync(done.match(/Data: (.+)/)![1]!, 'utf8'))
    expect(json.events.filter((e: { kind: string }) => e.kind === 'switch').map((e: { text: string }) => e.text)).toEqual([
      'dark yes (was no)',
      'app_locale for com.example.todo hi (was system)',
      'restore: Put back: dark, app_locale:com.example.todo.',
    ])
    expect(json.steps.map((s: { tool: string }) => s.tool)).toEqual(['dev_switch', 'dev_switch'])
  })

  test('keep_switches leaves them on the phone, and restore true puts them back later without a run', async () => {
    const { phone, call, kept } = switchPhone()
    await call('dev_start', { package: 'com.example.todo', launch: false })
    await call('dev_switch', { setting: 'font_scale', value: '1.3' })
    const done = textOf(await call('dev_finish', { verdict: 'pass', summary: 'ok', keep_switches: true }))
    expect(done).toContain("Test switches left as set: font_scale. The phone's notification offers Restore")
    expect(Object.keys(kept)).toEqual(['font_scale'])
    expect(phone.calls.filter((c) => c.t === 'dev.switch' && c.params.restore).length).toBe(0)
    const back = textOf(await call('dev_switch', { restore: true }))
    expect(back).toBe('Put back: font_scale.')
    expect(phone.last('dev.switch')?.params).toEqual({ restore: true })
    expect(kept).toEqual({})
  })

  test('a switch outside a run says how to put it back, and a note from the phone is passed on', async () => {
    const { call } = switchPhone()
    expect(textOf(await call('dev_switch', { setting: 'layout_bounds', value: 'on' }))).toBe(
      'Set on Pixel 9: layout_bounds on (was system). This changes the whole phone, not just the test app. Put it back with dev_switch restore true when you are done; the phone also offers Restore in its notification. Restart the app to see bounds.',
    )
  })

  test("a restore the phone can't do doesn't stop dev_finish, and says the notification still offers it", async () => {
    const { phone, call } = switchPhone()
    await call('dev_start', { package: 'com.example.todo', launch: false })
    await call('dev_switch', { setting: 'show_taps', value: 'on' })
    phone.handlers['dev.switch'] = () => {
      throw new PhoneErr('failed', 'Reconnect the debugging lane to put these back.')
    }
    const done = textOf(await call('dev_finish', { verdict: 'pass', summary: 'ok' }))
    expect(done).toContain('PASS')
    expect(done).toContain("Test switches couldn't be put back (Reconnect the debugging lane to put these back). The phone's notification still offers Restore; tell the person.")
  })

  test("restoring one app's language keeps the others for dev_finish, and a restore with the lane gone is tried again", async () => {
    const { phone, call, kept } = switchPhone()
    phone.handlers['dev.status'] = () => ({ on: true, apps: ['com.example.todo', 'com.example.notes'], shell: { state: 'connected' }, sdk: 36 })
    await call('dev_start', { package: 'com.example.todo', launch: false })
    await call('dev_switch', { setting: 'app_locale', value: 'hi', package: 'com.example.todo' })
    await call('dev_switch', { setting: 'app_locale', value: 'fr', package: 'com.example.notes' })
    await call('dev_switch', { setting: 'show_taps', value: 'on' })
    const restore = phone.handlers['dev.switch']!
    // Only todo's language is asked back; notes' stays for dev_finish.
    phone.handlers['dev.switch'] = (p, f) => restore(p.restore ? { ...p, setting: 'app_locale:com.example.todo' } : p, f)
    await call('dev_switch', { restore: true, setting: 'app_locale', package: 'com.example.todo' })
    // The lane is gone for the next restore: nothing went back, so show_taps stays for dev_finish too.
    phone.handlers['dev.switch'] = () => ({ changed: {}, left: [], failed: [], laneGone: true, text: 'Reconnect the debugging lane to put these back.' })
    await call('dev_switch', { restore: true, setting: 'show_taps' })
    phone.handlers['dev.switch'] = restore
    await call('dev_finish', { verdict: 'pass', summary: 'ok' })
    expect(phone.last('dev.switch')?.params).toMatchObject({ restore: true, keys: ['app_locale:com.example.notes', 'show_taps'] })
    expect(kept).toEqual({})
  })

  test('the phone says what is changed in dev_status, and an older phone has no switches', async () => {
    const { phone, call } = switchPhone()
    phone.handlers['dev.status'] = () => ({ on: true, apps: ['com.example.todo'], shell: { state: 'connected' }, sdk: 36, switches: { dark: { before: 'no', now: 'yes' }, 'app_locale:com.example.todo': { before: '', now: 'hi' } } })
    expect(textOf(await call('dev_status'))).toContain('Test switches changed on the phone (the whole phone, until put back): dark yes (was no); app_locale for com.example.todo hi (was system). dev_switch with restore true puts them back.')
    phone.features = phone.features.filter((f) => f !== 'devSwitches')
    expect(textOf(await call('dev_status'))).not.toContain('Test switches')
    expect(textOf(await call('dev_switch', { setting: 'dark', value: 'dark' }))).toBe('CalmOS on Pixel 9 is too old for test switches. Ask the person to update it.')
  })

  test("dev_shell sends the new switches to dev_switch, so they're put back", async () => {
    const { phone, call } = switchPhone()
    // Over the cable too, where this computer's adb would run it.
    phone.cable = () => ({ bin: 'adb', serial: 'X1' })
    for (const argv of [['wm', 'density', '480'], ['settings', 'put', 'system', 'show_touches', '1'], ['setprop', 'debug.layout', 'true'], ['cmd', 'locale', 'set-app-locales', 'com.example.todo', '--locales', 'hi']]) {
      expect(textOf(await call('dev_shell', { command: argv }))).toBe(USE_SWITCH)
    }
    expect(phone.types()).not.toContain('dev.shell')
    expect(isSwitchCommand(['wm', 'density'])).toBe(false)
    expect(isSwitchCommand(['settings', 'put', 'global', 'animator_duration_scale', '0'])).toBe(false)
  })

  test('only the listed settings, and a value is needed', async () => {
    const { call } = switchPhone()
    expect(textOf(await call('dev_switch', { setting: 'wifi', value: 'off' }))).toContain('should be one of')
    expect(textOf(await call('dev_switch', { setting: 'dark' }))).toContain('Give the value to set')
    expect(textOf(await call('dev_switch', { setting: 'app_locale', value: 'hi' }))).toBe('app_locale needs package, the test app whose language changes.')
  })
})

describe('Dev Mode runs and lanes', () => {
  test('two agents with the same name each keep their own run', async () => {
    const { phone, deps, call, runs } = setup({}, 'key-1')
    phone.handlers['dev.status'] = () => ({ on: true, apps: ['com.example.todo', 'com.example.notes'], shell: { state: 'connected' }, display: { state: 'ready', max: 5 } })
    phone.handlers['dev.display'] = (p) => (p.op === 'open' ? { id: 4, w: 1080, h: 2400, launched: false, component: 'x/.Main' } : {})
    await call('dev_start', { package: 'com.example.todo', goal: 'One', launch: false })
    const other = { id: 'key-2', name: 'Claude Code', state: {} as AgentState }
    await callTool('dev_start', { package: 'com.example.notes', goal: 'Two', launch: false, display: 'phone' }, other, deps)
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

describe('Dev Mode with several test displays', () => {
  const ready = (runs: unknown[] = []) => () => ({
    on: true,
    apps: ['com.example.todo', 'com.example.todo.beta'],
    versions: { 'com.example.todo': { versionName: '1.4', versionCode: 14 }, 'com.example.todo.beta': { versionName: '1.5-beta', versionCode: 15 } },
    shell: { state: 'connected' },
    display: { state: 'ready', max: 5, runs },
  })

  test('reads every run the phone lists, with versions, and an older phone lists none', () => {
    const st = parseStatus(
      ready([{ id: 4, pkg: 'com.example.todo', label: 'Todo', versionName: '1.4', versionCode: 14, agent: 'Codex', mine: false, since: 1, idle: false }])(),
    )
    expect(st.displayMax).toBe(5)
    expect(st.displayRuns).toEqual([{ id: 4, pkg: 'com.example.todo', label: 'Todo', version: '1.4 (14)', agent: 'Codex', mine: false, since: 1, idle: false }])
    expect(st.versions['com.example.todo.beta']).toBe('1.5-beta (15)')
    const old = parseStatus({ on: true, apps: [], shell: { state: 'off' }, display: { state: 'ready' } })
    expect(old.displayMax).toBe(1)
    expect(old.displayRuns).toEqual([])
    expect(old.displayListed).toBe(false)
    expect(st.displayListed).toBe(true)
    expect(versionText('', 3)).toBe('(3)')
    expect(appText({ pkg: 'a.b', label: 'a.b', version: '' })).toBe('a.b')
  })

  test('a package another run is testing waits, with every run listed by package, version, agent and display', async () => {
    const { phone, call, tick } = setup()
    const since = Date.UTC(2026, 11, 16, 21, 30)
    phone.handlers['dev.status'] = ready([
      { id: 4, pkg: 'com.example.todo', label: 'Todo', versionName: '1.4', versionCode: 14, agent: 'Codex', mine: true, since, idle: false },
      { id: 6, pkg: 'com.other.chat', label: 'Chat', agent: 'Claude Code', mine: false, since, idle: false },
    ])
    tick(3 * 60_000)
    const wait = await call('dev_start', { package: 'com.example.todo', goal: 'Add' })
    expect(wait.isError).toBe(true)
    const text = textOf(wait)
    expect(text).toContain('Todo (com.example.todo) 1.4 (14) is already being tested by Codex on test display 4.')
    expect(text).toContain('- Todo (com.example.todo) 1.4 (14): Codex, test display 4, started 3 min ago')
    expect(text).toContain('- Chat (com.other.chat): Claude Code on another computer, test display 6, started 3 min ago')
    expect(phone.last('dev.watch')).toBeUndefined()
    expect(phone.last('dev.display')).toBeUndefined()
  })

  test("another build with its own package name runs beside it, and an idle run holds nothing", async () => {
    const { phone, call } = setup()
    phone.handlers['dev.status'] = ready([
      { id: 4, pkg: 'com.example.todo', label: 'Todo', agent: 'Codex', mine: true, since: 0, idle: false },
      { id: 5, pkg: 'com.example.todo.beta', label: 'Todo beta', agent: 'Codex', mine: true, since: 0, idle: true },
    ])
    phone.handlers['dev.display'] = (p) => (p.op === 'open' ? { id: 7, w: 1080, h: 2400, launched: true, tree: true, shown: true, component: 'com.example.todo.beta/.Main' } : {})
    const start = textOf(await call('dev_start', { package: 'com.example.todo.beta', goal: 'Try the beta' }))
    expect(start).toContain('Opened com.example.todo.beta on the test display')
    const other = await call('dev_finish', { verdict: 'pass', summary: 'ok' })
    expect(other.isError).toBeFalsy()
  })

  test('every display in use: the run waits instead of taking the person\'s screen', async () => {
    const { phone, runs, call } = setup()
    phone.acts = ['fresh']
    phone.handlers['dev.status'] = ready()
    phone.handlers['dev.display'] = (p) => {
      if (p.op === 'open') throw new PhoneErr('busy', 'All 5 test displays are in use. Wait until one of these runs finishes, then call dev_start again.\nUnder way now:\n- Chat (com.other.chat): Codex, test display 6, started 2 min ago')
      return {}
    }
    const wait = await call('dev_start', { package: 'com.example.todo', goal: 'Add' })
    expect(wait.isError).toBe(true)
    expect(textOf(wait)).toContain('All 5 test displays are in use.')
    expect(textOf(wait)).toContain('- Chat (com.other.chat): Codex, test display 6')
    expect(phone.last('agent.open')).toBeUndefined()
    expect(runs.current('Claude Code')).toBeUndefined()
    expect(phone.last('dev.watch')?.params).toMatchObject({ on: false })
  })

  test("two runs can't share the phone's own screen", async () => {
    const { phone, deps, call } = setup({}, 'key-1')
    phone.acts = ['fresh']
    phone.handlers['dev.status'] = () => ({ on: true, apps: ['com.example.todo', 'com.example.notes'], shell: { state: 'off' }, display: { state: 'off' } })
    await call('dev_start', { package: 'com.example.todo', goal: 'One' })
    const other = { id: 'key-2', name: 'Codex', state: {} as AgentState }
    const wait = await callTool('dev_start', { package: 'com.example.notes', goal: 'Two' }, other, deps)
    expect(wait.isError).toBe(true)
    expect(textOf(wait)).toContain("com.example.todo is being tested by Claude Code on the phone's own screen, and two runs can't share it")
    expect(textOf(wait)).toContain("- com.example.todo: Claude Code, the phone's own screen, started under a minute ago")
  })

  test("a run on another phone doesn't hold up this one", async () => {
    const { phone, runs, deps, call } = setup({}, 'key-1')
    phone.acts = ['fresh']
    phone.handlers['dev.status'] = () => ({ on: true, apps: ['com.example.todo'], shell: { state: 'off' }, display: { state: 'off' } })
    const other = { id: 'key-2', name: 'Codex', state: {} as AgentState }
    await callTool('dev_start', { package: 'com.example.todo', goal: 'One' }, other, deps)
    runs.current('key-2')!.phoneId = 'another-phone'
    const start = await call('dev_start', { package: 'com.example.todo', goal: 'Two' })
    expect(start.isError).toBeFalsy()
  })

  test("a test display the phone no longer lists doesn't hold its package", async () => {
    const { phone, runs, deps, call } = setup({}, 'key-1')
    phone.handlers['dev.status'] = ready([])
    const other = { id: 'key-2', name: 'Codex', state: {} as AgentState }
    phone.handlers['dev.display'] = (p) => (p.op === 'open' ? { id: 7, w: 1080, h: 2400, launched: true, tree: true, shown: true, component: 'com.example.todo/.Main' } : {})
    await callTool('dev_start', { package: 'com.example.todo', goal: 'One' }, other, deps)
    expect(runs.current('key-2')?.display).toBe(7)
    // The phone closed display 7 (it went idle there) while this computer still has the run.
    const start = await call('dev_start', { package: 'com.example.todo', goal: 'Two' })
    expect(start.isError).toBeFalsy()
  })

  test("a test display that fails doesn't fall back to a phone screen another run is using", async () => {
    const { phone, runs, deps, call } = setup({}, 'key-1')
    phone.acts = ['fresh']
    phone.handlers['dev.status'] = ready()
    const other = { id: 'key-2', name: 'Codex', state: {} as AgentState }
    await callTool('dev_start', { package: 'com.example.todo.beta', goal: 'One', display: 'phone' }, other, deps)
    const opened = phone.calls.filter((r) => r.t === 'agent.open').length
    phone.handlers['dev.display'] = (p) => {
      if (p.op === 'open') throw new PhoneErr('failed', 'The app did not open')
      return {}
    }
    const wait = await call('dev_start', { package: 'com.example.todo', goal: 'Two' })
    expect(wait.isError).toBe(true)
    expect(textOf(wait)).toContain("The test display couldn't be used (The app did not open).")
    expect(textOf(wait)).toContain("two runs can't share it")
    expect(phone.calls.filter((r) => r.t === 'agent.open').length).toBe(opened)
    expect(runs.current('key-1')).toBeUndefined()
  })

  test('a quiet run on the phone screen is ended when another run takes it, and its agent is told once', async () => {
    const { phone, deps, call, tick } = setup({}, 'key-1')
    phone.acts = ['fresh']
    phone.handlers['dev.status'] = () => ({ on: true, apps: ['com.example.todo', 'com.example.notes'], shell: { state: 'off' }, display: { state: 'off' } })
    const other = { id: 'key-2', name: 'Codex', state: {} as AgentState }
    await callTool('dev_start', { package: 'com.example.notes', goal: 'One' }, other, deps)
    tick(16 * 60_000)
    expect((await call('dev_start', { package: 'com.example.todo', goal: 'Two' })).isError).toBeFalsy()
    const told = await callTool('dev_status', {}, other, deps)
    expect(told.isError).toBe(true)
    expect(textOf(told)).toContain('Your Dev Mode run for com.example.notes was ended after 15 minutes with no calls')
    expect((await callTool('dev_status', {}, other, deps)).isError).toBeFalsy()
  })

  test('starts on one phone go one at a time, whichever agent', async () => {
    const { phone, deps, call } = setup({}, 'key-1')
    phone.acts = ['fresh']
    let statuses = 0
    const seen: number[] = []
    phone.handlers['dev.status'] = () => {
      statuses++
      return { on: true, apps: ['com.example.todo', 'com.example.notes'], shell: { state: 'off' }, display: { state: 'off' } }
    }
    phone.handlers['dev.watch'] = () => {
      seen.push(statuses)
      return {}
    }
    const other = { id: 'key-2', name: 'Codex', state: {} as AgentState }
    await Promise.all([call('dev_start', { package: 'com.example.todo', goal: 'One' }), callTool('dev_start', { package: 'com.example.notes', goal: 'Two' }, other, deps)])
    // The first run took the screen before the second start read the phone's state.
    expect(seen[0]).toBe(1)
  })

  test('dev_status lists the other runs under way, and a dropped run is left out', async () => {
    const { phone, deps, call, tick } = setup({}, 'key-1')
    phone.acts = ['fresh']
    phone.handlers['dev.status'] = () => ({ on: true, apps: ['com.example.todo'], versions: { 'com.example.todo': { versionName: '2.0', versionCode: 20 } }, shell: { state: 'off' }, display: { state: 'off' } })
    const other = { id: 'key-2', name: 'Codex', state: {} as AgentState }
    await callTool('dev_start', { package: 'com.example.todo', goal: 'One' }, other, deps)
    const status = textOf(await call('dev_status'))
    expect(status).toContain('Test apps: com.example.todo 2.0 (20).')
    expect(status).toContain("- com.example.todo 2.0 (20): Codex, the phone's own screen, started under a minute ago")
    tick(16 * 60_000)
    expect(textOf(await call('dev_status'))).toContain('No other agent is testing now.')
  })
})

describe('Dev Mode accessibility check', () => {
  const ISSUES = [
    { i: 4, rule: 'no_label', text: 'ImageButton "overflow" can be pressed but has nothing for a screen reader to say. Give it a content description or text.' },
    { i: 4, rule: 'small_target', text: 'ImageButton "overflow" is 32 × 32 dp; a tap target needs at least 48 × 48 dp.' },
    { rule: 'image_no_description', text: 'ImageView "logo" has no description. Give it one, or mark it as decorative so screen readers skip it.' },
  ]
  const inspect = (issues: Record<string, unknown>[] = ISSUES, extra: Record<string, unknown> = {}) => () => ({ pkg: 'com.example.todo', app: 'Todo', activity: 'SignInActivity', w: 1080, h: 2400, density: 2.625, nodes: [], issues, ...extra })

  test('lists each issue with its read_screen number, and works outside a run', async () => {
    const { phone, call } = setup()
    phone.features = [...phone.features, 'devInspect']
    phone.handlers['dev.inspect'] = inspect()
    const text = textOf(await call('check_accessibility'))
    expect(text).toBe(
      [
        'Todo (com.example.todo), SignInActivity: 3 issues.',
        '- [4] No label: ImageButton "overflow" can be pressed but has nothing for a screen reader to say. Give it a content description or text.',
        '- [4] Small tap target: ImageButton "overflow" is 32 × 32 dp; a tap target needs at least 48 × 48 dp.',
        '- Image without description: ImageView "logo" has no description. Give it one, or mark it as decorative so screen readers skip it.',
        "Numbers are the elements read_screen lists for this screen; call read_screen before acting on one. An issue with none is on a view read_screen leaves out.",
        'Contrast is not checked.',
      ].join('\n'),
    )
    // Asked as the agent, so Stop ends it and its session's limits hold.
    expect(phone.last('dev.inspect')?.params).toMatchObject({ agent: 'Claude Code' })
    expect(phone.last('dev.inspect')?.params.test_display).toBeUndefined()
  })

  test('a clean screen, a cut one and web content say so', async () => {
    const { phone, call } = setup()
    phone.features = [...phone.features, 'devInspect']
    phone.handlers['dev.inspect'] = inspect([], { cut: true, web: true, activity: undefined })
    const text = textOf(await call('check_accessibility'))
    expect(text).toStartWith('Todo (com.example.todo): no issues found.')
    expect(text).toContain('Only the first 6000 views were checked.')
    expect(text).toContain('Web content may be incomplete')
  })

  test("an older phone is told to update, and dev_finish's report has no Accessibility section unless it was called", async () => {
    const { phone, call, root } = setup()
    const old = await call('check_accessibility')
    expect(old.isError).toBe(true)
    expect(textOf(old)).toBe('CalmOS on Pixel 9 is too old for the accessibility check. Ask the person to update it.')
    expect(phone.last('dev.inspect')).toBeUndefined()
    await call('dev_start', { package: 'com.example.todo' })
    const done = textOf(await call('dev_finish', { verdict: 'pass', summary: 'Fine.' }))
    const md = readFileSync(done.match(/Report: (.+)/)?.[1] ?? join(root, 'none'), 'utf8')
    expect(md).not.toContain('## Accessibility')
  })

  test("in a run it acts on the run's test display, and dev_finish lists each screen's unique issues", async () => {
    const { phone, call } = setup()
    phone.features = [...phone.features, 'devInspect']
    phone.handlers['dev.status'] = () => ({ on: true, apps: ['com.example.todo'], shell: { state: 'connected' }, display: { state: 'ready' } })
    phone.handlers['dev.display'] = (p) => (p.op === 'open' ? { id: 4, w: 1080, h: 2400, launched: true, tree: true, shown: true } : {})
    let screen = 'SignInActivity'
    phone.handlers['dev.inspect'] = () => inspect(screen === 'SignInActivity' ? ISSUES : [], { activity: screen })()
    await call('dev_start', { package: 'com.example.todo', goal: 'Sign in' })
    const first = textOf(await call('check_accessibility'))
    expect(first).toContain("dev_finish's report lists every issue found.")
    expect(phone.last('dev.inspect')?.params).toMatchObject({ test_display: 4, agent: 'Claude Code' })
    // The same screen again counts each issue once.
    await call('check_accessibility')
    screen = 'HomeActivity'
    await call('check_accessibility')
    const done = textOf(await call('dev_finish', { verdict: 'pass', summary: 'Signs in.' }))
    const md = readFileSync(done.match(/Report: (.+)/)?.[1] ?? '', 'utf8')
    expect(md).toContain('## Accessibility\n\ncheck_accessibility looked 3 times at 2 screens: 3 issues.')
    expect(md).toContain('### Todo (com.example.todo), SignInActivity\n\n- No label: ImageButton "overflow" can be pressed')
    expect(md.match(/- Small tap target: /g)?.length).toBe(1)
    expect(md).toContain('### Todo (com.example.todo), HomeActivity\n\nNo issues found on this screen.')
    const json = JSON.parse(readFileSync(done.match(/Data: (.+)/)?.[1] ?? '', 'utf8'))
    expect(json.accessibility.checks).toBe(3)
    expect(json.accessibility.screens[0].issues).toHaveLength(3)
  })

  test('the issues the phone sends are kept to what is well formed', () => {
    expect(parseA11yIssues([{ i: 2, rule: 'no_label', text: 'x' }, { rule: 'small_target', text: 'y' }, { i: 1.5, rule: 'r', text: 't' }, { rule: '', text: 'z' }, 'bad'])).toEqual([
      { i: 2, rule: 'no_label', text: 'x' },
      { rule: 'small_target', text: 'y' },
      { rule: 'r', text: 't' },
    ])
  })

  test('record "steps" makes the step film at dev_finish, which report.json names; a passing run without record gets none', async () => {
    const { phone, call } = setup()
    phone.handlers['agent.screenshot'] = () => ({ data: Buffer.from('jpeg').toString('base64'), w: 540, h: 1200 })
    const start = textOf(await call('dev_start', { package: 'com.example.todo', record: 'steps' }))
    expect(start).toContain('dev_finish makes a step film of this run')
    await call('screenshot')
    const done = textOf(await call('dev_finish', { verdict: 'pass', summary: 'Fine.' }))
    // No movie maker in tests, so the film is the flip-book.
    const film = done.match(/Film: (.+) \(1 picture, one per step screenshot\)\./)?.[1]
    expect(film).toEndWith('film.html')
    expect(existsSync(film!)).toBe(true)
    const json = JSON.parse(readFileSync(done.match(/Data: (.+)/)![1]!, 'utf8'))
    expect(json.film).toBe('film.html')
    expect(json.record).toBe('steps')

    await call('dev_start', { package: 'com.example.todo' })
    await call('screenshot')
    const plain = textOf(await call('dev_finish', { verdict: 'pass', summary: 'Fine.' }))
    expect(plain).not.toContain('Film:')
    expect(JSON.parse(readFileSync(plain.match(/Data: (.+)/)![1]!, 'utf8')).film).toBeUndefined()
  })

  test('record "video" falls back to the step film and says so', async () => {
    const { phone, call } = setup()
    phone.handlers['agent.screenshot'] = () => ({ data: Buffer.from('jpeg').toString('base64'), w: 540, h: 1200 })
    expect(textOf(await call('dev_start', { package: 'com.example.todo', record: 'video' }))).toContain("A video of the phone's screen during a run isn't available yet")
    await call('screenshot')
    const done = textOf(await call('dev_finish', { verdict: 'pass', summary: 'Fine.' }))
    expect(done).toContain('Film: ')
    expect(done).toContain('record "video" isn\'t available yet, so this is the step film.')
    // With no screenshots there is nothing to film, and the answer says so.
    await call('dev_start', { package: 'com.example.todo', record: 'steps', launch: false })
    expect(textOf(await call('dev_finish', { verdict: 'pass', summary: 'Fine.' }))).toContain('No film: the run took no screenshots.')
  })

  test("dev_status says the person can record on a phone that lists devRecord", async () => {
    const { phone, call } = setup()
    expect(textOf(await call('dev_status'))).not.toContain('Screen recording:')
    phone.features = [...phone.features, 'devRecord']
    expect(textOf(await call('dev_status'))).toContain("Screen recording: the person can record a test app's screen on the phone")
  })
})
