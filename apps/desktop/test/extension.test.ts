import { expect, test } from 'bun:test'
import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { createContext, runInContext } from 'node:vm'

/** The extension's background script, run against a stand-in for Chrome's APIs that counts rule rewrites. */
function load() {
  const counts = { rules: 0, storage: 0 }
  const listener = { addListener: () => {} }
  const chrome = {
    storage: { local: { get: async () => ({ token: '' }), set: async (v: object) => void ('deep' in v && counts.storage++) }, onChanged: listener },
    declarativeNetRequest: { getDynamicRules: async () => [], updateDynamicRules: async () => void counts.rules++ },
    alarms: { clear: async () => true, create: () => {}, onAlarm: listener },
    runtime: { onInstalled: listener, onStartup: listener },
    contextMenus: { onClicked: listener, removeAll: () => {}, create: () => {} },
  }
  const context = createContext({ chrome, WebSocket: class {}, setInterval, clearInterval, console, Date })
  runInContext(readFileSync(join(import.meta.dir, '../extension/background.js'), 'utf8'), context)
  return { counts, apply: (state: object) => runInContext('apply', context)(state) as Promise<void> }
}

test('the state sent back for each ping rewrites the blocking rules only when it changed', async () => {
  const { counts, apply } = load()
  const state = { type: 'state', active: true, goal: 'Write', endsAt: Date.now() + 60_000, sites: ['youtube.com', 'https://www.x.com/home'] }
  await apply(state)
  await apply({ ...state })
  await apply({ ...state })
  expect(counts.rules).toBe(1)
  expect(counts.storage).toBe(1)
  await apply({ ...state, sites: ['youtube.com'] })
  expect(counts.rules).toBe(2)
  await apply({ active: false })
  await apply({ active: false })
  expect(counts.rules).toBe(3)
})
