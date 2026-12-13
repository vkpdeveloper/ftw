import { expect, test } from 'bun:test'
import { focusedPhoneId, PAIR_HELP_AFTER_MS, pairChecklist, pairHelpDue, phoneChoices } from '../src/shared/pairing'

test('the checklist waits 20 seconds of finding nothing', () => {
  expect(pairHelpDue(0, PAIR_HELP_AFTER_MS - 1, 0)).toBe(false)
  expect(pairHelpDue(0, PAIR_HELP_AFTER_MS, 0)).toBe(true)
  expect(pairHelpDue(0, PAIR_HELP_AFTER_MS * 3, 1)).toBe(false)
})

test('only the Mac checklist offers Local Network settings', () => {
  const mac = pairChecklist('darwin', 'Plug it in')
  expect(mac.filter((c) => c.action === 'localNetwork')).toHaveLength(1)
  expect(mac.at(-1)).toEqual({ title: 'Or plug the phone in with a USB cable', sub: 'Plug it in' })
  for (const os of ['linux', 'win32'] as const) expect(pairChecklist(os).some((c) => c.action)).toBe(false)
})

const phones = [
  { id: 'a', connected: false, lastSeen: 300 },
  { id: 'b', connected: true, lastSeen: 100 },
  { id: 'c', connected: true, lastSeen: 200 },
]

test('with no choice, the connected phone seen last is used', () => {
  expect(focusedPhoneId(phones, undefined)).toBe('c')
  expect(focusedPhoneId(phones, '')).toBe('c')
  expect(focusedPhoneId(phones.map((p) => ({ ...p, connected: false })), '')).toBe('a')
  expect(focusedPhoneId([], '')).toBeNull()
})

test('the chosen phone wins, even while away, until it is unpaired', () => {
  expect(focusedPhoneId(phones, 'b')).toBe('b')
  expect(focusedPhoneId(phones, 'a')).toBe('a')
  expect(focusedPhoneId(phones, 'gone')).toBe('c')
})

test('the Phone menu shows only with several phones, the one in use ticked', () => {
  const named = [
    { id: 'a', name: 'Pixel 9', connected: true },
    { id: 'b', name: 'Work phone', connected: false },
  ]
  expect(phoneChoices(named.slice(0, 1), 'a')).toEqual([])
  expect(phoneChoices(named, 'b')).toEqual([
    { id: 'a', label: 'Pixel 9', checked: false },
    { id: 'b', label: 'Work phone, away', checked: true },
  ])
})
