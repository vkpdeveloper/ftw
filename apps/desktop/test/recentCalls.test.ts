import { expect, test } from 'bun:test'
import { addRecent } from '../src/main/recentCalls'

test('a number calls again moves to the top once, keeping its name', () => {
  let list = addRecent([], { number: '+91 98000 00011', name: 'Mom' }, 1)
  list = addRecent(list, { number: '555 0100' }, 2)
  list = addRecent(list, { number: '9800000011' }, 3)
  expect(list).toEqual([
    { number: '9800000011', name: 'Mom', time: 3 },
    { number: '555 0100', time: 2 },
  ])
})

test('only the latest eight stay', () => {
  let list = addRecent([], { number: '1000' }, 0)
  for (let i = 1; i < 12; i++) list = addRecent(list, { number: `${1000 + i}` }, i)
  expect(list).toHaveLength(8)
  expect(list[0].number).toBe('1011')
})
