import { expect, test } from 'bun:test'
import { isOwnPage } from '../src/main/ownpage'

const file = '/Applications/CalmOS.app/Contents/Resources/app.asar/out/renderer/index.html'

test('the bundled page counts, with any query or hash', () => {
  expect(isOwnPage(`file://${file}`, undefined, file, 'darwin')).toBe(true)
  expect(isOwnPage(`file://${file}?w=bar#x`, undefined, file, 'darwin')).toBe(true)
})

test('other files, schemes and garbage do not', () => {
  expect(isOwnPage('file:///tmp/evil.html', undefined, file, 'darwin')).toBe(false)
  expect(isOwnPage(`file://${file.replace('index.html', 'other.html')}`, undefined, file, 'darwin')).toBe(false)
  expect(isOwnPage('https://example.com/index.html', undefined, file, 'darwin')).toBe(false)
  expect(isOwnPage('calmos-item://photo/1', undefined, file, 'darwin')).toBe(false)
  expect(isOwnPage('about:blank', undefined, file, 'darwin')).toBe(false)
  expect(isOwnPage('', undefined, file, 'darwin')).toBe(false)
})

test('a path with spaces matches its encoded URL', () => {
  const spaced = '/Users/me/My Apps/out/renderer/index.html'
  expect(isOwnPage('file:///Users/me/My%20Apps/out/renderer/index.html', undefined, spaced, 'darwin')).toBe(true)
})

test('while developing, only the dev server origin counts', () => {
  const dev = 'http://localhost:5173'
  expect(isOwnPage('http://localhost:5173/', dev, file, 'darwin')).toBe(true)
  expect(isOwnPage('http://localhost:5173/index.html?w=bar', dev, file, 'darwin')).toBe(true)
  expect(isOwnPage('http://localhost:5174/', dev, file, 'darwin')).toBe(false)
  expect(isOwnPage(`file://${file}`, dev, file, 'darwin')).toBe(false)
})
