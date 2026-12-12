import { expect, test } from 'bun:test'
import { CONNECTING, hiddenNote, mirrorCover, type MirrorStage } from '../src/shared/screenstate'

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

test('the connecting screen shows from the first ask until the first picture is drawn', () => {
  expect(mirrorCover({ kind: 'asking' }, null, false)).toEqual({ kind: 'connecting', asking: true })
  // The phone said yes: still connecting, but no longer waiting on the person.
  expect(mirrorCover({ kind: 'live' }, null, false)).toEqual({ kind: 'connecting', asking: false })
  expect(mirrorCover({ kind: 'live' }, null, true)).toBeNull()
})

test('a note covers the screen while the phone hides it and once the share is over', () => {
  const off = hiddenNote({ shown: false, reason: 'off' })!
  expect(mirrorCover({ kind: 'live' }, off, true)).toEqual({ kind: 'note', note: off })
  // Hidden from the start: the phone's reason, not an endless connecting screen.
  expect(mirrorCover({ kind: 'live' }, off, false)).toEqual({ kind: 'note', note: off })
  expect(mirrorCover({ kind: 'ended', reason: 'stopped' }, null, true)).toMatchObject({ kind: 'note', note: { title: 'Sharing stopped on the phone', icon: 'stopped' } })
  expect(mirrorCover({ kind: 'ended', reason: 'failed' }, null, false)).toMatchObject({ kind: 'note', note: { title: 'The phone could not share its screen' } })
  // Once over, why it ended wins over what the phone last said.
  expect(mirrorCover({ kind: 'ended', reason: 'denied' }, off, true)).toMatchObject({ kind: 'note', note: { title: 'The phone said no' } })
})

test('every cover is short and plain', () => {
  const stages: MirrorStage[] = [{ kind: 'ended', reason: 'denied' }, { kind: 'ended', reason: 'failed' }, { kind: 'ended', reason: 'stopped' }]
  const texts = [CONNECTING.lead, CONNECTING.hint, CONNECTING.anyPhone]
  for (const stage of stages) {
    const cover = mirrorCover(stage, null, false)
    if (cover?.kind === 'note') texts.push(cover.note.title, cover.note.line ?? '')
  }
  for (const text of texts) {
    expect(text).not.toContain('—')
    expect(text.length).toBeLessThan(80)
  }
})
