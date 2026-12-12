import { expect, test } from 'bun:test'
import { hiddenNote, mirrorVeil } from '../src/shared/screenstate'

test('a screen that shows needs no note', () => {
  expect(hiddenNote({ shown: true })).toBeNull()
  expect(hiddenNote({ shown: true, reason: 'off' })).toBeNull()
})

test('a message with no clear shown: false is not taken as hidden', () => {
  expect(hiddenNote({})).toBeNull()
  expect(hiddenNote({ shown: 'no' })).toBeNull()
  expect(hiddenNote(null)).toBeNull()
  expect(hiddenNote('off')).toBeNull()
})

test('each reason the phone sends has its own line', () => {
  expect(hiddenNote({ shown: false, reason: 'off' })).toEqual({ title: "The phone's screen is off", line: 'Wake it on the phone to see it here.', icon: 'off' })
  expect(hiddenNote({ shown: false, reason: 'app_lock' })?.line).toBe('App lock is open on the phone. Unlock the app there.')
  expect(hiddenNote({ shown: false, reason: 'one_app' })?.line).toBe('Only one app is being shared. Share the entire screen to see everything.')
})

test('a reason this computer does not know still says the screen is hidden', () => {
  expect(hiddenNote({ shown: false, reason: 'something_new' })).toEqual({ title: "This screen can't be shown", icon: 'hidden' })
  expect(hiddenNote({ shown: false })).toEqual({ title: "This screen can't be shown", icon: 'hidden' })
  expect(hiddenNote({ shown: false, reason: 'toString' })).toEqual({ title: "This screen can't be shown", icon: 'hidden' })
})

test('the notes are short and plain', () => {
  for (const reason of ['off', 'app_lock', 'one_app']) {
    const note = hiddenNote({ shown: false, reason })!
    for (const text of [note.title, note.line ?? '']) {
      expect(text).not.toContain('—')
      expect(text.length).toBeLessThan(80)
    }
  }
})

test('each reason has a picture of its own kind', () => {
  expect(hiddenNote({ shown: false, reason: 'off' })?.icon).toBe('off')
  expect(hiddenNote({ shown: false, reason: 'app_lock' })?.icon).toBe('lock')
  expect(hiddenNote({ shown: false, reason: 'one_app' })?.icon).toBe('hidden')
})

test('the veil is up while waiting, while the phone hides its screen, and once the share is over', () => {
  const off = hiddenNote({ shown: false, reason: 'off' })
  expect(mirrorVeil({ kind: 'asking' }, null)).toMatchObject({ icon: 'phone', waiting: true })
  expect(mirrorVeil({ kind: 'live' }, null)).toBeNull()
  expect(mirrorVeil({ kind: 'live' }, off)).toEqual({ ...off!, waiting: false })
  expect(mirrorVeil({ kind: 'ended', reason: 'stopped' }, null)).toMatchObject({ title: 'Sharing stopped on the phone', icon: 'stopped', waiting: false })
  // Once over, why it ended wins over what the phone last said.
  expect(mirrorVeil({ kind: 'ended', reason: 'denied' }, off)?.title).toBe('The phone said no')
})

test('every veil is short and plain', () => {
  const stages = [{ kind: 'asking' }, { kind: 'ended', reason: 'denied' }, { kind: 'ended', reason: 'failed' }, { kind: 'ended', reason: 'stopped' }] as const
  for (const stage of stages) {
    const veil = mirrorVeil(stage, null)!
    for (const text of [veil.title, veil.line ?? '']) {
      expect(text).not.toContain('—')
      expect(text.length).toBeLessThan(80)
    }
  }
})
