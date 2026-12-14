import { describe, expect, test } from 'bun:test'
import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { lowPowerFromPmset, plainAlways, plainNow } from '../src/shared/plainglass'

const PMSET = `System-wide power settings:
Currently in use:
 standby              1
 Sleep On Power Button 1
 hibernatefile        /var/vm/sleepimage
 powernap             1
 lowpowermode         LOWPOWER
 sleep                1 (sleep prevented by coreaudiod)
`

describe('lowPowerFromPmset', () => {
  test('reads lowpowermode', () => {
    expect(lowPowerFromPmset(PMSET.replace('LOWPOWER', '1'))).toBe(true)
    expect(lowPowerFromPmset(PMSET.replace('LOWPOWER', '0'))).toBe(false)
  })

  test('reads powermode on Macs that also have High Power Mode: 1 is low, 2 is high', () => {
    expect(lowPowerFromPmset(' powermode            1\n')).toBe(true)
    expect(lowPowerFromPmset(' powermode            2\n')).toBe(false)
    expect(lowPowerFromPmset(' powermode            0\n')).toBe(false)
  })

  test('nothing said is off', () => {
    expect(lowPowerFromPmset('')).toBe(false)
    expect(lowPowerFromPmset(' standby 1\n sleep 1\n')).toBe(false)
  })
})

describe('plain glass', () => {
  test('every window draws plainly in Low Power Mode or with Reduce transparency', () => {
    expect(plainAlways({ lowPower: false, reducedTransparency: false })).toBe(false)
    expect(plainAlways({ lowPower: true, reducedTransparency: false })).toBe(true)
    expect(plainAlways({ lowPower: false, reducedTransparency: true })).toBe(true)
  })

  test('a window in front keeps the glass; in the background or out of sight it goes plain', () => {
    expect(plainNow({ plain: false, focused: true, visible: true })).toBe(false)
    expect(plainNow({ plain: false, focused: false, visible: true })).toBe(true)
    expect(plainNow({ plain: false, focused: true, visible: false })).toBe(true)
    expect(plainNow({ plain: true, focused: true, visible: true })).toBe(true)
  })
})

describe('styles', () => {
  const css = readFileSync(join(import.meta.dir, '../src/renderer/styles.css'), 'utf8')

  test('controls carry no blur of their own; only panels and the dock do', () => {
    const control = /@utility glass \{([^}]*)\}/.exec(css)?.[1] ?? ''
    expect(control).not.toContain('backdrop-filter')
    expect(css.match(/^\s*backdrop-filter:/gm)?.length).toBe(2)
  })

  test('plain glass turns every blur off', () => {
    const plain = /:root\[data-look='liquid'\]\[data-glass='plain'\] \{([^}]*)\}/.exec(css)?.[1] ?? ''
    expect(plain).toContain('--glass-blur: none')
    expect(plain).toContain('--glass-blur-dock: none')
  })
})
