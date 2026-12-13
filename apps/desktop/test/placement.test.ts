import { expect, test } from 'bun:test'
import { corner, placeFor, PLACES_KEPT, restorable, screensKey, withPlace } from '../src/main/placement'

const laptop = { x: 0, y: 0, width: 1512, height: 982 }
const external = { x: 1512, y: -200, width: 2560, height: 1440 }

test('a window saved on a connected screen opens there again', () => {
  const saved = { x: 2000, y: 100, width: 1080, height: 740 }
  expect(restorable(saved, [laptop, external])).toEqual(saved)
})

test('a window saved on an unplugged screen opens centered instead', () => {
  expect(restorable({ x: 2000, y: 100, width: 1080, height: 740 }, [laptop])).toBeUndefined()
  expect(restorable(undefined, [laptop])).toBeUndefined()
})

test('corner windows sit top right, or bottom right on Windows', () => {
  expect(corner(laptop, 380, 128, false, 16)).toEqual({ x: 1116, y: 16 })
  expect(corner(laptop, 380, 128, true, 16)).toEqual({ x: 1116, y: 838 })
})

test('the same displays give the same key in any order, and another set another key', () => {
  expect(screensKey([laptop, external])).toBe(screensKey([external, laptop]))
  expect(screensKey([laptop])).not.toBe(screensKey([laptop, external]))
})

test('the phone screen comes back where it was left with the same displays', () => {
  const alone = { x: 1100, y: 80, width: 380, height: 760 }
  const docked = { x: 3500, y: 100, width: 420, height: 840 }
  let saved = withPlace({}, screensKey([laptop]), alone)
  saved = withPlace(saved, screensKey([laptop, external]), docked)
  expect(placeFor(saved, screensKey([laptop]), docked, [laptop])).toEqual(alone)
  expect(placeFor(saved, screensKey([laptop, external]), alone, [laptop, external])).toEqual(docked)
})

test('displays never seen before use the last place, while it is on a connected screen', () => {
  const last = { x: 100, y: 80, width: 380, height: 760 }
  expect(placeFor({}, 'new', last, [laptop])).toEqual(last)
  expect(placeFor(undefined, 'new', { x: 3500, y: 100, width: 420, height: 840 }, [laptop])).toBeUndefined()
  expect(placeFor({ new: 'junk' }, 'new', last, [laptop])).toEqual(last)
})

test('a new place replaces the old one for its displays, and only the latest few are kept', () => {
  const a = { x: 1, y: 2, width: 3, height: 4 }
  const b = { x: 5, y: 6, width: 7, height: 8 }
  expect(withPlace(withPlace({}, 'k', a), 'k', b)).toEqual({ k: b })
  let saved: Record<string, typeof a> = {}
  for (let i = 0; i < PLACES_KEPT + 3; i++) saved = withPlace(saved, `k${i}`, a)
  expect(Object.keys(saved)).toHaveLength(PLACES_KEPT)
  expect(saved.k0).toBeUndefined()
  expect(saved[`k${PLACES_KEPT + 2}`]).toEqual(a)
  expect(withPlace({ bad: 'junk' }, 'k', a)).toEqual({ k: a })
})
