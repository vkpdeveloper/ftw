import { expect, test } from 'bun:test'
import { isPicture, sameNumber, senderOf, splitAddresses, threadPeople, threadTitle } from '../src/renderer/lib/texts'

test('a one-person thread shows its name, else its number', () => {
  expect(threadTitle({ address: '555 0100', name: 'Ben' })).toBe('Ben')
  expect(threadTitle({ address: '555 0100' })).toBe('555 0100')
})

test('a group thread lists everyone, by name where known', () => {
  const thread = { address: '1', addresses: ['1', '2', '3'], names: ['Asha', '', 'Ben'] }
  expect(threadPeople(thread)).toEqual(['Asha', '2', 'Ben'])
  expect(threadTitle(thread)).toBe('Asha, 2, Ben')
  expect(threadTitle({ address: '1', addresses: ['1', '2', '3', '4', '5'], names: ['Asha', 'Ben'] })).toBe('Asha, Ben and 3 others')
})

test('the To field takes several numbers', () => {
  expect(splitAddresses(' 555 0100, 9800000011;; +1 202 ')).toEqual(['555 0100', '9800000011', '+1 202'])
  expect(splitAddresses('')).toEqual([])
})

test('numbers match however they are written', () => {
  expect(sameNumber('+91 98000 00011', '9800000011')).toBe(true)
  expect(sameNumber('555 0100', '555 0101')).toBe(false)
})

test('helpers for picture texts', () => {
  expect(senderOf({ address: '555', name: 'Ben' })).toBe('Ben')
  expect(senderOf({ address: '555' })).toBe('555')
  expect(isPicture('/tmp/IMG_1.JPG')).toBe(true)
  expect(isPicture('/tmp/notes.pdf')).toBe(false)
})
