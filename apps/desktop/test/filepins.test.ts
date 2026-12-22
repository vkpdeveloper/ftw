import { expect, test } from 'bun:test'
import { movePins, pinLabels, readPins, startPins, togglePin } from '../src/shared/filepins'

const HOME = '/storage/emulated/0'

test('starts with the four folders every phone has, and an empty list stays empty', () => {
  expect(readPins(null, HOME)).toEqual(startPins(HOME))
  expect(readPins('nonsense', HOME)).toEqual(startPins(HOME))
  expect(readPins('[]', HOME)).toEqual([])
  expect(readPins(JSON.stringify(['/a', 3, 'b', '/a']), HOME)).toEqual(['/a'])
})

test('a folder pins and unpins', () => {
  expect(togglePin(['/a'], '/b')).toEqual(['/a', '/b'])
  expect(togglePin(['/a', '/b'], '/a')).toEqual(['/b'])
})

test('a renamed or moved folder keeps its pin, and so do those inside it', () => {
  const pins = ['/s/Trips', '/s/Trips/Goa', '/s/Trips 2']
  expect(movePins(pins, '/s/Trips', '/s/Old/Trips')).toEqual(['/s/Old/Trips', '/s/Old/Trips/Goa', '/s/Trips 2'])
  expect(movePins(pins, '/s/Music', '/s/x')).toBe(pins)
})

test('two pins of one name say where each is', () => {
  expect(pinLabels(['/s/DCIM/Camera', '/s/Backup/Camera', '/s/Music'])).toEqual([
    { path: '/s/DCIM/Camera', name: 'Camera', inside: 'DCIM' },
    { path: '/s/Backup/Camera', name: 'Camera', inside: 'Backup' },
    { path: '/s/Music', name: 'Music' },
  ])
})
