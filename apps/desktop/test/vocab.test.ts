import { describe, expect, test } from 'bun:test'
import { readdirSync, readFileSync, statSync } from 'node:fs'
import { join } from 'node:path'
import { WIFI } from '../src/shared/home'

/** Every source file of the app, for checks on the words people read. */
function sources(dir: string): string[] {
  return readdirSync(dir).flatMap((name) => {
    const path = join(dir, name)
    if (statSync(path).isDirectory()) return sources(path)
    return /\.(ts|tsx|html)$/.test(name) ? [path] : []
  })
}

describe('one vocabulary', () => {
  const files = sources(join(import.meta.dir, '..', 'src'))

  test('Wi-Fi has one spelling, with a plain hyphen', () => {
    expect(WIFI).toBe('Wi-Fi')
    const odd = files.filter((path) => readFileSync(path, 'utf8').includes('‑'))
    expect(odd).toEqual([])
  })

  test('the app speaks of CalmOS, not ftw, in what people read', async () => {
    const { diagnosticsText, radioLine } = await import('../src/shared/diagnostics')
    expect(radioLine({ nudge: true, wifiLock: ['lowLatency'], inFront: false })).not.toContain('ftw')
    expect(diagnosticsText([], 'no')).toContain('an older CalmOS')
  })
})
