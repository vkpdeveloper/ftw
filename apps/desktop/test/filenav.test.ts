import { describe, expect, test } from 'bun:test'
import { canMoveTo, crumbsOf, folderLabel, goBack, goForward, goTo, startNav, whereLabel, type Place } from '../src/shared/filenav'

const PHONE = '/storage/emulated/0'
const roots = [
  { path: PHONE, name: 'Internal storage', free: 1, total: 2 },
  { path: '/storage/1A2B-3C4D', name: 'SD card', free: 1, total: 2 },
]
const folder = (path: string): Place => ({ kind: 'folder', path })

describe('back and forward', () => {
  test('back goes through where it was, forward returns', () => {
    const nav = goTo(goTo(startNav(folder('/a')), folder('/a/b')), { kind: 'recent' })
    const back = goBack(goBack(nav))
    expect(back.at).toEqual(folder('/a'))
    expect(goForward(goForward(back))).toEqual(nav)
    expect(goBack(back)).toBe(back)
    expect(goForward(nav)).toBe(nav)
  })

  test('going somewhere new drops what was ahead; going nowhere new changes nothing', () => {
    const nav = goBack(goTo(startNav(folder('/a')), folder('/b')))
    expect(goTo(nav, folder('/a'))).toBe(nav)
    expect(goTo(nav, folder('/c')).forward).toEqual([])
    // The same folder's storage use is another place.
    expect(goTo(nav, { kind: 'usage', path: '/a' }).back).toEqual([folder('/a')])
  })
})

describe('names', () => {
  test('crumbs start at the storage', () => {
    expect(crumbsOf(roots, PHONE)).toEqual([{ name: 'Internal storage', path: PHONE }])
    expect(crumbsOf(roots, `${PHONE}/DCIM/Camera`).map((c) => c.name)).toEqual(['Internal storage', 'DCIM', 'Camera'])
    expect(crumbsOf(roots, '/storage/1A2B-3C4D/Music').at(-1)).toEqual({ name: 'Music', path: '/storage/1A2B-3C4D/Music' })
    expect(folderLabel(roots, PHONE)).toBe('Internal storage')
  })

  test('where a file sits leaves the phone storage out unless it is all there is', () => {
    expect(whereLabel(roots, `${PHONE}/Download/Trips/a.jpg`)).toBe('Download / Trips')
    expect(whereLabel(roots, `${PHONE}/a.jpg`)).toBe('Internal storage')
    expect(whereLabel(roots, '/storage/1A2B-3C4D/Music/a.mp3')).toBe('SD card / Music')
  })
})

describe('what may move where', () => {
  const dir = (path: string) => ({ path, dir: true })
  const file = (path: string) => ({ path, dir: false })
  test('never into itself, below itself, or where it is already', () => {
    expect(canMoveTo([dir('/s/a')], '/s/a')).toBe(false)
    expect(canMoveTo([dir('/s/a')], '/s/a/b/c')).toBe(false)
    expect(canMoveTo([dir('/s/a')], '/s/ab')).toBe(true)
    expect(canMoveTo([file('/s/x'), file('/s/y')], '/s')).toBe(false)
    expect(canMoveTo([file('/s/x'), file('/s/d/y')], '/s')).toBe(true)
    expect(canMoveTo([], '/s')).toBe(false)
  })
})
