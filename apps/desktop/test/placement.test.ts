import { expect, test } from 'bun:test'
import { restorable } from '../src/main/placement'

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
