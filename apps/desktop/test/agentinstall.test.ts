import { describe, expect, test } from 'bun:test'
import { chmodSync, mkdirSync, mkdtempSync, readFileSync, rmSync, statSync, symlinkSync, writeFileSync, existsSync, lstatSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import {
  agentApp,
  AGENT_APPS,
  cliSteps,
  codexBlock,
  configCandidates,
  configLabel,
  crushLine,
  isAgentAppId,
  serverEntry,
  setupCommand,
  setupPrompt,
  setupSnippet,
  shellQuote,
  type AgentAppId,
} from '../src/shared/agentapps'
import { getAt, hasAt, parseJsonc, removeAt, setAt } from '../src/main/mcp/jsonc'
import { BlockError, tomlHas, tomlRemove, tomlUpsert, yamlHas, yamlRemove, yamlUpsert } from '../src/main/mcp/textblocks'
import { detectApps, findBin, hasEntry, redact, searchDirs, withEntry, withoutEntry, type AgentCtx, type DetectFs } from '../src/main/mcp/agentconfig'
import { editFile, installAgentApp, realFs, uninstallAgentApp, type Runner } from '../src/main/mcp/agentinstall'
import { cleanAgents, makeAgent } from '../src/main/mcp/auth'

const URL = 'http://127.0.0.1:47813/mcp'
const TOKEN = 'calmos_abcDEF123_-xyz'
const AUTH = { Authorization: `Bearer ${TOKEN}` }

describe('agent catalog', () => {
  test('every agent has a name, docs, and an install route that fits its settings', () => {
    for (const app of AGENT_APPS) {
      expect(app.name.length).toBeGreaterThan(0)
      expect(app.docs.startsWith('https://')).toBe(true)
      if (app.install !== 'none') expect(app.config).toBeDefined()
      if (app.install === 'cli') expect(cliSteps(app.id, URL, TOKEN)).not.toBeNull()
      expect(isAgentAppId(app.id)).toBe(true)
    }
    expect(isAgentAppId('../../etc')).toBe(false)
    expect(isAgentAppId(undefined)).toBe(false)
  })

  test('each JSON agent gets its own documented shape', () => {
    expect(serverEntry('claude', URL, TOKEN)).toEqual({ type: 'http', url: URL, headers: AUTH })
    expect(serverEntry('antigravity', URL, TOKEN)).toEqual({ serverUrl: URL, headers: AUTH })
    expect(serverEntry('opencode', URL, TOKEN)).toEqual({ type: 'remote', url: URL, oauth: false, headers: AUTH })
    expect(serverEntry('windsurf', URL, TOKEN)).toEqual({ url: URL, transport: 'http', headers: AUTH })
    expect(serverEntry('cline', URL, TOKEN)).toEqual({ type: 'streamableHttp', url: URL, headers: AUTH, disabled: false })
    expect(serverEntry('cursor', URL, TOKEN)).toEqual({ url: URL, headers: AUTH })
    expect(serverEntry('copilot', URL, TOKEN)).toEqual({ type: 'http', url: URL, headers: AUTH, tools: ['*'] })
    expect(serverEntry('droid', URL, TOKEN)).toEqual({ type: 'http', url: URL, headers: AUTH, oauth: false })
    expect(serverEntry('pi', URL, TOKEN)).toEqual({ url: URL, headers: AUTH })
    expect(codexBlock(URL, TOKEN)).toBe(`[mcp_servers.calmos]\nurl = "${URL}"\nhttp_headers = { "Authorization" = "Bearer ${TOKEN}" }\n`)
  })

  test('settings files per platform, with CODEX_HOME and opencode.jsonc first', () => {
    const codex = agentApp('codex').config!
    expect(configCandidates(codex, { home: '/Users/me', platform: 'darwin' })).toEqual(['/Users/me/.codex/config.toml'])
    expect(configCandidates(codex, { home: '/Users/me', platform: 'darwin', env: { CODEX_HOME: '/data/codex/' } })).toEqual(['/data/codex/config.toml'])
    expect(configCandidates(codex, { home: '/Users/me', platform: 'darwin', env: { CODEX_HOME: 'relative' } })).toEqual(['/Users/me/.codex/config.toml'])
    expect(configCandidates(agentApp('opencode').config!, { home: '/home/me', platform: 'linux' })).toEqual([
      '/home/me/.config/opencode/opencode.jsonc',
      '/home/me/.config/opencode/opencode.json',
    ])
    expect(configCandidates(agentApp('zed').config!, { home: 'C:\\Users\\me', appData: 'C:\\Users\\me\\AppData\\Roaming', platform: 'win32' })).toEqual([
      'C:\\Users\\me\\AppData\\Roaming\\Zed\\settings.json',
    ])
    expect(configLabel(agentApp('cursor').config!, 'darwin')).toBe('~/.cursor/mcp.json')
    expect(configLabel(agentApp('zed').config!, 'win32')).toBe('%APPDATA%\\Zed\\settings.json')
    expect(configLabel(agentApp('antigravity').config!, 'darwin')).toBe('~/.gemini/config/mcp_config.json')
    expect(configLabel(agentApp('windsurf').config!, 'darwin')).toBe('~/.config/devin/mcp_config.json')
    expect(configLabel(agentApp('windsurf').config!, 'win32')).toBe('%APPDATA%\\devin\\mcp_config.json')
    expect(configLabel(agentApp('pi').config!, 'linux')).toBe('~/.pi/agent/mcp.json')
  })
})

describe('commands and prompts', () => {
  test('shell quoting', () => {
    expect(shellQuote('plain-word_1.2:3/4')).toBe('plain-word_1.2:3/4')
    expect(shellQuote('Authorization: Bearer x')).toBe(`'Authorization: Bearer x'`)
    expect(shellQuote(`it's`)).toBe(`'it'\\''s'`)
    expect(shellQuote('')).toBe(`''`)
    expect(shellQuote('$(rm -rf ~)')).toBe(`'$(rm -rf ~)'`)
  })

  test('Claude Code: one line that removes, then adds for the user, header after the URL', () => {
    expect(setupCommand('claude', URL, TOKEN, 'darwin')).toBe(
      `claude mcp remove calmos --scope user >/dev/null 2>&1; claude mcp add --scope user --transport http calmos ${URL} --header 'Authorization: Bearer ${TOKEN}'`,
    )
    expect(setupCommand('claude', URL, TOKEN, 'win32')).toBe(`claude mcp add --scope user --transport http calmos ${URL} --header "Authorization: Bearer ${TOKEN}"`)
  })

  test('Droid and Cline commands follow their docs', () => {
    expect(setupCommand('droid', URL, TOKEN, 'linux')).toBe(
      `droid mcp remove calmos >/dev/null 2>&1; droid mcp add calmos ${URL} --type http --header 'Authorization: Bearer ${TOKEN}' --no-oauth`,
    )
    expect(setupCommand('cline', URL, TOKEN, 'linux')).toBe(`cline mcp remove calmos >/dev/null 2>&1; cline mcp add calmos ${URL} --transport http --header 'Authorization: Bearer ${TOKEN}' --yes`)
  })

  test('the Codex line appends only when the file has no calmos table, and really does so in sh', async () => {
    const line = setupCommand('codex', URL, TOKEN, 'darwin')!
    expect(line).toContain(`grep -qs '^\\[mcp_servers\\.calmos\\]' ~/.codex/config.toml`)
    expect(setupCommand('codex', URL, TOKEN, 'win32')).toBeNull()
    const home = mkdtempSync(join(tmpdir(), 'calmos-sh-'))
    try {
      mkdirSync(join(home, '.codex'))
      writeFileSync(join(home, '.codex', 'config.toml'), 'model = "x"\n')
      const run = () => Bun.spawnSync(['sh', '-c', line], { env: { HOME: home, PATH: process.env.PATH ?? '/usr/bin:/bin' } })
      expect(run().exitCode).toBe(0)
      const once = readFileSync(join(home, '.codex', 'config.toml'), 'utf8')
      expect(once).toBe(`model = "x"\n\n${codexBlock(URL, TOKEN)}`)
      const second = run()
      expect(second.stdout.toString()).toContain('already in')
      expect(readFileSync(join(home, '.codex', 'config.toml'), 'utf8')).toBe(once)
    } finally {
      rmSync(home, { recursive: true, force: true })
    }
  })

  test('the Crush line goes at the end of crushrc once, and Crush’s shell reads the key back whole', async () => {
    const line = setupCommand('crush', URL, TOKEN, 'darwin')!
    expect(setupCommand('crush', URL, TOKEN, 'win32')).toBeNull()
    const home = mkdtempSync(join(tmpdir(), 'calmos-sh-'))
    try {
      const run = () => Bun.spawnSync(['sh', '-c', line], { env: { HOME: home, PATH: process.env.PATH ?? '/usr/bin:/bin' } })
      expect(run().exitCode).toBe(0)
      const file = join(home, '.config', 'crush', 'crushrc')
      const once = readFileSync(file, 'utf8')
      expect(once).toBe(`${crushLine(URL, TOKEN)}\n`)
      expect(run().stdout.toString()).toContain('already in')
      expect(readFileSync(file, 'utf8')).toBe(once)
      // It holds a key, so only this user can read it (Windows has no Unix file modes).
      const unixModes = process.platform !== 'win32'
      if (unixModes) expect(statSync(file).mode & 0o777).toBe(0o600)
      // A crushrc whose last line has no newline keeps that line whole, and an open one is made private.
      writeFileSync(file, 'export X=1')
      chmodSync(file, 0o644)
      expect(run().stdout.toString()).toContain('Added CalmOS')
      expect(readFileSync(file, 'utf8')).toBe(`export X=1\n${crushLine(URL, TOKEN)}\n`)
      if (unixModes) expect(statSync(file).mode & 0o777).toBe(0o600)
      // When the line can't be written, it doesn't say it was added (root can write anyway, so only as another user).
      if (unixModes && process.getuid?.() !== 0) {
        writeFileSync(file, '')
        chmodSync(file, 0o400)
        const failed = run()
        expect(failed.stdout.toString()).not.toContain('Added CalmOS')
        expect(failed.exitCode).not.toBe(0)
        chmodSync(file, 0o600)
      }
      writeFileSync(file, once)
      // crushrc is run by a shell: the quoted line splits into exactly these words.
      const words = Bun.spawnSync(['sh', '-c', `mcp() { printf '%s\\n' "$@"; }; . ${shellQuote(file)}`]).stdout.toString().trimEnd().split('\n')
      expect(words).toEqual(['add', 'calmos', '--type', 'http', '--url', URL, '--header', 'Authorization', `Bearer ${TOKEN}`])
    } finally {
      rmSync(home, { recursive: true, force: true })
    }
  })

  test('JSON agents have no line, only the file and the snippet', () => {
    expect(setupCommand('cursor', URL, TOKEN, 'darwin')).toBeNull()
    const snippet = setupSnippet('cursor', URL, TOKEN, 'darwin')!
    expect(snippet.file).toBe('~/.cursor/mcp.json')
    expect(JSON.parse(snippet.text)).toEqual({ mcpServers: { calmos: { url: URL, headers: AUTH } } })
    expect(JSON.parse(setupSnippet('amp', URL, TOKEN, 'linux')!.text)).toEqual({ 'amp.mcpServers': { calmos: { url: URL, headers: AUTH } } })
    expect(JSON.parse(setupSnippet('zed', URL, TOKEN, 'linux')!.text)).toEqual({ context_servers: { calmos: { url: URL, headers: AUTH } } })
    expect(setupSnippet('goose', URL, TOKEN, 'linux')!.text).toContain('type: streamable_http')
    expect(JSON.parse(setupSnippet('antigravity', URL, TOKEN, 'darwin')!.text)).toEqual({ mcpServers: { calmos: { serverUrl: URL, headers: AUTH } } })
    expect(setupSnippet('crush', URL, TOKEN, 'linux')).toBeNull()
  })

  test('prompts say what, where, replace, verify and restart, for every agent', () => {
    for (const app of AGENT_APPS) {
      const prompt = setupPrompt(app.id, URL, TOKEN, 'darwin')
      expect(prompt).toContain(URL)
      expect(prompt).toContain(`Authorization: Bearer ${TOKEN}`)
      expect(prompt).toContain('every project')
      expect(prompt).toContain('replace it')
      expect(prompt).toContain('list your MCP servers')
      expect(prompt).toContain('restart')
      expect(prompt).not.toMatch(/ [–—] /)
    }
    expect(setupPrompt('claude', URL, TOKEN, 'darwin')).toContain('claude mcp add --scope user')
    expect(setupPrompt('codex', URL, TOKEN, 'darwin')).toContain('~/.codex/config.toml')
    expect(setupPrompt('pi', URL, TOKEN, 'darwin')).toContain('~/.pi/agent/mcp.json')
    expect(setupPrompt('antigravity', URL, TOKEN, 'darwin')).toContain('~/.gemini/config/mcp_config.json')
    expect(setupPrompt('crush', URL, TOKEN, 'darwin')).toContain(`mcp add calmos --type http --url ${URL} --header Authorization 'Bearer ${TOKEN}'`)
  })
})

describe('JSONC edits', () => {
  test('parses comments and trailing commas, and refuses broken files', () => {
    const root = parseJsonc('// top\n{ /* a */ "a": [1, 2,], "b": {"c": null,}, }')
    expect(root?.kind).toBe('object')
    expect(getAt('{"a":{"b":1}}', ['a', 'b'])).toBe(1)
    expect(parseJsonc('  \n')).toBeNull()
    expect(() => parseJsonc('{"a": }')).toThrow()
    expect(() => parseJsonc('{"a": 1} x')).toThrow()
    expect(() => parseJsonc('{"a": "un')).toThrow()
  })

  test('adds into an existing object and keeps comments, order and indent', () => {
    const text = '{\n    // my servers\n    "mcpServers": {\n        "other": { "url": "https://x" } // keep\n    },\n    "theme": "dark"\n}\n'
    const out = setAt(text, ['mcpServers', 'calmos'], { url: URL })
    expect(out).toBe(
      '{\n    // my servers\n    "mcpServers": {\n        "other": { "url": "https://x" },\n        "calmos": {\n            "url": "http://127.0.0.1:47813/mcp"\n        } // keep\n    },\n    "theme": "dark"\n}\n',
    )
    expect(getAt(out, ['mcpServers', 'other'])).toEqual({ url: 'https://x' })
    expect(getAt(out, ['theme'])).toBe('dark')
  })

  test('replaces an existing entry in place, idempotently', () => {
    const first = setAt('{\n  "a": 1\n}\n', ['mcpServers', 'calmos'], { url: 'old' })
    const second = setAt(first, ['mcpServers', 'calmos'], { url: URL })
    expect(getAt(second, ['mcpServers', 'calmos'])).toEqual({ url: URL })
    expect(setAt(second, ['mcpServers', 'calmos'], { url: URL })).toBe(second)
    expect(second.match(/calmos/g)?.length).toBe(1)
  })

  test('empty, missing and comment only objects', () => {
    expect(setAt('', ['mcpServers', 'calmos'], { a: 1 })).toBe('{\n  "mcpServers": {\n    "calmos": {\n      "a": 1\n    }\n  }\n}\n')
    expect(JSON.parse(setAt('{}', ['x', 'y'], 1))).toEqual({ x: { y: 1 } })
    const commented = setAt('{\n  "mcpServers": { // none yet\n  }\n}', ['mcpServers', 'calmos'], 1)
    expect(commented).toContain('// none yet')
    expect(getAt(commented, ['mcpServers', 'calmos'])).toBe(1)
    expect(JSON.parse(setAt('{"mcpServers": null}', ['mcpServers', 'calmos'], 1))).toEqual({ mcpServers: { calmos: 1 } })
    expect(() => setAt('[1]', ['a'], 1)).toThrow()
  })

  test('strings, numbers and nesting of every kind: what is set is what parses back', () => {
    expect(setAt('{"a": "x"}', ['b'], 1)).toBe('{"a": "x",\n  "b": 1}')
    expect(setAt('{"a": "x"}', ['a'], 'y')).toBe('{"a": "y"}')
    expect(removeAt('{"a": "x", "b": "y"}', ['b'])).toBe('{"a": "x"}')
    let seed = 7
    const rand = (n: number) => {
      seed = (seed * 1103515245 + 12345) % 2147483648
      return seed % n
    }
    const leaf = (): unknown => [() => 'str "q" \\ ' + rand(9), () => rand(1000) - 500, () => true, () => null, () => [rand(3), 'x'], () => ({})][rand(6)]()
    const tree = (depth: number): Record<string, unknown> => {
      const out: Record<string, unknown> = {}
      for (let k = rand(4); k > 0; k--) out[`k${rand(5)}`] = depth > 0 && rand(2) ? tree(depth - 1) : leaf()
      return out
    }
    for (let round = 0; round < 300; round++) {
      const base = tree(3)
      const text = rand(2) ? JSON.stringify(base, null, rand(2) ? 2 : '\t') : JSON.stringify(base)
      const path = rand(2) ? ['mcpServers', 'calmos'] : [`k${rand(5)}`, 'calmos']
      const value = { url: URL, headers: AUTH, n: round }
      const set = setAt(text, path, value)
      const expected = structuredClone(base)
      let at: Record<string, unknown> = expected
      for (const key of path.slice(0, -1)) {
        const next = at[key]
        at = at[key] = next !== null && typeof next === 'object' && !Array.isArray(next) ? (next as Record<string, unknown>) : {}
      }
      at[path[path.length - 1]] = value
      expect(JSON.parse(set)).toEqual(expected)
      const removed = removeAt(set, path)
      delete at[path[path.length - 1]]
      expect(JSON.parse(removed)).toEqual(expected)
    }
  })

  test('tabs and CRLF are kept', () => {
    const out = setAt('{\r\n\t"a": 1\r\n}\r\n', ['b'], { c: 2 })
    expect(out).toBe('{\r\n\t"a": 1,\r\n\t"b": {\r\n\t\t"c": 2\r\n\t}\r\n}\r\n')
  })

  test('removal takes the line and the right comma', () => {
    const text = '{\n  "mcpServers": {\n    "a": 1,\n    "calmos": {\n      "url": "x"\n    }\n  }\n}\n'
    expect(removeAt(text, ['mcpServers', 'calmos'])).toBe('{\n  "mcpServers": {\n    "a": 1\n  }\n}\n')
    const middle = '{\n  "a": 1,\n  "calmos": 2,\n  "b": 3\n}'
    expect(removeAt(middle, ['calmos'])).toBe('{\n  "a": 1,\n  "b": 3\n}')
    expect(removeAt('{"a":1,"calmos":2}', ['calmos'])).toBe('{"a":1}')
    expect(removeAt('{"calmos":2,"a":1}', ['calmos'])).toBe('{"a":1}')
    expect(removeAt('{"calmos":2}', ['calmos'])).toBe('{}')
    expect(removeAt('{\n  "a": 1,\n  "calmos": 2,\n}', ['calmos'])).toBe('{\n  "a": 1,\n}')
    expect(removeAt('{"calmos":1,"x":2,"calmos":3}', ['calmos'])).toBe('{"x":2}')
    expect(removeAt(text, ['nope', 'calmos'])).toBe(text)
    expect(hasAt(text, ['mcpServers', 'calmos'])).toBe(true)
  })
})

describe('TOML block', () => {
  const block = codexBlock(URL, TOKEN)
  test('appends after everything else and replaces its own table, sub tables included', () => {
    const text = 'model = "o3"\n\n[mcp_servers.other]\nurl = "https://o"\n\n[mcp_servers.calmos]\nurl = "old"\n\n[mcp_servers.calmos.env]\nA = "b"\n\n[profiles.fast]\nmodel = "x"\n'
    const out = tomlUpsert(text, 'calmos', block)
    expect(out).toBe(`model = "o3"\n\n[mcp_servers.other]\nurl = "https://o"\n\n[profiles.fast]\nmodel = "x"\n\n${block}`)
    expect(tomlUpsert(out, 'calmos', block)).toBe(out)
    expect(tomlHas(out, 'calmos')).toBe(true)
    expect(tomlRemove(out, 'calmos')).toBe('model = "o3"\n\n[mcp_servers.other]\nurl = "https://o"\n\n[profiles.fast]\nmodel = "x"\n')
  })

  test('an empty file and quoted names', () => {
    expect(tomlUpsert('', 'calmos', block)).toBe(block)
    expect(tomlHas('[mcp_servers."calmos"]\nurl = "x"\n', 'calmos')).toBe(true)
    expect(tomlRemove('a = 1\n[ mcp_servers . "calmos" ]\nurl = "x"\n', 'calmos')).toBe('a = 1\n')
    expect(tomlHas('[mcp_servers.calmosx]\n', 'calmos')).toBe(false)
  })

  test('forms a line edit cannot take apart are refused', () => {
    expect(() => tomlUpsert('mcp_servers.calmos.url = "x"\n', 'calmos', block)).toThrow(BlockError)
    expect(() => tomlUpsert('[mcp_servers]\ncalmos = { url = "x" }\n', 'calmos', block)).toThrow(BlockError)
    expect(() => tomlUpsert('mcp_servers = { }\n', 'calmos', block)).toThrow(BlockError)
    // Another server written inline is fine.
    expect(tomlUpsert('[mcp_servers]\nother = { url = "x" }\n', 'calmos', block)).toContain('[mcp_servers.calmos]')
  })

  test('CRLF files stay CRLF', () => {
    const out = tomlUpsert('a = 1\r\n', 'calmos', block)
    expect(out).toBe('a = 1\r\n\r\n' + block.replace(/\n/g, '\r\n'))
  })
})

describe('YAML block', () => {
  const make = (indent: number) => [`${' '.repeat(indent)}calmos:`, `${' '.repeat(indent * 2)}uri: "${URL}"`]
  test('adds under extensions at the file’s own indent and keeps the rest', () => {
    const text = 'GOOSE_MODEL: x\nextensions:\n    developer:\n        enabled: true\n        type: builtin\n# after\nOTHER: 1\n'
    const out = yamlUpsert(text, 'extensions', 'calmos', make)
    expect(out).toBe(`GOOSE_MODEL: x\nextensions:\n    calmos:\n        uri: "${URL}"\n    developer:\n        enabled: true\n        type: builtin\n# after\nOTHER: 1\n`)
    expect(yamlHas(out, 'extensions', 'calmos')).toBe(true)
    expect(yamlUpsert(out, 'extensions', 'calmos', make)).toBe(out)
    expect(yamlRemove(out, 'extensions', 'calmos')).toBe(text)
  })

  test('no extensions yet, an empty map, and refusals', () => {
    expect(yamlUpsert('A: 1\n', 'extensions', 'calmos', make)).toBe(`A: 1\nextensions:\n  calmos:\n    uri: "${URL}"\n`)
    expect(yamlUpsert('extensions: {}\nA: 1\n', 'extensions', 'calmos', make)).toBe(`extensions:\n  calmos:\n    uri: "${URL}"\nA: 1\n`)
    expect(() => yamlUpsert('extensions: {a: 1}\n', 'extensions', 'calmos', make)).toThrow(BlockError)
    expect(() => yamlUpsert('extensions:\n  - a\n', 'extensions', 'calmos', make)).toThrow(BlockError)
    expect(yamlRemove('A: 1\n', 'extensions', 'calmos')).toBe('A: 1\n')
  })
})

describe('entries per agent', () => {
  test('OpenCode: a V2 file keeps the V2 layout, any other file gets V1', () => {
    const app = agentApp('opencode')
    const entry = { type: 'remote', url: URL, oauth: false, headers: AUTH }
    const v2 = '{\n  "$schema": "https://opencode.ai/config.json",\n  "mcp": {\n    "servers": {\n      "calmos": { "url": "old" },\n      "x": {}\n    }\n  }\n}\n'
    const out = withEntry(app, v2, URL, TOKEN)
    expect(getAt(out, ['mcp', 'servers'])).toEqual({ calmos: entry, x: {} })
    expect(hasAt(out, ['mcp', 'calmos'])).toBe(false)
    expect(hasEntry(app, out)).toBe(true)
    expect(hasEntry(app, withoutEntry(app, out))).toBe(false)
    // A V1 file, or a new one, gets V1; an old V1 calmos is moved, not doubled.
    const v1 = withEntry(app, '{"mcp": {"x": {"type": "local"}}}', URL, TOKEN)
    expect(getAt(v1, ['mcp', 'calmos'])).toEqual(entry)
    expect(hasAt(v1, ['mcp', 'servers'])).toBe(false)
    expect(getAt(withEntry(app, '', URL, TOKEN), ['mcp', 'calmos'])).toEqual(entry)
    const moved = withEntry(app, '{"mcp": {"calmos": {"url": "old"}, "servers": {"x": {}}}}', URL, TOKEN)
    expect(hasAt(moved, ['mcp', 'calmos'])).toBe(false)
    expect(getAt(moved, ['mcp', 'servers', 'calmos'])).toEqual(entry)
    // A V1 server that happens to be called servers isn't the V2 layout.
    expect(getAt(withEntry(app, '{"mcp": {"servers": {"type": "local"}}}', URL, TOKEN), ['mcp', 'calmos'])).toEqual(entry)
  })

  test('every agent with a file: add, add again, remove leaves the other content', () => {
    const starts: Record<string, string> = {
      json: '{\n  "keep": true\n}\n',
      jsonc: '// mine\n{\n  "keep": true, // yes\n}\n',
      toml: 'keep = true\n',
      yaml: 'keep: true\n',
    }
    for (const app of AGENT_APPS) {
      if (!app.config) continue
      const start = starts[app.config.format]
      const once = withEntry(app, start, URL, TOKEN)
      expect(hasEntry(app, once)).toBe(true)
      expect(once).toContain(TOKEN)
      expect(withEntry(app, once, URL, TOKEN)).toBe(once)
      const back = withoutEntry(app, once)
      expect(hasEntry(app, back)).toBe(false)
      expect(back).toContain('keep')
      expect(back).not.toContain(TOKEN)
    }
  })

  test('a key never shows in a message', () => {
    expect(redact(`error: bad header Authorization: Bearer ${TOKEN}`, TOKEN)).toBe('error: bad header Authorization: Bearer …')
  })
})

/** A made-up computer: files with text, folders, and nothing else. */
function fakeFs(files: Record<string, string>, dirs: string[] = []): DetectFs {
  const all = new Set([...Object.keys(files), ...dirs])
  return {
    exists: (path) => all.has(path),
    list: (path) => [...all].filter((p) => p.startsWith(`${path}/`)).map((p) => p.slice(path.length + 1).split('/')[0]),
    read: (path) => files[path] ?? null,
  }
}

describe('detection', () => {
  const ctx: AgentCtx = { home: '/Users/me', platform: 'darwin', env: { PATH: '/usr/bin:/bin' }, etcPaths: ['/opt/x/bin'] }

  test('a GUI app’s short PATH is filled in like a login shell, nvm newest first', () => {
    const fs = fakeFs({}, ['/Users/me/.nvm/versions/node/v18.0.0', '/Users/me/.nvm/versions/node/v22.3.0', '/Users/me/.nvm/versions/node/v9.1.0'])
    const dirs = searchDirs(ctx, fs)
    expect(dirs.slice(0, 3)).toEqual(['/usr/bin', '/bin', '/opt/x/bin'])
    for (const dir of ['/Users/me/.local/bin', '/opt/homebrew/bin', '/usr/local/bin', '/Users/me/.bun/bin', '/Users/me/.npm-global/bin', '/Users/me/.cargo/bin']) expect(dirs).toContain(dir)
    const nvm = dirs.filter((d) => d.includes('.nvm'))
    expect(nvm).toEqual(['/Users/me/.nvm/versions/node/v22.3.0/bin', '/Users/me/.nvm/versions/node/v18.0.0/bin', '/Users/me/.nvm/versions/node/v9.1.0/bin'])
    expect(new Set(dirs).size).toBe(dirs.length)
    expect(searchDirs({ ...ctx, env: { PATH: '.:bin:/ok' } }, fs)).not.toContain('.')
    expect(searchDirs({ ...ctx, env: { PATH: '.:bin:/ok' } }, fs)[0]).toBe('/ok')
  })

  test('finds commands, apps and folders, and which already have CalmOS', () => {
    const fs = fakeFs(
      {
        '/opt/homebrew/bin/codex': '',
        '/Users/me/.nvm/versions/node/v22.3.0/bin/claude': '',
        '/Users/me/.claude.json': JSON.stringify({ mcpServers: { calmos: { type: 'http', url: URL } } }),
        '/Users/me/.cursor/mcp.json': '{"mcpServers": {}}',
        '/Users/me/.config/goose/config.yaml': 'extensions:\n  calmos:\n    type: streamable_http\n',
        '/usr/local/bin/goose': '',
        '/usr/local/bin/pi': '',
      },
      ['/Applications/Zed.app', '/Users/me/Applications/Cursor.app', '/Users/me/.config/goose', '/Users/me/.nvm/versions/node/v22.3.0'],
    )
    const states = Object.fromEntries(detectApps(ctx, fs).map((s) => [s.id, s]))
    expect(states.claude).toEqual({ id: 'claude', found: true, connected: true, via: 'cli' })
    expect(states.codex).toEqual({ id: 'codex', found: true, connected: false, via: 'file' })
    expect(states.cursor).toEqual({ id: 'cursor', found: true, connected: false, via: 'file' })
    expect(states.zed.found).toBe(true)
    expect(states.goose).toEqual({ id: 'goose', found: true, connected: true, via: 'file' })
    // A command called pi isn't enough: it's a common name.
    expect(states.pi).toEqual({ id: 'pi', found: false, connected: false, via: 'file' })
    // Not installed, and no settings file to edit: only the command and the prompt.
    expect(states.cline).toEqual({ id: 'cline', found: false, connected: false, via: null })
    expect(states.opencode.found).toBe(false)
    expect(states.antigravity.found).toBe(false)
    expect('gemini' in states).toBe(false)
  })

  test('finds agents under their new names: Antigravity, Grok Build (Cursor), Devin Desktop (Windsurf), Codex in ChatGPT', () => {
    const fs = fakeFs(
      { '/Users/me/.local/bin/agy': '', '/Users/me/.config/devin/mcp_config.json': JSON.stringify({ mcpServers: { calmos: { url: URL, transport: 'http' } } }) },
      ['/Applications/Grok Build.app', '/Applications/ChatGPT.app', '/Applications/Devin.app'],
    )
    const states = Object.fromEntries(detectApps(ctx, fs).map((s) => [s.id, s]))
    expect(states.antigravity).toEqual({ id: 'antigravity', found: true, connected: false, via: 'file' })
    expect(states.cursor.found).toBe(true)
    expect(states.codex.found).toBe(true)
    expect(states.windsurf).toEqual({ id: 'windsurf', found: true, connected: true, via: 'file' })
    // The old Gemini CLI folder alone isn't Antigravity.
    expect(Object.fromEntries(detectApps(ctx, fakeFs({}, ['/Users/me/.gemini'])).map((s) => [s.id, s.found])).antigravity).toBe(false)
  })

  test('Windows looks for .exe and .cmd and edits files instead of running scripts', () => {
    const win: AgentCtx = { home: 'C:\\Users\\me', platform: 'win32', env: { Path: 'C:\\tools;C:\\npm' }, appData: 'C:\\Users\\me\\AppData\\Roaming' }
    const fs = fakeFs({ 'C:\\npm\\claude.cmd': '', 'C:\\Users\\me\\.claude.json': '{}' })
    expect(findBin('claude', searchDirs(win, fs), win, fs)).toBe('C:\\npm\\claude.cmd')
    expect(detectApps(win, fs).find((s) => s.id === 'claude')).toEqual({ id: 'claude', found: true, connected: false, via: 'file' })
  })
})

describe('install and remove on disk', () => {
  const withHome = async (fn: (home: string, ctx: AgentCtx) => Promise<void>) => {
    const home = mkdtempSync(join(tmpdir(), 'calmos-home-'))
    try {
      await fn(home, { home, platform: 'linux', env: { PATH: '' } })
    } finally {
      rmSync(home, { recursive: true, force: true })
    }
  }
  const noRun: Runner = async () => {
    throw new Error('no commands here')
  }

  test('Grok Build (Cursor): new file made private, then replaced, then removed, with a backup', () =>
    withHome(async (home, ctx) => {
      const deps = { ctx, fs: realFs, run: noRun }
      const file = join(home, '.cursor', 'mcp.json')
      const first = await installAgentApp('cursor', TOKEN, URL, deps)
      expect(first).toEqual({ ok: true, message: 'Added to Grok Build. Restart Grok Build to use it.' })
      expect(JSON.parse(readFileSync(file, 'utf8'))).toEqual({ mcpServers: { calmos: { url: URL, headers: AUTH } } })
      // Windows has no Unix file modes.
      if (process.platform !== 'win32') expect(statSync(file).mode & 0o777).toBe(0o600)
      expect(existsSync(`${file}.calmos.bak`)).toBe(false)
      writeFileSync(file, '{\n  "mcpServers": {\n    "mine": {"url": "https://m"},\n    "calmos": {"url": "old"}\n  }\n}\n')
      await installAgentApp('cursor', 'calmos_new', URL, deps)
      const saved = JSON.parse(readFileSync(file, 'utf8')) as { mcpServers: Record<string, unknown> }
      expect(saved.mcpServers.mine).toEqual({ url: 'https://m' })
      expect(saved.mcpServers.calmos).toEqual({ url: URL, headers: { Authorization: 'Bearer calmos_new' } })
      expect(readFileSync(`${file}.calmos.bak`, 'utf8')).toContain('"old"')
      expect(await uninstallAgentApp('cursor', deps)).toEqual({ ok: true, message: 'Removed from Grok Build.' })
      expect(JSON.parse(readFileSync(file, 'utf8'))).toEqual({ mcpServers: { mine: { url: 'https://m' } } })
      expect(await uninstallAgentApp('cursor', deps)).toEqual({ ok: true, message: 'Grok Build didn’t have CalmOS.' })
    }))

  test('Devin Desktop: Remove also takes CalmOS out of the old Windsurf file, and never writes there', () =>
    withHome(async (home, ctx) => {
      const deps = { ctx, fs: realFs, run: noRun }
      const old = join(home, '.codeium', 'windsurf', 'mcp_config.json')
      mkdirSync(join(home, '.codeium', 'windsurf'), { recursive: true })
      writeFileSync(old, JSON.stringify({ mcpServers: { mine: { serverUrl: 'https://m' }, calmos: { serverUrl: URL, headers: AUTH } } }))
      // Only the old file has it: Remove still takes it out.
      expect(await uninstallAgentApp('windsurf', deps)).toEqual({ ok: true, message: 'Removed from Devin Desktop.' })
      expect(JSON.parse(readFileSync(old, 'utf8'))).toEqual({ mcpServers: { mine: { serverUrl: 'https://m' } } })
      // Install writes only Devin's file; Remove then clears it.
      await installAgentApp('windsurf', TOKEN, URL, deps)
      expect(JSON.parse(readFileSync(old, 'utf8'))).toEqual({ mcpServers: { mine: { serverUrl: 'https://m' } } })
      expect(await uninstallAgentApp('windsurf', deps)).toEqual({ ok: true, message: 'Removed from Devin Desktop.' })
      expect(await uninstallAgentApp('windsurf', deps)).toEqual({ ok: true, message: 'Devin Desktop didn’t have CalmOS.' })
    }))

  test('a broken file is left exactly as it was', () =>
    withHome(async (home, ctx) => {
      mkdirSync(join(home, '.kiro', 'settings'), { recursive: true })
      const file = join(home, '.kiro', 'settings', 'mcp.json')
      writeFileSync(file, '{ "mcpServers": { oops')
      const outcome = await installAgentApp('kiro', TOKEN, URL, { ctx, fs: realFs, run: noRun })
      expect(outcome.ok).toBe(false)
      expect(outcome.message).toContain('~/.kiro/settings/mcp.json')
      expect(outcome.message).not.toContain(TOKEN)
      expect(readFileSync(file, 'utf8')).toBe('{ "mcpServers": { oops')
    }))

  test('a linked settings file is edited where it really lives, the link kept', () =>
    withHome(async (home, ctx) => {
      mkdirSync(join(home, 'dotfiles'))
      mkdirSync(join(home, '.codex'))
      writeFileSync(join(home, 'dotfiles', 'codex.toml'), 'model = "x"\n')
      symlinkSync(join(home, 'dotfiles', 'codex.toml'), join(home, '.codex', 'config.toml'))
      expect((await installAgentApp('codex', TOKEN, URL, { ctx, fs: realFs, run: noRun })).ok).toBe(true)
      expect(lstatSync(join(home, '.codex', 'config.toml')).isSymbolicLink()).toBe(true)
      expect(readFileSync(join(home, 'dotfiles', 'codex.toml'), 'utf8')).toBe(`model = "x"\n\n${codexBlock(URL, TOKEN)}`)
    }))

  // These pretend to be a Linux home (PATH with ':' and files without .cmd), which a Windows runner can't stand in for.
  test.skipIf(process.platform === 'win32')('CLI agents run their own command with arguments as a list, and fall back to the file without it', () =>
    withHome(async (home, ctx) => {
      mkdirSync(join(home, '.local', 'bin'), { recursive: true })
      writeFileSync(join(home, '.local', 'bin', 'claude'), '')
      const calls: Array<{ bin: string; args: string[]; path?: string }> = []
      const run: Runner = async (bin, args, env) => {
        calls.push({ bin, args, path: env.PATH })
        return { code: 0, stdout: '', stderr: '' }
      }
      const outcome = await installAgentApp('claude', TOKEN, URL, { ctx, fs: realFs, run })
      expect(outcome).toEqual({ ok: true, message: 'Added to Claude Code. Start a new Claude Code session to use it.' })
      expect(calls.map((c) => [c.bin, ...c.args])).toEqual([
        [join(home, '.local', 'bin', 'claude'), 'mcp', 'remove', 'calmos', '--scope', 'user'],
        [join(home, '.local', 'bin', 'claude'), 'mcp', 'add', '--scope', 'user', '--transport', 'http', 'calmos', URL, '--header', `Authorization: Bearer ${TOKEN}`],
      ])
      expect(calls[0].path).toContain(join(home, '.local', 'bin'))

      const failing: Runner = async () => ({ code: 1, stdout: '', stderr: `Invalid header Authorization: Bearer ${TOKEN}\nmore` })
      const failed = await installAgentApp('claude', TOKEN, URL, { ctx, fs: realFs, run: failing })
      expect(failed).toEqual({ ok: false, message: 'Claude Code didn’t add it: Invalid header Authorization: Bearer …' })

      // Cline has no command here and no settings file: nothing is made for it.
      const none = await installAgentApp('cline', TOKEN, URL, { ctx, fs: realFs, run: noRun })
      expect(none.ok).toBe(false)
      expect(existsSync(join(home, '.cline'))).toBe(false)
      // With its settings file there, that file is edited instead.
      const settings = join(home, '.cline', 'data', 'settings')
      mkdirSync(settings, { recursive: true })
      writeFileSync(join(settings, 'cline_mcp_settings.json'), '{\n  "mcpServers": {}\n}\n')
      expect((await installAgentApp('cline', TOKEN, URL, { ctx, fs: realFs, run: noRun })).ok).toBe(true)
      expect(getAt(readFileSync(join(settings, 'cline_mcp_settings.json'), 'utf8'), ['mcpServers', 'calmos'])).toEqual({ type: 'streamableHttp', url: URL, headers: AUTH, disabled: false })
    }))

  test('prompt only agents are never written', () =>
    withHome(async (home, ctx) => {
      const outcome = await installAgentApp('crush', TOKEN, URL, { ctx, fs: realFs, run: noRun })
      expect(outcome.ok).toBe(false)
      expect(existsSync(join(home, '.config', 'crush'))).toBe(false)
    }))

  test('editFile writes nothing when nothing changes', () =>
    withHome(async (home) => {
      const file = join(home, 'a.json')
      writeFileSync(file, '{}')
      expect(editFile(file, (t) => t)).toEqual({ changed: false })
      expect(existsSync(`${file}.calmos.bak`)).toBe(false)
    }))
})

describe('agent keys remember their agent', () => {
  test('makeAgent and cleanAgents keep app and installed, and drop unknown ones', () => {
    const { agent } = makeAgent('Codex', 1, 'codex')
    expect(agent.app).toBe('codex')
    expect(makeAgent('X', 1, 'nope' as AgentAppId).agent.app).toBeUndefined()
    const hash = 'a'.repeat(64)
    expect(cleanAgents([{ id: 'a', name: 'Codex', hash, createdAt: 1, app: 'codex', installed: true }])).toEqual([{ id: 'a', name: 'Codex', hash, createdAt: 1, app: 'codex', installed: true }])
    expect(cleanAgents([{ id: 'a', name: 'X', hash, createdAt: 1, app: 'evil', installed: true }])).toEqual([{ id: 'a', name: 'X', hash, createdAt: 1 }])
  })
})
