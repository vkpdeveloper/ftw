import { describe, expect, test } from 'bun:test'
import { CONNECTING, hiddenNote, mirrorCover, offersTryAgain, offersUnlock, shownNote, UNLOCK_LABEL, TRY_AGAIN_LABEL, tryAgainLabel, type MirrorStage } from '../src/shared/screenstate'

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
  expect(mirrorCover({ kind: 'ended', reason: 'failed' }, null, false)).toMatchObject({
    kind: 'note',
    note: { title: 'The phone could not share its screen', line: 'Make sure CalmOS on the phone is up to date, then try again.' },
  })
  // Once over, why it ended wins over what the phone last said.
  expect(mirrorCover({ kind: 'ended', reason: 'denied' }, off, true)).toMatchObject({ kind: 'note', note: { title: 'Sharing was turned down on the phone' } })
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

describe('shownNote', () => {
  const oneApp = hiddenNote({ shown: false, reason: 'one_app' })
  const content = { black: false, held: false }
  const black = { black: true, held: false }
  const heldBlack = { black: true, held: true }

  test('one app out of sight covers the picture only once it is black', () => {
    expect(shownNote(oneApp, black)).toBe(oneApp)
    // Some phones send it during a share of the entire screen as a notification drops down: the picture still shows.
    expect(shownNote(oneApp, content)).toBeNull()
    expect(mirrorCover({ kind: 'live' }, shownNote(oneApp, content), true)).toBeNull()
  })

  test('a kept picture standing in for a black one keeps one app from covering it', () => {
    expect(shownNote(oneApp, heldBlack)).toBeNull()
  })

  test('the other reasons cover the picture whatever it shows', () => {
    for (const reason of ['off', 'app_lock', 'something_new']) {
      const note = hiddenNote({ shown: false, reason })
      for (const picture of [content, black, heldBlack]) expect(shownNote(note, picture)).toBe(note)
    }
    expect(shownNote(hiddenNote({ shown: false }), content)).not.toBeNull()
  })

  test('nothing from the phone, nothing to show', () => {
    expect(shownNote(null, black)).toBeNull()
    expect(shownNote(hiddenNote({ shown: true, reason: 'one_app' }), black)).toBeNull()
  })
})

describe('try again', () => {
  test('a share the phone turned down or could not start can be asked for again', () => {
    expect(offersTryAgain({ kind: 'ended', reason: 'denied' })).toBe(true)
    expect(offersTryAgain({ kind: 'ended', reason: 'failed' })).toBe(true)
  })

  test('a share stopped on the phone can be shared again', () => {
    expect(offersTryAgain({ kind: 'ended', reason: 'stopped' })).toBe(true)
    expect(tryAgainLabel({ kind: 'ended', reason: 'stopped' })).toBe('Share again')
    expect(tryAgainLabel({ kind: 'ended', reason: 'denied' })).toBe('Try again')
    expect(tryAgainLabel({ kind: 'ended', reason: 'failed' })).toBe('Try again')
  })

  test('a share that is not over offers nothing', () => {
    const stages: MirrorStage[] = [{ kind: 'asking' }, { kind: 'live' }, { kind: 'reconnecting' }]
    for (const stage of stages) expect(offersTryAgain(stage)).toBe(false)
  })

  test('asking again goes back to the connecting screen that says to allow sharing', () => {
    expect(mirrorCover({ kind: 'asking' }, null, false)).toEqual({ kind: 'connecting', asking: true })
    expect(CONNECTING.hint).toBe('Allow screen sharing on the phone if it asks.')
  })

  test('the button is short, plain and in sentence case', () => {
    expect(TRY_AGAIN_LABEL).toBe('Try again')
    expect(TRY_AGAIN_LABEL).not.toContain('\u2014')
  })
})

describe('Unlock over a screen that is off', () => {
  const live: MirrorStage = { kind: 'live' }
  const off = hiddenNote({ shown: false, reason: 'off' })

  test('shows while the phone screen is off and the phone can turn it on', () => {
    expect(offersUnlock(off, live, true)).toBe(true)
    expect(UNLOCK_LABEL).toBe('Unlock')
  })

  test('not for a phone that cannot turn its screen on, or for other notes', () => {
    expect(offersUnlock(off, live, false)).toBe(false)
    expect(offersUnlock(hiddenNote({ shown: false, reason: 'app_lock' }), live, true)).toBe(false)
    expect(offersUnlock(null, live, true)).toBe(false)
  })

  test('not while the share is asking, reconnecting or over', () => {
    expect(offersUnlock(off, { kind: 'asking' }, true)).toBe(false)
    expect(offersUnlock(off, { kind: 'reconnecting' }, true)).toBe(false)
    expect(offersUnlock(off, { kind: 'ended', reason: 'stopped' }, true)).toBe(false)
  })
})
