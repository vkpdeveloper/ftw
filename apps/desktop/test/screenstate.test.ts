import { expect, test } from 'bun:test'
import { hiddenNote } from '../src/shared/screenstate'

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
  expect(hiddenNote({ shown: false, reason: 'off' })).toEqual({ title: "The phone's screen is off", line: 'Wake it on the phone to see it here.' })
  expect(hiddenNote({ shown: false, reason: 'app_lock' })?.line).toBe('App lock is open on the phone. Unlock the app there.')
  expect(hiddenNote({ shown: false, reason: 'one_app' })?.line).toBe('Only one app is being shared. Share the entire screen to see everything.')
})

test('a reason this computer does not know still says the screen is hidden', () => {
  expect(hiddenNote({ shown: false, reason: 'something_new' })).toEqual({ title: "This screen can't be shown" })
  expect(hiddenNote({ shown: false })).toEqual({ title: "This screen can't be shown" })
  expect(hiddenNote({ shown: false, reason: 'toString' })).toEqual({ title: "This screen can't be shown" })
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
