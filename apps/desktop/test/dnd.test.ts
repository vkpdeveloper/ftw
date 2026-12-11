import { describe, expect, test } from 'bun:test'
import { heldByPhoneDnd, quietWithPhone } from '../src/main/dnd'

const on = { dnd: true }
const off = { dnd: false }

describe("the phone's Do not disturb", () => {
  test('quiets this computer when synced, and for older phones that do not say', () => {
    expect(quietWithPhone({ ...on, dndSync: true })).toBe(true)
    expect(quietWithPhone(on)).toBe(true)
    expect(quietWithPhone({ ...on, dndSync: false })).toBe(false)
    expect(quietWithPhone({ ...off, dndSync: true })).toBe(false)
    expect(quietWithPhone(null)).toBe(false)
  })

  test('holds every banner while synced, even ones it let through', () => {
    expect(heldByPhoneDnd({ ...on, dndSync: true }, { dndSilenced: false })).toBe(true)
    expect(heldByPhoneDnd(on, {})).toBe(true)
  })

  test('lets every banner through with sync off and Show during Do not disturb on', () => {
    expect(heldByPhoneDnd({ ...on, dndSync: false, dndShow: true }, { dndSilenced: true })).toBe(false)
  })

  test('with both off, holds only what it silenced', () => {
    const device = { ...on, dndSync: false, dndShow: false }
    expect(heldByPhoneDnd(device, { dndSilenced: true })).toBe(true)
    expect(heldByPhoneDnd(device, { dndSilenced: false })).toBe(false)
  })

  test('holds nothing while off', () => {
    expect(heldByPhoneDnd({ ...off, dndSync: true }, { dndSilenced: true })).toBe(false)
    expect(heldByPhoneDnd(undefined, {})).toBe(false)
  })
})
